# 验证结果

## 0.1.10

在同一份 ATM10 模板上测试未安装、0.1.9 和 0.1.10。12 组共 72 次启动、36 次进档和重载。0.1.10 的首启、复启、进档到 JEI、完整重载分别平均用时 **90.92、85.11、108.77、117.85 秒**。与未安装相比，首启和进档各有 11 组更快。与 0.1.9 相比，首启平均慢 2.07 秒，进档和完整重载各有 6 组更快。首启累计分配比 0.1.9 少 0.72 GiB，重载后完整 GC 的堆占用比 0.1.9 略高。

未安装客户端有一次在构造游戏规则时耗尽 10 GiB 堆。0.1.10 的 12 次正式进档和重载都完成，两次记录到词缀同步解码失败。未安装和 0.1.9 也出现这类记录。见[完整说明和额外记录](atm-0.1.10.md)、[逐组秒数](evidence/0.1.10/direct/seconds.csv)、[交互图表](atm-0.1.10.html)和[实际顺序](evidence/0.1.10/direct/block-order.csv)。

[八个目标包](evidence/0.1.10/SHA256SUMS)通过[构建检查](evidence/0.1.10/build.txt)，包括 25 项启动检查。分别在 1.21.1、26.1.2、26.4 和 26.4.1 上验证了默认和禁用配置。[NeoForge 的 8 个进程](evidence/0.1.10/neo/)分别完成编解码往返和两次重载。四版开关前后的方块支撑面检查摘要都一致。[Fabric 的 16 个进程](evidence/0.1.10/fabric/)覆盖默认、禁用和分别带数据包的配置。上述多版本结果仅用于功能验证，客户端耗时来自 ATM10 的 1.21.1 NeoForge 21.1.259。

从[本地提交 654edc0](https://github.com/Tki-sor/FastDFUCodecs/commit/654edc00850936f72e0fb6ea15367a3331993503)独立检出源码，在空构建目录使用 JDK 25 离线重新构建。8 个模组 JAR 和两个可选工具的 SHA-256 全部与原件一致，见[复现记录](evidence/0.1.10/clone-verified.txt)。

## 0.1.9

在 ATM10 这 12 组完整对照中，未安装、0.1.8 和 0.1.9 首启到菜单的均值分别为 **102.82、96.07、80.29 秒**。0.1.9 相比未安装的 12 组首启都更快，配对差中位数为 9.13 秒。与 0.1.8 相比，8 组更快，配对差中位数只有 1.06 秒。慢样本放大了均值差。

0.1.9 相对未安装，进档到 JEI 平均节省 13.70 秒，完整重载平均节省 4.05 秒，重载的差异方向尚不确定。与 0.1.8 相比，重载后完整 GC 的堆占用每组都降低，平均少 271.63 MiB。首启后的同项读数接近。

第六组有两次中断，其中 0.1.9 的一次在构造游戏规则时耗尽 10 GiB 堆。该版没有登记游戏规则的并发写保护。见[完整说明和失败样本](atm-0.1.9.md)、[交互对照](atm-0.1.9.html)、[逐组秒数](evidence/0.1.9/direct/seconds.csv)和[逐次计时](evidence/0.1.9/direct/trials.csv)。

[0.1.9 的八个包](evidence/0.1.9/SHA256SUMS)通过[构建与回归检查](evidence/0.1.9/build.txt)。[NeoForge 游戏测试](evidence/0.1.9/neo/)在 1.21.1、26.1.2、26.4、26.4.1 各跑默认和关闭配置。8 个进程都完成编解码往返和两次数据重载。同一版本的方块支撑面检查次数和摘要相同。[Fabric 测试](evidence/0.1.9/fabric/)在上述四版各跑默认、禁用、数据包和禁用后带数据包四种配置。16 个进程均通过脚本检查。这里只验证相应加载器的功能，ATM10 耗时仅针对 1.21.1 NeoForge。

## 0.1.8

在同一份 497 个模组的 ATM10 副本上，完成 64 次启动、32 次进档和重载。相对未安装，0.1.8 进档到 JEI 就绪和完整重载分别平均少 18.57 和 20.13 秒，八对都更快。首启、复启分别平均少 9.47 和 2.56 秒，区间均跨过零。和 0.1.7 相比，未确认有稳定的额外提速。正式样本里 DFU 预热都早于原版初始化结束。首启累计分配减少 13.93 GiB，重载完成前的峰值工作集均值接近。见[分段分析、慢样本及两次中断记录](atm-survey.md)、[交互式对照](atm-survey.html)、[原始计时](evidence/0.1.8/direct/trials.csv)和[配对区间](evidence/0.1.8/direct/summary.csv)。

从 [GitHub 提交 ffd8bf1](https://github.com/Tki-sor/FastDFUCodecs/commit/ffd8bf1bef14577ea2e5a960e7bd3c4606f0255c) 重新检出，使用已缓存的依赖从空构建目录离线执行全部 75 项任务。八个普通模组和一个独立可选组件的 SHA-256 全部[与本地成品一致](evidence/0.1.8/clone-verified.txt)。

[八个目标包](evidence/0.1.8/SHA256SUMS)通过[构建与回归检查](evidence/0.1.8/build.txt)。[1.21.1 NeoForge 成品比较](evidence/0.1.8/jar-diff.txt)显示，除去自动生成的锚点行号变化，0.1.7 的体素、模型、颜色、JSON 和 JEI 实现保持不变。新增的调度变换与四字段解码计划分开控制。

[预热线程测试](evidence/0.1.8/bootstrap-tests.txt)使用 JDK 21 和 25 验证 NeoForge 21.1.259 客户端与 21.1.238 合并包。两包中的 `DataFixers` 字节相同。以测试接收器观察原版方法传出的集合、执行器和 Future，验证正常完成、空集合、异常与取消。每种组合的 115 个变体都在改写前被拒绝。[实际启动的观察](evidence/0.1.8/bootstrap-observation.txt)单独记录。

[NeoForge 游戏测试](evidence/0.1.8/neo/)覆盖四版，每版分别以默认和关闭配置完成初始化和两次重载。两组在各版本的方块支撑面检查次数和摘要均一致。

| Minecraft | 每个进程的检查次数 | 默认、关闭两组的结果摘要 |
| --- | ---: | --- |
| 1.21.1 | 477,090 | `ed3a5ef3c62f0858` |
| 26.1.2 | 534,492 | `7fc9e859e5b6eaa8` |
| 26.4 | 676,818 | `d7b70d7586e7a4c0` |
| 26.4.1 | 676,818 | `d7b70d7586e7a4c0` |

[Fabric 服务端测试](evidence/0.1.8/fabric/)在同四版中各运行初始化、带数据包、关闭优化初始化、关闭优化带数据包四种配置。16 个进程均通过检查。带包的八个进程各加载 384 条世界生成配置，完成两次资源重载。初次运行 1.21.1 关闭组时，日志系统先退出，缺少关闭时的计数摘要。重测时所有无探针的关闭组都禁用测试 JVM 内 Log4j 的退出钩子，仍逐项断言计数为零。该测试选项不写入模组。

### 单核调度对照

用[独立脚本](../scripts/Check-WorkerScheduling.ps1)和[固定计算任务](../scripts/Check-WorkerScheduling.java)验证调度机制。脚本仅将它新启动的 JVM 绑定到一个逻辑处理器。两个已启动线程同时过闸，其中一个执行固定的 2,400 万次循环，另一个为普通优先级，从过闸起立即停止或持续计算至第 500 毫秒。下表为每个条件 12 次的完成时间中位数，从打开闸门开始计时，单位为毫秒。

| JVM | 竞争线程 | 优先级 1 | 优先级 5 | 普通优先级更早完成 |
| --- | --- | ---: | ---: | ---: |
| [JDK 21](evidence/0.1.8/scheduler-21.csv) | 立即停止 | 61.16 | 51.75 | 7 / 12 |
| JDK 21 | 计算 500 毫秒 | 548.99 | 124.58 | 12 / 12 |
| [JDK 25](evidence/0.1.8/scheduler-25.csv) | 立即停止 | 126.73 | 115.70 | 8 / 12 |
| JDK 25 | 计算 500 毫秒 | 621.88 | 232.66 | 12 / 12 |

竞争线程持续计算时，两代 JVM 的最低优先级线程开始工作的中位时刻均在第 500 毫秒左右。操作系统和其他进程也能使用这个处理器，立即停止组同样可能受外部负载影响。该实验没有运行 Minecraft、DFU 或模组，只能说明这台机器上的调度差异。

[体素缓存冷启动、复用、损坏和并发写入](evidence/0.1.8/voxel-tests.txt)、[容量与旧文件兼容性](evidence/0.1.8/voxel-memory.txt)、[真实记录的离线回放](evidence/0.1.8/voxel-replay.txt)均通过。整合包测试方法与结果见 [ATM10 对照](atm-survey.md)。

## 0.1.7

从 [GitHub 提交 ed536d6](https://github.com/Tki-sor/FastDFUCodecs/commit/ed536d697ac40707d307a98e3cae437bec9a63c1) 检出到新目录，使用本地已缓存的依赖重新执行 Gradle 离线构建。[复建核对](evidence/0.1.7/clone-verified.txt)中八个普通模组和一个独立可选组件的 SHA-256 全部与初始构建一致。

[八个目标包](evidence/0.1.7/SHA256SUMS)通过[构建、启停、边界和 DFU 差分检查](evidence/0.1.7/build.txt)。四个游戏版本分别跑了 [NeoForge 游戏测试](evidence/0.1.7/neo/)的默认和关闭组，以及 [Fabric 服务端初始化与数据包测试](evidence/0.1.7/fabric/)的四种配置。1.21.1 NeoForge 两组的 477,090 次支撑面检查摘要一致。

[体素回放](evidence/0.1.7/voxel-replay.txt)和[容量、损坏恢复、双向兼容检查](evidence/0.1.7/voxel-memory.txt)通过。整合包不同阶段的测量范围见 [ATM10 客户端验证](atm-survey.md)。

## 0.1.6

1.21.1 NeoForge 的 [ATM10 测试](atm-loader.md)完成 24 次正式启动。每版有六次首启和六次复启。相对 0.1.5，首启平均快 9.34 秒，复启平均快 2.13 秒，分别有四对更快。组间波动较大，复启优势尤其不确定。见[交互对照](atm-loader.html)、[逐次计时](evidence/0.1.6/trials.csv)和[类加载统计](evidence/0.1.6/classes.csv)。

[工厂测试](evidence/0.1.6/factories.txt)对 39 个真实注册类的 10,499 个调用点核验原方法和分派编号，逆变换后与原始字节码经相同 ASM 读写的结果一致。257 个模拟注册点另行验证延迟求值、重复调用、空值、异常和独立对象。[模型差分](evidence/0.1.6/variants.txt)分别用两种 ASM 读入模式各检查 3,066 次调用、191,361 个键，未发现差异。

[实机模型清单](evidence/0.1.6/models.csv)中全部方块和物品注册摘要、1,548,583 个生成键的集合与 103,446 个动态覆盖键的集合相同。部分生成顺序和常驻模型数量随进程变化。Create 包覆流体管道的 64 个状态在两个版本中均观察到两种外层类型，详见[按键对照](evidence/0.1.6/inventory.txt)与[类型差异](evidence/0.1.6/override-types.csv)。没有对整包进行逐像素渲染验证。

[几何差分](evidence/0.1.6/geometry.txt)、[缓存回归](evidence/0.1.6/voxel-tests.txt)、[两份实机缓存重算](evidence/0.1.6/images.txt)、[Iris](evidence/0.1.6/iris.txt)和 [Merry Making](evidence/0.1.6/merry.txt)检查通过。[八个包](evidence/0.1.6/SHA256SUMS)通过构建、默认启动和显式关闭测试，另有[三组边界与十五组 DFU 差分](evidence/0.1.6/build.txt)。[NeoForge 1.21.1 开发游戏](evidence/0.1.6/game.txt)通过 477,090 项支撑检查、注册表、往返及两次重载。其余目标本轮未做实机验证。

## 0.1.5

1.21.1 NeoForge 的 [ATM10 启动测试](atm-post.md)完成 14 次正式进程。0.1.5 在六对复启中全部更快，到主菜单平均减少 4.67 秒，其中原版初始化后平均少用 3.55 秒。首启一对快 0.27 秒。见[交互图表](atm-post.html)、[原始记录](evidence/0.1.5/trials.csv)和[单独诊断](evidence/0.1.5/diagnostics.txt)。

[Merry Making 的 31 个生成方法](evidence/0.1.5/merry.txt)均通过变换、修改检测和回退测试。实机 116,288 条状态形状记录的摘要相同，没有新增共享形状。两种 FTB Library 设置下的 [Iris 路径检查](evidence/0.1.5/iris.txt)共覆盖 131,072 次判断。另有[两次几何差分](evidence/0.1.5/geometry.txt)、[缓存回归](evidence/0.1.5/voxel-tests.txt)与[两版 ATM10 缓存逐格重算](evidence/0.1.5/images.txt)，均无差异。

[八个发布包](evidence/0.1.5/SHA256SUMS)通过构建及独立 JVM 的默认启动和关闭检查，见[构建与差分摘要](evidence/0.1.5/build.txt)。[1.21.1 NeoForge 开发游戏](evidence/0.1.5/game.txt)验证了 477,090 项支撑检查、注册表、往返和两次重载。其他目标本轮未跑实际游戏。

## 0.1.4

新增磁盘缓存只在 Minecraft 1.21.1 NeoForge 包中启用。[ATM10 启动对照](voxel-cache.md)使用 0.1.3 与 0.1.4 各四组首次和第二次启动，合计 16 个正式进程。新版首次平均快 25.08 秒，第二次平均快 3.46 秒，但第二次仅一组更快，尚未观察到稳定的复启提速。见[交互图表](voxel-cache.html)和[原始记录](evidence/0.1.4/trials.csv)。

[四份 ATM10 缓存](evidence/0.1.4/images.txt)独立重算的位图和边界均一致。[缓存回归](evidence/0.1.4/voxel-tests.txt)覆盖跨进程复用、输入变更、关闭、文件错误及并发写入。[几何差分](evidence/0.1.4/geometry.txt)在两次 JVM 启动中各比较 16,674 项，未发现差异。

[八个发布包](evidence/0.1.4/SHA256SUMS)均通过构建、默认启动和显式关闭检查。[构建摘要](evidence/0.1.4/build.txt)包含三组边界测试与 DFU 8、9、11 各五组 10,000 样本的差分测试。[1.21.1 NeoForge 开发游戏](evidence/0.1.4/game.txt)通过 477,090 项支撑检查、注册表、往返及两次重载。开发游戏中未命中磁盘缓存，实际命中情况见 ATM10 测试。其余目标本次只复核构建与独立 JVM 测试。

## 0.1.3

八个[发布包](evidence/0.1.3/SHA256SUMS)均通过构建、默认启动和显式关闭检查。DFU 8、9、11 各有五组差分测试，每组 10,000 个样本，结果摘要一致。另有三组预算与异常边界测试。见[构建摘要](evidence/0.1.3/build.txt)。

[1.21.1 NeoForge 开发游戏](evidence/0.1.3/game.txt)加载默认配置的发布 JAR 后，主动解码前记录了 25,306 次体素并集优化、131 次四字段计划执行。477,090 个方块支撑检查、注册表、往返与两次重载均通过。其余目标本次只复核了构建及独立 JVM 检查。下方完整游戏覆盖表属于 0.1.2。

[体素合并差分](evidence/0.1.3/join/join-lithium.txt)覆盖 16,674 项，包括 ATM10 的 Lithium 合并器、空形状、未支持的操作、异常和自定义坐标列表。复现见 [Check-Join.java](../scripts/Check-Join.java)。另有[单线程合并基准](evidence/0.1.3/join/README.md)、[异步电台隔离测试](evidence/0.1.3/radio.txt)和 [ATM10 实机对照](atm10.md)。

## 0.1.2 历史验证

0.1.2-experimental 在默认启用四字段解码的基础上，新增 JSON 读取、进度条件包装器和支撑面计算三项优化。游戏内的独立启动和重载试验见[实测报告](performance.md)，热点分解见[JFR 记录](evidence/hotspots/README.md)。

## 发布物

0.1.2 八个发布 JAR 见[历史校验和](evidence/0.1.2/SHA256SUMS)。打包时发现 Gradle 的 previous-compilation-data.bin 被带入验证包，内容随编译目录变化。已将锚点输出限制在需要的 class 文件。八组启动验证包与发布包逐条目校验，唯一差别为去除该中间文件，保留的代码和资源 SHA-256 全部相同。[哈希对照](evidence/packaging.csv)分别列出两组文件。1.21.1 的配对计时直接使用发布 JAR。

在两个独立目录只复制源码、Gradle Wrapper 和构建文件，执行 `.\gradlew.bat --offline build --max-workers=1`。其中一次[全新构建](evidence/rebuild.txt)执行 70 个任务，两个目录重建的八个 JAR 对应哈希相同。默认 JUnit 任务关闭，测试由 `startup*`、`boundaries*`、`diff*` 独立 Java 进程执行。

[启动检查](../src/test/java/dev/fastdfu/test/StartupCheck.java)直接从打包文件加载插件。默认组断言没有任何 `fastdfucodecs.*` 系统属性，检查功能开关、阈值 256、诊断关闭以及各版本的 10 至 13 个注入入口。关闭组仅传入 `-Dfastdfucodecs.enabled=false`，各版入口均为空。16 项均通过。

## 游戏验证

每行对应两个独立构建目标。NeoForge 在独立的开发 GameTestServer 加载验证包，Fabric 使用官方 server.jar 和正式 KnotServer 初始化环境。默认组仅打开诊断，保留默认功能设置和阈值 256。下表统计测试探针主动访问 Codec 或注册表之前的专用解码次数。

| 版本 | NeoForge 版本 | NeoForge 主动解码前执行次数 | Fabric Loader | Fabric 数据包首次查询前执行次数 |
| --- | --- | ---: | --- | ---: |
| 1.21.1 | 21.1.238 | 131 | 0.20.1 | 131 |
| 26.1.2 | 26.1.2.71 | 131 | 0.20.1 | 131 |
| 26.4.1 | 26.4.1.0-beta | 135 | 0.20.1 | 135 |
| 26.4 | 26.4.0.31-beta | 135 | 0.20.1 | 135 |

- [NeoForge 记录与命令](../game-tests/README.md)覆盖每版 384 份注册表数据、两次服务端资源重载、JSON、NBT、注册表上下文和压缩 JSON。四版均无超预算和链接失败，结束时分别为 2,957、2,957、2,961 和 2,961 次专用执行。
- [Fabric 数据包实测](../fabric-tests/packs-evidence.txt)在正式加载器初始化后调用 WorldLoader 加载原版数据和 384 份 placed_feature。两次资源重载合计新增 11,950 至 12,332 次成功合并，四字段计划执行数没有增加。这里调用原版资源重载 API，未启动世界或执行服务器命令。
- [Fabric 独立往返探针](../fabric-tests/README.md)在 JSON、NBT、注册表上下文各执行了 512 次原版 ClampedNormalInt 解码。加上额外记录和校验后，每版汇总为 2,051 次专用解码和 2,561 次成功合并。
- [Fabric 四版关闭对照](../fabric-tests/packs-disabled-evidence.txt)和 [NeoForge 1.21.1 关闭对照](../game-tests/evidence/1.21.1-disabled.txt)均能正确处理 384 项引用和两次资源重载，优化执行次数为零。
- [1.21.1 正式 NeoForge 记录](../game-tests/evidence/1.21.1-production.txt)证实 `forgeserver` 识别 JAR 和游戏侧适配器。EULA 检查前未定义两个工厂，额外读取正式映射文件后两者均通过 6 处重定向及重复变换拒绝检查。正式服启动结果和 GameTest 实际命中分列。
- NeoForge [26.1.2](../game-tests/evidence/26.1.2-production.txt)、[26.4.1](../game-tests/evidence/26.4.1-production.txt) 和 [26.4](../game-tests/evidence/26.4-production.txt) 的正式服识别和静态映射也通过。三版都在 EULA 检查后停止，加载器报告找不到服务端线程，退出码为 1。移除待测模组的同环境对照复现了相同退出。未将这项检查标记为正式服运行通过。
- NeoForge 四份 JFR 的采样权重、GC、类加载和元空间见[逐版结果](../game-tests/README.md)。早期 [1.21.1 未优化基线](evidence/0.1.0/initial-1.21.1.csv)总分配样本权重 5,695,481,448 B，最内层四字段解码器占 27,691,336 B，约 0.49%。该数包含字段读取和后代调用，不能全部计为可消除分配。
- [三字段追踪](ap3.md)发现该解码栈权重更高，但约 56.8% 经过进度条件工厂，只有 1.43% 落在结果合并及回调内。DFU 本身已有 ap2 和 ap3 成功分支。没有足够证据将额外的三字段或派发结构纳入白名单。

## 差分与故障边界

三代 DFU 分开启动原始、仅合并、固定 Java 计划、MethodHandle 计划、仅计划五个 JVM。各代使用同一随机种子 `3741589542`，每种模式独立构造 5,000 个合法样本、5,000 个错误样本。逐行比对 10,014 条观测，包括完整错误及顺序、partial、生命周期、字段读取轨迹、压缩键、编码与往返。每版每组均得到相同摘要。

```text
31134f67692013c08af0da7a717a55aee219b84c5d30cb56a9600dae16c84fd5
```

[差分计数](evidence/differential.txt)中每种启用合并的模式均有 26,660 次成功合并、10,513 次非纯成功回退和 512 次自定义函数回退。数字含重复往返、并发和额外用例。第二字段 partial 的轨迹在读取消息前必须是 `abcdC`，消息显式求值后才是 `abcdC!`。首字段抛错的轨迹只有 `a`，构造异常按相同对象传播。独立边界测试使用阈值 2、最多一次链接，验证未知 JavaOps、冷路径、预算拒绝、已链接计划复用和空值错误。测试主动重复变换一次，要求拒绝。

```powershell
.\gradlew.bat check --max-workers=1 *> build/check.log
.\gradlew.bat diff8Plan
.\gradlew.bat boundaries8 boundaries9 boundaries11
```

每次基线写入 `build/results/<DFU>/reference.txt`。出现随机差异时按键缩减输入，输出种子、版本、样本号、最小化后的数据和读序。测试 JVM 从 `build/patched` 读取和正式 Mixin 使用同一变换器得到的类。发布 JAR 不包含这些 class。新增边界用例构建两个四字段候选，共用字段并反转顺序，在小表扩容后分别返回第一个或第二个候选，检查结果和未采用根的数量。

新增的游戏侧检查如下。

- 1.21.1、26.1.2、26.4.1 和 26.4 各验证了 477,090、534,492、676,818、676,818 组静态方块支撑结果，包括直接判断和缓存表查询，均与原版几何计算一致。[离线网格测试](evidence/support-test.txt)另含 71,680 个独立几何判断。
- [JSON 读取测试](evidence/json-check.txt)覆盖不同加载器的字节码、非 ASCII 跨缓冲区读取、仅关闭一次、资源子类旁路与重复变换拒绝。[进度条件检查](../scripts/Check-Criterion.java)验证原条件函数求值、两个原版单例和字段来源。
- 独立 DFU 11 的完整计划差分进程中，首次链接超过 100 毫秒软预算，后续两次链接被拒绝。按原解码路径完成并通过比对。四版 NeoForge 默认游戏测试没有触发该预算。

## DFU 微基准

[原始数据](evidence/micro.csv)保留每个负载的三轮预热、一轮过渡和五轮测量。每轮 100,000 次，结果写入 volatile 字段，ThreadMXBean 记录当前线程分配。[汇总](evidence/micro-summary.csv)按测量轮给出中位数和范围。每个模式独立启动一个 JVM。测试期间有其他构建任务，微基准仅供诊断。

| DFU | 原版高复用 ns/op | 默认高复用 ns/op | 原版低复用 ns/op | 默认低复用 ns/op |
| --- | ---: | ---: | ---: | ---: |
| 8.0.16 | 375.18 | 246.77 | 535.11 | 662.69 |
| 9.0.19 | 230.43 | 210.12 | 253.30 | 576.16 |
| 11.0.22 | 202.26 | 166.56 | 205.33 | 341.23 |

高复用直接传入已取得的 MapLike。低复用每八次解析重建一次 Codec，三个版本都观察到额外耗时。[工厂分配数据](evidence/factories.csv)显示完整计划创建四字段 Codec 的中位数分别为 1,688、1,720、1,712 B/次。微基准不加载游戏类，未覆盖 0.1.2 新增的游戏入口。性能结论以相应游戏测试为准。

```powershell
.\gradlew.bat benchmark benchmarkFactories
.\gradlew.bat bench8Plan -Pthreshold=64
.\gradlew.bat bench8Plan -Pthreshold=1024
```

完成上述测试并按两种加载器的 README 更新启动证据后，运行 `.\scripts\Collect-Evidence.ps1`。如果手中有带编译中间文件的初始验证包，可用 `-LauncherJars <验证包目录>` 进行内容对照。普通重建使用同一批发布包验证，无需此参数。独立设定 RunId 的三组比较脚本仍可用，merge 模式会关闭新增三项以便只测结果合并。

## 旧版本证据

[0.1.0 的五轮游戏对照](evidence/0.1.0/game.csv)使用三个模式共 15 个 JVM。[0.1.1 的一轮复测](evidence/0.1.1/game.csv)包含额外的往返测试和 JFR。两次均未证明四字段专用解码能稳定改善整场启动。0.1.2 的计时样本单独采集，未混入旧数据。

## 大型整合包验证边界

对本机 ATM10 客户端目录的 497 个顶层 JAR 进行了只读字节码扫描。[扫描记录](evidence/atm10-static.txt)显示 436 处 P4.apply 中有 29 处直接使用原生四字段组合。没有递归展开嵌套 JAR，未运行整合包脚本。候选数无法代表调用频次。NeoForge 游戏侧接入仅包含两个已审核的原版工厂，上述第三方候选均未为其开启适配。

```powershell
.\gradlew.bat scanFactories "-PmcJar=<整合包的 mods 目录>"
```

0.1.2 当时只做了静态扫描。0.1.3 开发期间新增了 [ATM10 客户端实测和诊断录制](atm10.md)。尚未测试多人客户端与独立服组合，未发布到外部平台。
