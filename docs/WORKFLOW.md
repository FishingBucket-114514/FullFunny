# 本工作区日常开发 / 导出 / 测试流程（单目标：MC 26.1.2 + NeoForge 26.1.2.71）

> 工作区只有一个目标版本。1.21.1 的源码 / gradle 脚本 / libs 全部备份在
> `G:\McrTest\full_funny-1.21.1-legacy\`，工作区里没有任何 1.21.1 的构建配置。

## 0. 结构

```
src/main/java        26.1.2 源码（153 个 .java）
src/main/resources   26.1.2 资源（pack.mcmeta=101.1、mods.toml 依赖 26.1.2.71、mixin JAVA_25）
libs/                Jade 26.1 / JEI 26.1（compileOnly）
build.gradle         纯 java 插件 + 本地文件 classpath（离线可构建，见 §3）
build2612/           26.1.2 的 classpath jar 与反编译参考源码（别删）
build/libs/          构建产物（Gradle jar 任务输出 → modid-1.0.jar）
dist/26.1.2/         友好命名的发版副本
tools/               编译 / 校验 / 导出脚本
tools/mc2612-deps/   补丁后的 Minecraft jar（编译依赖，**别放 build\* 里**，那个会被当产物清掉）
run/26.1.2/          runClient 的运行目录（mods/saves/logs/config，等价 moddev 的 run/）
.mcreator/setupInfo  buildFileVersion=26.1.2.71
```

## 0.1 工作区版本标记（都是 26.1.2 / 26.1.2.71，改版本时要一起改）

| 位置 | 现在 | 作用 |
| --- | --- | --- |
| `.mcreator/setupInfo` | `buildFileVersion=26.1.2.71` | MCreator 判断工作区用的是哪个生成器 |
| 工作区 JSON（`full_funny`）`.workspaceSettings.currentGenerator` | `neoforge-26.1.2` | MCreator 的生成器 id；改成这个之后它才会按 26.1.2 生成代码 |
| 同上 `.workspaceSettings.version` | `1.2.0` | MCreator 导出命名用；与 `mods.toml` 的 version 保持一致 |
| `.mcreator/generatorGradleCache` | 26.1.2 版（1.34 MB） | 生成器的 gradle/类名缓存，原来还是 1.21.1 的 |
| `build.gradle` | `neoForge 26.1.2.71` + Java 25 | 当前离线可用版（备份 `tools/build.gradle.offline`） |
| `src/main/resources/META-INF/neoforge.mods.toml` | `[26.1.2.71,)` / `[26.1.2]` | 运行期依赖声明 |
| `src/main/resources/pack.mcmeta` | `101.1` | 资源包格式 |
| `src/main/resources/full_funny.mixins.json` | `JAVA_25`，14 个 mixin | mixin 配置 |
| `.idea/modules/full_funny.main.iml` | `minecraftVersion=26.1.2`、`platformVersion=26.1.2.71` | IDEA 的 Minecraft 插件识别 |
| `libs/` | Jade 26.1 / JEI 26.1 | 编译期兼容层 |

⚠️ 第一次用 MCreator（26.1.2 生成器）打开这个工作区时，它可能会把所有「它管理的文件」重新生成一遍
（`init/**`、方块/物品类、procedure、`build.gradle`、`mods.toml`）。动手前建议先备份整个工作区
（例如 `Copy-Item -Recurse src G:\McrTest\full_funny-src-backup`），再让它生成。

## 1. 在 IDEA 里改代码 + 出 jar（推荐）

1. **先同步一次 Gradle**：右侧 Gradle 工具窗口 → 「Reload Gradle Project」（或右上角出现的 Sync 提示）。
   之后 IDEA 就有完整补全/跳转（classpath 是本机 NeoForge 26.1.2.71，和运行期一致）。
2. **出 jar**，两种点法：
   - 右上角运行配置下拉里选 **「导出 26.1.2 jar」**（已随工程提供，等价于 `gradlew --offline export`）；
   - 或 Gradle 工具窗口 → `full_funny` → `Tasks` → `build` → 双击 **`jar`**（只打包）或 **`build`**。
3. 产物：
   - `build\libs\modid-1.0.jar` —— MCreator 生成器的默认命名（MCreator 的导出步骤认这个名字）；
   - 用「导出 26.1.2 jar」/ `export` 任务时，另存一份友好命名到
     `dist\26.1.2\[妙趣横生]full_funny-v<版本>-MC26.1.2-NeoForge26.1.2.71+.jar`；
   - `runClient` 前的 `installModJar` 也用友好命名装进实例的 `mods\`。

> 注意：IDEA 自己的「Build → Build Project」只编译 class，不打包；要 jar 请用上面两条。

## 1.5 在 IDEA 里启动 26.1.2 游戏测试

本工作区没有 moddev，所以没有它的 `runClient`；`build.gradle` 里用 `JavaExec` 复刻了启动器的行为
（读 `F:\MC\.minecraft\versions\26.1.2-NeoForge_26.1.2.71` 的版本 json，只用它当「运行库 + 版本元数据」，
代入 `${classpath}` / `${natives_directory}` / `--fml.*` 等参数）。

| 任务 | 作用 |
| --- | --- |
| `runClient` | 启动 MC 26.1.2 + NeoForge 26.1.2.71 客户端。**运行目录 = 工作区内的 `run\26.1.2`**（等价 moddev 的 `run/`：自带的 mods / saves / logs / config 都在工作区里），启动前 `installModJar` 会把最新 jar 装进 `run\26.1.2\mods\` |
| `installModJar` | 只把 jar 装进运行目录的 `mods\`（会清掉旧的同 modid jar） |
| `jar` | 打包到 `build\libs\modid-1.0.jar`（= 你截图里第三行 `full_funny [jar]`） |

IDEA 里怎么点：

1. 右上角运行配置选 **「26.1.2 客户端（工作区 run\26.1.2）」**（已随工程提供），**Run 或 Debug 都行**；
2. 或 Gradle 工具窗口 → `Tasks` → `neoforge` → `runClient`，双击运行 / 右键 Debug；
3. 出包：`Tasks` → `build` → `jar`（或运行配置「导出 26.1.2 jar」，会另存一份到 `dist\26.1.2\`）。

命令行等价：`gradlew --offline runClient`。

想拿你自己的整合包实例来测（沿用它的 mods / saves / 光影，而不是干净的 `run\26.1.2`）：

```powershell
gradlew --offline runClient -PdevGameDir=F:/MC/.minecraft/versions/26.1.2-NeoForge_26.1.2.71
```

（运行库、natives、assets 始终取自 `F:\MC\.minecraft`——那是机器级的东西，和 moddev 用 Gradle 缓存一个道理；
`run\26.1.2` 只放存档/日志/配置/模组。）

⚠️ 三个坑（都已在 `build.gradle` 里处理好，改启动逻辑时别踩回去）：

1. **classpath 只能放框架库**（版本 json 的 `libraries`）。放进 Minecraft / NeoForge 的 jar 会让 FML
   判定成「合并的 dev jar」，报 `NeoForge dev environment Minecraft jar does not have a Minecraft-Dists attribute`。
   PROD 模式下 FML 自己按 `-DlibraryDirectory` + `--fml.mcVersion/--fml.neoForgeVersion/--fml.neoFormVersion`
   从 libraries 目录加载补丁后的 Minecraft 与 NeoForge。
2. **干净的运行目录不要放在工程根下**（例如 `runXXX`）：里面若有 `build/` 之类，FML 会按 dev 环境处理。
   放在工程外面（如 `G:\McrTest\full_funny-dev-run`）。
3. **游戏开着时 `installModJar` 会主动报错**（jar 被占用）：先关游戏再 Run。

`runClient` 还额外塞了两个**只有测试启动器才有**的 JVM 开关（不影响分发的 jar）：

- `-Dcustomskinloader.ignorePatchFailure=true`：CustomSkinLoader 的 CoreMod 补丁在非官方启动路径下经常
  匹配不到字节码，原本会 `IllegalStateException: Patch 'customskinloader:skin-manager-patch' ...
  did not modify any bytecode` 直接把客户端打崩；加这个参数后只降级成 WARN（皮肤补丁失效，不影响本模组）。
  日志里出现一批 `Patch 'customskinloader:…' matched protocol …` 的 WARN 属正常现象。
- `-Dminecraft.api.env=custom`：离线假 token 下 Realms/会话服务会刷 `Status: 429`，属噪声。

## 2. 命令行等价

```powershell
cd G:\McrTest\full_funny
.\gradlew.bat --offline build                 # -> build\libs\*.jar
.\gradlew.bat --offline export                # -> build\libs + dist\26.1.2
.\gradlew.bat --offline runClient             # 直接开游戏（带最新 jar）
pwsh -File tools\export_2612.ps1              # 同上导出，可加 -Deploy 部署进测试实例
build\libs\导出26.1.2.cmd                     # 双击版（等价于上一行）
python tools/mc2612.py check --tag dev        # 只编译（6 秒，快速回路）
pwsh -File tools\verify_2612.ps1              # 全量校验：编译 + mixin + 事件 + 物品模型 + 网络包 + jar
```

`tools\export_2612.ps1` 默认走 Gradle；万一 Gradle 环境有问题，加 `-Python` 走 javac 直编
（产物内容与 Gradle 版逐条相同，只是少了 `mcreator.gradle` 的模型补标记那一步）。

## 3. 为什么 Gradle 能离线跑

`build.gradle` **没有**用 `net.neoforged.moddev`（它必须访问 `maven.neoforged.net`，本机连不上），
而是纯 `java` 插件 + 本地文件 classpath：

- `build2612/minecraft-patched-26.1.2.71-merged.jar` —— 补丁后的 Minecraft 类（编译用）
- `F:\MC\.minecraft\libraries\...` —— 版本 json 里列出的全部运行库
- `F:\MC\.minecraft\libraries\net\neoforged\neoforge\26.1.2.71\*.jar` —— NeoForge 自己的类
- `libs/*.jar` —— Jade / JEI

所以 `gradlew build` / IDEA 的 Gradle 构建都**不需要联网**。

⚠️ **MCreator 的「导出」按钮仍然不可用**：它会按 26.1.2 生成器重新生成 `build.gradle`（moddev 版），
然后卡在解析 `net.neoforged:neoforge:26.1.2.71`。如果真被重新生成了，把
`tools/build.gradle.offline` 拷回 `build.gradle` 即可恢复（`gradle.properties` / `settings.gradle` 不用动）。

## 4. 常见改动

| 改动 | 注意 |
| --- | --- |
| 普通逻辑 / 数值 / 文本 / 配方 | 直接改 `src/main`，`python tools/mc2612.py check` 过就行 |
| 新增物品 / 方块 / 实体 / 界面 | 26.1.2 写法：`Identifier`（不是 ResourceLocation）、`registerBlock/registerItem`（`Properties#setId`）、`InteractionResult`、实体渲染器 `EntityRenderer<T,S>` |
| 新增物品 | **必须**加 `assets/full_funny/items/<id>.json`，否则图标空白且不报错（`verify_items.py` 会查） |
| 新增 mixin | 硬规则：① 接口型 mixin 只能注入**接口**，注入类会 `@Mixin target type mismatch` 直接崩；② `@Inject` 的 `method` 写全描述符且目标必须真实存在。改完跑 `python tools/verify_mixins.py` |
| 新增事件监听 | `@SubscribeEvent` 方法必须 `public static`，参数必须是**具体事件类**。26.1.2 里 `RenderLevelStageEvent`、`ClientTickEvent` 等改成了「抽象基类 + 阶段子类」，监听抽象基类会崩：`Cannot register listeners for abstract class ... Register a listener to one of its subclasses instead!`。改完跑 `python tools/verify_events.py` |
| 新增网络包 | 必须**同时**给两个方向挂处理器：`playBidirectional(type, codec, clientHandler, serverHandler)`；只给一个 handler 会得到「clientbound 但无客户端处理器」的注册结果，启动崩 `Some clientbound payloads are missing client-side handlers`。改完跑 `pwsh -File tools\verify_payloads.ps1` |
| 自发光物品模型（custom ItemModel） | 世界的自发光面用 NeoForgeRenderTypes.getItemTranslucentUnlit(atlas)，但它的 RenderType 带 **OutputTarget.ITEM_ENTITY_TARGET（3D 掉落物目标）**，在 GUI（2D 渲染状态）里不会被合成 → 物品图标会「缺一块 / 像被挡住」。做法：给 ItemDisplayContext.GUI 单独准备一份 quad 列表，只改 lightEmission=15 / shade=false，**RenderType 沿用原版**（三个 ItemRenderer 都是这个模式） |
| 新增资源 | 物品定义在 `items/`、`pack.mcmeta` 用 `min_format/max_format: 101.1`、mixin 配 `JAVA_25` |
| 改版本号 | 只改 `src/main/resources/META-INF/neoforge.mods.toml` 的 `version`（jar 名、mods.toml 都跟着走） |
| 改 jar 名前缀 | `gradlew -PnamePrefix=你的前缀 jar`，默认 `妙趣横生` |
| 物品图标比槽位大（GUI 里被裁掉一块） | 26.1.2 的 GUI 按 `ClientItem.Properties#oversizedInGui` 决定走「16×16 裁剪」还是「超大物品 PiP」。字段必须写在 `items/<id>.json` 的**顶层**：`"oversized_in_gui": true`；写成 `{"properties": {"oversized_in_gui": true}}` 会被**静默忽略**（`Properties.MAP_CODEC` 在 `ClientItem.CODEC` 的 group 里是内联的）。验证用 `tools\probe\ProbeClientItem.java` |
| 自发光物品在 GUI 边缘被切掉 1 像素 | PiP 矩形是整像素（`floor(aabb.maxY*16)` / `ceil(size*16)`），模型顶点不在像素格上时最上面会被切。用法：`extents` 用 `ItemModelExtents.computePadded(quads)`（每边外扩 0.09 格 ≈ 1.44px），它会经 `getModelBoundingBox()` 进入 `calculateOversizedItemBounds()` |
| **GUI 文字整块不见了** | 26.1.2 的 `GuiGraphicsExtractor#text(...)` 第一句是 `if (ARGB.alpha(color) != 0)` —— 传 `0xFFFFFF` / `0xAAAAAA` 这种 **alpha=0 的 6 位色会被静默丢弃**，整块文字一个字都不画。颜色一律写 8 位 ARGB（`0xFFFFFFFF` / `0xFFAAAAAA`）。跑 `python tools/verify_text_colors.py` 检查 |
| 玩家可见文字 | **一律进语言文件** `assets/full_funny/lang/{zh_cn,en_us}.json`，代码里用 `Component.translatable("key")`；不要 `Component.literal("中文")`，否则切语言还是中文 |
| 旋风发射器地图上的生物 | 地图只列 LivingEntity，已按 isInvisible() || isInvisibleTo(玩家) 过滤隐身生物（WhirlwindLauncherScreen#isHiddenOnMap）；浮空/露天过滤是按需求关掉的（洞里也显示） |

## 5. MCreator 重新生成之后

1. 检查 `build.gradle` 是否变回 moddev 版 → 变了就 `Copy-Item tools\build.gradle.offline build.gradle -Force`。
2. `python tools/mc2612.py check` 确认编译。
3. `python tools/verify_mixins.py` + `python tools/verify_events.py` + `pwsh -File tools\verify_payloads.ps1`
   确认三类「编译期查不出、启动才崩」的注册没被改坏。
4. `gradlew --offline build` 或 IDEA 里出 jar；`gradlew --offline runClient` 开游戏验。

## 6. 实机崩溃怎么排

1. 看 `latest.log`：
   ```powershell
   Select-String -Path 'F:\MC\.minecraft\versions\26.1.2-NeoForge_26.1.2.71\logs\latest.log' -Pattern 'full_funny|Mixin|Shader|Exception|ERROR' | Select-Object -Last 40
   ```
2. mixin 相关 → `python tools/verify_mixins.py`（目标类存在、接口/类类型匹配、注入方法描述符、`@Shadow` 字段、`@Accessor/@Invoker` 成员）。
3. 事件监听相关 → `python tools/verify_events.py`（参数个数、`public static`、事件类存在、**不是抽象事件类**）。
4. 物品/模型相关 → `python tools/verify_items.py`（items → models 链、自定义 ItemModel 类型是否已注册）。
5. 网络包相关 → `pwsh -File tools\verify_payloads.ps1`（跑一遍全部 payload 注册，按 NeoForge 规则校验客户端处理器）。
6. 着色器 / 管线相关 → 只能靠日志（`ShaderManager` 报错会直接崩），属实机才能暴露的部分。
