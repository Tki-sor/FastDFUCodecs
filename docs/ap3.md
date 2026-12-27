# 三字段解码栈归因

**暂不扩大三字段白名单。** 1.21.1 基线中，最内层 `RecordCodecBuilder` 解码器为 `ap3` 的分配样本权重合计 211,596,440 B。其中约 56.8% 经过进度条件工厂 `Criterion.criterionCodec`。只有 1.43% 位于三字段结果合并及其回调中。原版 `DataResult.Instance.ap3` 已有成功分支。

## 1.21.1 NeoForge 21.1.238 基线

分析对象是 [首次基线摘要](evidence/0.1.0/initial-1.21.1.csv) 对应的 GameTest 服务端录制，包含启动、进档、探针和两次重载。全程共 9,351 个 `jdk.ObjectAllocationSample`，权重合计 5,695,481,448 B，另有 2,230 个 `jdk.ExecutionSample`。按每条栈从内到外遇到的第一个 `RecordCodecBuilder*.decode` 分类，每条样本只归入一个解码器。三字段解码器共 300 个分配样本和 39 个执行样本，约占全程分配权重的 3.72%。其中 249 个分配样本的栈被截断。

通过 DFU 的 `Instance.ap3` 构造调用定位解码器，再核对该解码器的 `decode` 调用序列。按 `javap -p -c -s` 核对的字节码偏移分组如下。偏移只用于解读这些版本的录制。

| 解码器字节码偏移 | 所处调用 | 分配样本 | 权重 B | 执行样本 |
| --- | --- | ---: | ---: | ---: |
| 12 | 函数节点 | 1 | 523,704 | 0 |
| 26 | 第一个字段 | 235 | 161,790,648 | 16 |
| 40 | 第二个字段 | 36 | 37,743,720 | 16 |
| 54 | 第三个字段 | 21 | 8,505,712 | 2 |
| 59 | `DataResult.Instance.ap3` 及回调 | 7 | 3,032,656 | 5 |

偏移 59 中有 3 个分配样本经过 `Function5`，2 个经过 `Function6`。只有 2 个样本栈顶为 `DataResult.Instance.ap3` 自身，合计 622,704 B。小样本的估计误差较大。其余权重包含对象构造、回调和类加载成本。

### 外层调用与字段内路径

从解码器向外找到的首个 `net.minecraft` 或 `net.neoforged.neoforge.registries` 帧按下表分布。跳过 NeoForge 条件包装层以便定位数据来源。

| 首个可见调用者 | 分配样本 | 权重 B | 执行样本 |
| --- | ---: | ---: | ---: |
| 外层调用者不可见 | 104 | 89,108,736 | 6 |
| `ServerAdvancementManager.lambda$apply$0` | 114 | 64,783,352 | 15 |
| `LootDataType.deserialize` | 11 | 24,156,040 | 1 |
| `TagLoader.load` | 49 | 12,242,832 | 0 |
| `DataMapLoader.readData` | 1 | 9,265,904 | 1 |
| `ExtraCodecs$6.lambda$decode$1` | 9 | 5,268,992 | 1 |
| `RecipeManager.apply` | 7 | 3,697,520 | 3 |
| `MetadataSectionType$1.fromJson` | 4 | 2,549,360 | 0 |
| `RegistryDataLoader.loadElementFromResource` | 1 | 523,704 | 12 |

从解码器向栈顶看，169 条分配样本经过 `BaseMapCodec.decode`，权重为 132,545,856 B。146 条经过 `Criterion.criterionCodec`，权重为 120,131,968 B，全部位于偏移 26。106 条还包含 `Codec.xmap` 以及更内层的 `toString`，权重为 100,880,984 B。这些观察存在重叠，不能与上表相加。即便外层加载器因栈深被截断，内部仍可能看见具体条件工厂。

1.21.1 的 `Advancement` 工厂调用 `Products.P6.apply`，第四个字段 `criteria` 使用映射。DFU 的 `Applicative.ap6` 将其拆成两次 `ap3`，所以第四个字段进入第二组三字段的首个位置。条件派发中的 `Criterion.criterionCodec` 调用 `CriterionTrigger.codec()` 和 `Codec.xmap`，后者会调用底层对象的 `toString` 来构造诊断名称。另一个三字段来源 `TagFile` 使用列表和可选字段，`LootPool` 也使用带列表及可选字段的 P6。它们都超出原生必填字段的适配范围。

## 四份输入的交叉检查

静态扫描沿用[四字段检查的具名 JAR 和计数口径](adaptation.md)，改为查找三个相邻的原生字段和 `Products.P3.apply`。录制取自同项目 NeoForge 服务端。26.4.1 与 26.4 使用启用四字段计划的录制，三字段路径没有变换。各行的探针和运行环境有差异，只用于寻找重复出现的调用路径。

| 游戏及录制模式 | 直接原生 P3 / 全部 P3 | 最内层 ap3 权重 B | 含条件工厂 B | 其中含 xmap 和 toString B |
| --- | ---: | ---: | ---: | ---: |
| 1.21.1 baseline | 3 / 157 | 211,596,440 | 120,131,968 | 100,880,984 |
| 26.1.2 baseline | 7 / 208 | 312,108,048 | 136,483,592 | 114,605,728 |
| 26.4.1 plan | 7 / 206 | 328,175,744 | 224,140,544 | 208,036,024 |
| 26.4 plan | 7 / 206 | 340,304,720 | 244,756,488 | 211,839,768 |

26.4 系列的 `Criterion` 移入 `net.minecraft.advancements.triggers`，已核对新路径。三个跨代稳定的原生字段候选为 `WorldGenSettingsFix$StructureFeatureConfiguration`（spacing、separation、salt），`TrapezoidFloat`（min、max、plateau）和 `NoiseThresholdCountPlacement`（noise_level、below_noise、above_noise）。四份录制的最内层 ap3 栈均未直接出现上述三个类或它们的 lambda 帧。JFR 不能从通用解码帧恢复节点身份，采样空缺也不足以证明零调用。

这些数据支持优先调查进度条件中重复构建 codec 与诊断名称的成本。直接缓存 `CriterionTrigger.codec()` 或延后生成名称可能改变模组回调次数和异常时机，需要单独核对。当前数据没有证明三个原生字段候选达到热点阈值，也无法据此估算可节省的总分配量。

## 复现

[`ProfileThree.java`](../src/verify/java/dev/fastdfu/verify/ProfileThree.java) 使用 JDK 自带的 JFR 读取器和构建期 ASM，输出按维度分组的样本与静态候选列表。以下 PowerShell 示例使用根项目的工具链和默认 Gradle 缓存。原始录制留在本机构建目录，重新采样的权重会不同。

```powershell
.\gradlew.bat verifyClasses
$cache = Join-Path $HOME '.gradle/caches'
$modules = Join-Path $cache 'modules-2/files-2.1'
$asm = (Get-ChildItem "$modules/org.ow2.asm/asm/9.8","$modules/org.ow2.asm/asm-tree/9.8" -Recurse -Filter '*.jar').FullName
$cp = (@('build/classes/java/verify') + $asm) -join ';'
$dfu = (Get-ChildItem "$modules/com.mojang/datafixerupper/8.0.16" -Recurse -Filter 'datafixerupper-8.0.16.jar').FullName
$mc = Join-Path $cache 'neoformruntime/intermediate_results/compiledWithNeoForge_0b2dae1fbc1e5e5e3c44b21bbadfd175d3e3499b_output.jar'
$artifacts = Join-Path $cache 'neoformruntime/artifacts'
$jfr = 'game-tests/build/1.21.1-neoforge/baseline/server.jfr'
java -cp $cp dev.fastdfu.verify.ProfileThree $dfu $jfr $mc "$artifacts/minecraft_26.1.2_client.jar" "$artifacts/minecraft_26.4.1_client.jar" "$artifacts/minecraft_26.4_client.jar"
```

其余录制替换为配套 DFU 和 `game-tests/build/<游戏版本>-neoforge/<录制模式>/server.jfr`。若只分析采样，省略末尾的游戏 JAR 参数。

| 录制 | JFR SHA-256 |
| --- | --- |
| 1.21.1 baseline | `292a01fb9f17ddfb15c6d877d774a76734bf5f37fb6b61dbdf3a3ac2acab4c36` |
| 26.1.2 baseline | `38fa991bd7517873b239f763f6488efe761b7a1881029295295bbdaa18e95826` |
| 26.4.1 plan | `f8d30aa7bdb009c05fbe34a6aa05bd0ce696fb83d55d15e1c35a89793ed1a4bd` |
| 26.4 plan | `40231a0ceea402366da3291471bad460bf5cb1e7aca98f9f28f2da3c1fdc6846` |
