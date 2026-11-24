<#
.SYNOPSIS
    Installs dependencies, builds the API, UI and speech service, and restarts all containers.

.DESCRIPTION
    The Windows counterpart of deploy.sh. Builds the images, which installs dependencies and
    compiles inside Docker with the pinned JDK and Node versions, then restarts the containers.
    Only Docker Desktop is required. The running containers are left alone if a build fails.
    Stories, PDFs and audiobooks are kept: the Docker volumes are never removed.

    Settings such as FFREADER_PORT are read from the environment or a .env file.

.PARAMETER Local
    First install and build on this machine too, running the API unit tests. Requires JDK 25
    and a Node version Angular supports (see FFreader-UI/.nvmrc).

.EXAMPLE
    .\deploy.ps1
.EXAMPLE
    .\deploy.ps1 -Local
#>
[CmdletBinding()]
param(
    [switch]$Local
)

$ErrorActionPreference = 'Stop'

function Write-Step([string]$Message) {
    Write-Host ''
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Stop-WithError([string[]]$Lines) {
    foreach ($line in $Lines) {
        Write-Host $line -ForegroundColor Red
    }
    exit 1
}

function Assert-Command([string]$Name, [string]$Hint) {
    if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) {
        $lines = @("Error: $Name is not installed or not on PATH.")
        if ($Hint) { $lines += $Hint }
        Stop-WithError $lines
    }
}

# Runs a native command and stops the script if it fails; PowerShell 5.1 doesn't do that by itself.
function Invoke-Native([string]$Description, [scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) {
        Stop-WithError @("Error: $Description failed (exit code $LASTEXITCODE).")
    }
}

Set-Location -LiteralPath $PSScriptRoot

Assert-Command 'docker' 'Install Docker Desktop from https://docs.docker.com/desktop/setup/install/windows-install/'

docker compose version *> $null
if ($LASTEXITCODE -ne 0) {
    Stop-WithError @(
        'Error: the Docker Compose plugin is not available.',
        'Update Docker Desktop, which includes it.')
}
docker info *> $null
if ($LASTEXITCODE -ne 0) {
    Stop-WithError @(
        'Error: cannot reach the Docker engine. Start Docker Desktop, wait until it',
        'reports that the engine is running, then run this script again.')
}

if ($Local) {
    Assert-Command 'java'
    Assert-Command 'npm'

    Write-Step 'UI: installing dependencies'
    Push-Location FFreader-UI
    try {
        Invoke-Native 'npm ci' { npm ci }

        Write-Step 'UI: building'
        Invoke-Native 'npm run build' { npm run build }
    } finally {
        Pop-Location
    }

    Write-Step 'API: installing dependencies, running unit tests and building'
    Push-Location FFreader-API
    try {
        Invoke-Native 'Maven build' { .\mvnw.cmd -B clean package }
    } finally {
        Pop-Location
    }
}

Write-Step 'Docker: installing dependencies and building images'
Invoke-Native 'docker compose build' { docker compose build }

Write-Step 'Docker: restarting containers'
Invoke-Native 'docker compose up' {
    docker compose up -d --force-recreate --remove-orphans --wait --wait-timeout 300
}

Write-Step 'Done'
docker compose ps

$port = $env:FFREADER_PORT
if (-not $port -and (Test-Path -LiteralPath .env)) {
    $match = Get-Content -LiteralPath .env | Where-Object { $_ -match '^FFREADER_PORT=' } | Select-Object -Last 1
    if ($match) { $port = ($match -replace '^FFREADER_PORT=', '').Trim() }
}
if (-not $port) { $port = '8081' }

Write-Host ''
Write-Host "Open http://localhost:$port" -ForegroundColor Green

# The address other devices on the network can use: the one on the default route, skipping
# virtual adapters (WSL, Hyper-V, Docker) that only this machine can reach.
try {
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction Stop |
        Sort-Object { $_.RouteMetric + $_.InterfaceMetric } | Select-Object -First 1
    $networkIp = (Get-NetIPAddress -InterfaceIndex $route.InterfaceIndex -AddressFamily IPv4 -ErrorAction Stop |
        Select-Object -First 1).IPAddress
    if ($networkIp) {
        Write-Host "From another device: http://${networkIp}:$port"
    }
} catch {
    # No network, or the cmdlets are unavailable: localhost is enough.
}
