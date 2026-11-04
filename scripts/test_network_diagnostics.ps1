$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools\jdk' }
$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $projectRoot '.tools\sdk' }
Push-Location $projectRoot
try {
    $out = '.tools/network-diagnostics-tests'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $classpath = "research/compose/json-20250517.jar;research/compose/jsoup-1.21.2.jar;$sdkRoot/platforms/android-35/android.jar"
    & (Join-Path $javaRoot 'bin/javac.exe') -encoding UTF-8 -cp $classpath -d $out `
        'app/src/main/java/com/quietreader/app/BookSource.java' `
        'app/src/main/java/com/quietreader/app/LegadoDefaultRule.java' `
        'app/src/main/java/com/quietreader/app/LegadoSourceMapper.java' `
        'app/src/main/java/com/quietreader/app/SourceClient.java' `
        'app/src/main/java/com/quietreader/app/SourceRepository.java' `
        'app/src/main/java/com/quietreader/app/SourceRuleException.java' `
        'app/src/main/java/com/quietreader/app/SourceLibrary.java' `
        'app/src/main/java/com/quietreader/app/TxtBook.java' `
        'app/src/main/java/com/quietreader/app/NetworkCookieBridge.java' `
        'app/src/main/java/com/quietreader/app/NetworkDiagnostics.java' `
        'tests/NetworkDiagnosticsTest.java' `
        'tests/SourceConnectionConfigTest.java' `
        'tests/SourceRulesTest.java' `
        'tests/SourceLibraryTest.java' `
        'tests/LegadoCompatTest.java' `
        'tests/LegadoDefaultRuleTest.java'
    if ($LASTEXITCODE -ne 0) { throw 'Network diagnostics test compilation failed' }
    & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp "$out;$classpath" `
        'com.quietreader.app.NetworkDiagnosticsTest'
    if ($LASTEXITCODE -ne 0) { throw 'Network diagnostics tests failed' }
    foreach ($test in @('SourceConnectionConfigTest', 'SourceRulesTest', 'SourceLibraryTest', 'LegadoCompatTest',
            'LegadoDefaultRuleTest')) {
        & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp "$out;$classpath" `
            "com.quietreader.app.$test"
        if ($LASTEXITCODE -ne 0) { throw "$test failed" }
    }
} finally {
    Pop-Location
}
