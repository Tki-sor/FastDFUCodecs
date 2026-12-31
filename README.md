# Fast DFU Codecs

Minecraft Java 版实验模组，ID 为 `fastdfucodecs`。优化游戏初始化中的形状合并、数据包读取、进度条件编解码器的构建、方块支撑面计算和部分四字段 RecordCodecBuilder 解码。客户端和服务端可单独安装。编码、数据检查和存档迁移仍由游戏处理。

**安装即启用，无需 JVM 参数。** 将与游戏版本和加载器匹配的一个 JAR 放入 `mods`，替换旧版并重启。排查兼容问题时可用 `-Dfastdfucodecs.enabled=false` 暂时关闭，或用 `-Dfastdfucodecs.diagnostics=true` 查看命中统计。

**0.1.10 的新增优化针对已核验的 1.21.1 NeoForge 组合。** 该版合并 Ad Astra 和 Handcrafted 注册工厂的分派，减少列举资源时的路径拼接，以及恢复空物品组件时的临时分配。支持的暮色森林组合还会对游戏规则表的登记加写保护。[ATM10 报告](docs/atm-0.1.10.md)列出未安装、0.1.9 和 0.1.10 使用同一存档副本测试的结果。可查看[逐组用时（秒）](docs/evidence/0.1.10/direct/seconds.csv)和[交互图表](docs/atm-0.1.10.html)。

> **ATM10 兼容提示**　未安装本模组和安装 0.1.9 时各有一次在构造游戏规则时耗尽 10 GiB 堆。0.1.10 只同步特定入口的写入，无法保证消除所有并发故障。建议先备份存档，在独立副本验证。0.1.10 的 12 次正式进档都成功，其中两次记录到词缀同步解码失败。详见[故障和保护范围](docs/atm-0.1.10.md#打开世界时的规则表异常)与[同步检查](docs/atm-0.1.10.md#动态注册表同步)。

**0.1.9 主要针对 1.21.1 NeoForge 的首次启动、进档和数据包重载。** 方块形状合并可以按连续区间写入，永恒星光的两处注册表可复用工厂分派，ModernFix 可以复用更多变体字符串。进档和重载时，Fettle 的大配方索引按需分配。物品栏读取、菜单同步、组件写入、标签查询和 JEI 分类配置也减少了临时对象。各项都有独立的[兼容条件](docs/runtime.md)。

[12 组 ATM10 同批实测](docs/atm-0.1.9.md)记录了未安装、0.1.8 和 0.1.9 的首启、复启、进档和重载。可直接查看[逐组用时（秒）](docs/evidence/0.1.9/direct/seconds.csv)和[交互对照](docs/atm-0.1.9.html)。

**从 0.1.9 升级不必清空体素缓存。** 0.1.9 和 0.1.10 都使用 `config/fastdfucodecs/voxel-v2.bin`。从 0.1.8 或更早的版本升级会重建一次缓存。已有的 `voxel-v1.bin` 会保留，供降级使用。无需手动转换或清空实例。

0.1.8 调整了 1.21.1 NeoForge 启动时的 DFU 预热。游戏会等待一条最低优先级的后台线程完成数据修复器预热。该版把线程调到普通优先级，减少它在 CPU 繁忙时长期得不到调度的风险。预热提早完成时，主线程通常已无需等待。 [八组 ATM10 实测](docs/atm-survey.md)中，0.1.8 相对未安装平均缩短了 18.57 秒进档和 20.13 秒客户端重载，两项都以 JEI 就绪为终点。与 0.1.7 的差异仍不确定。另见[逐组对照](docs/atm-survey.html)。

0.1.7 主要面向 1.21.1 NeoForge 大型整合包。减少体素缓存和 ModernFix 模型键集合占用，在 Sodium 生成纹理缩小层时复用颜色运算，降低 JSON 读取、JEI 配方注册与搜索准备的临时分配。见 [ATM10 实测](docs/atm-survey.md)和[适用条件](docs/runtime.md)。

0.1.6 在 1.21.1 NeoForge 上减少注册时生成的 Lambda 类，并复用 ModernFix 动态模型变体字符串。仅命中已核验的模组实现。见 [ATM10 首启与复启分析](docs/atm-loader.md)、[交互式对照](docs/atm-loader.html)和[兼容限制](docs/runtime.md)。

0.1.5 为 Merry Making 复用同一批方块状态的形状计算，并减少 Iris 检查资源路径时的临时对象。见 [ATM10 启动阶段分析](docs/atm-post.md)。

0.1.4 首次加入体素合并磁盘缓存，正常退出后保存，下次启动首次用到时载入。见 [ATM10 首次与第二次启动对照](docs/voxel-cache.md)。

历史结果包括 [0.1.3 与未安装的 ATM10 对照](docs/atm10.md)、[0.1.3 进档与重载图表](docs/atm10.html)、[0.1.2 的服务端测试](docs/performance.md)和[逐对耗时图](docs/timing.html)。各次测试的对照版本和计时边界不同。

## 构建与安装包

使用 Gradle Wrapper 9.8.2，建议用 JDK 25 启动 Gradle，同时安装 JDK 21。Windows 使用 PowerShell 7。已缓存依赖时可加 `--offline`。

```powershell
.\gradlew.bat build
.\gradlew.bat benchmark benchmarkFactories
```

`build` 包括依赖指纹、调用点、分包内容、差分和预算边界检查。只需打包可运行 `matrix`。输出为 `build/libs/fastdfucodecs-0.1.10-experimental+<游戏版本>-<加载器>.jar`，加载器名小写。发布包见[校验和](docs/evidence/SHA256SUMS)。下表是适配基线，ATM10 另用 NeoForge 21.1.259 进行客户端测试。

| Minecraft | 游戏 Java | DFU | NeoForge 验证版本 | Fabric Loader 验证版本 |
| --- | --- | --- | --- | --- |
| 1.21.1 | 21 | 8.0.16 | 21.1.238 | 0.20.1 |
| 26.1.2 | 25 | 9.0.19 | 26.1.2.71 | 0.20.1 |
| 26.4.1 | 25 | 11.0.22 | 26.4.1.0-beta | 0.20.1 |
| 26.4 | 25 | 11.0.22 | 26.4.0.31-beta | 0.20.1 |

先验证补丁版再回归 26.4。两版沿用独立的精确版本范围，尚未完成所有客户端和正式服兼容验证。八个包均为实验构建，不要同时安装不同目标的包。

## 覆盖范围

* 0.1.3 推迟 DFU 类文件读取到冲突检查之后，缩小首次 MethodHandle 链接时的工作量。其他模组占用了 DFU 目标时，独立的读取和方块优化仍可用。
* 1.21.1 NeoForge 增加体素并集优化。检测到已核对的 Ad Astra 和 Resourceful Lib 版本时，允许首次远程电台目录请求与其他模组初始化并行。其余版本不启用这两个入口。
* 0.1.2 在已核对的游戏 JSON 读取点缩小外层字符缓冲，仅为两个原版进度触发器复用映射包装器。所有文件仍会重新读取，条件仍会重新解析。
* 方块缓存照常重建。对 CENTER 和 RIGID 支撑检查，直接检查部分规则网格的当前占用情况。其他形状仍采用游戏的通用几何运算。各版本的重载流程不同，详见[启动和重载实测](docs/performance.md)。
* Fabric 在 DFU 构建作用域内按节点身份识别原生必填字段，计划绑定在原解码器上。结果合并开关还可独立处理已验证的四字段合并位置。
* NeoForge 的 DFU 位于与游戏不同的类加载器。四字段计划仅在 `ClampedNormalInt` 和 `ClampedNormalFloat` 内接入。其他模组的任意四字段声明在这个加载器上不会自动加速。
* 可选、派发、递归、带校验和未知字段不进入专用计划。对错误及 partial，原有五个结果只交还原合并器一次。支持的操作集、函数检查和兼容边界见[实现说明](docs/runtime.md)。

## 启动选项

以下键均加前缀 `-Dfastdfucodecs.`，例如 `-Dfastdfucodecs.threshold=256`。只在进程启动时读取。

| 键 | 默认值 | 用途 |
| --- | --- | --- |
| enabled | true | 总开关，设为 false 会跳过全部变换 |
| bootstrapPriority | true | 1.21.1 NeoForge 的 DFU 预热线程使用普通优先级，保留任务和完成条件 |
| join | true | 1.21.1 NeoForge 的规则体素并集优化 |
| voxelCache | true | 在 join 开启时复用单次体素合并结果，设为 false 后停止该缓存的查表与读写 |
| gridRuns | true | 对符合条件且未命中缓存的单位长方体并集按 Z 轴连续区间写入，关闭后仍可查表 |
| merryShapes | true | 在 join 开启时复用 Merry Making 的整批形状组合，与 voxelCache 分开控制 |
| irisPath | true | 对已核验的 Iris 资源路径处理器省去非大写字母的空回调 |
| registryFactories | true | 将已核验的大型注册类中符合条件的工厂调用汇集到同一个分派方法 |
| resourcefulFactories | true | 在 registryFactories 开启时优化已核验的 Ad Astra 和 Handcrafted 注册 |
| packPaths | true | 对已核验的资源路径复用斜杠分隔文本 |
| verifyPackPaths | false | 同时开启 diagnostics 时核对路径并返回原始结果 |
| ruleWrites | true | 在匹配的暮色森林组合中同步原版游戏规则表的写入 |
| modelVariants | true | 在同一个 ModernFix 模型构建器内复用已拼接的变体字符串 |
| modelSet | true | 压缩 ModernFix 构建的有序模型键集合 |
| mipColors | true | 对已核验的 Sodium 等透明度颜色混合使用精确查表 |
| verifyMipColors | false | 诊断用，每次查表同时执行原混合并比对 |
| jeiRecipes | true | 简化 JEI 注册一次配方时建立的临时去重表 |
| jeiFilter | true | 省去 JEI 配方类别排序配置中简单字符串的重复转义 |
| jeiGroups | true | 在 jeiFilter 开启时简化由普通字符串组成的 MezzConfig 分组校验 |
| inventoryParts | true | 对已验证的固定物品栏分区列表按序读取，跳过迭代器分配 |
| menuCopies | true | 每次菜单广播只分配一个临时容器，按槽位重新开始延迟复制 |
| emptyMap | true | 组件写入时为空单例创建独立空表，保留原有写入和通知 |
| emptyRestore | true | 在 emptyMap 开启时简化无订阅者的同一空组件补丁恢复 |
| emptyGems | true | 对 Apotheosis 的空宝石单例跳过两个空流操作 |
| recipeArena | true | 为已核验的 Fettle 大型配方索引按需分配位表，保留原有的配方扫描与查询 |
| verifyRecipeArena | false | 诊断时额外分配连续数组核对位表写入和读取，内存开销较大 |
| slotTags | true | 复用 Curios 的不可变物品标签键，仍查询当前标签 |
| componentTooltips | true | 对已核验的 Astral Sorcery 物品提示排除不含动态组件的物品堆 |
| verifyTooltips | false | 诊断用，逐次比较标签键身份与组件扫描，各自遇到差异后恢复原路径 |
| stations | true | 1.21.1 NeoForge 的 Ad Astra 首次远程电台加载优化 |
| support | true | 对原版规则网格简化支撑面计算 |
| json | true | 缩小受支持的 JSON 读取点的字符缓冲 |
| jsonInput | true | 1.21.1 NeoForge 在 json 开启时使用较小的 UTF-8 输入缓冲 |
| criteria | true | 复用经过验证的原版进度条件包装器 |
| merge | true | 融合已核对的纯成功分支 |
| plan | true | 自动识别并为热解码器建立计划 |
| handles | true | 使用绑定到当前计划的 MethodHandle。设为 false 可测固定 Java 执行器 |
| threshold | 256 | 每个候选解码器开始链接所需的受支持调用数 |
| maxLinks | 1024 | 每个加载器允许的链接尝试上限，最大 4096 |
| linkMillis | 100 | 累计链接时间软预算，最大 1000 毫秒。超出后停止新链接 |
| diagnostics | false | 输出工厂、执行计数及回退原因 |
| strict | false | 开发模式下使指纹、注入冲突或链接异常直接报错 |

## 验证

[启动和重载实测](docs/performance.md) · [测试结果](docs/results.md) · [三代适配记录](docs/adaptation.md) · [三字段分配分析](docs/ap3.md) · [NeoForge 复现](game-tests/README.md) · [Fabric 复现](fabric-tests/README.md)

模组 JAR 不含 DFU、ASM、测试探针、Java agent 或第三方模组。测试脚本将游戏副本和原始录制留在本机，发布材料仅包含源码、构建工具、实验产物与脱敏统计。

另有可选的 Mixin 指令名称缓存，单独构建到 `build/optional/fastdfu-opcodes-0.1.10-experimental.jar`。只在需要测试这一项时为该游戏进程添加 `-javaagent:该文件的完整路径`，路径含空格时将整个参数括在双引号中。请勿把该文件放进 `mods`。普通模组仍然安装即启用，详见[兼容与关闭方式](docs/runtime.md)。

完整交付压缩包保留以上目录结构。解压后从 `build/libs` 选择一个匹配的 JAR 安装。若要重新生成压缩包，先按[验证说明](docs/results.md)更新实测记录，再运行 `.\scripts\Pack-Release.ps1`。
