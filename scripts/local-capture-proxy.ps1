# kdclash local capture proxy launcher (Windows).
# Usage:
#   .\scripts\local-capture-proxy.ps1                 # auto: adb if device ready, else lan
#   .\scripts\local-capture-proxy.ps1 -Mode adb
#   .\scripts\local-capture-proxy.ps1 -Mode lan -LanIp 192.168.10.12
#   .\scripts\local-capture-proxy.ps1 -Mode adb -SubPort 8765 -ProxyPort 8888
# Extra arguments are passed through to local-capture-proxy.py (e.g. --adb path).
param(
    [ValidateSet('auto', 'adb', 'lan')]
    [string]$Mode = 'auto',
    [string]$Adb = '',
    [int]$SubPort = 8765,
    [int]$ProxyPort = 8888,
    [string]$LanIp = '',
    [string]$Log = '',
    [string]$Python = '',
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Rest = @()
)

$ErrorActionPreference = 'Stop'
try {
    [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
    $OutputEncoding = New-Object System.Text.UTF8Encoding($false)
    $env:PYTHONUTF8 = '1'
    $env:PYTHONIOENCODING = 'utf-8'
} catch { }

$script = Join-Path $PSScriptRoot 'local-capture-proxy.py'
if (-not (Test-Path -LiteralPath $script)) {
    Write-Error "missing script: $script"
    exit 1
}

$exe = if ($Python) { $Python } else { 'python' }
if (-not (Get-Command $exe -ErrorAction SilentlyContinue)) {
    if (-not $Python -and (Get-Command py -ErrorAction SilentlyContinue)) {
        $exe = 'py'
    } else {
        Write-Error "Python not found; install Python 3 or pass -Python <path>"
        exit 1
    }
}

$pyArgs = @($script, '--mode', $Mode, '--sub-port', "$SubPort", '--proxy-port', "$ProxyPort")
if ($Adb) { $pyArgs += @('--adb', $Adb) }
if ($LanIp) { $pyArgs += @('--lan-ip', $LanIp) }
if ($Log) { $pyArgs += @('--log', $Log) }
if ($Rest -and $Rest.Count -gt 0) { $pyArgs += $Rest }

& $exe @pyArgs
exit $LASTEXITCODE
