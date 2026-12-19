package com.hereliesaz.mcpserved.desktop.cloudflare

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.ZipInputStream

/**
 * A Node.js MCPserved can use to run `wrangler`, without touching the user's system.
 *
 * Order of preference: a Node >= 20 already on PATH, then a private portable copy that
 * MCPserved downloaded earlier, then a fresh download of the official portable build into
 * MCPserved's own data directory. Nothing is installed system-wide, no admin rights are
 * needed, PATH is never edited, and deleting [home] removes every trace.
 *
 * The download is pinned: a fixed Node version with its SHA-256 digests checked in here
 * (the same approach `prepare_cloudflared.py` takes), so a compromised mirror cannot
 * substitute a different binary. Bump [PIN_VERSION] and [ASSETS] together.
 */
class NodeRuntime(
    private val home: Path = defaultHome(),
    private val os: String = System.getProperty("os.name"),
    private val arch: String = System.getProperty("os.arch"),
    private val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
        .build(),
) {
    /** A runnable Node: [bin] is the directory holding `node` and `npx`. */
    data class Tooling(val bin: Path, val source: Source) {
        enum class Source { SYSTEM, PORTABLE }
    }

    data class Asset(val file: String, val sha256: String) {
        val isZip get() = file.endsWith(".zip")
        val dirName get() = file.removeSuffix(".zip").removeSuffix(".tar.gz")
    }

    /** Finds Node, downloading the portable build only if nothing usable exists. */
    fun ensure(progress: (String) -> Unit = {}): Tooling {
        systemNode()?.let { return it }
        portableNode()?.let { return it }
        val asset = assetFor(os, arch)
            ?: throw IOException("No portable Node build is pinned for $os/$arch; install Node 20+ and retry.")
        progress("Downloading Node ${PIN_VERSION} (one time, kept private to MCPserved)…")
        download(asset)
        return portableNode() ?: throw IOException("Node was downloaded but could not be run.")
    }

    internal fun systemNode(): Tooling? {
        val node = runCatching {
            ProcessBuilder(executable("node"), "--version").redirectErrorStream(true).start()
        }.getOrNull() ?: return null
        val out = node.inputStream.readBytes().decodeToString()
        if (!node.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) || node.exitValue() != 0) return null
        if ((majorVersion(out) ?: 0) < MIN_MAJOR) return null
        return Tooling(Path.of(""), Tooling.Source.SYSTEM)
    }

    private fun portableNode(): Tooling? {
        val asset = assetFor(os, arch) ?: return null
        val root = home.resolve(asset.dirName)
        val bin = if (isWindows(os)) root else root.resolve("bin")
        return if (Files.isRegularFile(bin.resolve(executable("node")))) Tooling(bin, Tooling.Source.PORTABLE) else null
    }

    private fun download(asset: Asset) {
        Files.createDirectories(home)
        val archive = Files.createTempFile(home, "node-", if (asset.isZip) ".zip" else ".tar.gz")
        try {
            val response = http.send(
                HttpRequest.newBuilder(URI.create("$BASE_URL/v$PIN_VERSION/${asset.file}")).timeout(Duration.ofMinutes(5)).build(),
                HttpResponse.BodyHandlers.ofFile(archive),
            )
            if (response.statusCode() != 200) throw IOException("Node download failed: HTTP ${response.statusCode()}")
            check(sha256(archive).equals(asset.sha256, ignoreCase = true)) {
                "Node download did not match its pinned checksum; refusing to run it."
            }
            val staging = Files.createTempDirectory(home, "extract-")
            try {
                if (asset.isZip) unzip(archive, staging) else untar(archive, staging)
                val extracted = staging.resolve(asset.dirName)
                require(Files.isDirectory(extracted)) { "Unexpected Node archive layout." }
                val target = home.resolve(asset.dirName)
                if (Files.exists(target)) target.toFile().deleteRecursively()
                Files.move(extracted, target, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                staging.toFile().deleteRecursively()
            }
        } finally {
            Files.deleteIfExists(archive)
        }
    }

    private fun untar(archive: Path, into: Path) {
        // `tar` ships with macOS, Linux and Windows 10+. -z handles the gzip layer.
        val p = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", into.toString())
            .redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        if (p.waitFor() != 0) throw IOException("Could not unpack Node: $out")
    }

    private fun unzip(archive: Path, into: Path) {
        val root = into.toAbsolutePath().normalize()
        ZipInputStream(Files.newInputStream(archive)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                val out = root.resolve(entry.name).normalize()
                require(out.startsWith(root)) { "Archive entry escapes the target directory: ${entry.name}" }
                if (entry.isDirectory) Files.createDirectories(out) else {
                    Files.createDirectories(out.parent)
                    Files.copy(zip, out, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    companion object {
        const val MIN_MAJOR = 20
        const val PIN_VERSION = "26.15.1"
        private const val BASE_URL = "https://nodejs.org/dist"

        /** Exact digests from nodejs.org's SHASUMS256.txt for [PIN_VERSION]. */
        private val ASSETS = mapOf(
            "linux-x64" to Asset("node-v$PIN_VERSION-linux-x64.tar.gz", "1866b4e5a0116e006cdffd40c32980429760613406df18fa5e8900efd0a662cd"),
            "linux-arm64" to Asset("node-v$PIN_VERSION-linux-arm64.tar.gz", "445cbe20f8dd106dabd470c81bcb0f7758684dac81dc2b68dffcb8af6de927b5"),
            "darwin-x64" to Asset("node-v$PIN_VERSION-darwin-x64.tar.gz", "e03baed9ebdf74d98987bff133984d3546458ace517fe6669c6e995ff0c61a32"),
            "darwin-arm64" to Asset("node-v$PIN_VERSION-darwin-arm64.tar.gz", "61736b6519adcc3142aba5a7cffe0763cd750f96b58a27ea4c95f109d9fe6515"),
            "win-x64" to Asset("node-v$PIN_VERSION-win-x64.zip", "d2547f11d5f9b9d227c73ae32ce7c47ea9acfdf1fe77421268909c5e0c37de1e"),
            "win-arm64" to Asset("node-v$PIN_VERSION-win-arm64.zip", "41319cc1ed09ff2ec785fcc23343867d03e9479c5ebed3546a7fa50fb220729a"),
        )

        fun isWindows(os: String) = os.startsWith("Windows", ignoreCase = true)
        fun executable(name: String, os: String = System.getProperty("os.name")) =
            if (isWindows(os)) "$name.cmd".takeIf { name == "npx" } ?: "$name.exe" else name

        /** The pinned portable build for this platform, or null where Node publishes none. */
        fun assetFor(os: String, arch: String): Asset? {
            val platform = when {
                isWindows(os) -> "win"
                os.startsWith("Mac", ignoreCase = true) -> "darwin"
                os.startsWith("Linux", ignoreCase = true) -> "linux"
                else -> return null
            }
            val cpu = when (arch.lowercase()) {
                "amd64", "x86_64" -> "x64"
                "aarch64", "arm64" -> "arm64"
                else -> return null
            }
            return ASSETS["$platform-$cpu"]
        }

        /** The major version in `node --version` output such as `v22.18.0`. */
        fun majorVersion(output: String): Int? =
            Regex("""v(\d+)\.\d+\.\d+""").find(output)?.groupValues?.get(1)?.toIntOrNull()

        fun defaultHome(): Path {
            val os = System.getProperty("os.name")
            val home = System.getProperty("user.home")
            return when {
                isWindows(os) -> Path.of(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "MCPserved", "node")
                os.startsWith("Mac", ignoreCase = true) -> Path.of(home, "Library", "Application Support", "MCPserved", "node")
                else -> Path.of(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "mcpserved", "node")
            }
        }

        fun sha256(path: Path): String {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { s ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
