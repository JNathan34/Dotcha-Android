# Verify this personal build and install it only on a single, authorized Galaxy S24 Ultra.
[CmdletBinding()]
param(
    [string]$Apk,
    [string]$Sdk = $env:ANDROID_HOME,
    [switch]$CheckOnly
)
$ErrorActionPreference = 'Stop'
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
if (!$Apk) {
    $name = 'Dotcha-1.0.7-S24-Ultra.apk'
    $Apk = Join-Path $PSScriptRoot $name
    if (!(Test-Path -LiteralPath $Apk)) { $Apk = Join-Path $PSScriptRoot "..\dist\$name" }
}
$Apk = (Resolve-Path -LiteralPath $Apk -ErrorAction Stop).ProviderPath
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
$aapt = Join-Path $Sdk 'build-tools\36.0.0\aapt2.exe'
$signer = Join-Path $Sdk 'build-tools\36.0.0\apksigner.bat'
foreach ($tool in @($adb, $aapt, $signer)) {
    if (!(Test-Path -LiteralPath $tool -PathType Leaf)) { throw "Missing Android SDK tool $tool" }
}

$expected = (Get-Content -LiteralPath "$Apk.sha256" -Raw).Trim().Split(' ')[0]
if ($expected -notmatch '^[0-9a-f]{64}$' -or (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash -ne $expected) {
    throw 'APK checksum failed. Copy the original APK and its matching checksum file again.'
}
$cert = & $signer verify --verbose --print-certs $Apk
if ($LASTEXITCODE -ne 0 -or !($cert -match 'v3 scheme \(APK Signature Scheme v3\): true')) {
    throw 'Invalid APK signature.'
}
$meta = & $aapt dump badging $Apk
if ($LASTEXITCODE -ne 0 -or !($meta -match "^package: name='uk\.plexpoint\.dotcha' ") -or
    !($meta -match "^native-code: 'arm64-v8a'") -or ($meta -match 'application-debuggable')) {
    throw 'Expected the Dotcha ARM64 release build.'
}
Write-Output "Verified Dotcha APK $expected"
$listing = & $adb devices -l
if ($LASTEXITCODE -ne 0) { throw 'Could not read the Android device list.' }
$targets = @(foreach ($line in $listing) {
    if ($line -match '^(\S+)\s+device\s+.*\bmodel:SM[_-]S928[A-Za-z0-9_]*(?:\s|$)') {
        $Matches[1]
    }
})
if ($targets.Count -eq 0) {
    $note = 'No authorized Galaxy S24 Ultra found. Connect it by USB, enable USB debugging and approve this PC on the phone. No device was changed.'
    if ($CheckOnly) { Write-Output $note; return }
    throw $note
}
if ($targets.Count -ne 1) { throw 'More than one S24 Ultra connection found. Leave only the intended USB connection and try again.' }
$serial = $targets[0]
function Invoke-DotchaDeviceCommand([string[]]$Arguments) {
    $value = & $adb -s $serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Android command failed. $($value -join ' ')" }
    return ($value -join [Environment]::NewLine).Trim()
}
$model = Invoke-DotchaDeviceCommand @('shell','getprop','ro.product.model')
$manufacturer = Invoke-DotchaDeviceCommand @('shell','getprop','ro.product.manufacturer')
$api = Invoke-DotchaDeviceCommand @('shell','getprop','ro.build.version.sdk')
$abi = Invoke-DotchaDeviceCommand @('shell','getprop','ro.product.cpu.abilist')
if ($model -notmatch '^SM-S928[A-Z0-9]*(?:/DS)?$' -or $manufacturer -ne 'samsung' -or [int]$api -lt 33 -or
    'arm64-v8a' -notin ($abi -split ',')) { throw 'Could not verify S24 Ultra device identity and compatibility.' }
Write-Output "Verified Samsung $model running Android API $api"
if ($CheckOnly) { Write-Output 'Check only. Nothing installed.'; return }
$install = Invoke-DotchaDeviceCommand @('install','-r',$Apk)
if ($install -notmatch '(?m)^Success\s*$') { throw "Install did not finish. $install" }
$location = Invoke-DotchaDeviceCommand @('shell','pm','path','uk.plexpoint.dotcha')
if ($location -notmatch '^package:') { throw 'Android did not report an installed Dotcha package.' }
$launch = Invoke-DotchaDeviceCommand @('shell','am','start','-W','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-p','uk.plexpoint.dotcha')
if ($launch -notmatch '(?m)^Status:\s+ok\s*$') { throw "Dotcha installed, but Android did not confirm launch. $launch" }
Write-Output 'Dotcha installed. Android confirmed launch. Complete the consent steps on the phone.'
