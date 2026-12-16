package app.vraimo.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.vraimo.R
import app.vraimo.VraimoApp
import app.vraimo.data.normalizeServerUrl
import app.vraimo.data.userMessage
import app.vraimo.ui.LocalScreenPadding
import app.vraimo.ui.common.LocalApi
import app.vraimo.ui.components.AutoFocus
import app.vraimo.ui.components.BtnStyle
import app.vraimo.ui.components.ErrorText
import app.vraimo.ui.components.Muted
import app.vraimo.ui.components.PageTitle
import app.vraimo.ui.components.VButton
import app.vraimo.ui.components.VTextField
import app.vraimo.ui.theme.LocalIsTv
import app.vraimo.ui.theme.VType
import kotlinx.coroutines.launch

/**
 * Server URL entry: checks the address with GET /api/live/status before saving it.
 * Saving a new address restarts the UI against that server (see MainActivity).
 */
@Composable
fun ServerForm(initial: String, onSaved: () -> Unit = {}) {
    val container = (LocalContext.current.applicationContext as VraimoApp).container
    var input by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    fun connect() {
        val url = normalizeServerUrl(input)
        if (url == null) {
            error = "Enter the server address, e.g. http://192.168.1.10:8080"
            return
        }
        checking = true
        error = null
        scope.launch {
            try {
                container.api(url).liveStatus()
                container.settings.setServerUrl(url.toString())
                onSaved()
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                checking = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Server address", style = VType.Label)
        VTextField(
            input,
            { input = it },
            Modifier.fillMaxWidth(),
            placeholder = "http://192.168.1.10:8080",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            onSubmit = ::connect,
            focusRequester = focus,
        )
        Muted("The address and port of the computer running the Vraimo server.", style = VType.Small)
        error?.let { ErrorText(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VButton(if (checking) "Connecting…" else "Connect", ::connect, style = BtnStyle.Primary, enabled = !checking)
        }
    }
    if (initial.isEmpty()) AutoFocus(focus)
}

/** First run: no server configured yet. */
@Composable
fun ServerSetupScreen() {
    val tv = LocalIsTv.current
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (tv) 48.dp else 16.dp, vertical = if (tv) 27.dp else 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_logo), null, Modifier.size(48.dp))
                Image(painterResource(R.drawable.wordmark), "Vraimo", Modifier.height(28.dp))
            }
            Muted("Connect to your Vraimo server to watch live TV, schedule recordings and play them back.")
            ServerForm(initial = "")
        }
    }
}

/** Settings tab. */
@Composable
fun SettingsScreen() {
    val api = LocalApi.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(LocalScreenPadding.current)
            .widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageTitle("Settings")
        ServerForm(initial = api.baseUrl.toString().trimEnd('/'))
        // APP-09: the app's version.
        val context = LocalContext.current
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        if (version != null) Muted("Version $version", Modifier.padding(top = 12.dp), style = VType.Small)
    }
}
