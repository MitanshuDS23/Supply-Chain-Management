<#
.SYNOPSIS
    Starts the whole backend locally from the built jars (Windows). Logs and PIDs go to .run\.

.DESCRIPTION
    Prerequisites:
      1. Configuration: copy .env.example to .env in the project root and fill it in. Every service reads it
         (spring.config.import), so no secret is passed on the command line.
      2. Infrastructure: MySQL, Kafka and Redis running (docker compose up -d mysql kafka redis, see README).
      3. Build:  cd Supply-Chain-Management-With-Springboot-main; .\mvnw.cmd package -DskipTests

    Ports are read from each service's own configuration (server.port=${PORT:<port>}), so this script holds no
    port list of its own. Stop everything with scripts\stop-all.ps1.

.EXAMPLE
    .\scripts\start-all.ps1
#>
param(
    [string]$RunDir = (Join-Path (Split-Path $PSScriptRoot -Parent) '.run'),
    [string]$JavaOpts = '-Xms64m -Xmx384m -XX:+UseSerialGC -XX:TieredStopAtLevel=1',
    [int]$HealthTimeoutSeconds = 180
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path $PSScriptRoot -Parent
$Backend = Join-Path $Root 'Supply-Chain-Management-With-Springboot-main'
$Services = @('user-service', 'product-service', 'inventory-service', 'order-service', 'recommendation-service',
    'procurement-service', 'warehouse-service', 'shipment-service', 'billing-service', 'notification-service')

function Get-ScmJava {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        return (Join-Path $env:JAVA_HOME 'bin\java.exe')
    }
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($null -eq $cmd) { throw 'Java not found: install JDK 17+ or set JAVA_HOME.' }
    return $cmd.Source
}

function Get-ScmServicePort([string]$Service) {
    $resources = Join-Path $Backend "$Service\src\main\resources"
    foreach ($file in @('application.properties', 'application.yml')) {
        $path = Join-Path $resources $file
        if (Test-Path $path) {
            $match = Select-String -Path $path -Pattern '\$\{PORT:(\d+)\}' | Select-Object -First 1
            if ($null -ne $match) { return [int]$match.Matches[0].Groups[1].Value }
        }
    }
    throw "Cannot find the port of $Service (expected server.port=`${PORT:<port>} in its configuration)."
}

function Test-ScmPortInUse([int]$Port) {
    return $null -ne (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
}

function Start-ScmService([string]$Service) {
    $port = Get-ScmServicePort $Service
    $jar = Join-Path $Backend "$Service\target\$Service-0.0.1-SNAPSHOT.jar"
    if (-not (Test-Path $jar)) { throw "Missing $jar - build first (.\mvnw.cmd package -DskipTests)." }
    if (Test-ScmPortInUse $port) { Write-Host "port $port already in use - skipping $Service"; return }
    # Copy the jar so rebuilding while it runs does not break the process.
    $runJar = Join-Path $RunDir "$Service.jar"
    Copy-Item $jar $runJar -Force
    $arguments = @($JavaOpts -split ' ') + @('-jar', "`"$runJar`"")
    # Working directory = project root, so the service finds .env there.
    $process = Start-Process -FilePath $script:Java -ArgumentList $arguments -WorkingDirectory $Root `
        -RedirectStandardOutput (Join-Path $RunDir "$Service.log") `
        -RedirectStandardError (Join-Path $RunDir "$Service.err.log") -WindowStyle Hidden -PassThru
    Set-Content -Path (Join-Path $RunDir "$Service.pid") -Value $process.Id -Encoding ascii
    Write-Host "started $Service (pid $($process.Id), port $port)"
}

function Wait-ScmHealthy([string]$Service) {
    $url = "http://localhost:$(Get-ScmServicePort $Service)/actuator/health"
    $deadline = (Get-Date).AddSeconds($HealthTimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        try {
            if ((Invoke-RestMethod -Uri $url -TimeoutSec 3).status -eq 'UP') { Write-Host "  $Service is UP"; return $true }
        } catch { }
        Start-Sleep -Seconds 2
    }
    Write-Warning "$Service did not become healthy - see $(Join-Path $RunDir "$Service.log")"
    return $false
}

if (-not (Test-Path (Join-Path $Root '.env')) -and -not $env:JWT_SECRET) {
    throw "No configuration found: copy .env.example to .env in $Root and fill in the values."
}
New-Item -ItemType Directory -Force -Path $RunDir | Out-Null
$script:Java = Get-ScmJava

Start-ScmService 'eureka-server'
if (-not (Wait-ScmHealthy 'eureka-server')) { throw 'eureka-server failed to start; the other services need it.' }
foreach ($service in $Services) { Start-ScmService $service }
$failed = @($Services | Where-Object { -not (Wait-ScmHealthy $_) })
Start-ScmService 'api-gateway'
$null = Wait-ScmHealthy 'api-gateway'

Write-Host ''
if ($failed.Count -gt 0) { Write-Warning "Not healthy: $($failed -join ', '). Check their logs in $RunDir." }
Write-Host "Gateway: http://localhost:$(Get-ScmServicePort 'api-gateway')   Eureka: http://localhost:$(Get-ScmServicePort 'eureka-server')   Logs: $RunDir"
Write-Host 'The gateway needs ~20 s after start-up to see every service in Eureka.'
