# Kish for PC: lets the Kish app on your phone open pages and videos on this computer, on the screen you choose.
# Runs on plain Windows PowerShell 5.1, nothing to install. It only listens on your own network, only obeys commands signed
# with the pairing code below, and can do two things: open a web address, and press play/pause and volume keys.
param([int]$Port = 8795, [switch]$NewCode)
$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;
public class KishScreen { public string Device; public string Id; public int L, T, R, B; public bool Primary; }
public static class KishWin {
    [StructLayout(LayoutKind.Sequential)] struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)] struct MONITORINFOEX { public int cb; public RECT mon; public RECT work; public int flags; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string device; }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)] struct DISPLAY_DEVICE { public int cb; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string name; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string text; public int flags; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string id; [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string key; }
    delegate bool MonProc(IntPtr m, IntPtr dc, IntPtr r, IntPtr d);
    delegate bool WinProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] static extern bool EnumDisplayMonitors(IntPtr dc, IntPtr clip, MonProc p, IntPtr d);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool GetMonitorInfoW(IntPtr m, ref MONITORINFOEX i);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool EnumDisplayDevicesW(string dev, int n, ref DISPLAY_DEVICE d, int flags);
    [DllImport("user32.dll")] static extern bool EnumWindows(WinProc p, IntPtr l);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern int GetWindowTextLengthW(IntPtr h);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int how);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int hh, uint flags);
    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] static extern void keybd_event(byte key, byte scan, uint flags, UIntPtr extra);
    public static void Ready() { SetProcessDPIAware(); }
    public static List<KishScreen> Screens() {
        var found = new List<KishScreen>();
        MonProc each = delegate(IntPtr m, IntPtr dc, IntPtr r, IntPtr d) {
            var i = new MONITORINFOEX(); i.cb = Marshal.SizeOf(typeof(MONITORINFOEX));
            if (GetMonitorInfoW(m, ref i)) {
                var dd = new DISPLAY_DEVICE(); dd.cb = Marshal.SizeOf(typeof(DISPLAY_DEVICE));
                string id = EnumDisplayDevicesW(i.device, 0, ref dd, 1) ? dd.id : "";
                found.Add(new KishScreen { Device = i.device, Id = id, L = i.work.L, T = i.work.T, R = i.work.R, B = i.work.B, Primary = (i.flags & 1) == 1 });
            }
            return true;
        };
        EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, each, IntPtr.Zero);
        return found;
    }
    public static List<long> Windows(int[] pids) {
        var want = new HashSet<int>(pids ?? new int[0]); var found = new List<long>();
        WinProc each = delegate(IntPtr h, IntPtr l) {
            uint pid; GetWindowThreadProcessId(h, out pid);
            if (want.Contains((int)pid) && IsWindowVisible(h) && GetWindowTextLengthW(h) > 0) found.Add(h.ToInt64());
            return true;
        };
        EnumWindows(each, IntPtr.Zero);
        return found;
    }
    public static void Place(long window, int l, int t, int r, int b) {
        var h = new IntPtr(window);
        ShowWindow(h, 9);
        SetWindowPos(h, IntPtr.Zero, l + 40, t + 40, (r - l) - 80, (b - t) - 80, 0x0040);
        ShowWindow(h, 3);
        SetForegroundWindow(h);
    }
    public static void Press(byte key, int times) { for (int i = 0; i < times; i++) { keybd_event(key, 0, 1, UIntPtr.Zero); keybd_event(key, 0, 3, UIntPtr.Zero); } }
}
'@
[KishWin]::Ready()

# ---- the pairing code, kept on this computer and readable only by this Windows user ----
$folder = Join-Path $env:LOCALAPPDATA 'Kish'
$codeFile = Join-Path $folder 'pairing-code.txt'
if ($env:KISH_PC_CODE) { $code = $env:KISH_PC_CODE }
elseif ((Test-Path $codeFile) -and -not $NewCode) { $code = (Get-Content $codeFile -Raw).Trim() }
else {
    $letters = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'  # 32 letters without lookalikes, so every byte maps evenly
    $bytes = New-Object byte[] 16
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create(); $rng.GetBytes($bytes); $rng.Dispose()
    $code = -join ($bytes | ForEach-Object { $letters[$_ % 32] })
    New-Item -ItemType Directory -Force $folder | Out-Null
    Set-Content -Path $codeFile -Value $code -Encoding ASCII
}
$utf8 = New-Object Text.UTF8Encoding $false
$hmac = New-Object Security.Cryptography.HMACSHA256 (,$utf8.GetBytes($code))
function Sign([string]$text) { return -join ($hmac.ComputeHash($utf8.GetBytes($text)) | ForEach-Object { $_.ToString('x2') }) }
function Same([string]$a, [string]$b) {
    if ($a.Length -ne $b.Length) { return $false }
    $diff = 0
    for ($i = 0; $i -lt $a.Length; $i++) { $diff = $diff -bor ([int]$a[$i] -bxor [int]$b[$i]) }
    return $diff -eq 0
}

# ---- what it can do ----
function Get-BuiltInScreen($screens) {
    # Windows knows which connector is the laptop's own panel; on a desktop PC there is none, so the main screen is used.
    try {
        $panels = Get-CimInstance -Namespace root\wmi -ClassName WmiMonitorConnectionParams -ErrorAction Stop |
            Where-Object { [uint32]$_.VideoOutputTechnology -in @([uint32]2147483648, [uint32]6, [uint32]11, [uint32]13) }
        foreach ($p in $panels) {
            $key = ($p.InstanceName -replace '_\d+$', '') -replace '\\', '#'
            $hit = $screens | Where-Object { $_.Id -like "*$key*" } | Select-Object -First 1
            if ($hit) { return $hit }
        }
    } catch { }
    return $screens | Where-Object { $_.Primary } | Select-Object -First 1
}

function Get-Browser {
    $names = @{ 'ChromeHTML' = 'chrome.exe'; 'MSEdgeHTM' = 'msedge.exe'; 'BraveHTML' = 'brave.exe' }
    $wanted = @()
    try {
        $id = (Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\Shell\Associations\UrlAssociations\https\UserChoice').ProgId
        foreach ($n in $names.Keys) { if ($id -like "$n*") { $wanted += $names[$n] } }
    } catch { }
    foreach ($exe in ($wanted + @('chrome.exe', 'msedge.exe', 'brave.exe'))) {
        foreach ($root in 'HKCU:', 'HKLM:') {
            $path = (Get-ItemProperty "$root\Software\Microsoft\Windows\CurrentVersion\App Paths\$exe" -ErrorAction SilentlyContinue).'(default)'
            if ($path -and (Test-Path $path.Trim('"'))) { return $path.Trim('"') }
        }
    }
    return $null
}

function Open-Page([string]$url, [string]$screen) {
    $u = $null
    if (-not [Uri]::TryCreate($url, [UriKind]::Absolute, [ref]$u) -or $u.Scheme -ne 'https') { throw 'Only web pages can be opened.' }
    $clean = $u.AbsoluteUri  # fully escaped, so nothing in it can become an extra browser option
    $browser = Get-Browser
    if (-not $browser) { Start-Process $clean; return @{ done = 'opened'; placed = $false } }
    $name = [IO.Path]::GetFileNameWithoutExtension($browser)
    function Pids { return [int[]]@(Get-Process -Name $name -ErrorAction SilentlyContinue | ForEach-Object { $_.Id }) }
    $before = @([KishWin]::Windows((Pids)))
    Start-Process -FilePath $browser -ArgumentList '--new-window', "`"$clean`""
    $window = 0
    for ($i = 0; $i -lt 40 -and -not $window; $i++) {
        Start-Sleep -Milliseconds 250
        $window = [KishWin]::Windows((Pids)) | Where-Object { $before -notcontains $_ } | Select-Object -First 1
    }
    if (-not $window) { return @{ done = 'opened'; placed = $false } }
    Start-Sleep -Milliseconds 300
    $screens = [KishWin]::Screens()
    $own = Get-BuiltInScreen $screens
    $target = $own
    if ($screen -eq 'other') { $o = $screens | Where-Object { $_.Device -ne $own.Device } | Select-Object -First 1; if ($o) { $target = $o } }
    if ($target) { [KishWin]::Place($window, $target.L, $target.T, $target.R, $target.B) }
    return @{ done = 'opened'; placed = [bool]$target; screens = @($screens).Count }
}

function Invoke-Command2($c) {
    switch ($c.do) {
        'hello' { return @{ done = 'hello'; name = $env:COMPUTERNAME; screens = @([KishWin]::Screens()).Count } }
        'open' { return Open-Page ([string]$c.url) ([string]$c.screen) }
        'key' {
            $keys = @{ Pause = @(0xB3, 1); Mute = @(0xAD, 1); Louder = @(0xAF, 5); Quieter = @(0xAE, 5) }
            $k = $keys[[string]$c.key]
            if (-not $k) { throw 'Unknown key.' }
            [KishWin]::Press([byte]$k[0], [int]$k[1])
            return @{ done = 'pressed' }
        }
        default { throw 'This version of Kish for PC does not know that.' }
    }
}

function Test-Local($address) {
    if ($address.IsIPv4MappedToIPv6) { $address = $address.MapToIPv4() }
    if ([Net.IPAddress]::IsLoopback($address)) { return $true }
    $b = $address.GetAddressBytes()
    if ($b.Length -ne 4) { return $false }
    return $b[0] -eq 10 -or ($b[0] -eq 192 -and $b[1] -eq 168) -or ($b[0] -eq 172 -and $b[1] -ge 16 -and $b[1] -le 31)
}

# ---- listening ----
$ips = @(Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.InterfaceAlias -notmatch 'vEthernet|WSL|VirtualBox|VMware' } | ForEach-Object { $_.IPAddress })
$listener = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Any), $Port
$listener.Start()
Write-Host ''
Write-Host '  Kish for PC is running. Leave this window open.' -ForegroundColor Green
Write-Host ''
Write-Host '  On your phone: Kish, Devices, Laptop. Type in:'
Write-Host "    Address: $($ips -join '  or  ')"
if (-not $env:KISH_PC_CODE) { Write-Host "    Code:    $($code.Substring(0,4))-$($code.Substring(4,4))-$($code.Substring(8,4))-$($code.Substring(12,4))" }
Write-Host ''
Write-Host '  If Windows asks, allow it on private networks.'
Write-Host ''
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
while ($true) {
    $client = $listener.AcceptTcpClient()
    try {
        if (-not (Test-Local $client.Client.RemoteEndPoint.Address)) { continue }
        $client.ReceiveTimeout = 5000; $client.SendTimeout = 5000
        $stream = $client.GetStream()
        $reader = New-Object IO.StreamReader $stream, $utf8, $false, 4096
        $writer = New-Object IO.StreamWriter $stream, $utf8; $writer.NewLine = "`n"; $writer.AutoFlush = $true
        $raw = New-Object byte[] 16; $random.GetBytes($raw)
        $challenge = -join ($raw | ForEach-Object { $_.ToString('x2') })
        $writer.WriteLine("KISH $challenge")
        $buffer = New-Object Text.StringBuilder
        while ($buffer.Length -lt 8192) { $ch = $reader.Read(); if ($ch -lt 0 -or $ch -eq 10) { break }; [void]$buffer.Append([char]$ch) }
        $line = $buffer.ToString()
        $gap = $line.IndexOf(' ')
        if ($gap -lt 0) { continue }
        $body = $line.Substring($gap + 1)
        if (-not (Same $line.Substring(0, $gap) (Sign ($challenge + $body)))) {
            Write-Host "  $(Get-Date -Format HH:mm) Refused: wrong code" -ForegroundColor Yellow
            Start-Sleep -Seconds 1
            continue
        }
        try { $answer = Invoke-Command2 (ConvertFrom-Json $body); Write-Host "  $(Get-Date -Format HH:mm) $($answer.done)" }
        catch { $answer = @{ error = $_.Exception.Message } }
        $text = ConvertTo-Json $answer -Compress
        $writer.WriteLine("$(Sign ("reply$challenge$text")) $text")
    } catch { } finally { $client.Close() }
}
