# Compare key sets, never recipe bodies. Raw differences remain in the disposable trial directory.
param(
    [Parameter(Mandatory)][string]$Baseline,
    [Parameter(Mandatory)][string]$Candidate,
    [Parameter(Mandatory)][string]$Csv,
    [switch]$SawmillOnly
)
$ErrorActionPreference='Stop'
function Get-AtmIds([string]$Directory, [string]$Kind) {
    $ids=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    if ($Kind -eq 'generated') {
        $source=Get-ChildItem -LiteralPath "$Directory/dynamic-data-pack-cache" -Filter 'sawmill-sawmill_recipes.zip' -Recurse -File
        $zip=[IO.Compression.ZipFile]::OpenRead($source.FullName)
        try {
            foreach ($file in $zip.Entries) {
                if ($file.FullName -cmatch '^data/sawmill/recipe/(.*)\.json$') { [void]$ids.Add('sawmill:'+$Matches[1]) }
            }
        } finally { $zip.Dispose() }
    } else {
        foreach ($line in [IO.File]::ReadLines((Get-Item -LiteralPath "$Directory/inventory-$Kind.txt").FullName)) {
            $id=$line.Split([char]9)[0]
            if (!$ids.Add($id)) { throw "Duplicate ID in $Kind" }
        }
    }
    if (!$ids.Count) {throw "Missing IDs in $Kind"}
    return ,$ids
}
function Compare-AtmIds([string]$Kind,$A,$B) {
    $aOnly=[Collections.Generic.HashSet[string]]::new($A,$A.Comparer)
    $bOnly=[Collections.Generic.HashSet[string]]::new($B,$B.Comparer)
    $aOnly.ExceptWith($B)
    $bOnly.ExceptWith($A)
    if ($Kind.EndsWith('_without_generated')) {
        [IO.File]::WriteAllLines((Join-Path $Candidate "$Kind-baseline-only.txt"),[string[]]@($aOnly | Sort-Object))
        [IO.File]::WriteAllLines((Join-Path $Candidate "$Kind-candidate-only.txt"),[string[]]@($bOnly | Sort-Object))
    }
    [pscustomobject]@{stage=$Kind;baseline=$A.Count;candidate=$B.Count;common=$A.Count-$aOnly.Count;baseline_only=$aOnly.Count;candidate_only=$bOnly.Count}
}
foreach ($dir in $Baseline,$Candidate) {
    if (!(Test-Path -LiteralPath "$dir/.fastdfu-test")) {throw 'Use isolated game copies only'}
}
$genA=Get-AtmIds $Baseline 'generated'
$genB=Get-AtmIds $Candidate 'generated'
$report=@(
    Compare-AtmIds 'generated' $genA $genB
    if (!$SawmillOnly) {
        foreach ($kind in 'files','recipes') {
            $a=Get-AtmIds $Baseline $kind
            $b=Get-AtmIds $Candidate $kind
            Compare-AtmIds $kind $a $b
            $a.ExceptWith($genA)
            $b.ExceptWith($genB)
            Compare-AtmIds ($kind+'_without_generated') $a $b
        }
    }
)
$report | Export-Csv -LiteralPath $Csv -Encoding utf8NoBOM
$report
