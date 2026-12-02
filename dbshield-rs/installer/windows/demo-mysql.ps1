# Demo en vivo: DB-Shield dentro de MySQL en Windows (con el plugin ya instalado).
# Uso:  powershell -ExecutionPolicy Bypass -File demo-mysql.ps1 [-Port 3306] [-RootPassword ...] [-NoPause]
# Crea la base de ejemplo "tienda" y el usuario "webapp" (los recrea en cada ejecución).
# Pulsa Enter entre pasos.
param([int]$Port = 3306, [string]$RootPassword = '', [string]$Mysql = '', [switch]$NoPause)

# mysql.exe: el del servicio de MySQL que escucha en ese puerto (o el que se indique).
if (-not $Mysql) {
    foreach ($svc in Get-CimInstance Win32_Service | Where-Object { $_.PathName -match 'mysqld(\.exe)?' }) {
        if ($svc.PathName -match '^\s*"([^"]+)"') { $exe = $Matches[1] } else { $exe = ($svc.PathName -split '\s+')[0] }
        $ini = if ($svc.PathName -match '--defaults-file[= ]"([^"]+)"') { $Matches[1] } elseif ($svc.PathName -match '--defaults-file[= ](\S+)') { $Matches[1] } else { $null }
        $p = 3306
        if ($ini -and (Test-Path $ini)) { $m = Select-String -Path $ini -Pattern '^\s*port\s*=\s*(\d+)' | Select-Object -First 1; if ($m) { $p = [int]$m.Matches[0].Groups[1].Value } }
        if ($p -eq $Port) { $Mysql = Join-Path (Split-Path $exe) 'mysql.exe'; break }
    }
}
if (-not $Mysql -or -not (Test-Path $Mysql)) { Write-Host "No encuentro mysql.exe para el puerto $Port (use -Mysql ruta\mysql.exe)." -ForegroundColor Red; exit 1 }
$mysql = $Mysql

function Pause-Demo { if (-not $NoPause) { Read-Host '   (Enter para seguir)' | Out-Null } }
function Title($t) { Write-Host ''; Write-Host "== $t" -ForegroundColor Cyan }
function Run($user, $pass, $sql) {
    $opts = @('--host=127.0.0.1', "--port=$Port", "--user=$user", '--table')
    if ($user -eq 'root') { $pass = $RootPassword }
    if ($pass) { $opts += "--password=$pass" }
    $out = & $mysql @opts "--execute=$sql" 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -notmatch 'insecure' }
    return ($out -join "`n")
}
function Show($label, $user, $pass, $sql) {
    Write-Host ''
    Write-Host "   [$user] " -NoNewline -ForegroundColor DarkGray; Write-Host $sql -ForegroundColor White
    $o = Run $user $pass $sql
    if ($o -match 'DB-Shield: consulta bloqueada. Regla: (\S+)') {
        Write-Host "   BLOQUEADA por DB-Shield -> regla $($Matches[1])" -ForegroundColor Red
        Write-Host "   $(($o -split "`n" | Where-Object { $_ -match 'ERROR' }) -join ' ')" -ForegroundColor DarkRed
    } elseif ($o -match 'ERROR') {
        Write-Host "   $o" -ForegroundColor Yellow
    } else {
        Write-Host "   PERMITIDA ($label)" -ForegroundColor Green
        $o -split "`n" | ForEach-Object { Write-Host "   $_" -ForegroundColor DarkGreen }
    }
}

Clear-Host
Write-Host 'DB-Shield: proteccion de bases de datos DENTRO del motor (MySQL en Windows)' -ForegroundColor Cyan
$ver = (Run 'root' '' 'SELECT VERSION() AS version, PLUGIN_STATUS AS dbshield FROM information_schema.PLUGINS WHERE PLUGIN_NAME=''dbshield''')
Write-Host $ver

Title 'Preparar una base de ejemplo (como administrador; root esta exento)'
Run 'root' '' "DROP DATABASE IF EXISTS tienda; CREATE DATABASE tienda; CREATE TABLE tienda.clientes(id INT PRIMARY KEY, nombre VARCHAR(40), tarjeta VARCHAR(20)); INSERT INTO tienda.clientes VALUES (1,'Ana','4111-xxxx-1111'),(2,'Luis','5500-xxxx-2222'),(3,'O''Brien','3400-xxxx-3333'); DROP USER IF EXISTS webapp; CREATE USER webapp IDENTIFIED BY 'demo'; GRANT SELECT, INSERT, UPDATE, DELETE, DROP ON tienda.* TO webapp;" | Out-Null
Write-Host '   Tabla tienda.clientes con 3 filas; usuario de la aplicacion: webapp' -ForegroundColor Gray
# Carpeta de eventos que usa el instalador: <secure_file_priv>\dbshield_events\pending-history
$upl = (& $mysql --host=127.0.0.1 "--port=$Port" --user=root $(if ($RootPassword) { "--password=$RootPassword" }) -N -B --raw '--execute=SELECT @@secure_file_priv' 2>$null | Select-Object -First 1)
$eventsDir = if ($upl -and $upl -ne 'NULL') { Join-Path $upl 'dbshield_events\pending-history' } else { '' }
$before = @(Get-ChildItem $eventsDir -Filter *.json -ErrorAction SilentlyContinue).Count
Pause-Demo

Title '1. La aplicacion trabaja normal: sus consultas pasan'
Show 'consulta normal' 'webapp' 'demo' "SELECT id, nombre FROM tienda.clientes WHERE id = 1"
Show 'nombre con comilla' 'webapp' 'demo' "SELECT id, nombre FROM tienda.clientes WHERE nombre = 'O''Brien'"
Pause-Demo

Title '2. Inyeccion SQL clasica: el atacante escribe  1 OR 1=1  en un formulario'
Show '' 'webapp' 'demo' "SELECT id, nombre, tarjeta FROM tienda.clientes WHERE id = 1 OR 1=1"
Pause-Demo

Title '3. Otros ataques'
Show '' 'webapp' 'demo' "SELECT nombre FROM tienda.clientes WHERE id = 1 UNION SELECT authentication_string FROM mysql.user"
Show '' 'webapp' 'demo' "SELECT SLEEP(10)"
Show '' 'webapp' 'demo' "DELETE FROM tienda.clientes"
Show '' 'webapp' 'demo' "DROP TABLE tienda.clientes"
Pause-Demo

Title '4. Los datos siguen intactos'
Write-Host (Run 'root' '' 'SELECT COUNT(*) AS filas_en_clientes FROM tienda.clientes')
Title '5. Cada bloqueo queda registrado como evento (sin el SQL) para el panel de DB-Shield'
$new = @(Get-ChildItem $eventsDir -Filter *.json -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | Select-Object -Last 1)
Write-Host "   eventos nuevos: $((@(Get-ChildItem $eventsDir -Filter *.json -ErrorAction SilentlyContinue).Count) - $before)  ($eventsDir)" -ForegroundColor Gray
if ($new) { Write-Host "   ultimo: $(Get-Content $new[0].FullName -Raw)" -ForegroundColor Gray }
Write-Host ''
Write-Host 'Fin de la demo.' -ForegroundColor Cyan
