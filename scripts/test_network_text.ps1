$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$javaRoot=if($env:JAVA_HOME){$env:JAVA_HOME}else{Join-Path $projectRoot '.tools\jdk'}
Push-Location $projectRoot
try{
    $app='app/src/main/java/com/quietreader/app'
    New-Item -ItemType Directory -Force -Path '.tools/network-text-tests' | Out-Null
    & (Join-Path $javaRoot 'bin/javac.exe') -encoding UTF-8 -d '.tools/network-text-tests' `
        "$app/NetworkChapterHeading.java" "$app/TxtBook.java" "$app/ChapterIndex.java" `
        'tests/NetworkChapterHeadingTest.java' 'tests/NetworkTextAppendTest.java'
    if($LASTEXITCODE -ne 0){throw 'Network text test compilation failed'}
    foreach($test in @('NetworkChapterHeadingTest','NetworkTextAppendTest')){
        & (Join-Path $javaRoot 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp '.tools/network-text-tests' "com.quietreader.app.$test" .
        if($LASTEXITCODE -ne 0){throw "$test failed"}
    }
}finally{Pop-Location}
