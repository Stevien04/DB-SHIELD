<#
.SYNOPSIS
    Instala, actualiza o quita el plugin DB-Shield en las instancias de MySQL de Windows.

.DESCRIPTION
    Detecta los servicios de Windows que ejecutan mysqld.exe (MySQL 8.0, 8.4 y 9.x). Para cada
    instancia elegida:
      1. copia dbshield.dll a su carpeta de plugins (@@plugin_dir);
      2. escribe dbshield.cnf junto a my.ini (o en la carpeta de datos), legible solo por
         Administradores, SYSTEM y la cuenta del servicio, porque guarda la clave del panel;
      3. crea la carpeta de eventos con permiso de escritura para la cuenta del servicio;
      4. ejecuta INSTALL PLUGIN (si ya estaba, primero UNINSTALL, en otra conexión);
      5. verifica con un usuario temporal que un ataque se bloquea y una consulta normal pasa.
    MariaDB no se toca: su API de auditoría no puede bloquear (ahí se usa el agente).

    La contraseña del administrador de MySQL nunca va en la línea de comandos de mysql.exe:
    se pasa en un archivo temporal de opciones que solo puede leer quien ejecuta el script.

.EXAMPLE
    .\install-dbshield.ps1 -Action List
.EXAMPLE
    .\install-dbshield.ps1 -Action Install -AgentKey dba_... -Service MySQL84
.EXAMPLE
    .\install-dbshield.ps1 -Action Uninstall -Service MySQL84
#>
[CmdletBinding()]
param(
    [ValidateSet('List', 'Install', 'Uninstall')]
    [string]$Action = 'List',
    # Servicios de Windows a tocar (por ejemplo MySQL84). Vacío: todas las instancias compatibles.
    [string[]]$Service = @(),
    # Clave de esta base en el panel (dba_...). Vacío: se conserva la que ya hubiera; si no hay,
    # el plugin protege igual pero no avisa al panel.
    [string]$AgentKey = '',
    [string]$ControlUrl = 'https://db-shield.lat',
    [ValidateSet('block', 'detect')]
    [string]$Mode = 'block',
    [string]$ExemptUsers = 'root',
    [string]$AdminUser = 'root',
    # Si no se da: variable DBSHIELD_ADMIN_PASSWORD; si tampoco, se pregunta (puede ser vacía).
    [string]$AdminPassword = $null,
    # JSON con estos mismos parámetros (lo usa Setup.exe). Se borra al leerlo.
    [string]$ParamsFile = '',
    [string]$DllPath = '',
    [switch]$SkipVerify,
    # Al desinstalar, borrar también la carpeta de eventos.
    [switch]$Purge,
    [string]$LogFile = '',
    # Con -Action List: escribe las instancias como "servicio|version|puerto|1/0|motivo" (Setup.exe).
    [string]$ListFile = '',
    # No preguntar la contraseña: DBSHIELD_ADMIN_PASSWORD o vacía (instalación desatendida).
    [switch]$NoPrompt
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$script:Utf8 = New-Object System.Text.UTF8Encoding $false

# ---------------------------------------------------------------- utilidades

function Write-Log([string]$Message, [string]$Level = 'INFO') {
    $line = '{0} [{1}] {2}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Level, $Message
    switch ($Level) {
        'ERROR' { Write-Host $Message -ForegroundColor Red }
        'WARN' { Write-Host $Message -ForegroundColor Yellow }
        'OK' { Write-Host $Message -ForegroundColor Green }
        default { Write-Host $Message }
    }
    if ($LogFile) { [IO.File]::AppendAllText($LogFile, $line + "`r`n", $script:Utf8) }
}

function Test-Admin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    return (New-Object Security.Principal.WindowsPrincipal $id).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function New-RandomText([int]$Length) {
    $chars = [char[]]'abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'
    $bytes = New-Object byte[] $Length
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
}

# Cuenta del servicio -> identificador para icacls (SID cuando es una cuenta conocida, para que
# funcione en Windows en cualquier idioma).
function Get-ServiceAccountId([string]$StartName) {
    switch -Regex ($StartName) {
        '^(LocalSystem|NT AUTHORITY\\SYSTEM)$' { return '*S-1-5-18' }
        '^NT AUTHORITY\\NetworkService$' { return '*S-1-5-20' }
        '^NT AUTHORITY\\LocalService$' { return '*S-1-5-19' }
        '^NT SERVICE\\' { return $StartName }
        '^\.\\(.+)$' { return "$env:COMPUTERNAME\$($Matches[1])" }
        default { return $StartName }
    }
}

function Invoke-Icacls([string[]]$Arguments) {
    $out = & icacls.exe @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "icacls $($Arguments -join ' '): $out" }
}

# ---------------------------------------------------------------- instancias

function Get-IniValue([string]$Path, [string]$Section, [string]$Key) {
    if (-not $Path -or -not (Test-Path -LiteralPath $Path)) { return $null }
    $current = ''
    foreach ($raw in [IO.File]::ReadAllLines($Path)) {
        $line = $raw.Trim()
        if ($line -match '^\[(.+)\]$') { $current = $Matches[1].Trim().ToLower(); continue }
        if ($current -eq $Section -and $line -match "^$Key\s*=\s*(.+)$") { return $Matches[1].Trim().Trim('"') }
    }
    return $null
}

function Get-MySqlInstances {
    $result = @()
    $services = Get-CimInstance Win32_Service | Where-Object { $_.PathName -match 'mysqld(\.exe)?' }
    foreach ($svc in $services) {
        $path = $svc.PathName
        if ($path -match '^\s*"([^"]+)"') { $exe = $Matches[1] } else { $exe = ($path -split '\s+')[0] }
        $defaults = $null
        if ($path -match '--defaults-file[= ]"([^"]+)"') { $defaults = $Matches[1] }
        elseif ($path -match '--defaults-file[= ](\S+)') { $defaults = $Matches[1] }
        $bin = Split-Path -Parent $exe
        $versionText = ''
        try { $versionText = (& $exe --version 2>&1 | Out-String).Trim() } catch { $versionText = '' }
        $version = $null
        if ($versionText -match 'Ver\s+(\d+\.\d+\.\d+)') { $version = [version]$Matches[1] }
        $port = Get-IniValue $defaults 'mysqld' 'port'
        if (-not $port) { $port = '3306' }
        $isMaria = $versionText -match 'MariaDB'
        $supported = (-not $isMaria) -and $version -and (
            ($version.Major -eq 8 -and ($version.Minor -eq 0 -or $version.Minor -eq 4)) -or $version.Major -eq 9)
        $reason = ''
        if ($isMaria) { $reason = 'MariaDB: su API de auditoria no puede bloquear; use el agente de DB-Shield' }
        elseif (-not $version) { $reason = 'no se pudo leer la version de mysqld.exe' }
        elseif (-not $supported) { $reason = "MySQL $version no soportado (8.0, 8.4 o 9.x)" }
        $result += [pscustomobject]@{
            Service     = $svc.Name
            State       = $svc.State
            StartName   = $svc.StartName
            Exe         = $exe
            Client      = Join-Path $bin 'mysql.exe'
            DefaultsFile = $defaults
            Port        = [int]$port
            Version     = $version
            VersionText = $versionText
            Supported   = [bool]$supported
            Reason      = $reason
        }
    }
    return $result
}

# Ejecuta SQL con mysql.exe. Cada llamada es una conexión nueva (INSTALL y UNINSTALL del mismo
# plugin no pueden ir en la misma conexión).
function Invoke-MySql($Instance, [string]$Sql, [string]$User, [string]$Password) {
    $opt = Join-Path $env:TEMP ('dbshield-' + [guid]::NewGuid().ToString('N') + '.cnf')
    $escaped = $Password.Replace('\', '\\').Replace('"', '\"')
    $text = "[client]`r`nuser=`"$User`"`r`npassword=`"$escaped`"`r`nhost=127.0.0.1`r`nport=$($Instance.Port)`r`n"
    [IO.File]::WriteAllText($opt, $text, $script:Utf8)
    try {
        Invoke-Icacls @($opt, '/inheritance:r', '/grant:r', "$([Security.Principal.WindowsIdentity]::GetCurrent().Name):F")
        $prev = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $out = & $Instance.Client "--defaults-extra-file=$opt" --batch --raw --skip-column-names "--execute=$Sql" 2>&1
        $code = $LASTEXITCODE
        $ErrorActionPreference = $prev
    } finally {
        Remove-Item -LiteralPath $opt -Force -ErrorAction SilentlyContinue
    }
    $lines = @($out | ForEach-Object { "$_" } | Where-Object { $_ -notmatch 'Using a password on the command line' })
    return [pscustomobject]@{ Ok = ($code -eq 0); Output = ($lines -join "`n").Trim() }
}

function Invoke-Admin($Instance, [string]$Sql) {
    $r = Invoke-MySql $Instance $Sql $script:AdminUserName $script:AdminPass
    if (-not $r.Ok) { throw "MySQL ($($Instance.Service)): $($r.Output)" }
    return $r.Output
}

function Get-ServerInfo($Instance) {
    $row = Invoke-Admin $Instance "SELECT @@plugin_dir, @@datadir, @@version, IFNULL((SELECT PLUGIN_STATUS FROM information_schema.PLUGINS WHERE PLUGIN_NAME='dbshield'),'-')"
    $f = $row -split "`t"
    $dataDir = $f[1].TrimEnd('\', '/')
    $instanceDir = Split-Path -Parent $dataDir
    $standard = Test-Path -LiteralPath (Join-Path $instanceDir 'my.ini')
    if ($standard) {
        $cnf = Join-Path $instanceDir 'dbshield.cnf'
        $events = Join-Path $instanceDir 'Uploads\dbshield_events'
    } else {
        $cnf = Join-Path $dataDir 'dbshield.cnf'
        $events = Join-Path $instanceDir 'dbshield_events'
    }
    return [pscustomobject]@{
        PluginDir = $f[0].TrimEnd('\', '/'); DataDir = $dataDir; Version = $f[2]
        PluginStatus = $f[3]; ConfigFile = $cnf; EventsDir = $events
    }
}

# ---------------------------------------------------------------- acciones

function Copy-PluginDll($Instance, [string]$Target) {
    for ($i = 1; $i -le 10; $i++) {
        try { Copy-Item -LiteralPath $script:Dll -Destination $Target -Force; return } catch [System.IO.IOException] {
            Start-Sleep -Milliseconds 500
        }
    }
    # MySQL todavía tiene cargada la versión anterior: se reinicia el servicio para soltarla.
    Write-Log "  dbshield.dll sigue en uso; se reinicia el servicio $($Instance.Service) para reemplazarlo." 'WARN'
    Stop-Service -Name $Instance.Service -Force
    Copy-Item -LiteralPath $script:Dll -Destination $Target -Force
    Start-Service -Name $Instance.Service
    Start-Sleep -Seconds 2
}

function Write-PluginConfig($Info, $Instance) {
    $key = $AgentKey.Trim()
    if (-not $key -and (Test-Path -LiteralPath $Info.ConfigFile)) {
        $old = Get-IniValue $Info.ConfigFile '' 'agent_key'
        if ($old) { $key = $old; Write-Log '  Se conserva la clave del panel que ya estaba configurada.' }
    }
    $lines = @(
        ('# DB-Shield para MySQL. Generado por install-dbshield.ps1 el ' + (Get-Date -Format 'yyyy-MM-dd HH:mm')),
        '# Para aplicar cambios: UNINSTALL PLUGIN dbshield; (y en otra conexion) INSTALL PLUGIN dbshield SONAME ''dbshield.dll'';',
        "mode = $Mode",
        "exempt_users = $ExemptUsers",
        "events_dir = $($Info.EventsDir)"
    )
    if ($key) { $lines += "control_url = $ControlUrl"; $lines += "agent_key = $key" }
    if (Test-Path -LiteralPath $Info.ConfigFile) {
        Copy-Item -LiteralPath $Info.ConfigFile -Destination ($Info.ConfigFile + '.bak') -Force
        # La copia de seguridad puede llevar la clave: mismos permisos que el original.
        Invoke-Icacls @(($Info.ConfigFile + '.bak'), '/inheritance:r', '/grant:r', '*S-1-5-32-544:F', '*S-1-5-18:F')
    }
    [IO.File]::WriteAllText($Info.ConfigFile, ($lines -join "`r`n") + "`r`n", $script:Utf8)
    $account = Get-ServiceAccountId $Instance.StartName
    Invoke-Icacls @($Info.ConfigFile, '/inheritance:r', '/grant:r', '*S-1-5-32-544:F', '*S-1-5-18:F', "${account}:R")
    # Comprobación: el archivo tiene que decir lo que se pidió (evita un .cnf que el plugin ignore).
    if ((Get-IniValue $Info.ConfigFile '' 'mode') -ne $Mode -or (Get-IniValue $Info.ConfigFile '' 'events_dir') -ne $Info.EventsDir) {
        throw "dbshield.cnf no quedo como se esperaba ($($Info.ConfigFile))"
    }
    return [bool]$key
}

function Test-Protection($Instance) {
    $user = 'dbshield_prueba'
    $pass = New-RandomText 24
    Invoke-Admin $Instance "DROP USER IF EXISTS '$user'@'127.0.0.1'; CREATE USER '$user'@'127.0.0.1' IDENTIFIED BY '$pass'" | Out-Null
    try {
        $attack = Invoke-MySql $Instance "SELECT 1 FROM DUAL WHERE 1=1 OR 1=1" $user $pass
        $normal = Invoke-MySql $Instance "SELECT 'ok'" $user $pass
    } finally {
        Invoke-Admin $Instance "DROP USER IF EXISTS '$user'@'127.0.0.1'" | Out-Null
    }
    $blocked = (-not $attack.Ok) -and ($attack.Output -match '3164') -and ($attack.Output -match 'TAUTOLOGIA_OR')
    $passes = $normal.Ok -and ($normal.Output -eq 'ok')
    if ($Mode -eq 'detect') { $blocked = $attack.Ok }
    return [pscustomobject]@{ Blocked = $blocked; NormalPasses = $passes; AttackOutput = $attack.Output; NormalOutput = $normal.Output }
}

function Install-Instance($Instance) {
    Write-Log "== $($Instance.Service) (MySQL $($Instance.Version), puerto $($Instance.Port))"
    if ($Instance.State -ne 'Running') { throw "el servicio no esta en marcha ($($Instance.State))" }
    $info = Get-ServerInfo $Instance
    if ($info.PluginStatus -ne '-') {
        Write-Log "  Ya tenia el plugin ($($info.PluginStatus)): se reinstala."
        Invoke-Admin $Instance 'UNINSTALL PLUGIN dbshield' | Out-Null
    }
    $target = Join-Path $info.PluginDir 'dbshield.dll'
    Copy-PluginDll $Instance $target
    Write-Log "  Plugin copiado en $target"
    $account = Get-ServiceAccountId $Instance.StartName
    New-Item -ItemType Directory -Force -Path (Join-Path $info.EventsDir 'pending-history') | Out-Null
    Invoke-Icacls @($info.EventsDir, '/grant', "${account}:(OI)(CI)M")
    Write-Log "  Carpeta de eventos: $($info.EventsDir)"
    $linked = Write-PluginConfig $info $Instance
    Write-Log "  Configuracion: $($info.ConfigFile) (modo $Mode$(if ($linked) { ', con aviso al panel' } else { ', sin clave del panel' }))"
    # Justo después de UNINSTALL, MySQL puede tardar en soltar el plugin anterior
    # (ERROR 1125 "Function 'dbshield' already exists"): se reintenta unos segundos.
    for ($try = 1; $try -le 15; $try++) {
        $r = Invoke-MySql $Instance "INSTALL PLUGIN dbshield SONAME 'dbshield.dll'" $script:AdminUserName $script:AdminPass
        if ($r.Ok) { break }
        if ($r.Output -notmatch '1125' -or $try -eq 15) { throw "MySQL ($($Instance.Service)): $($r.Output)" }
        Start-Sleep -Seconds 1
    }
    $status =Invoke-Admin $Instance "SELECT PLUGIN_STATUS FROM information_schema.PLUGINS WHERE PLUGIN_NAME='dbshield'"
    if ($status -ne 'ACTIVE') { throw "INSTALL PLUGIN termino pero el estado es '$status'" }
    Write-Log '  INSTALL PLUGIN: ACTIVE'
    # El plugin escribe en el log de errores de MySQL qué configuración cargó.
    $errLog = Invoke-Admin $Instance 'SELECT @@log_error'
    if ($errLog -and -not [IO.Path]::IsPathRooted($errLog)) { $errLog = Join-Path $info.DataDir $errLog }
    if ($errLog -and (Test-Path -LiteralPath $errLog)) {
        $loaded = Get-Content -LiteralPath $errLog -Encoding UTF8 -Tail 50 | Where-Object { $_ -match '^\[DB-Shield\] Plugin activo' } | Select-Object -Last 1
        if ($loaded) { Write-Log "  MySQL dice: $loaded" }
    }
    if (-not $SkipVerify) {
        $t = Test-Protection $Instance
        if (-not $t.Blocked) { throw "la verificacion fallo: el ataque de prueba no se bloqueo ($($t.AttackOutput))" }
        if (-not $t.NormalPasses) { throw "la verificacion fallo: una consulta normal no paso ($($t.NormalOutput))" }
        Write-Log "  Verificado: el ataque de prueba se $(if ($Mode -eq 'block') { 'bloqueo' } else { 'detecto' }) y la consulta normal paso (usuario temporal dbshield_prueba, ya borrado)."
    }
    Write-Log "  $($Instance.Service): protegido." 'OK'
}

function Uninstall-Instance($Instance) {
    Write-Log "== $($Instance.Service) (MySQL $($Instance.Version), puerto $($Instance.Port))"
    $info = Get-ServerInfo $Instance
    if ($info.PluginStatus -ne '-') {
        Invoke-Admin $Instance 'UNINSTALL PLUGIN dbshield' | Out-Null
        Write-Log '  UNINSTALL PLUGIN: hecho.'
    } else {
        Write-Log '  El plugin no estaba instalado.'
    }
    $dll = Join-Path $info.PluginDir 'dbshield.dll'
    if (Test-Path -LiteralPath $dll) {
        $removed = $false
        for ($i = 1; $i -le 10 -and -not $removed; $i++) {
            try { Remove-Item -LiteralPath $dll -Force; $removed = $true } catch { Start-Sleep -Milliseconds 500 }
        }
        if ($removed) { Write-Log "  Borrado $dll" } else { Write-Log "  $dll sigue en uso; se borrara al reiniciar MySQL o puede borrarlo a mano." 'WARN' }
    }
    foreach ($f in @($info.ConfigFile, ($info.ConfigFile + '.bak'))) {
        if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force; Write-Log "  Borrado $f" }
    }
    if ($Purge -and (Test-Path -LiteralPath $info.EventsDir)) {
        Remove-Item -LiteralPath $info.EventsDir -Recurse -Force
        Write-Log "  Borrada la carpeta de eventos $($info.EventsDir)"
    }
    Write-Log "  $($Instance.Service): DB-Shield quitado." 'OK'
}

# ---------------------------------------------------------------- inicio

# Un [string] sin valor es '' y no $null: hay que mirar si el parámetro se dio de verdad.
$passwordGiven = $PSBoundParameters.ContainsKey('AdminPassword')
if ($ParamsFile) {
    $p =Get-Content -LiteralPath $ParamsFile -Raw -Encoding UTF8 | ConvertFrom-Json
    Remove-Item -LiteralPath $ParamsFile -Force -ErrorAction SilentlyContinue
    foreach ($name in 'Action', 'AgentKey', 'ControlUrl', 'Mode', 'ExemptUsers', 'AdminUser', 'AdminPassword', 'LogFile') {
        if ($p.PSObject.Properties[$name] -and $null -ne $p.$name) { Set-Variable -Name $name -Value ([string]$p.$name) }
    }
    if ($p.PSObject.Properties['Service'] -and $p.Service) { $Service = @($p.Service -split '[,;]' | ForEach-Object { $_.Trim() } | Where-Object { $_ }) }
    if ($p.PSObject.Properties['SkipVerify'] -and $p.SkipVerify) { $SkipVerify = [switch]$true }
    if ($p.PSObject.Properties['Purge'] -and $p.Purge) { $Purge = [switch]$true }
    if ($p.PSObject.Properties['NoPrompt'] -and $p.NoPrompt) { $NoPrompt = [switch]$true }
    if ($p.PSObject.Properties['AdminPassword'] -and $null -ne $p.AdminPassword) { $passwordGiven = $true }
}
if (-not $DllPath) { $DllPath = Join-Path $PSScriptRoot 'dbshield.dll' }
$script:Dll = $DllPath
# Con -File, "-Service MySQL84,MySQL80" llega como un solo texto.
$Service = @($Service | ForEach-Object { $_ -split '[,;]' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

$instances = @(Get-MySqlInstances)
if ($Action -eq 'List' -and $ListFile) {
    $rows = @($instances | ForEach-Object { '{0}|{1}|{2}|{3}|{4}' -f $_.Service, $_.Version, $_.Port, [int]$_.Supported, $_.Reason })
    [IO.File]::WriteAllText($ListFile, ($rows -join "`r`n"), $script:Utf8)
    exit 0
}
if ($Action -eq 'List') {
    if (-not $instances) { Write-Log 'No se encontro ningun servicio de MySQL.' 'WARN'; exit 2 }
    $instances | Select-Object Service, State, Version, Port, Supported, Reason | Format-Table -AutoSize | Out-String | Write-Host
    exit 0
}

# Smart App Control bloquea los .dll sin firma, a veces recién al reiniciar: MySQL arrancaría SIN
# protección y sin avisar. Mientras dbshield.dll no tenga una firma válida, no se instala ahí.
if ($Action -eq 'Install' -and (Test-Path -LiteralPath $script:Dll) -and (Get-AuthenticodeSignature -LiteralPath $script:Dll).Status -ne 'Valid') {
    $sac = 0
    try { $sac = [int](Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\CI\Policy' -ErrorAction Stop).VerifiedAndReputablePolicyState } catch { $sac = 0 }
    if ($sac -eq 1) {
        Write-Log 'Este Windows tiene Smart App Control activo y dbshield.dll aun no lleva firma digital.' 'ERROR'
        Write-Log 'Windows podria bloquearlo al reiniciar y dejar la base sin proteccion: no se instala nada.' 'ERROR'
        Write-Log 'En este equipo use el agente de DB-Shield. No hace falta desactivar Smart App Control.' 'WARN'
        exit 4
    }
    if ($sac -eq 2) { Write-Log 'Smart App Control esta en evaluacion: si Windows lo activa, podria bloquear el plugin. Revise la proteccion tras reiniciar.' 'WARN' }
}
if (-not (Test-Admin)) { Write-Log 'Ejecute este script como administrador.' 'ERROR'; exit 3 }
if ($Action -eq 'Install') {
    if (-not (Test-Path -LiteralPath $script:Dll)) { Write-Log "No se encuentra $($script:Dll)" 'ERROR'; exit 3 }
    if ($AgentKey -and $AgentKey.Trim() -notmatch '^dba_\S{43}$') { Write-Log 'La clave del panel no tiene el formato dba_... (47 caracteres).' 'ERROR'; exit 3 }
    if ($ControlUrl -notmatch '^https://') { Write-Log 'La URL del panel debe empezar por https://' 'ERROR'; exit 3 }
}
if (-not $passwordGiven -or ($AdminPassword -eq '' -and $env:DBSHIELD_ADMIN_PASSWORD)) {
    if ($env:DBSHIELD_ADMIN_PASSWORD) { $AdminPassword = $env:DBSHIELD_ADMIN_PASSWORD }
    elseif (-not $NoPrompt -and [Environment]::UserInteractive -and $Host.Name -eq 'ConsoleHost') {
        $secure = Read-Host "Contrasena de '$AdminUser' en MySQL (vacia si no tiene)" -AsSecureString
        $AdminPassword = [Runtime.InteropServices.Marshal]::PtrToStringUni([Runtime.InteropServices.Marshal]::SecureStringToGlobalAllocUnicode($secure))
    } else { $AdminPassword = '' }
}
# El administrador que instala tiene que quedar exento: si no, el plugin le bloquearía el
# CREATE USER de la verificación y el UNINSTALL PLUGIN.
if ($Action -eq 'Install' -and @($ExemptUsers -split ',' | ForEach-Object { $_.Trim() }) -notcontains $AdminUser) {
    $ExemptUsers = "$ExemptUsers, $AdminUser"
    Write-Log "'$AdminUser' se agrega a los usuarios exentos (administra el plugin)."
}
$script:AdminUserName = $AdminUser
$script:AdminPass = [string]$AdminPassword

$selected = @($instances | Where-Object { $_.Supported -and ($Service.Count -eq 0 -or $Service -contains $_.Service) })
foreach ($skip in @($instances | Where-Object { -not $_.Supported -and ($Service.Count -eq 0 -or $Service -contains $_.Service) })) {
    Write-Log "Se omite $($skip.Service): $($skip.Reason)" 'WARN'
}
foreach ($name in $Service) {
    if (-not ($instances | Where-Object { $_.Service -eq $name })) { Write-Log "No existe el servicio $name" 'WARN' }
}
if (-not $selected) { Write-Log 'No hay instancias de MySQL compatibles que tocar.' 'ERROR'; exit 2 }

$failed = 0
foreach ($inst in $selected) {
    try {
        if ($Action -eq 'Install') { Install-Instance $inst } else { Uninstall-Instance $inst }
    } catch {
        $failed++
        Write-Log "  $($inst.Service): $($_.Exception.Message)" 'ERROR'
    }
}
if ($failed) { Write-Log "Terminado con errores en $failed de $($selected.Count) instancia(s)." 'ERROR'; exit 1 }
Write-Log "Terminado: $($selected.Count) instancia(s)." 'OK'
exit 0
