# Puts Kish on a Galaxy Watch (or another Wear OS 4+ watch) over Wi-Fi. Runs on plain Windows PowerShell 5.1.
# It fetches Google's own "platform-tools" (adb) once, straight from Google, and uses it to install Kish-Watch.apk from this folder.
param([string]$Adb, [string]$PairAt, [string]$Code, [string]$ConnectAt, [string]$Apk = (Join-Path $PSScriptRoot 'Kish-Watch.apk'), [switch]$CheckOnly)
$ErrorActionPreference = 'Stop'

function Say($text, $colour = 'White') { Write-Host $text -ForegroundColor $colour }
function Stop-Here($text) { Say ''; Say $text 'Yellow'; exit 1 }

# adb writes ordinary messages to the error stream, which PowerShell 5.1 would treat as a failure.
function Adb { $ErrorActionPreference = 'Continue'; (& $script:Adb @args 2>&1 | ForEach-Object { "$_" }) -join "`n" }

function Get-Adb {
    $home_ = Join-Path $env:LOCALAPPDATA 'Kish'
    $exe = Join-Path $home_ 'platform-tools\adb.exe'
    if (Test-Path $exe) { return $exe }
    Say "Getting Google's installer tool (about 8 MB, only the first time)..."
    New-Item -ItemType Directory -Force $home_ | Out-Null
    $zip = Join-Path $home_ 'platform-tools.zip'
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $ProgressPreference = 'SilentlyContinue'
    Invoke-WebRequest -UseBasicParsing 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip
    Expand-Archive -Force $zip $home_
    Remove-Item $zip
    $exe
}

# The watch among everything that is connected (a phone may be plugged in too).
function Find-Watch {
    foreach ($line in (Adb devices) -split "`n") {
        if ($line -match '^(\S+)\s+device\s*$') {
            $id = $Matches[1]
            if ((Adb -s $id shell getprop ro.build.characteristics) -match 'watch') { return $id }
        }
    }
}

# A watch announces its address on the Wi-Fi itself, so usually nobody has to type it. Empty when it can't be found.
function Find-Address($kind, $seconds, $ip) {
    for ($i = 0; $i -lt $seconds; $i++) {
        foreach ($line in (Adb mdns services) -split "`n") {
            if ($line -match "_adb-tls-$kind\S*\s+((\d{1,3}(?:\.\d{1,3}){3}):\d{2,5})" -and (-not $ip -or $Matches[2] -eq $ip)) { return $Matches[1] }
        }
        Start-Sleep -Seconds 1
    }
}

function Find-Known {
    foreach ($line in (Adb mdns services) -split "`n") {
        if ($line -match '_adb-tls-connect\S*\s+(\d{1,3}(?:\.\d{1,3}){3}:\d{2,5})') { $Matches[1] }
    }
}

function Ask-Address($question, $given) {
    $a = $given
    while ($a -notmatch '^\d{1,3}(\.\d{1,3}){3}:\d{2,5}$') {
        if ($a) { Say 'That should look like 192.168.1.23:41234' 'Yellow' }
        $a = (Read-Host $question) -replace '\s', ''
    }
    $a
}

if (-not $Adb) { $Adb = Get-Adb }
$script:Adb = $Adb
if ($CheckOnly) { Say (Adb version); exit 0 }
if (-not (Test-Path $Apk)) { Stop-Here 'Kish-Watch.apk is missing. Unzip the whole folder first, then run this again from there.' }

$watch = Find-Watch
if (-not $watch) { # a watch that was paired before needs no new code
    Say 'Looking for a watch this computer already knows...'
    for ($i = 0; $i -lt 6 -and -not $watch; $i++) {
        $known = if ($ConnectAt) { @($ConnectAt) } else { @(Find-Known) }
        foreach ($to in $known) { Adb connect $to | Out-Null }
        $watch = Find-Watch
        if (-not $watch) { Start-Sleep -Seconds 1 }
    }
}
if (-not $watch) {
    Say ''
    Say 'The watch and this computer must be on the same Wi-Fi.' 'Cyan'
    Say 'On the watch: Settings > Developer options > Wireless debugging > Pair new device.' 'Cyan'
    Say 'It shows a 6-digit Wi-Fi pairing code, with an IP address & Port. Keep that screen open.' 'Cyan'
    Say ''
    if (-not $PairAt) { Say 'Looking for the watch (up to a minute)...'; $PairAt = Find-Address 'pairing' 60 }
    if ($PairAt) { Say "Found it at $PairAt. The watch should show the same IP address & Port." 'Green' }
    $pair = Ask-Address 'IP address & Port on that screen' $PairAt
    while ($Code -notmatch '^\d{6}$') { $Code = (Read-Host '6-digit pairing code') -replace '\D', '' }
    $said = Adb pair $pair $Code
    if ($said -notmatch 'Successfully paired') { Say $said; Stop-Here "The watch didn't accept that. Close the screen on the watch, tap Pair new device again and use the new numbers." }
    Say 'Paired.' 'Green'
    if (-not $ConnectAt) {
        $found = Find-Address 'connect' 15 ($pair -split ':')[0]
        if ($found) { Adb connect $found | Out-Null }
    }
    Start-Sleep -Seconds 2
    $watch = Find-Watch
    if (-not $watch) {
        Say ''
        Say 'Now go back one screen, to Wireless debugging. It shows an IP address & Port with a different port.' 'Cyan'
        $to = Ask-Address 'IP address & Port on this screen' $ConnectAt
        $said = Adb connect $to
        if ($said -notmatch 'connected to') { Say $said; Stop-Here "Couldn't reach the watch. Check that both are on the same Wi-Fi and that the watch's screen is on, then run this again." }
        $watch = Find-Watch
        if (-not $watch) { Stop-Here "Something is connected at $to, but it isn't a watch." }
    }
}

Say 'Installing Kish on the watch. Keep it near, this can take a minute or two...'
$said = Adb -s $watch install -r -g $Apk
if ($said -notmatch '(?m)^Success') {
    Say $said
    if ($said -match 'UPDATE_INCOMPATIBLE') { Stop-Here 'Another Kish is on the watch already. Remove it there first, then run this again.' }
    Stop-Here "It didn't install. The lines above say why."
}
# So that new versions can come from inside Kish: its Update button works without this computer.
Adb -s $watch shell appops set app.hermesglasses REQUEST_INSTALL_PACKAGES allow | Out-Null
Adb -s $watch shell am start -n app.hermesglasses/app.hermesglasses.watch.MainActivity | Out-Null
Adb disconnect $watch | Out-Null
Say ''
Say 'Kish is on your watch.' 'Green'
Say 'From now on, new versions come from the Update button in Kish itself.'
Say 'Now open Kish on your phone once. Then turn Wireless debugging off again on the watch: it uses battery.'
