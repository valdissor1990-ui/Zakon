# Daily official-content refresh from a network that can reach the Minjust portal.
# GitHub runners are geo-blocked, so capture runs on this machine and CI only
# rebuilds and publishes the app pack.
param(
    [string]$Repo = (Split-Path -Parent $PSScriptRoot),
    [string]$Worktree = (Join-Path (Split-Path -Parent $Repo) 'Zakon-content-autofill')
)

$ErrorActionPreference = 'Continue'
$branch = 'content/single-source-fill'
$logDir = Join-Path $env:LOCALAPPDATA 'Zakon'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$log = Join-Path $logDir 'autofill.log'

function Write-Log([string]$message) {
    $line = "{0} {1}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $message
    Add-Content -Path $log -Value $line -Encoding UTF8
}

function Invoke-Step([string]$exe, [string[]]$arguments) {
    $output = & $exe @arguments 2>&1
    $code = $LASTEXITCODE
    foreach ($line in $output) { Write-Log ([string]$line) }
    if ($code -ne 0) {
        throw "$exe $($arguments -join ' ') failed with exit code $code"
    }
}

$python = 'C:\Python315\python.exe'
if (-not (Test-Path $python)) {
    $python = (Get-Command python).Source
}

$pushed = $false
try {
    Write-Log '--- start ---'
    if (-not (Test-Path (Join-Path $Worktree '.git'))) {
        Invoke-Step 'git' @('-C', $Repo, 'worktree', 'add', '--detach', $Worktree, "origin/$branch")
    }
    Invoke-Step 'git' @('-C', $Worktree, 'fetch', 'origin', $branch)
    Invoke-Step 'git' @('-C', $Worktree, 'reset', '--hard', 'FETCH_HEAD')

    Invoke-Step $python @((Join-Path $Worktree 'agent\auto_fill.py'), '--skip-database')

    Invoke-Step 'git' @('-C', $Worktree, 'add', 'content')
    & git -C $Worktree diff --cached --quiet
    if ($LASTEXITCODE -eq 0) {
        Write-Log 'No content changes'
        exit 0
    }

    $date = Get-Date -Format 'yyyy-MM-dd'
    Invoke-Step 'git' @(
        '-C', $Worktree,
        '-c', 'user.name=github-actions[bot]',
        '-c', 'user.email=41898282+github-actions[bot]@users.noreply.github.com',
        'commit', '-m', "content: auto-fill from official captures $date"
    )
    for ($attempt = 1; $attempt -le 3 -and -not $pushed; $attempt++) {
        & git -C $Worktree push origin "HEAD:$branch" 2>&1 | ForEach-Object { Write-Log $_ }
        if ($LASTEXITCODE -eq 0) {
            $pushed = $true
            break
        }
        Invoke-Step 'git' @('-C', $Worktree, 'fetch', 'origin', $branch)
        Invoke-Step 'git' @('-C', $Worktree, 'rebase', 'FETCH_HEAD')
    }
    if (-not $pushed) {
        throw "push to $branch failed"
    }

    $records = Get-Content -Raw (Join-Path $Worktree 'content\records\records.json') | ConvertFrom-Json
    $releaseVersion = [string]$records.release.version
    $releaseCode = [string]$records.release.version_code
    Write-Log "New content release: $releaseVersion (version_code $releaseCode)"
    Invoke-Step 'gh' @(
        '-R', 'valdissor1990-ui/Zakon',
        'workflow', 'run', 'content-release.yml',
        '--ref', 'main', '-f', "release_version=$releaseVersion"
    )
    Write-Log "CI content-release dispatched for $releaseVersion (approval required in legal-content-approval environment)"
}
catch {
    Write-Log "ERROR: $_"
    throw
}
