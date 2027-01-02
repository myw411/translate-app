param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [Parameter(Mandatory=$true)][ValidateSet('mock','paid','soniox')][string]$Mode
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$lib = Join-Path $PSScriptRoot 'build\install\relay\lib\*'
if ($Serial -notmatch '^[\w.:-]+$' -or (& $adb -s $Serial get-state) -ne 'device') {
    throw 'Select the paired test phone first.'
}
if ($Mode -eq 'paid') {
    $hashes = foreach ($i in 0..5) {
        (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $root "private\pack\samples\en$i.pcm")).Hash.ToLowerInvariant()
    }
}
$beforeSerial = $env:ANDROID_SERIAL
$beforeAdb = $env:FIELD_ADB
$beforeHashes = $env:FIELD_SAMPLE_HASHES
& $adb -s $Serial reverse --no-rebind tcp:39451 tcp:39451
if ($LASTEXITCODE -ne 0) { throw 'Tunnel unavailable. No existing mapping was replaced.' }
try {
    $env:ANDROID_SERIAL = $Serial
    $env:FIELD_ADB = $adb
    $env:FIELD_SAMPLE_HASHES = if ($Mode -eq 'paid') { $hashes -join '' } else { 'none' }
    & $java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' -cp $lib app.fieldtranslate.Relay "--$Mode"
    $result = $LASTEXITCODE
} finally {
    $env:ANDROID_SERIAL = $beforeSerial
    $env:FIELD_ADB = $beforeAdb
    $env:FIELD_SAMPLE_HASHES = $beforeHashes
    & $adb -s $Serial reverse --remove tcp:39451
    if ($LASTEXITCODE -eq 0) { Write-Output 'TUNNEL_REMOVED' } else { Write-Warning 'Check test tunnel cleanup after reconnect.' }
}
if ($result -ne 0) { throw "Bridge ended ($result)" }
