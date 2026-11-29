<#
.SYNOPSIS
    Stops the services started by scripts\start-all.ps1 (reads the PID files in .run\).

.DESCRIPTION
    Each PID file holds the process start-all.ps1 launched. When java is resolved through Oracle's
    "javapath\java.exe" launcher, that process is only a stub and the real JVM is its child, so the whole
    process tree is stopped (taskkill /T), not just the recorded PID.
#>
param([string]$RunDir = (Join-Path (Split-Path $PSScriptRoot -Parent) '.run'))

Get-ChildItem -Path $RunDir -Filter '*.pid' -ErrorAction SilentlyContinue | ForEach-Object {
    $processId = [int](Get-Content $_.FullName -Raw).Trim()
    if ($null -ne (Get-Process -Id $processId -ErrorAction SilentlyContinue)) {
        & taskkill.exe /PID $processId /T /F | Out-Null
        Write-Host "stopped $($_.BaseName) ($processId)"
    }
    Remove-Item $_.FullName -Force -Confirm:$false
}
