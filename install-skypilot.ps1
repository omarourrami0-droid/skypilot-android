param(
    [string]$DeviceSerial = "",
    [string]$ApkPath = ""
)

$ErrorActionPreference = "Stop"

$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    $adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
}
if (-not $adb -or -not (Test-Path $adb)) {
    Write-Error "adb.exe not found. Install Android SDK Platform-Tools first."
    exit 1
}

$apk = if ($ApkPath) { $ApkPath } else { Join-Path $PSScriptRoot "app\build\outputs\apk\debug\app-debug.apk" }
if (-not (Test-Path $apk)) {
    Write-Error "APK not found at $apk. Build first with: .\gradlew.bat assembleDebug"
    exit 1
}

$adbArgs = @()
if ($DeviceSerial) { $adbArgs += @("-s", $DeviceSerial) }

Write-Host "[1/4] Checking connected Android device via ADB..."
$devices = & $adb devices
Write-Host $devices
if ($devices -notmatch "\tdevice") {
    Write-Error "No Android device connected over USB or Wireless Debugging."
    exit 1
}

Write-Host "[2/4] Installing SkyPilot APK (least-privilege — grant runtime permissions in-app)..."
& $adb @adbArgs install -r $apk

$pkg = "com.skypilot.agent"
$svc = "$pkg/com.skypilot.agent.accessibility.SkyPilotAccessibilityService"

Write-Host "[3/4] Binding AccessibilityService cleanly while preserving all existing services..."
$current = (& $adb @adbArgs shell settings get secure enabled_accessibility_services).Trim()
if ($current -eq "null" -or [string]::IsNullOrWhiteSpace($current)) { $current = "" }
$parts = @($current -split ":" | Where-Object { $_ -and $_ -ne $svc })

$withoutSelf = ($parts -join ":")
if ([string]::IsNullOrWhiteSpace($withoutSelf)) {
    & $adb @adbArgs shell settings delete secure enabled_accessibility_services | Out-Null
} else {
    & $adb @adbArgs shell settings put secure enabled_accessibility_services $withoutSelf
}
Start-Sleep -Seconds 2

$withSelf = (($parts + $svc) -join ":")
& $adb @adbArgs shell settings put secure enabled_accessibility_services $withSelf
& $adb @adbArgs shell settings put secure accessibility_enabled 1
Start-Sleep -Seconds 2

$crashed = & $adb @adbArgs shell dumpsys accessibility | Select-String -Pattern "Crashed"
if ($crashed) { Write-Warning "Accessibility status: $crashed" }

Write-Host "[4/4] Launching SkyPilot (configure API keys directly inside Settings -> Hardware Keystore)..."
& $adb @adbArgs shell am start -n "$pkg/.MainActivity" | Out-Null
Write-Host "SkyPilot launched cleanly."
