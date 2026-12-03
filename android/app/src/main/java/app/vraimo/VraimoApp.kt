package app.vraimo

import android.app.Application
import app.vraimo.data.DevicePrefs
import app.vraimo.data.ResumeStore
import app.vraimo.data.SettingsStore
import app.vraimo.data.VraimoApi
import app.vraimo.ui.common.LiveStatusStore
import app.vraimo.ui.common.ToastState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class VraimoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

class AppContainer(val app: Application) {
    /** Outlives screens, e.g. to stop a live session after its screen is gone. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val device = DevicePrefs(app)

    val http: OkHttpClient = OkHttpClient.Builder()
        // Every request (API and HLS) identifies this device.
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("X-Client-Id", device.clientId).build())
        }
        .connectTimeout(10, TimeUnit.SECONDS)
        // Starting live TV or playback waits for ffmpeg's first playlist on the server.
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    val settings = SettingsStore(app)
    val resume = ResumeStore(app)

    fun api(baseUrl: HttpUrl) = VraimoApi(baseUrl, http)

    val toasts = ToastState(appScope)

    private var statusStore: LiveStatusStore? = null

    /** One live status per server address, shared by the shell and every screen. */
    fun liveStatus(api: VraimoApi): LiveStatusStore =
        statusStore?.takeIf { it.api.baseUrl == api.baseUrl } ?: LiveStatusStore(api, appScope).also { statusStore = it }
}
