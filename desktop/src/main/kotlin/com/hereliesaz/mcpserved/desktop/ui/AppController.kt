package com.hereliesaz.mcpserved.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hereliesaz.mcpserved.desktop.adb.Adb
import com.hereliesaz.mcpserved.desktop.cloudflare.CloudflareOAuth
import com.hereliesaz.mcpserved.desktop.cloudflare.NodeRuntime
import com.hereliesaz.mcpserved.desktop.cloudflare.RestRelayDeployer
import com.hereliesaz.mcpserved.desktop.cloudflare.RelayDeployer
import com.hereliesaz.mcpserved.desktop.cloudflare.RelaySettings
import com.hereliesaz.mcpserved.desktop.cloudflare.WranglerRunner
import com.hereliesaz.mcpserved.desktop.config.ConfigStore
import com.hereliesaz.mcpserved.desktop.crypto.Crypto
import com.hereliesaz.mcpserved.desktop.discovery.DesktopAdvertiser
import com.hereliesaz.mcpserved.desktop.discovery.DeviceDiscovery
import com.hereliesaz.mcpserved.desktop.discovery.DiscoveredDevice
import com.hereliesaz.mcpserved.desktop.hosts.Hosts
import com.hereliesaz.mcpserved.desktop.mcp.HostMcp
import com.hereliesaz.mcpserved.desktop.mcp.HostAccess
import com.hereliesaz.mcpserved.desktop.mcp.McpServer
import com.hereliesaz.mcpserved.desktop.net.AppLink
import com.hereliesaz.mcpserved.desktop.net.Target
import com.hereliesaz.mcpserved.desktop.net.boolOr
import com.hereliesaz.mcpserved.desktop.net.isOk
import com.hereliesaz.mcpserved.desktop.pair.PairingFlow
import com.hereliesaz.mcpserved.desktop.pair.PairingResponder
import com.hereliesaz.mcpserved.desktop.service.ServiceInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI
import java.nio.file.Path
import java.security.SecureRandom
import java.util.HexFormat

enum class Tab(val label: String) {
    Home("Set up"),
    Devices("Devices"),
    Pair("Pair"),
    Hosts("AI Hosts"),
    AvdHost("AVD Host"),
    Log("Log"),
}

/**
 * Holds the desktop app's observable state and the actions the screens invoke.
 *
 * Every action that touches the network or the device runs off the UI thread on
 * [Dispatchers.IO]; results are marshalled back to the Swing main thread before
 * touching Compose state, which keeps discovery callbacks (fired from JmDNS
 * threads) from mutating state under recomposition.
 */
class AppController(private val scope: CoroutineScope) {

    var selectedTab by mutableStateOf(Tab.Home)

    var hostBind by mutableStateOf("127.0.0.1")
    var hostPort by mutableStateOf("8792")
    var hostKeystore by mutableStateOf("")
    var hostToken by mutableStateOf(newHostToken())
        private set
    var hostActive by mutableStateOf(false)
        private set
    var hostEndpoint by mutableStateOf<String?>(null)
        private set
    var chatGptTunnel by mutableStateOf(false)
        private set
    var hostError by mutableStateOf<String?>(null)
        private set
    private var hostJob: Job? = null
    var allowHostObserve by mutableStateOf(false)
    var allowHostShell by mutableStateOf(false)
    internal var hostAccess by mutableStateOf<HostAccess?>(null)
        private set

    /** Snapshot explicit grants for a new listener, never for an existing one. */
    private fun newHostAccess(): HostAccess = HostAccess(buildSet {
        if (allowHostObserve) add(HostAccess.Scope.OBSERVE)
        if (allowHostShell) add(HostAccess.Scope.SHELL)
    }).also { hostAccess = it }

    /** End a session without recreating grants. */
    fun endHostSession() { hostAccess?.end() }

    /** Revoke all authority and close the listener and tunnel. */
    fun revokeHostAccess() {
        stopHost()
    }

    /** Rotate the credential for the next desktop listener session. */
    fun rotateHostToken() {
        if (!hostActive) hostToken = newHostToken()
    }

    private fun newHostToken(): String =
        HexFormat.of().formatHex(ByteArray(32).also { SecureRandom().nextBytes(it) })

    /** Start the host listener on the IO dispatcher and close it when stopped. */
    fun startHost(password: String) {
        if (hostActive) return
        val bind = hostBind.trim()
        val port = hostPort.toIntOrNull()
        val keyStore = hostKeystore.trim()
        val token = hostToken
        hostError = null
        if (bind.isEmpty() || port == null || port !in 1..65535 || keyStore.isEmpty()) {
            hostError = "Enter a bind address, valid port, and PKCS#12 keystore path."
            return
        }
        val access = newHostAccess()
        hostActive = true
        hostJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(Dispatchers.IO) {
                    HostMcp.open(bind, port, Path.of(keyStore), password.toCharArray(), token, access).use { server ->
                        val urlHost = if (bind.contains(':') && !bind.startsWith('[')) "[$bind]" else bind
                        onMain { hostEndpoint = "https://$urlHost:${server.port()}/mcp" }
                        awaitCancellation()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hostError = e.message ?: "Could not start the desktop server."
            } finally {
                access.close()
                allowHostObserve = false
                allowHostShell = false
                hostEndpoint = null
                hostActive = false
            }
        }
    }

    /** Start the TLS tunnel, then hand the connector URL to ChatGPT. */
    fun startChatGpt() {
        if (hostActive) return
        val access = newHostAccess()
        hostActive = true
        chatGptTunnel = true
        hostError = null
        val token = hostToken
        hostJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                runInterruptible(Dispatchers.IO) {
                    HostMcp.connectChatGpt(token, access) { endpoint, _ ->
                        scope.launch {
                            if (hostJob?.isActive == true) {
                                hostEndpoint = endpoint
                                openChatGpt()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hostError = e.message ?: "Could not start the ChatGPT tunnel."
            } finally {
                access.close()
                allowHostObserve = false
                allowHostShell = false
                hostEndpoint = null
                chatGptTunnel = false
                hostActive = false
            }
        }
    }

    /** Copy only the connector URL and open ChatGPT's Plugins page. */
    fun openChatGpt() {
        val endpoint = hostEndpoint?.takeIf { chatGptTunnel } ?: return
        try {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(endpoint), null)
            Desktop.getDesktop().browse(URI("https://chatgpt.com/plugins"))
        } catch (_: Exception) {
            hostError = "Open chatgpt.com/plugins and copy the MCP endpoint shown here."
        }
    }

    /** Stop accepting MCP requests and release the listener. */
    fun stopHost() {
        hostAccess?.revoke()
        allowHostObserve = false
        allowHostShell = false
        hostJob?.cancel()
    }

    private val discovery = DeviceDiscovery()
    private val advertiser = DesktopAdvertiser().also { it.start() }
    val devices = mutableStateListOf<DiscoveredDevice>()
    var discovering by mutableStateOf(false)
        private set

    var connectionMethod by mutableStateOf("Automatic")
    var directHost by mutableStateOf("")
    var directPort by mutableStateOf(ConfigStore.DEFAULT_PORT.toString())
    var relayUrl by mutableStateOf("")
    var relayRoom by mutableStateOf("")
    var relayStatus by mutableStateOf("")
        private set
    var relayDeviceCode by mutableStateOf<String?>(null)
        private set
    var relayDeploying by mutableStateOf(false)
        private set

    /** The room this pairing implies; the same value the phone computes on its own. */
    private fun derivedRelayRoom(): String? = ConfigStore.tryLoad()?.let {
        Crypto.relayRoom(it.serverPrivateKey, it.devicePublicKey, RelaySettings.load()?.epoch ?: 0)
    }

    /** Pre-fills the relay fields from what Set up relay saved and from the pairing. */
    fun fillRelayDefaults() {
        if (relayUrl.isBlank()) RelaySettings.load()?.let { relayUrl = it.url }
        if (relayRoom.isBlank()) derivedRelayRoom()?.let { relayRoom = it }
    }

    /**
     * Deploys the relay to the user's own Cloudflare account: gets Node if the machine has
     * none, has the user approve a Cloudflare sign-in in the browser, uploads the bundled
     * Worker, then saves the address and fills the fields. No token or room to copy.
     */
    fun setUpRelay() {
        if (relayDeploying) return
        scope.launch {
            onMain { relayDeploying = true; relayDeviceCode = null; relayStatus = "Starting…" }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val workerJs = { javaClass.getResource("/relay/worker.js")!!.readText() }
                    val status = { msg: String -> scope.launch { onMain { relayStatus = msg } }; Unit }
                    val oauth = CloudflareOAuth()
                    if (oauth.available) {
                        // One click: MCPserved's own OAuth client, then the REST API. No Node.
                        status("Approve MCPserved in the browser window that just opened.")
                        val token = oauth.signIn(openBrowser = { uri -> Desktop.getDesktop().browse(uri) })
                        RestRelayDeployer(workerSource = workerJs).deploy(token.accessToken, onStatus = status)
                    } else {
                        // No registered client in this build: Cloudflare's wrangler sign-in instead.
                        val tooling = NodeRuntime().ensure { msg -> status(msg) }
                        RelayDeployer(WranglerRunner(tooling), workerJs).deploy(
                            onStatus = status,
                            onDeviceCode = { _, code -> scope.launch { onMain { relayDeviceCode = code } } },
                        )
                    }
                }.getOrElse { RelayDeployer.Result.Failure(it.message ?: "Relay setup failed.") }
            }
            onMain {
                relayDeploying = false
                relayDeviceCode = null
                when (result) {
                    is RelayDeployer.Result.Success -> {
                        RelaySettings.save(RelaySettings(result.wssUrl, RelaySettings.load()?.epoch ?: 0))
                        relayUrl = result.wssUrl
                        derivedRelayRoom()?.let { relayRoom = it }
                        // A QR already on screen predates the relay; show the one that carries it,
                        // keeping the same pending identity so the listener stays valid.
                        if (!paired) deviceQr = PairingFlow.withRelay(deviceQr, result.wssUrl)
                        relayStatus = "Relay ready: ${result.wssUrl}"
                    }
                    is RelayDeployer.Result.Failure -> relayStatus = result.message
                }
            }
        }
    }

    /** A selected transport is explicit; no alternate backend is substituted on failure. */
    private fun selectedLaunch(): Hosts.Launch {
        val launch = Hosts.stdioLaunch()
        if (connectionMethod == "Automatic") return launch
        val env = launch.env - setOf("MCPSERVED_HOST", "MCPSERVED_PORT", "MCPSERVED_RELAY_URL", "MCPSERVED_RELAY_ROOM")
        check(ConfigStore.tryLoadForBackend() != null) { "Pair the device before selecting a remote connection." }
        val selected = if (connectionMethod == "Direct address") {
            val host = directHost.trim()
            val port = directPort.toIntOrNull()
            require(host.isNotBlank() && host.none { it.isWhitespace() || it in "/?#@" } && port != null && port in 1..65535) {
                "Enter a device host and a valid control port."
            }
            mapOf("MCPSERVED_MODE" to "app", "MCPSERVED_HOST" to host, "MCPSERVED_PORT" to port.toString())
        } else {
            val url = runCatching { URI(relayUrl.trim()) }.getOrNull()
                ?: error("Enter a secure relay URL (wss://…).")
            require(url.scheme == "wss" && url.host != null && url.userInfo == null && url.query == null && url.fragment == null) {
                "Enter a secure relay URL (wss://…)."
            }
            // Derived from the pairing when the field was never filled (e.g. relay set up before pairing).
            val room = relayRoom.trim().ifBlank { derivedRelayRoom().orEmpty() }
            require(room.matches(Regex("[A-Za-z0-9_-]+"))) { "Enter the relay room token." }
            mapOf("MCPSERVED_MODE" to "relay", "MCPSERVED_RELAY_URL" to url.toString(), "MCPSERVED_RELAY_ROOM" to room)
        }
        return launch.copy(env = env + selected)
    }

    var paired by mutableStateOf(ConfigStore.isPaired)
        private set
    var pairedDeviceId by mutableStateOf(ConfigStore.tryLoad()?.deviceId)
        private set

    var adbReady by mutableStateOf<Boolean?>(null)
        private set
    var backendLabel by mutableStateOf<String?>(null)
        private set
    var capabilitiesText by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set

    /** Live status of the automatic exchange for whatever [deviceQr] is showing. */
    sealed class PairStatus {
        data object Listening : PairStatus()
        data class Failed(val message: String) : PairStatus()
    }

    var pairStatus by mutableStateOf<PairStatus>(PairStatus.Listening)
        private set

    private val pairingResponder = PairingResponder()

    /**
     * This machine's own pairing QR — generated, and immediately listened
     * for, the moment [AppController] is constructed. There is no second
     * step: the instant the phone's camera reads it, [pairingResponder]
     * hears the phone's public key come back over the LAN, authenticated by
     * the token the QR already carried, and the exchange finishes with no
     * further action from the operator.
     */
    var deviceQr by mutableStateOf(PairingFlow.startPairing())
        private set

    /** Mints a fresh identity and starts listening for it again. */
    fun regenerateDeviceQr() {
        deviceQr = PairingFlow.startPairing()
        listenForPairing()
    }

    private fun listenForPairing() {
        val identity = deviceQr
        pairStatus = PairStatus.Listening
        pairingResponder.listen(identity.token) { result -> handlePairResult(identity, result) }
    }

    private fun handlePairResult(identity: PairingFlow.Identity, result: kotlin.Result<PairingResponder.Submission>) {
        scope.launch {
            onMain {
                result.onSuccess { submission ->
                    val outcome = PairingFlow.completeAuto(identity, submission)
                    paired = true
                    pairedDeviceId = outcome.deviceId
                    fillRelayDefaults()
                    log("paired with ${outcome.deviceId}")
                    // One tap end to end: wiring the AI hosts is the whole
                    // remaining step, so do it automatically the moment pairing
                    // completes — no separate trip to the AI Hosts tab.
                    installAll()
                }.onFailure { e ->
                    pairStatus = PairStatus.Failed(e.message ?: "pairing failed")
                    log("pairing failed: ${e.message}")
                }
            }
        }
    }

    val hostOutcomes = mutableStateListOf<String>()
    val logLines = mutableStateListOf<String>()

    var serviceInstalled by mutableStateOf(false)
        private set
    var serviceDetail by mutableStateOf("checking…")
        private set

    init {
        toggleDiscovery(true)
        scope.launch { refreshAdb() }
        refreshService()
        if (!paired) listenForPairing()
    }

    private suspend fun onMain(block: () -> Unit) = withContext(Dispatchers.Main) { block() }

    private fun log(message: String) {
        scope.launch {
            onMain {
                logLines.add(0, message)
                while (logLines.size > 400) logLines.removeAt(logLines.size - 1)
            }
        }
    }

    fun toggleDiscovery(on: Boolean = !discovering) {
        if (on == discovering) return
        if (on) {
            discovery.start { scope.launch { syncDevices() } }
            discovering = true
            log("discovery started — browsing ${DeviceDiscovery.SERVICE_TYPE}")
        } else {
            discovery.stop()
            discovering = false
            devices.clear()
            log("discovery stopped")
        }
    }

    private suspend fun syncDevices() {
        val snapshot = discovery.snapshot()
        onMain {
            devices.clear()
            devices.addAll(snapshot)
        }
    }

    fun refreshAdb() {
        scope.launch {
            val ready = withContext(Dispatchers.IO) { Adb.ready() }
            onMain { adbReady = ready }
        }
    }

    /** Probe the best available backend and surface its capability report. */
    fun testConnection() {
        scope.launch {
            onMain { busy = true; capabilitiesText = "connecting…" }
            val launch = runCatching { selectedLaunch() }.getOrElse {
                capabilitiesText = "error: ${it.message ?: "Invalid connection settings"}"; backendLabel = "none"; busy = false
                return@launch
            }
            val (label, text) = withContext(Dispatchers.IO) {
                try {
                    val link = McpServer.chooseLink(launch.env)
                    try {
                        val caps = link.send(buildJsonObject { put("op", JsonPrimitive("capabilities")) }, 8_000)
                        if (!caps.isOk()) {
                            link.label to "error: ${caps["error"]?.let { (it as? JsonPrimitive)?.content } ?: "unreachable"}"
                        } else {
                            val capList = (caps["caps"] as? JsonArray)?.joinToString(", ") { (it as JsonPrimitive).content } ?: ""
                            link.label to buildString {
                                appendLine("accessibility: ${if (caps.boolOr("a11y", false)) "connected" else "NOT CONNECTED"}")
                                appendLine("root: ${caps.boolOr("root", false)}")
                                appendLine("shizuku: ${caps.boolOr("shizuku", false)}")
                                append("capabilities: $capList")
                            }
                        }
                    } finally {
                        link.close()
                    }
                } catch (e: Exception) {
                    "none" to "error: ${e.message}"
                }
            }
            onMain {
                backendLabel = label
                capabilitiesText = text
                busy = false
            }
            log("tested backend $label")
        }
    }

    /** Probe one discovered device directly over its advertised LAN address. */
    fun testDevice(device: DiscoveredDevice) {
        val config = ConfigStore.tryLoad()
        if (config == null) {
            log("not paired — pair with the device before connecting")
            selectedTab = Tab.Pair
            return
        }
        scope.launch {
            onMain { busy = true }
            val text = withContext(Dispatchers.IO) {
                val link = AppLink(config, Target.lan(device.host, device.port))
                try {
                    val caps = link.send(buildJsonObject { put("op", JsonPrimitive("capabilities")) }, 6_000)
                    if (caps.isOk()) "reachable at ${device.host}:${device.port}" else "unreachable: ${caps["error"]}"
                } catch (e: Exception) {
                    "error: ${e.message}"
                } finally {
                    link.close()
                }
            }
            onMain { busy = false }
            log("device ${device.name}: $text")
        }
    }

    fun unpair() {
        ConfigStore.clear()
        paired = false
        pairedDeviceId = null
        connectionMethod = "Automatic"
        directHost = ""; relayUrl = ""; relayRoom = ""
        regenerateDeviceQr()
        log("unpaired — device keys discarded")
    }

    fun installHost(target: Hosts.Target) {
        scope.launch {
            val launch = runCatching { selectedLaunch() }.getOrElse { record("Connection settings: ${it.message}"); return@launch }
            val outcome = withContext(Dispatchers.IO) { Hosts.install(target, launch) }
            onMain { record(describe(outcome)) }
        }
    }

    fun installClaudeCode() {
        scope.launch {
            val launch = runCatching { selectedLaunch() }.getOrElse { record("Connection settings: ${it.message}"); return@launch }
            val outcome = withContext(Dispatchers.IO) { Hosts.installClaudeCode(launch) }
            onMain { record(describe(outcome)) }
        }
    }

    fun installAll() {
        installClaudeCode()
        Hosts.targets.forEach { installHost(it) }
    }

    private fun record(line: String) {
        hostOutcomes.add(0, line)
        log(line)
    }

    private fun describe(o: Hosts.Outcome): String = when (o) {
        is Hosts.Outcome.Written -> "${o.label}: ${if (o.updated) "updated" else "added"} → ${o.path}"
        is Hosts.Outcome.Blocked -> "${o.label}: config is not plain JSON — open it and paste the snippet manually"
        is Hosts.Outcome.Unavailable -> "${o.label}: not available on this OS"
        is Hosts.Outcome.External -> "${o.label}: ${o.message}"
    }

    fun refreshService() {
        scope.launch {
            val status = withContext(Dispatchers.IO) { ServiceInstaller.status() }
            onMain { serviceInstalled = status.installed; serviceDetail = status.detail }
        }
    }

    fun installService() {
        scope.launch {
            onMain { busy = true }
            val msg = withContext(Dispatchers.IO) { ServiceInstaller.install() }
            onMain { busy = false }
            log("service: $msg")
            refreshService()
        }
    }

    fun removeService() {
        scope.launch {
            onMain { busy = true }
            val msg = withContext(Dispatchers.IO) { ServiceInstaller.uninstall() }
            onMain { busy = false }
            log("service: $msg")
            refreshService()
        }
    }

    fun dispose() {
        stopHost()
        discovery.stop()
        advertiser.stop()
        pairingResponder.stop()
    }
}
