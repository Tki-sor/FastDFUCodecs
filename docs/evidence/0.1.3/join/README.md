# Minecraft 1.21.1 几何合并单线程测试

在 JDK 21.0.12.1 上，用两个独立类加载器加载 NeoForge 21.1.238 的具名游戏类。原版组沿用原始 BitSetDiscreteVoxelShape，新版组仅应用发布 JAR 里的 JoinPatch。未启动整合包或加载第三方模组。

每批使用固定种子 23013 生成 8 组各 20 个合成箱体，按顺序调用 Shapes.joinUnoptimized 和 BooleanOp.OR，模拟多部件组合。每个模式预热 8 批，用原版 3 批的 CPU 时间校准轮长，上限 50 批。四对测量轮流交换先后次序。使用 ThreadMXBean 测量当前线程 CPU 时间和分配字节。输入生成、类加载器设置、校验均在计时区外。每轮检查最后一批的坐标、边界和全部占用位，所有轮次与两种实现的 SHA-256 相同。

[batches.csv](batches.csv) 每轮 50 批，共 7,600 次合并，新版命中 6,550 次。四轮均值如下。

| 每轮 | 原版 | 新版 | 降幅 |
| --- | ---: | ---: | ---: |
| 当前线程 CPU 时间 | 425.78 ms | 289.06 ms | 32.1% |
| 当前线程分配字节 | 148,371,986 | 16,367,904 | 89.0% |

[pilot.csv](pilot.csv) 保留最初 100 ms 目标的校准试验。Windows 线程 CPU 计时步长约 15.625 ms，因此正式试验将目标改为 300 ms。短测仍受 JIT 编译和计时粒度影响，不能直接换算成整合包启动收益。

发布 JAR SHA-256 为 `9F10728E5C7CD205455D56F92C80B3B8BF1B57FA0A93D67C7074B685FF94CB73`。

从仓库根目录运行下列 PowerShell 7 命令，JAVA_HOME 指向 JDK 21。先准备好 GameTest 的开发产物。

```powershell
$jdk=Join-Path $env:JAVA_HOME bin
$ErrorActionPreference='Stop'
$game='game-tests/build/1.21.1-neoforge/moddev'
$mod='build/libs/fastdfucodecs-0.1.3-experimental+1.21.1-neoforge.jar'
$cp=@($mod, "$game/artifacts/neoforge-21.1.238.jar", (Get-Content "$game/gameTestServerLegacyClasspath.txt" -Raw).Trim().Replace("`r","").Replace("`n",";")) -join ';'
$dir='build/atm/join-perf'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
& "$jdk/javac.exe" -J-XX:ActiveProcessorCount=2 -J-Xmx384m -proc:none -cp $cp -d build/atm/join-measure scripts/Measure-Join.java
if($LASTEXITCODE){throw 'Compile failed'}
& "$jdk/java.exe" -XX:ActiveProcessorCount=2 -Xmx384m '-Dfastdfucodecs.diagnostics=true' -cp "build/atm/join-measure;$cp" net.minecraft.world.phys.shapes.MeasureJoin 300 | Tee-Object "$dir/batches.csv"
if($LASTEXITCODE){throw 'Benchmark failed'}
(Get-FileHash -LiteralPath $mod).Hash
```
