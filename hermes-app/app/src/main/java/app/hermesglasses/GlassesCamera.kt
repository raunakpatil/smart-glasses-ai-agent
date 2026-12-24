package app.hermesglasses

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.ExifInterface
import android.os.SystemClock
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.SpecificDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.DonState
import com.meta.wearable.dat.core.types.HingeState
import com.meta.wearable.dat.core.types.LinkState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** [needsGlassesUpdate]: the glasses' software must be updated in the Meta AI app before apps can use the camera. */
class CameraException(message: String, val needsGlassesUpdate: Boolean = false) : Exception(message)

/** What the user should hear or read for each reason the glasses end a session. */
private fun explain(error: DeviceSessionError?): CameraException {
    val deviceId = Wearables.devices.value.firstOrNull()
    val meta = deviceId?.let { Wearables.devicesMetadata[it]?.value }
    return when (error) {
        DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED, DeviceSessionError.INSUFFICIENT_SDK_VERSION ->
            CameraException("The glasses need a software update before Kish can use the camera. In Devices, tap Update the glasses' software.", needsGlassesUpdate = true)
        DeviceSessionError.CAPABILITY_DENIED ->
            CameraException("Camera access isn't allowed in Meta AI app. Open Devices and tap Allow camera.")
        DeviceSessionError.DEVICE_NOT_WORN -> CameraException("The glasses say they aren't being worn. Put them on and try again.")
        DeviceSessionError.NOT_REGISTERED -> CameraException("Kish isn't connected to the Meta AI app. Open Devices and tap Connect glasses.")
        DeviceSessionError.NO_ELIGIBLE_DEVICE -> when {
            Wearables.registrationState.value != RegistrationState.REGISTERED ->
                CameraException("Kish isn't connected to the Meta AI app. Open Devices and tap Connect glasses.")
            Wearables.devices.value.isEmpty() ->
                CameraException("No Ray-Ban Meta glasses detected in Meta AI app. Put them on and check Meta AI.")
            meta?.hingeState == HingeState.CLOSED ->
                CameraException("The glasses' hinges are closed. Open both temples to turn them on.")
            meta?.donState == DonState.DOFFED ->
                CameraException("Put the glasses on your face and make sure they are turned on.")
            meta?.linkState != LinkState.CONNECTED ->
                CameraException("The glasses' Bluetooth link is reconnecting. Put them on and wait a moment.")
            else ->
                CameraException("The glasses aren't ready. Put them on, open both temples, and check Bluetooth.")
        }
        DeviceSessionError.DEVICE_DISCONNECTED ->
            CameraException("The glasses disconnected. Put them on and check Bluetooth.")
        DeviceSessionError.THERMAL_CRITICAL, DeviceSessionError.THERMAL_EMERGENCY ->
            CameraException("The glasses are too warm to use the camera right now.")
        DeviceSessionError.BATTERY_CRITICAL, DeviceSessionError.PEAK_POWER_SHUTDOWN ->
            CameraException("The glasses' battery is too low for the camera.")
        DeviceSessionError.SESSION_ALREADY_EXISTS ->
            CameraException("Another app is using the glasses' camera.")
        DeviceSessionError.SESSION_ENDED_BY_DEVICE ->
            CameraException(
                "The glasses ended the camera session. Their software may need an update: update them in Devices.",
                needsGlassesUpdate = true,
            )
        null -> CameraException("The glasses ended the session.")
        else -> CameraException("The glasses ended the session (${error.description}).")
    }
}

/**
 * Takes photos with the glasses' camera through Meta's Wearables SDK. The user first connects Kish
 * to the Meta AI app (registration) and allows camera access; both are buttons on the Devices tab.
 *
 * Meta's SDK needs BLUETOOTH_SCAN to keep seeing the glasses. Without it the first session can work
 * and every later one fails with "The glasses aren't connected" while the link stays DISCONNECTED.
 *
 * The glasses can't use their camera while their microphone is on a Bluetooth call link (SCO): they end the camera
 * session, or the photo never arrives (meta-wearables-dat-android issues 192, 206 and 279). So the call link is
 * dropped for the whole photo, from before the session opens until the picture is here, and not just for the start.
 *
 * Photos go through the video stream, which Meta's own BirdSpotter sample describes as the path proven on real glasses.
 */
object GlassesCamera {
    val registration: StateFlow<RegistrationState> get() = Wearables.registrationState

    suspend fun cameraAllowed(): Boolean =
        Wearables.checkPermissionStatus(Permission.CAMERA).getOrNull() is PermissionStatus.Granted

    private lateinit var appContext: Context

    private val _nearbyGranted = MutableStateFlow(true)
    /** True when both BLUETOOTH_CONNECT and BLUETOOTH_SCAN are granted to Kish. */
    val nearbyGranted: StateFlow<Boolean> = _nearbyGranted

    /** The voice controller installs these so a camera handshake can briefly drop the glasses' call link. */
    @Volatile
    var pauseCallAudio: (() -> Unit)? = null
    @Volatile
    var resumeCallAudio: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Last EXIF orientation logged, so a fixed camera rotation is reported once instead of every frame. */
    @Volatile
    private var lastExifOrientation = Int.MIN_VALUE

    // Holds the latest photo for UI previews (StateFlow)
    private val _latestPhotoFlow = MutableStateFlow<ByteArray?>(null)
    val latestPhotoFlow: StateFlow<ByteArray?> = _latestPhotoFlow

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private const val CALL_LINK_DOWN_MS = 5_000L
    private const val CALL_LINK_SETTLE_MS = 800L
    private const val LINK_WAIT_MS = 8_000L
    private const val SESSION_START_TIMEOUT_MS = 15_000L
    private const val STREAM_START_TIMEOUT_MS = 12_000L
    private const val CAPTURE_TIMEOUT_MS = 9_000L
    private const val ATTEMPTS_MS = 35_000L

    private val _trace = MutableStateFlow<List<String>>(emptyList())
    /** What happened during the last photo, step by step, so a failure on real glasses can be understood from a screenshot. */
    val trace: StateFlow<List<String>> = _trace
    private var traceStart = 0L

    private fun note(text: String) {
        Diag.log("camera: $text")
        _trace.value = (_trace.value + "%.1fs %s".format((SystemClock.elapsedRealtime() - traceStart) / 1000f, text)).takeLast(30)
    }

    /** Android's view of the headset, the only reliable way to know the call link is really down. */
    @Volatile private var headset: BluetoothHeadset? = null

    @SuppressLint("MissingPermission") // checked just before
    private fun callLinkUp(): Boolean? = try {
        headset?.let { h -> h.connectedDevices.any { h.isAudioConnected(it) } }
    } catch (_: SecurityException) { null }

    fun init(context: Context) {
        appContext = context.applicationContext
        refreshPermissions()
    }

    fun refreshPermissions() {
        _nearbyGranted.value = nearbyPermissionsGranted()
        if (_nearbyGranted.value && headset == null) runCatching {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter?.getProfileProxy(appContext, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { headset = proxy as? BluetoothHeadset }
                override fun onServiceDisconnected(profile: Int) { headset = null }
            }, BluetoothProfile.HEADSET)
        }
    }

    private fun nearbyPermissionsGranted(): Boolean {
        if (!::appContext.isInitialized) return true
        return appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    /** One photo from the glasses, as a JPEG at most [maxSide] pixels on its longest side. */
    suspend fun takePhoto(maxSide: Int = 1024): ByteArray = mutex.withLock {
        traceStart = SystemClock.elapsedRealtime()
        _trace.value = emptyList()
        try {
            if (!nearbyPermissionsGranted()) {
                throw CameraException("Kish needs the Nearby Devices permission to find the glasses. Open Devices and tap Connect glasses.")
            }
            if (registration.value != RegistrationState.REGISTERED) {
                throw CameraException("Kish isn't connected to the Meta AI app yet (Devices tab)")
            }
            pauseCallAudio?.invoke()
            try {
                val stillUp = !awaitCallLinkDown()
                val jpeg = shrink(attempts(stillUp), maxSide)
                _latestPhotoFlow.value = jpeg
                _lastError.value = null
                note("done, ${jpeg.size / 1024} KB")
                jpeg
            } finally {
                resumeCallAudio?.invoke()
            }
        } catch (e: CameraException) {
            note("gave up: ${e.message}")
            _lastError.value = e.message
            throw e
        }
    }

    /** False when something keeps the call link open even after this app let go of it. */
    private suspend fun awaitCallLinkDown(): Boolean {
        val wasUp = callLinkUp()
        note("glasses' microphone link: ${when (wasUp) { true -> "on, switching it off"; false -> "off"; null -> "unknown" }}")
        if (wasUp == false && pauseCallAudio == null) return true
        val down = withTimeoutOrNull(CALL_LINK_DOWN_MS) {
            if (callLinkUp() == null) delay(1_500) else while (callLinkUp() == true) delay(100)
            true
        } == true
        note(if (down) "microphone link is off" else "microphone link is still on")
        delay(CALL_LINK_SETTLE_MS)
        return down
    }

    private suspend fun attempts(callLinkStillUp: Boolean): ByteArray {
        val deadline = SystemClock.elapsedRealtime() + ATTEMPTS_MS
        var last: CameraException? = null
        var attempt = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            attempt++
            note("try $attempt")
            try {
                val device = awaitConnectedDevice(LINK_WAIT_MS) ?: throw CameraException(unavailableMessage())
                val session = openSession(device)
                note("session open")
                try {
                    return photograph(session)
                } finally {
                    stopSession(session)
                    note("session closed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val problem = e as? CameraException ?: CameraException(e.message ?: e.javaClass.simpleName)
                note("failed: ${problem.message}")
                last = problem
                if (problem.needsGlassesUpdate) break // trying again won't update them
            }
            delay(minOf(3_000L, 1_000L * attempt)) // the glasses need a moment before they accept another session
        }
        if (callLinkStillUp) {
            throw CameraException("The glasses' microphone is in use by a phone call or another app, such as Ronie. Close it and try again.")
        }
        throw last ?: CameraException(unavailableMessage())
    }

    /** Starts the video stream and takes a photo through it, or uses a video frame when the photo doesn't arrive. */
    private suspend fun photograph(session: DeviceSession): ByteArray = coroutineScope {
        val added = session.addCamera(StreamConfiguration(videoQuality = VideoQuality.MEDIUM, frameRate = 7))
        val camera = added.getOrNull() ?: throw CameraException("Couldn't use the glasses' camera (${added.errorOrNull()?.description}). Tap Allow camera in Devices.")
        val stream = camera.stream
        var frame: ByteArray? = null
        var size = 0 to 0
        var problem: String? = null
        val watching = listOf(
            launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                stream.videoStream.collect { f ->
                    if (f.isCompressed || f.width * f.height * 3 / 2 != f.buffer.remaining()) return@collect
                    val copy = f.buffer.asReadOnlyBuffer()
                    frame = ByteArray(copy.remaining()).also { copy.get(it) }
                    size = f.width to f.height
                }
            },
            launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { stream.errorStream.collect { problem = it.description; note("stream: ${it.description}") } },
        )
        try {
            stream.start().onFailure { error, _ -> throw CameraException("The glasses' camera didn't start (${error.description}).") }
            withTimeoutOrNull(STREAM_START_TIMEOUT_MS) { stream.state.first { it == StreamState.STREAMING || it == StreamState.CLOSED } }
            if (stream.state.value != StreamState.STREAMING) {
                throw CameraException("The glasses' camera didn't start in time${problem?.let { " ($it)" } ?: ""}.")
            }
            note("camera is on")
            var refused: String? = null
            val photo = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                val result = stream.capturePhoto()
                result.onFailure { error, _ -> refused = error.description }
                result.getOrNull()
            }
            when (photo) {
                is PhotoData.HEIC -> {
                    note("photo arrived")
                    val data = photo.data.asReadOnlyBuffer().apply { rewind() }
                    ByteArray(data.remaining()).also { data.get(it) }
                }
                is PhotoData.Bitmap -> {
                    note("photo arrived")
                    ByteArrayOutputStream().also { photo.bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
                }
                else -> {
                    note("no photo (${refused ?: "it took too long"}), using the video instead")
                    withTimeoutOrNull(3_000) { while (frame == null) delay(50) }
                    frame?.let { fromFrame(it, size.first, size.second) }
                        ?: throw CameraException("The photo didn't arrive from the glasses (${refused ?: "it took too long"}).")
                }
            }
        } finally {
            watching.forEach { it.cancel() }
            runCatching { camera.stop() }
        }
    }

    /** A video frame (I420: brightness, then the two colour planes) as a JPEG. */
    internal fun fromFrame(yuv: ByteArray, width: Int, height: Int): ByteArray =
        ByteArrayOutputStream().also {
            YuvImage(toNv21(yuv, width, height), ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), 90, it)
        }.toByteArray()

    internal fun toNv21(i420: ByteArray, width: Int, height: Int): ByteArray {
        val pixels = width * height
        val quarter = pixels / 4
        val out = i420.copyOf()
        for (i in 0 until quarter) {
            out[pixels + i * 2] = i420[pixels + quarter + i]
            out[pixels + i * 2 + 1] = i420[pixels + i]
        }
        return out
    }

    /** Waits until a paired glasses device reports a connected link. */
    private suspend fun awaitConnectedDevice(timeoutMs: Long): DeviceIdentifier? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var last: LinkState? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val deviceId = pickDevice()
            if (deviceId == null) {
                if (last != null) note("no glasses paired; waiting")
                last = null
                delay(500L)
                continue
            }
            val meta = Wearables.devicesMetadata[deviceId]?.value
            if (meta?.hingeState == HingeState.CLOSED) {
                if (last != LinkState.DISCONNECTED) note("glasses hinges closed; waiting for them to open")
                last = LinkState.DISCONNECTED
                delay(500L)
                continue
            }
            val link = meta?.linkState
            if (link == LinkState.CONNECTED) {
                if (last != LinkState.CONNECTED) note("glasses link CONNECTED")
                return deviceId
            }
            if (link != last) {
                note("glasses link ${link ?: "unknown"}; waiting for CONNECTED")
                last = link
            }
            delay(500L)
        }
        return null
    }

    /** The connected glasses if there are several; otherwise the first paired one. */
    private fun pickDevice(): DeviceIdentifier? {
        val devices = Wearables.devices.value
        return devices.firstOrNull { Wearables.devicesMetadata[it]?.value?.linkState == LinkState.CONNECTED }
            ?: devices.firstOrNull()
    }

    /** Creates and starts a session. Pin the device instead of AutoDeviceSelector: its "active device"
     *  needs a don-sensor signal and returns NO_ELIGIBLE_DEVICE when that signal hasn't arrived. */
    private suspend fun openSession(deviceId: DeviceIdentifier): DeviceSession {
        val created = Wearables.createSession(SpecificDeviceSelector(deviceId))
        val session = created.getOrNull() ?: throw explain(created.errorOrNull())

        var lastError: DeviceSessionError? = null
        val errors = scope.launch { session.errors.collect { lastError = it } }
        try {
            session.start()
            val state = withTimeoutOrNull(SESSION_START_TIMEOUT_MS) {
                session.state.first { it == DeviceSessionState.STARTED || it == DeviceSessionState.STOPPED }
            }
            when (state) {
                DeviceSessionState.STARTED -> return session
                DeviceSessionState.STOPPED -> throw explain(lastError)
                else -> throw CameraException("The glasses didn't connect in time. Put them on and check Bluetooth.")
            }
        } catch (e: Exception) {
            stopSession(session)
            throw e
        } finally {
            errors.cancel()
        }
    }

    private suspend fun stopSession(session: DeviceSession?) {
        if (session == null) return
        withContext(NonCancellable) {
            try { session.stop() } catch (_: Exception) {}
            withTimeoutOrNull(3_000L) {
                session.state.first { it == DeviceSessionState.STOPPED }
            }
        }
    }

    /** The most useful explanation for the current device state. */
    private fun unavailableMessage(): String {
        val meta = pickDevice()?.let { Wearables.devicesMetadata[it]?.value }
        return when {
            meta?.hingeState == HingeState.CLOSED ->
                "The glasses' hinges are closed. Open both temples to turn them on."
            meta?.donState == DonState.DOFFED ->
                "Put the glasses on your face and make sure they are turned on."
            meta?.linkState != LinkState.CONNECTED ->
                "The glasses aren't connected. Put them on, open both temples, and check Bluetooth."
            else ->
                "The glasses aren't ready. Put them on, open both temples, and check Bluetooth."
        }
    }

    /** Scale down for the AI model: smaller uploads, faster answers, same understanding. */
    private fun shrink(image: ByteArray, maxSide: Int): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(image, 0, image.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw CameraException("The glasses sent a photo Kish couldn't read")

        // The glasses send the sensor image as-is and record the camera's rotation in EXIF.
        // BitmapFactory ignores that tag, so a photo taken in portrait arrives landscape and
        // sideways. Rotate it before scaling so the preview and the vision model see it upright.
        val orientation = exifOrientation(image)
        if (orientation != lastExifOrientation) {
            lastExifOrientation = orientation
            note("photo ${bounds.outWidth}x${bounds.outHeight}, EXIF orientation $orientation")
        }
        val bitmap = rotateForExif(decoded, orientation)
        if (bitmap !== decoded) decoded.recycle()

        val scale = maxSide.toFloat() / maxOf(bitmap.width, bitmap.height)
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else bitmap
        val out = ByteArrayOutputStream().also { sized.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        if (sized !== bitmap) sized.recycle()
        bitmap.recycle()
        return out
    }

    private fun exifOrientation(image: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(image))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** Turns the decoded bitmap upright according to its EXIF orientation tag. */
    private fun rotateForExif(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
