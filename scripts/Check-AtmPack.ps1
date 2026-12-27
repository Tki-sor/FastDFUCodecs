param(
    [Parameter(Mandatory)][string[]]$GameDir,
    [Parameter(Mandatory)][string]$Csv
)
$ErrorActionPreference='Stop'
# Check after timing so reading JARs cannot warm up the next launch.
# Digest of the sorted original JAR hashes, including duplicates. No file names are exported.
$trial=0
$rows=foreach ($item in $GameDir) {
    if (!(Test-Path -LiteralPath "$item/.fastdfu-test") -or
        (!(Test-Path -LiteralPath "$item/manifest.txt") -and !(Test-Path -LiteralPath "$item/trials/1/manifest.txt"))) {
        throw 'Expected a test game directory'
    }
    $files = @(Get-ChildItem -LiteralPath "$item/mods" -Filter '*.jar' -File |
        Where-Object { $_.Name -ne 'fastdfuatmprobe.jar' -and $_.Name -notlike 'fastdfucodecs*.jar' })
    $list = @(foreach ($file in $files) { (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash })
    $plain = [Text.Encoding]::ASCII.GetBytes((($list | Sort-Object) -join "`n"))
    $digest = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($plain))
    $trial++
    [pscustomobject]@{trial=$trial; top_level_jars=$files.Count; sha256_of_sorted_sha256=$digest}
}
if (@($rows.sha256_of_sorted_sha256 | Sort-Object -Unique).Count -ne 1) {throw 'Different pack contents'}
$rows | Export-Csv -LiteralPath $Csv -Encoding utf8NoBOM
$rows
