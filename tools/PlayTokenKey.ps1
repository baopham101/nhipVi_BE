# Windows only. The protected file is bound to this Windows user and machine.
[CmdletBinding()]
param([switch]$Create, [switch]$Copy)
$ErrorActionPreference = 'Stop'
if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) { throw 'Requires Windows DPAPI.' }
if ($Create.IsPresent -eq $Copy.IsPresent) { throw 'Choose -Create or -Copy.' }
$folder = Join-Path $env:LOCALAPPDATA 'NhipVi\vault'
$file = Join-Path $folder 'play-token-v1.dpapi'
if ($Create) {
    [void][IO.Directory]::CreateDirectory($folder)
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($bytes)
        $secret = ConvertTo-SecureString ([BitConverter]::ToString($bytes).Replace('-','')) -AsPlainText -Force
        $protected = ConvertFrom-SecureString $secret
        $stream = [IO.File]::Open($file,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        try {
            $data = [Text.Encoding]::ASCII.GetBytes($protected)
            $stream.Write($data,0,$data.Length)
        } finally { $stream.Dispose() }
    } finally {
        $random.Dispose()
        [Array]::Clear($bytes,0,$bytes.Length)
    }
}
$check = ConvertTo-SecureString ([IO.File]::ReadAllText($file))
try {
    $value = ([pscredential]::new('vault',$check)).GetNetworkCredential().Password
    if ($value -cnotmatch '^[A-F0-9]{64}$') { throw 'Invalid stored key.' }
    if ($Copy) {
        Set-Clipboard -Value $value
        Write-Output 'Da sao chep khoa. Dan vao Render va kho mat khau, sau do xoa lich su clipboard.'
    } else {
        Write-Output 'Da tao va kiem tra ban luu khoa DPAPI.'
    }
} finally {
    $check.Dispose()
    $value = $null
}
