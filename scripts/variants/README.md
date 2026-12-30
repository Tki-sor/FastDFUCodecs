# 检查 ModernFix 的变体字符串预算

本试验只在[独立的 ATM10 副本](../../docs/atm-0.1.9.md)中进行。用 JDK 21 构建诊断版，在菜单可用后核对模型。采集器[记录](VariantTrace.java)每组组合的大小、字符串长度、访问顺序及计数。原始模型键和变体字符串无需写入轨迹。诊断副本写出的时间不纳入普通模组的测速。

使用 PowerShell 7。先准备普通的 1.21.1 NeoForge JAR、测试依赖及尚未启动过的模板。`$Jdk21`、`$Jdk25` 是两个 JDK 的安装目录，其他路径变量见客户端对照。

```powershell
$project = (Get-Location).Path
$jar = "$project/build/libs/fastdfucodecs-0.1.9-experimental+1.21.1-neoforge.jar"
& ./scripts/Build-AtmProbe.ps1 -JavaHome $Jdk21 -Survey
$job = & ./scripts/variants/Build-VariantTrial.ps1 -Project $project -JavaHome $Jdk21 -ModJar $jar
$dir = Join-Path $Scratch ("variants-" + [guid]::NewGuid().ToString('N'))
& ./scripts/Copy-AtmTrial.ps1 -Instance $Template -Destination $dir -MenuOnly
& ./scripts/Atm-Arguments.ps1 -Instance $Instance -GameDir $dir -OutputFile "$dir/launch.args"
& "$job/scripts/Run-AtmSurvey.ps1" -JavaHome $Jdk25 -GameDir $dir -Version 0.1.9 -Round 1 -Record -VerifyModels
$files = @(Get-ChildItem -LiteralPath $dir -Filter 'variant-*.bin' -File)
if (!$files.Count) { throw 'No variant traces' }
foreach ($file in $files) {
    & "$Jdk25/bin/java" -Xmx256m ./scripts/variants/ReplayVariants.java $file.FullName "$dir/$($file.BaseName).csv" 16
    if ($LASTEXITCODE) { throw 'Variant replay failed' }
}
```

试验 0.1.8 时使用该版本的 JAR、`-Version 0.1.8` 和新的副本。给构建脚本另传 `-VariantSource` 指向对应版本的 `ModelVariants.java`，回放命令的最后一个参数改为 `8`。它说明录制时的字符预算，以 1,048,576 个 UTF-16 代码单元为一份。

## 解读

* [回放器](ReplayVariants.java)先核对录制预算下的总调用、复用、构造计数与字符数。每份轨迹有 1,024 行参数组合，只有 `reference=true` 一行对应采集时的实际配置。其余行推算在该访问顺序下调整预算会怎样影响命中与构造次数。`reverse=true` 为反向遍历的敏感性参考。
* 若只比较字符预算，固定 `max_group=16384`、`groups=2048`、`slots=262144`、`reverse=false`。字符长度和槽位数不等于堆字节数。实际模型顺序可能变化，超出组合数或槽位上限仍需构造字符串。
* 每个构建器生成独立轨迹。菜单可用后做模型一致性检查时也会生成轨迹。相同内容的多份轨迹不能作为多个独立游戏样本。要估计启动期间的工作量，使用菜单事件后的第一条累计计数，勿把额外校验算进去。
