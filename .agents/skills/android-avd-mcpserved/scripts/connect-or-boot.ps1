param(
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
    [ValidateSet("auto", "adb", "app")]
    [string]$Mode = "adb",
    [string]$McpservedApk = "",
    [switch]$PairApp,
    [string]$McpservedExe = "mcpserved",
    [string]$DuplexExe = "mcpserved-duplex",
    [string]$BindHost = "127.0.0.1",
    [int]$PreviewPortA = 3200,
    [int]$PreviewPortB = 3201,
    [int]$McpPortA = 8000,
    [int]$McpPortB = 8001,
    [string]$ApiKeyA = $env:AVD_MCP_API_KEY_A,
    [string]$ApiKeyB = $env:AVD_MCP_API_KEY_B
)

$ErrorActionPreference = "Stop"

foreach ($cmd in @("adb", "emulator", "npx", $McpservedExe)) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
        throw "Required tool '$cmd' is not on PATH."
    }
}

$installedAvds = @(emulator -list-avds | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if ($installedAvds.Count -eq 0) {
    throw "No AVDs found. Create two AVDs (or one template AVD) first."
}
if (-not $AvdA) { $AvdA = $installedAvds[0] }
if (-not $AvdB) {
    $AvdB = if ($installedAvds.Count -ge 2) { $installedAvds[1] } else { $installedAvds[0] }
}

function New-SessionKey {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return [Convert]::ToBase64String($bytes).Replace("+", "-").Replace("/", "_").TrimEnd("=")
}

if (-not $ApiKeyA) { $ApiKeyA = New-SessionKey }
if (-not $ApiKeyB) { $ApiKeyB = New-SessionKey }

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

function Install-CandidateApp {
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

function Start-AvdSlot {
    param(
        [string]$Label,
        [string]$AvdName,
        [int]$ConsolePort,
        [string]$CandidateApp
    )
    $serial = "emulator-$ConsolePort"
    $alreadyUp = adb devices | Select-String "^$serial\s+device$"
    if (-not $alreadyUp) {
        Write-Host "[$Label] Booting '$AvdName' on $serial..."
        $emuArgs = @("-avd", $AvdName, "-port", "$ConsolePort", "-no-snapshot-load")
        if ($AvdA -eq $AvdB) {
            $emuArgs += "-read-only"
        }
        Start-Process -FilePath "emulator" -ArgumentList $emuArgs -WindowStyle Minimized
    } else {
        Write-Host "[$Label] Reusing running $serial."
    }

    & adb -s $serial wait-for-device | Out-Null
    while ((& adb -s $serial shell getprop sys.boot_completed 2>$null).Trim() -ne "1") {
        Start-Sleep -Seconds 2
    }

    & adb -s $serial shell svc power stayon true | Out-Null

    if ($McpservedApk) {
        if (-not (Test-Path $McpservedApk)) {
            throw "MCPserved APK not found: $McpservedApk"
        }
        Write-Host "[$Label] Installing MCPserved APK on $serial..."
        & adb -s $serial install -r "$McpservedApk"
        if ($LASTEXITCODE -ne 0) { throw "[$Label] Failed to install MCPserved APK." }
    }

    Install-CandidateApp -Label $Label -Serial $serial -AppPath $CandidateApp

    if ($PairApp) {
        Write-Host "[$Label] Enable AccessibilityService and arm MCPserved on $serial, then complete pairing:"
        $prevSerial = $env:MCPSERVED_ADB_SERIAL
        $env:MCPSERVED_ADB_SERIAL = $serial
        try {
            & $McpservedExe pair
        } finally {
            $env:MCPSERVED_ADB_SERIAL = $prevSerial
        }
    }

    return $serial
}

$serialA = Start-AvdSlot -Label "Agent-A" -AvdName $AvdA -ConsolePort 5554 -CandidateApp $AppA
$serialB = Start-AvdSlot -Label "Agent-B" -AvdName $AvdB -ConsolePort 5556 -CandidateApp $AppB

$adbPath = (Get-Command adb).Source
$mcpPath = (Get-Command $McpservedExe).Source
$childProcs = @()

try {
    $childProcs += Start-Process -FilePath "cmd.exe" `
        -ArgumentList @("/c", "set ANDROID_SERIAL=$serialA && set PORT=$PreviewPortA && npx -y serve-avd") `
        -PassThru -WindowStyle Minimized

    $childProcs += Start-Process -FilePath "cmd.exe" `
        -ArgumentList @("/c", "set ANDROID_SERIAL=$serialB && set PORT=$PreviewPortB && npx -y serve-avd") `
        -PassThru -WindowStyle Minimized

    $gwCmdA = "set MCPSERVED_ADB_SERIAL=$serialA && set MCPSERVED_MODE=$Mode && set MCPSERVED_ADB=$adbPath && npx -y supergateway --stdio `"\`"$mcpPath\`" stdio`" --outputTransport streamableHttp --host $BindHost --port $McpPortA --streamableHttpPath /mcp --apiKey $ApiKeyA"
    $gwCmdB = "set MCPSERVED_ADB_SERIAL=$serialB && set MCPSERVED_MODE=$Mode && set MCPSERVED_ADB=$adbPath && npx -y supergateway --stdio `"\`"$mcpPath\`" stdio`" --outputTransport streamableHttp --host $BindHost --port $McpPortB --streamableHttpPath /mcp --apiKey $ApiKeyB"

    $childProcs += Start-Process -FilePath "cmd.exe" -ArgumentList @("/c", $gwCmdA) -PassThru -WindowStyle Minimized
    $childProcs += Start-Process -FilePath "cmd.exe" -ArgumentList @("/c", $gwCmdB) -PassThru -WindowStyle Minimized

    if (Get-Command $DuplexExe -ErrorAction SilentlyContinue) {
        Write-Host "Starting $DuplexExe for agent-to-agent coordination..."
        $childProcs += Start-Process -FilePath $DuplexExe -PassThru -WindowStyle Minimized
    } else {
        Write-Warning "'$DuplexExe' not found on PATH; skipping duplex coordinator."
    }

    Write-Host ""
    Write-Host "Agent-A ($serialA)"
    Write-Host "  Browser preview : http://localhost:$PreviewPortA"
    Write-Host "  MCP endpoint    : http://${BindHost}:${McpPortA}/mcp"
    Write-Host "  Bearer / API key: $ApiKeyA"
    Write-Host ""
    Write-Host "Agent-B ($serialB)"
    Write-Host "  Browser preview : http://localhost:$PreviewPortB"
    Write-Host "  MCP endpoint    : http://${BindHost}:${McpPortB}/mcp"
    Write-Host "  Bearer / API key: $ApiKeyB"
    Write-Host ""
    Write-Host "Press Ctrl+C to stop previews, MCP gateways, and duplex process."

    while ($true) {
        Start-Sleep -Seconds 5
    }
} finally {
    foreach ($p in $childProcs) {
        if ($p -and -not $p.HasExited) {
            Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
        }
    }
}
