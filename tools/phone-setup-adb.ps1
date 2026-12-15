# OPTIONAL helper for the Galaxy J7 (SM-J700H, Android 6.0.1). No root needed.
# Exempts the kiosk browser and the DLNA renderer from Doze/battery optimization
# and prints the phone's Wi-Fi IP and MAC. Everything here can also be done by
# hand in the phone's Settings (see README).
#
# Needs Google's official "SDK Platform-Tools" (adb.exe): download it yourself
# from developer.android.com/tools/releases/platform-tools and unzip it.
# On the phone: Settings > About device > Software info > tap "Build number" 7 times,
# then Settings > Developer options > USB debugging = on.
#
# Run:  powershell -ExecutionPolicy Bypass -File .\tools\phone-setup-adb.ps1 -Adb C:\platform-tools\adb.exe

param(
    [string]$Adb = "adb",
    [string[]]$Packages = @("com.babyroom.panel")
)

function Invoke-Adb([string[]]$a) { & $Adb @a }

Write-Host "== Connected devices"
Invoke-Adb @("devices")

Write-Host "== Android version (should be 6.0.1)"
Invoke-Adb @("shell", "getprop", "ro.build.version.release")

foreach ($p in $Packages) {
    $found = Invoke-Adb @("shell", "pm", "list", "packages", $p)
    if (-not ($found -match [regex]::Escape($p))) {
        Write-Host "Not installed (skipped): $p" -ForegroundColor Yellow
        continue
    }
    Write-Host "== Battery-optimization exemption (Doze whitelist): $p"
    Invoke-Adb @("shell", "dumpsys", "deviceidle", "whitelist", "+$p")
}

Write-Host "== Keep Wi-Fi on while the screen is off"
Invoke-Adb @("shell", "settings", "put", "global", "wifi_sleep_policy", "2")

Write-Host "== Phone Wi-Fi address and MAC (use the MAC for a DHCP reservation in the router)"
Invoke-Adb @("shell", "ip", "addr", "show", "wlan0")

Write-Host ""
Write-Host "Done. Also check on the phone: Smart Manager > Battery > App power saving = off for both apps."
