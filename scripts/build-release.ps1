$ErrorActionPreference = 'Stop'
$projectDir = Split-Path -Parent $PSScriptRoot
$env:JAVA_HOME = Join-Path $projectDir '.toolchain/jdk'
$env:ANDROID_HOME = Join-Path $projectDir '.toolchain/android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $projectDir '.toolchain/gradle-home'
& (Join-Path $PSScriptRoot 'test-core.ps1')
$signingFile = Join-Path $projectDir '.toolchain/signing/signing.json'
if (-not (Test-Path -LiteralPath $signingFile)) { throw 'Local signing configuration is missing. See docs/RELEASING.md.' }
$signing = Get-Content -LiteralPath $signingFile -Raw | ConvertFrom-Json
$env:CLONEBOX_KEYSTORE_FILE = Join-Path $projectDir '.toolchain/signing/clonebox-release.jks'
$env:CLONEBOX_STORE_PASSWORD = $signing.password
$env:CLONEBOX_KEY_PASSWORD = $signing.password
$env:CLONEBOX_KEY_ALIAS = $signing.alias
Push-Location $projectDir
try {
    & .toolchain/gradle-8.9/bin/gradle.bat --no-daemon :app:assembleRelease :probe:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed' }
    $manifest = Get-ChildItem app/build/intermediates/merged_manifests/release -Filter AndroidManifest.xml -Recurse | Select-Object -First 1
    python tests/check-privacy.py --manifest $manifest.FullName
    if ($LASTEXITCODE -ne 0) { throw 'Release manifest privacy audit failed' }
    New-Item -ItemType Directory -Force -Path dist | Out-Null
    Copy-Item app/build/outputs/apk/release/app-release.apk dist/CloneBox-preview.apk
    Copy-Item probe/build/outputs/apk/release/probe-release.apk dist/CloneBox-probe.apk
    python tests/check-native-pages.py dist/CloneBox-preview.apk
    if ($LASTEXITCODE -ne 0) { throw 'Native library ELF page alignment check failed' }
    & .toolchain/android-sdk/build-tools/35.0.0/zipalign.exe -c -P 16 4 dist/CloneBox-preview.apk
    if ($LASTEXITCODE -ne 0) { throw 'APK page alignment check failed' }
    foreach ($apk in Get-ChildItem dist -Filter '*.apk') {
        & .toolchain/android-sdk/build-tools/35.0.0/apksigner.bat verify --verbose $apk.FullName
        if ($LASTEXITCODE -ne 0) { throw "Signature check failed: $($apk.Name)" }
    }
    $hashes = Get-FileHash -Algorithm SHA256 dist/*.apk | ForEach-Object { "$($_.Hash.ToLower())  $([IO.Path]::GetFileName($_.Path))" }
    [IO.File]::WriteAllLines((Join-Path $projectDir 'dist/SHA256SUMS.txt'), $hashes)
} finally {
    Pop-Location
    Remove-Item Env:CLONEBOX_STORE_PASSWORD, Env:CLONEBOX_KEY_PASSWORD -ErrorAction SilentlyContinue
}
