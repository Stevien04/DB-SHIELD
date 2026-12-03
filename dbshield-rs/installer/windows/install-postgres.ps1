<#
.SYNOPSIS
    Instala o quita la extensión DB-Shield en los PostgreSQL 15-18 de Windows (dentro del motor).

.DESCRIPTION
    Copia la extensión, la agrega a shared_preload_libraries (respeta las que hubiera), reinicia el
    servicio y prueba un ataque. Si PostgreSQL no vuelve a arrancar con DB-Shield, restaura la
    configuración anterior y lo arranca como estaba.
    Los archivos salen de postgresql\<versión>\ junto a este script.
#>
[CmdletBinding()]
param(
    [ValidateSet('Install', 'Uninstall')]
    [string]$Action = 'Install',
    [string[]]$Service = @(),
    [string]$AgentKey = $env:DBSHIELD_KEY,
    [string]$ControlUrl = 'https://db-shield.lat',
    [ValidateSet('block', 'detect')]
    [string]$Mode = 'block',
    [string]$AdminUser = 'postgres',
    [string]$Database = 'postgres',
    [switch]$NoPrompt
)
Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
function Say([string]$Text, [string]$Color = 'Gray') { Write-Host $Text -ForegroundColor $Color }

# Cada -c es una sentencia aparte de la misma sesión.
function Invoke-Pg($Server, [string[]]$Sql, [string]$Db = 'postgres') {
    $ErrorActionPreference = 'Continue'
    $opts = @('-X', '-q', '-A', '-t', '-w', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', $Server.Port, '-U', $AdminUser, '-d', $Db)
    foreach ($s in $Sql) { $opts += '-c', $s }
    $out = & (Join-Path $Server.Bin 'psql.exe') @opts 2>&1 | ForEach-Object { "$_" }
    return [pscustomobject]@{ Ok = ($LASTEXITCODE -eq 0); Text = (@($out) -join "`n").Trim() }
}
function Invoke-PgAdmin($Server, [string[]]$Sql, [string]$Db = 'postgres') {
    $r = Invoke-Pg $Server $Sql $Db
    if (-not $r.Ok) { throw "PostgreSQL: $($r.Text)" }
    return $r.Text
}

function Get-PgServers {
    foreach ($svc in Get-CimInstance Win32_Service | Where-Object { $_.State -eq 'Running' -and $_.PathName -match 'pg_ctl' }) {
        if ($svc.PathName -notmatch '^\s*"?(.+?pg_ctl(\.exe)?)"?\s+runservice') { continue }
        $bin = Split-Path -Parent $Matches[1]
        if ($svc.PathName -notmatch '-D\s+"([^"]+)"' -and $svc.PathName -notmatch '-D\s+(\S+)') { continue }
        $data = $Matches[1]
        $major = 0
        if ((& (Join-Path $bin 'postgres.exe') --version) -match '(\d+)\.') { $major = [int]$Matches[1] }
        # postmaster.pid: la cuarta línea es el puerto.
        $port = (Get-Content (Join-Path $data 'postmaster.pid') -TotalCount 4)[3].Trim()
        [pscustomobject]@{ Service = $svc.Name; Bin = $bin; Data = $data; Major = $major; Port = $port; Root = (Split-Path -Parent $bin) }
    }
}

function Wait-Pg($Server) {
    for ($i = 0; $i -lt 30; $i++) { if ((Invoke-Pg $Server 'SELECT 1').Ok) { return $true }; Start-Sleep 1 }
    return $false
}

function Get-PreloadSql($Server, [bool]$With) {
    $items = @((Invoke-PgAdmin $Server 'SHOW shared_preload_libraries') -split ',' | ForEach-Object { $_.Trim(" `"'") } | Where-Object { $_ -and $_ -ne 'dbshield' })
    if ($With) { $items += 'dbshield' }
    return (@($items | ForEach-Object { "'$_'" }) -join ', ')
}

function Install-Server($Server) {
    Say "== PostgreSQL $($Server.Major) ($($Server.Service), puerto $($Server.Port))" Cyan
    $pkg = Join-Path $PSScriptRoot "postgresql\$($Server.Major)"
    if (-not (Test-Path (Join-Path $pkg 'dbshield.dll'))) { throw "no hay paquete para PostgreSQL $($Server.Major) (15 a 18)" }
    $preload = Get-PreloadSql $Server $true
    $auto = Join-Path $Server.Data 'postgresql.auto.conf'
    $backup = "$auto.dbshield.bak"
    Copy-Item -LiteralPath $auto -Destination $backup -Force
    try {
        # Si ya estaba cargada, Windows tiene el .dll bloqueado: se detiene para reemplazarlo.
        $dll = Join-Path $Server.Root 'lib\dbshield.dll'
        if (Test-Path $dll) { Stop-Service $Server.Service -Force }
        Copy-Item (Join-Path $pkg 'dbshield.dll') $dll -Force
        Copy-Item (Join-Path $pkg 'dbshield.control'), (Join-Path $pkg 'dbshield--*.sql') (Join-Path $Server.Root 'share\extension') -Force
        if ((Get-Service $Server.Service).Status -ne 'Running') { Start-Service $Server.Service }
        if (-not (Wait-Pg $Server)) { throw 'PostgreSQL no responde' }
        # LOAD registra los parámetros dbshield.* en la sesión; si no, ALTER SYSTEM los rechaza.
        $sql = @("LOAD 'dbshield'", "ALTER SYSTEM SET shared_preload_libraries = $preload", "ALTER SYSTEM SET dbshield.mode = '$Mode'")
        if ($AgentKey) { $sql += "ALTER SYSTEM SET dbshield.control_url = '$ControlUrl'", "ALTER SYSTEM SET dbshield.agent_key = '$($AgentKey.Trim())'" }
        $null = Invoke-PgAdmin $Server $sql
        Say '  Reiniciando PostgreSQL...'
        Restart-Service $Server.Service -Force
        if (-not (Wait-Pg $Server)) { throw 'PostgreSQL no arranco con DB-Shield' }
        $null = Invoke-PgAdmin $Server 'CREATE EXTENSION IF NOT EXISTS dbshield' $Database
        $role = 'dbshield_prueba'
        $null = Invoke-PgAdmin $Server "DROP ROLE IF EXISTS $role", "CREATE ROLE $role NOLOGIN"
        $attack = Invoke-Pg $Server "SET ROLE $role", 'SELECT 1 WHERE 0=1 OR 1=1'
        $normal = Invoke-Pg $Server "SET ROLE $role", "SELECT 'ok'"
        $null = Invoke-PgAdmin $Server "DROP ROLE IF EXISTS $role"
        $caught = (-not $attack.Ok) -and $attack.Text -match 'TAUTOLOGIA_OR'
        if (($Mode -eq 'block' -and -not $caught) -or ($Mode -eq 'detect' -and -not $attack.Ok)) { throw "el ataque de prueba no dio lo esperado: $($attack.Text)" }
        if ($normal.Text -ne 'ok') { throw "una consulta normal no paso: $($normal.Text)" }
    } catch {
        $why = $_.Exception.Message
        Say '  Algo fallo: se restaura la configuracion anterior.' Yellow
        Stop-Service $Server.Service -Force -ErrorAction SilentlyContinue
        Copy-Item -LiteralPath $backup -Destination $auto -Force
        Start-Service $Server.Service
        throw "$why (PostgreSQL quedo como estaba, SIN DB-Shield)"
    } finally { Remove-Item -LiteralPath $backup -Force -ErrorAction SilentlyContinue }
    Say '  Protegido: se probo un ataque y una consulta normal.' Green
    Say '  Los superusuarios quedan exentos: su aplicacion debe usar un usuario normal.'
}

function Uninstall-Server($Server) {
    Say "== PostgreSQL $($Server.Major) ($($Server.Service), puerto $($Server.Port))" Cyan
    $null = Invoke-Pg $Server 'DROP EXTENSION IF EXISTS dbshield' $Database
    $rest = Get-PreloadSql $Server $false
    $set = if ($rest) { "ALTER SYSTEM SET shared_preload_libraries = $rest" } else { 'ALTER SYSTEM RESET shared_preload_libraries' }
    $null = Invoke-PgAdmin $Server $set
    foreach ($p in 'mode', 'control_url', 'agent_key') { $null = Invoke-Pg $Server "LOAD 'dbshield'", "ALTER SYSTEM RESET dbshield.$p" }
    Restart-Service $Server.Service -Force
    if (-not (Wait-Pg $Server)) { throw 'PostgreSQL no responde tras reiniciar' }
    Remove-Item (Join-Path $Server.Root 'lib\dbshield.dll'), (Join-Path $Server.Root 'share\extension\dbshield*') -Force -ErrorAction SilentlyContinue
    Say '  DB-Shield quitado.' Green
}

if (-not (New-Object Security.Principal.WindowsPrincipal ([Security.Principal.WindowsIdentity]::GetCurrent())).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { Say 'Ejecute este script como administrador.' Red; exit 3 }
if ($AgentKey -and $AgentKey.Trim() -notmatch '^dba_[A-Za-z0-9_-]{43}$') { Say 'La clave del panel no tiene el formato dba_... (47 caracteres).' Red; exit 3 }
$sac = 0
try { $sac = [int](Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\CI\Policy' -ErrorAction Stop).VerifiedAndReputablePolicyState } catch { $sac = 0 }
if ($Action -eq 'Install' -and $sac -eq 1) { Say 'Smart App Control esta activo y la extension aun no lleva firma: PostgreSQL no arrancaria. Use install-agente.ps1.' Red; exit 4 }
$servers = @(Get-PgServers | Where-Object { $Service.Count -eq 0 -or $Service -contains $_.Service })
if (-not $servers.Count) { Say 'No hay ningun servicio de PostgreSQL en marcha.' Red; exit 2 }

$previous = $env:PGPASSWORD
if ($env:DBSHIELD_ADMIN_PASSWORD) { $env:PGPASSWORD = $env:DBSHIELD_ADMIN_PASSWORD }
elseif (-not $NoPrompt) {
    $secure = Read-Host "Contrasena de '$AdminUser' en PostgreSQL" -AsSecureString
    $env:PGPASSWORD = (New-Object Net.NetworkCredential('', $secure)).Password
}
$failed = 0
try {
    foreach ($s in $servers) { try { if ($Action -eq 'Install') { Install-Server $s } else { Uninstall-Server $s } } catch { $failed++; Say "  $($_.Exception.Message)" Red } }
} finally { $env:PGPASSWORD = $previous }
exit ([int]($failed -gt 0))
