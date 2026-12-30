# Fettle 0.1.0 配方位表的独立核对

用于 Minecraft 1.21.1 与 NeoForge 的 ATM10 客户端。在本地测试副本中记录位表的维度、创建时刻以及每次置位的线性位置和位号。文件没有方块、配方、物品名称或玩家数据，仍应只留在本机。不要分发带采集器的模组或探针。

## 准备

使用 PowerShell 7，在项目根目录执行。先构建 0.1.9 的普通 NeoForge 包、准备 1.21.1 NeoForge 游戏测试依赖并设置 JDK 路径。[客户端对照](../../docs/atm-0.1.9.md)说明如何建立冻结副本。下方 `$Instance` 指向本地整合包，`$Template` 是包含 `saves/benchmark` 的测试副本，`$Scratch` 是独立测试根目录。`$Jdk21` 和 `$Jdk25` 均为完整 JDK 的安装目录。

```powershell
$root = (Get-Location).Path
$mod = "$root/build/libs/fastdfucodecs-0.1.9-experimental+1.21.1-neoforge.jar"
& ./scripts/Build-AtmProbe.ps1 -JavaHome $Jdk21 -Survey
$job = & ./scripts/arena/Build-ArenaTrial.ps1 -Project $root -JavaHome $Jdk21 -ModJar $mod
$dir = Join-Path $Scratch "arena-$([guid]::NewGuid().ToString('N'))"
& ./scripts/Copy-AtmTrial.ps1 -Instance $Template -Destination $dir -Save benchmark
& ./scripts/Atm-Arguments.ps1 -Instance $Instance -GameDir $dir -OutputFile "$dir/launch.args"
& "$job/scripts/Run-AtmSurvey.ps1" -JavaHome $Jdk25 -GameDir $dir -Version 0.1.9 -Round 1 -World -Record -VerifyArena
```

脚本在 `build` 下复制一份模组和探针，给副本加上采集代码。每张大表额外保留一份原大小的连续表用于逐次核对。进档和重载后，探针等到计时结束并检查完客户端配方与 JEI，再发起 16 次本地合成查询。输入由测试构造，不向物品栏放入物品，不发合成请求。此轮启用额外检查、JFR 和磁盘写入，不能用于比较启动或重载时间。

## 数值回放

仅使用已正常结束的采集和**普通**模组包。输出目录必须是新目录。

```powershell
& ./scripts/arena/Measure-Arena.ps1 -GameDirectory $dir -ModJar $mod -JavaHome $Jdk21 -OutputDirectory "$dir/replay21" -Pairs 6
& ./scripts/arena/Measure-Arena.ps1 -GameDirectory $dir -ModJar $mod -JavaHome $Jdk25 -OutputDirectory "$dir/replay25" -Pairs 4
```

每种 JVM 先做单独的正确性校验。读取前后核对文件摘要、每份记录的 CRC32C、尺寸、位置、位号、表数和总写入数。连续表与按行存储的表按相同顺序置位，逐行在零输入、已有非零值和连续合并三种情况下检查每个字以及数组尾部。解析器另测 10 个损坏输入，逐行比较器另测 6 个刻意引入的错误。

CSV 中的 `dense` 代表参考实现。`paged` 沿用试验初期的列值，代表当前 JAR 的实际实现。0.1.9 使用[稀疏行与连续行](../../docs/runtime.md#fettle-配方索引)。

每对性能样本用两个新 JVM，交替先执行连续版或按行存储版。表级读数在独立预热后采集，计时不含读盘、解析、创建查询顺序和差分核对。结果中的 `allocation_B` 只统计回放线程构建大表的累计分配。CPU 时间是同一线程的读数，受操作系统计时精度影响。

* `read_cpu_ns` 对所有表依次合并每一行。
* `mixed_cpu_ns` 对每张表进行 32,768 次合并，每四次清空目标数组一次。每四次中一次均匀选行，三次从实际写入记录抽取行，使用固定种子。该分布用于考察局部性，无法代表玩家实际输入频率。
* `offline_merges` 只在第 0 组正确性校验中累计。其余各轮核对两组读取摘要。读取摘要不能代替前面的完整逐行核对。

原模组中的原料展开、配方判定和索引的其他结构均不在离线回放范围。报告游戏效果时应使用关闭采集的正式客户端对照。
