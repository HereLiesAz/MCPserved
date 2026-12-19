param(
    [string]$SkillName = "android-avd-mcpserved",
    [ValidateSet("Global", "Project")]
    [string]$Scope = "Global",
    [string]$TargetRepo = (Get-Location).Path,
    [string[]]$Hosts = @("all"),
    [switch]$FromGitHub,
    [string]$RepoSlug = "HereLiesAz/MCPserved",
    [string]$Branch = "main"
)

$ErrorActionPreference = "Stop"

# `-File ... -Hosts a,b` arrives as one string "a,b"; accept both forms.
$Hosts = @($Hosts | ForEach-Object { $_ -split "," } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
foreach ($h in $Hosts) {
    if ($h -notin @("all", "agents", "claude", "cursor", "windsurf")) {
        throw "Unknown host '$h' (expected all, agents, claude, cursor, windsurf)."
    }
}

$tempRoot = $null
try {
    if ($FromGitHub) {
        $tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ("mcpserved-skill-" + [guid]::NewGuid().ToString("N"))
        New-Item -ItemType Directory -Force -Path $tempRoot | Out-Null
        $zipPath = Join-Path $tempRoot "repo.zip"
        $zipUrl = "https://github.com/$RepoSlug/archive/refs/heads/$Branch.zip"
        Write-Host "Downloading $zipUrl ..."
        Invoke-WebRequest -Uri $zipUrl -OutFile $zipPath
        Expand-Archive -Path $zipPath -DestinationPath $tempRoot -Force
        $extracted = Get-ChildItem -Path $tempRoot -Directory | Select-Object -First 1
        $sourceDir = Join-Path $extracted.FullName ".agents\skills\$SkillName"
    } else {
        $repoRoot = Split-Path -Parent $PSScriptRoot
        $sourceDir = Join-Path $repoRoot ".agents\skills\$SkillName"
    }

    if (-not (Test-Path (Join-Path $sourceDir "SKILL.md"))) {
        throw "Skill bundle not found at: $sourceDir"
    }

    $selected = if ($Hosts -contains "all") {
        @("agents", "claude", "cursor", "windsurf")
    } else {
        $Hosts
    }

    $base = if ($Scope -eq "Global") { $HOME } else { (Resolve-Path $TargetRepo).Path }
    $targetMap = @{
        agents   = Join-Path $base ".agents\skills\$SkillName"
        claude   = Join-Path $base ".claude\skills\$SkillName"
        cursor   = Join-Path $base ".cursor\skills\$SkillName"
        windsurf = Join-Path $base ".windsurf\skills\$SkillName"
    }

    foreach ($h in $selected) {
        $dest = $targetMap[$h]
        if (Test-Path $dest) {
            Remove-Item -Path $dest -Recurse -Force
        }
        $parent = Split-Path -Parent $dest
        New-Item -ItemType Directory -Force -Path $parent | Out-Null
        Copy-Item -Path $sourceDir -Destination $dest -Recurse -Force
        Write-Host "Installed [$h] -> $dest"
    }
} finally {
    if ($tempRoot -and (Test-Path $tempRoot)) {
        Remove-Item -Path $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
