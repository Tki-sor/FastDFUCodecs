param(
    [Parameter(Mandatory)][string]$Root,
    [Parameter(Mandatory)][string]$Report,
    [Parameter(Mandatory)][string]$JavaHome
)
$ErrorActionPreference='Stop'
$work=(New-Item -ItemType Directory -Path "$PSScriptRoot/../../build/jei-audit-$([guid]::NewGuid().ToString('N'))").FullName
& "$JavaHome/bin/javac.exe" -J-XX:ActiveProcessorCount=2 -proc:none --release 21 -encoding UTF-8 -d $work "$PSScriptRoot/CraftingTrace.java" "$PSScriptRoot/CompareCrafting.java" "$PSScriptRoot/SmokeCrafting.java"
if($LASTEXITCODE){throw 'Failed to compile crafting checks'}
$flags=@('-Xmx640m','-XX:ActiveProcessorCount=2','-cp',$work)
& "$JavaHome/bin/java.exe" @flags fastdfuprobe.atm.SmokeCrafting
if($LASTEXITCODE){throw 'Crafting control failure'}
& "$JavaHome/bin/java.exe" @flags fastdfuprobe.atm.CompareCrafting --survey $Root $Report
if($LASTEXITCODE){throw 'Crafting comparison failed'}
