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
    if (-not $env:ANDROID_USER_HOME) {
        $env:ANDROID_USER_HOME = Join-Path $projectRoot '.tools\android-user-home'
    }
    New-Item -ItemType Directory -Force -Path $env:ANDROID_USER_HOME | Out-Null
    $debugKeystore = Join-Path $env:ANDROID_USER_HOME 'debug.keystore'
    if (-not (Test-Path $debugKeystore)) {
        $existingDebugKeystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
        if (Test-Path $existingDebugKeystore) {
            Copy-Item -LiteralPath $existingDebugKeystore -Destination $debugKeystore
        } else {
            $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
            & $keytool -genkeypair -keystore $debugKeystore -storepass android `
                -alias androiddebugkey -keypass android -dname 'CN=Android Debug,O=Android,C=US' `
                -keyalg RSA -keysize 2048 -validity 10000 -noprompt | Out-Null
            if ($LASTEXITCODE -ne 0) { throw "Debug keystore creation failed with exit code $LASTEXITCODE" }
        }
    }
    $tasks = @(':app:assembleDebug', ':app:lintDebug')
    if ($Release) { $tasks += ':app:assembleRelease' }
    & '.\gradlew.bat' --no-daemon @tasks
    if ($LASTEXITCODE -ne 0) { throw "Build failed with exit code $LASTEXITCODE" }
} finally { Pop-Location }
