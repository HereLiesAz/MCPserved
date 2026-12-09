package com.hereliesaz.mcpserved.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hereliesaz.mcpserved.service.ControlService

/**
 * This phone, and nothing else. Three of the four paths here need no second
 * device of any kind: IPv6, the most direct of the three — the phone's own
 * global address, no router or relay involved, limited only by whether the
 * network's firewall allows inbound; UPnP, which asks the router for a port
 * mapping instead (Wi-Fi only, never cellular, but works even when the
 * network doesn't hand out a reachable IPv6 address); and a relay dial-out,
 * which works from anywhere, including cellular, but needs a relay
 * deployed first — a one-command, free Cloudflare Worker deploy, not a
 * server anyone has to run continuously; see relay/cloudflare/README.md.
 * Mesh bind, last, is a secondary option for
 * someone who already has a private mesh and a *different* device on it —
 * it still needs that other device, so it isn't "phone only" in the same
 * sense.
 *
 * All four paths are off by default, gated behind one shared disclosure the
 * first time any of them is turned on.
 */
@Composable
fun RemoteAccessScreen(vm: MainViewModel) {
    val wildcardBind by vm.wildcardMcpBind.collectAsState()
    val relayEnabled by vm.relayEnabled.collectAsState()
    val relayUrl by vm.relayUrl.collectAsState()
    val roomToken by vm.relayRoomToken.collectAsState()
    val upnpEnabled by vm.upnpEnabled.collectAsState()
    val upnpMapping by vm.upnpMapping.collectAsState()
    val ipv6Enabled by vm.ipv6Enabled.collectAsState()
    val cloudflareDeployState by vm.cloudflareDeployState.collectAsState()
    var cloudflareTokenInput by remember { mutableStateOf(vm.currentCloudflareApiToken()) }
    var confirmForgetCloudflare by remember { mutableStateOf(false) }
    val tunnelState by vm.tunnelState.collectAsState()
    val namedTunnelState by vm.namedTunnelState.collectAsState()
    val stableAddressState by vm.stableAddressState.collectAsState()
    val connecting by vm.connecting.collectAsState()
    val mcpBearer by vm.mcpBearer.collectAsState()
    val hasAcceptedDisclosure by vm.hasAcceptedRemoteAccessDisclosure.collectAsState()
    val context = LocalContext.current

    // Turning either path on for the first time shows a one-time prominent
    // disclosure, same pattern as the accessibility gate on first launch.
    // Turning one off never needs it. The pending action is what actually
    // flips the switch, deferred until the dialog is confirmed.
    var pendingEnable by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun requestEnable(action: () -> Unit) {
        if (hasAcceptedDisclosure) action() else pendingEnable = action
    }

    if (confirmForgetCloudflare) {
        AlertDialog(
            onDismissRequest = { confirmForgetCloudflare = false },
            title = { Text("Forget Cloudflare credentials?") },
            text = { Text("Stops the named tunnel and erases local API/run tokens and the saved hostname. Revoke the API token separately in the Cloudflare dashboard.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearCloudflareCredentials()
                    cloudflareTokenInput = ""
                    confirmForgetCloudflare = false
                }) { Text("Forget credentials") }
            },
            dismissButton = { TextButton(onClick = { confirmForgetCloudflare = false }) { Text("Cancel") } }
        )
    }

    pendingEnable?.let { action ->
        RemoteAccessDisclosureDialog(
            onConfirm = {
                vm.acceptRemoteAccessDisclosure()
                pendingEnable = null
                action()
            },
            onDismiss = { pendingEnable = null },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
        Text(
            "Off by default. This is the only tab that needs no computer, no " +
                "cable, no second device at all — just this phone and an AI " +
                "session running anywhere, including in the cloud.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))

        // ---- One tap: arm + tunnel, straight to a remote MCP connector ----
        Text("Set up remote access", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(
            "One tap: arms the service and opens a Cloudflare tunnel straight to " +
                "this phone's MCP server. The address it hands back is a remote " +
                "MCP endpoint. In ChatGPT, add the URL with OAuth, then approve " +
                "on the tunnel's consent page using the device token shown below. " +
                "Other hosts can still use the Authorization header. No desktop app " +
                "needed. Stopping the tunnel revokes its OAuth tokens. For a stable " +
                "HTTP connector use Stable address below.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        // One tap, not three: this arms the service, opens the tunnel, and the
        // moment a URL exists pops the share sheet with non-secret connector details
        // filled in. awaitingShare is scoped to *this* press, so reopening the
        // screen on an already-running tunnel never re-pops the sheet.
        var awaitingShare by remember { mutableStateOf(false) }
        LaunchedEffect(tunnelState, awaitingShare) {
            if (!awaitingShare) return@LaunchedEffect
            val state = tunnelState
            if (state is ControlService.Companion.TunnelState.Running) {
                awaitingShare = false
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, vm.tunnelConnectString(state.url))
                }
                context.startActivity(Intent.createChooser(intent, "Share connector URL and instructions"))
            } else if (state is ControlService.Companion.TunnelState.Error) {
                awaitingShare = false
            }
        }
        val settingUp = connecting || tunnelState is ControlService.Companion.TunnelState.Starting
        Button(
            onClick = {
                if (tunnelState is ControlService.Companion.TunnelState.Running) {
                    vm.stopTunnel()
                } else {
                    requestEnable {
                        awaitingShare = true
                        vm.setUpRemoteAccess()
                    }
                }
            },
            enabled = !settingUp,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (settingUp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Setting up…")
                }
            } else {
                Text(
                    if (tunnelState is ControlService.Companion.TunnelState.Running) "Stop remote access"
                    else "Set up remote access"
                )
            }
        }
        when (val state = tunnelState) {
            is ControlService.Companion.TunnelState.Running -> {
                val endpoint = vm.publicMcpEndpoint(state.url)
                Spacer(Modifier.height(12.dp))
                ConnectorField("Connector URL", endpoint)
                Spacer(Modifier.height(8.dp))
                Text(
                    "ChatGPT: select OAuth and automatic client registration (public client). " +
                        "Paste only the device token on the consent page at this exact HTTPS origin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                ConnectorField("Device token for OAuth consent", mcpBearer)
                Spacer(Modifier.height(8.dp))
                ConnectorField("Authorization header", "Bearer $mcpBearer")
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        copyToClipboard(
                            context,
                            "claude mcp add --transport http mcpserved $endpoint " +
                                "--header \"Authorization: Bearer $mcpBearer\"",
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Copy Claude Code command") }
                val qr = remember(endpoint, mcpBearer) { renderQr(vm.mcpConfigJson(endpoint)) }
                qr?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Scan to carry the config to another device:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = "Connector config QR",
                        modifier = Modifier.size(220.dp)
                    )
                }
            }
            is ControlService.Companion.TunnelState.Error -> {
                Spacer(Modifier.height(4.dp))
                Text(
                    state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            else -> {}
        }

        Spacer(Modifier.height(36.dp))

        // ---- Stable address: a named tunnel, no desktop, URL stays put ----
        Text("Stable address (no desktop)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "A permanent https://<your-host> that stays the same across sessions, " +
                "straight to this phone's MCP server — register it once as a connector " +
                "and keep it. Enter a subdomain in a Cloudflare zone on your own account; " +
                "one-time setup provisions a named Cloudflare tunnel using the API token " +
                "below (under \"Deploy your own relay\"). It's your domain and your " +
                "account, so only Cloudflare — never anyone else — carries the traffic.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        var stableHostInput by remember { mutableStateOf(vm.currentNamedTunnelHostname()) }
        OutlinedTextField(
            value = stableHostInput,
            onValueChange = {
                stableHostInput = it.trim()
                vm.setNamedTunnelHostname(stableHostInput)
            },
            label = { Text("Your hostname (e.g. mcp.yourdomain.com)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        val stableSettingUp = stableAddressState is MainViewModel.DeployState.Deploying ||
            namedTunnelState is ControlService.Companion.TunnelState.Starting
        Button(
            onClick = {
                if (namedTunnelState is ControlService.Companion.TunnelState.Running) {
                    vm.stopStableAddress()
                } else {
                    requestEnable { vm.setUpStableAddress() }
                }
            },
            enabled = !stableSettingUp,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (stableSettingUp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Setting up…")
                }
            } else {
                Text(
                    when {
                        namedTunnelState is ControlService.Companion.TunnelState.Running -> "Stop stable address"
                        vm.stableAddressProvisioned -> "Start stable address"
                        else -> "Set up stable address"
                    }
                )
            }
        }
        (stableAddressState as? MainViewModel.DeployState.Error)?.let {
            Spacer(Modifier.height(4.dp))
            Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        (stableAddressState as? MainViewModel.DeployState.Done)?.note?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when (val s = namedTunnelState) {
            is ControlService.Companion.TunnelState.Running -> {
                val endpoint = vm.publicMcpEndpoint(s.url)
                Spacer(Modifier.height(12.dp))
                ConnectorField("Connector URL", endpoint)
                Spacer(Modifier.height(8.dp))
                Text(
                    "ChatGPT: select OAuth and automatic client registration (public client). " +
                        "Paste only the device token on the consent page at this exact HTTPS origin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                ConnectorField("Device token for OAuth consent", mcpBearer)
                Spacer(Modifier.height(8.dp))
                ConnectorField("Authorization header", "Bearer $mcpBearer")
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        copyToClipboard(
                            context,
                            "claude mcp add --transport http mcpserved $endpoint " +
                                "--header \"Authorization: Bearer $mcpBearer\"",
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Copy Claude Code command") }
                val qr = remember(endpoint, mcpBearer) { renderQr(vm.mcpConfigJson(endpoint)) }
                qr?.let {
                    Spacer(Modifier.height(12.dp))
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = "Connector config QR",
                        modifier = Modifier.size(220.dp)
                    )
                }
            }
            is ControlService.Companion.TunnelState.Error -> {
                Spacer(Modifier.height(4.dp))
                Text(s.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            else -> {}
        }

        Spacer(Modifier.height(36.dp))

        // ---- Relay: the phone-only path -----------------------------------
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Dial out to a relay", style = MaterialTheme.typography.titleMedium)
            Switch(
                checked = relayEnabled,
                onCheckedChange = { on ->
                    if (on) requestEnable { vm.setRelayEnabled(true) } else vm.setRelayEnabled(false)
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Carries only the already end-to-end encrypted sealed-frame " +
                "protocol; the relay operator, whoever that is, forwards " +
                "ciphertext it cannot open. A relay has to be deployed first " +
                "— see relay/cloudflare/README.md for a free, one-command " +
                "deploy with no server to keep running — but once one is up, " +
                "reaching it from here is everything below.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = relayUrl,
            onValueChange = vm::setRelayUrl,
            label = { Text("Relay URL (wss://…)") },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(12.dp))

        Text("Room token", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(roomToken, style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, vm.relayConnectString(relayUrl))
                }
                context.startActivity(Intent.createChooser(intent, "Send to your AI assistant"))
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Send connect instructions to your AI assistant")
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Paste these into a chat with an assistant that can run commands " +
                "(Claude Code, for instance) — it reads them and connects itself. " +
                "No terminal of your own required.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(8.dp))

        OutlinedButton(
            onClick = vm::rotateRelayRoomToken,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Rotate room token")
        }

        Spacer(Modifier.height(20.dp))

        // ---- Deploy a relay to Cloudflare, from the phone, right here -----
        Text("Deploy your own relay (beta)", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            "No relay exists until one is deployed somewhere. This does it from " +
                "the phone — no computer, no terminal — using Cloudflare's API " +
                "directly: get a token below, paste it in, tap Deploy, and the " +
                "URL above fills itself in. Free at this scale; nothing to " +
                "maintain afterward. Unverified against a live account as of " +
                "this build — if it fails, relay/cloudflare/README.md in the " +
                "repo has the same deploy done the well-tested way, with " +
                "`wrangler`.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val intent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://dash.cloudflare.com/profile/api-tokens"),
                )
                context.startActivity(intent)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Get a Cloudflare API token")
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Create a custom token. For a stable address grant Account → Cloudflare Tunnel:Edit, " +
                "Zone → DNS:Edit, and Zone:Read, scoped to your own account and zone. " +
                "For the separate relay Worker deployment grant Account → Workers Scripts:Edit.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = cloudflareTokenInput,
            onValueChange = { cloudflareTokenInput = it },
            label = { Text("Cloudflare API token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.setCloudflareApiToken(cloudflareTokenInput) }) {
                Text("Save token")
            }
            OutlinedButton(onClick = { confirmForgetCloudflare = true }) {
                Text("Forget credentials")
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = vm::deployCloudflareRelay,
            enabled = cloudflareDeployState !is MainViewModel.DeployState.Deploying,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (cloudflareDeployState is MainViewModel.DeployState.Deploying) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Deploying…")
                }
            } else {
                Text("Deploy")
            }
        }
        when (val state = cloudflareDeployState) {
            is MainViewModel.DeployState.Done -> {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Deployed: ${state.url}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.note?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is MainViewModel.DeployState.Error -> {
                Spacer(Modifier.height(4.dp))
                Text(
                    state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            else -> {}
        }

        Spacer(Modifier.height(36.dp))

        // ---- UPnP: zero hosting, zero third party, Wi-Fi only -------------
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Try to open a port automatically (UPnP)", style = MaterialTheme.typography.titleMedium)
            Switch(
                checked = upnpEnabled,
                onCheckedChange = { on ->
                    if (on) requestEnable { vm.setUpnpEnabled(true) } else vm.setUpnpEnabled(false)
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "No relay, no hosting, no third party — asks your router to forward " +
                "a port straight to this phone. Only works on a Wi-Fi network whose " +
                "router supports and allows UPnP; never on cellular, and some home " +
                "routers ship with it turned off. Reaches the same already end-to-" +
                "end encrypted sealed-frame protocol as the relay above. Your " +
                "address can change if your router reassigns it or the mapping " +
                "renews on a different port — it's rechecked every few minutes.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (upnpEnabled) {
            Spacer(Modifier.height(8.dp))
            Text(
                upnpMapping?.let { "Reachable at: ${it.externalAddress}:${it.externalPort}" }
                    ?: "Not mapped yet — arm the service, or this network doesn't support UPnP.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(36.dp))

        // ---- IPv6: the most direct path there is — no relay, no router ----
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Listen on this phone's IPv6 address", style = MaterialTheme.typography.titleMedium)
            Switch(
                checked = ipv6Enabled,
                onCheckedChange = { on ->
                    if (on) requestEnable { vm.setIpv6Enabled(true) } else vm.setIpv6Enabled(false)
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "IPv6 has no NAT to begin with, so there's no router to ask and no " +
                "relay to run — this device's own global IPv6 address, straight, " +
                "reaching the same already end-to-end encrypted sealed-frame " +
                "protocol as the paths above. Whether it's actually reachable " +
                "depends on your network's firewall rather than any router " +
                "setting; unlike UPnP this isn't limited to Wi-Fi, since a " +
                "cellular connection can hand out a routable IPv6 address too — " +
                "just not always one that accepts unsolicited connections.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (ipv6Enabled) {
            Spacer(Modifier.height(8.dp))
            val ipv6Addresses = vm.ipv6Addresses
            Text(
                if (ipv6Addresses.isEmpty()) "No global IPv6 address found yet."
                else "Reachable at: ${ipv6Addresses.joinToString(", ") { "[$it]:8790" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(36.dp))

        // ---- Mesh bind: secondary, still needs another device -------------
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Bind for a private mesh", style = MaterialTheme.typography.titleMedium)
            Switch(
                checked = wildcardBind,
                onCheckedChange = { on ->
                    if (on) requestEnable { vm.setWildcardMcpBind(true) } else vm.setWildcardMcpBind(false)
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "For operators who already have a private mesh (Tailscale, WireGuard) " +
                "and a second device on it — still needs that other device, just not " +
                "adb or the same Wi-Fi. Widens the MCP endpoint's bind from loopback " +
                "to every interface; the bearer token on the Direct tab is still the " +
                "only thing that gets an answer, but on an untrusted or shared " +
                "network this hands anyone on it a login-free shot at guessing it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (wildcardBind) {
            Spacer(Modifier.height(8.dp))
            val addresses = vm.localAddresses
            Text(
                if (addresses.isEmpty()) "No non-loopback addresses found yet."
                else "Reachable at: ${addresses.joinToString(", ")}:8791",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A labelled, selectable connector value with a Copy button. */
@Composable
private fun ConnectorField(label: String, value: String) {
    val context = LocalContext.current
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = { copyToClipboard(context, value) }) { Text("Copy") }
    }
}

/** Copies [text] to the system clipboard. Platform API, no Compose-version coupling. */
private fun copyToClipboard(context: android.content.Context, text: String) {
    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager
    cm?.setPrimaryClip(android.content.ClipData.newPlainText("mcpserved", text))
}

/** Ask before a connection mode first makes this device reachable off-network. */
@Composable
internal fun RemoteAccessDisclosureDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remote access") },
        text = {
            Text(
                "Remote access makes MCPServed reachable outside your USB or Wi-Fi connection. " +
                    "The mode you select may use a Cloudflare tunnel, IPv6, a router port mapping, " +
                    "a relay, or a private mesh. Cloudflare can inspect traffic it terminates. " +
                    "Remote access starts only when you choose a connection mode."
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("I understand and agree") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
