<#
.SYNOPSIS
    DB-Shield en Windows 11: pone el agente (Docker) delante del MySQL, MariaDB o PostgreSQL de este PC.

.DESCRIPTION
    La base sigue instalada normal en Windows, con sus datos donde están. En Docker corre solo el
    agente. La aplicación se conecta al puerto del agente: 10000 + el de la base (3306 -> 13306,
    5432 -> 15432), u otro libre si está ocupado. No hace falta ser administrador, pero sí Docker Desktop en marcha.

.EXAMPLE
    .\install-agente.ps1 -Action List
.EXAMPLE
    .\install-agente.ps1 -Action Install -Port 3306 -AgentKey dba_...
.EXAMPLE
    .\install-agente.ps1 -Action Uninstall -Port 3306
#>
[CmdletBinding()]
param(
    [ValidateSet('List', 'Install', 'Uninstall')]
    [string]$Action = 'Install',
    # Puertos de las bases. Vacío: todas las que estén en marcha en este PC.
    [int[]]$Port = @(),
    # Clave de la base en el panel (una por base). Vacío: se conserva la que hubiera.
    [string]$AgentKey = $env:DBSHIELD_KEY,
    [string]$ControlUrl = 'https://db-shield.lat',
    # 127.0.0.1: solo aplicaciones de este PC. Use la IP de la red para otras máquinas.
    [string]$BindIp = '127.0.0.1',
    [string]$BaseUrl = 'https://db-shield.lat/descargas',
    # Imagen ya cargada en Docker (si no, se descarga la publicada y se comprueba su SHA-256).
    [string]$Image = ''
)
Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

function Say([string]$Text, [string]$Color = 'Gray') { Write-Host $Text -ForegroundColor $Color }

# Ejecuta docker sin que su salida de error corte el script (PowerShell 5.1).
function Invoke-Docker([string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    $out = & docker @Arguments 2>&1 | ForEach-Object { "$_" }
    return [pscustomobject]@{ Ok = ($LASTEXITCODE -eq 0); Text = (@($out) -join "`n").Trim() }
}

function Get-Databases {
    $found = @{}
    foreach ($c in Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue) {
        $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
        if (-not $p) { continue }
        $engine = switch ($p.ProcessName) { 'mysqld' { 'mysql' } 'mariadbd' { 'mysql' } 'postgres' { 'postgres' } default { '' } }
        # 33060 (protocolo X) y 33062 (administración) de MySQL no son la base.
        if ($engine -and $c.LocalPort -notin 33060, 33062) { $found[[int]$c.LocalPort] = $engine }
    }
    foreach ($k in $found.Keys | Sort-Object) { [pscustomobject]@{ Port = $k; Engine = $found[$k] } }
}

# Comprueba que a través del agente responde la base de verdad (no solo el agente).
function Test-Route([string]$Engine, [int]$AgentPort, [string]$Address) {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $client.Connect($Address, $AgentPort)
        $stream = $client.GetStream(); $stream.ReadTimeout = 5000
        $buffer = New-Object byte[] 64
        if ($Engine -eq 'postgres') {
            $body = [byte[]](0, 3, 0, 0) + [Text.Encoding]::ASCII.GetBytes("user`0dbshield`0database`0postgres`0`0")
            $packet = [byte[]](0, 0, 0, ($body.Length + 4)) + $body
            $stream.Write($packet, 0, $packet.Length)
            # R = la base pide autenticación; E con código 28000 = la base rechazó ese usuario.
            return ($stream.Read($buffer, 0, 64) -gt 0 -and [char]$buffer[0] -eq 'R')
        }
        return ($stream.Read($buffer, 0, 64) -gt 4 -and $buffer[4] -eq 10)
    } catch { return $false } finally { $client.Close() }
}

function Get-AgentImage {
    if ($Image) { return $Image }
    $tmp = Join-Path $env:TEMP ('dbshield-' + [guid]::NewGuid().ToString('N') + '.tar.gz')
    try {
        Say 'Descargando el agente...'
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        $name = 'dbshield-agent-2.0.0.tar.gz'
        $sumsFile = "$tmp.sums"
        Invoke-WebRequest "$BaseUrl/SHA256SUMS" -OutFile $sumsFile -UseBasicParsing
        $line = Get-Content $sumsFile | Where-Object { $_ -match "\s\*?$([regex]::Escape($name))$" } | Select-Object -First 1
        Remove-Item $sumsFile -Force
        if (-not $line) { throw "$name no figura en SHA256SUMS" }
        Invoke-WebRequest "$BaseUrl/$name" -OutFile $tmp -UseBasicParsing
        if ((Get-FileHash $tmp -Algorithm SHA256).Hash -ne ($line -split '\s+')[0]) { throw 'la huella SHA-256 del agente no coincide: no se instala nada' }
        $load = Invoke-Docker @('load', '-i', $tmp)
        if (-not $load.Ok -or $load.Text -notmatch 'Loaded image: (\S+)') { throw "docker load: $($load.Text)" }
        return $Matches[1]
    } finally { Remove-Item $tmp -Force -ErrorAction SilentlyContinue }
}

function Install-Agent($Db, [string]$AgentImage) {
    $name = "dbshield-agente-$($Db.Port)"
    Say "== $($Db.Engine) en el puerto $($Db.Port)" Cyan
    $key = "$AgentKey".Trim()
    if (-not $key) {
        $old = Invoke-Docker @('inspect', '--format', '{{json .Config.Env}}', $name)
        if ($old.Ok -and $old.Text -match '"DBSHIELD_AGENT_KEY=([^"]+)"') { $key = $Matches[1]; Say '  Se conserva la clave del panel que ya estaba.' }
    }
    $vars = @('EVENTS_DIR=/events')
    if ($Db.Engine -eq 'mysql') {
        $inner = 3306; $vars += 'UPSTREAM_HOST=', 'MYSQL_UPSTREAM_HOST=host.docker.internal', "MYSQL_UPSTREAM_PORT=$($Db.Port)"
    } else {
        $inner = 5432; $vars += 'UPSTREAM_HOST=host.docker.internal', "UPSTREAM_PORT=$($Db.Port)"
    }
    if ($key) { $vars += "DBSHIELD_CONTROL_URL=$ControlUrl", "DBSHIELD_AGENT_KEY=$key" }
    $null = Invoke-Docker @('rm', '-f', $name)
    # 13306 por defecto; si está ocupado, 23306, 33306...
    $busy = @(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | ForEach-Object { [int]$_.LocalPort })
    $agentPort = 10000, 20000, 30000, 40000 | ForEach-Object { $_ + $Db.Port } | Where-Object { $_ -lt 65536 -and $busy -notcontains $_ } | Select-Object -First 1
    if (-not $agentPort) { throw 'no hay un puerto libre para el agente' }
    # La clave va en un archivo temporal del usuario, no en la línea de comandos.
    $envFile = Join-Path $env:TEMP ('dbshield-' + [guid]::NewGuid().ToString('N') + '.env')
    [IO.File]::WriteAllText($envFile, ($vars -join "`n") + "`n", (New-Object Text.UTF8Encoding $false))
    try {
        $run = Invoke-Docker @('run', '-d', '--name', $name, '--restart', 'unless-stopped', '--cap-drop', 'ALL',
            '--security-opt', 'no-new-privileges:true', '--memory', '256m', '--env-file', $envFile,
            '-v', "${name}:/events", '-p', "${BindIp}:${agentPort}:$inner", $AgentImage)
    } finally { Remove-Item $envFile -Force -ErrorAction SilentlyContinue }
    $ok = $false
    if ($run.Ok) {
        for ($i = 0; $i -lt 10 -and -not $ok; $i++) { Start-Sleep 1; $ok = Test-Route $Db.Engine $agentPort $BindIp }
    }
    if (-not $ok) {
        $why = if ($run.Ok) { (Invoke-Docker @('logs', '--tail', '3', $name)).Text } else { $run.Text }
        $null = Invoke-Docker @('rm', '-f', $name)
        throw "el agente no llego a la base: $why"
    }
    Say "  Listo. Cambie el puerto en su aplicacion: $($Db.Port) -> $agentPort" Green
    if (-not $key) { Say '  Sin clave del panel: bloquea igual, pero no envia alertas.' Yellow }
}

$databases = @(Get-Databases | Where-Object { $Port.Count -eq 0 -or $Port -contains $_.Port })
if ($Action -eq 'List') { $databases | Format-Table Port, Engine -AutoSize | Out-String | Write-Host; exit 0 }

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Say 'Falta Docker Desktop. Instalelo desde https://www.docker.com/products/docker-desktop y repita.' Red; exit 3 }
if (-not (Invoke-Docker @('info', '--format', '{{.ServerVersion}}')).Ok) { Say 'Docker Desktop no esta en marcha. Abralo, espere a que termine de arrancar y repita.' Red; exit 3 }

if ($Action -eq 'Uninstall') {
    $names = if ($Port.Count) { $Port | ForEach-Object { "dbshield-agente-$_" } } else { (Invoke-Docker @('ps', '-a', '--filter', 'name=^dbshield-agente-[0-9]+$', '--format', '{{.Names}}')).Text -split "`n" | Where-Object { $_ } }
    foreach ($n in $names) { if ((Invoke-Docker @('rm', '-f', $n)).Ok) { Say "Quitado $n (vuelva a poner en su aplicacion el puerto de la base)." Green } }
    exit 0
}
if (-not $databases.Count) { Say 'No hay ningun MySQL, MariaDB ni PostgreSQL en marcha en este PC.' Red; exit 2 }
if ($AgentKey -and $AgentKey.Trim() -notmatch '^dba_[A-Za-z0-9_-]{43}$') { Say 'La clave del panel no tiene el formato dba_... (47 caracteres).' Red; exit 3 }
if ($AgentKey -and $databases.Count -gt 1) { Say "Cada base tiene su propia clave. Indique cual con -Port ($(($databases | ForEach-Object Port) -join ', '))." Red; exit 3 }
$failed = 0
try { $agentImage = Get-AgentImage } catch { Say "No se pudo preparar el agente: $($_.Exception.Message)" Red; exit 1 }
foreach ($db in $databases) { try { Install-Agent $db $agentImage } catch { $failed++; Say "  $($_.Exception.Message)" Red } }
if ($failed) { exit 1 }
Say 'Importante: si su aplicacion sigue usando el puerto anterior, entra SIN proteccion.' Yellow
exit 0
