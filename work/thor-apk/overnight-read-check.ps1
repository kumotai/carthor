param([Parameter(Mandatory)][string]$Serial)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Set-Location $root
$adb = (Resolve-Path 'work/platform-tools/adb.exe').Path
$report = Join-Path $PSScriptRoot ('overnight-' + (Get-Date -Format yyyyMMdd-HHmmss) + '.log')
$expected = '0b700fa985e66b297d7cc7fa2556c5a9ae660bd5a700c0702f3473dd2a9edae6'
$finish = (Get-Date).Date.AddDays(1).AddHours(7)
function Record([string]$Message) {
    $line = "$(Get-Date -Format o) $Message"
    Add-Content -LiteralPath $report -Value $line
    Write-Output $line
}
$passed = 0
$missed = 0
Record "Started read-only SoulSilver retention checks. Finish $($finish.ToString('o'))."
while ((Get-Date) -lt $finish) {
    $next = (Get-Date).AddMinutes(30)
    $null = & $adb connect $Serial 2>&1
    $state = & $adb -s $Serial get-state 2>&1
    if ("$state" -eq 'device') {
        $result = (& $adb -s $Serial shell am instrument -w -e mode read-only com.kouzex.thortest/.SaveRoundTrip 2>&1) -join ' '
        if ($result.Contains("PASS: read-only $expected")) {
            $passed++
            Record "PASS $passed. Two matching 524288-byte cartridge reads, SHA-256 $expected."
        } elseif ($result.Contains('PASS: read-only') -or $result.Contains('Wrong cart')) {
            Record "Cartridge or save changed. Ending the run. $result"
            break
        } else {
            $missed++
            Record "Read check incomplete. $result"
        }
    } else {
        $missed++
        Record "Wireless debugging unavailable. Retrying next interval."
    }
    $wake = if ($next -lt $finish) { $next } else { $finish }
    $seconds = [int][Math]::Ceiling(($wake - (Get-Date)).TotalSeconds)
    if ($seconds -gt 0) { Start-Sleep -Seconds $seconds }
}
Record "Finished. Passed $passed checks. Incomplete or unavailable $missed."
