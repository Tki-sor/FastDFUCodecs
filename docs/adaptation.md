# DFU 字节码适配记录

## 解析结果与构建检查

使用本地 NeoFormRuntime 的游戏版本清单核对 `libraries` 和游戏 Java 版本。四份清单对应的 DFU 文件 SHA-1 均与 Gradle 本地解析出的文件一致。下表是同一批文件的 SHA-256，构建按完整 JAR 校验。表中四行只说明依赖和字节码检查结果，加载器兼容性需要独立启动验证。

| Minecraft | 游戏 Java | 解析坐标 | JAR SHA-256 |
| --- | --- | --- | --- |
| 1.21.1 | 21 | `com.mojang:datafixerupper:8.0.16` | `ffc138bc2596c291781b0d5e211ccac51f0f2345f27fc2742f335cedf7e2870d` |
| 26.1.2 | 25 | `com.mojang:datafixerupper:9.0.19` | `9653a39cf5c4853cc98628d902dcb23ffeb2755122ecc563bde38c8f60c0b61e` |
| 26.4.1 | 25 | `com.mojang:datafixerupper:11.0.22` | `64f8da47cad7238108239785eaf15368db9e621ce78b2add3eb0a9adb7cd101e` |
| 26.4 | 25 | `com.mojang:datafixerupper:11.0.22` | `64f8da47cad7238108239785eaf15368db9e621ce78b2add3eb0a9adb7cd101e` |

在项目根目录用 PowerShell 执行以下任务。依赖已缓存时可追加 `--offline`。

```powershell
.\gradlew.bat verifyDfu8 verifyDfu9 verifyDfu11
Get-Content .\build\verified\8.0.16\evidence.txt
```

[`Verify.java`](../src/verify/java/dev/fastdfu/verify/Verify.java) 使用 ASM 读取文件，不会主动加载 DFU。检查通过后在 `build/verified/<DFU 版本>/` 生成三份文件。

* `decoder.txt` 是从 `RecordCodecBuilder.Instance.ap4` 的构造调用得到的解码器内部类名，供生成 Mixin 目标使用。
* `classes.properties` 保存各个已检查的 class 资源摘要，键是 JVM 内部类名。正式启动时按 SHA-256 核对这些资源。
* `evidence.txt` 依次记录坐标、文件摘要、方法描述符、调用、字段和 lambda 的实际方法句柄。

未知版本、摘要不符、缺少声明、调用次数或顺序异常会使任务失败。负例测试将 8.0.16 的实际文件传给声明为 11.0.22 的检查器，进程以非零状态退出，空输出目录下未生成适配结果。升级时应先审查新文件的调用图和差分结果，不能只更换摘要。

## 解码与合并语义

1. `create` 和 `mapCodec` 分别调用一次传入的 `Function.apply` 和一次 `build`。前者再取 `MapCodec.codec()`。标准字段由 `Codec.fieldOf(String)` 产生，`MapCodec.forGetter` 委托给 `RecordCodecBuilder.of(Function, MapCodec)`。字段读取使用原始 `MapLike.get(String)`，缺键错误使用延迟求值的消息。
2. `Products.P4.apply(Applicative, Function4)` 先调用 `point`，再由另一个重载按 t1 到 t4 的顺序调用 `ap4`。普通 `point(Object)` 经 `Decoder.unit` 产生 `DataResult.success(value)`，默认生命周期为 experimental。
3. 三个 JAR 中的 `Instance.ap4(App, App, App, App, App)App` 都将五个值解包，通过一个参数为外层实例和五个 builder 的构造方法建立解码器。检查器核对构造参数与解码时字段读取顺序。实际发现的类均为 `RecordCodecBuilder$Instance$7`，编号仅作观察记录。8 和 9 保存外部实例字段，11 对外部实例进行非空检查，不再保存该字段。
4. `decode(DynamicOps, MapLike)DataResult` 先取 `DataResult.instance()`，再依次调用函数节点及四个字段的 `MapDecoder.decode`，五次调用使用同一组参数。末尾恰好一次 `DataResult.Instance.ap4` 和一次 `DataResult.unbox`。各版本都继承 `Applicative.ap4`，而 `DataResult.Instance` 对 `ap2` 和 `ap3` 均已实现成功分支。
5. `Applicative.ap4` 使用 `map(Function4::curry2)` 和两次 `ap2`。8 和 9 的两段 lambda 方法名后缀为 3、2，11 为 0、1。检查器沿实际引导方法参数追踪到 `Function4.apply`，不匹配数字后缀。`Success.map` 保留原 lifecycle。每次成功的 `ap2` 先调用函数，再按函数、左值、右值的顺序执行两次 `Lifecycle.add`。experimental 优先，其次为较早的 deprecated，相同年份保留左值，最后为 stable。
6. `Success` 构造器允许 null，`result()` 却调用 `Optional.of`。合并前不能把空值当作普通成功，也不能自行增加最终构造结果的非空检查。失败、partial 和未经验证的函数都应沿用原合并调用，保留实际五个结果。

## 原版四字段候选的静态覆盖

[`ScanFactories.java`](../src/verify/java/dev/fastdfu/verify/ScanFactories.java) 扫描具名 JAR 的 `net/minecraft/**`。分母统计 `Products.P4.apply` 的静态调用位置，两个重载均计入。分子仅统计紧邻的四组原生 `fieldOf`、常量键和 `forGetter`，随后由同一 builder 调用 `group` 和接收 `Function4` 的 `apply`。原生字段限 BOOL、BYTE、SHORT、INT、LONG、FLOAT、DOUBLE、STRING。工具不会推断局部变量、包装器或其他工厂方法内的结构。结果无法推导调用频率、分配量或实测加速。

| 输入 | 直接候选 / P4 调用位置 | JAR SHA-256 |
| --- | --- | --- |
| 1.21.1 NeoForge 21.1.238，具名开发 JAR | 2 / 81（2.47%） | `cdfe94e8bd6d4fb6a96fc2d78cbf664ce97c2e1a1b98898405678c16b2858d38` |
| 26.1.2 官方客户端 | 2 / 120（1.67%） | `b1b3158572666445eff01e82fad8c7de2e4953db6d354f311730d77a8359d0b0` |
| 26.4.1 官方客户端 | 2 / 119（1.68%） | `32a48281531d930e37901a7dda4bfa945f4ad92cbd3bd00308bfcc63a52809a1` |
| 26.4 官方客户端 | 2 / 119（1.68%） | `14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3` |

四份输入都指向 `net.minecraft.util.valueproviders` 的两个工厂。`ClampedNormalFloat` 依次读取 FLOAT 类型的 mean、deviation、min、max。`ClampedNormalInt` 前两项相同，后两项为 INT 类型的 min_inclusive、max_inclusive。`javap -p -c -s` 确认两者都在 `RecordCodecBuilder.mapCodec` 之外调用 `validate`。1.21.1 公开字段名为 `CODEC`，26.x 为 `MAP_CODEC`，类型都是 `MapCodec`。静态扫描不执行这些工厂，仍需运行时检查真实命中与校验行为。

1.21.1 NeoForge 的开发服务端探针显示，`datafixerupper` 和测试模组由不同加载器及模块层加载。该目标采用 [游戏侧变换](../src/main/java/dev/fastdfu/transform/GamePatch.java)。变换先核对类初始化中工厂和校验器的顺序，再根据 lambda 的真实句柄定位 builder，核对四个原生字段、键顺序、getter、分组、构造器和返回值。1.21.1 使用静态装箱 getter，26.x 使用 record 访问器。四份具名 JAR 的八个工厂分别通过了离线变换和重复变换拒绝检查。

[游戏侧适配器](../src/main/java/dev/fastdfu/GameFactory.java) 只记录这两个调用者可见的节点，核对四个子节点及返回根的对象身份。替换的是校验之前的私有中间对象，原始外层 `validate` 仍会执行。编码、键顺序、压缩器和诊断文本委托给原来的中间 `MapCodec`。该路径无法覆盖其他模组的普通 `RecordCodecBuilder` 声明。

首次 1.21.1 NeoForge 21.1.238 游戏侧接入使用阈值 1。两个工厂合计 3,080 次专用执行，387 次因操作集旁路。每个工厂的受控测试分别对三种操作集做 513 次解析，再各跑一次非法范围测试，恰好解释这 3,080 次执行。核对注册表加载使用的 ConditionalOps 后，把它加入精确类型白名单并保留原 ops。0.1.2 的[复测记录](../game-tests/evidence/1.21.1-plan.txt)使用默认阈值 256，加载数据包时已执行 131 次专用解码，包含主动探针在内共 2,957 次。实际整合包的调用频率仍未知。

以下示例使用本次扫描的缓存布局。其他机器生成的 NeoFormRuntime 中间文件名可能不同，应替换为相应具名 JAR。

```powershell
$cache = Join-Path $HOME '.gradle/caches/neoformruntime'
$mc = Join-Path $cache 'intermediate_results/compiledWithNeoForge_0b2dae1fbc1e5e5e3c44b21bbadfd175d3e3499b_output.jar'
.\gradlew.bat scanFactories "-PmcJar=$mc"
foreach ($v in '26.1.2','26.4.1','26.4') {
    $mc = Join-Path $cache "artifacts/minecraft_${v}_client.jar"
    .\gradlew.bat scanFactories "-PmcJar=$mc"
}
```
