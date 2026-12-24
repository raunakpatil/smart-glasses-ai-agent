package app.hermesglasses

import android.app.Application
import com.meta.wearable.dat.core.Wearables

class GlassesApp : Application() {
    /** One client for the whole app: two of them could both renew the sign-in at once, and the second would be signed out. */
    val hermes by lazy { HermesClient(SecureStore(this), Status::log) }
    val settings by lazy { Settings(this) }
    val tv by lazy { TvRemote(this) }

    override fun onCreate() {
        super.onCreate()
        runCatching { Wearables.initialize(this).onFailure { error, _ -> Diag.log("glasses SDK didn't start: $error") } }
        GlassesCamera.init(this)
    }
}
