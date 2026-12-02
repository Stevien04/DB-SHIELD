<#
.SYNOPSIS
    Prepara la carpeta que se sube a db-shield.lat para la instalación con un comando.

.DESCRIPTION
    Toma dist-windows\dbshield.dll e install-dbshield.ps1, calcula sus SHA-256 y escribe
    instalar-mysql.ps1 con esas huellas. Deja la misma estructura que tendrá la web:

      dist-windows\publicar\instalar-mysql.ps1                  -> https://db-shield.lat/instalar-mysql.ps1
      dist-windows\publicar\descargas\windows\dbshield.dll      -> https://db-shield.lat/descargas/windows/dbshield.dll
      dist-windows\publicar\descargas\windows\install-dbshield.ps1

    Hay que volver a ejecutarlo (y subir los tres archivos juntos) cada vez que cambie el .dll o
    el script: si no, las huellas no coinciden y la instalación se detiene sin tocar nada.
#>
param([string]$Version = '2.0.0')
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$dist = Resolve-Path (Join-Path $here '..\..\dist-windows')
$out = Join-Path $dist 'publicar'
$files = Join-Path $out 'descargas\windows'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $files | Out-Null

Copy-Item (Join-Path $dist 'dbshield.dll') $files
Copy-Item (Join-Path $here 'install-dbshield.ps1') $files
$dllHash = (Get-FileHash -Algorithm SHA256 (Join-Path $files 'dbshield.dll')).Hash.ToLower()
$ps1Hash = (Get-FileHash -Algorithm SHA256 (Join-Path $files 'install-dbshield.ps1')).Hash.ToLower()

$template = [IO.File]::ReadAllText((Join-Path $here 'instalar-mysql.ps1'))
if ($template -match '[^\x00-\x7F]') { throw 'instalar-mysql.ps1 debe ser solo ASCII.' }
$filled = $template.Replace('@@VERSION@@', $Version).Replace('@@SHA256_DLL@@', $dllHash).Replace('@@SHA256_PS1@@', $ps1Hash)
[IO.File]::WriteAllText((Join-Path $out 'instalar-mysql.ps1'), $filled, (New-Object Text.UTF8Encoding $false))

Write-Host "Listo para subir: $out" -ForegroundColor Green
Get-ChildItem $out -Recurse -File | ForEach-Object {
    '  {0}  {1,10:N0} bytes  {2}' -f $_.FullName.Substring($out.Length + 1).Replace('\', '/'), $_.Length, (Get-FileHash -Algorithm SHA256 $_.FullName).Hash.ToLower()
}
