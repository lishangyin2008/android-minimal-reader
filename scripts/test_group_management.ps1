$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools/jdk' }
Push-Location $projectRoot
try {
    $out = '.tools/group-tests'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $app = 'app/src/main/java/com/quietreader/app'
    & (Join-Path $javaRoot 'bin/javac.exe') -encoding UTF-8 -d $out "$app/Book.java" "$app/ShelfGroup.java" "$app/GroupBookSelection.java" 'tests/GroupBookSelectionTest.java'
    if ($LASTEXITCODE -ne 0) { throw 'Group management test compilation failed' }
    & (Join-Path $javaRoot 'bin/java.exe') -cp $out com.quietreader.app.GroupBookSelectionTest
    if ($LASTEXITCODE -ne 0) { throw 'Group management tests failed' }
} finally { Pop-Location }
