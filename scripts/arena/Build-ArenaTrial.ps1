# Offline launch helper. Modifies only an independent diagnostic JAR in build/.
param(
    [Parameter(Mandatory)][string]$Project,
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$ModJar,
    [string]$ModDev="$Project/game-tests/build/1.21.1-neoforge/moddev"
)
$ErrorActionPreference='Stop'
$root=(Get-Item -LiteralPath $Project).FullName
$target=Get-Item -LiteralPath $ModJar
if($target.Name -cne 'fastdfucodecs-0.1.9-experimental+1.21.1-neoforge.jar'){throw 'Wrong target'}
$job=(New-Item -ItemType Directory -Path "$root/build/arena-diagnostic-$([guid]::NewGuid().ToString('N'))").FullName
foreach($d in 'scripts','classes','build/libs','build/atm'){New-Item -ItemType Directory -Path "$job/$d"|Out-Null}
function Set-TraceSite([string]$Text,[string]$From,[string]$To){
    if(!$Text.Contains($From) -or $Text.IndexOf($From) -ne $Text.LastIndexOf($From)){throw "Non-unique trace site $From"}
    return $Text.Replace($From,$To)
}
$body=Get-Content -LiteralPath "$root/src/main/java/dev/fastdfu/RecipeArena.java" -Raw
$body=Set-TraceSite $body 'public final class RecipeArena {' 'public final class RecipeArena {
    private ArenaTrace trace;'
$body=Set-TraceSite $body 'return new RecipeArena(length, words);' 'var table = new RecipeArena(length, words);
        table.trace=new ArenaTrace(length,items,words);
        return table;'
$body=Set-TraceSite $body 'else table.write(index, mask);' 'else { table.write(index, mask); table.trace.collect(index,mask); }'
[IO.File]::WriteAllText("$job/RecipeArena.java",$body)
& "$JavaHome/bin/javac" -J-XX:ActiveProcessorCount=1 -proc:none --release 21 -encoding UTF-8 -cp $target.FullName -d "$job/classes" "$PSScriptRoot/ArenaTrace.java" "$job/RecipeArena.java"
if($LASTEXITCODE){throw 'Arena trace compilation failed'}
$jar="$job/build/libs/$($target.Name)"
Copy-Item -LiteralPath $target.FullName -Destination $jar
& "$JavaHome/bin/jar" -J-XX:ActiveProcessorCount=1 --update --date=2025-01-01T00:00:00Z --file $jar -C "$job/classes" .
if($LASTEXITCODE){throw 'Arena trace packing failed'}
$runner=Get-Content -LiteralPath "$root/scripts/Run-AtmSurvey.ps1" -Raw
$runner=Set-TraceSite $runner '$game=Get-Item -LiteralPath $GameDir' 'if(!$VerifyArena -or !$Record -or $AfterGc -or !$World -or $Round -ne 1){throw "Use a fresh world diagnostic with -Record -VerifyArena"}
$game=Get-Item -LiteralPath $GameDir'
[IO.File]::WriteAllText("$job/scripts/Run-AtmSurvey.ps1",$runner)
Copy-Item -LiteralPath "$root/build/atm/observe.jar" -Destination "$job/build/atm"
$probe="$job/build/atm/observe.jar"
$game=(Get-Item -LiteralPath $ModDev).FullName
$cp=@($probe,"$game/artifacts/neoforge-21.1.238.jar",
       (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
$src=Get-Content -LiteralPath "$root/scripts/AtmProbe.java" -Raw
$src=Set-TraceSite $src 'log("done"); hooks(); mc.stop();' 'log("done"); hooks(); log(AtmArenaQueries.check(mc.level)); counters(); mc.stop();'
[IO.File]::WriteAllText("$job/AtmProbe.java",$src)
$classes=(New-Item -ItemType Directory -Path "$job/probe").FullName
& "$JavaHome/bin/javac" -J-XX:ActiveProcessorCount=1 -proc:none --release 21 -encoding UTF-8 -cp $cp -d $classes "$job/AtmProbe.java" "$PSScriptRoot/AtmArenaQueries.java"
if($LASTEXITCODE){throw 'Arena observer compilation failed'}
& "$JavaHome/bin/jar" -J-XX:ActiveProcessorCount=1 --update --date=2025-01-01T00:00:00Z --file $probe -C $classes .
if($LASTEXITCODE){throw 'Arena observer packaging failed'}
"Reference=$((Get-FileHash -LiteralPath $target.FullName).Hash) diagnostic=$((Get-FileHash -LiteralPath $jar).Hash)" | Write-Host
$job
