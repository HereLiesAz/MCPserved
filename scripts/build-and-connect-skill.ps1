param(
    [string]$AvdName = "",
    [int]$ConsolePort = 5554,
    [string]$McpservedApk = "",
    [string]$McpservedExe = "mcpserved",
    [ValidateSet("app", "auto", "adb")]
    [string]$Mode = "app",
    [switch]$PairApp,
    [string]$BindHost = "127.0.0.1",
    [int]$PreviewPort = 3200,
    [int]$McpPort = 8000,
    [string]$PublicEndpointUrl = "",
    [string]$ApiKey = $env:AVD_MCP_API_KEY,
    [ValidateSet("Global", "Project")]
    [string]$Scope = "Global",
    [string]$TargetRepo = (Get-Location).Path
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot

foreach ($cmd in @("adb", "emulator", "npx")) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
        throw "Required tool '$cmd' is not on PATH."
    }
}

if (-not $ApiKey) {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $ApiKey = [Convert]::ToBase64String($bytes).Replace("+", "-").Replace("/", "_").TrimEnd("=")
}

# 1. Build the MCPserved Android APK if not provided
if (-not $McpservedApk) {
    $defaultApk = Join-Path $repoRoot "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $defaultApk)) {
        Write-Host "[build] Building :app:assembleDebug in $repoRoot ..."
        Push-Location $repoRoot
        try {
            & .\gradlew.bat :app:assembleDebug
            if ($LASTEXITCODE -ne 0) { throw "Gradle :app:assembleDebug failed." }
        } finally {
            Pop-Location
        }
        $defaultApk = Get-ChildItem -Path (Join-Path $repoRoot "app\build\outputs\apk\debug") -Filter "*.apk" -Recurse |
            Select-Object -First 1 -ExpandProperty FullName
    }
    $McpservedApk = $defaultApk
}

if (-not $McpservedApk -or -not (Test-Path $McpservedApk)) {
    throw "Could not locate built MCPserved APK. Pass -McpservedApk explicitly."
}

# 2. Boot or reuse the emulator and install MCPserved
$serial = "emulator-$ConsolePort"
if (-not (adb devices | Select-String "^$serial\s+device$")) {
    if (-not $AvdName) {
        $AvdName = (emulator -list-avds | ForEach-Object { $_.Trim() } | Where-Object { $_ } | Select-Object -First 1)
    }
    if (-not $AvdName) {
        throw "No AVDs found. Create an AVD first."
    }
    Write-Host "[emulator] Booting '$AvdName' on $serial ..."
    Start-Process -FilePath "emulator" -ArgumentList @("-avd", $AvdName, "-port", "$ConsolePort", "-no-snapshot-load") -WindowStyle Minimized
}

& adb -s $serial wait-for-device | Out-Null
while ((& adb -s $serial shell getprop sys.boot_completed 2>$null).Trim() -ne "1") {
    Start-Sleep -Seconds 2
}
& adb -s $serial shell svc power stayon true | Out-Null

Write-Host "[emulator] Installing MCPserved APK ($McpservedApk) on $serial ..."
& adb -s $serial install -r "$McpservedApk"
if ($LASTEXITCODE -ne 0) { throw "Failed to install MCPserved APK onto $serial." }

# Launch the installed MCPserved app using its manifest package name
$sdkRoot = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$aapt2 = Get-ChildItem -Path (Join-Path $sdkRoot "build-tools") -Filter "aapt2.exe" -Recurse -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName
if ($aapt2) {
    $badging = & $aapt2 dump badging "$McpservedApk" 2>$null | Select-String "^package:\s+name='([^']+)'"
    if ($badging) {
        $pkg = $badging.Matches[0].Groups[1].Value
        Write-Host "[emulator] Launching $pkg on $serial ..."
        & adb -s $serial shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 | Out-Null
    }
}

if ($PairApp) {
    Write-Host "[pair] Enable AccessibilityService and arm MCPserved inside $serial, then complete pairing:"
    $env:MCPSERVED_ADB_SERIAL = $serial
    & $McpservedExe pair
}

# 3. Generate the skill bundle and install into AI host directories
$effectiveUrl = if ($PublicEndpointUrl) { $PublicEndpointUrl } else { "http://${BindHost}:${McpPort}/mcp" }
$skillDir = Join-Path $repoRoot ".agents\skills\android-avd-mcpserved"
New-Item -ItemType Directory -Force -Path (Join-Path $skillDir "scripts") | Out-Null

$skillMarkdown = @"
---
name: android-avd-mcpserved
description: Connect development, design, and testing agent sessions (local or cloud) to the desktop-hosted Android AVD running MCPserved and serve-avd live browser preview.
---

# Connected Android AVD + Desktop + Agent Workflow

- **Default MCP Endpoint:** ``$effectiveUrl`` (override with ``ANDROID_MCP_URL``)
- **Authentication:** Send ``Authorization: Bearer `${ANDROID_MCP_API_KEY}``
- **Emulator Serial:** ``$serial`` (``MCPSERVED_MODE=$Mode``)
- **Live Design Preview:** ``http://localhost:$PreviewPort`` (via ``serve-avd``)

## Session Checklist
1. Verify connectivity against ``ANDROID_MCP_URL`` (falling back to ``$effectiveUrl``).
2. Keep the screen awake with ``adb -s $serial shell svc power stayon true`` so Accessibility trees stay populated.
3. For ``.apk`` builds, install directly; for ``.aab`` builds, run ``bundletool build-apks --connected-device --device-id=$serial`` followed by ``bundletool install-apks``.
4. Inspect screenshots and UI trees after layout or code edits to verify design spacing and runtime behavior before finishing.
"@

Set-Content -Path (Join-Path $skillDir "SKILL.md") -Value $skillMarkdown -Encoding UTF8

& (Join-Path $PSScriptRoot "install-skill.ps1") -Scope $Scope -TargetRepo $TargetRepo

# 4. Write ready-to-import MCP client config for dev/design/test agents
$stateDir = Join-Path $HOME ".mcpserved"
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null
$mcpConfigPath = Join-Path $stateDir "agent-session-mcp.json"
$mcpConfig = @{
    mcpServers = @{
        "mcpserved-avd" = @{
            type    = "http"
            url     = $effectiveUrl
            headers = @{
                Authorization = "Bearer $ApiKey"
            }
        }
    }
} | ConvertTo-Json -Depth 5
Set-Content -Path $mcpConfigPath -Value $mcpConfig -Encoding UTF8

# 5. Start desktop browser preview and Streamable HTTP bridge for MCPserved
if (-not (Get-Command $McpservedExe -ErrorAction SilentlyContinue)) {
    throw "Desktop MCPserved binary '$McpservedExe' is not on PATH. Install it or pass -McpservedExe."
}
$adbPath = (Get-Command adb).Source
$mcpPath = (Get-Command $McpservedExe).Source

$env:ANDROID_MCP_URL = $effectiveUrl
$env:ANDROID_MCP_API_KEY = $ApiKey

Write-Host ""
Write-Host "Connected topology ready:"
Write-Host "  Emulator        : $serial (MCPserved installed, mode=$Mode)"
Write-Host "  Desktop preview : http://localhost:$PreviewPort"
Write-Host "  Agent MCP URL   : $effectiveUrl"
Write-Host "  Agent config    : $mcpConfigPath"
Write-Host "Press Ctrl+C to stop preview and MCP gateway."

$previewProc = Start-Process -FilePath "cmd.exe" `
    -ArgumentList @("/c", "set ANDROID_SERIAL=$serial && set PORT=$PreviewPort && npx -y serve-avd") `
    -PassThru -WindowStyle Minimized

try {
    $env:MCPSERVED_ADB_SERIAL = $serial
    $env:MCPSERVED_MODE = $Mode
    $env:MCPSERVED_ADB = $adbPath
    npx -y supergateway `
        --stdio "`"$mcpPath`" stdio" `
        --outputTransport streamableHttp `
        --host $BindHost `
        --port $McpPort `
        --streamableHttpPath /mcp `
        --apiKey $ApiKey
} finally {
    if ($previewProc -and -not $previewProc.HasExited) {
        Stop-Process -Id $previewProc.Id -Force -ErrorAction SilentlyContinue
    }
}
