package br.local.central

import android.content.ClipboardManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun PairScreen(state: CentralState, central: Central) {
    val context = LocalContext.current
    val cameraAvailable = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    var tailscale by rememberSaveable { mutableStateOf(true) }
    var showFields by rememberSaveable { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<Int?>(null) }

    fun selectMode(remote: Boolean) {
        if (tailscale == remote) return
        tailscale = remote
        showFields = false
        endpoint = ""
        code = ""
        importError = null
        central.resetPairingError()
    }

    fun importInvitation(value: String?) {
        central.resetPairingError()
        val invitation = value?.let(PairingInvitation::parse)
        if (invitation == null) {
            importError = R.string.pair_invite_invalid
            return
        }
        importError = null
        endpoint = invitation.endpoint.url
        code = invitation.code
        showFields = true
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val content = result.contents
        if (content != null) {
            importInvitation(content)
        } else if (result.originalIntent?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true) {
            importError = R.string.pair_camera_denied
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Glyph(R.drawable.ic_status, Modifier.padding(top = 16.dp).size(56.dp))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text(stringResource(if (state.editingPairing) R.string.change_connection else R.string.connect_computer),
            style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(tailscale, { selectMode(true) }, { Text("Tailscale") }, enabled = !state.pairingBusy)
            FilterChip(!tailscale, { selectMode(false) }, { Text(stringResource(R.string.local_network)) }, enabled = !state.pairingBusy)
        }
        if (tailscale) {
            Text(stringResource(R.string.pair_tailscale_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(central::openTailscale, enabled = !state.pairingBusy) { Text(stringResource(R.string.pair_open_tailscale)) }
            if (cameraAvailable) {
                Button({
                    scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        .setPrompt(context.getString(R.string.pair_scan_prompt)).setBeepEnabled(false).setOrientationLocked(false))
                }, enabled = !state.pairingBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.pair_scan)) }
            }
            OutlinedButton({
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val value = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                importInvitation(value)
            }, enabled = !state.pairingBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.pair_paste)) }
            if (!showFields) {
                TextButton({ showFields = true }, enabled = !state.pairingBusy) { Text(stringResource(R.string.pair_manual)) }
            }
        }
        AnimatedVisibility(!tailscale || showFields) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(endpoint, { endpoint = it }, label = { Text(stringResource(R.string.pair_computer_address)) },
                    placeholder = { Text(if (tailscale) "https://computer.network.ts.net" else "https://computer.local") },
                    singleLine = true, enabled = !state.pairingBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it }, label = { Text(stringResource(R.string.pair_code)) },
                    singleLine = true, enabled = !state.pairingBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth())
            }
        }
        (state.pairingError ?: importError)?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (!tailscale || showFields) {
            Button({
                importError = null
                central.pair(endpoint, code, tailscale)
            }, enabled = !state.pairingBusy && endpoint.isNotBlank() && code.isNotBlank(),
                modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (state.pairingBusy) R.string.pair_busy else R.string.pair_action))
            }
        }
        if (state.editingPairing) {
            TextButton({ central.editPairing(false) }, enabled = !state.pairingBusy) { Text(stringResource(R.string.cancel)) }
        }
    }
}
