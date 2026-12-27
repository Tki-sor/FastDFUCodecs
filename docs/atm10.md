# ATM10 客户端实测 · Fast DFU Codecs 0.1.3

[交互图表](atm10.html) · [逐次计时与变换入口](evidence/0.1.3/trials.csv) · [整合包文件校验](evidence/0.1.3/packs.csv) · [发布 JAR 校验](evidence/0.1.3/SHA256SUMS)

**这台电脑的四对测试中，启动到主菜单平均少了 24.80 秒（16.3%）。** 差距主要来自原版初始化结束后的阶段。各轮后台负载不恒定，第一对新版还多花了 0.72 秒。进档及重载各只测成一对，服务端重载差距仅为 0.16 秒。

## 四对独立启动

四对中新版有 3 对更快。未安装的平均时间为 152.38 秒，新版为 127.58 秒，平均快 24.80 秒。按各组中位数分别是 160.91 秒和 128.70 秒。先对每一对求差再取中位数，新版快 25.25 秒。

| 启动对 | 先启动 | 未安装 | 0.1.3 默认启用 | 新版变化 |
| --- | --- | ---: | ---: | ---: |
| 1 | 未安装 | 114.63 s | 115.35 s | 慢 0.72 s |
| 2 | 新版 | 159.58 s | 110.16 s | 快 49.42 s |
| 3 | 未安装 | 173.09 s | 142.77 s | 快 30.31 s |
| 4 | 新版 | 162.24 s | 142.05 s | 快 20.19 s |

| 启动阶段 | 未安装均值 | 新版均值 | 未安装中位数 | 新版中位数 |
| --- | ---: | ---: | ---: | ---: |
| 启动到主菜单 | 152.38 s | 127.58 s | 160.91 s | 128.70 s |
| 加载器首行到启动客户端目标 | 20.59 s | 22.46 s | 22.83 s | 21.44 s |
| 目标启动到原版初始化开始 | 12.24 s | 10.35 s | 13.29 s | 10.28 s |
| 原版初始化日志窗口 | 8.82 s | 7.77 s | 8.83 s | 7.43 s |
| 之后到游戏报告加载结束 | 108.15 s | 83.29 s | 112.60 s | 81.29 s |

第一对同时完成进档和重载，后三对在记录主菜单后退出。基于第一对观察到的较大环境波动，追加了两对。不同轮次有其他大型 Java 进程活动。日志的首尾与探针端点略有差异，分段不能相加还原总时间。加载器早期就有数秒波动，那时本模组尚未执行。四对不足以建立稳定的整包加速结论。

原版初始化结束到游戏报告加载完成这段，平均从 108.15 秒降到 83.29 秒。这个窗口同时包含模组初始化、注册、模型、贴图等工作。不能把整段 24.86 秒的差值都算作体素合并或某个补丁的收益。

## 进档及数据包重载

| 从当前操作开始计时 | 未安装 | 0.1.3 | 新版变化 |
| --- | ---: | ---: | ---: |
| 打开存档到首次检测到世界、玩家和集成服 | 63.52 s | 65.57 s | 慢 2.05 s |
| 打开存档到玩家、画面和 JEI 可用 | 195.90 s | 193.99 s | 快 1.91 s |
| 服务端刷新数据包列表到服务端完成 | 89.73 s | 89.58 s | 快 0.16 s |
| 服务端刷新数据包列表到客户端再次可用 | 201.10 s | 191.75 s | 快 9.35 s |
| 客户端发出请求到再次可用，含排队 | 201.14 s | 191.77 s | 快 9.37 s |

时间差基于未取整的数据计算。游戏阶段各自从同一个起点量到不同终点，不能相加。进档与重载各只有一对有效实测，表里只报告这一对的观测差。JEI 的初始化和重新初始化日志均在客户端探针记录可用之前结束。服务端结束重载后，客户端还要同步配方、重建 JEI 和其他界面。  

| 子阶段 | 未安装进档 | 新版进档 | 未安装重载 | 新版重载 |
| --- | ---: | ---: | ---: | ---: |
| KubeJS 查找配方 | 5.95 s | 6.38 s | 12.77 s | 11.07 s |
| KubeJS 发布配方事件 | 7.75 s | 7.79 s | 13.26 s | 9.11 s |
| Ars Unification 处理配方 | 6.05 s | 3.54 s | 17.78 s | 17.95 s |
| JEI 初始化总计 | 90.10 s | 91.66 s | 106.18 s | 98.39 s |
| 其中注册配方 | 31.00 s | 32.21 s | 39.98 s | 37.28 s |
| 其中构建物品过滤器 | 29.34 s | 29.93 s | 27.83 s | 28.55 s |

新版进档时 JEI 占约 47%，重载时占约 51%。服务端完成后到客户端就绪的等待从 111.36 秒降至 102.17 秒，其中 JEI 重新初始化少花 7.79 秒。进档时 JEI 反而多花 1.56 秒。新版没有跳过 JEI 初始化，也没有缓存配方结果。考虑到下面的工作量差异，无法将 JEI 的变化归因于 Fast DFU。优先排查 JEI 的配方注册和物品过滤器，能覆盖很大一部分玩家仍在等待的时间。


### 数据完整性和不确定性

- 初次加载和重载均有 2,629 个服务端进度。未安装组 RecipeManager 两次均加载 96,149 条配方，新版两次均为 95,186 条。计入动态注册后的最终配方表分别为 97,908 和 96,945 条。每轮进档、重载后服务端及重载后客户端三处计数相同。
- [Sawmill 生成的配方 ID](evidence/0.1.3/sawmill.csv)共有 17,485 条相同。未安装组独有 1,644 条，新版组独有 682 条。两边生成量相差 962 条。未安装的预试生成了 17,615 条，第二次未安装时则生成了 19,129 条，可见同组内也会变化。
- [逐阶段配方计数](evidence/0.1.3/recipe-counts.csv)显示，余下 1 条净差在 Almost Unified 初次处理前就存在。两组输入分别为 86,971 和 86,970 条，之后 KubeJS 分别发现 75,151 和 75,150 条，均跳过 10,999 条。重载后服务端使用本轮 Sawmill 缓存。正式计时没有导出每条配方，无法从数量断言配方集合或内容相同。

在预试中，未安装 Fast DFU 的客户端曾在进入可用状态 5 秒后重载。Curios 9.5.1 在 `SPacketSyncCurios` 中抛出 `ConcurrentModificationException`，[该轮](evidence/0.1.3/excluded.txt)没有完成重载，未加入任何正式均值。之后统一改为 20 秒再触发，同一探针两组均完成。未改动 Curios，也无法由一次成功判定这个异常已解决。

### 单独核对配方 ID

另启动两份[原有 JAR 哈希相同的副本](evidence/0.1.3/inventory-packs.csv)，开启诊断。在 [ServerStartedEvent 回调](../scripts/AtmInventory.java)里分别记录资源文件 ID 和当时的配方表。其他监听器还可能在这之后注册动态配方。探针在这里结束核验，不等到 JEI 就绪。这组数据仅用于检查差异，没有加入计时。

- 这次未安装组在 Almost Unified 初始输入中也出现了 86,970 条，和正式计时的新版相同。本次新版为 86,969 条。跨进程存在波动。
- [逐项核对](evidence/0.1.3/inventory.csv)剔除各自 Sawmill ZIP 中的 ID 后，资源文件共有 87,273 个相同 ID。未安装组独有 `create/cut_ochrum` 和 `minecraft/blackstone_wall` 两条砂纸抛光配方，新版独有 `minecraft/granite` 一条。三者的资源包来源都是 `create_dragons_plus:runtime`。这解释了该组资源数量的 1 条净差。
- 对同一核验组的已解析配方表，排除各自 Sawmill 生成项后，有 77,190 个 ID 相同，未安装独有 4 个，新版独有 3 个。除了上述三项，还各有两个 `modern_industrialization:kjs/` ID 不同，见[差异清单](evidence/0.1.3/inventory-diff.csv)。未比对完整配方内容，尚不能确认生成差异的具体原因，也不能据此还原正式计时两轮的全部配方。

## 在 ATM10 里实际启用的功能

旧版检测到 `RecordCodecBuilder` 的 Mixin 目标重叠后把多组优化一起关闭。0.1.2 诊断轮的各项优化计数都是 0。新版将冲突检查分开，已有 DFU 修改时不会干预四字段解码与进度条件，仍为其他独立入口做指令检查。对 `CubeVoxelShape` 和 `SliceShape` 的访问器因重叠而未安装。

四个计时用的新版进程都在计时结束后确认存在八个辅助方法，覆盖体素并集、Resource 读取、三个 JSON 使用点、两个支撑面入口及电台加载。四个未安装进程均为零。辅助方法的存在只说明成功变换。另用[独立核验探针](../scripts/AtmInventory.java)打开诊断，取得[实际命中记录](evidence/0.1.3/hooks.txt)。

| 0.1.3 累计执行次数 | 主菜单 | 集成服启动事件 |
| --- | ---: | ---: |
| 体素并集优化 | 2,549,797 | 2,553,970 |
| 小缓冲 JSON 读取 | 5,101 | 319,906 |
| 支撑面快速判断 | 0 | 249,096 |
| 支撑面回退 | 216 | 205,248 |
| 四字段计划执行 | 0 | 0 |

到主菜单时，体素并集优化实际执行了 2,549,797 次，支撑面入口的 216 次检查均走回退路径。Ad Astra 首次电台请求在后台完成，用时约 3.89 秒。后台执行的时间可能与其他工作重叠，不能视为节省了同等时长。所有计数来自单独运行，正式计时关闭诊断。

## 启动时间花在哪里

另外用 Java 21.0.12.1、0.1.2 和 JFR 对整包录制了一次。这个进程到达菜单用了 428.16 秒。JVM、采样和机器负载都与正式计时不同，所以这个数没有参加对照。完整记录见[启动采样说明](evidence/0.1.3/startup/README.md)和[分组表](evidence/0.1.3/startup/markers.csv)。

| 调用栈中出现的工作 | 13,011 个 Java 执行样本中的占比 | 能采取的措施 |
| --- | ---: | --- |
| 字节码变换、ASM、Mixin | 22.2% | 在已知冲突时跳过本插件多余的读取与变换，核对后只保留独立入口 |
| 类加载器 | 21.9% | 减少首次链接的额外类，保留加载器本身的语义 |
| 模块层构建 | 18.5% | 在本模组运行之前，单独核验 Java 版本影响 |
| 类静态初始化 | 15.0% | 针对方块初始化时的几何并集及首次远程读取 |
| 模型处理 | 14.9% | 保留原渲染和资源重载流程 |
| 体素并集所在的 join 方法 | 11.4% | 减少三层回调和重复的坐标映射，连续置位 |
| Mojang 序列化包 | 4.9% | 确认 DFU 冲突时仍允许独立的 JSON 读取优化 |

同一条调用栈经常同时涉及类加载、变换和静态初始化。各行会重叠，采样比例不能直接换算成启动秒数。229,717 条类加载事件中，130,513 条名称含 `$$Lambda`，其中也有嵌套与并发。Mixin 的 `Bytecode.getOpcodeName` 仅这一项就出现在 360 个执行样本中，按 JFR 分配权重估算约 7.05 GB。这里涉及启动时已经加载的 Mixin 类。发布包没有替换 Mixin、使用 Java agent 或要求改启动器。

[按线程组进一步划分](evidence/0.1.3/thread_slices.csv)后，4,112 个模组加载线程样本中有 1,434 个包含体素合并，约 34.9%。相同线程组有 1,337 个样本执行类静态初始化，1,241 个涉及类加载，1,045 个涉及变换。资源工作线程中则有 1,730 / 2,652 个样本经过模型处理，约 65.2%。这些分布解释了为什么本次首先处理体素并集和插件初始化，后续仍需关注模型处理。

**能在模组里直接减少的开销**集中在 `BitSetDiscreteVoxelShape.join`。追溯到的两个主要调用点是 `MMHShapes.combineShapes` 和 Mekanism 的 `VoxelShapeUtils.batchCombine`，分别有 724 和 534 个样本。新版只处理通过方法指纹和输入检查的 OR，其他运算仍走游戏原流程。在[独立测试](evidence/0.1.3/join/README.md)中，每轮 7,600 次合并，四轮平均线程 CPU 用时减少 32.1%，分配减少 89.0%。[16,674 项差分](evidence/0.1.3/join/join-lithium.txt)结果相同。这些是函数级数据。

**插件初始化**另外用 [36 个独立 JVM](evidence/0.1.3/startup-cost-final.csv)比较了 0.1.2 和 0.1.3。每种场景各六对，交替启动顺序，取中位数。

| 场景 | 0.1.2 | 0.1.3 | 额外加载类数 |
| --- | ---: | ---: | ---: |
| 首次绑定解码计划 | 17.43 ms | 1.46 ms | 26 → 2 |
| 模拟存在 DFU 冲突 | 172.87 ms | 72.45 ms | 263 → 181 |
| 无冲突，加载所有适用入口 | 184.36 ms | 198.56 ms | 265 → 262 |

无冲突组耗时增加约 14 毫秒，新版也多处理一个入口。测量时系统有其他负载。这些数据只用于评估插件自身的开销，完整命令见 [Compare-Costs.ps1](../scripts/Compare-Costs.ps1)。

**Ad Astra** 的首次电台目录请求曾让模组加载线程等了 3.876 秒。新版仅对已核验的 Ad Astra 1.16.26 和 Resourceful Lib 3.0.12 组合，将默认的首次远程请求放到后台。读取列表或再次加载前会等待完成。未捕获异常会先记录类型，在下一次读取或重载时抛出。可用 `-Dfastdfucodecs.stations=false` 恢复同步行为。见[实现边界](runtime.md)和[隔离回归](evidence/0.1.3/radio.txt)。

### 类加载前的 Java 模块解析

在 Java 21 的单独录制里，`ModuleLayerHandler.buildLayer` 样本落在启动后 20.3 至 78.7 秒之间，第一次采到本插件已经是 82.5 秒。仅 `Resolver.makeGraph` 就有 2,271 个执行样本。这个阶段由加载器和 JDK 负责，普通 Mixin 插件无法追回之前的时间。

用 [ModuleResolution.java](../scripts/ModuleResolution.java) 在内存里构造可相互读取的自动模块，分别在本机的 JDK 21 和 JDK 25 执行 `resolveAndBind`。每种规模三个独立 JVM 对，逐组检查模块数量和有向边数。[原始数据](evidence/0.1.3/modules.csv)由 [Compare-Modules.ps1](../scripts/Compare-Modules.ps1) 生成。

| 合成自动模块数 | 层内有向边 | JDK 21 线程 CPU 中位数 | JDK 25 线程 CPU 中位数 |
| ---: | ---: | ---: | ---: |
| 125 | 15,500 | 343.75 ms | 93.75 ms |
| 250 | 62,250 | 1,593.75 ms | 125.00 ms |
| 497 | 246,512 | 6,531.25 ms | 265.63 ms |

这里的 497 只用于模拟规模。ATM10 中的顶层 JAR、内嵌 JAR 和实际模块之间没有一一对应关系。合成测试说明 JDK 选择会影响大规模模块解析，不能用这个数字估计换 Java 能省多少启动时间。本次正式对照两边都使用同一 JDK 25，没有改动用户的 Java 设置。

## 进档和重载的采样

在同一次 Java 21、0.1.2 诊断中，[完整 JFR 分段](evidence/0.1.3/phases.csv)与[栈分类](evidence/0.1.3/markers.csv)显示，从原版形状优化可获得的直接收益主要在启动。进档期间仅 13 个执行样本含体素 join，重载期间仅 2 个。下表在每个阶段单独计算占比。

| 在栈中出现的工作 | 进档（26,191 样本） | 重载请求到服务端完成（15,895） | 随后同步到客户端可用（14,719） |
| --- | ---: | ---: | ---: |
| 原版地形生成相关类 | 45.4% | 36.9% | 18.8% |
| JEI | 23.8% | 0.0% | 36.4% |
| 原版合成与配方相关类 | 12.0% | 28.8% | 6.1% |
| KubeJS 等 dev.latvian.mods 类 | 5.4% | 7.3% | 3.7% |
| Mojang 序列化 | 1.6% | 2.9% | 0.6% |

更直接的证据来自[按线程划分的采样](evidence/0.1.3/thread_slices.csv)。客户端线程在这份 JFR 的名称为 `main`。从世界出现到可操作，它的 7,960 个样本中有 7,776 个经过 `Minecraft.run`。下表只统计指定线程上的 Java 执行样本，每个标签可重叠。

| 窗口及线程 | 经过的代码 | 样本数 | 占该线程执行样本 |
| --- | --- | ---: | ---: |
| 世界出现到可操作，客户端主线程 | JEI | 6,226 / 7,960 | 78.2% |
| 重载请求到服务端完成，服务端线程 | 原版合成与配方包 | 4,494 / 5,988 | 75.1% |
| 同一窗口，服务端线程 | Mojang 序列化 | 300 / 5,988 | 5.0% |
| 服务端完成到客户端可用，客户端主线程 | JEI | 5,350 / 5,533 | 96.7% |
| 同一同步窗口，客户端主线程 | Mojang 序列化 | 6 / 5,533 | 0.1% |

上方的全局采样覆盖所有线程，包括同时进行的地形生成。地形生成出现在调用栈上，不表示重载逻辑要求重新生成地形。JEI 在客户端同步窗口内的分配权重约 40.37 GB，服务端重载窗口内配方相关类约 34.90 GB。分配权重是累计分配量的估计，不能用来估算常驻堆大小。服务端的配方处理、客户端的 JEI 和后台地形生成值得各自分析，单独缩短 DFU 解码无法消除这些等待。

完整诊断记录的 SHA-256 为 `1A8CB6E32578621EA7F8B1ED0793F9885C165FC4ECBF016593B55269A20EAEF4`。[诊断计时](evidence/0.1.3/profile.csv)按服务端开始重载计时，[采样区间](evidence/0.1.3/phases.csv)从请求发出开始，多约 2.29 秒。两类统计未混入 Java 25 的正式组。

## 测试方法

本机为 Windows x64，Core i7-12700H，20 个逻辑处理器及 64 GiB 内存。测试使用指定目录中的 All the Mods 10 1.21.1、NeoForge 21.1.259 和 FML 4.0.45，保留 497 个原有顶层模组 JAR、原配置、KubeJS 脚本和默认数据包。每轮把同一存档复制到独立目录，使用相同离线测试身份打开副本。模组原有联网行为保留，没有使用启动器账号，没有写入源存档、源配置或原模组目录。窗口为 960 × 540，保留 12 区块视距和模拟距离，副本关闭失焦暂停、全屏和游戏声音。JVM 初始堆 2 GiB、最大堆 10 GiB。每轮退出后才启动本轮对照的下一个进程。系统文件缓存未清空。

正式组使用同一份 Oracle JDK 25.0.5.0.3。CSV 的 java 字段取自 Windows 可执行文件的 ProductVersion，显示为 25.0.5.0。原实例历史上用过 Java 25。未安装组只额外加入计时探针，0.1.3 组还安装默认配置的发布 JAR。两组均关闭本项目的 JFR 和诊断，未传入任何 fastdfucodecs 系统属性。启动测量包含 Java 进程、模组发现、实际客户端类加载、模型与资源准备。未包含启动器进程、下载、复制目录和进入菜单后的 3 秒等待。

- **到主菜单**使用游戏 JVM uptime。探针在客户端 tick 后检测 `isGameLoadFinished()`、标题页已显示且无覆盖层。各段辅助时间取自毫秒级游戏日志，不能把整个日志窗口都视为其结束时那项工作的耗时。
- **进档**从调用原版 `WorldOpenFlows.openWorld` 打开存档开始。首次见到玩家、客户端世界和集成服记为“世界出现”。玩家开始 tick、接收了配方，画面没有加载屏幕和覆盖层且 JEI 运行时可用时记为“进档可用”。不保证所有后台任务或远处区块均已完成。
- **重载**在进档可用 20 秒后提交到集成服。用纳秒计时器从刷新数据包列表开始，调用 `server.reloadResources` 加载当前所选数据包，记录 future 完成时间。客户端再收到配方事件、无覆盖界面且 JEI 重新可用时记录端到端时间。另列从客户端发起请求到完成的 JVM uptime 差值，包括入队、探针记录和毫秒级的取整误差。服务端到达终点不代表玩家已能操作。这是单机集成服的数据包重载 API，不包含聊天框输入、命令权限处理和 F3+T 客户端资源重载。
- **JEI** 使用游戏同一日志内的 `Starting JEI...` 和 `Starting JEI took` 两个时间点，是相应阶段的子区间。配方加载日志与最终运行时配方表分别计数，后者还包含动态注册项。Sawmill 会在新目录内重新生成部分配方。各轮保留观察到的数量，未固定这些生成结果。KubeJS、Ars Unification 和 JEI 子项使用各自日志报告的时长，保留原有计时粒度。

## 怎样复测

在项目根目录使用 PowerShell 7。先按 [NeoForge 工程](../game-tests/README.md) 准备 1.21.1 的开发类路径。测试需要已安装的完整客户端、图形环境、JDK 21 和 JDK 25。每次使用新文件夹，多个存档时在 Copy-AtmTrial.ps1 上加 `-Save` 指定一个存档文件夹名。实例目录只作为读取源。用户安装模组时无需测试脚本或参数。

```powershell
$ErrorActionPreference = 'Stop'
# ATM10_INSTANCE 指向版本目录，JAVA_HOME 指向 JDK 25，JAVA_HOME_21 指向 JDK 21
.\gradlew.bat build
.\scripts\Build-AtmProbe.ps1 -JavaHome $env:JAVA_HOME_21
$base = Join-Path $env:TEMP ("fastdfu-" + [guid]::NewGuid().ToString("N"))
$jar = (Get-Item 'build/libs/fastdfucodecs-0.1.3-experimental+1.21.1-neoforge.jar').FullName
$series = @()
foreach ($trial in 'original2','fast1','fastMenu2','originalMenu2','originalMenu3','fastMenu3','fastMenu4','originalMenu4') {
    $game = Join-Path $base $trial
    .\scripts\Copy-AtmTrial.ps1 -Instance $env:ATM10_INSTANCE -Destination $game
    .\scripts\Atm-Arguments.ps1 -Instance $env:ATM10_INSTANCE -GameDir $game -OutputFile "$game/launch.args"
    $opt = @{ JavaHome=$env:JAVA_HOME; GameDir=$game; MenuOnly=$trial.Contains('Menu') }
    if ($trial.StartsWith('fast')) { $opt.ModJar = $jar }
    .\scripts\Run-AtmClient.ps1 @opt
    $series += $game
}
.\scripts\Check-AtmPack.ps1 -GameDir $series -Csv "$base/packs.csv"
.\scripts\Publish-Atm.ps1 -GameDir $series -OutputDirectory "$base/report"
```

[客户端探针](../scripts/AtmProbe.java)单独编译。若要采集新 JFR，另外准备新副本，使用 [Run-AtmClient.ps1](../scripts/Run-AtmClient.ps1) 的 `-Record` 选项。使用 [AtmProfile.java](../scripts/AtmProfile.java) 分析。原始启动日志、游戏副本和 JFR 可能包含本机信息，交付包只保留汇总及去除本机路径的错误节选。脚本会保留每个新建的测试目录，避免误删已有数据。

以下为单独的配方核验，不并入正式计时。在上面的 PowerShell 会话中继续执行。

```powershell
$before = Join-Path $base 'originalKeys'
$after = Join-Path $base 'fastKeys'
foreach ($folder in $before,$after) {
    .\scripts\Copy-AtmTrial.ps1 -Instance $env:ATM10_INSTANCE -Destination $folder
    .\scripts\Atm-Arguments.ps1 -Instance $env:ATM10_INSTANCE -GameDir $folder -OutputFile "$folder/launch.args"
}
.\scripts\Build-AtmProbe.ps1 -JavaHome $env:JAVA_HOME_21 -Inventory
.\scripts\Run-AtmClient.ps1 -JavaHome $env:JAVA_HOME -GameDir $before -Inventory
.\scripts\Run-AtmClient.ps1 -JavaHome $env:JAVA_HOME -GameDir $after -ModJar $jar -Inventory
.\scripts\Compare-AtmInventory.ps1 -Baseline $before -Candidate $after -Csv "$base/inventory.csv"
.\scripts\Compare-AtmInventory.ps1 -Baseline $series[0] -Candidate $series[1] -SawmillOnly -Csv "$base/sawmill.csv"
```
