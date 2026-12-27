# ATM10 启动采样

使用 JDK 21，从项目根目录执行 `java -XX:ActiveProcessorCount=3 -Xmx768m scripts/AtmProfile.java <jfr> <probe.txt> <outdir>`。早期转储可指向尚未存在的探针记录。`startup_partial` 只覆盖截取点前的部分启动，不能作菜单耗时。本目录使用到达主菜单后导出的 JFR，仅保留 startup、through_constructor 和 constructor_to_menu。未收录这份快照中尚未完成的进档阶段。

- 同一录制的多个快照存在重复内容。只在单份快照内统计。`startup` 含 `through_constructor` 与 `constructor_to_menu`，`entry` 自 `open` 至 `ready`，`world_present` 将该窗口分成两段。各 `reload_N` 自客户端请求到客户端就绪，以服务端完成为分界点。等待间隔和关服不属于这些窗口。
- `phases.csv` 中每个窗口由探针记录的 JVM uptime 与 JFR 的 jvmStartTime 对齐。事件数按起始时间归入窗口。耗时仅计算事件与窗口的交集。编译、锁、文件 I/O、网络与线程等待均受 JFR 阈值限制，跨线程之和可能大于墙钟时长。
- `markers.csv` 的 inclusive 行按栈中是否存在指定类或方法计入，递归调用只计一次。不同标记可能重叠。first_cpu_ms 和 last_cpu_ms 表示首次与末次命中执行样本的时间，中间可能有空档。各 thread_group 行根据执行事件的线程归类。
- `hot.csv` 中 cpu 与 native 分别记录 Java 执行样本和原生方法样本。leaf 为栈顶，innermost 为最接近栈顶的指定类别。alloc 为 ObjectAllocationSample.weight 的字节估计。`voxel_join_caller` 指经过 BitSetDiscreteVoxelShape.join 的栈中，越过原版和 Lithium 几何代码后的首个非 JDK 调用方。每项最多保留 20 行。
- `classes.csv` 中 ClassLoad 包含嵌套类加载和并行加载，count 并非唯一类数。thread_union_ms 在同一线程内合并相交区间后才跨线程求和。此列仍可能超过墙钟时长。package 行以类名前两至三段分组。按累计耗时展示前 30 个类和分组。
- `waits.csv` 将记录到的 I/O、锁、休眠和停放事件按最近的非 JDK 帧归类，缺少这些帧时使用栈顶。每种事件最多保留 16 行。

## ATM10 首次启动录制

录制文件 SHA-256 为 `DA6B71DE510C4DB12726A965C8A81C0F8CE70D7FB745985758E5C7635F448A5A`。到达主菜单时游戏 JVM 已运行 428.162 秒，采集到 13,011 个 Java 执行样本，另有 10,188 个原生方法样本。带 JFR 的这次启动用于定位热点。计时结论应看单独的对照组。

| 调用栈标记 | Java 执行样本 | 占比 |
| --- | ---: | ---: |
| 变换、ASM、Mixin 及访问变换器 | 2,884 | 22.2% |
| 类加载器 | 2,854 | 21.9% |
| 模块层构建 | 2,411 | 18.5% |
| 类静态初始化 | 1,953 | 15.0% |
| 模型处理 | 1,935 | 14.9% |
| BitSetDiscreteVoxelShape.join | 1,479 | 11.4% |
| Mojang 序列化包 | 641 | 4.9% |

- 模块层构建的末个样本在 78.7 秒，首次采到 Fast DFU 在 82.5 秒。229,717 条 ClassLoad 记录中，有 130,513 条的类名含 `$$Lambda`。GC 暂停累计约 6.74 秒。
- Mixin 的 Bytecode.getOpcodeName 出现在 360 个执行样本，分配采样权重约 7.05 GB。直接调用方为 MixinTargetContext.transformMethod 和 MixinPreProcessorStandard.transform。
- BitSetDiscreteVoxelShape.join 相关的分配采样权重约 9.86 GB。最近的上层调用方中，MMHShapes.combineShapes 占 724 个样本、6.70 GB，VoxelShapeUtils.batchCombine 占 534 个、0.74 GB。
