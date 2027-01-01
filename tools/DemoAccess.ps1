param([Parameter(Mandatory)][ValidateSet('Create','Render','Play')][string]$Action)
$ErrorActionPreference = 'Stop'
$folder = Join-Path $env:LOCALAPPDATA 'NhipVi'
$path = Join-Path $folder 'demo-access.dpapi'
if ($Action -eq 'Create') {
    [IO.Directory]::CreateDirectory($folder) | Out-Null
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    $bytes = New-Object byte[] 16
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    $code = [BitConverter]::ToString($bytes).Replace('-','').ToLowerInvariant()
    $encrypted = ConvertFrom-SecureString (ConvertTo-SecureString $code -AsPlainText -Force)
    $file = [IO.File]::Open($path, [IO.FileMode]::CreateNew)
    try {
        $data = [Text.Encoding]::ASCII.GetBytes($encrypted)
        $file.Write($data,0,$data.Length)
    } finally { $file.Dispose() }
    Write-Output 'Saved demo code with Windows DPAPI. No clipboard changes.'
    return
}
$secret = ConvertTo-SecureString ([IO.File]::ReadAllText($path))
$code = [pscredential]::new('demo',$secret).GetNetworkCredential().Password
if ($code -cnotmatch '^[0-9a-f]{32}$') { throw 'Invalid local code' }
if ($Action -eq 'Render') {
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $digest = $sha.ComputeHash([Text.Encoding]::ASCII.GetBytes($code)) }
    finally { $sha.Dispose() }
    Set-Clipboard -Value ([BitConverter]::ToString($digest).Replace('-','').ToLowerInvariant())
    Write-Output 'Copied DEMO_CODE_SHA256 for Render.'
} else {
    Set-Clipboard -Value $code
    Write-Output 'Copied demo code for Play Console. Clear clipboard history after pasting.'
}
