# 26.1.2 移植现状（交接说明）

> **2026-11-17 更新：工作区已切换为单目标 26.1.2 工程。**
> 26.1.2 代码并入 `src/main`，1.21.1 版整体备份到 `G:\McrTest\full_funny-1.21.1-legacy\`。
> 日常操作（怎么改、怎么导出、怎么排错）见 [WORKFLOW.md](WORKFLOW.md)；本文件保留移植过程与实测记录。

日期：2026-11-17。对应 NeoForge `26.1.2.71` / MC `26.1.2` / Java 25。

## 1. 结论

工作区现在**只有一个目标版本**（26.1.2）：

| 目标 | 源码 | 构建方式 | 产物 |
| --- | --- | --- | --- |
| MC 26.1.2 + NeoForge 26.1.2.71 | `src/main/java` + `src/main/resources` | `python tools/mc2612.py build`（`tools\export_2612.ps1` 封装） | `dist\26.1.2\[妙趣横生]full_funny-v<版本>-MC26.1.2-NeoForge26.1.2.71+.jar` |
| MC 1.21.1（已停用，仅备份） | `G:\McrTest\full_funny-1.21.1-legacy\src\main` | 备份里有当时的 gradle 脚本与 libs | 不再构建 |

- 26.1.2 的 Java 源 152 个文件，资源 87 个文件。
- 26.1.2 jar：845,444 字节（含 mixin 修复后的版本）。
- 已部署到测试实例：`F:\MC\.minecraft\versions\26.1.2-NeoForge_26.1.2.71\mods\[妙趣横生]full_funny-v1.2.0-MC26.1.2-NeoForge26.1.2.71+.jar`。
- ⚠️ `gradlew build` / MCreator 的导出按钮在本机不可用：`maven.neoforged.net` 不可达，Gradle 解析不到
  `net.neoforged:neoforge:26.1.2.71`（本机只有 universal，没有 userdev，无法用本地仓库顶替）。

## 2. 常用命令

```powershell
cd G:\McrTest\full_funny

# 26.1.2：只编译（约 7 秒，快速回路）
python tools/mc2612.py check --tag mine

# 26.1.2：编译 + 打包（+ 可选部署到测试实例）
python tools/mc2612.py build
python tools/mc2612.py build --deploy

# 一键全量校验：编译 + mixin 目标校验 + 物品模型链 + 1.21.1 构建
pwsh -File tools\verify_2612.ps1
pwsh -File tools\verify_2612.ps1 -Deploy

# 1.21.1（旧版导出，必须一直保持绿色）
$env:JAVA_HOME='G:\MCreator\jdk'
$env:GRADLE_USER_HOME='C:\Users\Administrator\.mcreator\gradle'
.\gradlew.bat --offline build
```

26.1.2 的 classpath 完全来自本机已有资源，**不需要联网**：`build2612/minecraft-patched-26.1.2.71-merged.jar`（MC 26.1.2 补丁后的类，从 `G:\McrTest\26.2test` 拷来）、`F:\MC\.minecraft\libraries` 里的 NeoForge 26.1.2.71 与全部运行库、`libs/Jade-26.1-NeoForge-26.1.8.jar`、`libs/jei-26.1.2-neoforge-29.16.0.47.jar`。
（`maven.neoforged.net` 在本机是连不上的，所以没有走 Gradle + moddev 的原生 26.1.2 构建。）

## 3. 已经验证过的（都是静态验证，命令见上）

1. **编译**：全量 156 个源文件对 MC 26.1.2 + NeoForge 26.1.2.71 + Java 25，`javac exit=0`。
2. **mixin**：`tools/verify_mixins.py` 逐个校验 17 个 mixin —— 目标类存在、`@Inject(method="名(描述符)")` 的方法在目标类（或其父类）真实存在、`@Shadow` 字段存在、`@At(target="L...;...")` 指向的方法存在。全部通过。
3. **资源**：`pack.mcmeta` = `101.1`；`neoforge.mods.toml` 用 `loaderVersion="[4,)"` + 依赖 `[26.1.2.71,)` / `[26.1.2]`；6 个 `assets/full_funny/items/*.json` 全部指向存在的模型，三个自定义 `ItemModel` 类型（`*_emissive`）与 Java 注册名一致；26 个 JSON 全部通过严格解析。
4. **1.21.1**：`clean build` 通过（`build/libs/modid-1.0.jar`，820,926 字节），旧版导出没有被破坏；`src/main/**` 全程零改动。

## 4. 没有验证的（重要）

- **没有启动过 26.1.2 客户端**：本环境起不了图形客户端，所以「能不能进游戏、画面对不对」没有实测。
- **自定义 GLSL 只做过逐行审读**，没经过 GL 编译：`supernova_edge` / `supernova_outline` 的 `#moj_import`、std140 UBO、`gl_FragDepth` 等若写错，症状是资源重载/首帧崩溃（不是静默）。
- **测试实例里装着 Iris + Sodium + ETF/EFM 等**，自定义 RenderPipeline 在这些 mod 同时存在时的表现未验证；这是首次进游戏最可能出问题的一环。

## 5. 与 1.21.1 版的行为差异（诚实清单）

绝大多数是 API 强制换实现、视觉/数值等价；下面这些是**能被感知**或**语义确实变了**的：

1. **游戏规则改名**：`blackHoleAffectsPlayers` → `black_hole_affects_players`、`DoseHoleGrow` → `dose_hole_grow`（26.1.2 的 Identifier 不允许驼峰）。翻译键随之变化（已补 `assets/full_funny_gamerules/lang/*`）。老存档里手改过的规则值不会再被读到（默认都是 true）。
2. **游戏规则注册时机**：从 mod 构造阶段改到 `RegisterEvent`（注册表在 Bootstrap 后已冻结）。
3. **内嵌物品不再"透冰可见"**（`IceSubBlockRenderer.SEE_THROUGH_ICE`）：26.1.2 把深度测试固化进 `RenderPipeline`，物品渲染路径没有深度开关。常量保留、行为退化为普通绘制。
4. **物品自发光改了机制**：BEWLR（`BlockEntityWithoutLevelRenderer`）没了，三个物品改用自定义 `ItemModel` + 逐面 `MaterialInfo` 换成 NeoForge 的 unlit 管线。`tintindex` 标记 Light 面的机制不变；唯一差别是高亮那一趟现在会写深度（1.21.1 不写）。
5. **描边（超新星巨锤标记）换了算法但保留了效果**：不再是"8 个偏移几何副本"，改为"原版 outline 通道捕获剪影 + 全屏三角形里八方向回流"，像素集合与遮挡语义等价；差异：重叠月牙处 alpha 是单次 240/255；名字牌不再进剪影；标记生物每帧多一次 `extractEntity`。
6. **屏幕 z 层序 → 提交层序**（`nextStratum()`）：地图头像改用 PIP 纹理；地形绘制按列分 stratum（否则 6k+ 矩形同层是 O(n²)）。视觉层级逐处对照过旧 z 值。
7. **驾驶时的移动输入清零**改成"驾驶期间替换 `player.input`"（26.1.2 的 `moveVector` 是 protected 且无 setter）。
8. **风叶移动动画**少了 1 刻的插值（26.1.2 的 `Entity` 没有 `walkDistO`）。
9. **`Item#verifyComponentsAfterLoad` / `Item#getDrinkingSound` / `Recipe#canCraftInDimensions` / `Entity#getBoundingBoxForCulling`** 在 26.1.2 被删：前三个做删除 + 注释说明（无等价 API；饮用音效原本返回 EMPTY 即静音，行为等价）；剔除盒改由渲染器 override（已实现）。
10. **JEI 配方背景**从 `getBackground()` 挪到 `createRecipeExtras()`（原本就是空白占位，视觉一致）。
11. **`ShaderStateShardAccessor` 不再是 mixin**（目标类不存在，1.21.1 时也未被使用）。
12. **按键分类 id** 变成 `key.category.full_funny.full_funny`（已补语言键）。

## 6. 建议的首次实测顺序

1. 只带本模组启动一次 26.1.2 实例（先把 `mods` 里的 Iris/Sodium 挪走），看 `latest.log` 有没有 mixin 失败 / 着色器编译错误 / `Item id not set` / `Block id not set`。
2. 能进游戏后，按顺序看：物品栏里 3 个自发光物品的外观 → 放置星界铁砧（方块 id 与朝向）→ 合成旋风发射器并放置（实体渲染）→ 巨锤标记生物出描边 → 黑洞（粒子/吸引/天气/玩家拉拽）→ 4 个界面（发射器地图 GUI、铁砧容器、分组编辑、配置页）→ 缩放与控制分类名。
3. 再一个个把 Iris / Sodium / ETF 加回来，重点看描边和黑洞。

## 7. 已知后续可做项

- `IceSubBlockRenderer` 若要恢复"透冰"，需要绕开 `ItemStackRenderState` 自己提交四边形。
- 风叶动画要恢复刻边界插值，需在实体侧补一个 `moveDistO`。
- `SupernovaGroupScreen` 色盘是 8200 个 render state/帧，属历史写法，可烘一张动态纹理优化。
- 2 个自定义管线目前走"首次绘制时惰性编译"，可改到 `RegisterRenderPipelinesEvent` 里注册以获得启动期 fail-fast。

## 8. 实机问题记录（按出现顺序）

首测（2026-11-17）报的第一个运行时错误，以及修法：

**崩溃 #1 — mixin 接口注入到类（PREPARE 阶段）**

```
MixinApplyError: Mixin [full_funny.mixins.json:CompositeStateTextureAccessor ...] FAILED during PREPARE
Caused by: InvalidMixinException: @Mixin target type mismatch:
    net.minecraft.client.renderer.rendertype.RenderSetup is not an interface
```

- 原因：`CompositeStateTextureAccessor` / `TextureStateShardInvoker` / `RenderTypeCompositeInvoker` 三个是
  **interface 型 mixin**，却注入了类（`RenderSetup`、`RenderSetup$TextureBinding`、`RenderType`）。
  Mixin 0.8.7 的 `SubType.Interface` 要求目标必须是接口（1.21.1 用的 mixin 0.8.5 没有这条校验，所以旧版能跑）。
- 处理：这三个 accessor 只服务旧描边算法的"取 RenderType 贴图"逻辑，26.1.2 的描边已改成
  "原版 outline 通道捕获 + 全屏八方向回流"，**26.1.2 侧没有任何代码再用它们** → 删掉，并从
  `full_funny.mixins.json` 移除条目；同时在 `tools/mc2612.py` 的 `SKIP_SOURCES` 里排除它们
  （overlay 是"同名覆盖"语义，光删文件会退回 `src/main` 的 1.21.1 版）。
- 防复发：`tools/verify_mixins.py` 新增两条规则——① interface mixin 的目标必须是 interface；
  ② `@Accessor("x")` / `@Invoker("x")` 指名的字段/方法必须存在。现在 14 个 mixin 全过。
- 顺带修：`mc2612.py --deploy` 与 `export_both.ps1` 部署前会清掉实例里其它 `*full_funny*.jar`，
  避免同 modid 两份同时加载（那本身也会崩）。

**崩溃 #2 — `@SubscribeEvent` 注册到抽象事件类**

```
Cannot register listeners for abstract class
net.neoforged.neoforge.client.event.RenderLevelStageEvent.
Register a listener to one of its subclasses instead!
```

- 原因：26.1.2 把 `RenderLevelStageEvent` 改成「抽象基类 + 每阶段子类」，总线拒绝在基类上注册；
  移植版沿用了 1.21.1 的「参数用基类 + instanceof 过滤」写法 → 编译通过、启动崩。
- 处理：两个监听器参数改成 `RenderLevelStageEvent.AfterOpaqueBlocks` / `.AfterLevel`，去掉 instanceof。
  `RenderUtils` 的 `renderCustomSun/Moon/Skybox` 只是工具方法（非监听器），参数继续用基类。
- 防复发：新增 `tools/verify_events.py`（校验参数个数 / `public static` / 事件类存在 / 非抽象），
  已接入 `verify_2612.ps1` 第 3 步；当前 108 个监听器全部通过。
- 顺带核实：`@EventBusSubscriber` 在 26.1.2 无 `bus` 属性，FML 按 `IModBusEvent` 自动分流；
  手动注册的 4 处事件类都是具体类。

**崩溃 #3 — clientbound payload 缺客户端处理器**

```
Some clientbound payloads are missing client-side handlers: [full_funny:guistate_update]
```

- 原因：`guistate_update` 走 MCreator 1.21.1 的间接注册链（`FMLCommonSetupEvent` 先填
  `FullFunnyMod.MESSAGES`，再由 `RegisterPayloadHandlersEvent` 里的 `registerNetworking` 统一注册）。
  这条链依赖事件先后，26.1.2 下注册结果缺客户端处理器，`ClientNetworkRegistry.setup()` 严格校验后抛错。
- 处理：拆掉间接链。`MenuStateUpdateMessage` 自己在 `RegisterPayloadHandlersEvent` 里
  `playBidirectional(TYPE, CODEC, h, h)`；`FullFunnyMod` 删除 `MESSAGES`/`addNetworkMessage`/`registerNetworking`。
- 防复发：新增 `tools/probe/ProbePayloads.java` + `tools/verify_payloads.ps1`（离线跑全部 payload 注册，
  按 NeoForge 同一条规则判定客户端处理器是否齐全），已接入 `verify_2612.ps1`。
  当前 9 个包 / 4 个 clientbound / 缺处理器 0 → PASS。
