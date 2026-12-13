package full_funny.client.model;

import net.minecraft.client.animation.AnimationDefinition;
import net.minecraft.client.animation.KeyframeAnimation;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AnimationState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器」实体的模型。
 *
 * <h2>来源：玩家最新一次 Blockbench 导出（{@code WhirlwindLauncher.java}，Blockbench 5.2.1）</h2>
 * 本类只做了四件与几何数值无关的事：
 * <ol>
 *   <li>{@code LAYER_LOCATION} 的命名空间由占位的 {@code modid} 改成 {@link FullFunnyMod#MODID}，
 *       路径保持 {@code whirlwindlauncher}；1.21.1 起 {@code new ResourceLocation(String, String)}
 *       已是 private，改用 {@link Identifier#fromNamespaceAndPath}（26.1.2 里
 *       {@code ResourceLocation} 整个类改名为 {@link Identifier}）；</li>
 *   <li>字段名改成 camelCase（{@code wind_top} → {@code windTop} 等），<b>模型层里的部件名不动</b>，
 *       因为动画通道是按部件名找目标的；</li>
 *   <li>补上 {@link #setupAnim} 与 {@link #animatePlace} 两个 26.1.2 必需的实现；</li>
 *   <li>新增 {@link #block()} / {@link #windTop()} / {@link #windMiddle()} / {@link #windBottom()} 四个访问器，
 *       让渲染器能<b>分层、分渲染类型</b>绘制（见渲染器类注释「两次绘制」一节）。</li>
 * </ol>
 * 所有 {@code texOffs} / {@code addBox} / {@code PartPose.offset} <b>逐个数值照抄导出文件</b>，
 * 对照表如下（新导出第 25~35 行）：
 * <pre>
 *   部件          texOffs      addBox                                        PartPose.offset（导出 / 本工程）
 *   wind_top     (105, 57)    (-2.5, -8, -2.5,  5, 8,  5)                    (0, 11, 0)  同
 *   wind_top     (  0,  0)    (-9,   -8, -9,   18, 8, 18)                    同一组
 *   wind_top     (  6,  6)    (-6,   -8, -6,   12, 8, 12)                    同一组
 *   wind_middle  ( 74, 28)    (-6,   -6, -6,   12, 6, 12)                    (0, 17, 0)  同
 *   wind_middle  ( 78, 32)    (-4,   -6, -4,    8, 6,  8)                    同一组
 *   wind_middle  ( 49, 71)    (-2.5, -6, -2.5,  5, 6,  5)                    同一组
 *   wind_bottom  (  1, 83)    (-2.5, -7, -2.5,  5, 7,  5)                    (0, 24, 0)  同
 *   block        ( 80, 104)   (-6,  -26, -6,   12, 12, 12)                   (0, 24, 0) → ★ (0, 38, 0)
 *   贴图尺寸 128x128（{@link LayerDefinition#create} 的第三、四个参数）
 * </pre>
 * <b>★ 唯一一个与导出不同的数值</b>就是上面 {@code block} 的 {@code PartPose.offsetY}：
 * 导出是 24，本工程是 38（见 {@link #BLOCK_POSE_Y}）。其余 texOffs / addBox / offset 全部逐字照抄导出。
 *
 * <h2>26.1.2 的模型/网格系统变化（本文件真正的移植点）</h2>
 * <ol>
 *   <li><b>{@code HierarchicalModel} 整个类没有了</b>（1.21.5 之后模型体系重写）。
 *       现在只有 {@code Model<S>}（S = 渲染状态）与 {@link EntityModel}{@code <T extends EntityRenderState>}。
 *       原来 {@code HierarchicalModel} 提供的三个东西分别是：
 *       <ul>
 *         <li>{@code root()} → <b>{@code Model#root()}，已在 26.1.2 变成 {@code final}</b>
 *             （Model.java:46），并且根节点由父类字段 {@code protected final ModelPart root} 持有
 *             （Model.java:16）—— 所以本类不再自己存 {@code root} 字段、也不再覆写 {@code root()}；</li>
 *         <li>{@code animate(AnimationState, AnimationDefinition, float, float)} →
 *             {@link KeyframeAnimation#apply(AnimationState, float, float)}。
 *             26.1.2 的动画是<b>先 bake 再播放</b>：{@code AnimationDefinition#bake(ModelPart root)}
 *             返回 {@link KeyframeAnimation}（预先按部件名解析好目标部件，
 *             {@code AnimationDefinition.java:13}），再 {@code apply(state, ageInTicks, speed)}。
 *             {@code KeyframeAnimations#animate} 那套静态工具已经不存在
 *             （现在只剩 {@code posVec/degreeVec/scaleVec} 三个换算函数）。</li>
 *         <li>{@code renderToBuffer(...)} → <b>已是 {@code Model} 上的 {@code final} 方法</b>
 *             （Model.java:38-44），默认实现就是「画根节点 = 递归画完所有子孙」，
 *             与旧版本类里的覆写逐字等价，因此<b>覆写必须删掉</b>（否则编译报
 *             「cannot override final method」）。</li>
 *       </ul>
 *   </li>
 *   <li><b>{@code setupAnim} 的参数从实体换成了渲染状态</b>：
 *       {@code EntityModel<T extends EntityRenderState>} 的抽象入口是
 *       {@code setupAnim(T state)}（{@code Model#setupAnim(S)}，Model.java:54）。
 *       实体渲染在 26.1.2 是「先 extract 出 {@code EntityRenderState}，再 submit」，
 *       渲染阶段已经拿不到实体了。本模型只需要一个 {@code ageInTicks}，而
 *       {@code EntityRenderState#ageInTicks} 是公开字段（由
 *       {@code EntityRenderer#extractRenderState} 填入 {@code entity.tickCount + partialTick}），
 *       所以泛型参数取最基类 {@link EntityRenderState} 就够了 —— 渲染器那边用什么子类都能直接传进来。</li>
 *   <li><b>复位姿势</b>：旧 {@code BreezeModel#setupAnim} 是
 *       {@code root().getAllParts().forEach(ModelPart::resetPose)}，26.1.2 把它收进了
 *       {@code Model#setupAnim(S)} 的默认实现（{@code this.resetPose()}，Model.java:54-56），
 *       所以这里调 {@code super.setupAnim(state)} 即可，语义完全相同。</li>
 * </ol>
 *
 * <h2>与上一版模型的差异</h2>
 * <ol>
 *   <li><b>本体组改名 {@code bone} → {@code block}</b>。上一版为了对上动画通道名，把 Java 导出里的
 *       {@code bb_main} 改名成了 {@code bone}；新导出里它本来就叫 {@code block}，所以现在
 *       模型层里直接叫 {@code block}，动画通道名也同步成 {@code block} —— 两边同名，不需要任何映射。</li>
 *   <li><b>删掉上一版额外加的「喷嘴方柱」</b>（6x12x6，{@code texOffs(92,106)}，{@code addBox(-3,-38,-3,6,12,6)}）。
 *       那是上一单为了让「本体指着哪个朝向」肉眼可见而加的<b>超出导出文件</b>的几何；新导出里没有它，
 *       本次按「以新导出为准」的要求删除。{@code block} 从此就是一块干净的 12x12x12 立方体。</li>
 *   <li><b>三层风的父子链改回导出的平铺结构</b>：新导出把 {@code wind_top} / {@code wind_middle} /
 *       {@code wind_bottom} 三个组<b>全部挂在根节点下</b>（各自 {@code PartPose.offset} 用的是<b>绝对</b> Y：
 *       11 / 17 / 24），不再是上一版的 {@code wind_top → wind_middle → wind_bottom} 嵌套。
 *       两种写法在静止姿态下<b>完全等价</b>（绝对 Y 都是 11 / 17 / 24），区别只在于
 *       {@link #setupAnim} 写进去的 X/Z 位移会不会逐层累加 —— 见下文「画圆」一节。</li>
 * </ol>
 *
 * <p><b>几何自洽性</b>：{@code block} 的立方体在 <b>根空间</b>的 Y 范围是
 * {@code PartPose.offsetY(BLOCK_POSE_Y = 24) + addBox 的 Y(−12..0)} = <b>12 .. 24 像素</b>
 * （MC 模型空间 +Y 向下），也就是本体顶面在根空间 y = 12 像素、底面 24 像素，共 12 像素 = 0.75 格厚。
 * 旋风柱最低点 {@code wind_bottom} 在根空间 y = 24 像素（{@code offsetY(24) + addBox Y(−7..0)} = 17..24），
 * 最高点 {@code wind_top} 在根空间 y = 3 像素（{@code offsetY(11) + addBox Y(−8..0)} = 3..11）。
 * 两者相对根空间原点的距离就是渲染器 {@code MODEL_LIFT_Y} = 24/16 的来历：把根空间 24 像素
 * （柱子底面）抬到实体原点。
 *
 * <h2>画圆：照抄原版 {@code BreezeModel#setupAnim}</h2>
 * 常数与原版逐字相同（{@code ANGULAR_SPEED} / 三个半径），写进三层的 {@code x} 与 {@code z}。
 * 注意新导出是<b>平铺</b>结构，所以这三行位移<b>不再逐层累加</b>：三层各自画小圆。
 * 26.1.2 的原版 {@code BreezeModel} 仍然用同一组常数（{@code WIND_TOP_SPEED = 0.6F} 等），
 * 只是 {@code setupAnim} 的入参换成了 {@code BreezeRenderState}。
 *
 * <h2>为什么移动动画 / 本体浮动不写在这里</h2>
 * <ul>
 *   <li>移动动画由渲染器在出生动画之后调 {@link #applyMoveAnimation}（纯加法偏移，
 *       不能和出生动画抢同一个 {@code ModelPart} 通道）；</li>
 *   <li>本体浮动是「整团的渲染变换」，由渲染器在本体那一次绘制上叠一个 PoseStack 平移
 *       （{@code BOB_AMPLITUDE} / {@code bodyBob()}）。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
public class WhirlwindLauncherModel extends EntityModel<EntityRenderState> {

	/**
	 * 模型层标识。命名空间必须是本模组的 id（玩家导出文件里是占位的 {@code modid}）。
	 *
	 * <p>注意：玩家导出文件里写的是 {@code new ResourceLocation("modid", "whirlwindlauncher")}，
	 * 那个构造器在 1.21.1 里已经变成 <b>private</b>，必须改用
	 * {@link Identifier#fromNamespaceAndPath(String, String)}。路径保持不变。
	 * （26.1.2 里 {@code ResourceLocation} 整个类改名为 {@code net.minecraft.resources.Identifier}，
	 * 工厂方法名不变。）
	 */
	public static final ModelLayerLocation LAYER_LOCATION =
			new ModelLayerLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "whirlwindlauncher"), "main");

	// ------------------------------------------------------------------
	// 原版 BreezeModel#setupAnim 的常数（逐字照抄）
	// ------------------------------------------------------------------

	/**
	 * 角速度系数。原版：{@code float f = ageInTicks * (float)Math.PI * -0.1F;}
	 * {@code |f'| = 0.1π}，所以 2π / (0.1π) = 20 刻 = 1 秒转一圈。
	 */
	private static final float ANGULAR_SPEED = -0.1F;

	/** 三层各自的环绕半径（模型像素）：top 1.0*0.6，mid x 0.5*0.8 / z 0.8，bottom -0.25*1.0。 */
	private static final float TOP_RADIUS = 1.0F * 0.6F;
	private static final float MID_RADIUS_X = 0.5F * 0.8F;
	private static final float MID_RADIUS_Z = 0.8F;
	private static final float BOTTOM_RADIUS = -0.25F * 1.0F;

	// ------------------------------------------------------------------
	// 移动（旋风三层的「移动动画」）—— 只作用于 wind_*，本体 block 不参与
	// ------------------------------------------------------------------

	/**
	 * 移动动画的竖直振幅（模型像素）。取 <b>2.0 像素 = 0.125 格</b>（未缩放模型空间）。
	 *
	 * <p>不把移动做成一个新的 {@link AnimationDefinition} 原因不变（26.1.2 同样如此）：
	 * 出生动画 {@code BIRTH} 已经占用了 {@code wind_top} / {@code wind_middle} / {@code block}
	 * 的 POSITION-Y 通道，再挂一个循环动画会在同一帧对同一个 {@code ModelPart.y} 各加一次，
	 * 出生那 10 刻的姿态就不再是导出的姿态。这里的做法是把移动动画做成<b>纯加法的一层偏移</b>，
	 * 加在出生动画<b>之后</b>（见 {@link #applyMoveAnimation}），所以两套动画仍然各管各的。
	 */
	public static final float MOVE_BOB_PIXELS = 2.0F;

	/**
	 * 移动动画的竖直频率（每格水平位移推进的弧度数）。
	 *
	 * <p>{@code 1.6 rad/格} ⇒ 一个完整上下周期约 {@code 2π/1.6 ≈ 3.9} 格水平位移。
	 * 玩家走路约 0.1 格/刻、疾跑约 0.28 格/刻，于是
	 * <pre>
	 *   走路：周期 ≈ 39 刻 ≈ 2.0 秒一次上下  ← 慢而明显的「飘」
	 *   疾跑：周期 ≈ 14 刻 ≈ 0.7 秒一次上下  ← 快而碎的「颠」
	 * </pre>
	 * 相位用累计水平位移（原版 {@code Entity#walkDist} 的当前值）而不是 {@code ageInTicks}：
	 * 同一台发射器停下来时相位必须<b>冻住</b>，否则它会站在原地继续上下颠。
	 */
	public static final float MOVE_BOB_RADIANS_PER_BLOCK = 1.6F;

	private final ModelPart windTop;
	private final ModelPart windMiddle;
	private final ModelPart windBottom;

	/**
	 * 发射器本体。新导出的部件名就叫 <b>{@code block}</b>（上一版叫 {@code bone} / Java 模型导出里叫
	 * {@code bb_main}），所以动画通道 {@code "block"} 直接命中它，不需要名字映射。
	 */
	private final ModelPart block;

	/**
	 * 出生动画缓存的 bake 结果。
	 *
	 * <p>26.1.2 的 {@code KeyframeAnimation} 是「按部件名预先解析好目标」的不可变对象
	 * （{@code AnimationDefinition#bake(root)}），不需要每帧重新 bake。
	 * 渲染器每帧都会调 {@link #animatePlace}，所以这里按「定义对象是不是同一个」缓存一份；
	 * 定义换了（理论上只有 {@code BIRTH} 一个）就重新 bake。
	 * 用对象身份比较是安全的：动画定义是静态常量（{@code WhirlwindLauncherAnimation.BIRTH}）。
	 */
	private AnimationDefinition bakedFrom;
	private KeyframeAnimation bakedAnimation;

	/**
	 * <b>本体 {@code block} 的 {@code PartPose.offsetY}</b>（模型像素）。
	 *
	 * <p>几何换算（本体这一块的 addBox 是 {@code (-6,-26,-6, 12,12,12)}，即模型 y = offsetY + (−26..−14)）：
	 * <pre>
	 *   世界 y(格) = MODEL_LIFT_Y(24/16) − 模型y(像素)/16
	 *   wind_bottom 最低点 = offsetY(24) + addBox 最大 Y(0)  = 模型 y 24 px ⇒ 世界 y 0.0000
	 *   本常量 24 时本体   = 24 + (−26 .. −14)             = 模型 y −2 .. 10 px ⇒ 世界 y 1.6250 .. 0.8750
	 * </pre>
	 * 也就是说当前取值下，本体底面比最下层风底面<b>高</b> 0.875 格（历史上取 38 时两者精确齐平：
	 * {@code 38 + (−26..−14) = 12..24 px}，底面世界 y 0.0000）。
	 *
	 * <p><b>26.1.2 移植不改几何</b>：数值与 1.21.1 版本完全一致（{@code 24.0F}），
	 * 避免移植顺手改观感。若要回到「底面与最下层风齐平」，把它改成 {@code 38.0F} 即可 ——
	 * 渲染器里的 {@code BODY_PIVOT_Y} 与落地高度自检都引用本常量，会自动跟着走。
	 */
	public static final float BLOCK_POSE_Y = 24.0F;

	public WhirlwindLauncherModel(ModelPart root) {
		// 26.1.2：EntityModel 的构造函数自带 RenderTypes::entityCutout 作为默认渲染类型
		// （EntityModel.java:16-18），根节点由父类的 protected final root 字段持有。
		super(root);
		// 新导出把四个组都平铺在根节点下，所以四块都是 root 的直接子级。
		this.windTop = root.getChild("wind_top");
		this.windMiddle = root.getChild("wind_middle");
		this.windBottom = root.getChild("wind_bottom");
		this.block = root.getChild("block");
	}

	/**
	 * 构建模型层。方块定义（{@code texOffs} / {@code addBox} / {@code CubeDeformation}）与
	 * {@link PartPose} <b>全部逐字来自玩家的最新导出</b>（{@code WhirlwindLauncher.java} 第 25~35 行），
	 * 父子关系也是导出里的平铺结构。
	 *
	 * <p>26.1.2 的 {@code LayerDefinition} / {@code MeshDefinition} / {@code PartDefinition} /
	 * {@code CubeListBuilder} API 与 1.21.1 完全一致（已对着
	 * {@code build2612/src2612/net/minecraft/client/model/geom/builders/} 逐个核对），
	 * 这一段<b>一个字符都不用改</b>。
	 */
	public static LayerDefinition createBodyLayer() {
		MeshDefinition meshdefinition = new MeshDefinition();
		PartDefinition partdefinition = meshdefinition.getRoot();

		partdefinition.addOrReplaceChild("wind_top",
				CubeListBuilder.create()
						.texOffs(105, 57).addBox(-2.5F, -8.0F, -2.5F, 5.0F, 8.0F, 5.0F, new CubeDeformation(0.0F))
						.texOffs(0, 0).addBox(-9.0F, -8.0F, -9.0F, 18.0F, 8.0F, 18.0F, new CubeDeformation(0.0F))
						.texOffs(6, 6).addBox(-6.0F, -8.0F, -6.0F, 12.0F, 8.0F, 12.0F, new CubeDeformation(0.0F)),
				PartPose.offset(0.0F, 11.0F, 0.0F));

		partdefinition.addOrReplaceChild("wind_middle",
				CubeListBuilder.create()
						.texOffs(74, 28).addBox(-6.0F, -6.0F, -6.0F, 12.0F, 6.0F, 12.0F, new CubeDeformation(0.0F))
						.texOffs(78, 32).addBox(-4.0F, -6.0F, -4.0F, 8.0F, 6.0F, 8.0F, new CubeDeformation(0.0F))
						.texOffs(49, 71).addBox(-2.5F, -6.0F, -2.5F, 5.0F, 6.0F, 5.0F, new CubeDeformation(0.0F)),
				PartPose.offset(0.0F, 17.0F, 0.0F));

		partdefinition.addOrReplaceChild("wind_bottom",
				CubeListBuilder.create()
						.texOffs(1, 83).addBox(-2.5F, -7.0F, -2.5F, 5.0F, 7.0F, 5.0F, new CubeDeformation(0.0F)),
				PartPose.offset(0.0F, 24.0F, 0.0F));

		// 本体：12x12x12 的立方体，texOffs(80,104) 逐字来自新导出。
		// 展开区正好铺满贴图右下角 x 80..128 / y 104..128，与旋风三层占用的像素零相交。
		partdefinition.addOrReplaceChild("block",
				CubeListBuilder.create()
						.texOffs(80, 104).addBox(-6.0F, -26.0F, -6.0F, 12.0F, 12.0F, 12.0F, new CubeDeformation(0.0F)),
				PartPose.offset(0.0F, BLOCK_POSE_Y, 0.0F));

		return LayerDefinition.create(meshdefinition, 128, 128);
	}

	/**
	 * 三层风的环绕 —— <b>照抄原版 {@code BreezeModel#setupAnim}</b>：
	 * <pre>
	 * float f = ageInTicks * (float) Math.PI * -0.1F;
	 * windTop.x    = Mth.cos(f) * 1.0F * 0.6F;   windTop.z    = Mth.sin(f) * 1.0F * 0.6F;
	 * windMid.x    = Mth.sin(f) * 0.5F * 0.8F;   windMid.z    = Mth.cos(f) * 0.8F;
	 * windBottom.x = Mth.cos(f) * -0.25F * 1.0F; windBottom.z = Mth.sin(f) * -0.25F * 1.0F;
	 * </pre>
	 * 原版旋风并不绕 Y 自转：三层各自在 XZ 平面上画半径不同、相位不同的小圆。
	 *
	 * <p><b>26.1.2 签名</b>：{@code setupAnim(EntityRenderState)}（{@code Model<S>} 的抽象入口）。
	 * 旧版的 6 参数版本（{@code Entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch}）
	 * 已经不可能存在 —— 渲染阶段拿不到实体，只有渲染状态。本模型只用到 {@code ageInTicks}，
	 * 而 {@code EntityRenderState#ageInTicks} 是公开字段，语义与旧版逐字相同。
	 *
	 * <p><b>为什么先调 {@code super.setupAnim}</b>：{@code Model#setupAnim(S)} 的默认实现就是
	 * {@code this.resetPose()}（复位全部部件，等价于旧版的
	 * {@code root().getAllParts().forEach(ModelPart::resetPose)}）。放置动画走的是
	 * {@code KeyframeAnimation#apply}，它把偏移<b>累加</b>到部件当前姿势上
	 * （{@code ModelPart#offsetPos} 是 {@code +=}），所以不先复位的话每帧的 Y 偏移会一帧叠一帧。
	 * 复位之后：
	 * <ol>
	 *   <li>本方法把 X / Z 写成「画圆」的值；</li>
	 *   <li>随后动画系统只在 Y 上做 {@code +=}（{@code posVec} 的 X / Z 恒为 0，
	 *       所以画圆的 X / Z 位移原样保留）。</li>
	 * </ol>
	 * 两套东西一个管 XZ、一个管 Y，<b>互不覆盖</b>。
	 */
	@Override
	public void setupAnim(EntityRenderState state) {
		super.setupAnim(state);   // = resetPose()

		float f = state.ageInTicks * (float) Math.PI * ANGULAR_SPEED;
		float cos = Mth.cos(f);
		float sin = Mth.sin(f);

		this.windTop.x = cos * TOP_RADIUS;
		this.windTop.z = sin * TOP_RADIUS;

		this.windMiddle.x = sin * MID_RADIUS_X;
		this.windMiddle.z = cos * MID_RADIUS_Z;

		this.windBottom.x = cos * BOTTOM_RADIUS;
		this.windBottom.z = sin * BOTTOM_RADIUS;
	}

	/**
	 * 「移动动画」：跟着主人跑/走的时候，<b>只有旋风三层</b>上下颠。
	 *
	 * <p>原版旋风人的移动相关动画就是这一套观感。本实体没有 {@code Pose} 状态机，
	 * 所以这里取「三层一起同相位上下颠」作为移动动画 —— 它同时满足两件事：
	 * <b>肉眼一定看得出来</b>，且<b>完全不需要碰 {@code block}</b>。
	 *
	 * <p>本方法只做 {@code +=}，调用点在出生动画之后（渲染器：{@code setupAnim} →
	 * {@code animatePlace} → {@code applyMoveAnimation}），所以两者是相加关系而不是覆盖关系。
	 *
	 * @param walkDist  累计水平位移（格，原版 {@code Entity#walkDist} 的当前值，含 partialTick 插值）。
	 *                  相位的唯一来源 —— 停下来它就不涨，所以颠动会立刻停。
	 * @param intensity 强度 0..1（渲染器用 {@code min(1, moveSpeed / 0.1)} 算出来）。
	 */
	public void applyMoveAnimation(float walkDist, float intensity) {
		float amount = Mth.clamp(intensity, 0.0F, 1.0F);
		if (amount <= 0.0F) {
			return;
		}
		// 三层同相位、同振幅：整根旋风柱一起上下颠（不是三层互相错开，那样看起来像在「拧」）
		float dy = Mth.sin(walkDist * MOVE_BOB_RADIANS_PER_BLOCK) * MOVE_BOB_PIXELS * amount;
		// ModelPart 的 y 是「模型空间、+Y 向下」，而出生动画走 KeyframeAnimations#posVec 时
		// 对 Y 取过一次反；这里只是纯粹的视觉偏移，符号只要「一致」就行，
		// 取负是为了让「向上颠」对应世界 +Y（与渲染器里 bodyBob 的正负方向一致），便于对照日志。
		this.windTop.y -= dy;
		this.windMiddle.y -= dy;
		this.windBottom.y -= dy;
	}

	/**
	 * 播放 / 保持「出生（Birth）动画」。
	 *
	 * <p>为什么把动画播放包一层而不直接写在渲染器里：渲染器只拿到已经 bake 好的模型实例，
	 * 不该知道模型的部件结构；而且播放必须在 {@link #setupAnim} 复位之后、同一帧内。
	 *
	 * <p><b>26.1.2 的实现</b>：{@code AnimationDefinition} → {@link KeyframeAnimation}
	 * （{@code definition.bake(this.root)}，把部件名解析成 ModelPart 引用），
	 * 再 {@code apply(state, elapsedTicks, 1.0F)}。
	 * 老版本是一次调用 {@code HierarchicalModel#animate(state, definition, ageInTicks, speed)}，
	 * 26.1.2 把它拆成「bake 一次 + apply 每帧」，语义完全相同（speed = 1.0 表示
	 * 1 游戏刻推进 1 游戏刻）。bake 结果按定义对象缓存，所以每帧只有一次 {@code apply}。
	 *
	 * @param state        该实体专属的动画状态（累计播放时长在这里面）
	 * @param definition   动画定义，{@link full_funny.client.animation.WhirlwindLauncherAnimation#BIRTH}
	 * @param elapsedTicks 已经过去多少游戏刻（可带小数，由 partialTick 补齐）
	 */
	public void animatePlace(AnimationState state, AnimationDefinition definition, float elapsedTicks) {
		if (definition != this.bakedFrom) {
			// 部件名对不上会在这里抛 IllegalArgumentException（原版 bake 的行为），
			// 与 1.21.1 时期 animate() 的报错时机一致：第一次播放时就暴露，而不是静默不动。
			this.bakedAnimation = definition.bake(this.root);
			this.bakedFrom = definition;
		}
		// 第三个参数是「动画速度」= 1.0，即 1 游戏刻推进 1 游戏刻。
		this.bakedAnimation.apply(state, elapsedTicks, 1.0F);
	}

	// ------------------------------------------------------------------
	// 部件访问（渲染器用：分层绘制 + 诊断日志读偏移）
	// ------------------------------------------------------------------

	/** 风的上层（三块 cube）。 */
	public ModelPart windTop() {
		return this.windTop;
	}

	/** 风的中层（三块 cube）。 */
	public ModelPart windMiddle() {
		return this.windMiddle;
	}

	/**
	 * 风的下层（一块 cube，模型最低点所在）。
	 * 导出文件里它没有动画通道，所以放置动画期间不动 —— 渲染器仍单独持有它，方便日志与将来的动画通道。
	 */
	public ModelPart windBottom() {
		return this.windBottom;
	}

	/**
	 * 发射器本体那一块。新导出的部件名就叫 {@code "block"}。
	 */
	public ModelPart block() {
		return this.block;
	}
}
