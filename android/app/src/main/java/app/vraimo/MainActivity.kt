package app.vraimo

import android.app.UiModeManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import app.vraimo.data.normalizeServerUrl
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.mobile.MobileShell
import app.vraimo.ui.screens.ServerSetupScreen
import app.vraimo.ui.theme.VColors
import app.vraimo.ui.theme.VraimoTheme
import app.vraimo.ui.tv.TvShell
import kotlinx.coroutines.flow.map

private sealed interface UrlState {
    data object Loading : UrlState
    data class Loaded(val url: String?) : UrlState
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(VColors.Bg.toArgb())
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)

        val container = (application as VraimoApp).container
        val uiMode = getSystemService(UiModeManager::class.java)
        val isTv = uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

        setContent {
            VraimoTheme(isTv = isTv) {
                Box(Modifier.fillMaxSize().background(VColors.Bg)) {
                    val urlFlow = remember { container.settings.serverUrl.map<String?, UrlState> { UrlState.Loaded(it) } }
                    val state by urlFlow.collectAsState(UrlState.Loading)
                    when (val s = state) {
                        UrlState.Loading -> Unit
                        is UrlState.Loaded -> {
                            val url = s.url?.let(::normalizeServerUrl)
                            if (url == null) {
                                ServerSetupScreen()
                            } else {
                                // A new server address starts a fresh navigation graph and ViewModels.
                                key(url) {
                                    val api = remember { container.api(url) }
                                    CompositionLocalProvider(LocalApi provides api) {
                                        if (isTv) TvShell() else MobileShell()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
