# full_funny：1.21.1 → 26.1.2 移植手册（历史记录）

> **状态（2026-11-17）**：工作区已经合并成**单目标 26.1.2 工程**。
> 本文里的「src/main 是 1.21.1、src/mc2612 是补丁层」这套 overlay 结构已经不存在：
> 26.1.2 代码已并入 src/main，1.21.1 版整体备份在 G:\McrTest\full_funny-1.21.1-legacy\。
> 本文件现在只作为**移植事实手册**保留（API 变化清单、验证方法），日常操作看 [WORKFLOW.md](WORKFLOW.md)。

> 本文件讲的是移植本身的事实（目录约定、API 变化、验证方法），那份讲流程。

目标：工作区同时能产出

| 目标 | 组合 | 产物 |
| --- | --- | --- |
| 旧版（必须一直可用） | MC 1.21.1 + NeoForge 21.1.216 | `gradlew build` → `build/libs/modid-1.0.jar` |
| 新版 | MC 26.1.2 + NeoForge 26.1.2.71 | `python tools/mc2612.py build` → `build2612/full_funny-26.1.2-neoforge-26.1.2.71.jar` |

## 目录约定

| 路径 | 作用 | 能不能改 |
| --- | --- | --- |
| `src/main/java`、`src/main/resources` | **1.21.1 源码，冻结** | 不能改（改了就破坏旧版导出） |
| `src/mc2612/java`、`src/mc2612/resources` | **26.1.2 源码**，同相对路径**覆盖** 1.21.1 同名文件 | 移植时只改这里 |
| `build2612/src2612` | 反编译的 **MC 26.1.2** 源码（6882 个 .java） | 只读，查 API 用 |
| `build2612/srcnf` | 反编译的 **NeoForge 26.1.2.71** 源码（1126 个 .java） | 只读，查 API 用 |
| `tools/mc2612.py` | 26.1.2 的编译/打包脚本 | 一般不用改 |
| `libs/*26.1*.jar` | 26.1.2 的 Jade / JEI（compileOnly 用） | 不用改 |

「覆盖」的含义：26.1.2 构建时，`src/mc2612/java/foo/Bar.java` 存在就用它，否则用
`src/main/java/foo/Bar.java`。所以移植一个文件 = 复制到 `src/mc2612/java` 同路径再改，
没改过的文件继续共享，不会出现两份拷贝。

## 编译 / 验证

```powershell
cd G:\McrTest\full_funny
python tools/mc2612.py check --tag mytag     # 约 5 秒，只编译不打包
python tools/mc2612.py build [--deploy]      # 编译 + 打包（+ 拷进 26.1.2 测试实例 mods）
```

`check` 的输出：`build2612\<tag>\errors-by-file.txt`（按文件分组）、`errors-by-kind.txt`（按错误类型）。
全量移植过程中别人负责的文件会一直报错，**只看自己负责的文件**。

1.21.1 侧随时可验证（必须保持绿色）：

```powershell
$env:JAVA_HOME='G:\MCreator\jdk'
$env:GRADLE_USER_HOME='C:\Users\Administrator\.mcreator\gradle'
.\gradlew.bat --offline build
```

## 已核实的 API 变化（26.1.2）

> 下表的每一条都在 `build2612/src2612` 里核对过。**不要凭记忆写 API，一律去源码里查**。

1. **`ResourceLocation` 整体改名 `net.minecraft.resources.Identifier`**
   - 工厂：`Identifier.parse(str)`、`Identifier.fromNamespaceAndPath(ns, path)`、
     `Identifier.withDefaultNamespace(path)`、`Identifier.tryParse(str)`。
   - 序列化：`Identifier.STREAM_CODEC`。
2. **`CompoundTag` 的读取改成 Optional**
   - `getInt/getDouble/getBoolean/getString/getCompound/getList/getLong/getFloat/getByte/getShort`
     → 返回 `Optional<T>`；同时新增 `getIntOr(name, def)` 等便捷方法。
   - `contains(name)` 变成 `contains(name)` 的什么形态 → 到源码确认（有 `contains(String)` 与类型化重载）。
3. **`Level.isClientSide` 字段私有**，改用方法 `level.isClientSide()`；`level.random` → `level.getRandom()`。
4. **游戏规则重写**：`net.minecraft.world.level.gamerules.GameRules` + `GameRule<T>`
   （`BuiltInRegistries.GAME_RULE` 注册、`GameRuleMap.get(GameRule<T>)` 读取、`level.getGameRules()` 返回新类型）。
   NeoForge 侧有 `RegisterGameRuleCategoryEvent`。
5. **渲染系统整体重写**
   - `net.minecraft.client.renderer.RenderType` → `net.minecraft.client.renderer.rendertype.RenderType`
     （具体类，`RenderType.create(String, RenderSetup)`，实例由 `RenderTypes`/`RenderPipelines` 提供）。
   - `RenderStateShard`、`GlStateManager`、`MultiBufferSource` 立即模式那一套不存在了：
     现在是 `RenderPipeline` + `RenderPass` + `GpuBuffer`/`MeshData`（`com.mojang.blaze3d.*`）。
   - 自定义着色器：`assets/.../shaders/core/*.json` 的 core shader 变成了 `pipelines/*.json` + 新的
     UBO/uniform 约定，`RenderPipeline` 里引用。移植渲染代码前先读
     `build2612/src2612/com/mojang/blaze3d/pipeline/RenderPipeline.java` 和原版自带 pipeline json。
6. **GUI 重写**：`GuiGraphics` 不存在了。`net.minecraft.client.gui` 下现在是
   `GuiGraphicsExtractor` + `net.minecraft.client.gui.render.*`（render state 范式）。
   4 个 Screen 要按新范式重写绘制调用。
7. **实体渲染器**：`EntityRenderer<T, S extends EntityRenderState>`，需要实现
   `createRenderState()` / `extractRenderState(entity, state, partialTick)` / `submit(state, poseStack, buffers, camera)`。
8. **数据/资源格式**：`pack.mcmeta` 用 `{"pack":{"min_format":101.1,"max_format":101.1}}`；
   物品模型改用 1.21.4+ 的 `assets/<ns>/items/<id>.json` + `models/item/*.json`（`type: minecraft:model`）；
   `neoforge.mods.toml` 的 `loaderVersion="[4,)"`、依赖 `[26.1.2.71,)` / `[26.1.2]`；
   mixin 配置 `compatibilityLevel: "JAVA_25"`。参考 `G:\McrTest\26.2test\src\main\resources`。
9. Java 语言级别 **25**（`javac 25`，class 文件版本 69）。

## 移植红线

1. **忠实移植**：不删功能、不掏空方法、不用反射绕 API、不为编译把逻辑换成空实现。
   确实做不到 → 保留 `// PORT-TODO(原因)` 并在报告里写清楚。
2. 中文注释、常量、数值参数、行为语义保持原样，除非 API 迫使修改。
3. 只改自己负责的文件；不碰 `src/main/**`、`build2612/src2612|srcnf`、`tools/`、`build.gradle`、
   `mcreator.gradle`、`docs/`。
4. 完成标准：自己负责的文件在 `errors-by-file.txt` 里 0 条错误。

## 分组（本轮任务）

| 组 | 负责范围 | 起始错误数 |
| --- | --- | --- |
| A | `full_funny/procedures/**` | 114 |
| B | `full_funny/FullFunny*.java`（除 ConfigScreen）、`BlackHoleGameRule`、`BlackHoleEntity`、`block/**`、`util/**` | ~100 |
| C | `full_funny/init/**`、`network/**`、`item/**`、`world/**`、`recipe/**`、`compat/**` | ~83 |
| D | `full_funny/entity/**`（除 `WhirlwindLauncherEntity`、`WhirlwindLauncherFiring`） | ~125 |
| E | `client/SupernovaWarhammerOutlineRenderer`、`client/SupernovaOutlineShaderRegistration` + 自定义 shader 资源 | ~115 |
| F | `client/RenderUtils`、`client/BlackHoleRenderer`、`client/IceSubBlockRenderer`、`client/GalacticAnvilRenderer`、`client/GalacticAnvilItemRenderer` | ~135 |
| G | `client/SupernovaWarhammerItemRenderer`、`client/WhirlwindLauncherItemRenderer` | ~67 |
| H | `client/particle/**` | ~105 |
| I | `client/**` 其余（事件、tooltip、按键、zoom、HUD、平台/驾驶客户端部分） | ~130 |
| J | `mixin/**`、访问器（`*Accessor`/`*Invoker`）、`client/model/**` | ~61 |
| K | 26.1.2 资源层（`src/mc2612/resources`）：pack.mcmeta、mods.toml、mixin json、物品模型/items 定义、标签、配方、语言文件 | 非 Java |
| L | `entity/WhirlwindLauncherEntity`（枢纽类，先行） | 181 |

依赖关系：M(`WhirlwindLauncherFiring`)、N(`WhirlwindLauncherScreen` 等 4 个 Screen)、
O(`WhirlwindLauncherRenderer` + 两个模型) 依赖 L 的 API，放在 L 之后再动。
