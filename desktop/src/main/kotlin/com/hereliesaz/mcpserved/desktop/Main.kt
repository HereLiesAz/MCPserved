package com.hereliesaz.mcpserved.desktop

import com.hereliesaz.mcpserved.desktop.hosts.Hosts
import com.hereliesaz.mcpserved.desktop.mcp.HostMcp
import com.hereliesaz.mcpserved.desktop.mcp.HostTunnel
import com.hereliesaz.mcpserved.desktop.mcp.McpServer
import com.hereliesaz.mcpserved.desktop.pair.PairingFlow
import com.hereliesaz.mcpserved.desktop.service.ServiceDaemon
import com.hereliesaz.mcpserved.desktop.service.ServiceInstaller
import com.hereliesaz.mcpserved.desktop.ui.launchGui
import kotlin.system.exitProcess

/**
 * One binary, two personalities.
 *
 * Launched with no arguments — the way a user double-clicks the installed app —
 * it opens the Compose desktop window for pairing, discovery, and one-click host
 * setup. Launched with `stdio`, it becomes the headless MCP server an AI host
 * spawns as a subprocess and speaks to over stdin/stdout. The `pair` and
 * `install` verbs cover the same ground from a terminal for the scriptable case.
 *
 * The stdio branch must return before anything touches Compose or AWT, so an MCP
 * host that spawns this process never accidentally brings up a window.
 */
fun main(args: Array<String>) {
    if (args.isEmpty()) {
        CrashReport.guarded { launchGui() }
        return
    }
    try {
        when (args.first().lowercase()) {
            "stdio", "serve" -> McpServer.run()
            "host" -> cliHost(args.drop(1))
            "service" -> cliService(args.drop(1))
            "pair" -> cliPair()
            "install" -> cliInstall(args.drop(1))
            "--help", "-h", "help" -> printUsage()
            else -> {
                System.err.println("unknown command: ${args.first()}")
                printUsage()
            }
        }
    } catch (t: Throwable) {
        t.printStackTrace(System.err)
        exitProcess(1)
    }
}

/** Exposes the HTTPS listener and its separate native service registration. */
private fun cliHost(rest: List<String>) {
    when (rest) {
        emptyList<String>() -> HostMcp.run()
        listOf("tunnel") -> HostMcp.runTunnel()
        listOf("tunnel", "check") -> println(HostTunnel.checkBundledBinary())
        listOf("tunnel", "check-live") -> HostMcp.checkQuickTunnel()
        listOf("service", "install") -> HostMcp.installService()
        listOf("service", "run") -> HostMcp.runService()
        listOf("service", "status") -> println(ServiceInstaller.hostStatus())
        listOf("service", "uninstall") -> ServiceInstaller.uninstallHost()
        else -> error("Usage: mcpserved host [tunnel [check|check-live]|service install|status|uninstall]")
    }
}

/**
 * `service` with no argument runs the always-on discovery daemon in the
 * foreground (this is what the OS service manager launches). The sub-verbs
 * register or remove that daemon as a per-user OS service.
 */
private fun cliService(rest: List<String>) {
    when (rest.firstOrNull()?.lowercase()) {
        null, "run" -> ServiceDaemon.run()
        "install", "enable" -> println(ServiceInstaller.install())
        "uninstall", "remove", "disable" -> println(ServiceInstaller.uninstall())
        "status" -> {
            val s = ServiceInstaller.status()
            println(if (s.installed) "installed — ${s.detail}" else "not installed")
        }
        else -> System.err.println("unknown service command: ${rest.first()}")
    }
}

private fun printUsage() {
    println(
        """
        MCPserved desktop — connect an AI host to this computer or an authorized Android device.

        Usage:
          mcpserved                  open the desktop app (pairing, discovery, host setup)
          mcpserved stdio            run as an MCP server over stdio (what AI hosts launch)
          mcpserved host             serve local machine tools over HTTPS
          mcpserved host tunnel      run a temporary HTTPS tunnel with ChatGPT OAuth
          mcpserved host tunnel check  verify the installed tunnel helper without connecting
          mcpserved host tunnel check-live  provision a temporary inert tunnel and verify HTTPS authentication
          mcpserved host service install|status|uninstall  manage the per-user HTTPS service
          mcpserved service          run the always-on discovery daemon in the foreground
          mcpserved service install  register the daemon as a per-user OS service
          mcpserved service status   report whether the service is installed
          mcpserved pair             pair with a device from the terminal
          mcpserved install [ids]    register with AI hosts (default: all detected)

        Hosts: ${Hosts.targets.joinToString(", ") { it.id }}, claude-code
        """.trimIndent(),
    )
}

/** Terminal pairing: paste the device payload, get the reply string back. */
private fun cliPair() {
    println("Open MCPserved on the device, go to Pair, and paste the string under its QR code:")
    val payload = readlnOrNull()?.trim().orEmpty()
    try {
        val identity = PairingFlow.startPairing()
        val result = PairingFlow.completeWithPayload(payload, identity.keyPair)
        println("\nPaired with ${result.deviceId}.")
        println("Now scan this back on the device to complete the exchange:\n")
        println(result.reply)
    } catch (e: Exception) {
        System.err.println("pairing failed: ${e.message}")
    }
}

/** Terminal host registration. */
private fun cliInstall(ids: List<String>) {
    val chosen = if (ids.isEmpty() || ids.contains("--all")) {
        listOf("claude-code") + Hosts.targets.map { it.id }
    } else {
        ids
    }
    for (id in chosen) {
        if (id == "claude-code") {
            println("  ${describe(Hosts.installClaudeCode())}")
            continue
        }
        val target = Hosts.targets.firstOrNull { it.id == id }
        if (target == null) {
            println("  $id — unknown host")
            continue
        }
        println("  ${describe(Hosts.install(target))}")
    }
}

private fun describe(o: Hosts.Outcome): String = when (o) {
    is Hosts.Outcome.Written -> "${o.label}: ${if (o.updated) "updated" else "added"} ${o.path}"
    is Hosts.Outcome.Blocked -> "${o.label}: ${o.path} is not plain JSON — paste manually:\n${o.snippet}"
    is Hosts.Outcome.Unavailable -> "${o.label}: not available on this OS"
    is Hosts.Outcome.External -> "${o.label}: ${o.message}"
}
