# NeoForge GameTest

当前脚本加载 0.1.8-experimental。新版在 1.21.1 上的回归见[默认启用](../docs/evidence/0.1.8/neo/1.21.1-plan.txt)和[显式关闭](../docs/evidence/0.1.8/neo/1.21.1-disabled.txt)两组记录。本页保留 0.1.2 验证记录，整合包的客户端测试见 [ATM10 大型整合包对照](../docs/atm-survey.md)。

此目录是独立的 ModDevGradle 2.0.150 测试工程。它在开发版专用 GameTest 服务端加载测试夹具和指定版本的发布 JAR。所有游戏数据写入 `game-tests/build` 下的隔离目录。

## 验证默认开启

`plan` 只为模组开启诊断，沿用各项优化的默认设置。测试夹具在 JVM 内部检查启用开关、合并开关、计划开关和阈值四个系统属性均未指定。脚本要求日志报告阈值 256，检查每个预期目标只改写一次，并拒绝出现 `bypass` 的运行。主动解码前，专用计划、结果合并、JSON 读取、进度触发器适配器复用和方块支撑网格检查都应有实际命中。两次重载还应分别增加 `JSON_READER` 和 `CRI_HIT`。

设置 JAVA_HOME 为 JDK 25，确保 Gradle 同时可发现 JDK 21。在仓库根目录执行以下 PowerShell 命令。

```powershell
.\gradlew.bat build
.\game-tests\run.ps1 -RecordEvidence
.\game-tests\run.ps1 -Minecraft 1.21.1 -Profile disabled -RecordEvidence
```

| 模式 | 运行方式 |
| --- | --- |
| plan | 加载发布包，使用默认优化设置 |
| disabled | 加载发布包，传入 `-Dfastdfucodecs.enabled=false`，检查无变换和无命中 |
| merge | 加载发布包，关闭专用执行计划，保留结果合并 |
| baseline | 仅加载测试夹具 |

- `-Minecraft` 可指定版本列表，默认依次测试 1.21.1、26.1.2、26.4.1、26.4。
- `-RecordEvidence` 写入经过筛选的类加载轨迹、发布包 SHA-256、命中计数和 JFR 摘要。普通运行只更新 `build/<MC>-neoforge/0.1.2-experimental/`。
- 已准备好完整游戏产物和依赖的机器可追加 `-Offline -ReusePrepared`。该选项跳过 `createMinecraftArtifacts` 和 `downloadAssets`。首次运行需正常生成产物。各版本使用独立的 Gradle 项目缓存。
- 直接执行单项可用 `.\gradlew.bat -p game-tests -Pmc=1.21.1 -Pprofile=plan runGameTestServer`。可额外指定 `-Pseries=sample-id` 将游戏目录改为 `build/<MC>-neoforge/series/sample-id`，用于独立对照。

## 0.1.2 实测结果

四个默认开启的版本和一轮显式关闭对照都通过了引用检查、往返断言及两次资源重载。默认模式下，游戏加载阶段先由 `ClampedNormalInt` 达到阈值，主动往返阶段 `ClampedNormalFloat` 也进入专用计划。四次默认启动都没有链接失败或超出预算。1.21.1 显式关闭时所有优化计数均为零，方块支撑检查结果与开启时一致。

两类启动日志保留了实际验证包的 SHA-256。最终发布包移除了 Gradle 生成的 `previous-compilation-data.bin`，其余条目逐项 SHA-256 一致。可用[打包前后哈希对照](../docs/evidence/packaging.csv)核对 `launcher_sha256` 和 `release_sha256`。以下功能测试使用清理前的验证包。

| Minecraft 与模式 | 主动解码前执行次数 | 结束时执行次数 | 证据 |
| --- | ---: | ---: | --- |
| 1.21.1 默认 | 131 | 2957 | [GameTest](evidence/1.21.1-plan.txt) · [JFR](evidence/1.21.1-plan.csv) · [正式端](evidence/1.21.1-production.txt) |
| 1.21.1 显式关闭 | 0 | 0 | [GameTest](evidence/1.21.1-disabled.txt) · [JFR](evidence/1.21.1-disabled.csv) |
| 26.1.2 默认 | 131 | 2957 | [GameTest](evidence/26.1.2-plan.txt) · [JFR](evidence/26.1.2-plan.csv) · [正式端](evidence/26.1.2-production.txt) |
| 26.4.1 默认 | 135 | 2961 | [GameTest](evidence/26.4.1-plan.txt) · [JFR](evidence/26.4.1-plan.csv) · [正式端](evidence/26.4.1-production.txt) |
| 26.4 默认 | 135 | 2961 | [GameTest](evidence/26.4-plan.txt) · [JFR](evidence/26.4-plan.csv) · [正式端](evidence/26.4-production.txt) |

### 启动和两次重载

下表按主动解码前、第一次重载后、第二次重载后的顺序列出两项累计计数。方块支撑只列主动解码前的数字，避免把测试夹具遍历方块带来的调用计入启动。四个默认配置下所有预期目标均成功改写，未出现 `bypass`。

| Minecraft | JSON_READER | CRI_HIT | 启动 SUPPORT_GRID | 启动 SUPPORT_FALLBACK |
| --- | ---: | ---: | ---: | ---: |
| 1.21.1 | 6,480 → 11,387 → 16,294 | 2,695 → 5,390 → 8,085 | 311,388 | 332,760 |
| 26.1.2 | 5,772 → 11,544 → 17,316 | 3,157 → 6,312 → 9,469 | 234,146 | 134,602 |
| 26.4.1 | 1,494 → 2,988 → 4,482 | 3,753 → 7,508 → 11,263 | 293,430 | 170,202 |
| 26.4 | 1,494 → 2,988 → 4,482 | 3,755 → 7,510 → 11,263 | 293,430 | 170,202 |

`JSON_READER` 汇总所有已适配位置的读取，无法区分具体调用来源。26.4 和 26.4.1 的进度及配方管理器直接查询注册表，因此不能从扫描器改写成功推断所有进度和配方都经过该读取器。`CRI_HIT` 只统计两个原版触发器复用已有适配器的次数。适配器使用弱引用，回收后会重新构建，命中数可能随运行变化。`SUPPORT_FALLBACK` 表示保留原有几何算法的调用次数。这些计数用于说明覆盖范围，耗时变化需要单独对照。

### 方块支撑检查

| Minecraft | 非动态状态 | 跳过的动态状态 | 方向与类型组合 | 结果摘要 |
| --- | ---: | ---: | ---: | --- |
| 1.21.1 默认及显式关闭 | 26,505 | 179 | 477,090 | `ed3a5ef3c62f0858` |
| 26.1.2 | 29,694 | 179 | 534,492 | `7fc9e859e5b6eaa8` |
| 26.4.1 | 37,601 | 239 | 676,818 | `d7b70d7586e7a4c0` |
| 26.4 | 37,601 | 239 | 676,818 | `d7b70d7586e7a4c0` |

## 测试范围

夹具内置数据包生成 384 个 `worldgen/placed_feature`，引用原版煤矿和 `minecraft:clamped_normal` 整数分布。世界加载时由真实注册表路径解析。测试先记录 `before explicit decodes`，再核对全部引用的绑定和往返。该计数包含专门生成的 384 条数据，不能代表日常整合包的热点覆盖率。

测试通过 `ClampedNormalFloat` 和 `ClampedNormalInt` 的原版 Codec，使用 JsonOps、NbtOps 和 RegistryOps 检查往返与范围约束。另用标准 RecordCodecBuilder 构造四字段记录验证普通 JSON 和压缩键。最后在服务端线程执行两次 `reloadResources`。资源重载不保证重新解析世界生成注册表。结束计数包含主动往返。

[SupportCheck](src/main/java/probe/SupportCheck.java) 遍历非动态形状的方块状态，对六个方向逐一验证 FULL、CENTER、RIGID 三种支撑条件。每组都以原版几何布尔运算为参照，比对直接调用与方块状态缓存。动态形状可能需要真实世界上下文，单独计数并跳过。脚本记录命中、回退及几何结果摘要，便于对比优化开启与关闭的结果。

每轮用 1 GiB 堆和 2 个逻辑处理器。运行目录的 `server.jfr`、`classes.log` 及完整日志可能包含机器路径与环境信息。可在此目录执行 `java FlightSummary.java build/1.21.1-neoforge/0.1.2-experimental/plan/server.jfr` 导出摘要。

JFR 中 `jdk.ObjectAllocationSample.weight` 是估计分配字节，`jdk.ExecutionSample` 是 CPU 样本数。分类按栈内首个匹配的 Java 帧归类，I/O 包含内存流和类加载，注册表按类名判断，结果函数也包含其他 DFU 调用者。末尾的 RecordCodecBuilder 帧单独汇总，与上方分类重叠。GC 暂停取 `GCPhasePause` 总和，元空间峰值取 `MetaspaceSummary` 样本最大值，观测时长是最早至最晚事件的跨度。不同轮次可能有并行构建负载，单轮记录仅用于验证功能。

## 正式服务端验证

分别从下表下载官方安装器，将其作为 `game-tests/build/prod-<NeoForge版本>/installer.jar` 并核对 SHA-1。在新建的 `server` 子目录中用相应 JDK 运行 `java -jar ../installer.jar --installServer`。此处仅使用空的测试目录，保留 EULA 未接受状态，无需任何已有存档。若缓存中已有同一安装器生成的未启动世界的隔离环境，可复用其游戏库。将测试用模组目录保持为空。

| Minecraft | NeoForge 安装器 | Java |
| --- | --- | --- |
| 1.21.1 | [21.1.238](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.238/neoforge-21.1.238-installer.jar) | 21 |
| 26.1.2 | [26.1.2.71](https://maven.neoforged.net/releases/net/neoforged/neoforge/26.1.2.71/neoforge-26.1.2.71-installer.jar) | 25 |
| 26.4.1 | [26.4.1.0-beta](https://maven.neoforged.net/releases/net/neoforged/neoforge/26.4.1.0-beta/neoforge-26.4.1.0-beta-installer.jar) | 25 |
| 26.4 | [26.4.0.31-beta](https://maven.neoforged.net/releases/net/neoforged/neoforge/26.4.0.31-beta/neoforge-26.4.0.31-beta-installer.jar) | 25 |

在仓库根目录运行以下命令，两个参数均为 JDK 根目录。

```powershell
.\game-tests\production.ps1 -Java21 $env:JAVA_HOME_21 -Java25 $env:JAVA_HOME -RecordEvidence
```

脚本复制待测 JAR，以官方 `win_args.txt` 和 `--initSettings nogui` 验证加载器发现模组及选择适配器，在 EULA 检查处停止。随后通过 [Check-GameTargets.java](../scripts/Check-GameTargets.java)、[Check-Criterion.java](../scripts/Check-Criterion.java) 和 [Check-Json.java](../scripts/Check-Json.java) 在内存中检查实际游戏字节码。检查覆盖两个分布工厂、触发器单例及其 Codec、JSON 读取位置和重复修改拒绝。此步骤不改动游戏字节码文件。正式服务端未进入世界，运行时解码命中以开发 GameTest 的独立记录为准。

本轮四版正式服均识别了验证包，在未设置启用开关时选择了游戏侧适配器。1.21.1 在 EULA 检查后正常退出。三个 26.x 版本均在该检查后关闭 FML，因未创建服务端线程而返回退出码 1，其中 26.1.2 和 26.4 还记录了取消后台扫描。四个目录均保持 `eula=false` 且未创建世界。

四版正式端的字节码检查均通过。NeoForge 26.1.2 在 `SimpleJsonResourceReloadListener` 中有两个 JSON 读取位置，脚本验证二者都被改写。其余三版各有一个。每版还验证了 `TagLoader`，1.21.1 额外验证了 `RegistryDataLoader`。
