param([switch]$Fresh, [switch]$Verify)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$emulator = Join-Path $sdk 'emulator\emulator.exe'
$avd = 'Qingxu_API_35'

function Find-DemoDevice {
    foreach ($line in (& $adb devices -l)) {
        if ($line -match '^(emulator-\d+)\s+(device|offline)\s') {
            $serial = $Matches[1]
            $name = & $adb -s $serial emu avd name 2>$null | Select-Object -First 1
            if (([string]$name).Trim() -eq $avd) { return $serial }
        }
    }
}

function Invoke-DemoAdb {
    $output = & $adb -s $device @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed. $output" }
    $output
}

Push-Location (Join-Path $PSScriptRoot '..')
try {
    $device = Find-DemoDevice
    if (!$device) {
        if ($avd -notin (& $emulator -list-avds)) { throw "Missing AVD $avd" }
        Start-Process $emulator -ArgumentList '-avd', $avd -WindowStyle Normal
    }
    $deadline = (Get-Date).AddMinutes(5)
    while (!$device -or (([string](& $adb -s $device shell getprop sys.boot_completed 2>$null)).Trim() -ne '1')) {
        if ((Get-Date) -gt $deadline) { throw "Boot timeout for $avd" }
        Start-Sleep -Seconds 2
        $device = Find-DemoDevice
    }
    if ((Invoke-DemoAdb shell getprop ro.product.cpu.abi) -ne 'x86_64') { throw 'Expected x86_64 emulator' }
    & .\gradlew.bat -I scripts/emulator.init.gradle :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed' }

    $url = 'http://127.0.0.1:18765/v1/models'
    try { $models = Invoke-RestMethod $url -TimeoutSec 2 } catch {
        Start-Process pythonw.exe -ArgumentList 'scripts/demo_api.py' -WindowStyle Hidden
        Start-Sleep -Seconds 2
        $models = Invoke-RestMethod $url -TimeoutSec 3
    }
    if (@($models.data).Count -ne 1 -or $models.data[0].id -ne 'manga-demo') {
        throw 'Unexpected local API on port 18765'
    }
    $apk = 'app/build/emulator/outputs/apk'
    Invoke-DemoAdb install -r "$apk/debug/app-debug.apk"
    Invoke-DemoAdb install -r -t "$apk/androidTest/debug/app-debug-androidTest.apk"
    $freshValue = $Fresh.IsPresent.ToString().ToLowerInvariant()
    $verifyValue = $Verify.IsPresent.ToString().ToLowerInvariant()
    $result = Invoke-DemoAdb shell am instrument -w -e demo $avd -e fresh $freshValue -e verify $verifyValue -e class com.manga.translate.EmulatorDemoTest com.manga.translate.v4.test/androidx.test.runner.AndroidJUnitRunner
    $result
    if ($result -notcontains 'OK (1 test)' -or !($result -match 'EmulatorDemoTest:\.')) {
        throw 'Demo setup failed or skipped'
    }
    if ($Verify) { Write-Output 'Verified detection, OCR, mock translation and saved results.' }
    Invoke-DemoAdb shell am start -W -n com.manga.translate.v4/com.manga.translate.app.MainActivity
} finally {
    Pop-Location
}
