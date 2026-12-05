# ============================================================
#  ADB Fix - Plan B (registry DeviceInterfaceGUIDs)
#  Run in an ADMIN PowerShell (5.1 compatible, ASCII only)
# ------------------------------------------------------------
#  Root cause:
#    The phone's ADB interface (MI_01) has NO DeviceInterfaceGUID
#    in its Device Parameters key. winusb.sys therefore registers
#    no device interface, so adb.exe (which enumerates by GUID
#    {F72FE0D4-CBCB-407D-8814-9ED673D0DD6B}) finds nothing.
#
#    Evidence: an older phone on this same PC has
#      DeviceInterfaceGUID = {F72FE0D4-...}
#    while the current one has none.
#
#  This script writes that value and restarts the device.
# ============================================================

$ErrorActionPreference = 'Continue'

$GUID    = '{F72FE0D4-CBCB-407D-8814-9ED673D0DD6B}'
$HWID    = 'USB\VID_19D2&PID_0306&MI_01'
$ADB     = 'C:\Android\Sdk\platform-tools\adb.exe'

function Say($t) { Write-Host $t }

Say "============================================================"
Say " ADB Fix - Plan B"
Say "============================================================"
Say ""

# ---- admin ----
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    Say "[X] Need Administrator. Right-click PowerShell -> Run as administrator."
    Read-Host "Press Enter to exit"
    exit 1
}
Say "[OK] Elevated."

# ---- stop adb ----
Say ""
Say "[1] Stopping adb ..."
Get-Process adb -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Sleep -Seconds 2

# ---- find device ----
Say ""
Say "[2] Finding device ..."
$dev = Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
       Where-Object { $_.InstanceId -like "$HWID*" } | Select-Object -First 1
if (-not $dev) {
    Say "[X] Device not found. Is the phone plugged in?"
    Read-Host "Press Enter to exit"
    exit 1
}
$INST = $dev.InstanceId
Say "    $INST"

$dpPath = "HKLM:\SYSTEM\CurrentControlSet\Enum\$INST\Device Parameters"
Say "    reg key: $dpPath"
if (-not (Test-Path $dpPath)) {
    Say "[X] 'Device Parameters' key not found."
    Read-Host "Press Enter to exit"
    exit 1
}

# ---- backup ----
Say ""
Say "[3] Reading current values ..."
$before = Get-ItemProperty $dpPath -ErrorAction SilentlyContinue
$before.PSObject.Properties | Where-Object { $_.Name -notmatch '^PS' } | ForEach-Object {
    Say ("    " + $_.Name + " = " + ($_.Value -join ','))
}

# ---- write ----
Say ""
Say "[4] Writing DeviceInterfaceGUIDs ..."
try {
    New-ItemProperty -Path $dpPath -Name 'DeviceInterfaceGUIDs' -Value @($GUID) `
        -PropertyType MultiString -Force -ErrorAction Stop | Out-Null
    Say "    [OK] written: $GUID"
} catch {
    Say ("    [X] failed: " + $_.Exception.Message)
    Read-Host "Press Enter to exit"
    exit 1
}

# verify
$after = Get-ItemProperty $dpPath -ErrorAction SilentlyContinue
Say "    verify: " + ($after.DeviceInterfaceGUIDs -join ',')

# ---- restart device ----
Say ""
Say "[5] Restarting device (disable/enable) ..."
try {
    Disable-PnpDevice -InstanceId $INST -Confirm:$false -ErrorAction Stop
    Say "    disabled."
    Start-Sleep -Seconds 3
    Enable-PnpDevice -InstanceId $INST -Confirm:$false -ErrorAction Stop
    Say "    enabled."
} catch {
    Say ("    [!] disable/enable failed: " + $_.Exception.Message)
    Say "    Trying pnputil restart ..."
    & pnputil /restart-device "$INST" 2>&1 | ForEach-Object { Say ("    " + $_) }
}
Start-Sleep -Seconds 6

# ---- verify interface ----
Say ""
Say "[6] Checking interface registration ..."
$key = "HKLM:\SYSTEM\CurrentControlSet\Control\DeviceClasses\$GUID"
$ok = $false
if (Test-Path $key) {
    $hits = Get-ChildItem $key -ErrorAction SilentlyContinue |
            Where-Object { $_.PSChildName -match 'VID_19D2&PID_0306' }
    if ($hits) {
        Say "    [OK] registered!"
        $hits | ForEach-Object { Say ("        " + $_.PSChildName) }
        $ok = $true
    } else {
        Say "    [X] still not registered."
    }
} else {
    Say "    [X] class key not found."
}

# ---- test adb ----
Say ""
Say "[7] Testing adb ..."
if (Test-Path $ADB) {
    & $ADB kill-server 2>&1 | Out-Null
    Start-Sleep -Seconds 1
    & $ADB start-server 2>&1 | Out-Null
    Start-Sleep -Seconds 3
    Say ""
    Say "=== adb devices -l ==="
    & $ADB devices -l 2>&1 | ForEach-Object { Say ("    " + $_) }
}

Say ""
Say "============================================================"
if ($ok) {
    Say " Looks good. If adb list is still empty, UNPLUG and REPLUG."
} else {
    Say " Not registered yet. Next step: Device Manager manual pick."
    Say "   1) Win+X -> Device Manager"
    Say "   2) Find 'ADB Interface' (under 'Universal Serial Bus devices')"
    Say "   3) Right-click -> Update driver"
    Say "   4) Browse my computer -> Let me pick from a list"
    Say "   5) Pick 'Android ADB Interface' / 'Android Composite ADB Interface'"
}
Say "============================================================"
Read-Host "Press Enter to exit"
