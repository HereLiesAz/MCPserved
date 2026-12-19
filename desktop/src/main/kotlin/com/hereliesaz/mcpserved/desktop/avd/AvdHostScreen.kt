package com.hereliesaz.mcpserved.desktop.avd

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.io.File
import java.net.URI

fun resolveBundledScriptsDir(repoFallback: File = File(System.getProperty("user.dir"), "scripts")): File {
    val resourcesPath = System.getProperty("compose.application.resources.dir")
    if (!resourcesPath.isNullOrBlank()) {
        val bundled = File(resourcesPath)
        if (bundled.isDirectory) return bundled
    }
    return repoFallback
}

@Composable
fun AvdHostScreen(controller: AvdStackController) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var tunnelMode by remember { mutableStateOf(TunnelOption.FUNNEL) }
    var dualSlot by remember { mutableStateOf(true) }
    var mcpMode by remember { mutableStateOf("adb") }
    var appA by remember { mutableStateOf("") }
    var appB by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("AVD Host", style = MaterialTheme.typography.headlineSmall)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TunnelOption.entries.forEach { option ->
                FilterChip(
                    selected = tunnelMode == option,
                    onClick = { tunnelMode = option },
                    label = { Text(option.cliValue) },
                    enabled = !state.running
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("adb", "auto", "app").forEach { mode ->
                FilterChip(
                    selected = mcpMode == mode,
                    onClick = { mcpMode = mode },
                    label = { Text("mode: $mode") },
                    enabled = !state.running
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Dual AVD (emulator-5554 + emulator-5556)")
            Switch(
                checked = dualSlot,
                onCheckedChange = { dualSlot = it },
                enabled = !state.running
            )
        }

        OutlinedTextField(
            value = appA,
            onValueChange = { appA = it },
            label = { Text("Slot A .apk / .aab (optional)") },
            singleLine = true,
            enabled = !state.running,
            modifier = Modifier.fillMaxWidth()
        )

        if (dualSlot) {
            OutlinedTextField(
                value = appB,
                onValueChange = { appB = it },
                label = { Text("Slot B .apk / .aab (optional)") },
                singleLine = true,
                enabled = !state.running,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = !state.running,
                onClick = {
                    val cfg = AvdStackConfig(
                        tunnelMode = tunnelMode,
                        dualSlot = dualSlot,
                        mode = mcpMode,
                        appA = appA.trim(),
                        appB = appB.trim()
                    )
                    scope.launch { controller.start(cfg) }
                }
            ) {
                Text("Start Stack")
            }

            OutlinedButton(
                enabled = state.running,
                onClick = { controller.stop() }
            ) {
                Text("Stop Stack")
            }
        }

        state.lastError?.let { err ->
            Text("Error: $err", color = MaterialTheme.colorScheme.error)
        }

        if (state.slotAUrl.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("Slot A MCP: ${state.slotAUrl}")
            if (dualSlot && state.slotBUrl.isNotBlank()) {
                Text("Slot B MCP: ${state.slotBUrl}")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val env = controller.readSessionEnv()
                    val text = buildString {
                        appendLine("ANDROID_MCP_URL=${env["ANDROID_MCP_URL"].orEmpty()}")
                        appendLine("ANDROID_MCP_API_KEY=${env["ANDROID_MCP_API_KEY"].orEmpty()}")
                        if (dualSlot) {
                            appendLine("ANDROID_MCP_URL_B=${env["ANDROID_MCP_URL_B"].orEmpty()}")
                            appendLine("ANDROID_MCP_API_KEY_B=${env["ANDROID_MCP_API_KEY_B"].orEmpty()}")
                        }
                    }.trim()
                    clipboard.setText(AnnotatedString(text))
                }) {
                    Text("Copy Agent Env")
                }

                OutlinedButton(onClick = {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().browse(URI(state.previewAUrl))
                    }
                }) {
                    Text("Open Preview A")
                }

                if (dualSlot) {
                    OutlinedButton(onClick = {
                        if (Desktop.isDesktopSupported()) {
                            Desktop.getDesktop().browse(URI(state.previewBUrl))
                        }
                    }) {
                        Text("Open Preview B")
                    }
                }
            }
        }
    }
}
