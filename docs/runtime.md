# 解码计划与安全边界

## 0.1.10 资源、注册和组件

以下四项限于 Minecraft 1.21.1 NeoForge 和核对过的组合。普通安装默认启用，无需添加 JVM 参数。要定位冲突，可按下表一次关闭一项。命令行统一写成 `-Dfastdfucodecs.开关名=false`。总开关 `enabled=false` 仍然有效。

| 开关名 | 影响范围 | 诊断计数 |
| --- | --- | --- |
| `resourcefulFactories` | Ad Astra 和 Handcrafted 的 4 个注册类，跟随 `registryFactories` | `REGISTRY_FACTORY`、`REGISTRY_INVOKE` 与原有注册点合计 |
| `packPaths` | 资源列表中的相对路径拼接 | `PACK_PATH`、`PACK_PATH_FALLBACK` |
| `emptyRestore` | 已是空单例时恢复同一空组件补丁，跟随 `emptyMap` | `EMPTY_RESTORE` |
| `ruleWrites` | 暮色森林组合下的原版规则表登记 | `RULE_WRITE` |

### Resourceful Lib 注册

[ResourcefulFactory](../src/main/java/dev/fastdfu/transform/ResourcefulFactory.java) 识别 NeoForge 21.1.259 下 Ad Astra 1.16.26 和 Handcrafted 4.0.3 的 `ModBlocks`、`ModItems`。检查类文件、字段、实际方法指令和引导参数。在注册器创建后，[ResourcefulGuard](../src/main/java/dev/fastdfu/ResourcefulGuard.java) 检查实际对象、类加载器和父子关系。无法读取或无法确认时保留原始 Lambda 分支。

四个类共 1,278 个创建点可使用按编号分派的供应器。每个位置仍有独立的对象，调用 `get` 时才执行原方法。Handcrafted 在创建子注册器前的标签页注册与 Ad Astra 的 12 个刷怪蛋保持原有构造方式。该变换会改变供应器自身的 Java 类型、初始化方法大小和分派调用栈。依赖合成类或反射细节时可单独关闭。

### 资源路径

[PackPathPatch](../src/main/java/dev/fastdfu/transform/PackPathPatch.java) 只改动 `PathPackResources` 列举资源时对相对路径的拼接。[PackPaths](../src/main/java/dev/fastdfu/PackPaths.java) 核对引导模块中的 `UnionPath`、Guava 的 `Joiner` 以及实际分隔符。对符合条件的相对路径直接取得同样的斜杠分隔文本，减少为每一段名称创建路径对象的工作。目录遍历、相对化、资源 ID 校验和回调顺序不变。绝对路径、其他路径实现和未经核对的依赖继续使用原方法。

同时启用 `diagnostics=true` 和 `verifyPackPaths=true` 后，对命中的路径另做原始拼接，统计 `PACK_PATH_CHECK`、`PACK_PATH_MISMATCH` 并始终返回原值。发现差异后本次进程不再对后续路径启用该项。附加检查会增加分配和耗时。

### 空组件补丁

[EmptyRestorePatch](../src/main/java/dev/fastdfu/transform/EmptyRestorePatch.java) 针对 `PatchedDataComponentMap.restorePatch`。在已核对的 FerriteCore 和 Lithium 组合中，原方法有时会先为共享空映射分配临时表，清空后再复制一个空映射，最终又回到同一个空单例。对无订阅者、仍需写时复制、源和目标均为指定 fastutil 空单例的情况略过中间操作。保留开头和结束处的回调。识别到 Invasive Optimizations 的前置钩子时让它先执行，之后重新检查状态。物品派生、配方遍历和提示文本回调仍会执行。自定义空表、订阅者、不同字节码布局和非空内容不走这条捷径。

### 游戏规则并发登记

[RuleWritePatch](../src/main/java/dev/fastdfu/transform/RuleWritePatch.java) 仅在找到核对过的 `TFGameRules`、`GameRules` 且字段、比较器、注册指令仍符合预期时生效。[RuleWrites](../src/main/java/dev/fastdfu/RuleWrites.java) 对原版规则表的 `TreeMap.put` 加同步保护。保留返回的旧值、重复键报错和原来的供应器执行位置。其他表实现直接调用原来的 `put`。这项保护只协调经过该入口的写入，不覆盖外部直接操作表、无锁并发读取或其他注册器。它用于降低特定加载崩溃的风险，未计作启动提速。

## 0.1.9 客户端与缓存兼容性

以下改动限于 1.21.1 NeoForge。每个开关在普通模组中默认开启。排查单项时给 JVM 添加 `-Dfastdfucodecs.开关名=false`。原有的 `enabled=false` 关闭全部优化。底部历史版本章节描述对应版本的行为。

### 合并形状与升级缓存

在 Mixin 应用后，[GridGuard](../src/main/java/dev/fastdfu/transform/GridGuard.java) 核对父类的尺寸字段、读取方法和子类的位图布局。[JoinPatch](../src/main/java/dev/fastdfu/transform/JoinPatch.java) 还会核对合并方法、索引、占用判断和回调。除原始布局外，还接受指纹匹配的 FerriteCore 7.0.3 访问器。它生成的三个尺寸方法必须分别只读对应字段，其余受检方法保持原样。父类尚未核验、读法不匹配或布局未知时，保留游戏原有的合并，关闭本路径的缓存及形状复制帮助方法。关闭磁盘缓存也会进行布局检查。

[GridRuns](../src/main/java/dev/fastdfu/GridRuns.java) 只在两侧都是受支持的位图、运算为并集、右侧是填满的单格且原缓存查询未命中时尝试。先检查各轴映射和边界，再按每条 Z 轴的连续区间写结果及六项边界。超出适用条件时保留逐格算法。`gridRuns=false` 单独关闭区间处理。`voxelCache=false` 同时关掉查表和区间处理。`join=false` 还会关闭批量形状复制。

旧文件的校验码只能发现数据损坏。旧版运行时如果父类的读取方法曾由其他模组改写，合法的记录也可能与现在的游戏不符。因此 0.1.9 使用新的文件名 `voxel-v2.bin` 和内部版本号 2，不自动导入 v1。升级后首次启动会重建。正常退出后，旧文件仍可供旧版本使用。查询命中时仍按完整输入比对。未命中且可收录时先保存输入快照，优先复用缓存中逐位相等的只读副本，写入前比较位图和映射，拒绝在计算期间发生可见变化的输入。此处依然需要游戏遵守单次合并期间不并发改写形状的约定。

批量写入前另行检查三个位图的实际类型。任一位图为空引用、使用自定义 `BitSet` 子类，或结果与输入共享位图、已经含有置位时，均回到原始逐格路径。这项检查不依赖缓存开关。

### ModernFix 变体字符串

`modelVariants` 仍按原顺序遍历。每个构建器的字符预算由 8,388,608 提高至 16,777,216 个 UTF-16 代码单元。按需使用，保留 2,048 组、每组最多 16,384 个组合、总共 262,144 个槽位的限制。此项会让构建器在释放前保留更多可复用字符串。达到任一上限后仍生成所需结果。详见[变体拼接](#modernfix-变体拼接)。

### Fettle 配方索引

`recipeArena` 只适用于 Fettle 0.1.0 的指定构建。[兼容检查](../src/main/java/dev/fastdfu/transform/FettlePatch.java)同时核对外层配方索引及内部类型索引的原始哈希、实际指令、类结构和加载次序。其他 Mixin 声明重叠、类次序不符或任一检查失败时保留原实现。

[RecipeArena](../src/main/java/dev/fastdfu/RecipeArena.java) 只对每行至少 64 个 `long`、连续数组载荷至少 1 MiB 且长度没有溢出的表启用。小表仍用连续数组。常见表以物品为单位分行，行宽超过 2,048 时按每段 1,024 个字划分，限制单次分配。分组目录、每行的数组都在第一次写入时分配。

每行从 12 对“位置、位图”开始，同一位置的写入直接按位或。写入位置递增时按需扩容。如果位置回退，或下一次扩容会使行数组长度达到原行长的 50%，就改用连续位图。查询时只遍历稀疏行已经写过的位置，密集行沿用逐字合并。两个输入物品需要合并到同一目标时，已经写入的内容仍然保留。

原有的两轮扫描、自定义原料调用、未编入索引的位图、查询顺序、返回数组及越界检查都保留。每个索引独立持有自己的行。依赖原实现单线程构建结束后再发布给读线程的约定。此表不写入存档或磁盘缓存。

目录和扩容也有成本。原表很满或经常乱序写入时，累计分配可能高于原版。内存不足时，分配失败也可能出现在写入过程中。诊断副本可配合 `diagnostics=true` 使用 `verifyRecipeArena=true`，额外保留连续参照表并逐次比较写入和读取，不能用于计时。诊断计数 `RECIPE_PAGES` 为已分配的逻辑行数，`RECIPE_PAGE_WORDS` 为每次建行、扩容和转为连续存储所分配的 `long` 元素总数，不含目录、数组头或验证副本。见[数值和游戏内验证](../scripts/arena/README.md)。

### 永恒星光的注册工厂

`registryFactories` 新增 Eternal Starlight 0.9.1 的 ESBlocks 和 ESItems 两个目标。[注册检查](../src/main/java/dev/fastdfu/transform/StarlightFactory.java) 核对两处调用类、五处包装实现的指纹及注册的完整指令顺序。若发现包装器冲突则跳过。运行时还要核对第一个实际接收者的二进制名和模块身份。接收者为空、类型或模块不符时仍执行原初始化器里的所有工厂调用点。匹配时各注册项仍有独立 Supplier，按原位置解析方法句柄和类型，调用 get 时才执行原方法体。实现类名和调用栈可能改变。

### 物品与菜单

* `inventoryParts` 只对通过指纹和类型检查的 Guava 不可变外层列表按下标循环。分区内的 size 和 get 仍实时执行。未知实现沿用原迭代器。
* `menuCopies` 要求菜单广播与两个私有消费点匹配，复制器只会被立即调用。每次广播分别建立临时容器，跨槽位重置，供同一槽位的接收方共享延迟生成的副本。递归广播有自己的容器。保留已核实的 owo 同步回调。
* `emptyMap` 只在进行写时复制且来源为已核验的 fastutil 空单例时，直接构造新的空表。每个物品堆仍持有自己的可变表。保留 Lithium 的入口回调。非空及自定义表继续走原构造器。
* `emptyGems` 仅针对 Apotheosis 8.9.0 中 SocketedGems.EMPTY 的两个公开消费方法。完整类的方法体需要匹配。普通空列表实例和非空宝石仍执行原逻辑。没有调整事件注册、顺序或公开流方法。
* `slotTags` 核对 TagKey、ItemTags 的相关操作和 Curios 的调用点。实际构造资源位置后，才允许复用同类型且位置相同的键。每个物品堆仍查询当前成员关系。缓存最多 256 项，不保存玩家、背包或槽位的成员结果。`verifyTooltips=true` 下还会调用原工厂逐次核对身份，发现差异后停用复用。
* `jeiGroups` 只在 `jeiFilter` 开启、MezzConfig 0.6.8 的已核验私有调用传入已知列表、序列化器和普通字符串时省去两张临时一致性表。自定义列表、非字符串或需要转义的值仍走原校验。原有去重、通知和配置读写仍会执行。

这些检查无法保证后续 Java agent 再次改写方法、反射写入 final 字段或强行更换模块实现时仍然有效。

### 可选的 Mixin 前缀与目标过滤

普通 0.1.10 安装即启用。这里的 `prefixes` 是独立试验组件，需要在 Mixin 自身类加载前运行。在项目根目录执行 `./gradlew.bat prefixAgentJar` 可构建 `build/optional/fastdfu-prefixes-0.1.10-experimental.jar`。只在试验副本里为单个游戏 JVM 指定 `-javaagent:完整文件路径`，不要放入 mods。组件已包含操作码名称缓存，不要叠加 `opcodes` 代理。移除启动参数后再移除文件。默认模组包不包含这些早期变换。

[`EarlyAgent`](../src/prefixAgent/java/dev/fastdfu/prefix/EarlyAgent.java)核对字节码和加载器。在匹配的 Mixin 版本里，[`PrefixFilter`](../src/prefixAgent/java/dev/fastdfu/prefix/PrefixFilter.java)根据已选配置的包前缀建立位图。重新选择时先使旧快照失效。[`TargetPatch`](../src/prefixAgent/java/dev/fastdfu/prefix/TargetPatch.java)在登记变换目标之前标记另一张表。目标表只追加，碰撞或登记失败最多留下额外的正标记。每次判断都检查可用性。只有确定不可能命中时才跳到原扫描结束位置，保留外层回调和锁处理。可能命中时仍然遍历原配置，保持优先级与冲突检测。

其他代理修改同一类、反射更换内部映射或绕过登记入口时，测试覆盖不再适用。单独诊断可用 `-Dfastdfucodecs.verifyPrefixes=true` 让预测和原扫描同时运行，前缀与目标扫描仍逐项完成。此选项不用于测速。参见[独立入口检查](evidence/0.1.9/prefix-tests.txt)和[游戏内对照](evidence/0.1.9/agent-checks.csv)。

## 0.1.8 预热线程

Minecraft 1.21.1 的客户端主线程会等待 `DataFixers.optimize(Set)` 返回的任务完成。原版的单个后台工作线程优先级为 1。CPU 忙时，线程即使已经可以运行，也可能很久拿不到一次调度。若它在原版初始化期间已经完成，调度调整对主线程等待时间的直接收益为零。

1.21.1 NeoForge 默认启用 [BootstrapPatch](../src/main/java/dev/fastdfu/transform/BootstrapPatch.java)。它只在原方法中把 `ThreadFactoryBuilder.setPriority` 的参数改为 5，即普通优先级。保留单线程执行器、守护属性、名称、数据类型集合、空集合分支、返回的 Future 及原完成屏障。所有调用此方法的代码都会使用这个工厂设置。没有改动全局进程优先级、其他池、存档迁移或其他版本。可用 `-Dfastdfucodecs.bootstrapPriority=false` 单独关闭。

ModernFix 和 CC:Tweaked 也会向该类注入其他方法。默认模式在 Mixin 应用时核对 `optimize` 的所有 23 条有效指令、分支目标、访问标志和异常表，全部匹配才改动一个常量。任一检查失败会跳过，严格模式还会排除与其他 Mixin 重叠的目标。晚于本次检查的其他变换仍可再次修改它。检查工具及其运行命令见 [Check-Bootstrap.java](../scripts/Check-Bootstrap.java)，另有[成品检查](evidence/0.1.8/bootstrap-tests.txt)和[隔离客户端观察](evidence/0.1.8/bootstrap-observation.txt)。

## 0.1.7 启动、内存与重载

新增的游戏路径只在 Minecraft 1.21.1 NeoForge 启用。依赖可选模组的修改还需匹配对应的实现。测试方法与同批对照见 [ATM10 实测](atm-survey.md)。下文的选项名均省略 `-Dfastdfucodecs.` 前缀。普通模组默认开启，逐项关闭只用于排查。没有改变存档、配方或资源包的数据格式。

### 体素合并缓存

[`VoxelCache`](../src/main/java/dev/fastdfu/VoxelCache.java) 继续读写 0.1.4 引入的 v1 文件。在最多 1 MiB 的窗口内同步解码，同时计算 CRC32C。完整性检查覆盖声明长度、条目数、重复键、位图与边界范围、尾随数据和校验和。读到损坏内容会放弃本次载入。磁盘上仍是完整整数轴映射，原有 64 MiB 预算按展开的文件字节计算，不能当作实测 Java 堆占用。

常用轴映射在所有数值都能由有符号字节精确表示时改用字节数组，保留负值哨兵。越界就保留整数数组。缓存不修改游戏传入的位图。连续合并中，前一次的输出可能是下一次的输入。用内部只读的位图副本按内容共享，每次最多比对四个候选，碰撞需要完整相等。结果仍复制回本次的独立网格，外部不会拿到共享引用。命中仍要求原有的完整输入和轴映射匹配。见[独立读写测试](evidence/0.1.7/voxel-memory.txt)和[原始数值](evidence/0.1.7/voxel-memory.csv)。

### ModernFix 的模型键集合

[`ModelSetPatch`](../src/main/java/dev/fastdfu/transform/ModelSetPatch.java) 核对 ModernFix 5.27.26 的 ModelBakeEventHelper、相关内部类、ModelLocationBuilder 和实时构造方法。只替换私有的 topLevelModelLocations 构造，其正常用法是构建阶段追加，之后从只读键集合及模型条目迭代器访问。[`ModelLocations`](../src/main/java/dev/fastdfu/ModelLocations.java) 使用 fastutil 的 ObjectOpenHashSet 去重，按第一次插入的顺序将引用连续存放，免去逐槽双向链接。保留 Guava 按 SortedSet 选择过滤视图的路径，不改变模型烘焙、可见命名空间、查询与回调。没有把模型写到磁盘。

[独立回放](evidence/0.1.7/model-set.txt)只计合成键已存在时的集合开销。构建和单次查询可能变慢。第三方若反射取出这个私有字段并强转为 ObjectLinkedOpenHashSet 或依赖删除操作，可用 `modelSet=false` 恢复原实现。与 0.1.6 的 `modelVariants` 分开控制。

### Sodium 缩小纹理的颜色计算

[`MipPatch`](../src/main/java/dev/fastdfu/transform/MipPatch.java) 检查 Sodium 0.8.13 的 MipmapGeneratorMixin、ColorSRGB 和游戏的 FastColor.ABGR32。原版目标方法已由 Sodium 修改，所以在合并后逐条验证实际的 RGB 平均方法，要求唯一调用位置。只处理两个像素透明度相同的分支。其他分支和原混合方法保持可调用。

[`MipColors`](../src/main/java/dev/fastdfu/MipColors.java) 在第一次调用时通过原方法生成 256 × 256 字节的表。表只保存单个颜色通道的有序输入对结果。每个通道分别查表并保留透明度。初始化检查灰阶结果和透明度，无法匹配时走原方法。开启 `verifyMipColors=true` 还会在每次命中时执行原方法，比对完整 32 位结果，一旦不一致便交还原值并停用该表。计数为 MIP_TABLE、MIP_CHECKED 和 MIP_MISMATCH。见[逐值测试](evidence/0.1.7/mipmaps.txt)。使用 `mipColors=false` 可关闭。

### 数据包 JSON

0.1.2 的消费点、Resource 方法检查及子类回退仍有效。[`JsonInput`](../src/main/java/dev/fastdfu/JsonInput.java) 为 1.21.1 NeoForge 的这些 Gson 调用保留原输入流，使用 JDK 的 UTF-8 解码器与相同的非法字节替换策略，字节缓冲请求 1,024 字节，外层 BufferedReader 为 256 字符。每次独立打开和关闭，不保存跨重载的内容。只用于同步解析入口，预读量、每次读取的字符数和底层读取次数可能改变。使用 `jsonInput=false` 恢复旧版小字符缓冲，`json=false` 关闭整组。JSON_READER 统计专用入口，JSON_COMPACT 统计其中使用新输入适配器的次数。[Java 21](evidence/0.1.7/json-io-21.txt)与 [Java 25](evidence/0.1.7/json-io-25.txt) 用从当前包抽取的原始字节重复测读取分配，计时不含解压、文件系统和解析器。

### JEI 配方和类别

* `jeiRecipes` 对 JEI 19.64.0.454 的 [RecipeMap 临时索引](../src/main/java/dev/fastdfu/transform/JeiRecipePatch.java)生效。每次注册单条配方时，只收集与原临时表同序的不同 UID，随后仍由原代码建立两个长期索引。[`JeiRecipeKeys`](../src/main/java/dev/fastdfu/JeiRecipeKeys.java) 复现已核对的 fastutil 8.5.12 查找、插入、空键、扩容和遍历顺序。临时对象不会在注册结束后留在模组里。未缓存动态原料匹配结果。见[查询差分](evidence/0.1.7/jei-recipes.txt)和[注册回放](evidence/0.1.7/jei-alloc.txt)。
* `jeiFilter` 只简化 MezzConfig SortingConfig 内部的纯字符串往返。[`JeiFilterPatch`](../src/main/java/dev/fastdfu/transform/JeiFilterPatch.java) 核对具体序列化器、方法和相关类。非空且只含已验证 ASCII 字符的普通字符串可直接返回，其余值与自定义序列化器走原路径。没有缓存可见性、排序或配置快照。见[序列化与排序检查](evidence/0.1.7/jei-filter.txt)。

### 物品提示

[`TooltipPatch`](../src/main/java/dev/fastdfu/transform/TooltipPatch.java) 只针对核对过的两个可选实现。这些事件也可能在 JEI 以外触发。

* `slotTags` 最多复用 Curios 9.5.1 的 256 个固定命名空间、有效短路径的物品标签键。不保存标签匹配结果，重载后仍按当前物品堆和标签查询。
* `componentTooltips` 只在 Astral Sorcery 2.0.2.39 且 ItemStack 和 PatchedDataComponentMap 类型精确匹配时，先查实际组件键。若有动态提示、遇到未知实现或预检失败，仍按原注册表顺序执行扫描。预检依赖键集合完整且读取无副作用。涉及修改组件读取语义的模组时，可用 `componentTooltips=false` 关闭。开启 `verifyTooltips=true` 会对预检阴性结果再用完整注册表核对，首次发现遗漏时立即恢复原扫描并在当前加载器内停用预检。诊断计数为 TOOLTIP_SKIP、TOOLTIP_ORIGINAL、TOOLTIP_VERIFIED 和 TOOLTIP_MISMATCH。见[事件差分与回退检查](evidence/0.1.7/tooltips.txt)。

### 可选的 Mixin 指令名称缓存

这项单独标记为 `opcodes`。普通模组在游戏层载入，早于该层的 Mixin 自身类变换需要单独的 premain 入口。[`OpcodeAgent`](../src/opcodeAgent/java/dev/fastdfu/opcodes/OpcodeAgent.java) 只在显式为这个 Java 进程指定 `-javaagent:完整文件路径` 时运行。文件是 `build/optional/fastdfu-opcodes-0.1.8-experimental.jar`。它不放入 mods，不需要管理员权限，不会修改启动器、第三方 JAR 或自行附加到运行中的游戏。移除该参数即可停用，`enabled=false` 也会阻止注册。移除文件前请先移除启动参数，JVM 在启动时需要找到所指定的文件。

核对 Mixin 0.16.4+0.8.7 的 Bytecode 类原始字节、双方可见的 ASM Opcodes 类身份及 9.10.1 的类指纹。任一不匹配就保留原方法。[`OpcodeTransform`](../src/opcodeAgent/java/dev/fastdfu/opcodes/OpcodeTransform.java) 只改整数重载，在首次通过原逻辑得到有效名称后复用结果。零、负值、超过 255 的值及未解析的数字名称仍按原方法处理。新增的 256 槽引用表属于目标类，运行时仅引用 java.base。不保存和回放字节码。其他 Java agent 若改写同一目标，加载顺序可能影响兼容性。见[多加载器、逐编号与指令重放测试](evidence/0.1.7/agent-tests.txt)和[独立校验和](evidence/0.1.8/agent-sha256.txt)。

## 0.1.6 类加载与动态模型

两项优化仅对 Minecraft 1.21.1 NeoForge 的已识别目标启用。不会修改磁盘上的第三方模组文件或保存变换后的类。安装和升级都不需要 Java agent。相关测量和适用范围见 [ATM10 对照](atm-loader.md)。

### 注册工厂

[FactoryPatch](../src/main/java/dev/fastdfu/transform/FactoryPatch.java) 使用[注册类文件名单和 SHA-256](../src/main/resources/fastdfucodecs/factory-targets.properties)筛选目标。Mixin 准备阶段若发现其他配置也声明了对应目标，则遵循已有的冲突处理。应用时检查实际字节码，只选择类初始化方法中没有捕获参数的 Supplier，要求标准的 LambdaMetafactory.metafactory、同一类中的私有静态合成实现、匹配的返回类型，以及紧随其后的 NeoForge DeferredRegister.register 调用。方法引用、自定义引导方法和捕获变量的 Lambda 不在此范围。方法尺寸、数量或签名检查失败时旁路。

将这些工厂的创建点改为传入一个整数编号。每类生成一个 IntFunction 分派入口和一个工厂方法，每个注册点仍得到独立的 [RegistrySupplier](../src/main/java/dev/fastdfu/RegistrySupplier.java)。分派入口按编号调用原来的静态实现，仍然在 get 时执行，保留空值、异常与重复调用。没有缓存工厂产物。工厂的具体 Java 类型和调用栈会发生变化。若其他变换器依赖合成 Lambda 的类名、反射结构或栈帧，使用 `-Dfastdfucodecs.registryFactories=false` 关闭。诊断计数为 `REGISTRY_FACTORY` 和 `REGISTRY_INVOKE`。

### ModernFix 变体拼接

[ModelPatch](../src/main/java/dev/fastdfu/transform/ModelPatch.java) 核对 ModernFix NeoForge 5.27.26 对应 ModelLocationBuilder 的类文件哈希与实际方法指令。保留原来的属性枚举、Guava 笛卡尔积、模型标识构造和每次 Set.add，仅替换变体字符串的拼接循环。

[ModelVariants](../src/main/java/dev/fastdfu/ModelVariants.java) 用按顺序排列的不可变属性选项及其值作为键，为每个组合下标按需生成字符串。若上一次遍历中断，空缺项仍会在下次访问时生成。每个构建器独享一个表，限制为 2,048 组、262,144 个字符串槽和 8,388,608 个字符。超过预算时继续原顺序生成字符串。保留原构建器的单线程使用前提。表中没有模型、材质或注册表对象，构建器释放时不再保留，跨启动不写文件。可用 `-Dfastdfucodecs.modelVariants=false` 单独关闭。诊断计数为 `MODEL_BUILD` 和 `MODEL_REUSE`。

## 0.1.5 模组注册与资源加载

以下两项均定位到 1.21.1 NeoForge，安装即生效。实际适用性取决于整合包中的模组版本和其他字节码变换。见 [ATM10 启动阶段分析](atm-post.md)。下文的 0.1.4 磁盘缓存维持原文件格式。

### 同一轮形状生成

[MerryPatch](../src/main/java/dev/fastdfu/transform/MerryPatch.java) 仅接受 Merry Making 1.21.1-17 中已核验的四个方块类及 MMHShapes。加载前检查类文件 SHA-256，应用时再次比对目标生成方法的实际指令。其他 Mixin 同时修改对应方块类时跳过该类，其他 Mixin 修改 MMHShapes 时跳过整组。未识别的版本沿用原路径。用 `-Dfastdfucodecs.merryShapes=false` 可单独关闭。关闭 `join` 同时关闭此项。

这 31 个方法先构造旋转后的形状数组，随后逐个遍历方块状态。不同状态常取出相同的一组数组元素。[ShapeBatch](../src/main/java/dev/fastdfu/ShapeBatch.java) 随单次迭代器创建，按顺序逐项核对输入对象身份，保留至多四组。第一次遇到某组时调用原来的 combineShapes，另存一份独立副本。重复输入直接复制完整结果。每个状态仍然经过原循环和原映射写入，生成过程返回后即可释放临时副本。没有跨方块、跨方法或跨进程复用这批对象。

复制助手只接受原版精确类型的 CubeVoxelShape 或使用 DoubleArrayList 的 ArrayVoxelShape，底层必须是 BitSetDiscreteVoxelShape。使用游戏自身的构造器复制占用位和边界，数组形状还复制三个轴的坐标。遇到未识别的表示或没有可用的复制助手时使用原组合方法。依赖已核验的生成循环在本轮内不修改输入，以及底层形状读取语义稳定。其他加载器插件若在这些检查后继续改写语义，需单独验证。诊断计数 `MERRY_BUILD` 和 `MERRY_COPY` 可用于确认实际命中。

### 资源路径字符

[PathPatch](../src/main/java/dev/fastdfu/transform/PathPatch.java) 识别 Iris 1.8.14-beta.1 的特定 Mixin 类文件和 ResourceLocation.validPathChar 中已注入的实际指令。该回调仅在字符为 ASCII 大写字母时设置返回值。对其他字符直接进入回调未取消时的后续代码，避免分配 CallbackInfoReturnable。保留大写字母处理、原版校验和后续的 FTB Library 配置判断。遇到不同的处理器、调用顺序或局部变量使用时跳过。严格检查模式下遵循已有的目标重叠检查。使用 `-Dfastdfucodecs.irisPath=false` 可单独关闭。

## 0.1.4 体素并集磁盘缓存

仅 Minecraft 1.21.1 + NeoForge 启用，受总开关、`join` 和 `voxelCache` 控制，三者默认开启。游戏不需要额外启动参数。用 `-Dfastdfucodecs.voxelCache=false` 可以单独关闭进程内复用和文件读写，保留 0.1.3 的合并算法。游戏关闭后可删除实例下的 `config/fastdfucodecs/voxel-v1.bin`，下次需要时会重建。服务端与客户端各用本地实例目录，缓存无需随存档同步。

### 什么时候复用

[体素模板](../src/voxelTemplate/java/net/minecraft/world/phys/shapes/BitSetDiscreteVoxelShape.java)沿用 0.1.3 对操作、输入、轴合并器及方法指令的限制。只有精确原版位图输入、底层为普通 BitSet 的 OR 运算才有资格。三张映射仍由游戏和原有合并器生成。某一输入或结果超过 1,048,576 格、任一轴超过 512 格、结果不足 1,024 格或不满足其他检查时，沿用原有计算。不会替换模型、碰撞查询或其他布尔运算。

[VoxelCache](../src/main/java/dev/fastdfu/VoxelCache.java) 的键由左右输入各三维尺寸、左右占用位、输出三维尺寸和逐轴的两组输入索引组成。哈希只用于定位，键相等还要完整比对。这些数据决定了已审核的 `isFullWide` 索引语义下每一格的 OR 结果。世界中的实际坐标仍由调用方保存。两个方块只要得到相同的网格计算输入，即使名称不同也可以复用。尺寸、任一位或轴映射改变，原条目便无法命中。没有按模组文件时间戳清空整个缓存。

首次写入时复制两份输入位图、索引映射、输出位图及六个边界值。命中时复制到原版新建的空结果，仍走原来的边界写回。已缓存的数据不会以可变游戏对象的形式返回。遇到其他模组更改目标方法体，原有指令检查会旁路该入口。此机制依赖底层位图读取语义稳定，不能覆盖任意第三方对上层读取方法的改写或同一输入在合并期间被并发修改的情形。

### 落盘与异常处理

- 首次遇到足够大的合并时同步载入一次。进程内使用并发查找，只有收录新项时需要串行修改预算。正常关闭 JVM 时保存变动，写入和压缩在到达主菜单的计时范围之外。中途强制结束可能丢失本轮新增项。
- 每个类加载器至多 32,768 条，按未压缩文件格式共计最多 64 MiB。这个数字不包含 Java 对象、散列表及编解码时的临时空间。快照在运行时留在内存中。达到上限后未命中的形状继续计算。重写时丢弃本轮没有访问过的旧条目。没有变化的缓存通常不重写。
- 原始数据以 FDVX、格式版本、条目数及 CRC32C 开头，内容使用大端整数和位图字数组。较大的镜像尝试以 zlib 快速压缩，外层 FDVZ 加未压缩长度。若无法压到指定缓冲区或未节省空间，使用原始格式。读取时限制文件和解压大小，并核验校验值、数量、位图长度、网格、边界及重复键。没有 Java 对象反序列化。
- 数据损坏、截断、格式不受支持或路径不可用时保留正常计算。写完同目录临时文件并强制刷盘后请求原子替换，不支持原子替换时放弃该次写入。多个进程使用同一目录时以最后一次成功替换的完整文件为准，各自新增的记录可能无法全部保留。CRC32C 用于检测意外损坏，文件应由本机游戏自行生成。
- `JOIN_DISK_HIT` 表示复用从文件载入的条目，`JOIN_MEMORY_HIT` 表示复用本进程新建的条目，`JOIN_STORED` 表示新收录。前两者统计调用次数，多次复用同一条目会重复计数。每次命中都从内存查表，磁盘文件只在首次载入时读取一次。见 [ATM10 对照](voxel-cache.md)和[缓存差分测试](../scripts/Check-VoxelCache.ps1)。

## 0.1.3 启动优化

[Plugin](../src/main/java/dev/fastdfu/transform/Plugin.java) 先读取内置目标和依赖名单。Mixin 汇报其他配置的目标后，再按需读取并核对 DFU 类文件。游戏侧只用一块 8 KiB 临时缓冲进行逐文件摘要核验，直接修改 DFU 的加载器仍保留实际需要的参考字节。DFU 有重叠目标时，停用四字段和条件包装器。其他入口各自检查，严格模式遇到冲突仍报错。

NeoForge 1.21.1 在 Resource 未受碰触时，允许其他模组修改 JSON 消费类中的无关代码。消费方法必须仍符合原调用点及解析位置，未知布局回退。Resource 本身与其他 Mixin 重叠时，同时放弃该组读取优化。

### 静态初始化中的体素并集

仅适配 1.21.1 NeoForge。[JoinPatch](../src/main/java/dev/fastdfu/transform/JoinPatch.java) 对游戏 `BitSetDiscreteVoxelShape` 的 join、三个回调、索引和读取方法的实际指令做摘要核验。允许其他模组添加访问器，改变受检查方法则退出。已验证 21.1.238 和 21.1.259 的对应指令相同。只有匹配目标的 JAR 包含编译好的方法模板，模板文件作为资源读取。编译期描述符没有作为游戏 class 安装。整合包内的实际变换及运行计数见 [ATM10 报告](atm10.md)。

[方法模板](../src/voxelTemplate/java/net/minecraft/world/phys/shapes/BitSetDiscreteVoxelShape.java)复用原版结果对象、空边界哨值和最后的边界赋值。仅对 OR 和两个精确类型的原版位图输入，先记录三个轴的索引映射。仍按原顺序对两方执行 isFullWide，对连续命中的 Z 段批量置位。临时坐标只存在于这次合并。每轴最多 512 格。轴合并器只接受 [JoinAxes](../src/main/java/dev/fastdfu/JoinAxes.java) 列出的原版类型和 Lithium 的 LithiumDoublePairList。IdenticalMerger 额外核对坐标列表。非重叠合并器、其他操作、自定义列表和未知输入保留原版回调。

`JOIN_OR` 统计已完成的优化。用 `-Dfastdfucodecs.join=false` 可独立停用。见[差分测试](../scripts/Check-Join.java)与[线程分配测量](evidence/0.1.3/join/README.md)。

### Ad Astra 首次电台加载

仅适配 1.21.1 NeoForge。[RadioPatch](../src/main/java/dev/fastdfu/transform/RadioPatch.java) 要求同时匹配 Ad Astra 1.16.26 与 Resourceful Lib 3.0.12 相关 class 的 SHA-256，且目标方法保持原样。其他配置对 StationLoader 或 WebUtils 有 Mixin 目标时停用。未安装这两个模组时不加载对应游戏类。

[StationWork](../src/main/java/dev/fastdfu/StationWork.java) 保留本地文件读取。只有从 Ad Astra 初始化函数进入、处在模组加载线程、没有本地配置及覆盖属性时，首次远程读取与解码才在后台进行。使用原请求、原解析和原列表。公开查询和再次加载时等待首轮完成。此后命令重载仍同步执行。未捕获的异常会立即记录类型，并推迟到下一次读取或重载时抛出。这是一处可见的异常时序变化。需要同步行为可设置 `-Dfastdfucodecs.stations=false`。见[隔离回归记录](evidence/0.1.3/radio.txt)。

## 0.1.2 游戏加载优化

这些入口在两种加载器上都放在游戏侧，分别受 `json`、`criteria` 和 `support` 控制。构建时为各游戏版本生成目标类清单。1.21.1 Fabric 使用 intermediary 名称。插件逐个检查目标与实际指令，遇到已知冲突或未知形态时旁路相应入口。显式关闭总开关会在读取清单之前退出。

### JSON 读取

[`JsonPatch`](../src/main/java/dev/fastdfu/transform/JsonPatch.java) 检查 Resource.open 和 openAsReader 的完整方法体，原方法保持不变。在已验证的 JSON 扫描、标签和 1.21.1 注册表加载处，仅当对象为精确的原版 Resource 且已安装专用读取接口时使用 1,024 字符的外层 BufferedReader。每次仍打开原输入流，以 UTF-8 解码，交给原解析器并由原 try-with-resources 关闭。资源子类、没有安装接口和未知读取点调用原 openAsReader。调用者的解析、条件、注册表、错误处理保持原样。外层缓冲大小会影响预读量。

26.1.2 NeoForge 的两个 JSON 扫描方法要求同时核对成功。26.4 系列还存在独立的注册表资源加载路径，部分数据没有经过指定读取点。详见[读取器校验](evidence/json-check.txt)。`JSON_READER` 统计打开的小缓冲读取器个数。

### 进度条件

[`CriterionPatch`](../src/main/java/dev/fastdfu/transform/CriterionPatch.java) 验证原版条件工厂、构造函数与访问器。每次照常执行 trigger.codec()，只对原版 INVENTORY_CHANGED 和 RECIPE_UNLOCKED 两个单例，核对实际类、类加载器、公开静态常量、底层 RecordCodecBuilder 及映射函数来源后，复用相同的 xmap 包装器，避免再次生成诊断字符串。[`CriterionCodecs`](../src/main/java/dev/fastdfu/CriterionCodecs.java) 的每个槽位仅通过弱引用持有触发器、源 Codec 和包装器。失效或并发首次构建时可各自建立新包装器。没有保存 JSON、条件结果、玩家、世界或注册表。自定义触发器和变化的 Codec 照常调用 xmap。`CRI_HIT`、`CRI_MISS`、`CRI_SKIP` 分别计复用、构建和旁路。其他模组若依赖这两个原版对象生成诊断文本时的副作用，可用 `-Dfastdfucodecs.criteria=false` 排查。

### 方块支撑面

[`SupportPatch`](../src/main/java/dev/fastdfu/transform/SupportPatch.java) 只替换 CENTER 和 RIGID 固定支撑体与方块面的 ONLY_SECOND 运算。所有状态仍刷新缓存，照常读取方块的当前支撑形状和对应方向的面。FULL 分支及全局几何库保持原样。

[`SupportGrid`](../src/main/java/dev/fastdfu/SupportGrid.java) 识别原版完整方块和空形状单例。其他输入只接受原版 CubeVoxelShape、BitSetDiscreteVoxelShape 及其直接 SliceShape 和 SubShape，轴向格数限定在 1、2、4、8。格点和支撑体界限均为精确的二进制分数。CENTER 要求覆盖 x、z 轴 7/16 至 9/16、y 轴 0 至 10/16 范围内所有有体积相交的格子。RIGID 要求覆盖厚 2/16 的外缘，在这些网格上只需检查最外层各列。每次都读当前占用位，避免可变形状变更后沿用旧答案。其余输入仍调用原版 Shapes.joinIsNotEmpty。

`SUPPORT_GRID` 含两个单例的快速判断。`SUPPORT_FALLBACK` 表示保留通用运算。计数可包含启动及其他游戏阶段。见[随机网格和切片差分](evidence/support-test.txt)与[游戏全状态检查](../game-tests/src/main/java/probe/SupportCheck.java)。动态形状可能依赖真实世界，未纳入静态方块表的逐项验证。

## 四字段解码的两种接入方式

两端共用同一个 `Merge`、`DecodePlan` 和诊断实现。启动时读取随包的 `fastdfucodecs/classes.properties`，比对可见的原始 class 资源 SHA-256。引导插件只解析资源和 ASM 指令，不执行游戏注册。构建期 `Verify` 从实际的 `Instance.ap4` 追踪匿名解码器，自动生成 Mixin 锚点。已知不兼容、发现冲突或调用点变化时停止后续变换，输出旁路原因。开发环境开启 strict 会把这些异常报告给启动器。

### Fabric

1. 仅替换 `create/mapCodec` 中调用工厂的指令。原工厂执行一次，嵌套时保存上层作用域，退出时在 finally 恢复或移除线程局部值。
2. 在 `Codec.fieldOf` 返回处识别八个原生单例 INT、LONG、BYTE、SHORT、FLOAT、DOUBLE、BOOL、STRING。首次匹配后才分配小表，按引用身份记录四个字段、四个 getter 节点、已验证的函数节点和候选根。第 11 项起转入 IdentityHashMap，保留已有映射，允许多个根与交错创建字段。函数节点保存验证标记，解码时沿用原函数解码器。
3. 在 `Instance.ap4` 的唯一返回点取得函数和四个字段，检查五个节点、原解码器类型及工厂返回根的身份。未返回的候选随作用域回收。原对象、键和编码逻辑不变。
4. 在已核对的匿名解码器中插入计划分支和独立合并点。只有计划分支在任何字段求值前返回空标记时才进入原来的解码体。独立合并只读取已经解码的五个结果。它可用于未通过专用计划识别的四字段结构，完全保留每个字段的原调用。

### NeoForge

1.21.1 的 DFU 载入独立模块层。26.x 的 DFU 由应用类加载器加载。实测不能依靠游戏层 Mixin 覆盖 1.21.1 的 DFU，四个 NeoForge 包都选择游戏侧工厂。仅对白名单中两个类的静态初始化和对应构建函数检查调用图、字段种类与顺序、getter、四参数构造函数及外层 validate。1.21.1 使用静态装箱 getter，26.x 使用 record 访问器。

`GameFactory` 截获原 `mapCodec`、四个 `forGetter` 及 `P4.apply`。检查实例、子节点和根身份后，只包装 validate 之前未对外发布的 MapCodec。按已核实的标准 `point` 语义使用 `Decoder.unit(fn)`。原字段、校验、压缩器、键、前缀、编码与诊断输出保持委托。仅合并模式用同一组固定参数读取字段并融合成功结果，因此测量也包含游戏侧代理开销。冷计划或超预算时走原解码器。

## 执行与回退

* 两个 JsonOps 单例和实测的 NbtOps、RegistryOps、NeoForge ConditionalOps 精确类型可执行计划。游戏操作集还需由与模组相同的类加载器定义。1.21.1 Fabric intermediary 名称为 class_2509 与 class_6903。未知操作集在读取字段前旁路，不复制输入，不拆注册表包装器。
* 只接受实现 Function4 的合成隐藏函数类，其公共 curry2 直接继承自 Function4。函数类检查用 ClassValue，不扫描私有闭包。并不推断用户函数无副作用，保留它的原执行时点和次数。实际执行 `curry2().apply(a,b)`，按顺序合并前三个生命周期后再执行剩余函数和生命周期合并。返回值是原类型的 Success，允许原构造函数返回 null。非标准函数、空输入结果值、异常生命周期、错误和 partial 都使用原合并调用。既不取 partial 也不预先求值消息。
* 计划保留五个原始 MapDecoder 和原委托。两种执行器都在读取字段前检查操作集，合并时复用检查结果。独立合并入口仍自行检查操作集。固定 Java 执行器按函数、a、b、c、d 的顺序调用五次 decode。0.1.3 用 findVirtual 查找同一固定执行器，再通过 bindTo 绑定不可变计划。省去首次链接时构建多个高元数组合器的工作。没有每次调用的变长参数数组或反射。invokeExact 的异常按原对象重新抛出，不重试。
* 同一 DFU 类加载器仅共享一个未绑定的 P4 模板，不生成自定义 class 字节。热点门控用每个计划独立的 CAS，成功链接才以 volatile 发布。其他线程可继续原路径。链接失败或预算拒绝后该实例不再重试。时间预算在新链接前检查，单次及并发中的链接可能超出上限。没有全局解码结果缓存、世界引用或负缓存表。
* 诊断汇总中的 FACTORY、FOUR、UNSUPPORTED、NOT_ROOT、RECOGNIZED 对应工厂、四字段调用、白名单外、未返回候选和最终识别数。COLD 包含竞争及已禁用实例的后续调用。OTHER_OPS、BUDGET、LINK_FAILED 分别记录不支持的上下文、预算拒绝和链接失败。LINK_NANOS 为实际累计链接耗时，LINKED 与 EXECUTED 分别计链接成功和执行尝试。MERGED、NON_PLAIN、CUSTOM_FUNCTION、ORIGINAL_COMBINE 分开反映结果合并分支。不同计数有包含关系，不宜直接相加。

## 共存限制

变换前比对受影响方法的完整有效指令和引导实参，遇到可见的重叠 Mixin 目标保守旁路。游戏侧只有全部目标指令通过后才改写。资源指纹不代表运行时所有第三方变换后的字节码。其他加载插件若在本插件之后改写方法，无法保证提前发现。尚未对 FastMapCodec、Fast NBT 和 CodecExtras 做逐包联合实测。遇到不兼容可关闭总开关或移除 JAR。
