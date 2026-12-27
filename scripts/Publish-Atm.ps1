param(
    [Parameter(Mandatory)][string[]]$GameDir,
    [string]$OutputDirectory=(Join-Path $PSScriptRoot '../docs')
)
$ErrorActionPreference='Stop'
$base=Join-Path $OutputDirectory 'evidence/0.1.3'
New-Item -ItemType Directory -Path $base -Force | Out-Null
$tmp=Join-Path $base 'trials.pending.csv'
& "$PSScriptRoot/Read-AtmTrial.ps1" -GameDir $GameDir -Csv $tmp
$rows=@(Import-Csv -LiteralPath $tmp)
if (!$rows.Count -or ($rows | Where-Object record -ne 'False') -or
    @($rows.probe_sha256 | Sort-Object -Unique).Count -ne 1 -or @($rows.java | Sort-Object -Unique).Count -ne 1) {
    throw 'Do not mix recordings, probes or Java versions'
}
$jar=Get-Item "$PSScriptRoot/../build/libs/fastdfucodecs-0.1.3-experimental+1.21.1-neoforge.jar"
$hash=(Get-FileHash -LiteralPath $jar.FullName).Hash
foreach ($entry in $rows) {
    if ($entry.mode -eq 'mod' -and $entry.mod_sha256 -ne $hash) {throw 'Unexpected version'}
    if ($entry.entered_ms -and ($entry.recipes_ready -ne $entry.recipes_client -or
        $entry.recipes_ready -ne $entry.recipes_server -or [double]$entry.reload_client_ms -lt [double]$entry.reload_server_ms)) {
        throw 'Check recipe drift and synchronization within the run'
    }
}
foreach ($mode in 'baseline','mod') {
    if (!($rows | Where-Object { $_.mode -eq $mode -and $_.entered_ms })) {throw "No complete $mode trial"}
}
$json=($rows | ConvertTo-Json -Depth 3 -Compress -AsArray).Replace('<','\u003c')
$template=Get-Content "$PSScriptRoot/AtmReport.html" -Raw -Encoding utf8
$template.Replace('__TRIALS__',$json) | Set-Content -LiteralPath "$OutputDirectory/atm10.html" -Encoding utf8NoBOM
Move-Item -LiteralPath $tmp -Destination (Join-Path $base 'trials.csv') -Force
