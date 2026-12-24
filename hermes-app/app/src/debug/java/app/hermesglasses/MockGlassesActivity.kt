package app.hermesglasses

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.GlassesModel
import com.meta.wearable.dat.mockdevice.api.MockDeviceKitConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** Test builds only: puts on Meta's simulated glasses and takes a photo with them. See tools/e2e/emulator.sh. */
class MockGlassesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val video = intent.getBooleanExtra("videoOnly", false)
        try {
            val kit = MockDeviceKit.getInstance(applicationContext)
            if (!kit.isEnabled) kit.enable(MockDeviceKitConfig(initiallyRegistered = true, initialPermissionsGranted = true))
            val glasses = kit.pairGlasses(GlassesModel.RAYBAN_META).getOrNull() ?: error("no simulated glasses")
            glasses.powerOn()
            glasses.unfold()
            glasses.don()
            glasses.services.camera.setCameraFeed(Uri.fromFile(File(filesDir, "feed.mp4")))
            if (!video) glasses.services.camera.setCapturedImage(Uri.fromFile(File(filesDir, "photo.png")))
            Diag.log("mock glasses on")
        } catch (e: Throwable) {
            Diag.log("mock glasses failed: $e")
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val jpeg = GlassesCamera.takePhoto()
                File(filesDir, "taken.jpg").writeBytes(jpeg)
                Diag.log("mock photo ok")
            } catch (e: Exception) {
                Diag.log("mock photo failed: $e")
            }
        }
        finish()
    }
}
