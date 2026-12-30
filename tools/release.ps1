# Publica una versión nueva de las dos apps en GitHub Releases.
# Uso:  powershell -ExecutionPolicy Bypass -File tools\release.ps1 -Version 0.3.0 -Notes "Modelo 3D nuevo"
# Los radios y celulares con la app la detectan solos (o con "Buscar actualización").
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Notes = ""
)
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..')
Set-Location $root

$git = 'C:\Program Files\Git\cmd\git.exe'
$gh = (Get-Command gh -ErrorAction SilentlyContinue).Source
if (-not $gh) { $gh = Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages" -Recurse -Filter gh.exe | Select-Object -First 1 -ExpandProperty FullName }
if (-not (Test-Path 'keystore\keystore.properties')) { throw 'Falta keystore\keystore.properties: sin la llave las apps no se podrán actualizar.' }

# 0. Pruebas automáticas (antes de tocar la versión: si fallan no se publica nada)
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot'
& .\gradlew.bat :hmi:testReleaseUnitTest --console=plain -q
if ($LASTEXITCODE -ne 0) { throw 'Fallaron las pruebas: no se publica' }

# 1. Subir versión (versionCode +1)
$propsPath = Join-Path $root 'gradle.properties'
$props = [System.IO.File]::ReadAllLines($propsPath, [System.Text.Encoding]::UTF8)
$code = [int](($props | Where-Object { $_ -match '^hmi.versionCode=' }) -replace 'hmi.versionCode=', '') + 1
$props = $props -replace '^hmi.versionName=.*', "hmi.versionName=$Version" -replace '^hmi.versionCode=.*', "hmi.versionCode=$code"
[System.IO.File]::WriteAllLines($propsPath, $props, (New-Object System.Text.UTF8Encoding $false))
Write-Host "Versión $Version (code $code)"

# 2. Compilar
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot'
& .\gradlew.bat :app:assembleRelease :phone:assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación' }
New-Item -ItemType Directory -Force dist | Out-Null
Copy-Item app\build\outputs\apk\release\app-release.apk dist\hilux-hmi.apk -Force
Copy-Item phone\build\outputs\apk\release\phone-release.apk dist\hilux-link.apk -Force

# 3. Commit + etiqueta + push
$ErrorActionPreference = 'Continue'   # git escribe avisos (p. ej. LF/CRLF) en stderr: no son errores
& $git add -A
& $git commit -m "Versión $Version" | Out-Null
& $git tag "v$Version"
& $git push origin HEAD "v$Version"   # la etiqueta es ligera: --follow-tags no la subiría
if ($LASTEXITCODE -ne 0) { throw 'Falló git push' }

# 4. Release con los APK
if (-not $Notes) { $Notes = "Hilux HMI $Version" }
& $gh release create "v$Version" dist\hilux-hmi.apk dist\hilux-link.apk --title "Hilux HMI $Version" --notes $Notes
Write-Host "Publicado: v$Version"
