$ErrorActionPreference = 'Stop'
$projectDir = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $projectDir '.toolchain'
$platform = Join-Path $tools 'android-sdk/platforms/android-35/android.jar'
$tests = @(
    'CoordinatesTest',
    'com.clonebox.app.MapCoordinatesTest',
    'MapProjectionTest',
    'com.clonebox.app.LaunchObservationTest',
    'UpdateChecksTest',
    'com.clonebox.app.ReleaseFeedTest'
)
Push-Location $projectDir
try {
    New-Item -ItemType Directory -Force -Path 'build/core-tests' | Out-Null
    $sources = foreach ($test in $tests) {
        $testClass = ($test -split '\.')[-1]
        $testedClass = $testClass -replace 'Test$', ''
        "app/src/main/java/com/clonebox/app/$testedClass.java"
        "tests/$testClass.java"
    }
    & "$tools/jdk/bin/javac.exe" -encoding UTF-8 -classpath $platform -d build/core-tests @sources
    if ($LASTEXITCODE -ne 0) { throw 'Core test compilation failed' }
    foreach ($test in $tests) {
        & "$tools/jdk/bin/java.exe" -cp build/core-tests $test
        if ($LASTEXITCODE -ne 0) { throw "$test failed" }
    }
} finally { Pop-Location }
