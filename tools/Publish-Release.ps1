# Publish an already built, tested and signed Dotcha release. Run under PowerShell 7.
# No accounts, tokens, signing keys or environment files belong in the project.
#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version,
    [Parameter(Mandatory)][string]$Notes,
    [switch]$Publish
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
$owner = 'JNathan34'
$project = "$owner/Dotcha-Android"
$api = "https://api.github.com/repos/$project"
$expectedSigner = '568f4f3b815b03a11b04b9831fdd3d4cfa2ce79a05811cb066e62fb613254f6d'
if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
$tools = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:GIT_TERMINAL_PROMPT = '0'
$env:GCM_INTERACTIVE = 'never'
Push-Location $root
try {
    if ((git remote get-url origin) -cne "https://github.com/$project.git" -or (git branch --show-current) -ne 'main') {
        throw 'Choose the Dotcha-Android main checkout.'
    }
    $commit = git rev-parse HEAD
    if ($commit -notmatch '^[a-f0-9]{40}$' -or (git rev-parse origin/main) -ne $commit) { throw 'Push main before publishing.' }
    $changes = git status --porcelain
    if ($LASTEXITCODE -or $changes) { throw 'Commit and push all release changes first.' }
    $tag = "v$Version"
    $apk = "Dotcha-$Version-S24-Ultra.apk"
    $zip = "Dotcha-Android-$Version-source.zip"
    $names = @($apk, "$apk.sha256", $zip, "$zip.sha256", 'Install-S24Ultra.ps1', 'INSTALL.md', 'VERIFICATION.txt')
    $hashes = @{}
    foreach ($name in $names) {
        $hashes[$name] = (Get-FileHash -LiteralPath "dist\$name" -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    foreach ($name in @($apk, $zip)) {
        $expected = (Get-Content -LiteralPath "dist\$name.sha256" -Raw).Trim()
        if ($expected -cne "$($hashes[$name])  $name") { throw "Checksum failed on $name" }
    }
    if ((Get-FileHash tools\Install-S24Ultra.ps1).Hash -ne $hashes['Install-S24Ultra.ps1'] -or
        (Get-FileHash docs\INSTALL.md).Hash -ne $hashes['INSTALL.md']) { throw 'Refresh the installation files.' }
    if (!(Get-Content -LiteralPath dist\Install-S24Ultra.ps1 -Raw).Contains("'$apk'")) { throw 'Update the install helper version.' }
    $report = Get-Content dist\VERIFICATION.txt -Raw
    if (!$report.Contains($commit) -or !$report.Contains($hashes[$apk]) -or !$report.Contains($hashes[$zip])) {
        throw 'Verification report must match current commit and archives.'
    }
    $cert = & "$tools\apksigner.bat" verify --print-certs "dist\$apk"
    if ($LASTEXITCODE -or !($cert -match "^Signer #1 certificate SHA-256 digest: $expectedSigner$")) { throw 'Wrong signing certificate.' }
    $badging = & "$tools\aapt2.exe" dump badging "dist\$apk"
    if ($LASTEXITCODE -or !($badging -match "^package: name='uk\.plexpoint\.dotcha' versionCode='\d+' versionName='$([regex]::Escape($Version))'")) { throw 'Wrong build.' }
    python tools\verify_apk.py "dist\$apk"
    if ($LASTEXITCODE) { throw 'APK verification failed.' }
    python tools\package_source.py
    if ($LASTEXITCODE -or (Get-FileHash -LiteralPath "dist\$zip").Hash -ne $hashes[$zip]) { throw 'Source archive did not reproduce.' }
    $tracked = @(git ls-files)
    if ($LASTEXITCODE -or !$tracked.Count) { throw 'Cannot verify source files.' }
    $source = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath "dist\$zip").ProviderPath)
    try {
        $paths = @($source.Entries | ForEach-Object { $_.FullName -creplace '^Dotcha-Android/','' })
        if (Compare-Object -ReferenceObject $tracked -DifferenceObject $paths -CaseSensitive) { throw 'Source ZIP differs from the tracked files.' }
    } finally { $source.Dispose() }
    if (!$Publish) { Write-Output "Checked $tag on $commit. No changes sent to GitHub."; return }

    $credentials = (("protocol=https" + [char]10 + "host=github.com" + [char]10 + "username=$owner" + [char]10 + [char]10) | git credential fill) | ConvertFrom-StringData
    if (!$credentials.password -or $credentials.username -cne $owner) { throw 'Sign in with Git Credential Manager first.' }
    $headers = @{Authorization="Bearer $($credentials.password)"; Accept='application/vnd.github+json'; 'User-Agent'='Dotcha-Release'; 'X-GitHub-Api-Version'='2022-11-28'}
    $repo = Invoke-RestMethod -Headers $headers -Uri $api
    if ($repo.id -ne 1516755158 -or $repo.visibility -cne 'public' -or $repo.full_name -cne $project -or !$repo.permissions.push) { throw 'Unexpected GitHub target.' }
    $head = Invoke-RestMethod -Headers $headers -Uri "$api/git/ref/heads/main"
    if ($head.object.sha -cne $commit) { throw 'The remote branch changed.' }
    $all = @(Invoke-RestMethod -Headers $headers -Uri "$api/releases?per_page=100" | ForEach-Object { $_ })
    foreach ($stable in $all) {
        if (!$stable.draft -and !$stable.prerelease -and $stable.tag_name -match '^v(\d+\.\d+\.\d+)$' -and
            [version]$Matches[1] -ge [version]$Version) { throw 'A matching or newer stable version has already been released.' }
    }
    $release = $all | Where-Object tag_name -CEQ $tag
    if ($release -and (!$release.draft -or $release.target_commitish -cne $commit)) { throw 'A published or different release already uses this tag.' }
    if (!$release) {
        $existing = git ls-remote --tags origin "refs/tags/$tag"
        if ($LASTEXITCODE -or $existing) { throw 'Tag check failed or tag already exists.' }
        $data = @{tag_name=$tag; target_commitish=$commit; name="Dotcha $Version for Android"; body=$Notes; draft=$true; prerelease=$false} | ConvertTo-Json
        $release = Invoke-RestMethod -Method Post -Uri "$api/releases" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body $data
    }
    if (!$release.draft -or $release.tag_name -cne $tag -or $release.target_commitish -cne $commit) { throw 'Unexpected draft.' }
    $releaseId = [long]$release.id
    foreach ($name in $names) {
        $asset = $release.assets | Where-Object name -CEQ $name
        if (!$asset) {
            $mime = switch ([IO.Path]::GetExtension($name)) {
                '.apk' { 'application/vnd.android.package-archive' }
                '.zip' { 'application/zip' }
                default { 'text/plain' }
            }
            $url = "https://uploads.github.com/repos/$project/releases/$releaseId/assets?name=$([uri]::EscapeDataString($name))"
            $asset = Invoke-RestMethod -Method Post -Uri $url -Headers $headers -ContentType $mime -InFile "dist\$name" -MaximumRedirection 0
        }
        if ($asset.state -ne 'uploaded' -or $asset.digest -cne "sha256:$($hashes[$name])" -or $asset.size -ne (Get-Item -LiteralPath "dist\$name").Length) {
            throw "GitHub upload mismatch on $name. Draft left unpublished."
        }
        Write-Output "Verified GitHub asset $name ($($asset.size) bytes)"
    }
    $draft = Invoke-RestMethod -Headers $headers -Uri "$api/releases/$releaseId"
    if (!$draft.draft -or $draft.assets.Count -ne $names.Count -or $draft.target_commitish -cne $commit) { throw 'Unexpected draft contents.' }
    foreach ($item in $draft.assets) {
        if ($item.name -cnotin $names -or $item.digest -cne "sha256:$($hashes[$item.name])") { throw 'Draft asset changed.' }
    }
    $data = @{draft=$false; prerelease=$false; make_latest='true'; body=$Notes} | ConvertTo-Json
    $published = Invoke-RestMethod -Method Patch -Headers $headers -Uri "$api/releases/$releaseId" -ContentType 'application/json; charset=utf-8' -Body $data
    if ($published.draft -or $published.prerelease -or $published.tag_name -cne $tag) { throw 'Release not published.' }
    Write-Output $published.html_url
} finally {
    $headers = $null
    $credentials = $null
    Pop-Location
}
