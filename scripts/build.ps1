param([switch]$Release)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    if (-not $env:JAVA_HOME -and (Test-Path '.tools\jdk\bin\java.exe')) {
        $env:JAVA_HOME = Join-Path $projectRoot '.tools\jdk'
    }
    if (-not $env:ANDROID_HOME -and (Test-Path '.tools\sdk\platforms\android-35')) {
        $env:ANDROID_HOME = Join-Path $projectRoot '.tools\sdk'
    }
    if (-not $env:GRADLE_USER_HOME) {
        $env:GRADLE_USER_HOME = Join-Path $projectRoot '.tools\gradle-home'
    }
    $tasks = @(':app:assembleDebug', ':app:lintDebug')
    if ($Release) { $tasks += ':app:assembleRelease' }
    & '.\gradlew.bat' --no-daemon @tasks
    if ($LASTEXITCODE -ne 0) { throw "Build failed with exit code $LASTEXITCODE" }
} finally { Pop-Location }
