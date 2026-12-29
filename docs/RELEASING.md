# Publishing a signed release

The Android updater reads the [latest stable GitHub release](https://github.com/JNathan34/Dotcha-Android/releases/latest). Each release has an immutable version in the app, an APK and a corresponding commit. A source push alone does not send anything to phones.

## Prepare the build

1. Increase both `versionCode` and the three-part numeric `versionName` in `app/build.gradle.kts`. Update the default name in `tools/Install-S24Ultra.ps1` and the version in the README.
2. Keep the package ID `uk.plexpoint.dotcha`. Sign on the original Windows profile using the private key under `%USERPROFILE%\.android\dotcha-private`. Keep the key, its password file, GitHub tokens and `local.properties` out of Git and all uploads.
3. Run the [build and test commands](../README.md#build). Check the [verification list](VERIFY.md) and record which phone tests were actually run.
4. Commit and push the intended Android changes to `main`. Confirm that the working tree is clean and the remote URL is `https://github.com/JNathan34/Dotcha-Android.git`.

Run the following in PowerShell 7 from the Android repository.

```powershell
python .\tools\package_source.py
Copy-Item -LiteralPath .\docs\INSTALL.md -Destination .\dist\INSTALL.md
Copy-Item -LiteralPath .\tools\Install-S24Ultra.ps1 -Destination .\dist\Install-S24Ultra.ps1
git rev-parse HEAD
Get-FileHash -Path .\dist\*.apk, .\dist\*.zip -Algorithm SHA256
```

Write `dist\VERIFICATION.txt` with the full commit ID, lowercase SHA-256 digests of this APK and source ZIP, test results and remaining hardware checks. Check that the APK can be reproduced from a clean source checkout before publishing.

## Publish

Use the exact version in the build file. Set the notes to the changes in this release. The helper checks the local artifacts first. With `-Publish` it additionally verifies the public repository ID and remote branch, creates or resumes a matching draft and compares GitHub's SHA-256 digests and file sizes with all seven local assets.

```powershell
$version = [regex]::Match((Get-Content .\app\build.gradle.kts -Raw), 'versionName\s*=\s*"([\d.]+)"').Groups[1].Value
$notes = Read-Host 'Release notes'
.\tools\Publish-Release.ps1 -Version $version -Notes $notes
.\tools\Publish-Release.ps1 -Version $version -Notes $notes -Publish
```

The script uses Git Credential Manager for publication. The phone reads public release metadata and assets anonymously. Only publication uses a GitHub sign-in. The APK and ZIP checksums, signed installer build, deterministic sources, setup guide, USB helper and verification report are available in Releases.

## Verify delivery

- Check that the version tag points at the intended commit and that the new release is marked **Latest**.
- Download the release APK while signed out and compare the checksum with the local signed build. The signing certificate SHA-256 must be `568f4f3b815b03a11b04b9831fdd3d4cfa2ce79a05811cb066e62fb613254f6d`.
- The Android client accepts exactly one uploaded asset named `Dotcha-X.Y.Z-S24-Ultra.apk` with a SHA-256 digest in the GitHub API. It ignores drafts and prereleases. The package, numeric version, higher Android version code and signing certificate are checked again before installation.
- Check the new release on the phone using **Settings → App updates → Check now**. If the build has a problem, publish a corrected build with a higher version and code. Keep already published versions intact.
