param(
    [ValidateSet("serve", "funnel", "none")]
    [string]$TunnelMode = "funnel",
    [switch]$Dual,
    [string]$AvdA = "",
    [string]$AvdB = "",
    [string]$AppA = "",
    [string]$AppB = "",
    [string]$BundletoolJar = "$HOME\tools\bundletool-all.jar",
    [string]$Keystore = "",
    [string]$KeyAlias = "",
    [string]$KeystorePassFile = "",
    [string]$KeyPassFile = "",
    [switch]$NoLaunch,
    [string]$McpservedApk = "",
    [ValidateSet("adb", "auto", "app")]
    [string]$Mode = "adb",
    [string]$McpservedExe = "mcpserved",
    [string]$DuplexExe = "mcpserved-duplex",
    [int]$PreviewPortA = 3200,
    [int]$PreviewPortB = 3201,
    [int]$McpPortA = 8000,
    [int]$McpPortB = 8001
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$stateDir = Join-Path $HOME ".mcpserved"
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null

foreach ($cmd in @("adb", "emulator", "npx", $McpservedExe)) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
        throw "Required tool '$cmd' is not on PATH."
    }
}

function New-Token {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return [Convert]::ToBase64String($bytes).Replace("+", "-").Replace("/", "_").TrimEnd("=")
}

function Add-SigningArgs {
    param([string[]]$ArgsList)
    if ($Keystore) {
        $ArgsList += "--ks=$Keystore"
        if ($KeyAlias) { $ArgsList += "--ks-key-alias=$KeyAlias" }
        if ($KeystorePassFile) { $ArgsList += "--ks-pass=file:$KeystorePassFile" }
        if ($KeyPassFile) { $ArgsList += "--key-pass=file:$KeyPassFile" }
    }
    return $ArgsList
}

# 1. Persist stable API keys so cloud/local agent configs stay valid across restarts
$envFile = Join-Path $stateDir "session.env"
$saved = @{}
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match "^([^#=]+)=(.*)$") {
            $saved[$matches[1].Trim()] = $matches[2].Trim()
        }
    }
}

$apiKeyA = if ($env:AVD_MCP_API_KEY_A) { $env:AVD_MCP_API_KEY_A } elseif ($saved["AVD_MCP_API_KEY_A"]) { $saved["AVD_MCP_API_KEY_A"] } else { New-Token }
$apiKeyB = if ($env:AVD_MCP_API_KEY_B) { $env:AVD_MCP_API_KEY_B } elseif ($saved["AVD_MCP_API_KEY_B"]) { $saved["AVD_MCP_API_KEY_B"] } else { New-Token }

# 2. Bring Tailscale online and bind HTTPS routes automatically
$urlA = "http://127.0.0.1:$McpPortA/mcp"
$urlB = "http://127.0.0.1:$McpPortB/mcp"

if ($TunnelMode -ne "none") {
    if (-not (Get-Command "tailscale" -ErrorAction SilentlyContinue)) {
        throw "tailscale CLI is not on PATH. Pass -TunnelMode none to run loopback-only."
    }

    $tsJson = $null
    try {
        $tsJson = tailscale status --json 2>$null | ConvertFrom-Json
    } catch { }

    if (-not $tsJson -or $tsJson.BackendState -ne "Running") {
        $ipn = "C:\Program Files\Tailscale\tailscale-ipn.exe"
        if (Test-Path $ipn) {
            Start-Process -FilePath $ipn -ErrorAction SilentlyContinue
        }
        Write-Host "[tailscale] Bringing node online..."
        & tailscale up --unattended
        for ($i = 0; $i -lt 30; $i++) {
            Start-Sleep -Seconds 2
            $tsJson = tailscale status --json 2>$null | ConvertFrom-Json
            if ($tsJson -and $tsJson.BackendState -eq "Running") { break }
        }
        if (-not $tsJson -or $tsJson.BackendState -ne "Running") {
            throw "Tailscale did not reach Running state (current: $($tsJson.BackendState))."
        }
    }

    $dns = $tsJson.Self.DNSName.TrimEnd(".")
    if (-not $dns) {
        throw "Tailscale DNSName is empty. Confirm MagicDNS is enabled in your tailnet."
    }

    Write-Host "[tailscale] Binding $TunnelMode routes on $dns ..."
    & tailscale $TunnelMode --bg --https=443 "http://127.0.0.1:$McpPortA"
    $urlA = "https://$dns/mcp"

    if ($Dual) {
        & tailscale $TunnelMode --bg --https=8443 "http://127.0.0.1:$McpPortB"
        $urlB = "https://${dns}:8443/mcp"
    }
}

@(
    "ANDROID_MCP_URL=$urlA"
    "ANDROID_MCP_API_KEY=$apiKeyA"
    "ANDROID_MCP_URL_B=$urlB"
    "ANDROID_MCP_API_KEY_B=$apiKeyB"
    "AVD_MCP_API_KEY_A=$apiKeyA"
    "AVD_MCP_API_KEY_B=$apiKeyB"
) | Set-Content -Path $envFile -Encoding UTF8

[Environment]::SetEnvironmentVariable("ANDROID_MCP_URL", $urlA, "User")
[Environment]::SetEnvironmentVariable("ANDROID_MCP_API_KEY", $apiKeyA, "User")
[Environment]::SetEnvironmentVariable("ANDROID_MCP_URL_B", $urlB, "User")
[Environment]::SetEnvironmentVariable("ANDROID_MCP_API_KEY_B", $apiKeyB, "User")

# 3. Refresh SKILL.md (referencing env vars, zero plaintext secrets) and install bundle
$skillDir = Join-Path $repoRoot ".agents\skills\android-avd-mcpserved"
New-Item -ItemType Directory -Force -Path (Join-Path $skillDir "scripts") | Out-Null

$skillBody = @"
---
name: android-avd-mcpserved
description: Automatically connect local or cloud dev, design, and testing agents to the desktop-hosted Android AVD running MCPserved and serve-avd browser preview.
---

# Connected Android AVD + Desktop + Agent Stack

- **Slot A MCP URL:** ``$urlA`` (env: ``ANDROID_MCP_URL``)
- **Slot B MCP URL:** ``$urlB`` (env: ``ANDROID_MCP_URL_B``)
- **Auth Header:** ``Authorization: Bearer `${ANDROID_MCP_API_KEY}`` (Slot B: ``ANDROID_MCP_API_KEY_B``)
- **Browser Preview:** ``http://localhost:$PreviewPortA`` (Slot B: ``http://localhost:$PreviewPortB``)
- **Mode:** ``MCPSERVED_MODE=$Mode``

## Rules
1. Use ``ANDROID_MCP_URL`` and ``ANDROID_MCP_API_KEY`` from the session environment.
2. Keep AVD screens awake with ``adb -s <serial> shell svc power stayon true``.
3. Convert ``.aab`` files with ``bundletool build-apks --connected-device --device-id=<serial>`` before ``install-apks``; install ``.apk`` files directly with ``adb install -r``.
"@
Set-Content -Path (Join-Path $skillDir "SKILL.md") -Value $skillBody -Encoding UTF8

$installer = Join-Path $PSScriptRoot "install-skill.ps1"
if (Test-Path $installer) {
    & $installer -Scope Global | Out-Null
}

# 4. Write ready-to-use MCP config for local/remote agents
$mcpServers = @{
    "mcpserved-avd-a" = @{
        type    = "http"
        url     = $urlA
        headers = @{ Authorization = "Bearer $apiKeyA" }
    }
}
if ($Dual) {
    $mcpServers["mcpserved-avd-b"] = @{
        type    = "http"
        url     = $urlB
        headers = @{ Authorization = "Bearer $apiKeyB" }
    }
}
$mcpConfigPath = Join-Path $stateDir "agent-session-mcp.json"
(@{ mcpServers = $mcpServers } | ConvertTo-Json -Depth 5) | Set-Content -Path $mcpConfigPath -Encoding UTF8

# 5. Boot AVD(s), install MCPserved + optional .apk/.aab candidate builds, keep screens awake
$avds = @(emulator -list-avds | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($avds.Count -eq 0) {
    throw "No AVDs found. Create at least one AVD first."
}
if (-not $AvdA) { $AvdA = $avds[0] }
if ($Dual -and -not $AvdB) { $AvdB = if ($avds.Count -ge 2) { $avds[1] } else { $avds[0] } }

if (-not $McpservedApk) {
    $builtApk = Join-Path $repoRoot "app\build\outputs\apk\debug\app-debug.apk"
    if (Test-Path $builtApk) { $McpservedApk = $builtApk }
}

function Install-AppArtifact {
    param(
        [string]$Label,
        [string]$Serial,
        [string]$AppPath
    )
    if (-not $AppPath) { return }
    if (-not (Test-Path $AppPath)) {
        throw "[$Label] App file not found: $AppPath"
    }

    $resolved = (Resolve-Path $AppPath).Path
    $ext = [System.IO.Path]::GetExtension($resolved).ToLowerInvariant()
    if ($ext -notin @(".apk", ".aab")) {
        throw "[$Label] Unsupported file type '$ext'. Pass an .apk or .aab."
    }

    $pkg = $null
    if ($ext -eq ".apk") {
        Write-Host "[$Label] Installing APK onto $Serial..."
        & adb -s $Serial install -r "$resolved"
        if ($LASTEXITCODE -ne 0) { throw "[$Label] adb install failed." }

        if (-not $NoLaunch) {
            $sdkRoot = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
            $aapt2 = Get-ChildItem -Path (Join-Path $sdkRoot "build-tools") -Filter "aapt2.exe" -Recurse -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending |
                Select-Object -First 1 -ExpandProperty FullName
            if ($aapt2) {
                $badging = & $aapt2 dump badging "$resolved" 2>$null | Select-String "^package:\s+name='([^']+)'"
                if ($badging) {
                    $pkg = $badging.Matches[0].Groups[1].Value
                }
            }
        }
    } else {
        if (-not (Get-Command "java" -ErrorAction SilentlyContinue)) {
            throw "[$Label] java is required to install .aab bundles."
        }
        if (-not (Test-Path $BundletoolJar)) {
            throw "[$Label] bundletool JAR not found: $BundletoolJar"
        }

        $apksOut = Join-Path ([System.IO.Path]::GetTempPath()) "app-$Label-$Serial.apks"
        $buildArgs = @(
            "-jar", $BundletoolJar,
            "build-apks",
            "--bundle=$resolved",
            "--output=$apksOut",
            "--connected-device",
            "--device-id=$Serial",
            "--overwrite"
        )
        $buildArgs = Add-SigningArgs -ArgsList $buildArgs

        Write-Host "[$Label] Building split APKs for $Serial..."
        & java @buildArgs
        if ($LASTEXITCODE -ne 0) { throw "[$Label] bundletool build-apks failed." }

        Write-Host "[$Label] Installing APK set onto $Serial..."
        & java -jar $BundletoolJar install-apks --apks="$apksOut" --device-id="$Serial"
        if ($LASTEXITCODE -ne 0) { throw "[$Label] bundletool install-apks failed." }

        if (-not $NoLaunch) {
            $pkg = (& java -jar $BundletoolJar dump manifest --bundle="$resolved" --xpath="/manifest/@package" 2>$null).Trim()
        }
    }

    if (-not $NoLaunch -and $pkg) {
        Write-Host "[$Label] Launching $pkg on $Serial..."
        & adb -s $Serial shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 | Out-Null
    }
}

function Start-Slot {
    param([string]$Label, [string]$AvdName, [int]$ConsolePort, [string]$CandidateApp)
    $serial = "emulator-$ConsolePort"
    if (-not (adb devices | Select-String "^$serial\s+device$")) {
        $emuArgs = @("-avd", $AvdName, "-port", "$ConsolePort", "-no-snapshot-load")
        if ($Dual -and ($AvdA -eq $AvdB)) { $emuArgs += "-read-only" }
        Write-Host "[$Label] Booting '$AvdName' on $serial ..."
        Start-Process -FilePath "emulator" -ArgumentList $emuArgs -WindowStyle Minimized
    }
    & adb -s $serial wait-for-device | Out-Null
    while ((& adb -s $serial shell getprop sys.boot_completed 2>$null).Trim() -ne "1") {
        Start-Sleep -Seconds 2
    }
    & adb -s $serial shell svc power stayon true | Out-Null
    if ($McpservedApk -and (Test-Path $McpservedApk)) {
        & adb -s $serial install -r "$McpservedApk" | Out-Null
    }
    Install-AppArtifact -Label $Label -Serial $serial -AppPath $CandidateApp
    return $serial
}

$serialA = Start-Slot -Label "Agent-A" -AvdName $AvdA -ConsolePort 5554 -CandidateApp $AppA
$serialB = if ($Dual) { Start-Slot -Label "Agent-B" -AvdName $AvdB -ConsolePort 5556 -CandidateApp $AppB } else { $null }

# 6. Start serve-avd browser preview(s), supergateway HTTP bridge(s), and duplex
$adbPath = (Get-Command adb).Source
$mcpPath = (Get-Command $McpservedExe).Source
$procs = @()

try {
    $procs += Start-Process -FilePath "cmd.exe" `
        -ArgumentList @("/c", "set ANDROID_SERIAL=$serialA && set PORT=$PreviewPortA && npx -y serve-avd") `
        -PassThru -WindowStyle Minimized

    $gwA = "set MCPSERVED_ADB_SERIAL=$serialA && set MCPSERVED_MODE=$Mode && set MCPSERVED_ADB=$adbPath && npx -y supergateway --stdio `"\`"$mcpPath\`" stdio`" --outputTransport streamableHttp --host 127.0.0.1 --port $McpPortA --streamableHttpPath /mcp --apiKey $apiKeyA"
    $procs += Start-Process -FilePath "cmd.exe" -ArgumentList @("/c", $gwA) -PassThru -WindowStyle Minimized

    if ($Dual) {
        $procs += Start-Process -FilePath "cmd.exe" `
            -ArgumentList @("/c", "set ANDROID_SERIAL=$serialB && set PORT=$PreviewPortB && npx -y serve-avd") `
            -PassThru -WindowStyle Minimized

        $gwB = "set MCPSERVED_ADB_SERIAL=$serialB && set MCPSERVED_MODE=$Mode && set MCPSERVED_ADB=$adbPath && npx -y supergateway --stdio `"\`"$mcpPath\`" stdio`" --outputTransport streamableHttp --host 127.0.0.1 --port $McpPortB --streamableHttpPath /mcp --apiKey $apiKeyB"
        $procs += Start-Process -FilePath "cmd.exe" -ArgumentList @("/c", $gwB) -PassThru -WindowStyle Minimized

        if (Get-Command $DuplexExe -ErrorAction SilentlyContinue) {
            $procs += Start-Process -FilePath $DuplexExe -PassThru -WindowStyle Minimized
        }
    }

    Write-Host ""
    Write-Host "Stack live:"
    Write-Host "  Slot A MCP     : $urlA (preview: http://localhost:$PreviewPortA)"
    if ($Dual) {
        Write-Host "  Slot B MCP     : $urlB (preview: http://localhost:$PreviewPortB)"
    }
    Write-Host "  Env file       : $envFile"
    Write-Host "  Agent config   : $mcpConfigPath"
    Write-Host "Press Ctrl+C to stop previews and gateways."

    while ($true) { Start-Sleep -Seconds 5 }
} finally {
    foreach ($p in $procs) {
        if ($p -and -not $p.HasExited) {
            Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
        }
    }
}
