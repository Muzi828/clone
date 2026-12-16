param([switch]$SkipNdk)
$ErrorActionPreference = 'Stop'
$workspace = Split-Path -Parent $PSScriptRoot
$toolchain = Join-Path $workspace '.toolchain'
$sdk = Join-Path $toolchain 'android-sdk'
New-Item -ItemType Directory -Force -Path $toolchain, $sdk | Out-Null

function Get-Archive([string]$Url, [string]$Destination, [string]$Sha256 = '') {
    if (-not (Test-Path -LiteralPath $Destination)) {
        & curl.exe --fail --location --retry 3 --connect-timeout 30 --silent --show-error $Url --output $Destination
        if ($LASTEXITCODE -ne 0) { throw "Download failed: $Url" }
    }
    if ($Sha256 -and (Get-FileHash -Algorithm SHA256 -LiteralPath $Destination).Hash -ne $Sha256) {
        throw "Checksum mismatch: $Destination. Remove the incomplete archive and retry."
    }
}

$jdkArchive = Join-Path $toolchain 'jdk17.zip'
Get-Archive 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21.1_2.zip' $jdkArchive 'eafba0944f777abdc74d5aad16049c9b5a1275b6ce99e2939ba9f7f3e6f08c87'
if (-not (Test-Path (Join-Path $toolchain 'jdk/bin/java.exe'))) {
    Expand-Archive -LiteralPath $jdkArchive -DestinationPath (Join-Path $toolchain 'jdk-unpack') -Force
    $jdkFolder = Get-ChildItem -Directory -LiteralPath (Join-Path $toolchain 'jdk-unpack') | Select-Object -First 1
    Move-Item -LiteralPath $jdkFolder.FullName -Destination (Join-Path $toolchain 'jdk')
}

$gradleArchive = Join-Path $toolchain 'gradle.zip'
$gradleChecksum = Join-Path $toolchain 'gradle.sha256'
Get-Archive 'https://services.gradle.org/distributions/gradle-8.9-bin.zip.sha256' $gradleChecksum
Get-Archive 'https://services.gradle.org/distributions/gradle-8.9-bin.zip' $gradleArchive (Get-Content -Raw -LiteralPath $gradleChecksum).Trim()
if (-not (Test-Path (Join-Path $toolchain 'gradle-8.9/bin/gradle.bat'))) {
    Expand-Archive -LiteralPath $gradleArchive -DestinationPath $toolchain -Force
}

$commandArchive = Join-Path $toolchain 'commandline-tools.zip'
Get-Archive 'https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip' $commandArchive
if ((Get-FileHash -Algorithm SHA1 -LiteralPath $commandArchive).Hash -ne '54a582f3bf73e04253602f2d1c80bd5868aac115') {
    throw 'Android command line tools checksum mismatch.'
}
if (-not (Test-Path (Join-Path $sdk 'cmdline-tools/latest/bin/sdkmanager.bat'))) {
    Expand-Archive -LiteralPath $commandArchive -DestinationPath (Join-Path $toolchain 'cmdline-unpack') -Force
    New-Item -ItemType Directory -Force -Path (Join-Path $sdk 'cmdline-tools') | Out-Null
    Move-Item -LiteralPath (Join-Path $toolchain 'cmdline-unpack/cmdline-tools') -Destination (Join-Path $sdk 'cmdline-tools/latest')
}

# These variables apply only to this PowerShell process, not to Windows settings.
$env:JAVA_HOME = Join-Path $toolchain 'jdk'
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:GRADLE_USER_HOME = Join-Path $toolchain 'gradle-home'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$sdkManager = Join-Path $sdk 'cmdline-tools/latest/bin/sdkmanager.bat'
1..100 | ForEach-Object { 'y' } | & $sdkManager "--sdk_root=$sdk" --licenses | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'SDK license setup failed.' }
$packages = @('platform-tools', 'platforms;android-30', 'platforms;android-35', 'build-tools;35.0.0')
# NDK is installed by SDKManager, which owns its package.xml and download cache.
# Any experimental download files directly under .toolchain are not used here.
if (-not $SkipNdk) { $packages += 'ndk;21.4.7075529' }
& $sdkManager "--sdk_root=$sdk" @packages
if ($LASTEXITCODE -ne 0) { throw 'Android SDK package installation failed.' }
& (Join-Path $env:JAVA_HOME 'bin/java.exe') -version
& (Join-Path $toolchain 'gradle-8.9/bin/gradle.bat') --version
& (Join-Path $sdk 'platform-tools/adb.exe') version
Write-Output "Toolchain ready: $toolchain"
