#requires -Version 5.1
[CmdletBinding()]
param(
    [switch]$Inicializar,
    [string]$Apk = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\app-release-unsigned.apk'),
    [string]$Destino = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\Recorder-Intech.apk')
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'Se requiere Windows y la cuenta propietaria de la firma.' }
Add-Type -AssemblyName System.Security
$carpeta = Join-Path $env:LOCALAPPDATA 'RecorderIntech\Firma'
$almacen = Join-Path $carpeta 'recorder.p12'
$secreto = Join-Path $carpeta 'clave.dpapi'
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\keytool.exe' } else { (Get-Command keytool.exe).Source }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$firmador = Join-Path $sdk 'build-tools\36.0.0\apksigner.bat'
if (!(Test-Path -LiteralPath $Apk -PathType Leaf)) { throw 'Compila primero :app:assembleRelease.' }
if (!(Test-Path -LiteralPath $firmador)) { throw 'Se requiere Android SDK Build Tools 36.0.0.' }
if ($env:INTECH_PKCS12_PASSWORD) { throw 'El entorno de firma ya esta ocupado.' }
try {
    if ($Inicializar) {
        if ((Test-Path -LiteralPath $almacen) -or (Test-Path -LiteralPath $secreto)) {
            throw 'Ya hay una identidad de firma. No se sobrescribira.'
        }
        [void][IO.Directory]::CreateDirectory($carpeta)
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $protegido = [Security.Cryptography.ProtectedData]::Protect($bytes, $null, 'CurrentUser')
        $archivo = [IO.File]::Open($secreto, 'CreateNew', 'Write', 'None')
        try { $archivo.Write($protegido, 0, $protegido.Length) } finally { $archivo.Dispose() }
        $env:INTECH_PKCS12_PASSWORD = [Convert]::ToBase64String($bytes)
        & $java -genkeypair -keystore $almacen -storetype PKCS12 -alias recorder-intech -storepass:env INTECH_PKCS12_PASSWORD -keyalg RSA -keysize 3072 -validity 12000 -dname 'CN=Recorder Intech Release' -noprompt
        if ($LASTEXITCODE -ne 0) { throw 'No se pudo inicializar la firma.' }
    } else {
        if (!(Test-Path -LiteralPath $almacen) -or !(Test-Path -LiteralPath $secreto)) {
            throw 'Falta la identidad de firma. Restaura la copia original. Usa -Inicializar solo la primera vez.'
        }
        $bytes = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($secreto), $null, 'CurrentUser')
        $env:INTECH_PKCS12_PASSWORD = [Convert]::ToBase64String($bytes)
    }
    & $firmador sign --ks $almacen --ks-key-alias recorder-intech --ks-pass env:INTECH_PKCS12_PASSWORD --v4-signing-enabled false --debuggable-apk-permitted false --out $Destino $Apk
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo firmar el APK.' }
} finally {
    Remove-Item Env:INTECH_PKCS12_PASSWORD -ErrorAction SilentlyContinue
    if ($bytes) { [array]::Clear($bytes, 0, $bytes.Length) }
}
& $firmador verify --verbose --print-certs $Destino
if ($LASTEXITCODE -ne 0) { throw 'La firma no paso la verificacion.' }
