param(
    [ValidateSet('Windows','Mobile','TV','Lite')][string]$Client='Windows',
    [string]$Serial=''
)
$ErrorActionPreference='Stop'
if ($Client -eq 'Windows') {
    $executable=Join-Path $PSScriptRoot 'flutter/build/windows/x64/runner/Release/marco_movie.exe'
    if (!(Test-Path -LiteralPath $executable)) { throw "Build missing: $executable" }
    $running=Get-Process marco_movie -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $executable }
    if ($running) { Write-Output "Already running: PID $($running.Id)"; return }
    Start-Process -FilePath $executable -WorkingDirectory (Split-Path $executable)
    return
}
$androidSdk=$env:ANDROID_HOME
if (!$androidSdk) { $androidSdk=Join-Path $env:LOCALAPPDATA 'Android/sdk' }
$adb=Join-Path $androidSdk 'platform-tools/adb.exe'
if (!(Test-Path -LiteralPath $adb)) { throw "adb missing: $adb" }
if (!$Serial) { if ($Client -eq 'TV') { $Serial='emulator-5556' } else { $Serial='emulator-5554' } }
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'This launcher targets Android emulators only.' }
$state=& $adb -s $Serial get-state 2>&1
if ($LASTEXITCODE -ne 0 -or $state -ne 'device') { throw "Start the documented AVD first: $Serial" }
$apk=switch ($Client) {
    'TV' { 'MarcoMovie-0.5.6-android-tv.apk' }
    'Mobile' { 'MarcoMovie-0.5.6-android-mobile.apk' }
    'Lite' { 'MarcoMovie-0.5.0-android-lite.apk' }
}
$package='com.pilipala.marcomovie'
$activity='.MainActivity'
if ($Client -eq 'Lite') { $package+='.lite'; $activity='.LiteActivity' }
& $adb -s $Serial install -r (Join-Path $PSScriptRoot "dist/$apk")
if ($LASTEXITCODE -ne 0) { throw 'APK installation failed.' }
& $adb -s $Serial reverse tcp:18765 tcp:18765
if ($LASTEXITCODE -ne 0) { throw 'adb reverse failed.' }
& $adb -s $Serial shell am start -W -n "$package/$activity"
if ($LASTEXITCODE -ne 0) { throw 'Activity start failed.' }
