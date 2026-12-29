# Signs a personal arm64 build. The key and DPAPI-protected password stay outside the repository.
[CmdletBinding()]
param(
    [string]$KeyDirectory = (Join-Path $env:USERPROFILE '.android\dotcha-private'),
    [string]$Sdk = $env:ANDROID_HOME,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$projectRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
if ($env:OS -ne 'Windows_NT') { throw 'Use this helper only on Windows. It uses Windows DPAPI.' }
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
$env:ANDROID_HOME = $Sdk
$buildTools = Join-Path $Sdk 'build-tools\36.0.0'
$keyTool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$apksigner = Join-Path $buildTools 'apksigner.bat'
$zipalign = Join-Path $buildTools 'zipalign.exe'
foreach ($file in @($keyTool, $apksigner, $zipalign)) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing build tool $file" }
}
if ([IO.Path]::GetFullPath($KeyDirectory).StartsWith($projectRoot,[StringComparison]::OrdinalIgnoreCase)) {
    throw 'Store the signing key outside the Android project.'
}
Push-Location $projectRoot
try {
    if (!$SkipBuild) {
        & .\gradlew.bat :app:assembleRelease --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }
    }
    $apk = Join-Path $projectRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
    if (!(Test-Path -LiteralPath $apk)) { throw 'Build assembleRelease first.' }
    $metadata = Get-Content -LiteralPath (Join-Path (Split-Path $apk) 'output-metadata.json') -Raw | ConvertFrom-Json
    if ($metadata.applicationId -ne 'uk.plexpoint.dotcha' -or $metadata.variantName -ne 'release') {
        throw 'Unexpected build variant.'
    }
    $version = $metadata.elements[0].versionName
    if ($version -notmatch '^[0-9.]+$') { throw 'Unexpected version.' }
    $output = Join-Path $projectRoot 'dist'
    [IO.Directory]::CreateDirectory($output) | Out-Null
    $signed = Join-Path $output "Dotcha-$version-S24-Ultra.apk"
    $store = Join-Path $KeyDirectory 'dotcha.p12'
    $secret = Join-Path $KeyDirectory 'dotcha.pass'
    if (Test-Path -LiteralPath $store) {
        if (!(Test-Path -LiteralPath $secret)) { throw 'Missing protected password for the existing signing key.' }
        $secure = ConvertTo-SecureString (Get-Content -LiteralPath $secret -Raw).Trim()
        $env:DOTCHA_STOREPASS = [System.Net.NetworkCredential]::new('', $secure).Password
    } else {
        if (Test-Path -LiteralPath $secret) { throw 'Restore the existing keystore before signing.' }
        [IO.Directory]::CreateDirectory($KeyDirectory) | Out-Null
        $bytes = [byte[]]::new(36)
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        $env:DOTCHA_STOREPASS = [Convert]::ToBase64String($bytes)
        $secure = ConvertTo-SecureString $env:DOTCHA_STOREPASS -AsPlainText -Force
        $protectedPassword = ConvertFrom-SecureString $secure
        & $keyTool -genkeypair -keystore $store -alias dotcha -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Dotcha Android, OU=Personal development' -storepass:env DOTCHA_STOREPASS -keypass:env DOTCHA_STOREPASS
        if ($LASTEXITCODE -ne 0) { throw 'Signing key creation failed.' }
        [IO.File]::WriteAllText($secret, $protectedPassword, [Text.Encoding]::ASCII)
    }
    & $apksigner sign --ks $store --ks-key-alias dotcha --ks-pass env:DOTCHA_STOREPASS --key-pass env:DOTCHA_STOREPASS --v4-signing-enabled false --out $signed $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }
    & $apksigner verify --verbose --print-certs $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    & $zipalign -c -P 16 4 $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment verification failed.' }
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $signed).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$signed.sha256", "$hash  $([IO.Path]::GetFileName($signed))" + [Environment]::NewLine, [Text.Encoding]::ASCII)
    Write-Output "Verified $signed"
    Write-Output "SHA256 $hash"
} finally {
    Remove-Item -LiteralPath 'Env:DOTCHA_STOREPASS' -ErrorAction SilentlyContinue
    if ($secure) { $secure.Dispose() }
    Pop-Location
}
