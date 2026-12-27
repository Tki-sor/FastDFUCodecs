# 1.21.1 NeoForge 启动与数据包重载热点

两次 GameTest 录制都使用 NeoForge 21.1.238、JDK 21 和附带 384 个放置特征的测试数据包。基线 `profileBase012` 只装测试夹具，`profileFinal012` 加装默认开启的 0.1.2-experimental 并记录命中计数。每次启动一个新 JVM，执行 8 次带有 `fastdfuprobe.Reload` 标记的重载。

**这组录制用于定位热点。** 两次系统负载差异很大，JFR 覆盖约 37.1 秒与 107.2 秒。启动执行样本量相差三倍以上，重载执行样本量相差近四倍。用独立的交替多轮计时评估墙钟效果，勿从这里换算提速比例。

## 主结果

下表中每格按基线 → 最终版排列。MB 按 1,000,000 字节计算。分配样本数来自 `jdk.ObjectAllocationSample`，分配权重是这些事件的 `weight` 之和。一次采样可代表多次分配，大权重样本会放大单一路径的波动。执行样本是独立的 `jdk.ExecutionSample` 计数。

| 阶段 | 栈中路径 | 执行样本 | 分配样本 | 分配权重 MB |
| --- | --- | ---: | ---: | ---: |
| 启动 | 全部 | 276 → 955 | 4,814 → 6,358 | 3,695.8 → 3,407.8 |
| 启动 | 方块状态缓存初始化 | 62 → 121 | 878 → 901 | 647.7 → 489.9 |
| 启动 | CENTER / RIGID 进入通用形状运算 | 12 → 31 | 391 → 320 | 380.5 → 169.1 |
| 启动 | 资源读取器的字符数组 | 0 → 0 | 59 → 65 | 30.4 → 24.4 |
| 启动 | 进度条件创建 xmap 时生成字符串 | 0 → 0 | 42 → 5 | 55.2 → 2.6 |
| 启动 | DFU 序列化包 | 17 → 170 | 386 → 734 | 253.5 → 356.4 |
| 8 次重载 | 全部 | 234 → 920 | 2,852 → 6,033 | 4,792.7 → 3,275.7 |
| 8 次重载 | `Blocks.rebuildCache` | 197 → 410 | 1,472 → 2,011 | 1,877.9 → 1,090.5 |
| 8 次重载 | CENTER / RIGID 进入通用形状运算 | 118 → 157 | 1,182 → 1,292 | 1,411.3 → 703.5 |
| 8 次重载 | 资源读取器的字符数组 | 0 → 0 | 273 → 343 | 566.4 → 183.0 |
| 8 次重载 | 进度条件创建 xmap 时生成字符串 | 0 → 4 | 140 → 41 | 166.6 → 21.5 |
| 8 次重载 | DFU 序列化包 | 10 → 233 | 448 → 1,102 | 996.2 → 628.5 |
| 8 次重载 | 资源枚举 | 10 → 75 | 99 → 324 | 322.5 → 174.7 |

- 每轮重载都采到了 `Blocks.rebuildCache`。它在两份录制中分别占重载执行样本的 84.2% 和 44.6%。从 `BlockBehaviour$BlockStateBase$Cache.<init>` 的字节码偏移 315 进入支撑检查，再由 `SupportType$2/$3.isSupporting` 调用 `Shapes.joinIsNotEmpty`。这两个分支的通用运算占 50.4% 和 17.1%，最终版另采到 24 个 `SupportGrid` 执行样本。缓存初始化也会出现在启动阶段，其中 `LightBlock.getShape` 关联的分配权重为 188.7 与 191.0 MB。
- 基线启动时的 171 个读取器分配样本分别来自 JSON 目录扫描 77、注册表加载 66、标签 28。重载时为 JSON 扫描 569、标签 140。最终版重载时的 1,775 个专用读取器分配样本分别来自扫描 1,407、标签 368，另有 5 个原路径分配样本来自 NeoForge 的 `DataMapLoader.readData`。这些是采样条数，实际命中数应查诊断计数器。字符数组只包含 `BufferedReader` 构造处的 `char[]`。基线重载时最大单条权重达 133.5 MB。底层 `StreamDecoder` 字节缓冲仍沿用 JDK 实现，重载分配权重 197.3 → 308.1 MB。
- `data.criterion_xmap_render` 要求同一栈出现 `Criterion.criterionCodec`、`Codec.xmap` 和内层 `toString`。基线重载中该路径的 140 个分配样本有 61 个栈被截断，归因只使用实际可见的帧。
- `DataResult` 出现在许多包裹其他解码的栈上。只看栈顶，重载的 `DataResult` 执行样本为 0 → 20，`JsonOps` 为 0 → 7。包含 `RegistryOps` 的执行样本均为零。启动时 DFU 总权重与重载时 `DataResult.Success` 对象权重都有上升，现有证据不足以断言所有 DFU 路径都受益。

## 逐轮执行样本

每格为该轮 `Blocks.rebuildCache` 执行样本数 / 该轮总执行样本数。

| 录制 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 基线 | 25/31 | 21/27 | 30/35 | 28/31 | 25/27 | 30/34 | 16/20 | 22/29 |
| 最终版 | 59/100 | 54/117 | 26/81 | 66/151 | 42/122 | 61/125 | 36/105 | 66/119 |

## 数据与复现

- [汇总对照](comparison.csv) 并列展示启动、所有重载合计和整个录制，含单条最大分配权重及截断栈数量。未采到的项目填 0。每个栈中同名归因只计一次，不同项目可重叠，不能相加。
- [逐轮明细](phases.csv) 使用 JFR 原始时间戳划分左闭右开窗口，显示时间取整到毫秒。`startup` 从 JVM 开始到首次加载 `probe.Probe`，`reload_N` 围绕 `server.reloadResources(...).join()`，计入该区间内所有线程的样本。重载前的显式引用测试、事件间隙和关服另列。`all` 覆盖整份录制。
- [历史基线](history.csv) 收录 `v011check-0-baseline` 和 `dfu8-0-baseline` 至 `dfu8-4-baseline`。这些记录缺少重载标记，`post_probe_unmarked` 包含探针测试和关服。六份完整录制的读取器分配权重范围为 458.8–714.7 MB，进度条件 xmap 渲染为 99.9–114.8 MB，仅作路径复核。
- [JSON 补丁离线校验](../json-check.txt) 覆盖正式与开发环境的真实游戏字节码，含无法应用补丁时的回退。
- [启动调用栈](startup.csv) 对上述七份基线和一份新版录制使用相同的探针类加载边界。每项在一次采样中只计一次，多个标记可以同时成立。`class_loading` 按类加载器栈帧识别，`class_initialization` 按静态初始化方法识别，`bytecode_transform` 包含 ASM、Mixin 和 ModLauncher 的变换调用。`serialization` 只计 Mojang 序列化包，存档迁移单列为 `migrations`。旧录制的栈深限制不同，截断可能漏掉外层调用。

在仓库根目录使用 JDK 25。已有本地录制时可直接执行下方 PowerShell 命令。新录制参考 [GameTest 工程](../../../game-tests/README.md)，分别使用 `-Pprofile=baseline` 和 `-Pprofile=plan`，两者都设置 `-Pmc=1.21.1 -Ptiming=true -Pflight=true -Preloads=8`，用不同的 `-Pseries` 分隔游戏目录。原始 JFR 含本机路径，未随报告分发。

```powershell
$series = 'game-tests/build/1.21.1-neoforge/series'
$base = "$series/profileBase012/server.jfr"
$final = "$series/profileFinal012/server.jfr"
$out = 'docs/evidence/hotspots'
java scripts/ProfilePhases.java --compare $base $final | Set-Content "$out/comparison.csv" -Encoding Ascii
java scripts/ProfilePhases.java $base $final | Set-Content "$out/phases.csv" -Encoding Ascii
$old = @("$series/v011check-0-baseline/server.jfr") + (0..4 | ForEach-Object { "$series/dfu8-$_-baseline/server.jfr" })
java scripts/ProfilePhases.java $old | Set-Content "$out/history.csv" -Encoding Ascii
java scripts/StartupStacks.java $base $final $old | Set-Content "$out/startup.csv" -Encoding Ascii
```

| 原始录制 | SHA-256 |
| --- | --- |
| profileBase012 | `F465DB124818BF703979E6E043F4615564A55596EB371E2ED0142609E3B906BB` |
| profileFinal012 | `8171D1D10E900E9776EF3ECA19A685A9CEF80E5C4DC70B3321D509452C8A3974` |
