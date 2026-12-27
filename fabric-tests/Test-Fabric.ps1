param(
    [ValidateSet('1.21.1', '26.1.2', '26.4.1', '26.4')]
    [string[]] $Versions = @('1.21.1', '26.1.2', '26.4.1', '26.4'),
    [string] $Java21 = $env:JAVA21_HOME,
    [string] $Java25 = $env:JAVA25_HOME,
    [switch] $Offline,
    [switch] $DataPacks,
    [switch] $Disabled
)
$ErrorActionPreference = 'Stop'
$gradle = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { "$HOME/.gradle" }
$release = '0.1.8-experimental'
$work = "$PSScriptRoot/build/$release"
$cache = "$PSScriptRoot/build/cache"
$mode = if ($DataPacks -and $Disabled) { 'packs-off' } elseif ($DataPacks) { 'packs' } elseif ($Disabled) { 'disabled' } else { 'dry' }
New-Item -ItemType Directory -Force -Path $cache | Out-Null

# Only use the locked Fabric server launch class path, never a client installation.
function Get-PinnedFile([string] $name, [string] $local, [string] $url, [string] $hash) {
    $path = "$cache/$name"
    if ($local -and (Test-Path -LiteralPath $local)) { $path = $local }
    if (-not (Test-Path -LiteralPath $path)) {
        if ($Offline) { throw "Missing offline artifact $name" }
        Invoke-WebRequest -Uri $url -OutFile $path
    }
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash -ne $hash) { throw "SHA-256 mismatch $path" }
    return (Resolve-Path -LiteralPath $path).Path
}

function Get-MavenFile([string] $coord, [string] $hash) {
    $group, $module, $version = $coord.Split(':')
    $file = "$module-$version.jar"
    $local = Get-ChildItem "$gradle/caches/modules-2/files-2.1/$group/$module/$version/*/$file" -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    $remote = "https://maven.fabricmc.net/$($group.Replace('.', '/'))/$module/$version/$file"
    return Get-PinnedFile $file $local $remote $hash
}

$deps = @(
    Get-MavenFile 'net.fabricmc:fabric-loader:0.20.1' 'D0C5A082E07410AAFF9DE7AB196AA6B4236002870F9BA3AD5C1260FCCE5110AD'
    Get-MavenFile 'org.ow2.asm:asm:9.10.1' 'ed825d10ab1399c8c0cb669e688cf0c8c82629b4c8399b58352b68e92ca10fcb'
    Get-MavenFile 'org.ow2.asm:asm-analysis:9.10.1' 'dede75a21306b65974ecd8f87114ff6970f09fb794157a4ca09ab25c888c2bfc'
    Get-MavenFile 'org.ow2.asm:asm-commons:9.10.1' '6d0abefb7cbf972ea16edb37ec14835372505063a45f976ab7ea889ed9497895'
    Get-MavenFile 'org.ow2.asm:asm-tree:9.10.1' '3dfb0d5b6a106cd40b5b250e39935fbf2f927f4477546a5369a3ac609cf0506b'
    Get-MavenFile 'org.ow2.asm:asm-util:9.10.1' '1bb99d091fba2597dc6d51193e9bbcf0d8447e7ed96bd8f0198b18152f09655c'
    Get-MavenFile 'net.fabricmc:sponge-mixin:0.17.5+mixin.0.8.7' '03f0065023bfc3045d71bfb99872451d9ad5a0800a5a0dac34ab8c7d5c134f5d'
)
$servers = @{
    '1.21.1' = @('59353fb40c36d304f2035d51e7d6e6baa98dc05c','E3BC55693E93CDA0188F2E60AEA28113FC647C5E85A15FA3D1B347349231B4BB')
    '26.1.2' = @('97ccd4c0ed3f81bbb7bfacddd1090b0c56f9bc51','CD47E7C38328F64768FD17AF8FCD8B22496B40B63D4FFEE81E71AE059FEDCB42')
    '26.4.1' = @('20079a472e74225dc17f924ae69eb7710b372f58','CA9FF6A1B27E603D4ABB3660EB00884019675471F8CFE99A4F4659D2C79FFA96')
    '26.4'   = @('61082a6d523bb729ae1e775a0c3c74bdee576c27','1B7108022D738AA558AE4834CC361F9FC0082F63B9D4962F21B191866E62465D')
}

foreach ($mc in $Versions) {
    $jdk = if ($mc -eq '1.21.1') { $Java21 } else { $Java25 }
    if (-not $jdk) { throw "Set JAVA21_HOME and JAVA25_HOME or pass -Java21 and -Java25" }
    $name = "minecraft_$($mc)_server.jar"
    $sha1, $hash = $servers[$mc]
    $server = Get-PinnedFile $name "$gradle/caches/neoformruntime/artifacts/$name" "https://piston-data.mojang.com/v1/objects/$sha1/server.jar" $hash
    $cp = $deps + $server
    if ($mc -eq '1.21.1') {
        $cp += Get-MavenFile 'net.fabricmc:intermediary:1.21.1' '6059157DFB4A536EC151697004F74F6004B7D346B289C2F89849E0E585AA36FA'
    }
    $dir = "$work/$mode-$mc"
    $classes = "$dir/probe-classes"
    New-Item -ItemType Directory -Force -Path $classes, "$dir/mods" | Out-Null
    $mod = "$PSScriptRoot/../build/libs/fastdfucodecs-$release+$mc-fabric.jar"
    $flags = @('-XX:ActiveProcessorCount=2', '-XX:TieredStopAtLevel=1', '-Xmx768m', '-Djava.awt.headless=true',
        "-Dprobe.mc=$mc", '-Dfastdfucodecs.diagnostics=true')
    if ($Disabled) { $flags += '-Dfastdfucodecs.enabled=false' }
    # The uninstrumented 26.x smoke tests have no probe. Keep stderr available to
    # the mod's stats shutdown hook even if Log4j would have closed it first.
    if ($Disabled -and -not $DataPacks -and $mc -like '26.*') { $flags += '-Dlog4j.shutdownHookEnabled=false' }
    Copy-Item -LiteralPath $mod -Destination "$dir/mods/" -Force
    Push-Location $dir
    try {
        $flags -join ' ' | Set-Content -Encoding utf8 flags.txt
        if (-not (Test-Path server.properties)) { New-Item -ItemType File -Path server.properties | Out-Null }
        if ($Disabled -and -not $DataPacks) {
            if ((Get-ChildItem mods -Filter '*.jar').Count -ne 1) { throw 'Unexpected mods in disabled test' }
            if ($mc -eq '1.21.1' -and (Test-Path "$work/dry-$mc/.fabric/remappedJars")) {
                New-Item -ItemType Directory -Force .fabric | Out-Null
                Copy-Item "$work/dry-$mc/.fabric/remappedJars" .fabric/ -Recurse -Force
            }
            & "$jdk/bin/java" @flags -cp ($cp -join [IO.Path]::PathSeparator) net.fabricmc.loader.impl.launch.knot.KnotServer --initSettings nogui 2>&1 |
                Tee-Object verify.log | Select-String 'fastdfucodecs|Initialized'
            if ($LASTEXITCODE -ne 0) { throw "Disabled mode failed for $mc" }
            & "$PSScriptRoot/Assert-Fabric.ps1" -Mc $mc -Mode $mode -Log "$dir/verify.log"
            continue
        }
        # Extract compile-time libraries from the verified server bundle.
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $bundle = [System.IO.Compression.ZipFile]::OpenRead($server)
        $compile = $deps
        try {
            foreach ($entry in $bundle.Entries) {
                if ($entry.FullName -match '^META-INF/libraries/.+/(datafixerupper|gson)-[0-9.]+\.jar$' -or
                    ($DataPacks -and $entry.FullName -match '^META-INF/(versions/.+/server|libraries/.+/(guava|brigadier|authlib|slf4j-api))-[0-9.a-z-]+\.jar$')) {
                    $lib = "$dir/$($entry.Name)"
                    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $lib, $true)
                    $compile += $lib
                }
            }
        } finally { $bundle.Dispose() }
        $probe = if ($DataPacks) { 'packs' } else { 'src' }
        if ($DataPacks -and $mc -eq '1.21.1') {
            $probe = 'packs-legacy'
            $mapped = '.fabric/remappedJars/minecraft-1.21.1-0.20.1/server-intermediary.jar'
            if (-not (Test-Path "$work/dry-1.21.1/$mapped")) {
                & $PSCommandPath -Java21 $Java21 -Versions '1.21.1' -Offline:$Offline
            }
            New-Item -ItemType Directory -Path (Split-Path "$dir/$mapped") -Force | Out-Null
            Copy-Item "$work/dry-1.21.1/$mapped" "$dir/$mapped" -Force
            $compile += "$dir/$mapped"
        }
        & "$jdk/bin/javac" -proc:none -cp ($compile -join [IO.Path]::PathSeparator) -d $classes "$PSScriptRoot/$probe/Probe.java" "$PSScriptRoot/src/AfterBootstrap.java" "$PSScriptRoot/src/ProbeChecks.java"
        if ($LASTEXITCODE -ne 0) { throw "Probe compilation failed" }
        & "$jdk/bin/jar" --create --file mods/probe.jar -C $classes . -C "$PSScriptRoot/src" fabric.mod.json -C "$PSScriptRoot/src" fastdfu-probe.mixins.json
        if ($LASTEXITCODE -ne 0) { throw "Probe packaging failed" }
        if (@(Get-ChildItem mods -Filter '*.jar').Count -ne 2) { throw "Unexpected mods in $dir" }
        if ($DataPacks) {
            New-Item -ItemType Directory -Force -Path pack-fixture | Out-Null
            $fileStream = [IO.File]::Create("$dir/pack-fixture/placed.zip")
            $archive = [IO.Compression.ZipArchive]::new($fileStream, [IO.Compression.ZipArchiveMode]::Create)
            try {
                $meta = $archive.CreateEntry('pack.mcmeta')
                $meta.LastWriteTime = [DateTimeOffset]::new(2000,1,1,0,0,0,[TimeSpan]::Zero)
                $writer = [IO.StreamWriter]::new($meta.Open())
                try {
                    if ($mc -eq '1.21.1') { $writer.Write('{"pack":{"description":"Fast DFU worldgen fixture","pack_format":48}}') }
                    else { $writer.Write('{"pack":{"description":"Fast DFU worldgen fixture","min_format":[101,1],"max_format":[129,0]}}') }
                } finally { $writer.Dispose() }
                foreach ($i in 0..383) {
                    $entry = $archive.CreateEntry("data/fastdfuprobe/worldgen/placed_feature/coal_$i.json")
                    $entry.LastWriteTime = $meta.LastWriteTime
                    $writer = [IO.StreamWriter]::new($entry.Open())
                    try {
                        $writer.Write('{"feature":"minecraft:ore_coal","placement":[{"type":"minecraft:count","count":{"type":"minecraft:clamped_normal","mean":' +
                            (5 + $i % 20) + ',"deviation":1,"min_inclusive":1,"max_inclusive":40}}]}')
                    } finally { $writer.Dispose() }
                }
            } finally { $archive.Dispose(); $fileStream.Dispose() }
        }
        & "$jdk/bin/java" @flags -cp ($cp -join [IO.Path]::PathSeparator) net.fabricmc.loader.impl.launch.knot.KnotServer --initSettings nogui 2>&1 |
            Tee-Object verify.log | Select-String 'fastdfucodecs|fabric-probe|Initialized|\[packs\]|ERROR|Exception in thread'
        if ($LASTEXITCODE -ne 0) { throw "Failed Fabric $mode $mc, inspect $dir/verify.log" }
        & "$PSScriptRoot/Assert-Fabric.ps1" -Mc $mc -Mode $mode -Log "$dir/verify.log"
    } finally { Pop-Location }
}
