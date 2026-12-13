# 26.1.2 实机运行验证（2026-11-17）

> 这份文件记录**真的把客户端跑起来**的结果，用来补上交接文档里「没有启动过 26.1.2 客户端」的空白。
> 交接/流程仍看 [PORT-26.1.2-STATUS.md](PORT-26.1.2-STATUS.md) 与 [WORKFLOW.md](WORKFLOW.md)。

## 1. 结论

用 `dist\26.1.2\[妙趣横生]full_funny-v1.2.0-MC26.1.2-NeoForge26.1.2.71+.jar`（838,629 字节，2026-11-17 13:10 构建）
在**装了完整整合包**的实例上实测：

| 项目 | 结果 |
| --- | --- |
| 启动到主菜单 | ✅ 约 35 秒，无崩溃 |
| 进入存档（`--quickPlaySingleplayer`） | ✅ 世界加载、方块/实体/物品模型渲染正常 |
| `full_funny` 自身异常 | 0 条 |
| mixin / 事件监听 / 网络包注册 | 全部通过（无 `MixinApplyError`、无 `abstract class`、无 `missing handlers`） |

测试实例里同时装着 Iris、Sodium、ETF、EMF、Jade、JEI、CustomSkinLoader、waveycapes 等，
也就是说**不是靠「先卸掉别的 mod」才跑起来的**。

## 2. 启动方式（离线、可复现）

用实例自带的版本 json 拼 classpath，直接跑 NeoForge 的启动主类：

```
G:\java 25\bin\java.exe -Xmx4G \
  --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED \
  -Djava.library.path=<实例>-natives -Djna.tmpdir=<实例>-natives \
  -Dorg.lwjgl.system.SharedLibraryExtractPath=<实例>-natives \
  -Dio.netty.native.workdir=<实例>-natives \
  -DlibraryDirectory=F:\MC\.minecraft\libraries \
  -cp "<实例>\26.1.2-NeoForge_26.1.2.71.jar;<版本 json 里全部 libraries>" \
  --add-opens java.base/java.lang.invoke=ALL-UNNAMED \
  --add-exports jdk.naming.dns/com.sun.jndi.dns=java.naming \
  net.neoforged.fml.startup.Client \
  --username <名字> --version 26.1.2-NeoForge_26.1.2.71 --gameDir <实例> \
  --assetsDir F:\MC\.minecraft\assets --assetIndex 30 \
  --uuid 00000000000000000000000000000000 --accessToken 0 --clientId 0 --xuid 0 \
  --versionType release \
  --fml.neoForgeVersion 26.1.2.71 --fml.mcVersion 26.1.2 --fml.neoFormVersion 1 \
  [--quickPlaySingleplayer <存档目录名>]
```

离线账号只能进单人存档；日志里的 `Realms` / `Failed to fetch user properties` 是离线登录的正常噪声。

## 3. 日志里与模组相关的条目

| 日志 | 判断 |
| --- | --- |
| `[snw-outline] render pipeline registered ... full_funny:pipeline/supernova_edge` | 自定义管线注册成功 |
| `[snw-outline] pipeline modifier registered ... full_funny:supernova_capture` | 描边捕获管线注册成功 |
| `[snw-outline] Iris API resolved ... (shadowPass=true)` | 与 Iris 共存时走的是 Iris 分支，没有崩 |
| `[gan-item] 自检：Light（tintindex>=0，可发光）24 面 / 共 24 面` | 星界铁砧自发光面全中 |
| `[whirlwind_launcher] ... self-check` | 发射器寻路 / 爬坡 / 着地 / 染色等自检在服务端线程跑完 |
| `[full_funny] config screen registered` / `common config loaded` | 配置页与配置读取正常 |
| `Missing textures in model full_funny:item/ice_item: full_funny:item/ice` | ⚠️ 旧版遗留：没有注册 `ice` 物品，`items/ice_item.json` + `models/item/ice_item.json` 是孤儿资源，只有一次性警告，不影响运行（想清掉可以直接删这两个 JSON） |
| `neoforge:pipeline/item_*_unlit ... does not use sampler Sampler2` | NeoForge 自己的 unlit 管线在加载自定义 ItemModel 时的通用警告，非本模组崩溃点 |

## 4. 导出 / 校验（本机可直接用的命令）

Windows 自带的是 PowerShell 5.1，没有 `pwsh`，所以文档里的 `pwsh -File ...` 请换成
`powershell -NoProfile -ExecutionPolicy Bypass -File ...`。

```powershell
cd G:\McrTest\full_funny

# 全量校验：javac + mixin + 事件监听 + 物品模型链 + 网络包客户端处理器 + jar
powershell -NoProfile -ExecutionPolicy Bypass -File tools\verify_2612.ps1

# 只出 jar（build\libs + dist\26.1.2）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\export_2612.ps1

# 出 jar 并部署进测试实例 mods\
powershell -NoProfile -ExecutionPolicy Bypass -File tools\export_2612.ps1 -Deploy

# 不想走 Gradle 时
powershell -NoProfile -ExecutionPolicy Bypass -File tools\export_2612.ps1 -Python
```

> **`tools\*.ps1` 已存成 UTF-8 with BOM。** 这不是格式偏好：无 BOM 的 UTF-8 会被
> Windows PowerShell 5.1 当 GBK 解码，中文注释可能吞掉后面的换行，导致脚本行号错位、
> 报 `在“*”运算符后面必须提供一个值表达式` 这类假语法错误。以后编辑这些脚本请保留 BOM。

## 5. 还没覆盖到的

- 没有用鼠标实际操作物品/界面（只验证了启动、进世界、注册与渲染链路）。
  首次发布前建议手动过一遍：三个自发光物品的外形 → 星界铁砧 → 旋风发射器放置/驾驶 →
  巨锤标记描边 → 黑洞粒子/拉拽 → 四个界面。
- 自定义 GLSL 只经过真实启动 + 一帧渲染，没有逐场景压测。
