# DB-Shield para MySQL en Windows: instalacion con un comando.
#
#   irm https://db-shield.lat/instalar-mysql.ps1 | iex
#
# En PowerShell como administrador (si no lo es, se vuelve a abrir como administrador).
# Descarga dbshield.dll e install-dbshield.ps1, comprueba su SHA-256 y los ejecuta.
# NO PUBLICAR hasta firmar dbshield.dll: con Smart App Control, Windows puede dejar de cargarlo al
# reiniciar (error 4551) y MySQL arranca SIN proteccion. Microsoft Defender ademas marca como
# troyano los procesos lanzados con "irm ... | iex".
#
# Este archivo es una plantilla: preparar-descargas.ps1 rellena la version y las huellas.
# Solo ASCII: Invoke-RestMethod de PowerShell 5.1 puede leer mal los acentos.
#
# Desatendido (variables de entorno antes del comando):
#   DBSHIELD_KEY=dba_...  DBSHIELD_MODE=block|detect  DBSHIELD_SERVICES=MySQL84,MySQL80
#   DBSHIELD_YES=1 (no pregunta)  DBSHIELD_ADMIN_PASSWORD=... (si no, se pregunta; con
#   DBSHIELD_YES=1 y sin ella, se usa la contrasena vacia)
& {
    $ErrorActionPreference = 'Stop'
    $Version = '@@VERSION@@'
    $Hashes = [ordered]@{
        'dbshield.dll'         = '@@SHA256_DLL@@'
        'install-dbshield.ps1' = '@@SHA256_PS1@@'
    }
    $BaseUrl = 'https://db-shield.lat/descargas/windows'
    $SelfUrl = 'https://db-shield.lat/instalar-mysql.ps1'
    $Dest = Join-Path $env:ProgramFiles 'DB-Shield\MySQL'

    function Say([string]$Text, [string]$Color = 'Gray') { Write-Host $Text -ForegroundColor $Color }

    if ($Version.StartsWith('@@')) {
        Say 'Este script es la plantilla sin preparar (ejecute preparar-descargas.ps1).' Red; return
    }
    # Solo para pruebas: otro origen, y http unicamente hacia este mismo equipo.
    if ($env:DBSHIELD_BASE_URL) {
        if ($env:DBSHIELD_BASE_URL -notmatch '^(https://|http://(127\.0\.0\.1|localhost)(:\d+)?/)') {
            Say 'DBSHIELD_BASE_URL debe ser https:// (o http://127.0.0.1 para pruebas).' Red; return
        }
        $BaseUrl = $env:DBSHIELD_BASE_URL.TrimEnd('/')
        $SelfUrl = ($BaseUrl -replace '/descargas/windows$', '') + '/instalar-mysql.ps1'
    }

    Say ''
    Say "DB-Shield para MySQL $Version (Windows)" Cyan
    Say 'Protege MySQL desde dentro del motor: cada consulta se revisa antes de ejecutarse.'
    Say ''

    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    # No se relanza solo: un proceso nuevo con "powershell -Command irm ... | iex" en su linea de
    # comandos es justo lo que Microsoft Defender bloquea como Trojan:Win32/Commando.B!ml.
    if (-not (New-Object Security.Principal.WindowsPrincipal $id).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        Say 'Hace falta PowerShell como administrador:' Yellow
        Say '  1. Menu Inicio, escriba PowerShell, clic derecho > Ejecutar como administrador.' Yellow
        Say "  2. Pegue de nuevo:  irm $SelfUrl | iex" Yellow
        return
    }

    # PowerShell 5.1 puede no ofrecer TLS 1.2 por defecto.
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    } catch { }
    $ProgressPreference = 'SilentlyContinue'

    # 1. Descargar a una carpeta temporal y comprobar las huellas antes de tocar nada.
    $tmp = Join-Path $env:TEMP ('dbshield-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $tmp | Out-Null
    try {
        foreach ($name in $Hashes.Keys) {
            Say "Descargando $name..."
            try {
                Invoke-WebRequest -Uri "$BaseUrl/$name" -OutFile (Join-Path $tmp $name) -UseBasicParsing
            } catch {
                Say "No se pudo descargar $BaseUrl/$name : $($_.Exception.Message)" Red; return
            }
            $got = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $tmp $name)).Hash.ToLower()
            if ($got -ne $Hashes[$name].ToLower()) {
                Say "La huella SHA-256 de $name no coincide: no se instala nada." Red
                Say "  esperada: $($Hashes[$name])" Red
                Say "  obtenida: $got" Red
                return
            }
        }
        Say 'Archivos descargados y verificados (SHA-256).' Green
        New-Item -ItemType Directory -Force -Path $Dest | Out-Null
        foreach ($name in $Hashes.Keys) { Copy-Item -LiteralPath (Join-Path $tmp $name) -Destination $Dest -Force }
    } finally {
        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
    $script = Join-Path $Dest 'install-dbshield.ps1'
    $dll = Join-Path $Dest 'dbshield.dll'
    $ps = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'

    # 2. Instancias de MySQL de este equipo.
    Say ''
    & $ps -NoProfile -ExecutionPolicy Bypass -File $script -Action List
    if ($LASTEXITCODE -ne 0) { Say 'No hay nada que instalar en este equipo.' Yellow; return }

    $yes = $env:DBSHIELD_YES -eq '1'
    $services = [string]$env:DBSHIELD_SERVICES
    if (-not $yes -and -not $services) {
        $services = (Read-Host 'Servicios donde instalar, separados por comas (Enter = todos los compatibles)').Trim()
    }

    # 3. Clave del panel (opcional) y modo.
    $key = [string]$env:DBSHIELD_KEY
    if (-not $yes -and -not $key) {
        while ($true) {
            $key = (Read-Host 'Clave de esta base en el panel, dba_... (Enter = sin clave; se conserva la que ya hubiera)').Trim()
            if (-not $key -or $key -match '^dba_\S{43}$') { break }
            Say 'La clave debe empezar por dba_ y tener 47 caracteres.' Yellow
        }
    }
    if ($key -and $key -notmatch '^dba_\S{43}$') { Say 'La clave no tiene el formato dba_... (47 caracteres).' Red; return }
    $mode = if ($env:DBSHIELD_MODE) { $env:DBSHIELD_MODE.ToLower() } else { 'block' }
    if (-not $yes -and -not $env:DBSHIELD_MODE) {
        $answer = (Read-Host 'Modo: [B]loquear consultas peligrosas (recomendado) o [D]etectar y solo avisar (Enter = B)').Trim().ToUpper()
        if ($answer -eq 'D') { $mode = 'detect' }
    }
    if ($mode -notin 'block', 'detect') { Say "Modo desconocido: $mode" Red; return }
    if (-not $yes) {
        $where = if ($services) { $services } else { 'todas las instancias compatibles' }
        $ok = (Read-Host "Instalar DB-Shield en $where (modo $mode)? [S/n]").Trim().ToUpper()
        if ($ok -eq 'N') { Say 'Cancelado.' Yellow; return }
        Say 'A continuacion se pide la contrasena del administrador de MySQL (no se guarda).'
    }

    # 4. Instalar: los datos van en un archivo temporal que solo lee este usuario (no en la
    #    linea de comandos); el script lo borra al leerlo.
    $params = Join-Path $env:TEMP ('dbshield-' + [guid]::NewGuid().ToString('N') + '.json')
    $data = [ordered]@{ Action = 'Install'; Service = $services; AgentKey = $key; Mode = $mode; LogFile = (Join-Path $Dest 'instalacion.log') }
    if ($yes) { $data.NoPrompt = $true }
    [IO.File]::WriteAllText($params, ($data | ConvertTo-Json), (New-Object Text.UTF8Encoding $false))
    & icacls.exe $params /inheritance:r /grant:r "$($id.Name):F" | Out-Null
    & $ps -NoProfile -ExecutionPolicy Bypass -File $script -ParamsFile $params -DllPath $dll
    $code = $LASTEXITCODE
    Remove-Item -LiteralPath $params -Force -ErrorAction SilentlyContinue

    Say ''
    if ($code -eq 0) {
        Say 'Listo. DB-Shield protege MySQL en este equipo.' Green
    } else {
        Say "Hubo errores (codigo $code). Detalle: $(Join-Path $Dest 'instalacion.log')" Red
    }
    Say "Para actualizar: el mismo comando. Para quitarlo (como administrador):"
    Say "  powershell -ExecutionPolicy Bypass -File '$script' -Action Uninstall"
}
