$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$javaRoot=if($env:JAVA_HOME){$env:JAVA_HOME}else{Join-Path $projectRoot '.tools\jdk'}
$sdkRoot=if($env:ANDROID_HOME){$env:ANDROID_HOME}else{Join-Path $projectRoot '.tools\sdk'}
Push-Location $projectRoot
try{
    $cp="research/compose/json-20250517.jar;research/compose/jsoup-1.21.2.jar;$sdkRoot/platforms/android-35/android.jar"
    New-Item -ItemType Directory -Force -Path '.tools/source-tests' | Out-Null
    $app='app/src/main/java/com/quietreader/app'
    & (Join-Path $javaRoot 'bin/javac.exe') -encoding UTF-8 -cp $cp -d '.tools/source-tests' `
        "$app/BookSource.java" "$app/LegadoDefaultRule.java" "$app/LegadoSourceMapper.java" "$app/SourceClient.java" "$app/NetworkCookieBridge.java" "$app/NetworkDiagnostics.java" "$app/SourceRepository.java" `
        "$app/SourceRuleException.java" "$app/SourceLibrary.java" "$app/TxtBook.java" 'tests/SourceRulesTest.java' 'tests/SourceLibraryTest.java' 'tests/LegadoCompatTest.java' 'tests/LegadoDefaultRuleTest.java'
    if($LASTEXITCODE -ne 0){throw 'Source test compilation failed'}
    & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp ".tools/source-tests;$cp" com.quietreader.app.SourceRulesTest
    if($LASTEXITCODE -ne 0){throw 'Source tests failed'}
    & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp ".tools/source-tests;$cp" com.quietreader.app.SourceLibraryTest
    if($LASTEXITCODE -ne 0){throw 'Source library tests failed'}
    & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp ".tools/source-tests;$cp" com.quietreader.app.LegadoCompatTest
    if($LASTEXITCODE -ne 0){throw 'Legado compatibility tests failed'}
    & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp ".tools/source-tests;$cp" com.quietreader.app.LegadoDefaultRuleTest
    if($LASTEXITCODE -ne 0){throw 'Legado default rule tests failed'}
}finally{Pop-Location}
