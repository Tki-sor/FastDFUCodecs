# Each block uses independent directories for all participants. A reused directory
# always belongs to the same block and version, and never opens its save on round 1.
param(
    [Parameter(Mandatory)][string]$Root,
    [ValidateRange(1,36)][int]$Blocks=4,
    [switch]$Companion,
    [switch]$Prefixes,
    [switch]$NextPair,
    [switch]$NextTrio,
    [ValidateSet('0.1.9','0.1.10')][string]$CandidateVersion='0.1.9',
    [switch]$MenuOnly,
    [switch]$LegacyTrio
)
if((($NextPair -or $NextTrio) -and ($LegacyTrio -or $Companion -or $Prefixes)) -or ($NextPair -and $NextTrio) -or
        ($Prefixes -and $LegacyTrio)){throw 'Incompatible survey options'}
if($Prefixes){$Companion=$true}
if($CandidateVersion -ne '0.1.9' -and !($NextTrio -or $NextPair)){throw 'CandidateVersion requires NextTrio or NextPair'}
$before=if($CandidateVersion -eq '0.1.10'){'0.1.9'}else{'0.1.8'}
$orders=if($NextPair){
    "$before,$CandidateVersion","$CandidateVersion,$before"
}elseif($NextTrio){
    "none,$before,$CandidateVersion","$before,$CandidateVersion,none","$CandidateVersion,none,$before",
    "$CandidateVersion,$before,none","none,$CandidateVersion,$before","$before,none,$CandidateVersion"
}elseif($Prefixes){
    '0.1.8,opcodes,prefixes','opcodes,prefixes,0.1.8','prefixes,0.1.8,opcodes',
    'prefixes,opcodes,0.1.8','0.1.8,prefixes,opcodes','opcodes,0.1.8,prefixes'
}elseif($Companion){
    $candidate=if($LegacyTrio){'0.1.7'}else{'0.1.8'}
    "$candidate,opcodes","opcodes,$candidate"
}elseif($LegacyTrio){
    'none,0.1.6,0.1.7','0.1.6,0.1.7,none','0.1.7,none,0.1.6',
    '0.1.7,0.1.6,none','none,0.1.7,0.1.6','0.1.6,none,0.1.7'
}else{
    # Williams square. Each four blocks balance every position and ordered
    # adjacent pair within a round. Round 2 reverses each block below.
    'none,0.1.6,0.1.8,0.1.7','0.1.6,0.1.7,none,0.1.8',
    '0.1.7,0.1.8,0.1.6,none','0.1.8,none,0.1.7,0.1.6'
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
