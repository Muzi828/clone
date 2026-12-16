param([switch]$SkipTests)
$ErrorActionPreference = 'Stop'
$projectDir = Split-Path -Parent $PSScriptRoot
$env:JAVA_HOME = Join-Path $projectDir '.toolchain/jdk'
$env:ANDROID_HOME = Join-Path $projectDir '.toolchain/android-sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $projectDir '.toolchain/gradle-home'
$gradleBin = Join-Path $projectDir '.toolchain/gradle-8.9/bin/gradle.bat'
if (-not (Test-Path -LiteralPath $gradleBin)) { throw 'Run scripts/bootstrap-toolchain.ps1 first.' }
Push-Location $projectDir
try {
    $sdkSetting = $env:ANDROID_HOME.Replace('\', '/')
    [System.IO.File]::WriteAllText((Join-Path $projectDir 'local.properties'), "sdk.dir=$sdkSetting`n")
    if (-not $SkipTests) {
        New-Item -ItemType Directory -Force -Path 'build/core-tests' | Out-Null
        & "$env:JAVA_HOME/bin/javac.exe" -encoding UTF-8 -classpath "$env:ANDROID_HOME/platforms/android-35/android.jar" -d build/core-tests app/src/main/java/com/clonebox/app/Coordinates.java tests/CoordinatesTest.java app/src/main/java/com/clonebox/app/MapProjection.java tests/MapProjectionTest.java app/src/main/java/com/clonebox/app/UpdateChecks.java tests/UpdateChecksTest.java app/src/main/java/com/clonebox/app/ReleaseFeed.java tests/ReleaseFeedTest.java
        if ($LASTEXITCODE -ne 0) { throw 'Core test compilation failed' }
        & "$env:JAVA_HOME/bin/java.exe" -cp build/core-tests CoordinatesTest
        if ($LASTEXITCODE -ne 0) { throw 'Core tests failed' }
        & "$env:JAVA_HOME/bin/java.exe" -cp build/core-tests MapProjectionTest
        if ($LASTEXITCODE -ne 0) { throw 'Map projection tests failed' }
        & "$env:JAVA_HOME/bin/java.exe" -cp build/core-tests UpdateChecksTest
        if ($LASTEXITCODE -ne 0) { throw 'Update verification tests failed' }
        & "$env:JAVA_HOME/bin/java.exe" -cp build/core-tests com.clonebox.app.ReleaseFeedTest
        if ($LASTEXITCODE -ne 0) { throw 'Release feed tests failed' }
    }
    & $gradleBin --no-daemon :app:assembleDebug :probe:assembleDebug
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed' }
    if (-not $SkipTests) {
        python tests/check-privacy.py
        if ($LASTEXITCODE -ne 0) { throw 'Merged manifest privacy audit failed' }
    }
    New-Item -ItemType Directory -Force -Path dist | Out-Null
    Copy-Item -LiteralPath app/build/outputs/apk/debug/app-debug.apk -Destination dist/CloneBox-preview.apk
    Copy-Item -LiteralPath probe/build/outputs/apk/debug/probe-debug.apk -Destination dist/CloneBox-probe.apk
    Get-FileHash -Algorithm SHA256 dist/*.apk | Format-Table -AutoSize
} finally { Pop-Location }
