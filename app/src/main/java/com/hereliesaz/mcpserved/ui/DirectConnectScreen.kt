package com.hereliesaz.mcpserved.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.hereliesaz.mcpserved.service.ControlService.Companion.TunnelState
import kotlinx.coroutines.delay

/**
 * Connect ChatGPT through the phone’s OAuth endpoint or copy a configuration
 * for the preferred direct MCP client. Additional hosts stay collapsed by default.
 */
@Composable
fun DirectConnectScreen(vm: MainViewModel) {
    val bearer by vm.mcpBearer.collectAsState()
    val preferred by vm.preferredHost.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val tunnel by vm.tunnelState.collectAsState()
    val stableTunnel by vm.namedTunnelState.collectAsState()
    val connecting by vm.connecting.collectAsState()
    val disclosureAccepted by vm.hasAcceptedRemoteAccessDisclosure.collectAsState()
    var confirmRemote by remember { mutableStateOf(false) }
    var awaitingChatGpt by remember { mutableStateOf(false) }
    var previousTunnelError by remember { mutableStateOf<TunnelState.Error?>(null) }
    var tunnelTimedOut by remember { mutableStateOf(false) }
    var showOtherHosts by remember { mutableStateOf(false) }
    var justCopied by remember { mutableStateOf(false) }

    fun openChatGpt(url: String) {
        clipboard.setText(AnnotatedString(vm.publicMcpEndpoint(url)))
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/plugins")))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, "URL copied. Open chatgpt.com/plugins.", Toast.LENGTH_LONG).show()
        }
    }

    fun startChatGpt() {
        previousTunnelError = tunnel as? TunnelState.Error
        tunnelTimedOut = false
        awaitingChatGpt = true
        vm.setUpRemoteAccess()
    }

    if (confirmRemote) {
        RemoteAccessDisclosureDialog(
            onConfirm = {
                vm.acceptRemoteAccessDisclosure()
                confirmRemote = false
                startChatGpt()
            },
            onDismiss = { confirmRemote = false },
        )
    }

    LaunchedEffect(tunnel, awaitingChatGpt) {
        if (!awaitingChatGpt) return@LaunchedEffect
        when (val state = tunnel) {
            is TunnelState.Running -> {
                awaitingChatGpt = false
                openChatGpt(state.url)
            }
            is TunnelState.Error -> if (state !== previousTunnelError) awaitingChatGpt = false
            else -> Unit
        }
    }

    LaunchedEffect(awaitingChatGpt) {
        if (awaitingChatGpt) {
            delay(55_000)
            tunnelTimedOut = true
            awaitingChatGpt = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "This device is itself an MCP server — no desktop process needed.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(28.dp))

        val running = (stableTunnel as? TunnelState.Running) ?: (tunnel as? TunnelState.Running)
        val starting = connecting || tunnel is TunnelState.Starting || awaitingChatGpt
        Button(
            onClick = {
                when {
                    running != null -> openChatGpt(running.url)
                    disclosureAccepted -> startChatGpt()
                    else -> confirmRemote = true
                }
            },
            enabled = running != null || !starting,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (starting && running == null) "Starting ChatGPT connection…" else "Connect to ChatGPT") }

        if (running != null) {
            Text("Add the copied URL in ChatGPT and select OAuth.", style = MaterialTheme.typography.bodySmall)
        }
        if (running == null && !starting) {
            val message = if (tunnelTimedOut) "Couldn’t start the tunnel. Try again." else (tunnel as? TunnelState.Error)?.message
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                clipboard.setText(AnnotatedString(vm.hostConfig(preferred)))
                justCopied = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Copy config for ${preferred.label}")
        }

        if (justCopied) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Copied. Paste it into ${preferred.label} and you're connected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(Modifier.height(12.dp))

        TextButton(onClick = { showOtherHosts = !showOtherHosts }) {
            Text(if (showOtherHosts) "Hide other hosts" else "Not ${preferred.label}? Choose a different host")
        }

        if (showOtherHosts) {
            Spacer(Modifier.height(8.dp))
            vm.quickConnectHosts.filter { it.id != preferred.id }.forEach { host ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(host.label, style = MaterialTheme.typography.titleSmall)
                    Text(
                        host.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(vm.hostConfig(host)))
                            vm.setPreferredHost(host)
                            justCopied = true
                            showOtherHosts = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Copy ${host.label} config & make it the default")
                    }
                }
            }
        }

        Spacer(Modifier.height(32.dp))

        Text(
            "Advanced",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Text(vm.mcpEndpoint, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        Text(bearer, style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(8.dp))

        OutlinedButton(
            onClick = { clipboard.setText(AnnotatedString(bearer)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Copy token only")
        }

        Spacer(Modifier.height(8.dp))

        OutlinedButton(
            onClick = vm::rotateMcpToken,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Rotate token")
        }
    }
}
