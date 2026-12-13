package full_funny.client;

import java.util.ArrayList;
import java.util.List;

import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.AnimationState;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

import org.joml.AxisAngle4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import full_funny.FullFunnyMod;
import full_funny.client.animation.WhirlwindLauncherAnimation;
import full_funny.client.model.WhirlwindLauncherModel;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.init.FullFunnyModEntities;

/**
 * 「旋风发射器」实体的渲染器。
 *
 * <h2>模型与贴图（本单 = block_bob：换用玩家最新一次导出）</h2>
 * 模型是玩家的最新 Blockbench 导出（{@link WhirlwindLauncherModel}，
 * 层 {@link WhirlwindLauncherModel#LAYER_LOCATION} = {@code full_funny:whirlwindlauncher}，128x128）。
 * 贴图见 {@link #CUSTOM_TEXTURE} / {@link #WIND_TEXTURE} / {@link #VANILLA_TEXTURE}
 * 与两个开关 {@link #USE_CUSTOM_TEXTURE} / {@link #USE_DISPENSER_TEXTURE}。
 *
 * <h2>本单的两条新要求 —— 这是本次的核心改动</h2>
 * <ol>
 *   <li><b>{@code block}（本体）不要贴图滚动</b>。上一版把整团用<b>一个</b>
 *       {@code RenderType.breezeWind(tex, scroll, 0)} 画完，那个渲染类型对应的
 *       {@code rendertype_breeze_wind} 着色器会把 UV 按 offset 整体平移 ——
 *       于是本体上的发射器贴图也跟着滚，看起来像本体在「流水」。
 *       本单改成<b>两次绘制</b>（{@link #windRenderType(float)} / {@link #bodyRenderType()}）：
 *       <pre>
 *   第 1 次：wind_top + wind_middle + wind_bottom → breezeWind(TEXTURE, scroll, 0)
 *            ↑ 只有这一支会滚（玩家要求：滚动只作用在旋风那几层）
 *   第 2 次：block（本体）                        → entityTranslucent(TEXTURE)
 *            ↑ 不滚动。entityTranslucent 走 entity_translucent 着色器，
 *              它没有 offset/scroll 这一路 uniform（UV = 顶点属性 uv0，不额外平移），
 *              且与 breezeWind 是两个不同的着色器程序 —— 两次绘制不会串味。
 *       </pre>
 *       两次绘制都在<b>同一个</b> {@code poseStack.pushPose()} 区间内、用同一个 {@code lightCoords}
 *       与 {@link OverlayTexture#NO_OVERLAY}，各自 push/pop 自己的变换，
 *       所以光照、覆盖层（受伤红闪）、透明度（{@code TEXTURE} 的 alpha 通道）都按同一套参数走。
 *       为什么选 {@code entityTranslucent} 而不是 {@code entityCutoutNoCull}：
 *       本体贴图区域里确实有 alpha（{@code CUSTOM_TEXTURE} 的 x80..128/y104..128 内
 *       288/1152 个像素全透明，见 {@code .audit/newmodel_audit/block_bob_uv.py}），
 *       {@code entityTranslucent} 与 {@code breezeWind} 一样走半透明混合、对 alpha 连续，
 *       是「换掉滚动、其余观感尽量不变」的最小改动。</li>
 *   <li><b>{@code block}（本体）轻微上下浮动</b>：{@link #BOB_AMPLITUDE} = ±0.03 格、
 *       {@link #BOB_PERIOD_TICKS} = 30 刻，{@link #bodyBobOffset(float)} 用 {@link Mth#sin}
 *       并把 {@code partialTick} 算进去，所以帧间平滑。
 *       上一版的浮动加在<b>整团</b>上（旋风柱 + 本体一起浮），本单改成<b>只加在本体那一次绘制上</b>：
 *       旋风柱<b>不浮</b>。理由：玩家的原话是「block 会有轻微的上下浮动」；
 *       而「旋风柱恒竖直 + 底面正好贴在方块顶面」是前几单已经确认过的行为
 *       （{@link #validateOrientation()} 的自检里就查这一条），柱子跟着浮会让「站在方块上」
 *       重新变成「浮在方块上方」，属于回归。三层风本身已经在画圆（{@link WhirlwindLauncherModel#setupAnim}），
 *       不缺动感。</li>
 * </ol>
 *
 * <h3>叠加顺序（为什么不会和出生动画、六向姿态打架）</h3>
 * <pre>
 *   poseStack.pushPose()
 *   ① translate(0, MODEL_LIFT_Y, 0)          世界空间：把模型最低点抬到实体原点（= 被点方块顶面）
 *   ② scale(-1, -1, 1)                       翻正（.bbmodel 的 modded_entity_flip_y）
 *   ③ 本体：   pushPose()
 *              translate(后坐)               ← 开火后坐只推本体。世界偏移 w 写成 (-wx/S, -wy/S, wz/S)
 *              translate(0, bodyBob, 0)      ← 只在「本体这一层」的世界竖直方向叠浮动
 *              translate(0, BODY_PIVOT_Y, 0); mulPose(bodyRotation); translate(0, -BODY_PIVOT_Y, 0)
 *              提交 bodyModel（只让 block 可见）  ← entityTranslucent（不滚动），最先写颜色 + 深度
 *              popPose()
 *   ④ 改装物（物品）：提交到默认桶（不单独占桶）                ← 本体之后、旋风之前
 *   ⑤ 旋风柱： 一次提交 windModel（只让三层风可见）              ← breezeWind（滚动）；后坐<b>不</b>作用于它
 *              蓄力发光（只有开火时间轴的蓄力段）：pushPose()
 *              绕 OUTLINE_PIVOT_Y 放大 OUTLINE_INFLATE 且 X 取负（翻绕序）
 *              再提交一次 windModel，用自建 emissive + CULL 管线 ← 物品同款「外轮廓反向壳」
 *              popPose()
 *   poseStack.popPose()
 * </pre>
 * <ul>
 *   <li><b>与出生动画不打架</b>：动画（{@code KeyframeAnimation#apply}）写的是
 *       {@code ModelPart} 的 {@code x/y/z} 字段，发生在 ③④ 之前
 *       （{@code setupAnim} → {@code animatePlace} → 绘制）；浮动写的是 PoseStack 矩阵。
 *       两者作用在不同层，「部件自己的 Y 偏移」与「本体这一层的整体位移」<b>相加</b>而不是互相覆盖。
 *       这正是本单<b>不</b>把浮动写进 {@code ModelPart.y} 的原因：那个字段已经被
 *       {@code block} 的动画通道（POSITION / Y）占着，写同一个字段会互相覆盖。</li>
 *   <li><b>与六向姿态不打架</b>：③ 里 PoseStack 是「后写的先作用」，所以作用顺序是
 *       「先绕 {@link #BODY_PIVOT_Y} 把本体转到 facing」→「<b>再</b>整块沿世界 Y 平移 bodyBob」。
 *       平移是全局的（与朝向无关），所以六个朝向下都是「本体整块浮起来」，不会变成绕某个轴摆动。</li>
 *   <li><b>量级</b>：浮动的峰峰值 0.06 格 < 1 个贴图像素（1/16 格 = 0.0625 格）；
 *       本体底面在屏幕世界 y = 0.7000 处（模型 y 10 像素 = 0.8750 × {@link #MODEL_SCALE}），
 *       所以 ±0.03 格是「本体在旋风柱上半段轻轻起伏」：最多离缝 0.03 格、最多往柱子里压 0.03 格
 *       （1.9% 的方块高度，肉眼几乎看不出）。</li>
 * </ul>
 *
 * <h2>模型在模型空间里长什么样（依据：玩家最新导出 + 本体位置修正）</h2>
 * <pre>
 *   部件（新导出的组名）  根空间 Y（MC 模型空间，+Y 向下，单位像素）      世界 Y（格，乘 MODEL_SCALE 之前）
 *   ────────────────────  ──────────────────────────────────────────  ──────────────────────────────
 *   wind_top        (0,11)  3 .. 11    （含 3 块 cube：18x8x18 / 12x8x12 / 5x8x5）    0.8125 .. 1.3125
 *   wind_middle     (0,17) 11 .. 17    （含 3 块 cube：12x6x12 / 8x6x8  / 5x6x5）    0.4375 .. 0.8125
 *   wind_bottom     (0,24) 17 .. 24    （模型最低点，1 块 5x7x5）                     0.0000 .. 0.4375
 *   block（本体）   (0,24) −2 .. 10    （1 块 12x12x12，见 BLOCK_POSE_Y）             0.8750 .. 1.6250
 *   换算：根空间 Y = 导出的 PartPose.offsetY + addBox 的 Y
 *         世界 Y = MODEL_LIFT_Y − 根空间Y × PIXEL   （PIXEL = MODEL_SCALE/16 = 0.05）
 *   上表给的是「还没乘 0.8」的值；屏幕上实际高度再乘 0.8 ⇒ 本体 0.7000~1.3000、旋风柱 0.0000~1.0500。
 * </pre>
 * 两件事仍然很关键：
 * <ol>
 *   <li><b>本体与旋风柱同轴</b>：本体（12×12×12）与旋风柱都挂在根下、相对位置固定。所以
 *       「让本体指向别处」与「让旋风柱竖直」对一个刚体是<b>互斥</b>的 —— 这是早先版本的病根。
 *       本工程的做法是：旋风柱永不加朝向旋转，只有本体绕自身几何中心转。</li>
 *   <li><b>模型最低点在根空间 y = 24 像素（1.5 格）</b>，而实体原点在被点方块的顶面上，
 *       所以整团必须沿世界 +Y 抬 {@link #MODEL_LIFT_Y} = 1.2 格（= 1.5 × {@link #MODEL_SCALE}），
 *       否则会陷进下面那块方块里。</li>
 * </ol>
 *
 * <h2>早先版本为什么「横躺 / 歪斜 / 陷进方块」（历史结论，仍然有效）</h2>
 * <ol>
 *   <li><b>旋转的对象错了</b>：曾把 90° 绕 X 加在<b>整团</b>上，等于把模型自己的竖直轴搬到水平方向，
 *       整团立刻躺平。一个刚体不可能同时「本体水平指向北」+「旋风柱竖直」。</li>
 *   <li><b>抬升被翻了正负</b>：{@code PoseStack} 是「后写的先作用」，早先版本把
 *       {@code translate(0, MODEL_LIFT_Y, 0)} 写在 {@code scale(-1,-1,1)} <b>之后</b>，
 *       于是这句平移在被翻过的坐标系里作用，Y 取反 —— 想抬起来实际往下沉。</li>
 *   <li><b>{@code scale(-1,-1,1)} 本身必须保留</b>：{@code .bbmodel} 的
 *       {@code modded_entity_flip_y = true} 表示导出的是「渲染空间」PartPose，靠这一下才立得住。</li>
 * </ol>
 *
 * <h2>本体的朝向：分两段变换</h2>
 * <pre>
 *   整团公共部分：  world = T(0, MODEL_LIFT_Y, 0) · scale(-1,-1,1) · scale(MODEL_SCALE) · (模型空间)
 *   旋风柱        ：  不再有任何朝向旋转 → 永远竖直（六个朝向的世界 AABB 完全一样）
 *   本体(block)   ：  在模型空间里绕【自身几何中心】乘一个四元数 BODY_POSES[facing]，
 *                     再叠一个世界竖直方向的 bodyBob 浮动
 * </pre>
 * 于是 facing = north 时本体（模型空间 −Y 那一面）水平朝北，六个朝向都等于
 * {@code Direction} 的方向向量（{@code RotationChainCheck}【A】段用同一份 JOML 复算过，6/6 通过）。
 *
 * <h3>「喷嘴」在新模型上对应哪条轴</h3>
 * 本体 6 个面里只有 up 面（贴图区域 (92,104)-(104,116)）含 9 个纯黑像素 {@code (16,16,16)}，
 * 正好落在那块 12×12 区域的正中心 (5..7, 5..7) —— 那就是发射器小口，即模型空间法线 <b>(0,−1,0)</b>。
 * {@link #BODY_POSES} 的定义就是「把模型 −Y 送到该朝向的方向向量」：
 * <pre>
 *   UP    单位旋转                                   （与建模时一致）
 *   DOWN  180° 绕 X
 *   NORTH  90° 绕 X      SOUTH −90° 绕 X
 *   EAST  R_y(+90°) ∘ R_x(+90°)     WEST  R_y(−90°) ∘ R_x(+90°)
 * </pre>
 * 这六个数值经复算<b>恰好</b>把 (0,−1,0) 送到六个 {@code Direction}（S 把模型 x、y 取负，
 * 90° 绕 X 先把喷嘴放倒到 ∓Z 再翻回来，等价于「世界绕 Z 转 ∓90°」）。
 *
 * <h2>出生动画 / 画圆 / 贴图滚动 / 浮动</h2>
 * <ul>
 *   <li><b>出生(Birth)动画</b>：数值逐值照抄玩家的导出（{@link WhirlwindLauncherAnimation#BIRTH}），
 *       走原版动画系统（{@code AnimationDefinition} + {@code AnimationState}），
 *       长度 0.5 秒 = 10 刻、LINEAR、<b>不循环</b>；</li>
 *   <li><b>三层画圆</b>：照抄原版 {@code BreezeModel#setupAnim}，写在
 *       {@link WhirlwindLauncherModel#setupAnim} 里；</li>
 *   <li><b>贴图滚动</b>：{@code scroll = (age * }{@link #TEXTURE_SCROLL_PER_TICK}{@code ) % 1}
 *       （原版 {@code BreezeWindLayer#xOffset} = {@code f * 0.02F}），<b>只喂给旋风那一支</b>；</li>
 *   <li><b>浮动</b>：±{@link #BOB_AMPLITUDE} 格、周期 {@link #BOB_PERIOD_TICKS} 刻，
 *       <b>只加在本体那一次绘制</b>上。</li>
 * </ul>
 *
 * <h2>★ 26.1.2 移植对照（1.21.1 → 26.1.2，本文件真正的移植点）</h2>
 * <ol>
 *   <li><b>实体渲染器范式</b>：{@code EntityRenderer<T>} → {@code EntityRenderer<T, S extends EntityRenderState>}。
 *       旧的一个 {@code render(entity, yaw, partialTick, poseStack, bufferSource, packedLight)} 被拆成
 *       {@link #createRenderState()}（造状态对象）+ {@link #extractRenderState}（<b>唯一</b>能碰实体的时机）
 *       + {@link #submit}（只读 state，把顶点<b>提交</b>进队列，由 26.1.2 的 feature renderer 统一画）。
 *       {@code getTextureLocation(...)} 这个钩子<b>不存在了</b>，贴图直接交给 RenderType。</li>
 *   <li><b>★ 关键约束：{@code setupAnim} 变成了「绘制时」才调用。</b>
 *       26.1.2 里 {@code ModelFeatureRenderer#renderModel} 对每一个提交节点先
 *       {@code model.setupAnim(submit.state())} 再 {@code renderToBuffer} —— 也就是说
 *       旧代码里「渲染器手动 setupAnim → animatePlace → applyMoveAnimation → 立刻画」这条链
 *       在推迟提交之后<b>不可能</b>照着写（同一类型的所有发射器共用一个模型实例，
 *       先抽取后绘制的顺序会把姿态互相踩掉）。
 *       本文件的解法：<b>把「渲染器每帧算出来的那几个量」放进 RenderState</b>，再用
 *       {@link WhirlwindLauncherLayerModel}（{@link WhirlwindLauncherModel} 的子类）覆写
 *       {@code setupAnim(EntityRenderState)} —— 在「复位 + 画圆」之后、同一帧内、按 state 的值
 *       追加 {@code animatePlace} / {@code applyMoveAnimation}。语义与旧代码逐字等价，
 *       只是执行时机从「提交前」变成「绘制前」。</li>
 *   <li><b>分层分渲染类型绘制</b>：旧代码对四个 {@code ModelPart} 各调一次 {@code render(...)}，
 *       用不同的 {@code VertexConsumer}。26.1.2 的等价物是
 *       {@code submitModel(model, state, poseStack, renderType, light, overlay, tintedColor, ...)}
 *       —— 它一次画<b>整棵模型</b>，所以「只画本体 / 只画旋风」必须靠<b>模型实例的分身</b>：
 *       同一个层 {@code bakeLayer} 烘两次得到两棵互不相干的 {@code ModelPart} 树
 *       （{@code EntityModelSet#bakeLayer} → {@code LayerDefinition#bakeRoot()} 每次都是新建），
 *       一个只让 {@code block} 可见、另一个只让三层风可见，可见性在 {@code setupAnim} 里写
 *       （每个实例只写自己那棵树，所以互不干扰）。</li>
 *   <li><b>透明度（{@code windOpacity}）</b>：旧代码用 {@code ModelPart#render(..., int color)}
 *       的第 5 个参数逐顶点写 ARGB。26.1.2 的 {@code submitModel} 有等价的
 *       {@code tintedColor} 参数，一路传到
 *       {@code ModelFeatureRenderer → Model#renderToBuffer(..., int color)} → {@code ModelPart#render(...)}
 *       —— <b>同一个效果、同一条路</b>，公式与阈值一个字没改（见 {@link #windVertexColor(int)}）。</li>
 *   <li><b>发光/描边</b>：旧代码自建 {@code RenderType}（{@code RenderStateShard} 组合式），
 *       26.1.2 里 {@code RenderStateShard}/{@code GlStateManager}/{@code RenderSystem} 全局状态全没了，
 *       剔除、深度、混合、写掩码都固化在 {@code RenderPipeline} 里。所以本文件改成
 *       <b>用 {@code RenderPipeline.Builder#toBuilder()} 复制原版管线再改一个开关</b>
 *       （见 {@link #WIND_OUTLINE_PIPELINE} / {@link #EXTRA_GLINT_PIPELINE}），
 *       再 {@code RenderType.create(name, RenderSetup)} 绑贴图。
 *       数值上仍然是「emissive + CULL + 不写深度」和「glint + LEQUAL」两条，
 *       与 1.21.1 逐项对应。</li>
 *   <li><b>绘制顺序</b>：旧代码靠「取一个 RenderType → 立刻画完 → 再取下一个」保证顺序
 *       （注释里那条 {@code IllegalStateException: Not building!} 的教训）。
 *       26.1.2 的提交节点按 <b>order 桶</b>（{@code SubmitNodeCollector#order(int)}）分组、
 *       桶按 key 升序绘制，但<b>同一个桶内部是按 RenderType 散列分组的</b>，跨 RenderType 的顺序
 *       不确定。所以本文件把「必须是这个顺序」的几趟分别放进不同的 order 桶，
 *       见 {@link #ORDER_BODY} ~ {@link #ORDER_WIND_OUTLINE}。</li>
 *   <li><b>改装物（旋风柱里的物品）</b>：{@code ItemRenderer#getModel} /
 *       {@code ItemEntityRenderer#renderMultipleFromCount(ItemRenderer, ...)} /
 *       {@code BakedModel#getTransforms()} 全部不存在。现在分两段：
 *       抽取期用 {@link ItemModelResolver} 把每个 {@link ItemStack} 解析成
 *       {@link ItemClusterRenderState}（自带 {@code item / count / seed}，就是原版掉落物的那一套），
 *       绘制期交给 {@link ItemEntityRenderer#renderMultipleFromCount} 提交。</li>
 *   <li><b>{@code LightTexture.FULL_BRIGHT}</b> → {@link LightCoordsUtil#FULL_BRIGHT}（数值一样）。</li>
 *   <li><b>{@code PartPose} 的字段变成 record 访问器</b>：{@code part.getInitialPose().y}
 *       → {@code part.getInitialPose().y()}。</li>
 *   <li><b>{@code Entity#walkDist} → {@code Entity#moveDist}</b>，而且 26.1.2 <b>没有</b>
 *       {@code walkDistO}（上一帧值）。移动动画的相位因此直接用 {@code moveDist}
 *       （损失一个刻的插值，见 {@code PORT-TODO} 注释里的说明）。</li>
 *   <li><b>剔除盒</b>：{@code Entity#getBoundingBoxForCulling} 已经不再是可覆盖点，
 *       等价钩子搬到渲染器上，见 {@link #getBoundingBoxForCulling(WhirlwindLauncherEntity)}。</li>
 * </ol>
 *
 * <h2>诊断日志（本环境无图形界面时的取证手段）</h2>
 * {@link #DEBUG_LOG_ANIMATION} 打开时（<b>默认关</b>，与 1.21.1 一致）每 {@link #DEBUG_LOG_PERIOD_TICKS} 刻
 * 打一行，其中的 {@code renderType=} 一列会同时打出两次绘制实际用的 RenderType 与滚动量。
 * 渲染器一构造还会跑一次 {@link #validateOrientation()}，把六个朝向的本体朝向轴、旋风柱轴向、
 * 整团落地高度与轮换链每一跳的转轴一次性写进 {@code latest.log}。
 * <p><b>26.1.2 的差异</b>：日志改在 {@link #extractRenderState} 里打（那是唯一拿得到实体的阶段），
 * 而且为了读到「本帧真正会画出来的」{@code ModelPart} 值，打印前会先手动
 * {@code setupAnim(state)} 一遍（绘制时框架还会再调一次，值完全相同，所以不影响画面）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class WhirlwindLauncherRenderer extends EntityRenderer<WhirlwindLauncherEntity, WhirlwindLauncherRenderer.WhirlwindLauncherRenderState> {

	// ------------------------------------------------------------------
	// 整团：抬升
	// ------------------------------------------------------------------

	/**
	 * 模型整体缩放（玩家要求：<b>原来的 0.8 倍</b>）。
	 *
	 * <p>它同时出现在两处，缺一不可：
	 * <ul>
	 *   <li>渲染链里 {@code scale(MODEL_SCALE, ...)} —— 真正把模型画小；</li>
	 *   <li>{@link #PIXEL} 里 —— 让"像素 → 格"的换算跟着缩放走，
	 *       于是抬升量 {@link #MODEL_LIFT_Y} 与所有自检/日志数值自动保持正确。</li>
	 * </ul>
	 */
	public static final float MODEL_SCALE = 0.8F;

	/**
	 * 整团模型沿世界 <b>+Y</b> 的抬升量（格）。
	 *
	 * <p>= <b>1.2</b> = 模型最低点 24 像素 / 16 × {@link #MODEL_SCALE}。
	 * 实体原点在被点方块的<b>顶面</b>，而模型自己最靠下的部件 {@code wind_bottom} 的底面在
	 * <b>根空间</b> y = 24 像素处，翻正（{@code scale(-1,-1,1)}）之后它在世界 y = −1.5，
	 * 必须抬 1.5 × 0.8 才落在方块顶面上。
	 *
	 * <p><b>写法上有个坑</b>：{@code PoseStack} 是「后写的先作用」，
	 * 想让平移落在<b>世界空间</b>（不被 {@code scale(-1,-1,1)} 取反），这一句必须写在
	 * {@code scale(...)} <b>之前</b>。
	 */
	public static final float MODEL_LIFT_Y = 24.0F * MODEL_SCALE / 16.0F;

	// ------------------------------------------------------------------
	// 两次绘制：旋风滚动的 RenderType + 本体不滚动的 RenderType
	// ------------------------------------------------------------------

	/**
	 * 旋风那一支（{@code wind_top} → {@code wind_middle} → {@code wind_bottom}）用的渲染类型：
	 * 原版 {@code breezeWind}（26.1.2 里在 {@link RenderTypes} 上，签名与 1.21.1 一致）。
	 * 它的 {@code core/entity} + {@code APPLY_TEXTURE_MATRIX} 变体会把 UV 按
	 * {@code offset} 整体平移 —— 也就是玩家要保留的「旋风贴图滚动」。
	 *
	 * <p>26.1.2 的差别只在于「这个 offset 现在装在哪」：旧版直接写在
	 * {@code RenderType.breezeWind(tex, u, v)} 的 {@code TextureStateShard} 里；
	 * 现在它是 {@code RenderSetup#setTextureTransform(OffsetTextureTransform)}，
	 * 也就是 {@code DynamicTransforms} UBO 里的一个纹理矩阵。观感、数值完全一致。
	 *
	 * @param scroll UV 偏移量（0..1，按 {@code age * TEXTURE_SCROLL_PER_TICK} 取小数部分）
	 */
	private static RenderType windRenderType(float scroll) {
		return RenderTypes.breezeWind(TEXTURE, scroll, 0.0F);
	}

	/**
	 * 本体（{@code block}）用的渲染类型：{@code entityTranslucent}，<b>不接受也不使用任何 UV 偏移</b>。
	 *
	 * <p>为什么它不会「串味」（这是本次要求里最要紧的一点）：
	 * <ul>
	 *   <li>{@code breezeWind} 与 {@code entityTranslucent} 对应两条<b>不同的 {@code RenderPipeline}</b>
	 *       （{@code BREEZE_WIND} 带 {@code APPLY_TEXTURE_MATRIX}，{@code ENTITY_TRANSLUCENT} 不带），
	 *       UV 偏移在 breezeWind 那边是通过纹理矩阵（{@code DynamicTransforms}）传进去的<b>程序级</b>
	 *       参数，只影响「用那条管线画出来的顶点」，不会写进 PoseStack、也不会写进贴图对象；</li>
	 *   <li>{@code entityTranslucent(Identifier)} 的参数里根本没有「偏移」这个概念
	 *       （签名只有贴图），使用 {@code uv0} 顶点属性原样采样，因此本体的贴图<b>静止不动</b>。</li>
	 * </ul>
	 *
	 * <p>为什么选 {@code entityTranslucent} 而不是 {@code entityCutoutNoCull}：
	 * 本体贴图区域里确实存在 alpha（{@code CUSTOM_TEXTURE} 的 x80..128/y104..128 内
	 * 288/1152 个像素全透明），{@code entityTranslucent} 走半透明混合、对 alpha 是连续的，
	 * 和 breezeWind 的 alpha 处理方式一致 —— 换渲染类型时把「观感差异」压到最小。
	 */
	private static RenderType bodyRenderType() {
		return RenderTypes.entityTranslucent(TEXTURE);
	}

	// ------------------------------------------------------------------
	// 改装物（旋风柱里的物品）+ 附魔光效
	// ------------------------------------------------------------------

	/**
	 * <b>改装物在旋风柱里的基准高度</b>（实体本地坐标，格；实体原点 = 被点方块的顶面）。
	 *
	 * <p>屏幕上（已乘 {@link #MODEL_SCALE}）旋风柱占世界 Y 0.0000~1.0500、本体占 0.7000~1.3000
	 * （未缩放的模型值见类注释的几何表）。掉落物姿态下物品约 0.25 格高
	 * （{@code × }{@link #EXTRA_ITEM_SCALE} 后约 0.2），加上上下浮动 0.1：
	 * 取 0.32 时整件物品都落在 {@code wind_middle} 那一段（宽 0.6、x ±0.3）里，
	 * 且始终在<b>本体底面 0.7000 之下</b> ⇒ 本体不会遮住它。
	 */
	private static final float EXTRA_BASE_Y = 0.32F;

	/** 两个改装物左右排开的间距（格）。柱心那一段（{@code wind_middle}）宽 0.6，放得下。 */
	private static final float EXTRA_SPACING = 0.28F;

	/**
	 * 改装物的额外缩放（叠在原版掉落物姿态的 {@code 0.25} 之上）。
	 *
	 * <p>纯掉落物大小（0.25 格）在柱心那一段（宽 0.6）里会顶到上下两端，缩到 0.8 后
	 * 连同浮动量都待在柱子里 ⇒ 看起来真的是「在旋风里面」。
	 */
	private static final float EXTRA_ITEM_SCALE = 0.8F;

	/**
	 * 物品模型底面离「地面」的那一点点余量（格）。
	 *
	 * <p>与 26.1.2 原版 {@code ItemEntityRenderer} 的 {@code ITEM_MIN_HOVER_HEIGHT} 同一个值、同一个用法：
	 * 老代码这里写的是 {@code 0.25F * groundScaleY}（读 {@code BakedModel#getTransforms()} 里
	 * GROUND 的 Y 缩放），26.1.2 那个 API 没有了，改由
	 * {@code ItemStackRenderState#getModelBoundingBox()} 直接给出「物品模型在 GROUND 变换后的包围盒」，
	 * 于是原版自己就是这么算的：{@code -bbox.minY + 0.0625F} ⇒ 物品底面正好坐在 y = 0.0625。
	 */
	private static final float EXTRA_ITEM_MIN_HOVER_HEIGHT = 0.0625F;

	/**
	 * <b>附魔光效管线</b>：原版 {@code GLINT}（{@code core/glint} 着色器 + {@code GLINT} 加法混合
	 * + 只写颜色不写深度）<b>只改一处</b>：深度测试 {@code EQUAL → LEQUAL}。
	 *
	 * <p>为什么要改（1.21.1 的注释原话，结论在 26.1.2 同样成立）：原版 {@code entityGlint} 的深度测试是
	 * {@code EQUAL}，而旋风先画进去的深度会在浮点误差下把本体的光效挡掉一部分；
	 * 光效几何 = 模型几何，深度本来就相等，用 {@code LEQUAL} 在浮点误差下更稳，
	 * 背面深度更大、自然被挡掉（与 {@code EQUAL} 同效）。
	 *
	 * <p>第二个好处：这是一条<b>自建</b>的 RenderType（不在 {@code RenderBuffers} 的
	 * {@code fixedBuffers} 里），所以它不会被推迟到 {@code endBatch()} 才画，
	 * 而是紧跟在被描的几何之后（见 order 桶），与旧代码的意图逐条一致。
	 */
	private static final RenderPipeline EXTRA_GLINT_PIPELINE = RenderPipelines.GLINT.toBuilder()
			.withLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "pipeline/whirlwind_launcher_extra_glint"))
			.withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
			.build();

	/**
	 * <b>「整团模型附魔光效」用的 RenderType。</b>
	 *
	 * <p>贴图用 {@link ItemFeatureRenderer#ENCHANTED_GLINT_ITEM}：1.21.1 用的是
	 * {@code ItemRenderer.ENCHANTED_GLINT_ENTITY}（那张图在 26.1.2 <b>已经不存在</b>，
	 * 只剩 ITEM / ARMOR 两张），而原版 {@code RenderTypes.entityGlint()} 自己也改用了 ITEM 那张，
	 * 所以这里跟原版保持一致。
	 *
	 * <p>它不读 {@link #TEXTURE}，所以可以安全地做成静态常量
	 * （旧代码当初必须懒建，只是因为那条 RenderType 要读 TEXTURE，静态初始化顺序会拿到 null）。
	 */
	private static final RenderType EXTRA_GLINT = RenderType.create(
			"full_funny_whirlwind_launcher_extra_glint",
			RenderSetup.builder(EXTRA_GLINT_PIPELINE)
					.withTexture("Sampler0", ItemFeatureRenderer.ENCHANTED_GLINT_ITEM)
					.setTextureTransform(TextureTransform.ENTITY_GLINT_TEXTURING)
					.createRenderSetup());

	/**
	 * 反向壳（inverted hull）相对原模型的<b>放大倍数</b>。
	 *
	 * <p>要的是「本体外<b>1 像素</b>一圈」，和物品 {@code highlight} 完全一致
	 * （{@code models/item/whirlwind_launcher.json}：本体 0..16，highlight −1..17）。
	 * 旋风三支最外层的盒子是 18×18×18 像素（x/z 半径 9 像素 = 0.5625 格），
	 * 所以 {@code (OUTLINE_INFLATE − 1) × 0.5625 ≈ 0.056 格 ≈ 0.9 像素}（0.8 缩放后每像素 0.05 格）；
	 * 竖直方向到 {@link #OUTLINE_PIVOT_Y} 的距离约 0.65 格 ⇒ 约 1.05 像素。两侧都贴近 1 像素。
	 */
	public static final float OUTLINE_INFLATE = 1.10F;

	/**
	 * 放大时的支点（模型空间 Y，单位 = 格）。
	 *
	 * <p>取<b>旋风/本体整体在竖直方向的中心</b>：导出模型的 y 从 3 像素（wind_top 顶面）
	 * 到 24 像素（wind_bottom 底面），中心 = 13.5 像素 = {@code 13.5 / 16} 格。
	 * 绕它放大，环才是上下左右差不多宽的一圈；绕原点放大会把整团往上推、环变成上宽下窄。
	 */
	public static final float OUTLINE_PIVOT_Y = 13.5F / 16.0F;

	/**
	 * <b>蓄力发光</b>用的管线：与原版 {@code ENTITY_TRANSLUCENT_EMISSIVE} 逐位相同，
	 * <b>只把 {@code NO_CULL} 换成 {@code CULL}</b>。
	 *
	 * <p>玩家原话：「触发时的旋风发光渲染和物品形式的外轮廓一样」。物品那一套是
	 * 「比本体大 1 像素的翻转立方体 + 开启剔除 + 自发光 + full bright」，
	 * 合起来就是经典的<b>反向壳描边</b>：放大那一层壳的近面被本体挡住，
	 * 只有<b>本体轮廓外那一圈</b>露出来 ⇒ 一圈自发光描边。
	 *
	 * <h3>26.1.2 怎么表达这一条</h3>
	 * 旧代码自建 {@code RenderType}，逐项写 {@code RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER}
	 * + {@code TRANSLUCENT_TRANSPARENCY} + {@code CULL} + {@code OVERLAY} + {@code COLOR_WRITE}
	 * （只写颜色、不写深度）。26.1.2 里这些「状态」全部固化进 {@code RenderPipeline}：
	 * <ul>
	 *   <li>自发光 = {@code EMISSIVE} define（{@code ENTITY_EMISSIVE_SNIPPET} 里就有，
	 *       所以整条管线完全不采样 lightmap）；</li>
	 *   <li>{@code TRANSLUCENT_TRANSPARENCY} = {@code ColorTargetState(BlendFunction.TRANSLUCENT)}；</li>
	 *   <li>{@code COLOR_WRITE} = {@code DepthStencilState(LEQUAL, writeDepth = false)}
	 *       —— 原版这条管线本来就是「测试开、写关」，与旧代码的 {@code COLOR_WRITE} 等价；</li>
	 *   <li>{@code OVERLAY} = {@code RenderSetup#useOverlay()}（绑 {@code Sampler1}）；</li>
	 *   <li>{@code CULL} = {@code withCull(true)} —— <b>唯一</b>被改的开关。</li>
	 * </ul>
	 * 几何上的「翻绕序」仍然由 PoseStack 做（X 轴取负，见 {@code submit} 里的注释）：
	 * 旋风三支的每个盒子都<b>关于 x = 0 对称</b>，镜像把每个盒子映射回它自己
	 * ⇒ 肉眼形状完全不变，只有绕序翻了。
	 *
	 * <p>贴图仍是 {@link #TEXTURE}（玩家要求「不用新贴图」）。
	 * 这一层必须画在<b>普通旋风与本体都画完之后</b>：反向壳要靠深度测试被本体挡掉才成「一圈」。
	 */
	private static final RenderPipeline WIND_OUTLINE_PIPELINE = RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE.toBuilder()
			.withLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "pipeline/whirlwind_launcher_wind_outline"))
			.withCull(true)
			.build();

	/**
	 * 蓄力外轮廓那条 RenderType 的<b>缓存</b>（首次使用时才创建，见 {@link #windOutlineType()}）。
	 *
	 * <p>⚠️ 为什么不用 {@code private static final RenderType X = windOutlineRenderType();}：
	 * Java 的静态字段按<b>文本顺序</b>初始化，只要这个字段写在 {@link #TEXTURE} 之前，
	 * 就会把 {@code null} 传进 {@code RenderSetup#withTexture}，<b>客户端一启动就崩</b>
	 * （1.21.1 时期 2026-10-18 13:24 的真实崩溃）。改成「第一次渲染时才建」
	 * 就与声明顺序无关了；同时它仍然是<b>同一个实例</b>，不会被当成新 key 每帧重建。
	 */
	private static RenderType windOutlineTypeCache;

	/** 取蓄力外轮廓的 RenderType（懒建 + 缓存，理由见 {@link #windOutlineTypeCache}）。 */
	private static RenderType windOutlineType() {
		if (windOutlineTypeCache == null) {
			windOutlineTypeCache = RenderType.create(
					"full_funny_whirlwind_launcher_wind_outline",
					RenderSetup.builder(WIND_OUTLINE_PIPELINE)
							.withTexture("Sampler0", TEXTURE)
							.useOverlay()
							.sortOnUpload()
							.setOutline(RenderSetup.OutlineProperty.NONE)
							.createRenderSetup());
		}
		return windOutlineTypeCache;
	}

	// ------------------------------------------------------------------
	// 开火动画（蓄力发光 + 后坐位移）
	// ------------------------------------------------------------------

	/**
	 * 本帧的后坐位移量（0 = 没在后坐，{@link #RECOIL_DISTANCE} = 推得最远）。
	 *
	 * <h3>关键帧曲线（玩家逐字指定的）</h3>
	 * <blockquote>「0.3 秒内完成来回。关键帧曲线：移动出去时：缓出；移动回去时：缓动」</blockquote>
	 * 归一到 {@code t ∈ [0,1]}（0.3 秒 = {@code WhirlwindLauncherEntity#FIRE_RECOIL_TICKS} 刻）后：
	 * <pre>
	 *   t &lt; 0.5（出去）：u = t / 0.5        f = 1 − (1 − u)²       ← 缓出：起步快、到最远处减速
	 *   t ≥ 0.5（回来）：v = (t − 0.5) / 0.5 f = 1 − v²            ← 缓动：起步慢、回到原位时最快
	 * </pre>
	 * 两条曲线在 t = 0.5 处都取 1、一阶导都 = 0 ⇒ 最远处是「停一下再回来」的观感；
	 * 而 t = 0 与 t = 1 处 f = 0 ⇒ 起止都严丝合缝地贴在原地，不会留下偏移。
	 *
	 * @return 位移量（格），已夹到 {@code [0, RECOIL_DISTANCE]}
	 */
	private static float recoilOffset(WhirlwindLauncherEntity entity, float partialTick) {
		float age = entity.getFireAnimAge() + partialTick;
		float elapsed = age - WhirlwindLauncherEntity.FIRE_CHARGE_TICKS;
		if (elapsed <= 0.0F) {
			return 0.0F;
		}
		float t = Mth.clamp(elapsed / WhirlwindLauncherEntity.FIRE_RECOIL_TICKS, 0.0F, 1.0F);
		float eased;
		if (t < 0.5F) {
			float u = t / 0.5F;
			eased = 1.0F - (1.0F - u) * (1.0F - u);
		} else {
			float v = (t - 0.5F) / 0.5F;
			eased = 1.0F - v * v;
		}
		return RECOIL_DISTANCE * Mth.clamp(eased, 0.0F, 1.0F);
	}

	/**
	 * 本帧是否处在「蓄力发光」阶段（{@code age ∈ [0, FIRE_CHARGE_TICKS)}）。
	 *
	 * <p>用 {@code >= 0} 起头是必须的：空闲时年龄是 {@link WhirlwindLauncherEntity#FIRE_AGE_IDLE}
	 * （−1），加了 {@code partialTick} 之后是 −1..0 之间的小数，不挡住的话会在空闲帧里
	 * 判定成「正在蓄力」（0 落在区间里）。
	 */
	private static boolean isChargingForGlow(WhirlwindLauncherEntity entity, float partialTick) {
		float age = entity.getFireAnimAge() + partialTick;
		return age >= 0.0F && age < WhirlwindLauncherEntity.FIRE_CHARGE_TICKS;
	}

	// ------------------------------------------------------------------
	// 本体：上下浮动
	// ------------------------------------------------------------------

	/**
	 * 本体的上下浮动量（格）。正数 = 世界 +Y = 向上。
	 *
	 * <p>用 {@link Mth#sin} 且把 {@code partialTick} 也算进去，所以帧间是平滑的（不会按刻跳）。
	 * 相位接着 {@code tickCount} 走，周期 {@link #BOB_PERIOD_TICKS} 刻：30 刻 = 1.5 秒一个来回。
	 *
	 * <p>这个量只作用在 {@code block} 那一次绘制上（见类注释「叠加顺序」），
	 * 不写 {@code ModelPart.y}，所以不会和出生动画里 {@code block} 的 POSITION 通道互相覆盖。
	 */
	public static float bodyBobOffset(float ageInTicks) {
		// 公式的「唯一一份」已经搬到公共侧 WhirlwindLauncherEntity.bobOffsetAt(...)：
		// 服务端算发射点的 y 时用的就是它，两边不会再各算一套（见那边的类注释）。
		return WhirlwindLauncherEntity.bobOffsetAt(ageInTicks);
	}

	/**
	 * 本体在<b>世界空间</b>里的竖直浮动量（格，向上为正）。
	 *
	 * <p>为什么要单独有这一个方法：{@link #bodyBobOffset(float)} 返回的是「写进
	 * {@code poseStack.translate(0, bodyBob, 0)} 的那个数」，而那句 translate 位于
	 * {@code scale(-1, -1, 1)} 与 {@code scale(MODEL_SCALE)} <b>之后</b> ——
	 * 该空间里的 +Y 落到世界是 {@code -MODEL_SCALE} 倍
	 * （见 {@code submit} 里「本空间里的 (lx, ly, lz) 落到世界是 (-lx·S, -ly·S, lz·S)」那段）。
	 * 所以屏幕上本体真正的世界偏移是 {@code -MODEL_SCALE * bodyBobOffset(age)}，
	 * 符号和缩放都跟本地那个数不一样。
	 *
	 * <p><b>对外 API</b>：{@link WhirlwindLauncherCarriedBob}（I 组）读的就是本方法，
	 * 把这个世界偏移加到玩家的渲染姿态上。两处读同一个公式，以后调幅度不会一边动一边不动。
	 */
	public static float bodyBobWorldOffset(float ageInTicks) {
		return -MODEL_SCALE * bodyBobOffset(ageInTicks);
	}

	// ------------------------------------------------------------------
	// 本体：六向姿态
	// ------------------------------------------------------------------

	/**
	 * 本体旋转的支点（<b>模型空间</b> Y，格，+Y 向下）。
	 *
	 * <p>= <b>0.25</b> = 4/16（1.21.1 版里的历史取值，26.1.2 移植<b>不改</b>）。
	 * 本体的立方体是 {@code addBox(-6, -26, -6, 12, 12, 12)} + {@code PartPose.offset(0, 24, 0)}，
	 * 在模型空间占 y = −2..10 像素，中心 y = 4 像素 ⇒ 0.25 格。
	 *
	 * <p>绕自身中心转的好处：本体立方体的世界 AABB 在旋转前后不变
	 * （{@code RotationChainCheck}【D】段：六个朝向都是 x/z ±0.375、y 0.8750~1.6250，
	 * 这是乘 {@link #MODEL_SCALE} 之前的值；屏幕上再乘 0.8 ⇒ y 0.7000~1.3000），
	 * 所以「转朝向」不会让本体飘走、下沉或撞进旋风柱里，也不会和 {@link #MODEL_LIFT_Y} 打架。
	 *
	 * <p>浮动（{@link #BOB_AMPLITUDE}）<b>不</b>写在这里，而是叠在 {@code block} 那一次绘制的
	 * PoseStack 上（见类注释「叠加顺序」）：绕这个支点转完，再整块沿世界 Y 平移 bodyBob。
	 */
	public static final float BODY_PIVOT_Y = 4.0F / 16.0F;

	/**
	 * <b>常量开关</b>：本体是否跟着 facing 转。
	 *
	 * <p>{@code true}（默认，玩家要求）：本体自身的轴指到该朝向 —— facing = north 时喷嘴水平朝北，
	 * 与玩家规格「逻辑 facing = north → 喷嘴水平朝北」逐字一致。
	 *
	 * <p>{@code false}：本体永远保持建模时的竖直姿态（只有旋风柱和本体一起竖直站着），
	 * 朝向仅存在于逻辑字段里。
	 */
	public static final boolean BODY_TILTS_WITH_FACING = true;

	/** 坐标轴（带方向）。JOML 需要显式的轴向量，{@code com.mojang.math.Axis} 拿不到分量。 */
	private enum RotationAxis {
		X_POS(1, 0, 0), X_NEG(-1, 0, 0),
		Y_POS(0, 1, 0), Y_NEG(0, -1, 0),
		Z_POS(0, 0, 1), Z_NEG(0, 0, -1);

		final float x;
		final float y;
		final float z;

		RotationAxis(float x, float y, float z) {
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}

	/** 绕坐标轴转 {@code degrees} 度的四元数。 */
	private static Quaternionf axisRotation(float degrees, RotationAxis axis) {
		return new Quaternionf().rotationAxis((float) Math.toRadians(degrees), axis.x, axis.y, axis.z);
	}

	/**
	 * 六向姿态表（<b>模型空间</b>，相对姿态；{@link #BODY_TILTS_WITH_FACING} 为 false 时全部取单位旋转）。
	 *
	 * <p>取值由「把模型 <b>−Y</b> 送到该朝向」反解得到，数值由
	 * {@code .audit\orientation\ChainCheck.java}（JOML，与运行时同一份库）逐项验证。
	 * 每个姿态都是四元数，<b>一次成型</b>，不是三个欧拉角各转一次。
	 *
	 * <p>模型空间的喷嘴轴是 (0,−1,0)（= 贴图上带 3x3 黑口的 up 面），经 S = scale(−1,−1,1) 后基准是
	 * 世界 +Y；下面这六个四元数<b>恰好</b>把这条轴送到六个 {@code Direction} 方向（6/6 通过）。
	 * 原因是 90° 绕 X 会把 (0,−1,0) 先放倒到 ∓Z，再被 S 翻回来 —— 数值上等价于「世界绕 Z 转 ∓90°」。
	 * 反过来，把「世界空间绕轴角」直接当模型空间角度用（不取负）会错 4/6，所以这里<b>不要</b>改成那种写法。
	 */
	private static final java.util.Map<Direction, Quaternionf> BODY_POSES = buildBodyPoses();

	private static java.util.Map<Direction, Quaternionf> buildBodyPoses() {
		java.util.Map<Direction, Quaternionf> map = new java.util.EnumMap<>(Direction.class);
		if (!BODY_TILTS_WITH_FACING) {
			for (Direction d : Direction.values()) {
				map.put(d, new Quaternionf());
			}
			return java.util.Map.copyOf(map);
		}
		// 喷嘴朝上 = 与建模时完全一致，不需要任何旋转
		map.put(Direction.UP, new Quaternionf());
		// 喷嘴朝下 = 绕水平轴翻 180°
		map.put(Direction.DOWN, axisRotation(180.0F, RotationAxis.X_POS));
		// 水平：先「按 north 把本体倒下去」（90° 绕 X），再绕竖直轴偏航到目标方向
		map.put(Direction.NORTH, axisRotation(90.0F, RotationAxis.X_POS));
		map.put(Direction.SOUTH, axisRotation(-90.0F, RotationAxis.X_POS));
		map.put(Direction.EAST, new Quaternionf(axisRotation(90.0F, RotationAxis.Y_POS))
				.mul(axisRotation(90.0F, RotationAxis.X_POS)));
		map.put(Direction.WEST, new Quaternionf(axisRotation(-90.0F, RotationAxis.Y_POS))
				.mul(axisRotation(90.0F, RotationAxis.X_POS)));
		return java.util.Map.copyOf(map);
	}

	/**
	 * 从姿态 {@code a} 转到姿态 {@code b} 的相对旋转：{@code D = R_b ∘ R_a⁻¹}。
	 *
	 * <p>JOML 的乘法顺序（本类所有四元数运算都按这两条来）：
	 * <pre>
	 * new Quaternionf(A).mul(B)   作用顺序 = 先 B 后 A   （数学写法 A ∘ B）
	 * q.transform(v)              作用顺序同上
	 * </pre>
	 */
	private static Quaternionf deltaRotation(Direction from, Direction to) {
		if (from == to) {
			return new Quaternionf();
		}
		return new Quaternionf(bodyPoseFor(to)).mul(bodyPoseFor(from).invert());
	}

	/** 目标朝向的姿态四元数（副本，调用方可以随便改）。 */
	private static Quaternionf bodyPoseFor(Direction facing) {
		Quaternionf q = BODY_POSES.get(facing);
		return q == null ? new Quaternionf() : new Quaternionf(q);
	}

	/** 该实体在该朝向下本体的完整姿态（不含切换动画的插值）。 */
	public static Quaternionf targetBodyRotation(WhirlwindLauncherEntity entity) {
		return bodyPoseFor(entity.getFacing());
	}

	/**
	 * 该朝向下本体的<b>朝向轴</b>（世界空间单位向量）。
	 *
	 * <p>历史上它叫「喷嘴方向」（上一版本体上确实有一根喷嘴方柱，新导出已删除）；
	 * 现在这条轴就是「本体模型空间 −Y 那一面（带发射器小口的那一面）指向哪里」。
	 * 方法名保留 {@code nozzleDirection} 只是为了不动日志与自检的措辞。
	 *
	 * <p>链路逐字照抄 {@code submit()}：
	 * 模型空间里这条轴是 <b>(0,−1,0)</b>，先乘本体姿态，
	 * 再被 {@code scale(-1,-1,1)} 翻一下（x、y 取负），得到世界方向。
	 * 抬升与浮动都是平移，不改变方向。
	 */
	public static Vector3f nozzleDirection(Direction facing) {
		Vector3f v = bodyPoseFor(facing).transform(new Vector3f(0.0F, -1.0F, 0.0F), new Vector3f());
		return new Vector3f(-v.x, -v.y, v.z);
	}

	/** 旋风柱的轴向（世界空间）。柱子不参与任何朝向旋转，所以恒为 +Y —— 这里照样算一遍，供自检对照。 */
	public static Vector3f columnAxis() {
		Vector3f v = new Vector3f(0.0F, -1.0F, 0.0F); // 模型空间里柱子的「向上」
		return new Vector3f(-v.x, -v.y, v.z);
	}

	// ------------------------------------------------------------------
	// 切换动画
	// ------------------------------------------------------------------

	/** 切换朝向的动画时长（刻）。8 刻 = 0.4 秒，落在玩家要求的「6~10 刻」区间里。 */
	public static final float ROTATION_TICKS = 8.0F;

	/** 缓出指数：{@code p = 1 - (1 - t)^3}（放置动画那套 LINEAR 是导出文件写死的，这里是切换动画）。 */
	public static final float ROTATION_EASE_OUT_POWER = 3.0F;

	/**
	 * 本帧真正要 {@code mulPose} 的四元数：从「起始朝向」到「当前朝向」按缓出插值。
	 *
	 * <p>用 {@link Quaternionf#slerp} 而不是对欧拉角插值 —— 起点与终点确定之后，slerp 走球面最短弧，
	 * 中间每一帧都是这条弧上的一个确定姿态，不会出现「欧拉角各自插值」那种先歪再回正的抖动。
	 *
	 * @param elapsedTicks 已经过去多少刻；{@code >= ROTATION_TICKS} 视为动画已结束
	 */
	private static Quaternionf animatedRotation(Direction from, Direction to, float elapsedTicks) {
		if (from == to || elapsedTicks >= ROTATION_TICKS) {
			return bodyPoseFor(to);
		}
		if (elapsedTicks <= 0.0F) {
			return bodyPoseFor(from);
		}
		float t = Mth.clamp(elapsedTicks / ROTATION_TICKS, 0.0F, 1.0F);
		float eased = 1.0F - (float) Math.pow(1.0F - t, ROTATION_EASE_OUT_POWER);
		return new Quaternionf(bodyPoseFor(from)).slerp(bodyPoseFor(to), eased);
	}

	// ------------------------------------------------------------------
	// 本体瞄准微调（朝上发射 + 有落点 / 锁定生物时）
	// ------------------------------------------------------------------

	/**
	 * <b>本体瞄准倾斜的最大角度（度）。</b>
	 *
	 * <p>为什么必须有上限：落点几乎总在炮口<b>下方</b>附近（发射器立在地上，落点就在脚边），
	 * 一旦照「炮口 → 落点」原样摆姿态，倾角就超过 90° —— 本体整个翻过去、黑口朝下，
	 * 看上去就是<b>倒过来的</b>。倾斜只是「意思一下」的观感，限定成「最多侧倾 60°」即可。
	 */
	public static final float AIM_TILT_MAX_DEGREES = 60.0F;

	/**
	 * <b>倾斜过程动画的角速度（度 / 秒）。</b>
	 *
	 * <p>240°/s ⇒ 从竖直歪到 60° 约 0.25 秒，够慢到看得出「正在缓缓压低炮口」，
	 * 又不会慢到跟不上锁定生物跑动。
	 */
	public static final float AIM_TILT_DEGREES_PER_SECOND = 240.0F;

	/** 临近目标角度时开始减速的那一段（度）。让收尾是「贴上」而不是「撞上」。 */
	private static final float AIM_TILT_EASE_BAND_DEGREES = 10.0F;

	/**
	 * 每个实体一份的「瞄准倾斜状态」：<b>方位角 + 倾角</b>两个标量。
	 *
	 * <p>为什么不再直接插值四元数：直接 slerp 两个姿态时，中间帧走的是球面最短弧，
	 * 碰上「目标在正下方」这种接近 180° 的旋转，最短弧是<b>不确定</b>的
	 * （任意一根水平轴都能翻过去），本体就会随机地翻成肚皮朝上。
	 * 拆成「绕竖轴转多少（方位）+ 从竖直压低多少（倾角）」之后，
	 * 两者都是单调的标量，永远不会翻过头，也天然适合做过程动画。
	 *
	 * <p>放在渲染器里还要按实体分：渲染器实例是<b>一个类型一份</b>，
	 * 多个发射器各瞄各的落点，姿态不能串台。键用实体本身 + 弱引用，
	 * 实体被卸载后条目自然回收，不需要手动清理。
	 */
	private static final class AimTiltState {
		/** 方位角（度，世界空间，0 = +Z（南）、90 = +X（东））。 */
		float yawDeg;
		/** 倾角（度，0 = 竖直朝上，越大越朝水平压低）。 */
		float tiltDeg;
		/** 上一帧的时间戳（纳秒）；0 = 还没跑过第一帧。 */
		long lastNanos;
	}

	/** 每个实体一份的倾斜状态（弱引用，实体卸载后条目自然回收）。 */
	private final java.util.Map<WhirlwindLauncherEntity, AimTiltState> aimTiltStates =
			new java.util.WeakHashMap<>();

	/**
	 * <b>把「朝落点微调」叠到本体姿态上</b>（不需要瞄准时平滑地站回竖直）。
	 *
	 * <p>方向由 {@link WhirlwindLauncherEntity#aimDirection} 给出（炮口 → 落点 / 锁定生物），
	 * 拆成两个标量：
	 * <ul>
	 *   <li><b>方位角</b> {@link AimTiltState#yawDeg} = {@code atan2(aim.x, aim.z)}；</li>
	 *   <li><b>倾角</b> {@link AimTiltState#tiltDeg} = 瞄准方向与 +Y 的夹角，
	 *       再夹到 {@code [0, }{@link #AIM_TILT_MAX_DEGREES}{@code ]}（见该常量的注释：防止翻过去）。</li>
	 * </ul>
	 * 两个标量都以 {@link #AIM_TILT_DEGREES_PER_SECOND} 为上限逐帧靠近（按真实时间算，
	 * 与帧率无关），临近目标时再按 {@link #AIM_TILT_EASE_BAND_DEGREES} 减速 ⇒ 这就是「倾斜的过程动画」。
	 * 落点被清掉时目标变成 0°，本体同样是<b>缓缓站直</b>，不会「啪」一下弹回去。
	 *
	 * <p><b>姿态怎么算</b>：facing = UP 时 {@code pose(facing)} 是单位旋转，本体模型空间的炮口轴
	 * 是 {@code (0,−1,0)}；渲染链里 {@code scale(-1,-1,1)} 把它送到世界 +Y。
	 * 要让它朝方位 {@code yaw} 压低 {@code tilt} 度，世界空间的旋转轴是
	 * {@code cross(+Y, a) = (a.z, 0, −a.x)}（{@code a = (sin yaw, 0, cos yaw)}）。
	 * 而 {@code scale(-1,-1,1)} 是绕世界 Z 的 180° 旋转（行列式 +1，真旋转），
	 * 把世界轴共轭回模型空间就是 {@code (−a.z, 0, −a.x)} —— 角度不变。
	 * 于是 {@code R_model = axisAngle(tilt, −a.z, 0, −a.x)}，最终 {@code R_model ∘ base}。
	 *
	 * <p><b>跟随朝向已关闭</b>（{@link WhirlwindLauncherEntity#aimDirection} 恒返回
	 * {@code null}）—— 炮口恒为竖直朝上，这里每帧只是「把残余倾角平滑收回 0」，
	 * 即以前的倾斜段保留但不再有目标，纯当过渡动画用。
	 */
	private Quaternionf applyAimTilt(WhirlwindLauncherEntity entity, Quaternionf base, float partialTick) {
		AimTiltState state = this.aimTiltStates.computeIfAbsent(entity, e -> new AimTiltState());
		long now = System.nanoTime();
		// 首帧 / 卡顿 / 切窗口回来都会给出离谱的 dt，夹到 0.1 秒以内，避免「一帧跳到位」。
		float dt = state.lastNanos == 0L ? 0.0F : Mth.clamp((now - state.lastNanos) / 1.0E9F, 0.0F, 0.1F);
		state.lastNanos = now;

		// 只有「朝上」才谈得上朝落点压低炮口；其它朝向直接回 base ——
		// 此刻多半正在播切换动画（rotateFacing 本身就会清掉落点），没必要抬着一个残余倾角一起转。
		if (entity.getFacing() != Direction.UP) {
			state.tiltDeg = 0.0F;
			return base;
		}

		Vec3 aim = entity.aimDirection(partialTick);
		float targetYaw = state.yawDeg;
		float targetTilt = 0.0F;
		if (aim != null) {
			double horizontal = Math.hypot(aim.x, aim.z);
			// 目标几乎在正上/正下方时，方位角没有意义（atan2 会乱跳）—— 沿用上一次的方位。
			if (horizontal > 1.0E-4D) {
				targetYaw = (float) Math.toDegrees(Math.atan2(aim.x, aim.z));
			}
			float fromUp = (float) Math.toDegrees(Math.acos(Mth.clamp(aim.y, -1.0D, 1.0D)));
			targetTilt = Mth.clamp(fromUp, 0.0F, AIM_TILT_MAX_DEGREES);
		}

		float maxStep = AIM_TILT_DEGREES_PER_SECOND * dt;
		state.yawDeg = approachAngle(state.yawDeg, targetYaw, maxStep, AIM_TILT_EASE_BAND_DEGREES);
		state.tiltDeg = approachAngle(state.tiltDeg, targetTilt, maxStep, AIM_TILT_EASE_BAND_DEGREES);

		if (state.tiltDeg < 1.0E-3F) {
			return base;
		}

		double yawRad = Math.toRadians(state.yawDeg);
		float ax = (float) Math.sin(yawRad);
		float az = (float) Math.cos(yawRad);
		Quaternionf tilt = new Quaternionf().rotationAxis(
				(float) Math.toRadians(state.tiltDeg), -az, 0.0F, -ax);
		return tilt.mul(base);
	}

	/**
	 * 角度插值：沿最短弧朝 {@code target} 走，最多走 {@code maxStep} 度，临到终点再减速。
	 *
	 * <p>纯「速度限制」会在终点附近「撞一下」停住；这里按剩余角度
	 * （以 {@code easeBand} 为满速门槛）缩一下步长，收尾就是平滑贴上去的。
	 */
	private static float approachAngle(float current, float target, float maxStep, float easeBand) {
		if (maxStep <= 0.0F) {
			return current;
		}
		float delta = Mth.wrapDegrees(target - current);
		float distance = Math.abs(delta);
		if (distance < 1.0E-3F) {
			return target;
		}
		float factor = easeBand <= 0.0F ? 1.0F : Mth.clamp(distance / easeBand, 0.2F, 1.0F);
		float step = Math.min(distance, maxStep * factor);
		return Mth.wrapDegrees(current + Math.signum(delta) * step);
	}

	/** 这个旋转是不是「绕一根坐标轴」。判据：轴向量与 ±X / ±Y / ±Z 之一共线。 */
	private static boolean isAxisAligned(Quaternionf q) {
		AxisAngle4f aa = q.get(new AxisAngle4f());
		if (aa.angle < 1.0E-4F) {
			return true; // 单位旋转不挑轴
		}
		float len = (float) Math.sqrt(aa.x * aa.x + aa.y * aa.y + aa.z * aa.z);
		if (len < 1.0E-6F) {
			return true;
		}
		float ax = Math.abs(aa.x / len), ay = Math.abs(aa.y / len), az = Math.abs(aa.z / len);
		return (ax > 0.9999F && ay < 1.0E-4F && az < 1.0E-4F)
				|| (ay > 0.9999F && ax < 1.0E-4F && az < 1.0E-4F)
				|| (az > 0.9999F && ax < 1.0E-4F && ay < 1.0E-4F);
	}

	/** 把四元数写成「轴 + 角度」，只给日志用。 */
	private static String describe(Quaternionf q) {
		AxisAngle4f aa = q.get(new AxisAngle4f());
		return fmt((float) Math.toDegrees(aa.angle)) + "° about (" + fmt(aa.x) + ", " + fmt(aa.y) + ", " + fmt(aa.z) + ")";
	}

	/**
	 * 启动时自检（渲染器构造时跑一次，结论写进日志）。查四件事，全都不需要玩家进游戏：
	 * <ol>
	 *   <li>六个朝向的<b>本体朝向轴</b>（历史上叫「喷嘴方向」）必须正好等于该 {@code Direction}
	 *       的方向向量 —— 这一条直接钉死「north 时本体模型 −Y 那一面朝北」；</li>
	 *   <li>旋风柱轴向必须是世界 +Y（六个朝向都一样）—— 钉死「柱子竖直、不跟着躺」；</li>
	 *   <li>落地高度与本体对齐：整团最低点必须正好落在实体原点（y = 0），整团最高点 = 旋风柱顶
	 *       = 1.0500 格（未缩放前 1.3125）；本体（{@code block}）底面必须正好在世界 y
	 *       {@code 0.8750 × } {@link #MODEL_SCALE}（= 0.7000，本体坐在旋风柱上半段）；</li>
	 *   <li>轮换链「东→西→南→北→上→下→东」每一跳的相对旋转是单轴还是斜轴，以及相对旋转乘回起点
	 *       是否等于终点（防止表里两处写得不自洽）。</li>
	 * </ol>
	 * 斜轴那一跳（{@code 下→东}）是纯几何限制：刚体从「朝下」直接转到「朝东」必然绕斜轴，
	 * 而动画走 slerp 最短弧，中间帧依然是确定的姿态，不会抖。日志会把它标成 WARN 说明。
	 */
	private void validateOrientation() {
		boolean ok = true;

		// (1) 本体朝向轴（历史上这条日志措辞用的是「喷嘴方向」）
		// 只在「本体跟转」时检查：BODY_TILTS_WITH_FACING = false 是本工程提供的另一种设计
		// （本体永远竖直、朝向只存在于逻辑里），那时本体朝向轴恒朝上，这里就不该报错。
		if (BODY_TILTS_WITH_FACING) {
			for (Direction d : Direction.values()) {
				Vector3f nozzle = nozzleDirection(d);
				Vector3f want = new Vector3f(d.getStepX(), d.getStepY(), d.getStepZ());
				if (nozzle.distance(want) > 1.0E-3F) {
					FullFunnyMod.LOGGER.error("[whirlwind_launcher] 朝向 {} 自检失败：喷嘴落在 ({}, {}, {})，应为 ({}, {}, {})",
							d, fmt(nozzle.x), fmt(nozzle.y), fmt(nozzle.z), fmt(want.x), fmt(want.y), fmt(want.z));
					ok = false;
				}
			}
		} else {
			FullFunnyMod.LOGGER.info("[whirlwind_launcher] BODY_TILTS_WITH_FACING = false：本体不跟转，跳过喷嘴方向自检");
		}

		// (2) 旋风柱竖直
		Vector3f column = columnAxis();
		if (column.distance(new Vector3f(0.0F, 1.0F, 0.0F)) > 1.0E-3F) {
			FullFunnyMod.LOGGER.error("[whirlwind_launcher] 自检失败：旋风柱轴向 ({}, {}, {}) 不是竖直向上",
					fmt(column.x), fmt(column.y), fmt(column.z));
			ok = false;
		}

		// (3) 落地高度 + 「本体底面」自检
		//     模型空间（+Y 向下，单位像素）里三个关键面：
		//       wind_bottom 底面（模型最低点） = 24           → 世界 1.2 − 24×0.05 = 0.0000
		//       wind_top    顶面（整团最高点） = 3            → 世界 1.2 −  3×0.05 = 1.0500（×0.8 前是 1.3125）
		//       block       底面               = BLOCK_POSE_Y − 14 → 世界 0.8750 × MODEL_SCALE = 0.7000
		float modelBottom = MODEL_LIFT_Y - 24.0F * PIXEL;      // 0.0000  wind_bottom 底面
		float modelTop = MODEL_LIFT_Y - 3.0F * PIXEL;          // 1.0500  wind_top 顶面（整团最高点）
		float bodyBottom = MODEL_LIFT_Y - (WhirlwindLauncherModel.BLOCK_POSE_Y - 14.0F) * PIXEL; // 0.7000
		if (Math.abs(modelBottom) > 1.0E-4F) {
			FullFunnyMod.LOGGER.error("[whirlwind_launcher] 自检失败：模型最低点落在 y = {}，应正好在实体原点 0", fmt(modelBottom));
			ok = false;
		}
		// 本体抬高 0.875 格（BLOCK_POSE_Y 38 → 24，= 玩家导出 WhirlwindLauncher.java 的原值）。
		// 因此正确的不变量不再是"与最下层风底面齐平"，而是"本体底面 = 世界 y 0.8750（× MODEL_SCALE）"
		// （本体正好坐在旋风柱上半段）。
		if (Math.abs(bodyBottom - 0.8750F * MODEL_SCALE) > 1.0E-4F) {
			FullFunnyMod.LOGGER.error("[whirlwind_launcher] 自检失败：本体底面 y = {}，应为 0.8750（本体坐在旋风柱上半段；最下层风底面 y = {}）"
					+ "（BLOCK_POSE_Y 应为 24？当前 {}）",
					fmt(bodyBottom), fmt(modelBottom), WhirlwindLauncherModel.BLOCK_POSE_Y);
			ok = false;
		}

		// (4) 轮换链
		Direction cursor = Direction.NORTH;
		Quaternionf accumulated = new Quaternionf();
		int offAxisSteps = 0;
		for (int i = 0; i < 6; i++) {
			Direction next = WhirlwindLauncherEntity.nextFacing(cursor);
			Quaternionf delta = deltaRotation(cursor, next);
			if (isAxisAligned(delta)) {
				FullFunnyMod.LOGGER.info("[whirlwind_launcher] 本体切换 {} → {}：{} [单轴]", cursor, next, describe(delta));
			} else {
				offAxisSteps++;
				FullFunnyMod.LOGGER.warn("[whirlwind_launcher] 本体切换 {} → {}：{} [斜轴——刚体几何限制，slerp 走最短弧]",
						cursor, next, describe(delta));
			}
			Quaternionf composed = new Quaternionf(delta).mul(bodyPoseFor(cursor));
			if (Math.abs(Math.abs(composed.dot(bodyPoseFor(next))) - 1.0F) > 1.0E-4F) {
				FullFunnyMod.LOGGER.error("[whirlwind_launcher] 轮换表自检失败：{} → {} 的相对旋转乘回起点不等于终点", cursor, next);
				ok = false;
			}
			accumulated = new Quaternionf(delta).mul(accumulated);
			cursor = next;
		}
		if (Math.abs(Math.abs(accumulated.w) - 1.0F) > 1.0E-4F && !isAxisAligned(accumulated)) {
			FullFunnyMod.LOGGER.error("[whirlwind_launcher] 轮换表自检失败：走完一圈得到的不是合法姿态（w={}）", fmt(accumulated.w));
			ok = false;
		}

		if (ok) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] 朝向自检通过：六个朝向的本体朝向轴全部正确（north → −Z）、"
							+ "旋风柱恒竖直 (0,1,0)；整团 y {} ~ {}（0 = 实体原点 = 方块顶面，"
							+ "本体底面 {}）；轮换链上 {} 步为斜轴（刚体几何限制）；本体跟转 = {}",
					fmt(modelBottom), fmt(modelTop), fmt(bodyBottom), offAxisSteps, BODY_TILTS_WITH_FACING);
		}
	}

	// ------------------------------------------------------------------
	// 贴图 / 漂浮 / 日志开关
	// ------------------------------------------------------------------

	/**
	 * <b>常量开关</b>：贴图用哪一张。
	 * <ul>
	 *   <li>{@code true}（默认）→ {@link #CUSTOM_TEXTURE}：玩家 {@code .bbmodel} 里内嵌的那张 128x128
	 *       （Blockbench 里叫 {@code breeze_wind}），与模型 {@code texOffs} 一一对应；</li>
	 *   <li>{@code false} → {@link #VANILLA_TEXTURE}：原版旋风人的
	 *       {@code minecraft:textures/entity/breeze/breeze_wind.png}（更淡，alpha 只到 175）。</li>
	 * </ul>
	 */
	public static final boolean USE_CUSTOM_TEXTURE = true;

	/** 玩家给的贴图（128x128）。= 玩家 {@code .bbmodel} 三层内嵌贴图的合成结果。 */
	public static final Identifier CUSTOM_TEXTURE =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/entity/whirlwind_launcher.png");

	/**
	 * 改造前的贴图备份（128x128，只有旋风 + 本体那块纯白）。
	 *
	 * <p>与 {@link #CUSTOM_TEXTURE} 的差别<b>只在右下角那块发射器贴图</b>：x 0..128 / y 0..104
	 * 这 13312 个像素两边<b>逐像素相同</b>，所以可以安全地拿它做 A/B 对照。
	 *
	 * <p>{@link #USE_DISPENSER_TEXTURE} 为 false 时用它。
	 */
	public static final Identifier WIND_TEXTURE =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/entity/whirlwind_launcher_wind.png");

	/**
	 * <b>常量开关</b>：本体（{@code block}）用哪张图。
	 *
	 * <p>{@code true}（默认）：{@link #CUSTOM_TEXTURE} —— 本体 6 面取玩家贴图右下角那块
	 * 发射器 tile。本体模型空间 {@code -Y} 那一面（经 {@code scale(-1,-1,1)} 后是世界
	 * {@code +Y}，也就是 {@code UP} 朝向下朝上的那一面）取贴图 <b>(92,104)-(104,116)</b>，
	 * 那个 3x3 发射器小口就在这一面里。
	 *
	 * <p>{@code false}：{@link #WIND_TEXTURE}（改造前的图）。此时本体 6 个面会落在那块<b>纯白</b>区域上，
	 * 画面等价于「改造前的本体」（纯白）+「改造前的旋风」—— 正好可以用来做 A/B 对照。
	 */
	public static final boolean USE_DISPENSER_TEXTURE = true;

	/** 备用：原版旋风人的旋风贴图。 */
	public static final Identifier VANILLA_TEXTURE =
			Identifier.withDefaultNamespace("textures/entity/breeze/breeze_wind.png");

	/** 实际使用的贴图：优先看 {@link #USE_DISPENSER_TEXTURE}，再回落到 {@link #USE_CUSTOM_TEXTURE}。 */
	public static final Identifier TEXTURE = !USE_DISPENSER_TEXTURE
			? WIND_TEXTURE
			: (USE_CUSTOM_TEXTURE ? CUSTOM_TEXTURE : VANILLA_TEXTURE);

	/** <b>常量开关</b>：是否让贴图滚动（原版 {@code BreezeWindLayer} 的行为）。 */
	public static final boolean SCROLL_TEXTURE = true;

	/** 贴图滚动速度（UV / 刻）。原版 {@code BreezeWindLayer#xOffset} = {@code f * 0.02F}。 */
	public static final float TEXTURE_SCROLL_PER_TICK = 0.02F;

	/**
	 * <b>本体</b>（{@code block}）上下浮动的振幅（格）。这个名字下的量只作用在本体那一次绘制上
	 * （旋风柱不浮，理由见类注释）。
	 */
	public static final float BOB_AMPLITUDE = WhirlwindLauncherEntity.BOB_AMPLITUDE;

	/**
	 * <b>后坐位移的距离（格）。</b>玩家先要求「大约是待机动画上下浮动的两倍」
	 * （{@code 2 × }{@link #BOB_AMPLITUDE} = 0.06 格），后又要求「移动幅度翻倍」
	 * ⇒ {@code 4 × }{@link #BOB_AMPLITUDE} = 0.12 格。
	 *
	 * <p>方向是「发射方向的反方向」（{@code getFacing().getOpposite()}）——
	 * 炮口朝前喷，机身往后让。
	 *
	 * <p><b>只有本体（{@code block}）跟着后坐位移，旋风柱纹丝不动</b>。
	 * 所以这个平移写在本体那一次 {@code pushPose()} <b>里面</b>，而不是整团的世界空间里。
	 */
	public static final float RECOIL_DISTANCE = 4.0F * BOB_AMPLITUDE;

	/** 本体上下浮动的周期（刻）：30 刻 = 1.5 秒（数值在公共侧，见 {@link WhirlwindLauncherEntity#BOB_PERIOD_TICKS}）。 */
	public static final float BOB_PERIOD_TICKS = WhirlwindLauncherEntity.BOB_PERIOD_TICKS;

	/**
	 * 移动动画的「满幅速率」（格/刻）。
	 *
	 * <p>渲染器用 {@code intensity = clamp(moveSpeed / MOVE_FULL_SPEED, 0, 1)} 把同步过来的
	 * 水平速率折算成动画强度。取 <b>0.1</b> 的依据：原版玩家走路 = {@code 0.1} 格/刻，
	 * 疾跑 = 约 {@code 0.13} 格/刻。所以 0.1 让「走路就已经满幅」，疾跑同样是满幅
	 * （频率由 {@code WhirlwindLauncherModel#MOVE_BOB_RADIANS_PER_BLOCK} 自动变高），
	 * 只有「几乎没动」时才逐渐减弱到 0。
	 */
	public static final float MOVE_FULL_SPEED = 0.1F;

	/** 模型像素 → 格（原版模型 16 像素 = 1 格）。 */
	private static final float PIXEL = MODEL_SCALE / 16.0F;

	/**
	 * 打开后每 {@link #DEBUG_LOG_PERIOD_TICKS} 刻在 {@code latest.log} 里打印一次
	 * 放置动画的输入/输出与朝向诊断（无图形界面时核对用）。把周期改成 1 就能逐刻看。
	 */
	public static final boolean DEBUG_LOG_ANIMATION = false;

	/** 诊断日志的打印间隔（刻）。 */
	public static final int DEBUG_LOG_PERIOD_TICKS = 20;

	// ------------------------------------------------------------------
	// 提交顺序（26.1.2 的 order 桶）
	// ------------------------------------------------------------------

	/**
	 * 绘制顺序用的 order 桶（{@code SubmitNodeCollector#order(int)}）。
	 *
	 * <p><b>为什么必须分开</b>：26.1.2 的提交节点按 order 桶分组、桶按 key 升序绘制，
	 * 但<b>同一个桶内部是按 {@code RenderType} 散列（{@code HashMap}）分组的</b> ——
	 * 两条不同 RenderType 之间的先后顺序<b>不确定</b>。而本渲染器有三处
	 * 「必须按这个顺序」：
	 * <ol>
	 *   <li>本体先写深度、旋风后画（否则旋风贴图里那些全透明像素写进去的深度
	 *       会把本体挡掉 —— 老注释里那条「不透明度越低、模型缺的块越多」的病根）；</li>
	 *   <li>附魔光效紧跟在被描的几何<b>之后</b>（它的几何 = 模型几何，靠深度测试被自己挡掉）；</li>
	 *   <li>蓄力外轮廓反向壳必须<b>最后</b>（它要靠本体/旋风写好的深度被挡掉才成「一圈」）。</li>
	 * </ol>
	 * 所以每一趟各占一个桶。桶号只决定先后，数值本身没有其它含义。
	 */
	private static final int ORDER_BODY = 0;
	private static final int ORDER_BODY_GLINT = 1;
	private static final int ORDER_WIND = 2;
	private static final int ORDER_WIND_GLINT = 3;
	private static final int ORDER_WIND_OUTLINE = 4;

	// 说明：改装物（物品）<b>不单独占桶</b>（本来想给它一个 2 号桶，但
	// {@code ItemEntityRenderer#renderMultipleFromCount} 的形参类型是 {@code SubmitNodeCollector}，
	// 而 {@code order(int)} 返回的 {@code OrderedSubmitNodeCollector} 是它的<b>父</b>接口，传不过去），
	// 所以改装物提交到默认桶（= ORDER_BODY）。顺序刚好仍然是「本体之后、旋风之前」：
	// {@code FeatureRenderDispatcher} 在同一个桶内按「模型 → 模型部件 → 名牌 → 文字 → <b>物品</b> →
	// 方块 → 自定义几何」绘制，本体是模型部件 ⇒ 物品一定排在本体之后；旋风在更后面的桶里。
	// 唯一的行为差异：若改装物用的是<b>不透明</b>物品管线（{@code itemCutout} 之类），
	// 它会被分到不透明批、在所有半透明提交之前画 —— 观感仍然正确（改装物恒在旋风柱内、
	// 本体底面之下，旋风只是半透明地盖在它上面）。详见 {@link #renderExtras}。

	// ------------------------------------------------------------------
	// 实例字段
	// ------------------------------------------------------------------

	/**
	 * 「只画本体」的模型分身。
	 *
	 * <p>为什么要两个实例：26.1.2 的 {@code submitModel} 画的是<b>整棵模型</b>，
	 * 而可见性是写在 {@code ModelPart} 上的实例状态 —— 同一个实例没法同时
	 * 「这一趟只画本体」「下一趟只画旋风」。{@code EntityModelSet#bakeLayer}
	 * 每次都新建一棵 {@code ModelPart} 树，所以烘两次就得到两个互不干扰的分身。
	 */
	private final WhirlwindLauncherLayerModel bodyModel;

	/** 「只画三层风」的模型分身（蓄力外轮廓那一趟也用它）。 */
	private final WhirlwindLauncherLayerModel windModel;

	/** 把 {@link ItemStack} 解析成 {@link ItemClusterRenderState}（原版掉落物那一套）。 */
	private final ItemModelResolver itemModelResolver;

	/**
	 * 画改装物时给「一堆物品散开」用的随机源（与 {@code ItemEntityRenderer} 同一个用法：
	 * {@code renderMultipleFromCount} 内部会先 {@code setSeed(state.seed)}）。
	 */
	private final RandomSource extraRandom = RandomSource.create();

	/** 本帧用过的两个 RenderType 的说明串（只给日志看，不参与渲染逻辑）。 */
	private String lastWindRenderType = "(未绘制)";
	private String lastBodyRenderType = "(未绘制)";

	/** 本帧的移动动画输入（只给日志看）：同步过来的水平速率、折算出的强度、相位用的累计位移。 */
	private String lastMoveInfo = "(未绘制)";

	public WhirlwindLauncherRenderer(EntityRendererProvider.Context context) {
		super(context);
		// 同一层烘两次 ⇒ 两棵独立的 ModelPart 树（见 bodyModel 的注释）。
		this.bodyModel = new WhirlwindLauncherLayerModel(context.bakeLayer(WhirlwindLauncherModel.LAYER_LOCATION), true);
		this.windModel = new WhirlwindLauncherLayerModel(context.bakeLayer(WhirlwindLauncherModel.LAYER_LOCATION), false);
		this.itemModelResolver = context.getItemModelResolver();
		// 构造时把六向姿态自检一遍（本体朝向轴 / 柱子轴向 / 落地高度 / 轮换链），结论写进 latest.log。
		// 放在这里而不是 static 块：日志系统要等 FML 初始化完才可用。
		this.validateOrientation();
	}

	@SubscribeEvent
	public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
		event.registerEntityRenderer(FullFunnyModEntities.WHIRLWIND_LAUNCHER.get(), WhirlwindLauncherRenderer::new);
	}

	@SubscribeEvent
	public static void registerLayerDefinitions(EntityRenderersEvent.RegisterLayerDefinitions event) {
		event.registerLayerDefinition(WhirlwindLauncherModel.LAYER_LOCATION, WhirlwindLauncherModel::createBodyLayer);
	}

	// ------------------------------------------------------------------
	// 26.1.2：RenderState
	// ------------------------------------------------------------------

	@Override
	public WhirlwindLauncherRenderState createRenderState() {
		return new WhirlwindLauncherRenderState();
	}

	/**
	 * 把本体那份 {@code ModelPart} 树包一层，补上「渲染器每帧算出来的动画」。
	 *
	 * <p>26.1.2 的 {@code ModelFeatureRenderer} 会在<b>绘制时</b>对每个提交节点调一次
	 * {@code model.setupAnim(state)}，然后立刻 {@code renderToBuffer}。
	 * 旧的渲染器是「自己 setupAnim → animatePlace → applyMoveAnimation → 立刻画」，
	 * 那条链在延迟提交之后没法照写（同类型所有发射器共用一个模型实例，
	 * 抽取与绘制是两批，姿态会互相踩）。所以：
	 * <ol>
	 *   <li>渲染器把 {@code animatePlace} / {@code applyMoveAnimation} 需要的量
	 *       （{@code birthStarted / birthAge / walkDist / moveIntensity}）放进
	 *       {@link WhirlwindLauncherRenderState}；</li>
	 *   <li>本子类在 {@code super.setupAnim(state)}（= 复位 + 三层画圆）之后按 state 的值
	 *       <b>追加</b>这两层动画 —— 顺序与方法体都与旧渲染器逐字一致；</li>
	 *   <li>顺手写「这一趟只画哪一组」的可见性。每个分身只写自己那棵树，所以互不干扰。</li>
	 * </ol>
	 */
	private static final class WhirlwindLauncherLayerModel extends WhirlwindLauncherModel {

		/** true = 只画本体 {@code block}；false = 只画三层风。 */
		private final boolean bodyLayer;

		WhirlwindLauncherLayerModel(ModelPart root, boolean bodyLayer) {
			super(root);
			this.bodyLayer = bodyLayer;
		}

		@Override
		public void setupAnim(EntityRenderState state) {
			// = resetPose() + 原版 BreezeModel#setupAnim 的三层画圆（顺序：复位必须在动画之前，
			//   否则动画的 Y 偏移会逐帧累加）。
			super.setupAnim(state);

			// ---- 出生(Birth)动画：原版动画系统（AnimationDefinition + AnimationState）----
			// 旧代码的判据：只有「还没播完」时才启动并补刻数；已经播完的实体（例如从存档载入的旧发射器）
			// 干脆不启动，于是它直接呈现静止姿态 —— 也就是「末帧姿态」，不会被从头重播一次。
			if (state instanceof WhirlwindLauncherRenderState own) {
				if (own.birthStarted) {
					this.animatePlace(own.birthAnimation, WhirlwindLauncherAnimation.BIRTH, own.birthAge);
				}
				// ---- 移动动画：只有旋风三层上下颠；本体（block）不参与，保持待机 ----
				this.applyMoveAnimation(own.walkDist, own.moveIntensity);
			}

			// ---- 这一趟只画哪一组 ----
			boolean drawBody = this.bodyLayer;
			this.block().visible = drawBody;
			this.windTop().visible = !drawBody;
			this.windMiddle().visible = !drawBody;
			this.windBottom().visible = !drawBody;
		}
	}

	/**
	 * 「旋风发射器」的渲染状态：26.1.2 下实体的数据必须先抽到这里，绘制阶段只读它。
	 *
	 * <p>字段与 1.21.1 版渲染器里那几个「渲染期本地变量」一一对应，只是挪到了状态对象上 ——
	 * 这是「先抽取、后绘制」范式的必然要求，也是「同类型多个发射器各自独立」的前提。
	 */
	public static class WhirlwindLauncherRenderState extends EntityRenderState {

		/** 出生动画的状态机。26.1.2 的 {@link AnimationState} 只存一个起始刻，所以不会串台。 */
		private final AnimationState birthAnimation = new AnimationState();

		/** 本帧是否要播出生动画（{@code elapsed < LENGTH_TICKS} 才播，播完就保持末帧）。 */
		private boolean birthStarted;

		/** 喂给动画系统的「缓出后的年龄（刻）」，见 {@code easedBirthAge}。 */
		private float birthAge;

		/** 移动动画的相位来源（= 实体的 {@code moveDist}，旧版 {@code walkDist}）。 */
		private float walkDist;

		/** 移动动画的强度 0..1（{@code clamp(moveSpeed / MOVE_FULL_SPEED, 0, 1)}）。 */
		private float moveIntensity;

		/** 旋风（含蓄力外轮廓）的顶点颜色 ARGB：由 {@code windOpacity} 线性映射而来。 */
		private int windColor = -1;

		/** 本体这一层的世界竖直浮动（格）。 */
		private float bodyBob;

		/** 开火后坐位移（格，0 = 没在后坐）。 */
		private float recoil;

		/** 本帧本体要乘的四元数（含切换动画插值 + 瞄准微调）。 */
		private Quaternionf bodyRotation = new Quaternionf();

		/** 本帧朝向（后坐方向用它取反）。 */
		private Direction facing = Direction.UP;

		/** 本帧的 UV 滚动量（{@code (age * TEXTURE_SCROLL_PER_TICK) % 1}，只喂给旋风那一支）。 */
		private float windScroll;

		/** 本帧是否处在蓄力发光阶段。 */
		private boolean charging;

		/** 改装物里是否有附魔物品 ⇒ 整团模型加附魔光效。 */
		private boolean extraGlint;

		/** 本帧要画进旋风柱里的改装物（已解析成物品渲染状态）。 */
		private final List<ExtraItem> extras = new ArrayList<>();

		/** 一件改装物：物品渲染状态 + 左右排开的 x + 浮动相位用的序号。 */
		private static final class ExtraItem {
			private final ItemClusterRenderState cluster = new ItemClusterRenderState();
			private float x;
			private int index;
		}
	}

	// ------------------------------------------------------------------
	// 26.1.2：抽取（唯一拿得到实体的阶段）
	// ------------------------------------------------------------------

	@Override
	public void extractRenderState(WhirlwindLauncherEntity entity, WhirlwindLauncherRenderState state, float partialTick) {
		super.extractRenderState(entity, state, partialTick);

		float age = entity.tickCount + partialTick;

		// ---- 改装物：走 DATA_AMMO_SYNC（实体数据），所以 GUI 关着、别人开着也拿得到；
		//      同一份数据同时供两件事用：① 画进旋风柱里的物品 ② 有附魔改装物 ⇒ 整团模型加附魔光效。
		List<ItemStack> extras = entity.getSyncedExtraStacks();
		boolean extraGlint = false;
		for (ItemStack extra : extras) {
			if (extra.hasFoil()) {
				extraGlint = true;
				break;
			}
		}
		state.extraGlint = extraGlint;

		// ---- 放置动画：已过多少刻 ----
		float elapsedTicks = elapsedBirthTicks(entity, partialTick);
		state.birthStarted = elapsedTicks < WhirlwindLauncherAnimation.LENGTH_TICKS;
		if (state.birthStarted) {
			// start() 只记「起始刻」；紧接着 animate(...) 会按绝对年龄自动累计出 elapsed。
			// 已经播完的实体（从存档载入的旧发射器）不启动 ⇒ 直接呈现静止/末帧姿态。
			state.birthAnimation.start(entity.tickCount - (int) elapsedTicks);
		}
		state.birthAge = easedBirthAge(elapsedTicks);

		// ---- 移动动画：只有旋风三层上下颠；本体（block）不参与 ----
		// 强度取「服务端每刻同步过来的水平速率」而不是「位置差」：
		//   目标速率 0.1 格/刻（走路）就满幅，所以走路/疾跑/被大跳带着走都是满幅，
		//   只有「被别的东西以极小速度推着挪」才会是小幅 —— 那种情况下不该有奔跑动画。
		// 相位取走路的累计位移，停下来它就不涨，颠动立刻停住。
		// PORT-TODO(26.1.2 的 Entity 没有 walkDistO)：1.21.1 这里写的是
		//   Mth.lerp(partialTick, entity.walkDistO, entity.walkDist)，即「上一刻 → 这一刻」的相位插值。
		//   26.1.2 把 walkDist 改名成 moveDist，并且**没有**配套的 O 值；而相位必须按「刻边界」插值，
		//   在渲染器里靠「每帧缓存上一帧的值」还原不出来（同一刻的第二帧就会把 O 值抹平成当前值）。
		//   影响：只有旋风三层的上下颠在帧间走「刻级台阶」（每刻约 0.1 弧度，60fps 下肉眼几乎不可见）；
		//   本体、朝向、后坐、不透明度等一切数值都不受影响。
		//   要彻底恢复，需要由实体侧（L 组 WhirlwindLauncherEntity）多保存一个 moveDistO 字段，
		//   这里再改回 Mth.lerp(partialTick, entity.moveDistO, entity.moveDist) —— 渲染器单方面做不到。
		float moveIntensity = Mth.clamp(entity.getDisplayedMoveSpeed() / MOVE_FULL_SPEED, 0.0F, 1.0F);
		float walkDist = entity.moveDist;
		state.moveIntensity = moveIntensity;
		state.walkDist = walkDist;
		this.lastMoveInfo = "moveSpeed=" + fmt(entity.getMoveSpeed()) + " intensity=" + fmt(moveIntensity)
				+ " walkDist=" + fmt(walkDist);

		// ---- 本体的轻微上下浮动：±0.03 格，周期 30 刻（1.5 秒）；只作用在 block 那一次绘制上 ----
		state.bodyBob = bodyBobOffset(age);

		// ---- 六向朝向：本帧本体要用的姿态（含切换动画插值）----
		Direction targetFacing = entity.getFacing();
		state.facing = targetFacing;
		float rotationElapsed = entity.elapsedRotationTicks(partialTick);
		Direction fromFacing = targetFacing;
		boolean rotating = false;
		if (rotationElapsed < ROTATION_TICKS) {
			fromFacing = entity.getRotationFromFacing();
			rotating = fromFacing != targetFacing;
		}
		Quaternionf bodyRotation = rotating
				? animatedRotation(fromFacing, targetFacing, rotationElapsed)
				: bodyPoseFor(targetFacing);
		// 朝上且有落点 / 锁定生物 ⇒ 本体朝落点方向连续微调（applyAimTilt 内部会做逐帧平滑）。
		bodyRotation = applyAimTilt(entity, bodyRotation, partialTick);
		state.bodyRotation = bodyRotation;

		// ---- 开火动画的两个本帧量（蓄力发光 / 后坐位移）----
		state.charging = isChargingForGlow(entity, partialTick);
		state.recoil = recoilOffset(entity, partialTick);

		// ---- 旋风不透明度（玩家：「空手右键一次，旋风的不透明度减少 1%」）----
		// 服务端把 1..100 同步下来，这里线性映射成顶点 alpha；RGB 保持纯白，
		// 于是「变淡」只是透明度变化、不改色相。蓄力外轮廓也属于「旋风」，跟着同一个不透明度淡出。
		state.windColor = windVertexColor(entity.getWindOpacity());

		// ---- 改装物：解析成物品渲染状态（原版掉落物那一套：item + count + seed）----
		state.extras.clear();
		int count = extras.size();
		for (int i = 0; i < count; i++) {
			ItemStack stack = extras.get(i);
			if (stack.isEmpty()) {
				continue;
			}
			WhirlwindLauncherRenderState.ExtraItem extra = new WhirlwindLauncherRenderState.ExtraItem();
			extra.cluster.extractItemGroupRenderState(entity, stack, this.itemModelResolver);
			// 左右对称排开（只有一个时正好居中）。序号 i 同时是上下浮动的相位偏移。
			extra.x = count == 1 ? 0.0F : (i - (count - 1) * 0.5F) * EXTRA_SPACING;
			extra.index = i;
			state.extras.add(extra);
		}

		// ---- 诊断日志用的两个「本帧将要用到的 RenderType」说明串 ----
		float scroll = SCROLL_TEXTURE ? (age * TEXTURE_SCROLL_PER_TICK) % 1.0F : 0.0F;
		state.windScroll = scroll;
		this.lastWindRenderType = "breezeWind(scroll=" + fmt(scroll) + ")"
				+ (state.charging ? " + windOutline(蓄力:放大1像素反向壳+emissive+CULL)" : "");
		this.lastBodyRenderType = "entityTranslucent(no-scroll)";

		if (DEBUG_LOG_ANIMATION && entity.tickCount % DEBUG_LOG_PERIOD_TICKS == 0) {
			// 绘制时框架还会再 setupAnim 一遍，值完全相同；这里先算一次只是为了让日志
			// 读到「本帧真正会画出来的」ModelPart 值（而不是上一帧的残留）。
			this.windModel.setupAnim(state);
			logAnimationState(entity, elapsedTicks, partialTick, state);
			logFacing(entity, fromFacing, targetFacing, rotationElapsed, bodyRotation);
			logRenderTypes(entity, state.bodyBob, scroll);
		}
	}

	// ------------------------------------------------------------------
	// 26.1.2：提交（绘制阶段，只读 state）
	// ------------------------------------------------------------------

	@Override
	public void submit(WhirlwindLauncherRenderState state, PoseStack poseStack,
			SubmitNodeCollector submitNodeCollector, CameraRenderState camera) {
		int light = state.lightCoords;

		// ⚠️ 旧的「取一个 RenderType → 立刻画完 → 再取下一个」那条规矩（注释里
		//    {@code IllegalStateException: Not building!} 的教训）在 26.1.2 变成了
		//    「每一趟用不同的 order 桶」，见 ORDER_BODY ~ ORDER_WIND_OUTLINE 的注释。

		poseStack.pushPose();

		// ---- ① 抬升：把模型最低点抬到实体原点（= 被点方块的顶面）上 ----
		// 必须写在 scale 之前（早先版本写在之后，于是抬升变成了下沉，整团陷进下方方块）。
		// 后坐位移<b>不</b>写在这里：玩家要求「只有发射器方块部分移动」，旋风柱完全不受后坐影响。
		poseStack.translate(0.0D, MODEL_LIFT_Y, 0.0D);

		// ---- ② 翻正：Blockbench「渲染空间」的 Y 翻转（逐字照抄原版 LivingEntityRenderer）----
		// .bbmodel 的 meta.modded_entity_flip_y = true ⇒ 导出的 PartPose 是渲染空间的，
		// 配合这一下才「本体在上、旋风柱在下」地立起来。
		poseStack.scale(-1.0F, -1.0F, 1.0F);
		// 模型整体缩到原来的 0.8 倍（放在翻正之后，于是支点/浮动/抬升都按同一比例走）
		poseStack.scale(MODEL_SCALE, MODEL_SCALE, MODEL_SCALE);

		// ---- ③ 本体：不滚动 + 轻微上下浮动 + 开火后坐 ----
		// 三层变换的顺序（PoseStack 是「后写的先作用」，所以作用顺序是从下往上读）：
		//   ① translate(0, BODY_PIVOT_Y, 0)      把原点挪到本体几何中心
		//   ② mulPose(bodyRotation)              绕该中心转到 facing（模型空间）
		//   ③ translate(0, -BODY_PIVOT_Y, 0)     挪回去
		//   ④ translate(0, bodyBob, 0)           最后才整体沿世界竖直方向浮动
		// 读法：本体先被绕自身中心旋转，再整块沿世界 Y 平移 bodyBob。
		poseStack.pushPose();
		// 后坐：此处 poseStack 已经吃过 translate(0, MODEL_LIFT_Y, 0) → scale(-1,-1,1) → scale(MODEL_SCALE)：
		// 本空间里的 (lx, ly, lz) 落到世界是 (-lx·S, -ly·S, lz·S)（S = MODEL_SCALE），
		// 反过来要把「世界偏移 w」写进来就是 (-wx/S, -wy/S, wz/S)。
		// 方向取 facing 的反向：炮口朝哪边喷，方块本体就往反方向让。与 bodyBob 同为纯平移，先后无所谓。
		if (state.recoil > 0.0F) {
			Direction recoilDirection = state.facing.getOpposite();
			poseStack.translate(-recoilDirection.getStepX() * state.recoil / MODEL_SCALE,
					-recoilDirection.getStepY() * state.recoil / MODEL_SCALE,
					recoilDirection.getStepZ() * state.recoil / MODEL_SCALE);
		}
		poseStack.translate(0.0D, state.bodyBob, 0.0D);
		poseStack.translate(0.0D, BODY_PIVOT_Y, 0.0D);
		poseStack.mulPose(state.bodyRotation);
		poseStack.translate(0.0D, -BODY_PIVOT_Y, 0.0D);
		// bodyModel 只让 block 可见 ⇒ 这一趟就是「只有本体」；entityTranslucent 没有 UV 偏移，本体贴图静止。
		submitNodeCollector.order(ORDER_BODY).submitModel(this.bodyModel, state, poseStack, bodyRenderType(),
				light, OverlayTexture.NO_OVERLAY, -1, null, 0, null);
		// 有附魔改装物 ⇒ 本体也描一层附魔光效（紧跟在本体之后的那一个桶）。
		if (state.extraGlint) {
			submitNodeCollector.order(ORDER_BODY_GLINT).submitModel(this.bodyModel, state, poseStack, EXTRA_GLINT,
					light, OverlayTexture.NO_OVERLAY, -1, null, 0, null);
		}
		poseStack.popPose();

		poseStack.popPose();

		// ---- ④ 改装物画进旋风柱里（实体本地坐标：世界对齐、y 向上）----
		// 顺序：旋风（breezeWind）会写深度，物品若画在它<b>后面</b>就会被那层「看不见的深度」挡掉；
		// 画在它<b>前面</b>则旋风只是半透明地盖在物品上 ⇒ 正好是「在旋风里面」的观感。
		renderExtras(poseStack, submitNodeCollector, state);

		poseStack.pushPose();
		poseStack.translate(0.0D, MODEL_LIFT_Y, 0.0D);
		poseStack.scale(-1.0F, -1.0F, 1.0F);
		poseStack.scale(MODEL_SCALE, MODEL_SCALE, MODEL_SCALE);

		// ---- ⑤ 旋风柱（滚动）----
		// 这一支只受「抬升 + 翻正」影响，不加任何朝向旋转 → 永远竖直。
		// windModel 只让三层风可见；windColor 逐顶点写进 alpha ⇒ 不透明度降低只是「变淡」。
		submitNodeCollector.order(ORDER_WIND).submitModel(this.windModel, state, poseStack,
				windRenderType(state.windScroll), light, OverlayTexture.NO_OVERLAY, state.windColor, null, 0, null);

		// 有附魔改装物 ⇒ 旋风柱也描一层附魔光效（玩家要的是「整个模型有附魔光效」）。
		if (state.extraGlint) {
			submitNodeCollector.order(ORDER_WIND_GLINT).submitModel(this.windModel, state, poseStack, EXTRA_GLINT,
					light, OverlayTexture.NO_OVERLAY, -1, null, 0, null);
		}

		// ---- ⑥ 蓄力发光的「外轮廓反向壳」----
		// 与物品 highlight 同一套：放大 1 像素 + 只留背面 + 自发光 + full bright
		// ⇒ 本体轮廓外一圈自发光描边（细节见 WIND_OUTLINE_PIPELINE 的注释）。
		// 顺序：必须放在本体（以及普通旋风）之后 —— 反向壳要被它们挡住才成「一圈」，
		// 所以它是最后一个 order 桶。几何用旋风三支（玩家说的就是「旋风发光」）。
		if (state.charging) {
			poseStack.pushPose();
			poseStack.translate(0.0D, OUTLINE_PIVOT_Y, 0.0D);
			// X 取负 ⇒ 行列式为负 ⇒ 绕序翻转（剔除方向跟着翻，留下的是背面）。
			// 旋风三支关于 x = 0 对称，所以镜像不改形状。
			poseStack.scale(-OUTLINE_INFLATE, OUTLINE_INFLATE, OUTLINE_INFLATE);
			poseStack.translate(0.0D, -OUTLINE_PIVOT_Y, 0.0D);
			submitNodeCollector.order(ORDER_WIND_OUTLINE).submitModel(this.windModel, state, poseStack, windOutlineType(),
					LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, state.windColor, null, 0, null);
			poseStack.popPose();
		}

		poseStack.popPose();

		super.submit(state, poseStack, submitNodeCollector, camera);
	}

	/**
	 * <b>剔除盒</b>：26.1.2 里「向实体要剔除盒」的钩子（{@code Entity#getBoundingBoxForCulling}）
	 * 已经被移除，等价钩子搬到了渲染器上 —— {@code EntityRenderDispatcher#shouldRender} 走的是
	 * {@link EntityRenderer#shouldRender} → 本方法（再 {@code inflate(0.5)}）。
	 *
	 * <p>所以这里把实体自己那份「2 格见方、往上 1.8 格」的宽松盒接过来
	 * （旋风柱从原点一直长到约 1.05 格、横向 ±0.6 格），否则剔除会按真实碰撞箱
	 * （1.0 × 1.375）算，极端斜视角下旋风柱顶端可能被提前剔除。
	 */
	@Override
	protected AABB getBoundingBoxForCulling(WhirlwindLauncherEntity entity) {
		return entity.getBoundingBoxForCulling();
	}

	/**
	 * <b>把改装物画成「旋风柱里旋转的掉落物」。</b>
	 *
	 * <p>姿态逐条照抄原版 {@code ItemEntityRenderer}：
	 * <ul>
	 *   <li>自转 {@code spin = (age + partialTick) / 20}（弧度；见 {@code ItemEntity#getSpin}）
	 *       ⇒ 约 6.3 秒一圈，与掉落物完全同速；</li>
	 *   <li>上下轻微浮动 {@code sin(age / 10 + i) * 0.1 + 0.1}；</li>
	 *   <li>再抬「物品模型底面到 GROUND 平面」那一点补偿（26.1.2 原版用
	 *       {@code -bbox.minY + 0.0625}，见 {@link #EXTRA_ITEM_MIN_HOVER_HEIGHT}）；</li>
	 *   <li>最后交给 {@link ItemEntityRenderer#renderMultipleFromCount} 提交 —— 它自己处理
	 *       「一堆物品散开」和「扁平物品沿 Z 排开」，和掉落物一模一样。</li>
	 * </ul>
	 *
	 * <p>位置：柱心（x = 0、z = 0），高度 {@link #EXTRA_BASE_Y}。多个改装物沿 X 左右对称排开
	 * （间距 {@link #EXTRA_SPACING}），只有一个时正好居中。
	 *
	 * <p>调用点在本体之后、旋风之前（见 {@code submit} 里的注释）。
	 */
	private void renderExtras(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, WhirlwindLauncherRenderState state) {
		if (state.extras.isEmpty()) {
			return;
		}
		float age = state.ageInTicks;
		// 与 ItemEntity#getSpin 同一条公式（弧度）。
		float spin = age / 20.0F;
		// 桶：改装物提交到<b>默认桶</b>（不单独 order），理由见 ORDER_* 常量下面的说明 ——
		// 同一个桶内「模型部件」先于「物品」绘制，所以「本体 → 改装物 → 旋风」这个顺序天然成立。
		for (WhirlwindLauncherRenderState.ExtraItem extra : state.extras) {
			ItemClusterRenderState cluster = extra.cluster;
			float bob = Mth.sin(age / 10.0F + extra.index) * 0.1F + 0.1F;
			// 26.1.2：物品在 GROUND 变换后的包围盒由 ItemStackRenderState 直接给出。
			float groundLift = -(float) cluster.item.getModelBoundingBox().minY + EXTRA_ITEM_MIN_HOVER_HEIGHT;
			poseStack.pushPose();
			poseStack.translate(extra.x, EXTRA_BASE_Y + bob + groundLift * EXTRA_ITEM_SCALE, 0.0D);
			poseStack.mulPose(Axis.YP.rotation(spin));
			poseStack.scale(EXTRA_ITEM_SCALE, EXTRA_ITEM_SCALE, EXTRA_ITEM_SCALE);
			ItemEntityRenderer.renderMultipleFromCount(poseStack, submitNodeCollector, state.lightCoords, cluster, this.extraRandom);
			poseStack.popPose();
		}
	}

	/**
	 * <b>把「1..100 的不透明度」换算成顶点颜色（ARGB）。</b>
	 *
	 * <p>{@code ModelPart#render(PoseStack, VertexConsumer, int, int, int)} 的第 5 个参数
	 * 会原样写进每个顶点的颜色，而旋风走的是 {@code breezeWind} ⇒
	 * {@code BlendFunction.TRANSLUCENT}，混合时读的就是这个 alpha。分子/分母都取整数常量，
	 * 映射是线性的：
	 * <pre>
	 *   opacity 100 ⇒ alpha 255（与改动前完全一样）
	 *   opacity  50 ⇒ alpha 128
	 *   opacity   1 ⇒ alpha   3（几乎透明，只剩一点点风）
	 * </pre>
	 * RGB 一律 {@code 0xFFFFFF}：变淡<b>不</b>改色相，免得玩家以为「旋风变黄了」。
	 */
	private static int windVertexColor(int opacityPercent) {
		int alpha = Math.round(opacityPercent * 255.0F / (float) WhirlwindLauncherEntity.WIND_OPACITY_MAX);
		alpha = Mth.clamp(alpha, 0, 255);
		return (alpha << 24) | 0xFFFFFF;
	}

	/**
	 * 诊断日志：把本帧两次绘制实际用的 RenderType、滚动量、本体的浮动量打出来。
	 *
	 * <pre>
	 *   wind= breezeWind(scroll=0.xxx)      ← 旋风那一支，带 UV 偏移
	 *   body= entityTranslucent(no-scroll)  ← ♥ 本体，不带 UV 偏移
	 *   bodyBob=±0.0xx 格                    ← ♥ 只加在本体上的浮动
	 * </pre>
	 */
	private void logRenderTypes(WhirlwindLauncherEntity entity, float bodyBob, float scroll) {
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] renderType: wind={} body={} | scroll={} bodyBob={} 格 | {} | (tickCount={})",
				this.lastWindRenderType, this.lastBodyRenderType, fmt(scroll), fmt(bodyBob),
				this.lastMoveInfo, entity.tickCount);
	}

	/**
	 * 朝向诊断日志：打印本帧朝向、切换进度、本帧本体姿态、以及两条<b>算出来的世界方向</b>。
	 *
	 * <ul>
	 *   <li>{@code 喷嘴(世界)} 必须始终等于 {@code facing} 的方向向量（north 时是 (0,0,−1)）；</li>
	 *   <li>{@code 柱轴(世界)} 必须恒为 (0,1,0) —— 柱子不受朝向影响；</li>
	 *   <li>{@code 相对起始} 是「本帧姿态 ∘ 起始姿态⁻¹」的轴角，用来确认切换动画期间没有意外串轴。</li>
	 * </ul>
	 */
	private void logFacing(WhirlwindLauncherEntity entity, Direction from, Direction target,
			float rotationElapsed, Quaternionf current) {
		Quaternionf relative = new Quaternionf(current).mul(bodyPoseFor(from).invert());
		AxisAngle4f axis = relative.get(new AxisAngle4f());
		boolean animating = rotationElapsed < ROTATION_TICKS && from != target;
		Vector3f nozzle = current.transform(new Vector3f(0.0F, -1.0F, 0.0F), new Vector3f());
		nozzle.set(-nozzle.x, -nozzle.y, nozzle.z);
		Vector3f column = columnAxis();
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] facing={} rotationFrom={} rotationStartTick={} elapsed={} animating={} | "
						+ "喷嘴(世界)=({}, {}, {}) 柱轴(世界)=({}, {}, {}) | "
						+ "相对起始: {}° about ({}, {}, {}) 单轴={} | 本体姿态={}",
				target, from, entity.getRotationStartTick(), fmt(rotationElapsed), animating,
				fmt(nozzle.x), fmt(nozzle.y), fmt(nozzle.z),
				fmt(column.x), fmt(column.y), fmt(column.z),
				fmt((float) Math.toDegrees(axis.angle)), fmt(axis.x), fmt(axis.y), fmt(axis.z),
				isAxisAligned(relative), describe(current));
	}

	/**
	 * 出生动画的相位缓出映射（玩家要求：<b>从快到慢</b>）。
	 *
	 * <p>原版关键帧插值本身只有 LINEAR / CATMULLROM，没有内置缓出；这里在<b>相位</b>上做等价的缓出：
	 * <pre>
	 *   t      = clamp(elapsed / 10 刻, 0, 1)          // 线性进度
	 *   eased  = 1 − (1 − t)³                          // 三次缓出：起步快、末段慢
	 *   年龄   = eased × 10 刻                          // 再交给原版动画系统
	 * </pre>
	 * 因为 {@link AnimationState} 累计的是「本帧年龄 − 起始刻」，传入缓出后的年龄等价于把整条时间轴
	 * 按缓出拉伸 —— 三条通道（wind_top / wind_middle / block）同时生效，且<b>不需要改动任何关键帧数值</b>。
	 * 动画结束后 elapsed ≥ 10 刻 ⇒ eased = 1 ⇒ 停在末帧，不会回弹。
	 */
	private static float easedBirthAge(float elapsedTicks) {
		float length = Math.max(1.0F, (float) WhirlwindLauncherAnimation.LENGTH_TICKS);
		float t = Mth.clamp(elapsedTicks / length, 0.0F, 1.0F);
		float inv = 1.0F - t;
		return (1.0F - inv * inv * inv) * length;
	}

	/**
	 * 出生（Birth）动画已经过去多少游戏刻（可带小数）。
	 *
	 * <p>★ 只用实体自己的 {@code tickCount} 驱动动画相位（单调、不依赖任何同步值）：
	 * <ul>
	 *   <li>新生成实体 tickCount 从 0 开始 → 立刻从第 0 帧播、10 刻走完；</li>
	 *   <li>从存档载入 / 后进世界的实体 tickCount 已经很大 → 直接呈现末帧，不会重播；</li>
	 *   <li>关键：这里【必须】是单调递增的。历史上用"客户端 gameTime − 服务端同步的 spawnTick"，
	 *       一旦 spawnTick 取不到（返回 −1）本函数就恒为 0 → 外层 {@code elapsedTicks < 10} 恒成立
	 *       → {@code start()} 每帧被重新调用、累计时长被反复清零 → 姿态每帧来回跳 = 抽搐。</li>
	 * </ul>
	 *
	 * <p>注意：非循环动画的 {@code elapsed} 会一直增长，超过 10 刻之后恒等于末帧姿态，
	 * 这里<b>不要</b>自己取模（那会把动画变成循环）。
	 */
	private static float elapsedBirthTicks(WhirlwindLauncherEntity entity, float partialTick) {
		return Math.max(0.0F, entity.tickCount + partialTick);
	}

	/**
	 * 诊断日志：打印出生动画的输入（刻数 / 相位 / 进度）与输出（各部件本帧的 Y 偏移）。
	 *
	 * <p>每一列两种单位，避免被符号绕住：
	 * <ul>
	 *   <li>{@code *Y(export)} —— 与导出文件同一个坐标系（Blockbench 向上为正）；
	 *       本工程把 {@code wind_top} / {@code wind_middle} 的末帧改成 0，
	 *       所以这三列非循环之后会<b>钉死</b>在末值 {@code 0 / 0 / 0} 不再变化；</li>
	 *   <li>{@code *Y(part)} —— 原版 {@code ModelPart.y} 字段实际被改了多少（「向下为正」），
	 *       符号与上面相反（{@code KeyframeAnimations#posVec} 内部对 Y 取反）。</li>
	 *   <li>{@code 本体底/顶(世界)} 与 {@code 柱顶(世界)} —— {@code 模型y = part.y（已含动画位移） + 立方体自身的 Y}。</li>
	 * </ul>
	 */
	private void logAnimationState(WhirlwindLauncherEntity entity, float elapsedTicks, float partialTick,
			WhirlwindLauncherRenderState state) {
		float period = (float) WhirlwindLauncherAnimation.LENGTH_TICKS;
		float progress = Mth.clamp(elapsedTicks / period, 0.0F, 1.0F);
		// 非循环之后真正喂给原版动画系统的是「不取模的 elapsedTicks」，phase 只用来做对照。
		float phase = period <= 0.0F ? 0.0F : elapsedTicks % period;
		ModelPart top = this.windModel.windTop();
		ModelPart middle = this.windModel.windMiddle();
		ModelPart block = this.windModel.block();

		// 换算：世界 y(格) = MODEL_LIFT_Y − 模型y(像素)/16×MODEL_SCALE，其中
		// 模型y = part.y（已含动画位移） + 立方体自身的 Y。
		float blockBottomWorld = MODEL_LIFT_Y - (block.y - 14.0F) * PIXEL;
		float blockTopWorld = MODEL_LIFT_Y - (block.y - 26.0F) * PIXEL;
		float columnTopWorld = MODEL_LIFT_Y - (top.y - 8.0F) * PIXEL;
		// 最下层风（wind_bottom）的底面：它没有动画通道，所以恒等于基准 24 像素 ⇒ 世界 0.0000。
		float windBottomWorld = MODEL_LIFT_Y - (this.windModel.windBottom().y - 0.0F) * PIXEL;

		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] tickCount={} partialTick={} spawnTick={} elapsedTicks={} phase={} progress={} | "
						+ "wind_topY(export/part/blocks)={}/{}/{} wind_middleY(export/part/blocks)={}/{}/{} "
						+ "blockY(export/part/blocks)={}/{}/{} wind_bottomY(part)={} | animState={} | "
						+ "本体世界Y=[{}/{}] 柱顶世界Y={} 间隙(本体底-柱顶)={} "
						+ "本体底-最下层风底(静止/末帧应恒为0.000)={}",
				entity.tickCount, String.format("%.3f", partialTick), entity.getSpawnTick(),
				String.format("%.3f", elapsedTicks), String.format("%.3f", phase), String.format("%.3f", progress),
				fmt(exportY(top)), fmt(offsetY(top)), fmt(offsetY(top) * PIXEL),
				fmt(exportY(middle)), fmt(offsetY(middle)), fmt(offsetY(middle) * PIXEL),
				fmt(exportY(block)), fmt(offsetY(block)), fmt(offsetY(block) * PIXEL),
				fmt(offsetY(this.windModel.windBottom())),
				state.birthStarted ? "started" : "stopped",
				fmt(blockBottomWorld), fmt(blockTopWorld), fmt(columnTopWorld),
				fmt(blockBottomWorld - columnTopWorld),
				fmt(blockBottomWorld - windBottomWorld));
	}

	private static String fmt(float value) {
		return String.format("%.3f", value);
	}

	/**
	 * 动画在这一帧往该部件上加了几个模型像素的 Y 偏移（复位后 = 当前 y − 初始 y）。
	 * 这是 {@code ModelPart.y} 的增量，也就是「向下为正」的那一套。
	 *
	 * <p>26.1.2：{@code PartPose} 变成 record，字段访问要改成访问器 {@code y()}。
	 */
	private static float offsetY(ModelPart part) {
		return part.y - part.getInitialPose().y();
	}

	/**
	 * 同一个偏移换算到导出文件（Blockbench，「向上为正」）的坐标系，方便直接和 -13/-7/-14 → 0 对照。
	 * 因为 {@code KeyframeAnimations#posVec} 内部对 Y 取过一次反，所以这里取负就还原回导出值。
	 */
	private static float exportY(ModelPart part) {
		return -offsetY(part);
	}

	// ==================================================================
	// 说明：旧代码里那些「取 buffer 顺序 / Not building! / 探针」的注释已按 26.1.2 的
	// 提交范式改写（见 submit() 与 ORDER_* 常量）。1.21.1 时期那段「进存档崩溃」用的
	// TEMP-DIAG 反射探针早在上游就按注释要求删除了，本次同样不带过来。
	// ==================================================================
}
