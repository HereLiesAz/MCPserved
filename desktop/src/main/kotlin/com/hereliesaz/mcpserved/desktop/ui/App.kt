package com.hereliesaz.mcpserved.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.hereliesaz.mcpserved.desktop.hosts.Hosts
import com.hereliesaz.mcpserved.desktop.avd.AvdHostScreen
import com.hereliesaz.mcpserved.desktop.avd.AvdStackController
import com.hereliesaz.mcpserved.desktop.avd.resolveBundledScriptsDir


/**
 * The desktop app window.
 *
 * Set up phone control, connect AI clients, run the computer’s own MCP server,
 * and inspect activity.
 */
fun launchGui() = application {
    var windowVisible by remember { mutableStateOf(true) }
    var indicatorReady by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val indicator = LinuxPanelIndicator.start(
            onReady = { indicatorReady = true },
            onOpen = { windowVisible = true },
            onQuit = ::exitApplication,
            onClosed = {
                indicatorReady = false
                windowVisible = true
            },
        )
        onDispose { indicator?.close() }
    }
    val state = rememberWindowState(width = 1000.dp, height = 720.dp)
    val avdController = remember {
    AvdStackController(
        scriptsDir = resolveBundledScriptsDir(),
        onLog = { line -> println("[avd-host] $line") }
    )
}

Window(
        onCloseRequest = { if (indicatorReady) windowVisible = false else exitApplication() },
        visible = windowVisible,
        title = "MCPserved",
        state = state,
        icon = painterResource("icon.png"),
    ) {
        val scope = rememberCoroutineScope()
        val controller = remember { AppController(scope) }
        DisposableEffect(Unit) { onDispose { controller.dispose() } }

        McpTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize()) {
                    Rail(controller)
                    Box(Modifier.fillMaxSize().padding(24.dp)) {
                        when (controller.selectedTab) {
                            Tab.Home -> HomeScreen(controller)
                            Tab.Devices -> DevicesScreen(controller)
                            Tab.Pair -> PairScreen(controller)
                            Tab.Hosts -> HostsScreen(controller)
                            Tab.AvdHost -> AvdHostScreen(avdController)
                            Tab.Log -> LogScreen(controller)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Rail(controller: AppController) {
    NavigationRail {
        Spacer(Modifier.height(12.dp))
        NavigationRailItem(
            selected = controller.selectedTab == Tab.Home,
            onClick = { controller.selectedTab = Tab.Home },
            icon = { Text("✦") },
            label = { Text("Set up") },
        )
        NavigationRailItem(
            selected = controller.selectedTab == Tab.Devices,
            onClick = { controller.selectedTab = Tab.Devices },
            icon = { Text("📱") },
            label = { Text("Devices") },
        )
        NavigationRailItem(
            selected = controller.selectedTab == Tab.Pair,
            onClick = { controller.selectedTab = Tab.Pair },
            icon = { Text("⧉") },
            label = { Text("Pair") },
        )
        NavigationRailItem(
            selected = controller.selectedTab == Tab.Hosts,
            onClick = { controller.selectedTab = Tab.Hosts },
            icon = { Text("⚡") },
            label = { Text("AI Hosts") },
        )
                NavigationRailItem(
            selected = controller.selectedTab == Tab.AvdHost,
            onClick = { controller.selectedTab = Tab.AvdHost },
            icon = { Text("▶") },
            label = { Text("AVD Host") },
        )
        NavigationRailItem(
            selected = controller.selectedTab == Tab.Log,
            onClick = { controller.selectedTab = Tab.Log },
            icon = { Text("▤") },
            label = { Text("Log") },
        )
    }
}

@Composable
private fun Heading(text: String, subtitle: String? = null) {
    Column {
        Text(text, style = MaterialTheme.typography.headlineSmall)
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ComputerSetup(controller: AppController) {
    var password by remember { mutableStateOf("") }
    val editable = !controller.hostActive
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Heading("This computer", "Authenticated clients need a session and explicit local grants.")
        Text("Local permissions (expire one hour after start)", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(controller.allowHostObserve, { controller.allowHostObserve = it }, enabled = editable)
            Text("List directories and read files")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(controller.allowHostShell, { controller.allowHostShell = it }, enabled = editable)
            Text("Shell: full signed-in account authority, not application-scoped")
        }
        controller.hostAccess?.let { access ->
            val session by access.state.collectAsState()
            Text(if (session == null) "No active session" else "Session active")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = controller::endHostSession, enabled = session != null) { Text("End session") }
                OutlinedButton(onClick = controller::revokeHostAccess, enabled = !editable) { Text("Revoke all") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = controller::startChatGpt, enabled = editable) { Text("Connect to ChatGPT") }
            OutlinedButton(onClick = controller::stopHost, enabled = !editable) { Text("Stop") }
        }
        if (controller.chatGptTunnel && controller.hostEndpoint != null) {
            OutlinedButton(onClick = controller::openChatGpt) { Text("Copy URL and open ChatGPT") }
            Text("In ChatGPT, add the copied URL as a custom MCP server and select OAuth.")
        }
        HorizontalDivider()
        Text("Direct HTTPS")
        OutlinedTextField(
            controller.hostBind, { controller.hostBind = it },
            label = { Text("Bind address") }, enabled = editable, singleLine = true,
        )
        OutlinedTextField(
            controller.hostPort, { controller.hostPort = it },
            label = { Text("Port") }, enabled = editable, singleLine = true,
        )
        OutlinedTextField(
            controller.hostKeystore, { controller.hostKeystore = it }, Modifier.fillMaxWidth(),
            label = { Text("PKCS#12 keystore path") }, enabled = editable, singleLine = true,
        )
        OutlinedTextField(
            password, { password = it },
            label = { Text("Keystore password") }, enabled = editable, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                controller.startHost(password)
                password = ""
            }, enabled = editable && controller.hostKeystore.isNotBlank()) { Text("Start HTTPS server") }
        }
        controller.hostError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        controller.hostEndpoint?.let { endpoint ->
            Text("MCP endpoint")
            SelectionContainer { Text(endpoint, fontFamily = FontFamily.Monospace) }
            if (!controller.chatGptTunnel) Text("Use the hostname covered by your certificate if it differs from the bind address.")
        }
        if (!editable && controller.hostEndpoint == null) Text("Starting server…")
        Text(if (controller.chatGptTunnel) "Token for OAuth consent" else "Authorization header")
        var showCredential by remember { mutableStateOf(false) }
        val credential = if (controller.chatGptTunnel) controller.hostToken else "Bearer ${controller.hostToken}"
        OutlinedButton(onClick = { showCredential = !showCredential }) { Text(if (showCredential) "Hide token" else "Show token") }
        if (showCredential) SelectionContainer { Text(credential, fontFamily = FontFamily.Monospace) }
        OutlinedButton(onClick = controller::rotateHostToken, enabled = editable) { Text("Generate new token") }
    }
}

@Composable
private fun DevicesScreen(controller: AppController) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Heading(
            "Devices",
            "Devices advertise themselves on your Wi-Fi once the app is armed. The paired key still " +
                "authenticates every connection — being discoverable is not being reachable.",
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            AssistChip(
                onClick = {},
                label = { Text(if (controller.paired) "paired: ${controller.pairedDeviceId?.take(8)}…" else "not paired") },
            )
            Spacer(Modifier.width(8.dp))
            AssistChip(
                onClick = { controller.refreshAdb() },
                label = {
                    Text(
                        when (controller.adbReady) {
                            true -> "adb: device ready"
                            false -> "adb: no device"
                            null -> "adb: checking…"
                        },
                    )
                },
            )
            Spacer(Modifier.width(8.dp))
            AssistChip(
                onClick = { controller.toggleDiscovery() },
                label = { Text(if (controller.discovering) "Wi-Fi discovery: on" else "Wi-Fi discovery: off") },
            )
        }

        Spacer(Modifier.height(16.dp))
        Text("Connection method", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Automatic", "Direct address", "Relay").forEach { method ->
                if (controller.connectionMethod == method) {
                    FilledTonalButton(onClick = {}, enabled = false) { Text(method) }
                } else {
                    OutlinedButton(onClick = { controller.connectionMethod = method; if (method == "Relay") controller.fillRelayDefaults() }, enabled = !controller.busy) { Text(method) }
                }
            }
        }
        if (controller.connectionMethod == "Direct address") {
            OutlinedTextField(controller.directHost, { controller.directHost = it },
                label = { Text("Device host or IP (IPv4 / IPv6)") }, singleLine = true,
                enabled = !controller.busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(controller.directPort, { controller.directPort = it },
                label = { Text("Control port") }, singleLine = true, enabled = !controller.busy)
        } else if (controller.connectionMethod == "Relay") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { controller.setUpRelay() }, enabled = !controller.busy && !controller.relayDeploying) {
                    Text("Set up my own relay")
                }
                if (controller.relayDeploying) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(Modifier.size(20.dp))
                }
            }
            controller.relayDeviceCode?.let {
                Text("Cloudflare sign-in code: $it", style = MaterialTheme.typography.titleMedium)
            }
            if (controller.relayStatus.isNotBlank()) Text(controller.relayStatus, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(controller.relayUrl, { controller.relayUrl = it },
                label = { Text("Relay URL (wss://…)") }, singleLine = true,
                enabled = !controller.busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(controller.relayRoom, { controller.relayRoom = it },
                label = { Text("Room token") }, singleLine = true,
                enabled = !controller.busy, visualTransformation = PasswordVisualTransformation())
        }
        if (controller.connectionMethod != "Automatic") {
            Text("Use the address or relay details configured on the paired phone. Test does not modify AI host settings.",
                style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { controller.testConnection() }, enabled = !controller.busy) {
                Text("Test connection")
            }
            if (controller.busy) {
                Spacer(Modifier.width(12.dp))
                CircularProgressIndicator(Modifier.size(20.dp))
            }
            controller.backendLabel?.let {
                Spacer(Modifier.width(12.dp))
                Text("backend: $it", style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (controller.connectionMethod != "Automatic") {
            OutlinedButton(onClick = { controller.installAll() }, enabled = !controller.busy && controller.paired) {
                Text("Use connection for AI hosts")
            }
        }

        if (controller.capabilitiesText.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Card(colors = CardDefaults.cardColors()) {
                SelectionContainer {
                    Text(
                        controller.capabilitiesText,
                        modifier = Modifier.padding(16.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Background service", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Keeps looking for the phone even when this window is closed, so a " +
                            "connection is always ready. ${controller.serviceDetail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                if (controller.serviceInstalled) {
                    OutlinedButton(onClick = { controller.removeService() }, enabled = !controller.busy) {
                        Text("Remove")
                    }
                } else {
                    FilledTonalButton(onClick = { controller.installService() }, enabled = !controller.busy) {
                        Text("Run at startup")
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text("Discovered on Wi-Fi", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))

        if (controller.devices.isEmpty()) {
            Text(
                "No devices yet. Open MCPserved on your phone, arm the service, and make sure it is on " +
                    "the same Wi-Fi network.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            controller.devices.forEach { device ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${device.host}:${device.port} · ${device.deviceId.take(12)}…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { controller.testDevice(device) }, enabled = !controller.busy) {
                            Text("Test")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(controller: AppController) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Heading(
            "Set up",
            "Serve this computer or optionally pair an Android device.",
        )

        ComputerSetup(controller)
        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))
        Heading("Android device (optional)")
        if (!controller.paired) {
            Text(
                "On the phone, open MCPserved → Desktop bridge → \"Scan the server's code\" and point it " +
                    "at this. It finishes the instant it scans, and wires your AI tools automatically.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            val qr = controller.deviceQr
            Image(
                bitmap = remember(qr) { qrImage(qr.qr) },
                contentDescription = "this computer's pairing QR",
            )
            Spacer(Modifier.height(16.dp))
            when (val status = controller.pairStatus) {
                is AppController.PairStatus.Listening -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Waiting for the phone to scan…", style = MaterialTheme.typography.bodyMedium)
                }
                is AppController.PairStatus.Failed -> Column {
                    Text("Pairing failed: ${status.message}", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { controller.regenerateDeviceQr() }) { Text("Generate a new code") }
                }
            }
            return
        }

        Text("✓ Paired with ${controller.pairedDeviceId}", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Your AI tools were wired automatically. Arm the service on the phone and they can reach it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = { controller.installAll() }) { Text("⚡  Re-wire my AI tools") }
        if (controller.hostOutcomes.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("Wired", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            controller.hostOutcomes.forEach {
                Text("• $it", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun PairScreen(controller: AppController) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Heading(
            "Pair",
            "A one-time key exchange. This machine's public key, address, and a one-time pairing " +
                "token travel together in the QR below — scanning it on the phone is the whole thing.",
        )

        if (controller.paired) {
            Spacer(Modifier.height(16.dp))
            Text("Paired with ${controller.pairedDeviceId}", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Arm the service on the phone — the desktop finds it on Wi-Fi automatically, or " +
                    "bridges over adb.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = { controller.unpair() }) { Text("Unpair") }
            return
        }

        Text(
            "On the phone, open MCPserved → Desktop bridge → \"Scan the server's code\" and point it " +
                "at the QR below. Pairing finishes the moment it scans — nothing to type, nothing to " +
                "send back.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(16.dp))

        val qr = controller.deviceQr
        Image(
            bitmap = remember(qr) { qrImage(qr.qr) },
            contentDescription = "this computer's pairing QR",
        )
        Spacer(Modifier.height(16.dp))

        when (val status = controller.pairStatus) {
            is AppController.PairStatus.Listening -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(12.dp))
                Text("Waiting for the phone to scan…", style = MaterialTheme.typography.bodyMedium)
            }
            is AppController.PairStatus.Failed -> Column {
                Text("Pairing failed: ${status.message}", color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { controller.regenerateDeviceQr() }) { Text("Generate a new code") }
            }
        }
    }
}

@Composable
private fun HostsScreen(controller: AppController) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Heading(
            "AI Hosts",
            "One click wires this server into an AI client's config, pointed at this app in stdio mode. " +
                "No file editing.",
        )

        Button(onClick = { controller.installAll() }) {
            Text("⚡  Connect all popular AIs")
        }
        Spacer(Modifier.height(16.dp))

        HostRow("Claude Code", "Registered via the claude CLI (user scope).") { controller.installClaudeCode() }
        Hosts.targets.forEach { target ->
            HostRow(target.label, target.note) { controller.installHost(target) }
        }

        if (controller.hostOutcomes.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("Results", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            controller.hostOutcomes.forEach {
                Text("• $it", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun HostRow(label: String, note: String?, onInstall: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                if (note != null) {
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FilledTonalButton(onClick = onInstall) { Text("Install") }
        }
    }
}

@Composable
private fun LogScreen(controller: AppController) {
    Column(Modifier.fillMaxSize()) {
        Heading("Log")
        val access = controller.hostAccess
        val localEntries = if (access != null) { val entries by access.entries.collectAsState(); entries } else emptyList()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(localEntries) { entry ->
                Text(
                    "${java.time.Instant.ofEpochMilli(entry.atEpochMs)}  ${entry.label}  " +
                        (if (entry.denied) "DENIED" else if (entry.ok) "OK" else "FAILED"),
                    color = if (entry.denied || !entry.ok) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            items(controller.logLines) { line ->
                Text(
                    line,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}
