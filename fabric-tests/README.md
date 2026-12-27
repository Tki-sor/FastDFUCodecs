# Fabric 正式服务端验证

当前脚本使用 0.1.8-experimental。以下记录来自 0.1.2，新版在 Fabric 上完成的检查见[验证结果](../docs/results.md)。

## 0.1.2 历史记录

目标为 Fast DFU Codecs 0.1.2-experimental 和 Fabric Loader 0.20.1。优化默认启用。测试只打开诊断，不传启用参数或阈值。关闭组额外传入 `-Dfastdfucodecs.enabled=false`，用于验证所有优化均旁路。

以下正式启动验证使用初始验证包。最终发布包仅删除编译中间文件 `previous-compilation-data.bin`，保留条目已逐个核对，详见[哈希对照](../docs/evidence/packaging.csv)。

## 复现

先在根目录构建四个 Fabric JAR，再在 PowerShell 7 中从根目录运行。按本机实际路径指定两个 JDK。

```powershell
$jdk = @{ Java21 = 'C:/Program Files/Java/jdk-21.0.12.1'; Java25 = 'C:/Program Files/Java/jdk-25.0.5.0.3' }
./fabric-tests/Test-Fabric.ps1 @jdk
./fabric-tests/Test-Fabric.ps1 @jdk -DataPacks
./fabric-tests/Test-Fabric.ps1 @jdk -Disabled
./fabric-tests/Test-Fabric.ps1 @jdk -Disabled -DataPacks
./fabric-tests/Collect-Fabric.ps1
```

默认顺序为 1.21.1、26.1.2、26.4.1、26.4。可加 `-Versions 1.21.1` 单独验证。脚本优先使用 Gradle 缓存和 `fabric-tests/build/cache`，缺失时从 Mojang 与 Fabric 官方站点下载并核对 SHA-256。可加 `-Offline` 禁止下载。1.21.1 首次启动需要 Fabric 能写入本地映射 JAR。

脚本在 `fabric-tests/build/0.1.2-experimental/<组名>-<游戏版本>/` 下运行官方 server.jar 和 Fabric 的 KnotServer。启动参数为 `--initSettings nogui`。测试不接受 EULA，不创建世界，独立测试模组 `probe.jar` 只在 `Main.main` 返回时执行断言。该模组不进入发布包。原始启动输出和 JVM 参数保存在每组的 `verify.log`、`flags.txt` 中。收集脚本核对安装包、启动参数与测试结果，覆盖以下四份摘录。

| 组名 | 负载和检查 |
| --- | --- |
| [dry](evidence.txt) | 原版 ClampedNormalInt 在 JSON、NBT、注册表上下文各往返 512 次，另查验上下界、物品引用和四字段压缩往返。 |
| [packs](packs-evidence.txt) | 用原版 WorldLoader 加载数据包，读取命中数，解析 384 个放置特征引用并执行两次资源重载。 |
| [disabled](disabled-evidence.txt) | 只加载发布包，检查总开关已关闭，未应用变换，诊断计数均为零。 |
| [packs-off](packs-disabled-evidence.txt) | 使用与 packs 组 SHA-256 一致的 ZIP，验证同一批注册表和重载断言通过，并核对 DFU、JSON 读取、进度条件、方块支撑判定的所有计数均为零。 |

## 验证范围

操作集检查先用 JsonOps，再用 NbtOps 与带内置注册表的 RegistryOps。默认第 256 次解码链接计划，首组 512 次中预期有 257 次专用执行，后两组均为 512 次。每组都断言合并次数增加 512。1.21.1 的 NbtOps 和 RegistryOps 运行时类名分别为 `class_2509` 和 `class_6903`。

数据包组生成 384 个以 `minecraft:clamped_normal` 控制矿石放置次数的 `worldgen/placed_feature` 文件。原版加载 `vanilla` 和 `file/placed.zip` 后，探针在首次查询测试 ID 前记录自动命中数。原始资源管理器关闭前，另用独立资源管理器调用两次 `ReloadableServerResources.loadResources`。初次加载及每次重载完成后均检查 384 个注册表引用已绑定且能往返编码。

启动和证据收集共用 [Assert-Fabric.ps1](Assert-Fabric.ps1) 逐个核对变换目标、各阶段命中计数和旁路情况。操作集测试各有 4 个 DFU 和 4 个方块形状相关目标。数据包测试加上 JSON 读取和进度条件，1.21.1 共 13 个，26.1.2 共 12 个，26.4 与 26.4.1 各 11 个。后两个版本在此负载中未加载 `SimpleJsonResourceReloadListener`。

## 默认启用时的结果

在操作集测试中，四版各完成 2051 次专用解码和 2561 次成功合并。数据包测试独立运行，每版仅 ClampedNormalInt 达到默认阈值。两次重载期间，DFU 合并计数继续增加，专用执行计数保持不变。

| 游戏版本 | 查询前专用执行 | 查询前累计合并 | 首次重载后累计合并 | 二次重载后累计合并 |
| --- | ---: | ---: | ---: | ---: |
| 1.21.1 | 131 | 9162 | 15137 | 21112 |
| 26.1.2 | 131 | 9319 | 15485 | 21651 |
| 26.4.1 | 135 | 8144 | 14233 | 20322 |
| 26.4 | 135 | 8144 | 14233 | 20322 |

下表为数据包组各阶段累计命中数，按初次加载、第一次重载、第二次重载排列。支撑网格计数包括启动时的方块初始化，未覆盖的形状仍走原版判定。

| 游戏版本 | JSON_READER | CRI_HIT | SUPPORT_GRID | 最终 SUPPORT_FALLBACK |
| --- | ---: | ---: | ---: | ---: |
| 1.21.1 | 5933 / 10330 / 14727 | 2693 / 5386 / 8079 | 307968 / 461952 / 615936 | 656304 |
| 26.1.2 | 5216 / 9674 / 14132 | 3157 / 6314 / 9469 | 226082 / 226082 / 226082 | 130246 |
| 26.4.1 | 917 / 917 / 917 | 3753 / 7506 / 11259 | 285366 / 285366 / 285366 | 165846 |
| 26.4 | 917 / 917 / 917 | 3753 / 7508 / 11261 | 285366 / 285366 / 285366 | 165846 |

四版的进度条件缓存均在每轮重载命中。1.21.1 每轮还会触发支撑网格判定，26.x 在这组测试中只在初始化阶段触发。26.4 和 26.4.1 只在首次数据包加载时命中 JSON 读取优化。

显式关闭优化时，四版均完成服务端初始化。每个版本的两组数据包 SHA-256 匹配。关闭组在加载和两次重载后仍可解析全部 384 个引用，所有优化计数均为零。26.x 的无探针关闭组曾在退出时丢失统计摘要。该组额外设置 `-Dlog4j.shutdownHookEnabled=false`，保留统计回调写入的日志。Windows 沙箱中 OSHI 读取系统性能计数器有警告，功能检查通过。

这些测试只覆盖服务端初始化、数据包和资源 API。未加载整合包、客户端或存档，未在运行中的服务器执行 `/reload`。统计只反映接入情况，不能推算实际性能收益。
