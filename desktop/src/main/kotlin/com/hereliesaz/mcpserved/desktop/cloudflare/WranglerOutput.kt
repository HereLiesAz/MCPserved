package com.hereliesaz.mcpserved.desktop.cloudflare

/** Reads what `wrangler` prints; kept pure so the format assumptions are unit-tested. */
object WranglerOutput {
    data class DeviceLogin(val url: String, val code: String)

    /**
     * `wrangler login --device` prints a verification URL and a short user code:
     * "please visit:\n\n  https://dash.cloudflare.com/oauth2/device\n\nand enter the code:\n\n  jPqK6Qvs".
     */
    fun deviceLogin(output: String): DeviceLogin? {
        val url = Regex("""https://dash\.cloudflare\.com/oauth2/device\S*""").find(output)?.value?.trimEnd('.', ',')
        val code = Regex("""enter the code:\s*\n?\s*([A-Za-z0-9-]{4,})""").find(output)?.groupValues?.get(1)
        return if (url != null && code != null) DeviceLogin(url, code) else null
    }

    fun loggedIn(output: String) = output.contains("Successfully logged in", ignoreCase = true)

    /** The deployed Worker's own `*.workers.dev` address, from `wrangler deploy` output. */
    fun workerUrl(output: String): String? =
        Regex("""https://[a-z0-9][a-z0-9-]*\.[a-z0-9][a-z0-9-]*\.workers\.dev""", RegexOption.IGNORE_CASE)
            .findAll(output).map { it.value }.firstOrNull()
}
