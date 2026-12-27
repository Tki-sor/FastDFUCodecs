# Windows x64, PowerShell 7, JDK 21. The caller launches java @launch.args in GameDir.
# Keep all launcher profiles and account data out of the isolated single-player run.
param(
    [Parameter(Mandatory)][string]$Instance,
    [Parameter(Mandatory)][string]$GameDir,
    [Parameter(Mandatory)][string]$OutputFile,
    [ValidateRange(1024,65536)][int]$HeapMiB=10240
)
$ErrorActionPreference='Stop'
$source=Get-Item -LiteralPath $Instance
$mc=$source.Parent.Parent.FullName
$game=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($GameDir)
$output=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputFile)
foreach($dest in $game,$output) {
    if ($dest -eq $mc -or $dest.StartsWith("$mc\",[StringComparison]::OrdinalIgnoreCase)) {
        throw 'Use a separate workspace outside the Minecraft installation'
    }
    for ($dir=$dest; $dir; $dir=Split-Path -Path $dir -Parent) {
        if ((Test-Path -LiteralPath $dir) -and ((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Expected isolated output, found link at $dir"
        }
    }
}
$name=$source.Name
$profile=Get-Content -Raw -Encoding utf8 -LiteralPath "$Instance/$name.json" | ConvertFrom-Json -AsHashtable
if ($profile.javaVersion.majorVersion -ne 21 -or $profile.mainClass -ne 'cpw.mods.bootstraplauncher.BootstrapLauncher') {
    throw 'Expected a merged Minecraft 1.21.1 NeoForge version profile'
}
$libraries=Join-Path $mc libraries
$assets=Join-Path $mc assets
$natives=Join-Path $game 'benchmark-natives'
$client=Join-Path $source.FullName "$name.jar"
$index=$profile.assetIndex.id
$fml=@{}
$gameArgs=$profile.arguments.game
foreach ($key in 'neoForgeVersion','fmlVersion','mcVersion','neoFormVersion') {
    $position=[Array]::IndexOf($gameArgs,"--fml.$key")
    if ($position -lt 0 -or $gameArgs[$position+1] -notmatch '^[0-9.]+$') {throw "Unknown FML argument $key"}
    $fml[$key]=$gameArgs[$position+1]
}
if ($fml.mcVersion -ne '1.21.1' -or $gameArgs -notcontains 'forgeclient') {throw 'Unsupported launch target'}
$neo=$fml.neoForgeVersion
$mapping=$fml.mcVersion+'-'+$fml.neoFormVersion
$required=@(
    $client, "$assets/indexes/$index.json",
    "$libraries/net/neoforged/neoforge/$neo/neoforge-$neo-client.jar",
    "$libraries/net/neoforged/neoforge/$neo/neoforge-$neo-universal.jar",
    "$libraries/net/minecraft/client/$mapping/client-$mapping-extra.jar",
    "$libraries/net/minecraft/client/$mapping/client-$mapping-srg.jar"
)
$moduleIndex=[Array]::IndexOf($profile.arguments.jvm,'-p')
if ($moduleIndex -lt 0) {throw 'Missing module path'}
$modulePath=$profile.arguments.jvm[$moduleIndex+1].Replace('${library_directory}',$libraries).Replace('${classpath_separator}',';')
foreach ($file in $required+($modulePath -split ';')) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) {throw "Missing Minecraft artifact $file"}
}
[void][IO.Directory]::CreateDirectory($natives)
if ((Get-Item -LiteralPath $natives -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {throw 'Invalid natives directory'}
$classpath=[Collections.Generic.List[string]]::new()
foreach ($library in $profile.libraries) {
    $allowed=!$library.rules
    foreach ($rule in $library.rules) {
        if ($rule.os.name -and $rule.os.name -ne 'windows') {continue}
        if ($rule.os.arch -and $rule.os.arch -notin 'amd64','x86_64') {continue}
        $allowed=$rule.action -eq 'allow'
    }
    if (!$allowed -or $library.name -match ':natives-windows-(arm64|x86)$') {continue}
    $jar=Join-Path $libraries $library.downloads.artifact.path
    if ($classpath.Contains($jar)) {continue}
    if (!(Test-Path -LiteralPath $jar -PathType Leaf)) {throw "Missing library $jar"}
    $classpath.Add($jar)
    if ($library.name -like '*:natives-windows') {
        $archive=[IO.Compression.ZipFile]::OpenRead($jar)
        try {
            foreach ($entry in $archive.Entries) {
                if ($entry.FullName -notlike 'windows/x64/*.dll' -or $entry.Name -notmatch '^[a-z0-9_]+\.dll$') {continue}
                $dll=Join-Path $natives $entry.Name
                if (!(Test-Path -LiteralPath $dll)) {
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$dll)
                }
            }
        } finally { $archive.Dispose() }
    }
}
$classpath.Add($client)
# UUID.nameUUIDFromBytes("OfflinePlayer:FastDFUProbe"). No real credentials are read or saved.
$launch=@(
    "-Xmx$($HeapMiB)m", "-Djava.library.path=$natives", "-Djna.tmpdir=$natives",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$natives", "-Dio.netty.native.workdir=$natives",
    '-Dminecraft.launcher.brand=FastDFUProbe','-Dminecraft.launcher.version=1',
    '-cp',($classpath -join ';'),'-Djava.net.preferIPv6Addresses=system',
    "-DignoreList=client-extra,$name.jar","-DlibraryDirectory=$libraries",
    '-p',$modulePath,'--add-modules','ALL-MODULE-PATH',
    '--add-opens','java.base/java.util.jar=cpw.mods.securejarhandler',
    '--add-opens','java.base/java.lang.invoke=cpw.mods.securejarhandler',
    '--add-exports','java.base/sun.security.util=cpw.mods.securejarhandler',
    '--add-exports','jdk.naming.dns/com.sun.jndi.dns=java.naming',
    'cpw.mods.bootstraplauncher.BootstrapLauncher',
    '--username','FastDFUProbe','--version',$name,'--gameDir',$game,
    '--assetsDir',$assets,'--assetIndex',$index,'--uuid','ea412a108c7a38aa90d5c39ebb10fbcb',
    '--accessToken','0','--clientId','0','--xuid','0','--userType','legacy','--versionType','release',
    '--fml.neoForgeVersion',$neo,'--fml.fmlVersion',$fml.fmlVersion,
    '--fml.mcVersion',$fml.mcVersion,'--fml.neoFormVersion',$fml.neoFormVersion,
    '--launchTarget','forgeclient'
)
# Windows JDK 21 reads @files with its native code page even when file.encoding is UTF-8.
$cp=[int](Get-ItemPropertyValue -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Control\Nls\CodePage' -Name ACP)
$encoding=[Text.Encoding]::GetEncoding($cp,[Text.EncoderFallback]::ExceptionFallback,[Text.DecoderFallback]::ExceptionFallback)
$lines=foreach ($item in $launch) {
    if (!$item -or $item -match '["\r\n]') {throw 'Invalid Java argument'}
    '"'+$item.Replace('\','/')+'"'
}
[void][IO.Directory]::CreateDirectory((Split-Path $output -Parent))
[IO.File]::WriteAllBytes($output,$encoding.GetBytes(($lines -join [Environment]::NewLine)+[Environment]::NewLine))
