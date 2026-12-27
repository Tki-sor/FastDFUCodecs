# ATM10 类加载、字节码变换与动态模型实测

[交互对照](atm-loader.html) · [24 次计时](evidence/0.1.6/trials.csv) · [逐组差值](evidence/0.1.6/pairs.csv) · [实现与兼容边界](runtime.md)

**本机测试中，0.1.6 首启到主菜单平均少用 9.34 秒，复启平均少用 2.13 秒。** 两种情况下均有 4 / 6 组更快。整包启动波动大，尤其是复启，暂时不能保证稳定提速。更一致的变化出现在动态模型阶段，ModernFix 在模型修改事件中记录给自己的时间有 11 / 12 对缩短。

## 24 次正式启动

每个条件包含 6 个独立游戏进程，单位为秒。逐组用 0.1.5 减去 0.1.6 的时间，正值表示新版更快。每个差值均以毫秒原值计算后四舍五入。中位差取六个配对差值的中位数。

| 到达主菜单 | 0.1.5 均值 | 0.1.6 均值 | 均值差 | 中位差 | 新版更快 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 首次启动 | 97.25 | 87.90 | 快 9.34 秒（9.6%） | 快 6.80 秒 | 4 / 6 |
| 第二次启动 | 93.00 | 90.87 | 快 2.13 秒（2.3%） | 快 5.25 秒 | 4 / 6 |

| 组次 | 首启旧 | 首启新 | 首启差 | 复启旧 | 复启新 | 复启差 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 102.23 | 80.52 | 快 21.71 秒 | 114.70 | 104.39 | 快 10.31 秒 |
| 2 | 77.30 | 79.50 | 慢 2.20 秒 | 78.53 | 107.51 | 慢 28.98 秒 |
| 3 | 75.74 | 72.46 | 快 3.28 秒 | 72.66 | 72.47 | 快 0.19 秒 |
| 4 | 128.03 | 100.19 | 快 27.84 秒 | 116.13 | 118.01 | 慢 1.89 秒 |
| 5 | 118.57 | 123.47 | 慢 4.90 秒 | 84.45 | 70.27 | 快 14.18 秒 |
| 6 | 81.61 | 71.29 | 快 10.32 秒 | 91.51 | 72.55 | 快 18.97 秒 |

首启的两组中位数为 91.92 秒和 80.01 秒，复启为 87.98 秒和 88.47 秒。两组中位数的差和逐组差值的中位数是两种不同的统计量。

## 启动阶段

各段均值按日志时钟计算，单位为秒。原版初始化结束后的窗口采用 ModernFix 报告启动完成作为终点，主菜单由探针另行测量。下表最下三行属于已计入的时间，不能重复相加。每个时段还包括同期其他模组的工作，详细口径见[阶段脚本](../scripts/Atm-PostStages.ps1)。

| 阶段 | 首启旧 | 首启新 | 首启差 | 复启旧 | 复启新 | 复启差 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 加载器启动到客户端目标 | 12.07 | 12.00 | 快 0.07 秒 | 10.59 | 11.48 | 慢 0.90 秒 |
| 目标启动到原版初始化开始 | 7.75 | 6.88 | 快 0.86 秒 | 7.61 | 7.64 | 慢 0.02 秒 |
| 原版初始化 | 6.51 | 5.69 | 快 0.81 秒 | 6.27 | 6.62 | 慢 0.36 秒 |
| 初始化后到游戏报告完成 | 69.57 | 62.04 | 快 7.53 秒 | 67.29 | 63.79 | 快 3.50 秒 |
| 其中模组构造到同步注册标记 | 9.48 | 8.50 | 快 0.98 秒 | 9.12 | 10.10 | 慢 0.98 秒 |
| 其中同步注册段 | 20.35 | 17.06 | 快 3.29 秒 | 19.12 | 19.35 | 慢 0.23 秒 |
| 其中初次模型烘焙完成到方块图集 | 14.11 | 12.55 | 快 1.56 秒 | 14.55 | 12.12 | 快 2.43 秒 |

ModernFix 自报的模型修改事件平均耗时，首次由 7.20 秒变为 6.22 秒，第二次由 7.80 秒变为 6.15 秒。该计时覆盖事件处理器，单个变体构造器的开销需另外测量。

## 怎么看波动

* 第四组首启相差 27.84 秒，其中从 JVM 启动到原版初始化结束附近就相差约 16 秒。第二组复启新版慢 28.98 秒，光是加载器、原版初始化之前与初始化本身三个窗口合计就慢 11.93 秒。两次都不能仅凭整包耗时判定某个补丁的成本。
* 保留全部结果作为正文均值，另做一次敏感性检查。每次拿掉一对再算其余五对的均值差，首启仍快 5.64 至 12.19 秒，复启则从慢 1.24 秒到快 8.35 秒。这是对单对样本影响的检查，无法代替置信区间。
* 首启后 12 份体素文件和各自复启后的 SHA-256 全部一致。复启均从文件载入 23,375 条记录并命中 38,906 次。没有发现某一版缺失缓存导致的偏差。两个新增功能随版本共同变化，未对单项开关做整包交叉测试。

## 类加载与字节码变换

用同一份体素缓存各录制一次独立启动，0.1.5 为 71.101 秒，0.1.6 为 68.349 秒。两次数字仅作定位参考。以下为 [JFR 记录起点到菜单的统计](evidence/0.1.6/classes.csv)，与[只统计原版初始化结束到游戏自报完成的采样](evidence/0.1.6/profile.csv)分开。另见[命中计数](evidence/0.1.6/diagnostics.txt)和[录制时的阶段时长](evidence/0.1.6/profile-stages.csv)。

| 采集项目 | 0.1.5 | 0.1.6 |
| --- | ---: | ---: |
| 类加载事件总数 | 228,980 | 218,367 |
| 其中名称含 `$$Lambda` | 130,280 | 119,816 |
| 其中 39 个目标注册类生成的 Lambda | 11,593 | 1,133 |
| 全部可读栈的执行样本数 | 5,037 | 4,904 |
| 栈含 `ClassTransformer.transform` 的样本数 | 1,146 | 1,141 |
| 栈含 ASM `ClassReader.readCode` 的样本数 | 261 | 241 |
| 栈含 Mixin `Bytecode.getOpcodeName` 的样本数 | 169 | 158 |
| 栈含 `ModelLocationBuilder.generateForBlock` 的样本数 | 138 | 98 |

**减少注册阶段生成的类。** 先核对[39 个目标类的指纹](../src/main/resources/fastdfucodecs/factory-targets.properties)，再检查当前指令。对静态初始化中符合条件的 10,499 个无捕获注册工厂，按类共享分派方法，每个注册点仍保留独立的 Supplier，调用时才执行原方法。诊断中这 10,499 个工厂都被调用。每类保留一个新的分派 Lambda，预期少生成 10,460 个，目标类的实测事件数恰好少 10,460 个（90.2%）。这项工作发生在相应模组类被加载时，跨越多个启动阶段。仅看 ModLauncher 启动到客户端目标这一段，首启和复启都没有出现一致改善。

**仍然昂贵的变换工作。** 新版全程约 23% 的执行样本带有 ModLauncher 变换栈。该栈的累计分配采样权重从 13.93 GB 变为 13.94 GB，其中 Mixin 操作码名称查询相关栈仍约 6.05 GB，ASM 读取方法代码相关栈约 2.55 GB。栈可以重叠，类加载也会嵌套并发。分配量是 JFR 按样本权重估计的累计字节量，单位采用十进制 GB。不能相加推算墙钟耗时，也不能当作常驻内存。零个样本只表示未采到。

Mixin 与 ASM 在普通游戏模组开始工作前就已由上层加载器装入。本版只改变校验过的游戏侧类，没有替换加载器、修改 Mixin 本体或把变换后的类跨启动写回。直接跳过第三方变换会依赖整合包配置、装载顺序和其他变换器行为。后续最值得单独测量的是 Mixin 查询指令名时重复创建临时对象的成本，以及在加载器层复用查询结果的收益。

## ModernFix 动态模型

针对 ModernFix NeoForge 5.27.26+mc1.21.1，同一构建器内按有序属性及取值复用变体字符串，保留原属性组合顺序、每次模型键构造、集合写入以及其他模组回调。只复用字符串，不跨资源重载保存模型。诊断到达菜单时共有 3,097,166 次变体处理，生成 512,084 次，复用 2,585,082 次（83.5%）。JFR 中包含生成方法的分配采样权重从约 433 MB 降至 178 MB。

正式启动中，模型修改事件里标为 `modernfix` 的项目在首启从 1.63 秒降到 1.22 秒（6 / 6 更快），复启从 1.74 秒降到 1.28 秒（5 / 6 更快）。该项只反映相应处理器计时，不能代表整个动态模型系统。初次烘焙结束到方块图集创建也有 11 / 12 对缩短。这个窗口同时包含其他处理器和并行任务。第五组首启中，新版从模型加载结束到初次烘焙结束用了 7.15 秒，旧版为 1.01 秒，该窗口位于模型修改事件之前，单独优化字符串无法覆盖这种等待。

### 单独重放真实方块注册表

菜单出现后，在[两个专用客户端](../scripts/AtmWrapperCheck.java)中对所在版本各跑七遍，前两遍预热，后五遍取中位数。每一遍创建新的 ModernFix 构建器，遍历 49,055 个实际注册方块，逐方块创建集合，生成并收集 1,548,583 个键。记录当前线程的 CPU 时间和分配字节，另用单调时钟记录经过时间。见[全部 14 遍原始值](evidence/0.1.6/replay.csv)。

| 每遍中位数 | 0.1.5 | 0.1.6 |
| --- | ---: | ---: |
| 实际经过时间 | 546.08 ms | 306.23 ms |
| 当前线程 CPU 时间 | 515.63 ms | 281.25 ms |
| 当前线程分配 | 235.61 MiB | 116.36 MiB |

这个循环的耗时中位数降低 43.9%，分配量中位数下降 50.6%。每版五遍都来自同一进程，线程 CPU 计时粒度也有限。重放包含集合开销，省略完整资源重载、模型烘焙和其他事件处理，不能把这两个比例用于预测整包启动速度。

## 实机一致性检查

[24 份记录](evidence/0.1.6/models.csv)均包含 49,055 个方块和 64,467 个物品，注册 ID 与实现类型汇总一致。每次重新生成的 1,548,583 个方块模型键集合完全相同，各方块生成键数与状态数相符。排序后的集合摘要一致，原始生成顺序的摘要会随进程改变。两版均出现 1,976 或 1,978 个常驻项，常驻键及类型摘要也有两种结果。

[逐键比较](evidence/0.1.6/inventory.txt)中，每次均有 103,446 个动态覆盖键，未见缺键、多键或新版独有的最外层类型。最外层类型有变化的 64 个键均属于 Create 的 `create:encased_fluid_pipe`，两版各自都观察到 `CTModel` 和 `PipeAttachmentModel` 两种最外层类型。见[按模型归类的差异](evidence/0.1.6/override-types.csv)。Create 为同一方块注册了两层处理，Registrate 的回调先经过无序集合，再按取出顺序组合。该机制可以解释顺序波动，未针对这一原因做单变量实验。

两次[独立诊断](evidence/0.1.6/wrappers.txt)均观察到管道附件在外层，64 个状态各有一层管道附件和一层连接纹理，底层均为 MultiPartBakedModel。另 103,382 个覆盖键的外层类型摘要也一致。这两次没有检查到连接纹理在外层的完整包装链。针对跨进程生成顺序波动，另在各自 JVM 中用原属性选项的笛卡尔积重新拼接每个键，逐个与当前构建器输出比较。两次各核对 1,548,583 项，顺序及内容差异均为零。检查未强制烘焙所有模型，也未在存档内逐像素比较画面。

正式启动日志中两版均存在整合包自身的报错，包括每次 204 条 Pam’s HarvestCraft 旧图标路径无效的提示。24 份日志均未检出指向 FastDFUCodecs 的警告或错误，也没有找到 `VerifyError`、`ClassFormatError` 或 `MixinTransformerError`。更多检查见[验证结果](results.md)。

## 测试条件和边界

* 在 Windows x64、Core i7-12700H、64 GiB 内存上运行真实的 ATM10 图形客户端。Minecraft 1.21.1，NeoForge 21.1.259，Java 25.0.5，启动堆 2 GiB，上限 10 GiB，窗口 960 × 540。每份副本保留整合包原有的 497 个顶层模组 JAR，另放入相同的探针和一个待测版本。见[整合包摘要](evidence/0.1.6/packs.csv)、[0.1.5 校验和](evidence/0.1.5/SHA256SUMS)与[0.1.6 校验和](evidence/0.1.6/SHA256SUMS)。
* 六组各建两个独立的游戏目录。首启保留整合包自带配置、资源包及其他模组已有的数据，开始时没有 FastDFUCodecs 体素文件。正常退出后，在各自目录中重新启动一个 JVM，核对缓存装入和磁盘命中计数。Windows 文件缓存未清空，首启不代表系统重启后的冷盘读取。两项新优化均在进程内工作，只有既有的体素缓存跨启动保存。
* 24 次计时串行执行。奇数组首启先跑旧版再跑新版，复启顺序反过来。偶数组全程对调。每个版本在每一轮中均有三次先启动。保留所有样本，系统负载、处理器频率、其他模组的工作和文件缓存仍会波动。不要把本轮的对照组换成[上一轮](atm-post.md)的历史均值。
* [探针](../scripts/AtmProbe.java)在客户端首次满足加载结束、无覆盖层、已在标题界面且没有进入世界的 tick 读取 JVM 运行时长。计时不含启动器下载、创建测试副本、退出写盘、进档和数据包重载。正式计时保持默认模组选项，关闭 JFR 和调试计数器。到达菜单至少三秒后才检查已生成的模型、注册表和缓存。菜单测量结束后额外的诊断不会计入本次启动时长。
* 另用两个客户端分别录制 JFR，再用两个独立客户端检查模型包装顺序并重放生成过程。四次诊断都排除在 24 次正式启动之外。

## 复现

在 Windows 的 PowerShell 7 中进入项目根目录，`JAVA_HOME` 指向 JDK 25，`JAVA_HOME_21` 指向 JDK 21，`ATM10_INSTANCE` 指向已能正常启动且没有安装 FastDFUCodecs 的 ATM10 实例。按[游戏测试说明](../game-tests/README.md)准备 1.21.1 NeoForge 开发文件。在 `build/libs` 中另外保留上次发布的 0.1.5 对应 JAR。脚本使用全新副本，测试前需为 12 份正式副本和 4 份诊断副本预留空间。不要同时启动多个客户端测量。

```powershell
$ErrorActionPreference = 'Stop'
.\gradlew.bat build
.\scripts\Build-AtmProbe.ps1 -JavaHome $env:JAVA_HOME_21
$base = Join-Path $env:TEMP ('atm-loader-' + [guid]::NewGuid().ToString('N'))
.\scripts\Measure-AtmLoader.ps1 -Instance $env:ATM10_INSTANCE -Root $base -JavaHome $env:JAVA_HOME -Pairs 6
.\scripts\Publish-AtmLoader.ps1 -Root $base -OutputDirectory "$base/report" -Pairs 6
$out = "$base/report/evidence/0.1.6"
& "$env:JAVA_HOME/bin/java.exe" -Xmx512m scripts/Compare-AtmModels.java $base 6 "$out/override-types.csv" |
    Set-Content -LiteralPath "$out/inventory.txt" -Encoding utf8NoBOM
```

用相同的已生成体素文件诊断两个版本。下面取首组旧版的缓存作为共同输入。用于本次录制的文件 SHA-256 为 `F30D309131AA5DBA616E6177EAEC7A5BC2EB88E8A82ED05B64AA3DE4476B63FD`。复测建议避开日志跨午夜轮换。

```powershell
$seed = "$base/1-0.1.5/config/fastdfucodecs/voxel-v1.bin"
.\scripts\Build-AtmProbe.ps1 -JavaHome $env:JAVA_HOME_21 -Wrappers
foreach ($mode in 'diag','wrap') {
    foreach ($v in 5,6) {
        $dir = "$base/$mode$v"
        .\scripts\Copy-AtmTrial.ps1 -Instance $env:ATM10_INSTANCE -Destination $dir -MenuOnly
        .\scripts\Atm-Arguments.ps1 -Instance $env:ATM10_INSTANCE -GameDir $dir -OutputFile "$dir/launch.args"
        $jar = "build/libs/fastdfucodecs-0.1.$v-experimental+1.21.1-neoforge.jar"
        $client = @{GameDir=$dir; ModJar=$jar; JavaHome=$env:JAVA_HOME; MenuOnly=$true}
        if ($mode -eq 'diag') {
            New-Item -ItemType Directory -Force "$dir/config/fastdfucodecs" | Out-Null
            Copy-Item -LiteralPath $seed -Destination "$dir/config/fastdfucodecs/voxel-v1.bin"
            .\scripts\Run-AtmClient.ps1 @client -Record -CheckMerry -CheckModels
        } else {
            .\scripts\Run-AtmClient.ps1 @client -Wrappers
        }
    }
}
.\scripts\Read-AtmPostProfile.ps1 -Root $base -JavaHome $env:JAVA_HOME -NewPatch 6 -OutputDirectory $out
& "$env:JAVA_HOME/bin/java.exe" -Xmx768m scripts/AtmClassProfile.java $base src/main/resources/fastdfucodecs/factory-targets.properties "$out/classes.csv"
.\scripts\Read-AtmReplay.ps1 -Root $base -OutputDirectory $out
```

整合包、原始日志、JFR、缓存镜像和本地路径均留在测试环境。发布包包含汇总数据、脚本及源码。
