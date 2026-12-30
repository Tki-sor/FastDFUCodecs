# Produce a scratch diagnostic client. Never replace the formal observer, scripts or candidate.
param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$Project,
    [Parameter(Mandatory)][string]$ModJar,
    [string]$VariantSource
)
$ErrorActionPreference='Stop'
$root=(Get-Item -LiteralPath $Project).FullName
$target=Get-Item -LiteralPath $ModJar
if($target.Name -notmatch '^fastdfucodecs-0\.1\.(8|9)-experimental\+1\.21\.1-neoforge\.jar$'){throw 'Unexpected variant reference'}
$src="$root/src/main/java/dev/fastdfu/ModelVariants.java"
if ($VariantSource) { $src = (Get-Item -LiteralPath $VariantSource).FullName }
$job=(New-Item -ItemType Directory -Path "$root/build/variant-diagnostic-$([guid]::NewGuid().ToString('N'))").FullName
foreach($d in 'scripts','classes','build/libs','build/optional','build/atm'){New-Item -ItemType Directory -Path "$job/$d" | Out-Null}
$body=Get-Content -LiteralPath $src -Raw
$capacity=if($target.Name.StartsWith('fastdfucodecs-0.1.8-')){8}else{16}
if(!$body.Contains("remainingChars = $capacity * 1024 * 1024;")){throw 'Use ModelVariants.java from the release matching the input JAR'}
function Set-VariantAnchor([string]$Text,[string]$Old,[string]$New){
    if(!$Text.Contains($Old) -or $Text.IndexOf($Old) -ne $Text.LastIndexOf($Old)){throw "Non-unique anchor $Old"}
    return $Text.Replace($Old,$New)
}
$body=Set-VariantAnchor $body 'public final class ModelVariants {' 'public final class ModelVariants {
    private final VariantTrace trace=new VariantTrace();'
$body=Set-VariantAnchor $body 'String[] cached = null;' 'trace.start(product,axes); String[] cached = null;'
$body=Set-VariantAnchor $body 'Stats.MODEL_REUSE.hit();' 'trace.hit(true,cached[index].length()); Stats.MODEL_REUSE.hit();'
$body=Set-VariantAnchor $body 'Stats.MODEL_BUILD.hit();' 'trace.hit(false,variant.length()); Stats.MODEL_BUILD.hit();'
[IO.File]::WriteAllText("$job/ModelVariants.java",$body)
& "$JavaHome/bin/javac" -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1 -proc:none --release 21 -cp $target.FullName -d "$job/classes" "$PSScriptRoot/VariantTrace.java" "$job/ModelVariants.java"
if($LASTEXITCODE){throw 'Diagnostic model trace failed to compile'}
$jar="$job/build/libs/$($target.Name)"
Copy-Item -LiteralPath $target.FullName -Destination $jar
& "$JavaHome/bin/jar" -J-XX:ActiveProcessorCount=1 --update --date=2025-01-01T00:00:00Z --file $jar -C "$job/classes" .
if($LASTEXITCODE){throw 'Cannot pack model diagnostic'}
$runner=Get-Content -LiteralPath "$root/scripts/Run-AtmSurvey.ps1" -Raw
$runner=Set-VariantAnchor $runner '$game=Get-Item -LiteralPath $GameDir' 'if(!$Record -or $Round -ne 1 -or $World){throw "Fresh menu diagnostic only"}
$game=Get-Item -LiteralPath $GameDir'
[IO.File]::WriteAllText("$job/scripts/Run-AtmSurvey.ps1",$runner)
Copy-Item -LiteralPath "$root/scripts/Read-AtmPrefixes.ps1" -Destination "$job/scripts"
Copy-Item -LiteralPath "$root/build/atm/observe.jar" -Destination "$job/build/atm"
$optional="$root/build/optional/fastdfu-prefixes-0.1.9-experimental.jar"
if(Test-Path -LiteralPath $optional){Copy-Item -LiteralPath $optional -Destination "$job/build/optional"}
"Reference=$((Get-FileHash -LiteralPath $target.FullName).Hash) diagnostic=$((Get-FileHash -LiteralPath $jar).Hash)" | Write-Host
$job
