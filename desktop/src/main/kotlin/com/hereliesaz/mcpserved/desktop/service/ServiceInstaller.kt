package com.hereliesaz.mcpserved.desktop.service

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64

/**
 * Installs the [ServiceDaemon] as an OS-managed background service, so the
 * desktop is always looking for the phone without anyone leaving the app open.
 *
 * Each platform has its own idiom and this uses the least-privilege, per-user one
 * on each: a systemd **user** unit on Linux, a launchd **LaunchAgent** on macOS,
 * and the current-user **Run** key on Windows. None of them needs root, and all
 * of them survive a reboot and restart the daemon if it dies.
 */
object ServiceInstaller {

    private const val LABEL = "com.hereliesaz.mcpserved"
    private const val UNIT = "mcpserved.service"

    private val os = System.getProperty("os.name").lowercase()
    private val isMac = os.contains("mac")
    private val isWindows = os.contains("win")
    private fun home(): Path = Path.of(System.getProperty("user.home"))

    data class Status(val installed: Boolean, val detail: String)

    /** This running executable — the jpackage launcher once installed. */
    private fun self(): String = ProcessHandle.current().info().command().orElse("mcpserved")

    /** [self] quoted for a systemd `ExecStart=` line (spaces, quotes, backslashes and `%` specifiers). */
    private fun selfForSystemd(): String =
        "\"" + self().replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%") + "\""

    /** [self] escaped for an XML `<string>` element in a launchd plist. */
    private fun selfForXml(): String =
        self().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private data class Exec(val code: Int, val output: String)

    private fun run(vararg cmd: String): Exec = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        Exec(p.waitFor(), out)
    } catch (e: Exception) {
        Exec(-1, e.message ?: e.toString())
    }

    // ---- install ----------------------------------------------------------

    fun install(): String = when {
        isWindows -> installWindows()
        isMac -> installMac()
        else -> installLinux()
    }

    fun uninstall(): String = when {
        isWindows -> uninstallWindows()
        isMac -> uninstallMac()
        else -> uninstallLinux()
    }

    fun status(): Status = when {
        isWindows -> statusWindows()
        isMac -> statusMac()
        else -> statusLinux()
    }

    private const val HOST_UNIT = "mcpserved-host.service"
    private const val HOST_JOB = "MCPserved HTTPS host"
    private const val HOST_LABEL = "com.hereliesaz.mcpserved.host"
    private val privateFileMode = PosixFilePermissions.fromString("rw-------")

    private fun hostConfigPath() = home().resolve(".config/mcpserved/host-service.json")
    private fun hostUnitPath() = home().resolve(".config/systemd/user/$HOST_UNIT")
    private fun hostAgentPath() = home().resolve("Library/LaunchAgents/$HOST_LABEL.plist")

    /** Store the HTTPS settings and register the separate signed-in-user service. */
    internal fun installHost(config: String) {
        writeHostConfig(config)
        when {
            isWindows -> {
                val launcher = self().replace("'", "''")
                val script = """
                    ${'$'}ErrorActionPreference = 'Stop'
                    ${'$'}user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
                    ${'$'}action = New-ScheduledTaskAction -Execute '$launcher' -Argument 'host service run'
                    ${'$'}trigger = New-ScheduledTaskTrigger -AtLogOn -User ${'$'}user
                    ${'$'}principal = New-ScheduledTaskPrincipal -UserId ${'$'}user -LogonType Interactive -RunLevel Limited
                    ${'$'}settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) `
                        -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
                    if (Get-ScheduledTask -TaskName '$HOST_JOB' -ErrorAction SilentlyContinue) {
                        Stop-ScheduledTask -TaskName '$HOST_JOB'
                    }
                    Register-ScheduledTask -TaskName '$HOST_JOB' -Action ${'$'}action -Trigger ${'$'}trigger `
                        -Principal ${'$'}principal -Settings ${'$'}settings -Force | Out-Null
                    Start-ScheduledTask -TaskName '$HOST_JOB'
                """.trimIndent()
                requireSuccess(*windowsPowerShell(script))
            }
            isMac -> {
                val path = hostAgentPath()
                run("launchctl", "unload", "-w", path.toString())
                Files.createDirectories(path.parent)
                Files.writeString(path, """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                    <plist version="1.0"><dict>
                      <key>Label</key><string>$HOST_LABEL</string>
                      <key>ProgramArguments</key><array>
                        <string>${selfForXml()}</string><string>host</string><string>service</string><string>run</string>
                      </array>
                      <key>RunAtLoad</key><true/>
                      <key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict>
                      <key>ThrottleInterval</key><integer>10</integer>
                    </dict></plist>
                """.trimIndent() + "\n")
                requireSuccess("launchctl", "load", "-w", path.toString())
            }
            else -> {
                val path = hostUnitPath()
                Files.createDirectories(path.parent)
                Files.writeString(path, """
                    [Unit]
                    Description=MCPserved HTTPS computer host

                    [Service]
                    ExecStart=${selfForSystemd()} host service run
                    Restart=on-failure
                    RestartSec=5

                    [Install]
                    WantedBy=default.target
                """.trimIndent() + "\n")
                requireSuccess("systemctl", "--user", "daemon-reload")
                requireSuccess("systemctl", "--user", "enable", HOST_UNIT)
                requireSuccess("systemctl", "--user", "restart", HOST_UNIT)
            }
        }
    }

    /** Stop the HTTPS service and remove its registration and stored credentials. */
    internal fun uninstallHost() {
        when {
            isWindows -> if (run("schtasks", "/Query", "/TN", HOST_JOB).code == 0) {
                run("schtasks", "/End", "/TN", HOST_JOB)
                requireSuccess("schtasks", "/Delete", "/TN", HOST_JOB, "/F")
            }
            isMac -> {
                val path = hostAgentPath()
                if (Files.exists(path)) {
                    requireSuccess("launchctl", "unload", "-w", path.toString())
                    Files.delete(path)
                }
            }
            else -> {
                val path = hostUnitPath()
                if (Files.exists(path)) {
                    requireSuccess("systemctl", "--user", "disable", "--now", HOST_UNIT)
                    Files.delete(path)
                    requireSuccess("systemctl", "--user", "daemon-reload")
                }
            }
        }
        Files.deleteIfExists(hostConfigPath())
    }

    /** Get the native scheduler's current status for the HTTPS service. */
    internal fun hostStatus(): String = when {
        isWindows -> run("schtasks", "/Query", "/TN", HOST_JOB).output
        isMac -> run("launchctl", "list", HOST_LABEL).output
        else -> run("systemctl", "--user", "--no-pager", "status", HOST_UNIT).output
    }

    /** Read the current user's saved configuration without accepting public Unix permissions. */
    internal fun readHostConfig(): String {
        val path = hostConfigPath()
        check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "HTTPS service settings are missing." }
        if (!isWindows) {
            check(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS) == privateFileMode) {
                "HTTPS service settings must have mode 0600."
            }
        }
        val raw = Files.readString(path)
        return if (isWindows) dpapi(raw, decrypt = true) else raw
    }

    private fun requireSuccess(vararg command: String) {
        val result = run(*command)
        check(result.code == 0) { "${command.first()} failed: ${result.output}" }
    }

    private fun writeHostConfig(config: String) {
        val path = hostConfigPath()
        Files.createDirectories(path.parent)
        val data = if (isWindows) dpapi(config, decrypt = false) else config
        val attrs = if (isWindows) emptyArray() else arrayOf(PosixFilePermissions.asFileAttribute(privateFileMode))
        val tmp = Files.createTempFile(path.parent, "host-service-", ".tmp", *attrs)
        try {
            Files.writeString(tmp, data)
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    // DPAPI binds the stored secrets to this Windows account. Only base64 travels
    // through stdin/stdout, and the task's command line contains no credentials.
    private fun dpapi(value: String, decrypt: Boolean): String {
        val operation = if (decrypt) "Unprotect" else "Protect"
        val script = """
            ${'$'}ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Security
            ${'$'}scope = [System.Security.Cryptography.DataProtectionScope]::CurrentUser
            ${'$'}bytes = [Convert]::FromBase64String([Console]::In.ReadToEnd())
            [Console]::Write([Convert]::ToBase64String(
                [System.Security.Cryptography.ProtectedData]::$operation(${'$'}bytes, ${'$'}null, ${'$'}scope)))
        """.trimIndent()
        val proc = ProcessBuilder(*windowsPowerShell(script))
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val input = if (decrypt) value else Base64.getEncoder().encodeToString(value.toByteArray())
        proc.outputStream.use { it.write(input.toByteArray(Charsets.US_ASCII)) }
        val result = proc.inputStream.use { it.readBytes().toString(Charsets.US_ASCII) }
        check(proc.waitFor() == 0 && result.isNotBlank()) { "Windows could not protect or read HTTPS service settings." }
        return if (decrypt) Base64.getDecoder().decode(result).decodeToString() else result
    }

    private fun windowsPowerShell(script: String): Array<String> {
        val win = Path.of(checkNotNull(System.getenv("SystemRoot")), "System32",
            "WindowsPowerShell", "v1.0", "powershell.exe")
        val command = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        return arrayOf(win.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand", command)
    }

    // ---- Linux: systemd user unit -----------------------------------------

    private fun linuxUnitPath(): Path = home().resolve(".config/systemd/user/$UNIT")

    private fun installLinux(): String {
        val unit = """
            [Unit]
            Description=MCPserved — keep looking for the paired device
            After=network-online.target

            [Service]
            ExecStart=${selfForSystemd()} service
            Restart=on-failure
            RestartSec=5

            [Install]
            WantedBy=default.target
        """.trimIndent() + "\n"

        val path = linuxUnitPath()
        Files.createDirectories(path.parent)
        Files.writeString(path, unit)

        run("systemctl", "--user", "daemon-reload")
        val enable = run("systemctl", "--user", "enable", "--now", UNIT)
        return if (enable.code == 0) {
            "Installed and started (systemd user unit at $path)."
        } else {
            "Wrote $path, but `systemctl --user enable --now` failed: ${enable.output}. " +
                "Enable it manually, or start the daemon from the app meanwhile."
        }
    }

    private fun uninstallLinux(): String {
        run("systemctl", "--user", "disable", "--now", UNIT)
        val path = linuxUnitPath()
        val removed = runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        run("systemctl", "--user", "daemon-reload")
        return if (removed) "Removed the systemd user unit." else "No systemd user unit was installed."
    }

    private fun statusLinux(): Status {
        val active = run("systemctl", "--user", "is-active", UNIT).output
        val installed = Files.exists(linuxUnitPath())
        return Status(installed, if (installed) "systemd user unit: $active" else "not installed")
    }

    // ---- macOS: launchd LaunchAgent ---------------------------------------

    private fun macPlistPath(): Path = home().resolve("Library/LaunchAgents/$LABEL.plist")

    private fun installMac(): String {
        val logDir = home().resolve("Library/Logs")
        runCatching { Files.createDirectories(logDir) }
        val plist = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>Label</key><string>$LABEL</string>
                <key>ProgramArguments</key>
                <array>
                    <string>${selfForXml()}</string>
                    <string>service</string>
                </array>
                <key>RunAtLoad</key><true/>
                <key>KeepAlive</key><true/>
                <key>StandardOutPath</key><string>${logDir.resolve("mcpserved.log")}</string>
                <key>StandardErrorPath</key><string>${logDir.resolve("mcpserved.log")}</string>
            </dict>
            </plist>
        """.trimIndent() + "\n"

        val path = macPlistPath()
        Files.createDirectories(path.parent)
        Files.writeString(path, plist)

        run("launchctl", "unload", path.toString())
        val load = run("launchctl", "load", "-w", path.toString())
        return if (load.code == 0) {
            "Installed and started (LaunchAgent at $path)."
        } else {
            "Wrote $path, but `launchctl load` failed: ${load.output}."
        }
    }

    private fun uninstallMac(): String {
        val path = macPlistPath()
        run("launchctl", "unload", "-w", path.toString())
        val removed = runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        return if (removed) "Removed the LaunchAgent." else "No LaunchAgent was installed."
    }

    private fun statusMac(): Status {
        val installed = Files.exists(macPlistPath())
        val listed = run("launchctl", "list").output.contains(LABEL)
        return Status(installed, if (installed) "LaunchAgent ${if (listed) "loaded" else "installed"}" else "not installed")
    }

    // ---- Windows: current-user Run key ------------------------------------

    private const val RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val RUN_VALUE = "MCPserved"

    private fun installWindows(): String {
        val cmd = "\"${self()}\" service"
        val add = run("reg", "add", RUN_KEY, "/v", RUN_VALUE, "/t", "REG_SZ", "/d", cmd, "/f")
        return if (add.code == 0) {
            "Installed. The service starts automatically at your next sign-in."
        } else {
            "Could not write the Run key: ${add.output}."
        }
    }

    private fun uninstallWindows(): String {
        val del = run("reg", "delete", RUN_KEY, "/v", RUN_VALUE, "/f")
        return if (del.code == 0) "Removed the autostart entry." else "No autostart entry was installed."
    }

    private fun statusWindows(): Status {
        val q = run("reg", "query", RUN_KEY, "/v", RUN_VALUE)
        val installed = q.code == 0
        return Status(installed, if (installed) "autostart registered (starts at sign-in)" else "not installed")
    }
}
