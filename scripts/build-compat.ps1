param([ValidateNotNullOrEmpty()][string]$OutputDir = 'build/compat-release')

$ErrorActionPreference = 'Stop'
$projectDir = Split-Path -Parent $PSScriptRoot
$savedEnvironment = @{}
foreach ($name in @('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME',
        'CLONEBOX_KEYSTORE_FILE', 'CLONEBOX_KEY_ALIAS', 'CLONEBOX_STORE_PASSWORD', 'CLONEBOX_KEY_PASSWORD')) {
    $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

function Get-CompatSignerDigest([string]$Apk) {
    $report = & $apkSigner verify --print-certs $Apk
    if ($LASTEXITCODE -ne 0) { throw "APK signature verification failed for $Apk" }
    $digests = @(foreach ($line in $report) {
        if ($line -match '^Signer #\d+ certificate SHA-256 digest:\s*([0-9a-f]{64})\s*$') { $Matches[1] }
    })
    if ($digests.Count -ne 1) { throw "Expected exactly one signer for $Apk" }
    return $digests[0]
}

Push-Location $projectDir
try {
    $destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDir)
    if (-not (Test-Path -LiteralPath 'build/engine-bbr/.git')) {
        throw 'Missing BlackBoxReborn. From the repository root run git clone https://github.com/fdavids77/BlackBoxReborn.git build/engine-bbr'
    }
    $signingFile = Join-Path $projectDir '.toolchain/signing/signing.json'
    $keystore = Join-Path $projectDir '.toolchain/signing/clonebox-release.jks'
    if (!(Test-Path -LiteralPath $signingFile) -or !(Test-Path -LiteralPath $keystore)) {
        throw 'Local release signing configuration is missing. See docs/RELEASING.md.'
    }
    $env:JAVA_HOME = Join-Path $projectDir '.toolchain/jdk'
    $env:ANDROID_HOME = Join-Path $projectDir '.toolchain/android-sdk'
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $env:GRADLE_USER_HOME = Join-Path $projectDir '.toolchain/gradle-home'
    $gradle = Join-Path $projectDir '.toolchain/gradle-8.9/bin/gradle.bat'
    $compatGradle = Join-Path $projectDir '.toolchain/gradle-9.5.0/bin/gradle.bat'
    $apkSigner = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0/apksigner.bat'

    # prepare.py stages both manifests. The compat variant excludes the test probe.
    if (-not (Test-Path -LiteralPath 'app/build/device-lab/staged/location-probe.apk' -PathType Leaf)) {
        & $gradle --no-daemon -I tests/device-lab/lab.gradle :app:stageLocationProbe
        if ($LASTEXITCODE -ne 0) { throw 'Location probe staging failed' }
    }
    python tests/blackbox-lab/prepare.py
    if ($LASTEXITCODE -ne 0) { throw 'BlackBoxReborn source preparation failed' }
    & $compatGradle --no-daemon -p tests/blackbox-lab assembleRelease -Pcompat -ProuteDiagnostics=false
    if ($LASTEXITCODE -ne 0) { throw 'Companion build failed' }
    $unsigned = 'tests/blackbox-lab/build/outputs/apk/release/CloneBoxBlackBoxLab-release-unsigned.apk'

    # Only the main project and apksigner need the release credentials.
    $signing = Get-Content -LiteralPath $signingFile -Raw | ConvertFrom-Json
    $env:CLONEBOX_KEYSTORE_FILE = $keystore
    $env:CLONEBOX_KEY_ALIAS = $signing.alias
    $env:CLONEBOX_STORE_PASSWORD = $signing.password
    $env:CLONEBOX_KEY_PASSWORD = $signing.password
    & $gradle --no-daemon :app:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Host release build failed' }
    $hostApk = 'app/build/outputs/apk/release/app-release.apk'
    $signed = 'tests/blackbox-lab/build/CloneBox-compat.apk'
    & $apkSigner sign --ks $keystore --ks-key-alias $env:CLONEBOX_KEY_ALIAS `
        --ks-pass env:CLONEBOX_STORE_PASSWORD --key-pass env:CLONEBOX_KEY_PASSWORD `
        --v4-signing-enabled true --out $signed $unsigned
    if ($LASTEXITCODE -ne 0) { throw 'Companion signing failed' }
    if ((Get-CompatSignerDigest $hostApk) -ne (Get-CompatSignerDigest $signed)) {
        throw 'Host and companion signing certificates differ'
    }

    python tests/engine-lab/check_apk.py --compat $signed
    if ($LASTEXITCODE -ne 0) { throw 'Companion package audit failed' }
    $manifest = Get-ChildItem app/build/intermediates/merged_manifests/release -Filter AndroidManifest.xml -Recurse |
        Select-Object -First 1
    if (!$manifest) { throw 'Merged release manifest is missing' }
    python tests/check-privacy.py --manifest $manifest.FullName
    if ($LASTEXITCODE -ne 0) { throw 'Host manifest privacy audit failed' }
    python tests/check-native-pages.py $hostApk
    if ($LASTEXITCODE -ne 0) { throw 'Native library ELF page alignment check failed' }
    & .toolchain/android-sdk/build-tools/35.0.0/zipalign.exe -c -P 16 4 $hostApk
    if ($LASTEXITCODE -ne 0) { throw 'Host APK alignment check failed' }

    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    $preview = Join-Path $destination 'CloneBox-preview.apk'
    $compat = Join-Path $destination 'CloneBox-compat.apk'
    Copy-Item -LiteralPath $hostApk -Destination $preview
    Copy-Item -LiteralPath $signed -Destination $compat
    Copy-Item -LiteralPath "$signed.idsig" -Destination "$compat.idsig"
    Get-FileHash -Algorithm SHA256 -LiteralPath $preview, $compat
} finally {
    foreach ($name in $savedEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process')
    }
    Pop-Location
}
