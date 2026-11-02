$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools\jdk' }
Push-Location $projectRoot
try {
    New-Item -ItemType Directory -Force -Path '.tools\session-tests' | Out-Null
    $app = 'app\src\main\java\com\quietreader\app'
    & (Join-Path $javaRoot 'bin\javac.exe') -encoding UTF-8 -d '.tools\session-tests' `
        "$app\Book.java" "$app\ShelfGroup.java" "$app\ReadingSession.java" 'tests\ReadingSessionTest.java'
    if ($LASTEXITCODE -ne 0) { throw 'Reading-session test compilation failed' }
    & (Join-Path $javaRoot 'bin\java.exe') '-Dfile.encoding=UTF-8' -cp '.tools\session-tests' com.quietreader.app.ReadingSessionTest
    if ($LASTEXITCODE -ne 0) { throw 'Reading-session tests failed' }
} finally { Pop-Location }
