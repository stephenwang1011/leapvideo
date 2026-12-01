param([switch]$DebugBuild)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$sdk = $env:ANDROID_HOME
if (-not $sdk -or -not (Test-Path -LiteralPath $sdk)) { throw 'Set ANDROID_HOME to an installed Android SDK (platform 35).' }
$gradleLauncher = Join-Path $projectRoot 'gradlew.bat'
if (-not (Test-Path -LiteralPath $gradleLauncher)) {
    $gradleCandidates = @(Get-ChildItem -LiteralPath "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.11.1-bin" -Filter gradle.bat -Recurse -ErrorAction SilentlyContinue)
    if (-not $gradleCandidates) { throw 'Install Gradle 8.11.1 or add its cached distribution.' }
    $gradleLauncher = $gradleCandidates[0].FullName
}
$localDir = Join-Path $projectRoot '.local'
New-Item -ItemType Directory -Path $localDir -Force | Out-Null
$signingFile = Join-Path $localDir 'signing.properties'
if (-not (Test-Path -LiteralPath $signingFile)) {
    $password = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(30))
    $key = Join-Path $localDir 'release.jks'
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $key -alias leapvideo -keyalg RSA -keysize 3072 -validity 10000 -storepass $password -keypass $password -dname 'CN=LeapVideo, O=Local, C=CN' 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to create signing key.' }
    [IO.File]::WriteAllText($signingFile,"storeFile=.local/release.jks`nstorePassword=$password`nkeyAlias=leapvideo`nkeyPassword=$password`n")
}
$task = if ($DebugBuild) { 'assembleDebug' } else { 'assembleRelease' }
Push-Location $projectRoot
try {
    & $gradleLauncher $task --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed.' }
    if (-not $DebugBuild) {
        $dist = Join-Path $projectRoot 'dist'
        New-Item -ItemType Directory -Path $dist -Force | Out-Null
        $metadata = Get-Content -LiteralPath (Join-Path $projectRoot 'app\build\outputs\apk\release\output-metadata.json') -Raw | ConvertFrom-Json
        Copy-Item -LiteralPath (Join-Path $projectRoot 'app\build\outputs\apk\release\app-release.apk') -Destination (Join-Path $dist "LeapVideo-$($metadata.elements[0].versionName)-release.apk") -Force
    }
} finally { Pop-Location }
