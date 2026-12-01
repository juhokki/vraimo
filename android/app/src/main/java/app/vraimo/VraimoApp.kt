package app.vraimo

import android.app.Application
import app.vraimo.data.ResumeStore
import app.vraimo.data.SettingsStore
import app.vraimo.data.VraimoApi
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

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        // Starting live TV or playback waits for ffmpeg's first playlist on the server.
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    val settings = SettingsStore(app)
    val resume = ResumeStore(app)

    fun api(baseUrl: HttpUrl) = VraimoApi(baseUrl, http)
}
