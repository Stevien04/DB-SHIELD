<#
.SYNOPSIS
    Instalador de DB-Shield para Windows. Elige solo la forma adecuada:
      Windows 11                  -> agente en Docker, delante de la base.
      Windows Server / Windows 10 -> dentro del motor (MySQL o PostgreSQL), sin Docker.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\instalar.ps1 -AgentKey dba_...
#>
[CmdletBinding()]
param(
    [string]$AgentKey = $env:DBSHIELD_KEY,
    # Si el equipo tiene MySQL y PostgreSQL (cada base lleva su propia clave).
    [ValidateSet('auto', 'mysql', 'postgres')]
    [string]$Engine = 'auto',
    [ValidateSet('auto', 'agente', 'motor')]
    [string]$Modo = 'auto',
    # Solo para el agente: puerto de la base.
    [int]$Port = 0,
    [switch]$NoPrompt
)
$ErrorActionPreference = 'Stop'
$os = Get-CimInstance Win32_OperatingSystem
if ($Modo -eq 'auto') { $Modo = if ($os.ProductType -eq 1 -and [int]$os.BuildNumber -ge 22000) { 'agente' } else { 'motor' } }
Write-Host "DB-Shield en $($os.Caption)" -ForegroundColor Cyan
$call = @{}
if ($AgentKey) { $call.AgentKey = $AgentKey }

if ($Modo -eq 'agente') {
    Write-Host 'Forma: agente en Docker, delante de su base.'
    if ($Port) { $call.Port = $Port }
    & (Join-Path $PSScriptRoot 'install-agente.ps1') @call
    exit $LASTEXITCODE
}

Write-Host 'Forma: dentro del motor, sin Docker.'
$running = @(Get-CimInstance Win32_Service | Where-Object { $_.State -eq 'Running' })
$mysql = @($running | Where-Object { $_.PathName -match 'mysqld' } | ForEach-Object Name)
$postgres = @($running | Where-Object { $_.PathName -match 'pg_ctl' } | ForEach-Object Name)
if ($Engine -eq 'auto') {
    if ($mysql -and $postgres) { Write-Host 'Este equipo tiene MySQL y PostgreSQL, y cada base lleva su propia clave. Repita con -Engine mysql o -Engine postgres.' -ForegroundColor Yellow; exit 3 }
    $Engine = if ($mysql) { 'mysql' } elseif ($postgres) { 'postgres' } else { Write-Host 'No hay ningun MySQL ni PostgreSQL en marcha.' -ForegroundColor Red; exit 2 }
}
if ($NoPrompt) { $call.NoPrompt = $true }
if ($Engine -eq 'mysql') { $call.Service = $mysql; & (Join-Path $PSScriptRoot 'install-dbshield.ps1') -Action Install @call }
else { $call.Service = $postgres; & (Join-Path $PSScriptRoot 'install-postgres.ps1') -Action Install @call }
exit $LASTEXITCODE
