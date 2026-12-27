# Paired synthetic JPMS startup check. Keep separate from the game timing runs.
param(
    [Parameter(Mandatory)][string]$Java21,
    [Parameter(Mandatory)][string]$Java25,
    [string]$OutputCsv='build/atm/modules.csv'
)
$ErrorActionPreference='Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    New-Item -Path 'build/atm' -ItemType Directory -Force | Out-Null
    $rows=@('pair,order,jvm,modules,directed_edges,cpu_ms,wall_ms')
    & "$Java21/bin/javac.exe" -proc:none -d build/atm scripts/ModuleResolution.java
    if($LASTEXITCODE){throw 'Module demo failed to compile'}
    foreach($n in 125,250,497) {
     foreach($pair in 1..3){
      $order=0
      $bins=if($pair%2){"$Java21/bin","$Java25/bin"}else{"$Java25/bin","$Java21/bin"}
      foreach($bin in $bins){
        $order++
        $line=& "$bin/java.exe" '-XX:ActiveProcessorCount=2' '-Xmx384m' -cp build/atm ModuleResolution $n
        if($LASTEXITCODE){throw 'Module test failed'}
        "$pair,$order,$line"
        $rows += "$pair,$order,$line"
      }
     }
    }
    $rows|Set-Content $OutputCsv -Encoding ascii
} finally { Pop-Location }
