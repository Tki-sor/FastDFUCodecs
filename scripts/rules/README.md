# ATM10 游戏规则的独立检查

`Check-RuleWrite.ps1` 在测试夹具中核对字节码保护、并发插入、重复键、回退和有界遍历。`Build-RuleProbe.ps1` 另外为 ATM10 客户端准备一次只读检查。两者均不改变待测模组。普通玩家无需安装这里的任何文件。

## 检查对象

部分模组在后台线程注册游戏规则。此检查器在标题画面打开世界之前读取一次规则表，严格限制图遍历的节点数，核对父子关系、红黑树约束、实际节点数、规则键顺序和三条暮色森林规则。第二次读取还要返回完全相同的对象引用和相同的数量。日志只输出结果、条目数、三条规则的位掩码及有序规则 ID 的 SHA-256。拒绝或无法读取时，终止该诊断副本的测试。检查无法保证之后没有写入，也不能证明所有模组都正确注册。

独立的 `fastdfu.rulescan` 模块只在诊断 JVM 中得到 `java.util` 的反射访问权。正式测速使用标准探针，不带这个模块和额外参数。若使用 `-RuleWritesOff`，仅在独立副本测试，避免打开存档。

## 如何在本地运行

在项目根目录启动 PowerShell 7。先按[构建说明](../../README.md)准备 JDK 和 1.21.1 的 NeoForge 测试依赖。下例中的 `$Instance` 是已下载整合包的实例目录，`$World` 是要复制的存档文件夹名，`$Scratch` 是游戏目录外的临时目录。请为每次诊断使用新名称和新的游戏副本。

~~~powershell
$ModDev = (Get-Item 'game-tests/build/1.21.1-neoforge/moddev').FullName
$Mod = (Get-Item 'build/libs/fastdfucodecs-0.1.10-experimental+1.21.1-neoforge.jar').FullName
$Name = [guid]::NewGuid().ToString('N')
& ./scripts/rules/Build-RuleProbe.ps1 -Name $Name -Java21 $Jdk21 -Java25 $Jdk25 -ModDev $ModDev -ModJar $Mod
$Game = Join-Path $Scratch $Name
& ./scripts/Copy-AtmTrial.ps1 -Instance $Instance -Destination $Game -Save $World
& ./scripts/Atm-Arguments.ps1 -Instance $Instance -GameDir $Game -OutputFile "$Game/launch.args"
& "./build/rule-probes/$Name/scripts/Run.ps1" -JavaHome $Jdk25 -GameDir $Game -Version 0.1.10 -Round 1
~~~

默认只到标题菜单，完成检查即退出。若需独立复核进档和重载，在对**新副本**运行最后一条命令时同时指定 `-World -Record -VerifyModels -VerifyTooltips -VerifyPackPaths`。使用 `-Version none` 可以核对未安装的情况。要检查 0.1.9，需要在构建诊断探针时用 `-LegacyJar` 传入原版 0.1.9 JAR。请勿公开临时游戏目录、启动参数或完整日志。
