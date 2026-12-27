# Each block uses independent directories for all participants. A reused directory
# always belongs to the same block and version, and never opens its save on round 1.
param(
    [Parameter(Mandatory)][string]$Root,
    [ValidateRange(1,36)][int]$Blocks=6,
    [switch]$Companion,
    [switch]$MenuOnly
)
$orders=if($Companion){
    '0.1.7,opcodes','opcodes,0.1.7'
}else{
    'none,0.1.6,0.1.7','0.1.6,0.1.7,none','0.1.7,none,0.1.6',
    '0.1.7,0.1.6,none','none,0.1.7,0.1.6','0.1.6,none,0.1.7'
}
foreach($block in 1..$Blocks){
    $versions=$orders[($block-1)%$orders.Length].Split(',')
    foreach($round in 1,2){
        if($round -eq 2){[array]::Reverse($versions)}
        $position=0
        foreach($v in $versions){
            $position++
            [pscustomobject]@{
                block=$block; round=$round; position=$position; version=$v
                world=($round -eq 2 -and !$MenuOnly -and !$Companion)
                game=(Join-Path $Root "$block-$v")
            }
        }
    }
}
