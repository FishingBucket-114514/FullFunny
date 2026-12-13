package full_funny.client.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// 26.1.2：javax.annotation（JSR-305）不在 JDK 里了，统一换成 jspecify。
import org.jspecify.annotations.Nullable;

import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
// 26.1.2：GUI 改成 render-state 范式 —— GuiGraphics 不存在了，绘制入口换成 GuiGraphicsExtractor
// （它不直接画，而是把 Blit / 文本 / 物品 / 实体 等 RenderState 提交进 GuiRenderState）。
import net.minecraft.client.gui.GuiGraphicsExtractor;
// 26.1.2：PlayerFaceRenderer 改名为 PlayerFaceExtractor（draw → extractRenderState）。
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;
// 26.1.2：输入事件从 (x, y, button) / (key, scanCode, modifiers) 换成记录类型。
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.AbstractClientPlayer;
// 26.1.2：贴图 / 精灵绘制必须显式给 RenderPipeline（RenderSystem 那套全局状态不存在了）。
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
// 26.1.2：ResourceLocation 整体改名 net.minecraft.resources.Identifier。
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
// 26.1.2：net.minecraft.Util 挪到了 net.minecraft.util.Util。
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.Util;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
// 26.1.2：EntityType#create 多了一个 EntitySpawnReason 参数。
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
// 26.1.2：LivingEntity#getArmorSlots() 没了，改成按 EquipmentSlotGroup.ARMOR 遍历。
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
// 26.1.2：NBT 读取换成 ValueInput 抽象，CompoundTag 要包一层 TagValueInput 才能喂给
// EntityType#create（见 capturedPreview()）。
import net.minecraft.world.level.storage.TagValueInput;

// 26.1.2：客户端 → 服务端的发包入口挪到了 client.network.ClientPacketDistributor
// （原来的 net.neoforged.neoforge.network.PacketDistributor 只剩服务端 / 双端那部分）。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.client.FullFunnyKeyMappings;
import full_funny.client.WhirlwindLauncherLandingLock;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.network.WhirlwindLauncherGuiMessage;
import full_funny.world.inventory.WhirlwindLauncherMenu;

/**
 * 「旋风发射器」的三种 GUI。
 *
 * <h2>布局来源</h2>
 * 玩家给了三张图：
 * <ul>
 *   <li>{@code FountGUI.png} ⇒ 东/西/南/北，240×166；</li>
 *   <li>{@code ButtomGUI.png} ⇒ 朝下，240×166（槽位与水平完全一致）；</li>
 *   <li>{@code TopGUI1.png} ⇒ 朝上 + 地图选位，226×166。</li>
 * </ul>
 * 槽位坐标全部按图片像素量过，见 {@link WhirlwindLauncherMenu}。
 *
 * <h2>按钮</h2>
 * 左上角的铁轨图标 = 转向（服务器轮换朝向，然后重建 GUI）；有落点 / 锁定时它换成屏障图标 =
 * 取消落点。所有按钮都播放原版点击音，音高 1、音量 2。
 *
 * <h2>地图</h2>
 * 中间透明矩形里画一张以发射器为中心的俯视地图：地形按高度图取方块地图色，
 * 半径 5 格的圆用发射器发光色填充；所有生物显示头像，悬停显示详细信息。
 * 圆内生物在弹药槽为空时被收为「生物弹药」，否则/圆外生物只选取落点。
 *
 * <p>★ 本单：相机自由视角（灵魂出窍式取景框）已整体删除，朝上只有「地图选位」这一种形态。
 *
 * <h2>26.1.2 迁移：render-state 范式</h2>
 * <p>1.21.1 的 {@code GuiGraphics} 在 26.1.2 里换成了 {@link GuiGraphicsExtractor}：
 * <ul>
 *   <li>所有 {@code render*}/{@code drawString}/{@code blit*}/{@code renderTooltip} 都改名成
 *       {@code extract*}/{@code text}/{@code blit(…, RenderPipeline, …)}/
 *       {@code setTooltipForNextFrame}，并改成「提交 RenderState」；</li>
 *   <li><b>没有 z 了</b>：{@code pose().translate(0,0,z)} 这个第三维在 26.1.2 的
 *       {@code Matrix3x2fStack} 里根本不存在。旧的「z 越大越靠前」全部改用
 *       {@link GuiGraphicsExtractor#nextStratum()}（开一层新的 GUI 图层）来表达 ——
 *       本文件里的每个 {@code nextStratum()} 都对应原来的一处 z 抬升，见各调用点的注释；</li>
 *   <li>同一个 stratum 内 {@code GuiRenderState} 会按「提交顺序 + 矩形相交」自动分层
 *       （{@code GuiRenderState#findAppropriateNode}）：后提交且相交的元素自动落到更上层，
 *       所以「先背景、后前景」的提交顺序本身就是旧的 z 顺序。</li>
 * </ul>
 */
public class WhirlwindLauncherScreen extends AbstractContainerScreen<WhirlwindLauncherMenu> {

	private static final Identifier BACKGROUND_HORIZONTAL =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/screens/whirlwind_launcher.png");
	private static final Identifier BACKGROUND_DOWN =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/screens/whirlwind_launcher_down.png");
	private static final Identifier BACKGROUND_UP_MAP =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/screens/whirlwind_launcher_up_map.png");
	/**
	 * <b>★ 本轮新增：有落点 / 锁定时用的地图贴图</b>（玩家提供的图：左上角铁轨按钮
	 * 换成了「屏障」图标）。悬停显示「取消落点」，点击 = 删除落点 + 解除锁定（服务端
	 * {@link WhirlwindLauncherEntity#clearLandingSelection()}，客户端同时清掉静态锁定）。
	 */
	private static final Identifier BACKGROUND_UP_MAP_LANDING =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/screens/whirlwind_launcher_up_map_landing.png");

	/**
	 * 标题 / 「物品栏」文字颜色：深灰，<b>必须带不透明 alpha</b>。
	 *
	 * <p>{@code GuiGraphicsExtractor#text} 遇到 alpha=0 的 6 位色会直接跳过不画
	 * （同本文件 {@code CARD_TEXT} 的注释），{@code 0x404040} 写进去等于隐藏。
	 */
	private static final int LABEL_TEXT = 0xFF404040;

	/** 标题（实体名）相对贴图左上角的位置：主面板左侧、顶部边框下方。 */
	private static final int TITLE_X = 40;
	private static final int TITLE_Y = 6;

	/** 「物品栏」文字相对贴图左上角的位置：玩家背包格上方 12px（与铁砧界面同一套间距）。 */
	private static final int INVENTORY_LABEL_X = 40;
	private static final int INVENTORY_LABEL_Y = 72;

	/** 朝上（226 宽）贴图的左侧栏比水平（240 宽）窄 6px，文字跟着左移。 */
	private static final int UP_TITLE_X = 34;
	private static final int UP_INVENTORY_LABEL_X = 33;

	/** 玩家背包文字：{@code gui.full_funny.whirlwind_launcher.label_empty}（物品栏 / 物品欄 / 物囊）。 */
	private static final Component INVENTORY_LABEL =
			Component.translatable("gui.full_funny.whirlwind_launcher.label_empty");

	/** 发出 {@code LOCK_TARGET} 之后等多少刻再拿服务端镜像对账（一次往返绰绰有余）。 */
	private static final int LOCK_SYNC_GRACE_TICKS = 20;

	/** TopGUI1 里的透明地图矩形（相对贴图左上角，按玩家重画的新贴图实测）。 */
	private static final int MAP_X = 88;
	private static final int MAP_Y = 10;
	private static final int MAP_W = 106;
	private static final int MAP_H = 62;

	/** 左上角铁轨按钮的点击框（水平 240 图 / 朝上 226 图各一套 x）。 */
	private static final int ROTATE_Y = 0;
	private static final int ROTATE_W = 24;
	private static final int ROTATE_H = 28;

	/**
	 * <b>缩放倍率的可选范围</b>：{@value #ZOOM_MIN}× ~ {@value #ZOOM_MAX}×。
	 *
	 * <p>基准不是拍死的像素数，而是<b>玩家的区块渲染值</b>（见 {@link #renderDistanceBlocks()}）：
	 * <ul>
	 *   <li><b>最小（0.5×）</b>：地图宽度正好显示 <b>渲染值</b>那么多格（渲染距离 = 12 区块 ⇒ 192 格）；
	 *   <li><b>1×</b>：宽度显示渲染值的<b>一半</b>（⇒ 96 格）；
	 *   <li><b>2×（最大）</b>：宽度再减半（⇒ 48 格）。</li>
	 * </ul>
	 * 也就是倍率翻倍 ⇒ 视野减半，1× 落在两者正中间。
	 */
	private static final double ZOOM_MIN = 0.5D;
	private static final double ZOOM_MAX = 2.0D;

	/**
	 * 滚轮可选的全部倍率档位（从小到大），默认停在 {@code 1.0} 这一档。
	 *
	 * <p>用固定档位而不是「每滚一次乘 1.2」：值干净、好读（0.5 / 0.75 / 1 / 1.5 / 2），
	 * 而且每次滚动的视觉变化幅度是被设计过的，不会出现 1.137× 这种数字。
	 */
	private static final double[] ZOOM_STEPS = {
			0.5D, 0.6D, 0.7D, 0.8D, 0.9D, 1.0D, 1.1D, 1.25D, 1.5D, 1.75D, 2.0D
	};

	/**
	 * 缩放提示的时间轴（毫秒）：淡入 / 停留 / 淡出，以及「改变时是否重播」。
	 *
	 * <p>★ 本单：三项时长不再写死 —— 全部来自配置
	 * <b>FullFunny &gt; 旋风发射器 &gt; GUI &gt; 缩放显示文本</b>
	 * （{@code whirlwind_launcher.gui.zoom_hint}），范围 0~1.5 秒 / 0~15 秒。
	 * 任意一项为 {@code 0} ⇒ 整条提示不显示（配置说明里写的就是「为 0 时不显示」）。
	 *
	 * <p>在 {@link #init()} 里读一次即可：配置界面是另一个界面，改完回来这个界面会重建。
	 * 连续滚轮调缩放时，淡入只放一次 / 每次都放由 {@link #zoomHintReplay} 决定
	 * （见 {@link #refreshZoomHint()}）。
	 */
	private long zoomHintFadeInMs = 500L;
	private long zoomHintHoldMs = 5000L;
	private long zoomHintFadeOutMs = 500L;
	/** 改变缩放时是否从渐显重播一遍（默认「是」）。 */
	private boolean zoomHintReplay = true;

	/** 缩放提示的文本（{@code %s} = 当前倍率）。 */
	private static final String ZOOM_HINT_KEY = "gui.full_funny.whirlwind_launcher.zoom_hint";

	/** 选中落点的 X 图标（玩家给的图片，10×9）。 */
	private static final Identifier LANDING_MARKER =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/screens/map_marker_x.png");

	/** 地图上的生物头像：只要头部，方框不超过 16×16。 */
	private static final int AVATAR_SIZE = 16;

	/**
	 * 地图上的头像画布尺寸（Xaero 小地图那种小图标大小）。
	 * 弹药槽里的头像与生物弹药同一尺寸（{@link #AVATAR_SIZE}），不再单独放大。
	 */
	private static final int MAP_AVATAR = 12;

	/**
	 * <b>★ 本单（玩家）：「给头像设置图层，Y 越大图层越靠上」。</b>
	 *
	 * <p>背景：地图头像原来全部画在同一个 z=200，边框又在循环外统一补到 z=300 ——
	 * 于是<b>所有</b>重叠头像的框都浮在最上层互相穿插，看起来就是「黑框叠了一堆」
	 * （玩家截图里那片黑线交叉）。
	 *
	 * <p>现在改成「一叠卡片」：每个头像连同<b>自己的底色 + 头 + 边框</b>作为一整组，
	 * 画在<b>自己的图层</b>上；图层号越大越靠前，所以上层头像会整块盖住下层
	 * （包括下层头像的边框），重叠处只看到最上面那一只的完整方框。
	 *
	 * <p>★ 26.1.2 迁移：1.21.1 里这个「层」是数值 z（{@code BASE + layer × STEP}，
	 * {@code STEP} 取值要大于一颗头的厚度，见旧实现）。新范式没有 z，等价物是
	 * <b>每个头像单独 {@code nextStratum()}</b>：提交顺序即层序，PIP 头像的整块贴图
	 * （底色 / 头 / 边框都含在同一块 12×12 纹理里）天然整块盖住下层，不再需要
	 * 「厚度 < 层间距」这个像素级约束。图层<b>顺序</b>仍然由
	 * {@link #assignAvatarLayers} + {@link #compareAvatarOrder} 算出来，
	 * 只是把「layer → z」换成了「layer → 提交次序」。
	 */

	/** 地图头像最多分几层（0~4 共 5 层；再叠就顺延到最上层，不会盖住提示框）。 */
	private static final int MAP_AVATAR_MAX_LAYER = 4;

	/**
	 * <b>★ 本单：落点锁定的头像框的厚度。</b>
	 *
	 * <p>头像自己那圈深色边框（{@code 0xE0101010}）是 1px；玩家要求「把黑色边框<b>加粗 1px</b>」，
	 * 所以锁定框取 2 —— 正好把原来那 1px 盖住、再往外多 1px，内边仍然紧贴头像。
	 */
	private static final int LOCK_FRAME_THICKNESS = 2;

	/** HUD 图标（血量心形 / 护甲）。用原版 GUI 贴图，换纹理包时一起变。 */
	private static final Identifier HEART_CONTAINER = Identifier.withDefaultNamespace("hud/heart/container");
	private static final Identifier HEART_CONTAINER_HARDCORE = Identifier
			.withDefaultNamespace("hud/heart/container_hardcore");
	private static final Identifier ARMOR_EMPTY = Identifier.withDefaultNamespace("hud/armor_empty");
	private static final Identifier ARMOR_FULL = Identifier.withDefaultNamespace("hud/armor_full");
	private static final Identifier ARMOR_HALF = Identifier.withDefaultNamespace("hud/armor_half");

	private double mapCenterX;
	private double mapCenterZ;
	/**
	 * <b>地图缩放倍率</b>（玩家看到的那个「缩放 ×N」）。
	 *
	 * <p>打开界面就是 {@code 1.0}（1×），可选范围 {@value #ZOOM_MIN}× ~ {@value #ZOOM_MAX}×，
	 * 档位见 {@link #ZOOM_STEPS}。注意它是<b>倍率</b>而不是像素数：实际每方块多少像素由
	 * {@link #cellPx()} 算 —— 基准来自玩家的<b>区块渲染值</b>，
	 * 1× = 地图宽度显示「渲染值的一半」，倍率翻倍视野减半。
	 */
	private double zoom = 1.0D;

	/**
	 * 玩家的区块渲染值换算成<b>格</b>（{@code 渲染距离(区块) × 16}）。
	 *
	 * <p>取的是客户端「选项 → 视频设置 → 渲染距离」那个值（{@code options.renderDistance()}），
	 * 也就是玩家本机真正会去加载 / 绘制多远的那个数 —— 地图再往外画也没有地形可看。
	 * 夹在 2 ~ 32 区块，避免极端设置把地图压成一片糊（或放大到看不清）。
	 */
	private int renderDistanceBlocks() {
		Minecraft mc = this.minecraft;
		int chunks = mc == null ? 12 : mc.options.renderDistance().get();
		return Mth.clamp(chunks, 2, 32) * 16;
	}

	/**
	 * <b>1× 时每个方块画多少像素</b>：让地图宽度正好显示「渲染值的一半」。
	 *
	 * <pre>
	 *   1× 时地图宽度上的格数 = 渲染值 / 2
	 *   ⇒ cell(1×) = MAP_W / (渲染值 / 2) = 2 · MAP_W / 渲染值
	 * </pre>
	 * 例：渲染距离 12 区块（192 格）⇒ 1× 显示 96 格，cell ≈ 1.10 像素/格；
	 * 最小 0.5× 显示 192 格（整个渲染范围），最大 2× 显示 48 格。
	 */
	private double baseCell() {
		return 2.0D * MAP_W / this.renderDistanceBlocks();
	}

	/** 当前倍率对应的「每方块像素数」。 */
	private double cellPx() {
		return this.baseCell() * this.zoom;
	}

	/**
	 * 缩放提示<b>第一次出现</b>的时刻（{@link Util#getMillis()}，淡入的起点）；
	 * {@link Long#MIN_VALUE} = 从没显示过。
	 *
	 * <p>★ 本单：淡入只在「文字还没出现」时放一次 —— 文字已经在屏幕上时改缩放
	 * <b>不重播</b>淡入动画（玩家要求），只把停留时间重新计时，
	 * 见 {@link #refreshZoomHint()} 与 {@link #zoomHintAlpha()}。
	 */
	private long zoomHintStart = Long.MIN_VALUE;

	/**
	 * 缩放提示<b>最后一次被刷新</b>的时刻 —— 每次改缩放都写它，「停留 5 秒」从这里重新算。
	 *
	 * <p>这样连续滚轮调缩放时，文字一直在（不闪、不重放淡入），
	 * 停止操作后 5 秒才开始淡出。
	 */
	private long zoomHintHoldStart = Long.MIN_VALUE;
	private boolean mapInitialized;

	/** 地图平移用的方向键状态（借原版前进 / 左移 / 后退 / 右移）。 */
	private boolean keyW;
	private boolean keyA;
	private boolean keyS;
	private boolean keyD;

	private LivingEntity hoveredMapEntity;

	/**
	 * 点「转向」这类<b>会换 GUI</b> 的按钮时记下的光标位置
	 * （窗口像素 x, y, 时间戳）。新界面 {@code init()} 完再放回去 ——
	 * 否则每换一次界面光标都被摆回屏幕中心，玩家得重新找按钮。
	 */
	private static double[] pendingCursor;

	/** 上一次写进落点的方块坐标：用于 O / P 居中地图后避免重复发包，以及锁定生物时去重。 */
	@Nullable
	private BlockPos lastSavedLanding;
	/** 上一次同步给服务端的锁定生物 id（{@code -1} = 已同步「无锁定」；初始值 = 还没同步过）。 */
	private int syncedLockId = Integer.MIN_VALUE;

	/**
	 * 发出锁定请求后，还等多少刻才拿服务端的同步镜像「对账」。
	 *
	 * <p>为什么需要：{@code LOCK_TARGET} 是异步的，发出去的下一刻服务端镜像可能还没变；
	 * 若立刻对账就会把刚锁上的当成「服务端没有」而清掉。1 秒足够一次往返。
	 */
	private int lockSyncGrace;

	/**
	 * 「落点锁定」（右键地图上的生物）的状态在 {@link WhirlwindLauncherLandingLock} 里 ——
	 * 存成静态是因为「直到再次右键这个生物」要跨界面（界面每次打开都是新实例）。
	 * 玩家要求：进界面默认不再锁定（锁定只由右键地图生物建立）。
	 */

	private Entity capturedPreview;
	private CompoundTag capturedPreviewTag;

	public WhirlwindLauncherScreen(WhirlwindLauncherMenu menu, Inventory inventory, Component title) {
		// 26.1.2：AbstractContainerScreen 的 imageWidth / imageHeight 改成了 final 字段，
		// 不能再像 1.21.1 那样在构造里赋值，只能走 5 参构造传进去
		// （数值仍然来自菜单：水平/朝下 240×166、朝上 226×166，见 WhirlwindLauncherMenu）。
		super(menu, inventory, title, menu.getGuiWidth(), menu.getGuiHeight());
		// 贴图里没有烘焙标题 / 「物品栏」文字，位置由 extractLabels 自己画（见下方）。
		// 基类字段仍然给成同一套坐标，方便以后按原版逻辑接管时无缝替换。
		this.titleLabelX = TITLE_X;
		this.titleLabelY = TITLE_Y;
		this.inventoryLabelX = INVENTORY_LABEL_X;
		this.inventoryLabelY = INVENTORY_LABEL_Y;
	}

	@Override
	protected void init() {
		super.init();
		this.loadZoomHintConfig();
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher != null && !this.mapInitialized) {
			this.mapCenterX = launcher.getX();
			this.mapCenterZ = launcher.getZ();
			this.mapInitialized = true;
		}
		// 换界面（转向 / 取消落点）后把光标放回点击时的位置，别让它跳回屏幕中心。
		this.restoreCursorAfterScreenSwitch();
	}

	/**
	 * 把地图视野居中到某个方块（快捷键 O / P）。
	 *
	 * <p><b>不改变落点</b>：只是把地图的取景中心挪过去，落点要另外左键选。
	 */
	private void focusOn(@Nullable BlockPos pos) {
		if (pos == null) {
			return;
		}
		this.mapCenterX = pos.getX() + 0.5D;
		this.mapCenterZ = pos.getZ() + 0.5D;
	}

	// ------------------------------------------------------------------
	// 换界面后的光标位置
	// ------------------------------------------------------------------

	/**
	 * 记住此刻光标在窗口里的位置，等新 GUI 的 {@code init()} 再放回去。
	 *
	 * <p>点「转向」这类按钮时，服务端会重建菜单 → 客户端换一个 {@code Screen}；
	 * 换界面的过程中原版 {@code MouseHandler#releaseMouse()}（窗口焦点来回切换时会走到）
	 * 会把光标摆到窗口中心，结果每点一次按钮光标就跳回屏幕中间，玩家还得重新找按钮。
	 * 这里在发消息前记下位置，新界面初始化完原样放回去。
	 */
	private void rememberCursorForNextScreen() {
		if (this.minecraft == null) {
			return;
		}
		pendingCursor = new double[] {
				this.minecraft.mouseHandler.xpos(),
				this.minecraft.mouseHandler.ypos(),
				Util.getMillis()
		};
	}

	/** 新界面 {@code init()} 的最后调用：把光标放回点击时的位置。 */
	private void restoreCursorAfterScreenSwitch() {
		double[] pending = pendingCursor;
		pendingCursor = null;
		if (pending == null || this.minecraft == null || Util.getMillis() - pending[2] > 3000L) {
			return;
		}
		// 26.1.2：grabOrReleaseMouse 的第一个参数从「GLFW 窗口句柄（long）」换成了
		// com.mojang.blaze3d.platform.Window 对象；语义与四个数值参数完全不变。
		InputConstants.grabOrReleaseMouse(this.minecraft.getWindow(), GLFW.GLFW_CURSOR_NORMAL, pending[0], pending[1]);
	}

	@Override
	protected void containerTick() {
		super.containerTick();
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		// ★ 本次修复：锁定状态的对账不分模式 —— 地图里右键锁定、左上角屏障按钮取消，
		//   全都会改锁定，而服务端发射时要用它（高抛弹道追目标）。
		this.syncLandingLock(launcher);
		if (this.menu.isMapMode()) {
			double step = 0.35D;
			double dx = (this.keyD ? step : 0.0D) - (this.keyA ? step : 0.0D);
			double dz = (this.keyS ? step : 0.0D) - (this.keyW ? step : 0.0D);
			this.mapCenterX += dx;
			this.mapCenterZ += dz;
			// 右键锁定的生物走到哪，落点就跟到哪（Y 仍取发射器那一层）。
			this.tickLandingLock(launcher);
		}
	}

	/**
	 * 26.1.2：{@code renderBackground} 改名为 {@code extractBackground}（由
	 * {@code Screen#extractRenderStateWithTooltipAndSubtitles} 在 {@code extractRenderState}
	 * <b>之前</b>调用，而且已经单独开了一层 stratum，等价于 1.21.1 的「先画背景」）。
	 *
	 * <p>1.21.1 的实现是「压暗底 + 面板贴图」两件事，而且<b>没有</b>调用
	 * {@code super.renderBackground}（原版那层是渐变 + 模糊，这里换成了纯色），
	 * 所以这里同样不调 {@code super.extractBackground}。
	 */
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		graphics.fill(0, 0, this.width, this.height, 0x99000000);
		// 原版 AbstractContainerScreen 的「背景贴图」在 26.1.2 里没有对应的 renderBg 了 ——
		// 各个容器界面自己在 extractBackground 里 blit（见 ContainerScreen / InventoryScreen）。
		// 我们覆盖后必须自己画，否则贴图根本不会画出来（只看得见槽位和压暗底）。
		this.extractGuiTexture(graphics);
	}

	/**
	 * 面板贴图（原 {@code renderBg}）。
	 *
	 * <p>26.1.2：{@code RenderSystem.setShaderColor / enableBlend / disableBlend} 全部取消 ——
	 * 颜色与混合由 {@link RenderPipelines#GUI_TEXTURED} 这条管线自带，没有全局状态可设。
	 */
	private void extractGuiTexture(GuiGraphicsExtractor graphics) {
		Identifier background = switch (this.menu.getMode()) {
			case HORIZONTAL -> BACKGROUND_HORIZONTAL;
			case DOWN -> BACKGROUND_DOWN;
			// ★ 本轮新增：有落点 / 锁定时用「屏障 = 取消落点」那张贴图（玩家提供）。
			case UP_MAP -> this.hasLandingSelection() ? BACKGROUND_UP_MAP_LANDING : BACKGROUND_UP_MAP;
		};
		// 参数语义与 1.21.1 的 9 参 blit 一致：源 (0,0) 起、贴满 imageWidth×imageHeight，
		// 纹理尺寸也是 imageWidth×imageHeight。
		graphics.blit(RenderPipelines.GUI_TEXTURED, background, this.leftPos, this.topPos, 0.0F, 0.0F,
				this.imageWidth, this.imageHeight, this.imageWidth, this.imageHeight);
	}

	/**
	 * 26.1.2：{@code renderLabels} 改名为 {@code extractLabels}。
	 *
	 * <p>贴图本身只有面板和槽位，没有烘焙标题 / 「物品栏」字样（玩家重画的新图）。
	 * 旧实现把四组 label 坐标设成 {@code -1000} 等于是把文字藏起来，所以标题和背包文字
	 * 一起消失了 —— 这里按贴图留白自己画：
	 * <ul>
	 *   <li>标题 = {@code this.title}（服务端下发的 {@code entity.full_funny.whirlwind_launcher}）；</li>
	 *   <li>「物品栏」= {@code gui.full_funny.whirlwind_launcher.label_empty}。</li>
	 * </ul>
	 *
	 * <p>坐标语义没变：基类已经 {@code pose().translate(leftPos, topPos)}，这里全是相对贴图的偏移。
	 * 朝上贴图宽 226（左侧栏窄 6px），两处 x 各左移一格。
	 */
	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		boolean up = this.menu.isUpFacing();
		graphics.text(this.font, this.title, up ? UP_TITLE_X : TITLE_X, TITLE_Y, LABEL_TEXT, false);
		graphics.text(this.font, INVENTORY_LABEL,
				up ? UP_INVENTORY_LABEL_X : INVENTORY_LABEL_X, INVENTORY_LABEL_Y, LABEL_TEXT, false);
	}

	/**
	 * 26.1.2：{@code render(GuiGraphics, …)} 改名为
	 * {@code extractRenderState(GuiGraphicsExtractor, …)}。
	 *
	 * <p>顺序上做了<b>一处</b>必要的调整：1.21.1 的 {@code super.render(...)} 不画提示框，
	 * 提示框是我们在最后手动调的 {@code renderTooltip}；26.1.2 的
	 * {@code AbstractContainerScreen#extractRenderState} 把 {@code extractTooltip} 也包进去了。
	 * 直接调 {@code super.extractRenderState} 会让提示框排在<b>地图 / 头像之前</b>提交
	 * （旧实现里提示框是 z=400，永远在最上面），所以这里把基类那四步拆开、把
	 * {@code extractTooltip} 挪到最后 —— 内容与基类完全相同，只是顺序回到 1.21.1 的样子。
	 */
	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		// ① 槽位 / 物品 / 拖拽中的物品（= AbstractContainerScreen#extractRenderState 的前三步）。
		this.extractContents(graphics, mouseX, mouseY, partialTick);
		this.extractCarriedItem(graphics, mouseX, mouseY);
		this.extractSnapbackItem(graphics);
		// ② 我们自己的东西（旧 render() 里 super.render 之后的那几段）。
		if (this.menu.isMapMode()) {
			this.extractMap(graphics, mouseX, mouseY);
		}
		this.extractCapturedAmmo(graphics, mouseX, mouseY);
		this.extractTips(graphics);
		// ★ 本单：改过缩放后，在 GUI 右上角上方淡入一条「缩放 ×N」提示。
		this.extractZoomHint(graphics);
		// ③ 提示框最后（旧实现的 z=400 图层）。
		graphics.nextStratum();
		this.extractTooltip(graphics, mouseX, mouseY);
	}

	// ------------------------------------------------------------------
	// 朝上 GUI 下方的「键位提示」
	// ------------------------------------------------------------------

	/**
	 * 地图界面 Tips（玩家给的原文，只把键位抽成 {@code %s}）：
	 * <ul>
	 *   <li>{@code 鼠标滚轮-缩放 左键-选取落点}</li>
	 *   <li>{@code 右键生物-锁定生物 O-回到落点 回到发射点-P}</li>
	 * </ul>
	 */
	private static final String TIPS_MAP_LINE_1 = "gui.full_funny.whirlwind_launcher.tips.map.1";
	private static final String TIPS_MAP_LINE_2 = "gui.full_funny.whirlwind_launcher.tips.map.2";

	/** 提示文本的颜色 = {@code §7}（{@code ChatFormatting.GRAY}，即 #AAAAAA）+ 不透明 alpha。 */
	private static final int TIPS_COLOR = 0xFFAAAAAA;

	/**
	 * 实体信息卡的正文颜色：白色 + 不透明 alpha。
	 *
	 * <p>★ 必须是 8 位 ARGB。{@code GuiGraphicsExtractor#text(...)} 第一句就是
	 * {@code if (ARGB.alpha(color) != 0)} —— 传 {@code 0xFFFFFF} / {@code 0xAAAAAA}
	 * 这类 alpha=0 的 6 位色会被<b>静默丢弃</b>，整块文字一个字都不画（就是「GUI 文本丢失」的根因）。
	 */
	private static final int CARD_TEXT = 0xFFFFFFFF;

	/** 实体信息卡的次要文字（灰色 + 不透明 alpha）。 */
	private static final int CARD_TEXT_DIM = 0xFFAAAAAA;

	/** 提示文本离 GUI 底边的间距（像素，GUI 缩放后的单位）。 */
	private static final int TIPS_GAP = 5;

	/** 行距 = 原版 {@code font.lineHeight}（9）+ 1。 */
	private static final int TIPS_LINE_STEP = 10;

	/**
	 * <b>朝上 GUI 下方的「键位提示」</b>（玩家要求）：
	 * <ul>
	 *   <li>只在<b>旋风发射器朝上</b>时显示（地图选位界面）；</li>
	 *   <li>画在<b>GUI 下方</b>，水平方向相对 GUI <b>居中</b>，多了自动换行；</li>
	 *   <li>字号与物品数量文字一致 = 原版字体 scale 1、不画阴影；</li>
	 *   <li>颜色 {@code §7}（{@link #TIPS_COLOR}）；</li>
	 *   <li>宽度<b>不超过 GUI 主界面宽度</b>：换行按这个宽度算，万一单条比界面还宽
	 *       （别的语言 / 字体）就只把那一行等比缩小，而不是截断或溢出到界面外。</li>
	 * </ul>
	 *
	 * <p>★ 键位不手抄：每处 {@code %s} 都填 {@link KeyMapping#getTranslatedKeyMessage()}，
	 * 所以玩家在「选项 → 控制 → 妙趣横生」里改键后，这里立刻跟着变。
	 *
	 * <p>为什么放在 GUI 外面而不是贴图里面：朝上那张图的底部是玩家背包格，
	 * 贴图里没有留给文字的空位，压上去会盖住槽位。
	 *
	 * <p>兜底：窗口太矮（整块文字放不下）时整体上移贴到屏幕底边，
	 * 保证永远看得见、且不会画到屏幕外。
	 */
	private void extractTips(GuiGraphicsExtractor graphics) {
		if (!this.menu.isUpFacing()) {
			return;
		}
		List<String> lines = this.tipsLines();
		if (lines.isEmpty()) {
			return;
		}
		// ① 整块文字默认接在 GUI 底边下方；
		int totalHeight = (lines.size() - 1) * TIPS_LINE_STEP + this.font.lineHeight;
		int y = this.topPos + this.imageHeight + TIPS_GAP;
		if (y + totalHeight > this.height) {
			// 屏幕放不下 ⇒ 整块上移，最后一行贴着屏幕底边（宁可压住 GUI 也不画到屏幕外）
			y = this.height - totalHeight;
		}
		y = Math.max(y, 0);
		// ② 逐行居中绘制
		for (int i = 0; i < lines.size(); i++) {
			this.extractTipsLine(graphics, lines.get(i), y + i * TIPS_LINE_STEP);
		}
	}

	/**
	 * 按当前界面拼出提示行（每行宽度 ≤ GUI 主界面宽度）。
	 *
	 * <p>文本本身是玩家给的原文，只有键位用 {@code %s} 占位。
	 */
	private List<String> tipsLines() {
		List<String> logical = new ArrayList<>();
		if (this.menu.isMapMode()) {
			String landingKey = keyName(FullFunnyKeyMappings.MAP_FOCUS_LANDING);
			String launcherKey = keyName(FullFunnyKeyMappings.MAP_FOCUS_LAUNCHER);
			// ★ 玩家要求：地图视角的键位提示第一 / 第二行上下对调。
			logical.add(Component.translatable(TIPS_MAP_LINE_2, landingKey, launcherKey).getString());
			logical.add(Component.translatable(TIPS_MAP_LINE_1).getString());
		}
		List<String> lines = new ArrayList<>();
		for (String line : logical) {
			this.wrapTipsLine(line, lines);
		}
		return lines;
	}

	/** 当前绑定的按键名（改键后跟着变）。 */
	private static String keyName(KeyMapping key) {
		return key.getTranslatedKeyMessage().getString();
	}

	/**
	 * 按空格把一行文本折成若干行，每行宽度 ≤ {@link #imageWidth}。
	 *
	 * <p>不会把 {@code 右键生物-锁定生物} 这种用 {@code -} 连起来的整段拆开
	 * （只有空格才是断点）；单个词自己就超宽时独占一行，交给
	 * {@link #extractTipsLine} 等比缩小。
	 */
	private void wrapTipsLine(String text, List<String> out) {
		// 放得下就原样保留（玩家原文里的双空格等都不动）。
		if (this.font.width(text) <= this.imageWidth) {
			out.add(text);
			return;
		}
		String[] words = text.split(" ");
		StringBuilder current = new StringBuilder();
		for (String word : words) {
			if (word.isEmpty()) {
				continue;
			}
			String candidate = current.length() == 0 ? word : current + " " + word;
			if (current.length() > 0 && this.font.width(candidate) > this.imageWidth) {
				out.add(current.toString());
				current = new StringBuilder(word);
			} else {
				current = new StringBuilder(candidate);
			}
		}
		if (current.length() > 0) {
			out.add(current.toString());
		}
	}

	/** 画一行提示：水平居中、宽度超过 GUI 主界面宽度时只缩小这一行。 */
	private void extractTipsLine(GuiGraphicsExtractor graphics, String text, int y) {
		int textWidth = this.font.width(text);
		float scale = textWidth > this.imageWidth
				? (float) this.imageWidth / (float) textWidth
				: 1.0F;
		int drawWidth = Mth.ceil(textWidth * scale);
		int x = this.leftPos + (this.imageWidth - drawWidth) / 2;
		// 26.1.2：pose 换成 Matrix3x2fStack（2D） —— pushPose/popPose → pushMatrix/popMatrix，
		// translate 只有 (x, y)，scale 只有 (x, y)。这里的 z 分量本来就是 0 / 1，语义不变。
		graphics.pose().pushMatrix();
		graphics.pose().translate(x, y);
		graphics.pose().scale(scale, scale);
		// 26.1.2：drawString → text（参数含义相同：字体、文本、坐标、颜色、是否阴影）。
		// ★ 颜色必须是「带 alpha 的 ARGB」（这里是 0xFF<<24 | RGB）。
		//   GuiGraphicsExtractor#text 里第一句就是 `if (ARGB.alpha(color) != 0)` ——
		//   传 0xAAAAAA 这种 alpha=0 的写法会被<b>静默丢弃</b>，整块文字直接不渲染。
		graphics.text(this.font, text, 0, 0, TIPS_COLOR, false);
		graphics.pose().popMatrix();
	}

	// ------------------------------------------------------------------
	// 地图
	// ------------------------------------------------------------------

	/**
	 * 地图主体的提交顺序 = 旧的 z 顺序（新范式里没有 z，只有提交顺序）。
	 *
	 * <p>旧实现里落点方框 / X 图标的 z（0 / 30）比头像（60+）低，但代码上是<b>先画头像、
	 * 后画它们</b>，靠 z 硬压回头像下面；新范式里「后提交 = 更靠前」，所以这里把
	 * 落点方框 + X 图标挪到<b>头像之前</b>提交，视觉结果与 1.21.1 一致。
	 */
	private void extractMap(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		int x0 = this.leftPos + MAP_X;
		int y0 = this.topPos + MAP_Y;
		// ★ 玩家要求：贴图里这块空白区域当成「显示屏」——
		//   只显示裁到这块矩形里的画面，落在框外的一律裁掉（地形 / 半径圆 / 头像 / 落点 X 都算）。
		graphics.fill(x0, y0, x0 + MAP_W, y0 + MAP_H, 0xD0101820);
		graphics.enableScissor(x0, y0, x0 + MAP_W, y0 + MAP_H);
		this.extractTerrain(graphics, x0, y0);
		this.extractCircle(graphics, x0, y0);
		graphics.disableScissor();
		// ★ 26.1.2：旧的 z 顺序在这里补回来 —— 见方法注释。
		graphics.enableScissor(x0, y0, x0 + MAP_W, y0 + MAP_H);
		this.extractLandingTile(graphics, x0, y0);
		this.extractLandingMarker(graphics, x0, y0);
		graphics.disableScissor();
		// 头像单独走：26.1.2 的 InventoryScreen#renderEntityInInventoryFollowsAngle 不再自己
		// enableScissor/disableScissor（旧版会），而是把当前 scissor 记进 PIP render state；
		// 所以下面每个头像前后仍然自己开关一次裁剪，语义与旧版一致（头像被地图矩形裁掉）。
		this.extractMapEntities(graphics, x0, y0, mouseX, mouseY);
	}

	/**
	 * 地形 + 16 格网格。
	 *
	 * <p>★ 26.1.2 性能注记：{@code GuiRenderState#findAppropriateNode} 每提交一个元素都会
	 * 在「当前图层」里做一次矩形相交查找，用来决定新元素的层级；同一个图层里元素越多，
	 * 单次查找越慢。地图一帧要提交上千个 1~2px 的方块，若全挤在一层就是 O(n²)（实测 6k 格
	 * ⇒ 每帧 2000 万次相交判断，界面直接卡住）。旧实现里这些方块本来就在<b>同一个 z</b>、
	 * 彼此不重叠（层级无所谓），所以这里<b>每遍历完一列就 {@code nextStratum()}</b>，
	 * 把查找窗口压回「一列的高度」；像素结果与 1.21.1 完全一致。
	 */
	private void extractTerrain(GuiGraphicsExtractor graphics, int x0, int y0) {
		Minecraft mc = this.minecraft;
		if (mc == null || mc.level == null || this.menu.getLauncher() == null) {
			return;
		}
		Level level = mc.level;
		// ★ 本单：缩放是相对「玩家区块渲染值」的倍率，每方块像素数会有小数（约 0.5 ~ 4.5）。
		double cell = this.cellPx();
		int baseY = Mth.floor(this.menu.getLauncher().getY());
		// ★ 玩家要求：地形画成「等大小、随缩放等比变化」的方块。
		//   cell ≥ 1 时按<b>世界方块</b>遍历，每格画 cell × cell 像素，块的左右边缘都取
		//   round(方块边界 × cell) ⇒ 相邻块共用同一条边界：既等大（最多差 1px）、又不留缝。
		//   cell < 1（渲染距离拉大 / 缩到 0.5× 时 1 像素能装下好几格）时改按<b>屏幕像素</b>采样 ——
		//   否则一帧要遍历 30 多万个方块，直接卡死。
		if (cell < 1.0D) {
			for (int sx = 0; sx < MAP_W; sx++) {
				// 26.1.2：一列一层（见方法注释，纯性能，视觉不变）。
				graphics.nextStratum();
				int bx = Mth.floor(this.mapCenterX + (sx + 0.5D - MAP_W * 0.5D) / cell);
				for (int sy = 0; sy < MAP_H; sy++) {
					int bz = Mth.floor(this.mapCenterZ + (sy + 0.5D - MAP_H * 0.5D) / cell);
					int color = this.terrainColorAt(level, baseY, bx, bz);
					if (color == 0) {
						continue;
					}
					graphics.fill(x0 + sx, y0 + sy, x0 + sx + 1, y0 + sy + 1, color);
				}
			}
		} else {
			double halfBlocksX = MAP_W / (2.0D * cell);
			double halfBlocksZ = MAP_H / (2.0D * cell);
			int bxMin = Mth.floor(this.mapCenterX - halfBlocksX) - 1;
			int bxMax = Mth.floor(this.mapCenterX + halfBlocksX) + 1;
			int bzMin = Mth.floor(this.mapCenterZ - halfBlocksZ) - 1;
			int bzMax = Mth.floor(this.mapCenterZ + halfBlocksZ) + 1;
			for (int bx = bxMin; bx <= bxMax; bx++) {
				// 26.1.2：一列一层（见方法注释，纯性能，视觉不变）。
				graphics.nextStratum();
				int px = x0 + (int) Math.round((bx - this.mapCenterX) * cell + MAP_W * 0.5D);
				int pxEnd = x0 + (int) Math.round((bx + 1 - this.mapCenterX) * cell + MAP_W * 0.5D);
				if (pxEnd <= x0 || px >= x0 + MAP_W) {
					continue;
				}
				if (pxEnd <= px) {
					pxEnd = px + 1;
				}
				for (int bz = bzMin; bz <= bzMax; bz++) {
					int py = y0 + (int) Math.round((bz - this.mapCenterZ) * cell + MAP_H * 0.5D);
					int pyEnd = y0 + (int) Math.round((bz + 1 - this.mapCenterZ) * cell + MAP_H * 0.5D);
					if (pyEnd <= y0 || py >= y0 + MAP_H) {
						continue;
					}
					if (pyEnd <= py) {
						pyEnd = py + 1;
					}
					int color = this.terrainColorAt(level, baseY, bx, bz);
					if (color == 0) {
						continue;
					}
					graphics.fill(Math.max(x0, px), Math.max(y0, py),
							Math.min(x0 + MAP_W, pxEnd), Math.min(y0 + MAP_H, pyEnd), color);
				}
			}
		}
		// 16 格网格，方便判断距离（按世界坐标算相位，屏幕像素 = (world - center) * cell + 半边）。
		// 26.1.2：旧实现画在地形之后、同一个 z=0 ⇒ 压在地形上；这里单独开一层，顺序不变。
		graphics.nextStratum();
		double originX = this.mapCenterX - MAP_W / (2.0D * cell);
		double originZ = this.mapCenterZ - MAP_H / (2.0D * cell);
		for (double wx = Math.ceil(originX / 16.0D) * 16.0D; ; wx += 16.0D) {
			int gx = (int) Math.round((wx - this.mapCenterX) * cell + MAP_W * 0.5D);
			if (gx >= MAP_W) {
				break;
			}
			if (gx >= 0) {
				graphics.fill(x0 + gx, y0, x0 + gx + 1, y0 + MAP_H, 0x30FFFFFF);
			}
		}
		for (double wz = Math.ceil(originZ / 16.0D) * 16.0D; ; wz += 16.0D) {
			int gy = (int) Math.round((wz - this.mapCenterZ) * cell + MAP_H * 0.5D);
			if (gy >= MAP_H) {
				break;
			}
			if (gy >= 0) {
				graphics.fill(x0, y0 + gy, x0 + MAP_W, y0 + gy + 1, 0x30FFFFFF);
			}
		}
	}

	/**
	 * 地图上一格地形该画什么颜色（{@code (bx, bz)} 这一列的最高阻挡方块）。
	 *
	 * <p>返回 {@code 0} 表示「这一列不画」（区块还没加载）—— 地图底色会透出来，
	 * 于是没加载的区域看起来是深蓝灰，而不是纯黑。
	 *
	 * <p>★ 玻璃 / 玻璃板的 {@link MapColor} 是 NONE（{@code col = 0}）。旧代码直接拿 0 当 RGB，
	 * 再或上不透明 alpha，结果就是纯黑；无色的玻璃、浅色玻璃板最明显。
	 * 这里对 NONE 做两层兜底：染色玻璃用染料色，普通玻璃透出下方方块颜色，
	 * 下方也没有时给一块浅色玻璃色，不再画成黑色。
	 */
	private int terrainColorAt(Level level, int baseY, int bx, int bz) {
		BlockPos probe = new BlockPos(bx, 0, bz);
		if (!level.hasChunkAt(probe)) {
			return 0;
		}
		int by = level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
		// 26.1.2：getMinBuildHeight() 改名为 getMinY()。
		BlockPos pos = new BlockPos(bx, Math.max(level.getMinY(), by - 1), bz);
		int rgb = terrainMapRgb(level, pos);
		float brightness = 0.72F + Mth.clamp((by - baseY) * 0.025F, -0.22F, 0.35F);
		int red = Mth.clamp((int) (((rgb >> 16) & 0xFF) * brightness), 0, 255);
		int green = Mth.clamp((int) (((rgb >> 8) & 0xFF) * brightness), 0, 255);
		int blue = Mth.clamp((int) ((rgb & 0xFF) * brightness), 0, 255);
		return 0xFF000000 | (red << 16) | (green << 8) | blue;
	}

	/** 玻璃下方也没有可取样方块时的浅玻璃色（不再画成纯黑）。 */
	private static final int GLASS_FALLBACK_RGB = 0xB8D4E0;
	/** 无色玻璃叠在下方方块上的淡蓝灰染色。 */
	private static final int GLASS_TINT_RGB = 0xC4DEE8;
	/** 遮光玻璃在 MapColor.NONE 时的深色兜底。 */
	private static final int TINTED_GLASS_RGB = 0x30343A;

	/**
	 * 地图上一格地形的 RGB。
	 *
	 * <p>原版把玻璃 / 玻璃板的 {@link MapColor} 设为 {@link MapColor#NONE}，
	 * 其 {@code col} 是 0；直接拿它当颜色再补 alpha 就会得到纯黑。
	 * 这里按「染色玻璃 → 玻璃下方方块 → 浅玻璃色」兜底。
	 */
	private static int terrainMapRgb(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		MapColor mapColor = state.getMapColor(level, pos);
		int rgb = mapColor.col;
		if (mapColor != MapColor.NONE && rgb != 0) {
			return rgb;
		}

		int stained = stainedGlassRgb(state);
		if (stained >= 0) {
			return stained;
		}

		int underlay = underlayMapRgb(level, pos);
		if (state.is(Blocks.TINTED_GLASS)) {
			return underlay < 0 ? TINTED_GLASS_RGB
					: blendRgb(underlay, TINTED_GLASS_RGB, 0.70F);
		}
		if (underlay < 0) {
			return GLASS_FALLBACK_RGB;
		}
		if (!isGlassLike(state)) {
			return underlay;
		}
		// 无色玻璃透出下方地形，但加一点玻璃色，避免下方正好是深色方块时看起来仍是黑的。
		return blendRgb(underlay, GLASS_TINT_RGB, 0.34F);
	}

	/** 染色玻璃 / 染色玻璃板的染料色；普通方块返回 -1。 */
	private static int stainedGlassRgb(BlockState state) {
		if (state.getBlock() instanceof StainedGlassBlock glass) {
			return glass.getColor().getFireworkColor() & 0xFFFFFF;
		}
		if (state.getBlock() instanceof StainedGlassPaneBlock pane) {
			return pane.getColor().getFireworkColor() & 0xFFFFFF;
		}
		return -1;
	}

	/** 向下找第一个有有效 MapColor 的方块（跳过玻璃 / 空气 / 其它 NONE）。 */
	private static int underlayMapRgb(Level level, BlockPos pos) {
		// 26.1.2：getMinBuildHeight() 改名为 getMinY()。
		int minY = level.getMinY();
		// 只往下看 8 格：玻璃通常贴着地面 / 水面；更高处的玻璃直接走浅色兜底，
		// 避免每帧对整张地图的每个玻璃格做长距离扫描。
		int lastY = Math.max(minY, pos.getY() - 8);
		for (int y = pos.getY() - 1; y >= lastY; y--) {
			BlockPos below = new BlockPos(pos.getX(), y, pos.getZ());
			BlockState state = level.getBlockState(below);
			MapColor color = state.getMapColor(level, below);
			if (color != MapColor.NONE && color.col != 0) {
				return color.col;
			}
		}
		return -1;
	}

	private static boolean isGlassLike(BlockState state) {
		return state.is(Blocks.GLASS)
				|| state.is(Blocks.GLASS_PANE)
				|| state.is(Blocks.TINTED_GLASS)
				|| state.getBlock() instanceof StainedGlassBlock
				|| state.getBlock() instanceof StainedGlassPaneBlock;
	}

	private static int blendRgb(int base, int overlay, float amount) {
		float keep = 1.0F - amount;
		int r = (int) (((base >> 16) & 0xFF) * keep + ((overlay >> 16) & 0xFF) * amount);
		int g = (int) (((base >> 8) & 0xFF) * keep + ((overlay >> 8) & 0xFF) * amount);
		int b = (int) ((base & 0xFF) * keep + (overlay & 0xFF) * amount);
		return (Mth.clamp(r, 0, 255) << 16) | (Mth.clamp(g, 0, 255) << 8) | Mth.clamp(b, 0, 255);
	}

	private void extractCircle(GuiGraphicsExtractor graphics, int x0, int y0) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null) {
			return;
		}
		// 26.1.2：旧实现与地形同 z=0、但在地形之后提交 ⇒ 压在地形上；单独开一层保持这个顺序。
		graphics.nextStratum();
		double cell = this.cellPx();
		double cx = x0 + MAP_W * 0.5D + (launcher.getX() - this.mapCenterX) * cell;
		double cy = y0 + MAP_H * 0.5D + (launcher.getZ() - this.mapCenterZ) * cell;
		// ★ 半径圆就是「能收成生物弹药」的范围：和 isWithinCaptureRange 用同一个常量，
		//   改判定时圆一定跟着变，不会再出现「圈里点不了、圈外反而能收」的观感。
		//   缩到 0.5× + 大渲染距离时半径不足 1 像素 ⇒ 保底 3 像素，否则整个收服范围会「消失」。
		double radius = Math.max(3.0D, WhirlwindLauncherEntity.CAPTURE_RADIUS * cell);
		int glow = launcher.getGlowColor();
		int fill = (0x38 << 24) | glow;
		int outline = 0xFF000000 | glow;
		int halo = 0x70000000;
		for (int dy = (int) -radius; dy <= (int) radius; dy++) {
			int half = (int) Math.sqrt(Math.max(0.0D, radius * radius - dy * dy));
			int y = (int) Math.round(cy) + dy;
			if (y < y0 || y >= y0 + MAP_H) {
				continue;
			}
			int xa = Math.max(x0, (int) Math.round(cx) - half);
			int xb = Math.min(x0 + MAP_W - 1, (int) Math.round(cx) + half);
			if (xb >= xa) {
				graphics.fill(xa, y, xb + 1, y + 1, fill);
			}
		}
		// 描边分两层：外圈一圈黑（任何地形上都看得清），内圈用发射器的发光色。
		for (int i = 0; i < 192; i++) {
			double a = Math.PI * 2.0D * i / 192.0D;
			for (int k = 0; k < 2; k++) {
				double r = radius + (k == 0 ? 0.0D : -1.0D);
				int x = (int) Math.round(cx + Math.cos(a) * r);
				int y = (int) Math.round(cy + Math.sin(a) * r);
				if (x >= x0 && x < x0 + MAP_W && y >= y0 && y < y0 + MAP_H) {
					graphics.fill(x, y, x + 1, y + 1, k == 0 ? halo : outline);
				}
			}
		}
	}

	/**
	 * 这只生物要不要在地图上<b>隐藏</b>。
	 *
	 * <p>玩家要求「地图界面内不显示隐身的生物」：隐身本来就是用来躲雷达的，不该被这张地图照出来。
	 *
	 * <p>判定口径与 {@code SupernovaWarhammerOutlineRenderer} / 原版 HUD 一致，两个都判、
	 * 宁可少显示不可多显示：
	 * <ul>
	 *   <li>{@link Entity#isInvisibleTo(Player)} —— 隐身药水 + 队伍 / 旁观者规则（对本地玩家不可见才算）；</li>
	 *   <li>{@link Entity#isInvisible()} —— 补标志位兜底（有些实体的隐身不走药水）。</li>
	 * </ul>
	 */
	private boolean isHiddenOnMap(LivingEntity entity) {
		if (entity.isInvisible()) {
			return true;
		}
		Player player = this.minecraft == null ? null : this.minecraft.player;
		return player != null && entity.isInvisibleTo(player);
	}

	private void extractMapEntities(GuiGraphicsExtractor graphics, int x0, int y0, int mouseX, int mouseY) {
		this.hoveredMapEntity = null;
		Minecraft mc = this.minecraft;
		if (mc == null || mc.level == null) {
			return;
		}
		double cell = this.cellPx();
		double halfW = MAP_W / (2.0D * cell) + 8.0D;
		double halfH = MAP_H / (2.0D * cell) + 8.0D;
		// ★ 本单（玩家要求「取消地图界面隐藏生物头像」）：不再按「是否露天」过滤 ——
		//   洞里 / 屋檐下的生物、以及装了末影珍珠的改装也不再有区别，地图上一律显示。
		// 26.1.2：getMinBuildHeight()/getMaxBuildHeight() → getMinY()/getMaxY()；
		// 旧 getMaxBuildHeight() 是「最高层 + 1」（开区间上界），所以这里 +1 保持等价。
		List<LivingEntity> entities = mc.level.getEntitiesOfClass(LivingEntity.class,
				new net.minecraft.world.phys.AABB(this.mapCenterX - halfW, mc.level.getMinY(),
						this.mapCenterZ - halfH, this.mapCenterX + halfW, mc.level.getMaxY() + 1,
						this.mapCenterZ + halfH))
				.stream()
				// ★ 玩家要求：地图上不显示<b>隐身</b>的生物（它们是靠隐身混进来的，不该被雷达照出来）。
				//   判定口径与轮廓渲染 / 原版 HUD 一致：
				//     isInvisibleTo(玩家) —— 隐身药水 + 队伍 / 旁观者规则（对本地玩家「看不见」才算）；
				//     isInvisible()      —— 补标志位兜底（有些实体的隐身不体现在药水上）。
				//   两个都判、宁可少显示不可多显示，与 SupernovaWarhammerOutlineRenderer 的写法相同。
				.filter(entity -> !isHiddenOnMap(entity))
				.toList();
		if (entities.size() > 64) {
			entities = entities.subList(0, 64);
		}
		int size = MAP_AVATAR;
		double best = Double.MAX_VALUE;
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		// ★ 本单收集三样：实体本身（按索引与 spots 对齐）、位置、图层。
		//   spots 的第三位就是图层号，先全填 0，交给 assignAvatarLayers 分配。
		List<LivingEntity> drawn = new ArrayList<>();
		List<int[]> spots = new ArrayList<>();
		for (LivingEntity entity : entities) {
			double sx = x0 + MAP_W * 0.5D + (entity.getX() - this.mapCenterX) * cell;
			double sy = y0 + MAP_H * 0.5D + (entity.getZ() - this.mapCenterZ) * cell;
			int left = (int) Math.round(sx) - size / 2;
			int top = (int) Math.round(sy) - size / 2;
			// 以前是「只要有一角出框就整只不画」；现在地图有裁剪了，出框的部分让 scissor 裁掉，
			// 边缘的生物也能看到（和 Xaero 小地图一样）。
			if (left >= x0 + MAP_W || left + size <= x0 || top >= y0 + MAP_H || top + size <= y0) {
				continue;
			}
			drawn.add(entity);
			spots.add(new int[] {left, top, 0});
			// ★ 悬停取「头像中心离鼠标最近」的那只：头像叠在一起时不会再随机命中，
			//   玩家点圈里的生物却收到圈外那只（「范围反了」的观感）就是它。
			int hl = Math.max(left, x0);
			int ht = Math.max(top, y0);
			int hr = Math.min(left + size, x0 + MAP_W);
			int hb = Math.min(top + size, y0 + MAP_H);
			if (mouseX >= hl && mouseX < hr && mouseY >= ht && mouseY < hb) {
				double d = (sx - mouseX) * (sx - mouseX) + (sy - mouseY) * (sy - mouseY);
				if (d < best) {
					best = d;
					this.hoveredMapEntity = entity;
				}
			}
		}
		if (drawn.isEmpty()) {
			return;
		}
		// ① 分配图层：世界高度 Y 小的先占低层；同层且方框相交就把后来者往上一层层挪。
		assignAvatarLayers(drawn, spots, size);
		// ② 按「图层从下往上」绘制。同一层里按世界 Y 升序 —— 超出层数上限被挤到同一层的那几只，
		//    仍然是「Y 大的压在上面」，不会因为挤层而前后颠倒。
		List<Integer> order = new ArrayList<>(drawn.size());
		for (int i = 0; i < drawn.size(); i++) {
			order.add(i);
		}
		order.sort((a, b) -> {
			int la = spots.get(a)[2];
			int lb = spots.get(b)[2];
			if (la != lb) {
				return Integer.compare(la, lb);
			}
			return compareAvatarOrder(drawn, a, b);
		});
		for (int idx : order) {
			int[] spot = spots.get(idx);
			LivingEntity entity = drawn.get(idx);
			// ★ 26.1.2：旧代码这里是 pose().translate(0, 0, BASE + layer × STEP)，用数值 z 分层。
			//   新范式没有 z：每个头像单独开一层 stratum，提交顺序就是层序 ——
			//   上一层头像整块（含边框）盖住下一层，和 1.21.1 的观感一致。
			graphics.nextStratum();
			// 每个头像前后都要重开一次裁剪：26.1.2 的 renderEntityInInventoryFollowsAngle 把
			// 当前 scissor 记进 PIP render state（不再自己开关），这里显式给上地图矩形。
			graphics.enableScissor(x0, y0, x0 + MAP_W, y0 + MAP_H);
			this.extractHeadAvatarBody(graphics, entity, spot[0], spot[1], size);
			// ★ 锁定框跟着自己的头像走（同一图层，画在头之后）：
			//   上层头像会连这块框一起盖住下层 —— 这正是「图层」该有的样子。
			//   以前它在循环外统一画到 z=320，于是所有锁定框都浮在最上面，重叠时同样互相穿插。
			if (WhirlwindLauncherLandingLock.isLocked(launcher)
					&& entity.getId() == WhirlwindLauncherLandingLock.entityId(launcher)) {
				this.drawLockedAvatarFrame(graphics, spot[0], spot[1], size);
			}
			graphics.disableScissor();
		}
	}

	/**
	 * <b>给地图头像分配图层</b>（玩家：「Y 越大图层越靠上；如果图层一致，就让其中一个
	 * 头像的图层上移，直到所有重叠的图层不一致」）。
	 *
	 * <p>做法：按 {@link #compareAvatarOrder} 排序（<b>整格高度 Y → 实体 ID</b>）依次处理。
	 * 每只头像从图层 0 开始试，只要和<b>已经分好层的</b>某只「同层 + 方框相交」就
	 * {@code layer++} 再试，直到找不到冲突为止。于是：
	 * <ul>
	 *   <li>不重叠的头像永远落在图层 0（共用一层，谁也不会挡谁）；</li>
	 *   <li>重叠的两只：Y 小的先占低层，Y 大的必然被抬到更高层 ⇒「Y 越大越靠上」；</li>
	 *   <li>三只叠在一起依次被抬到 0 / 1 / 2，不会出现两个同层的重叠框。</li>
	 * </ul>
	 *
	 * <p>相交判定用<b>含边框的方框</b>（{@code size + 2}）：只比 12×12 内容区的话，
	 * 两只头像刚好错开 1px 时内容不相交、边框却会互相压线，重叠又回来了。
	 *
	 * <p>超过 {@link #MAP_AVATAR_MAX_LAYER} 时停在最高层（正常地图上不会有 5 只
	 * 尺寸相同的头顶在同一个像素上）。
	 */
	private static void assignAvatarLayers(List<LivingEntity> drawn, List<int[]> spots, int size) {
		int n = drawn.size();
		if (n <= 1) {
			return;
		}
		List<Integer> byY = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			byY.add(i);
		}
		byY.sort((a, b) -> compareAvatarOrder(drawn, a, b));
		int box = size + 2;
		for (int k = 0; k < n; k++) {
			int idx = byY.get(k);
			int[] me = spots.get(idx);
			int layer = 0;
			while (true) {
				boolean conflict = false;
				for (int j = 0; j < k; j++) {
					int[] other = spots.get(byY.get(j));
					if (other[2] == layer && avatarBoxesOverlap(me, other, box)) {
						conflict = true;
						break;
					}
				}
				if (!conflict) {
					break;
				}
				layer++;
			}
			me[2] = Math.min(layer, MAP_AVATAR_MAX_LAYER);
		}
	}

	/**
	 * 头像的<b>图层排序键</b>：<b>整格高度 → 实体 ID → 列表位置</b>。
	 *
	 * <p>★ 本单（玩家）：「不移动的情况下，一会儿 mob1 在上面、一会儿 mob2 在上面」。
	 * 上一版直接用 {@code Double.compare(getY(), getY())} 排序，有两个不稳定源：
	 * <ol>
	 *   <li><b>Y 会抖</b>：发光鱿鱼这类水生生物每 tick 都在小幅上浮 / 下潜，两只挤在一起时
	 *       {@code 9.31} 与 {@code 9.32} 会来回互换，谁在上面就跟着来回换；</li>
	 *   <li><b>列表顺序会变</b>：{@code getEntitiesOfClass} 的返回顺序取决于实体分区的遍历顺序，
	 *       同 Y 时按索引破平 ⇒ 同一帧内先画的可能是 A、下一帧可能是 B。</li>
	 * </ol>
	 * 所以把 Y <b>量化到整格</b>（{@code Mth.floor}），同一格内再按<b>实体 ID</b>决定先后：
	 * 两者都是稳定值，只要生物没有真的换一格高度，图层顺序就不会变。
	 */
	private static int compareAvatarOrder(List<LivingEntity> drawn, int a, int b) {
		int ya = Mth.floor(drawn.get(a).getY());
		int yb = Mth.floor(drawn.get(b).getY());
		if (ya != yb) {
			return Integer.compare(ya, yb);
		}
		int ia = drawn.get(a).getId();
		int ib = drawn.get(b).getId();
		if (ia != ib) {
			return Integer.compare(ia, ib);
		}
		return Integer.compare(a, b);
	}

	/**
	 * 两只头像「含 1px 边框」的方框是否相交（{@code left-1 .. left+size+1}）。
	 *
	 * <p>左右 / 上下都按<b>开区间</b>判：边贴边（相距正好 {@code box}）算不相交，
	 * 因为那时两只的边框只是挨着、并没有压在对方身上。
	 */
	private static boolean avatarBoxesOverlap(int[] a, int[] b, int box) {
		return a[0] < b[0] + box && b[0] < a[0] + box
				&& a[1] < b[1] + box && b[1] < a[1] + box;
	}

	/**
	 * <b>★ 本单（玩家）：「落点锁定」的生物头像框。</b>玩家原话：
	 * <blockquote>「右键锁定边框改为 把黑色边框加粗1px并渲染至发光颜色（默认白色）」</blockquote>
	 *
	 * <p>也就是：<b>不再</b>画早先那个「右上角折角」的白框，而是把头像外面那圈 1px 的深色边框
	 * （{@link #extractHeadAvatar} 里那句 {@code 0xE0101010}）<b>加粗到 2px</b>，
	 * 颜色换成<b>发射器的发光色</b>（{@link WhirlwindLauncherEntity#getGlowColor()} ——
	 * 与地图上落点那一格的框同色，染料 / 刷子改的就是它；默认 {@code 0xbfcee7}）。
	 *
	 * <p>画法：从 {@code left-2} 到 {@code left+size+2} 的一圈 2px 实心环 —— 内边仍然紧贴头像
	 * （{@link #MAP_AVATAR} 的 12×12），正好把原来那 1px 深色环整个盖住、再往外多 1px，
	 * 于是「黑色边框加粗 1px」在像素上严格成立。头像自己的底色与描边（敌对生物那条红边）
	 * 在环的内侧，完全不受影响。
	 *
	 * <p>★ 本单起它<b>跟着自己的头像走同一图层</b>（调用点在头像本体之后、同一层里），
	 * 不再统一盖到最上层：重叠时上层头像应该连这块框一起把下层压住，否则又回到
	 * 「所有框互相穿插」的老样子。
	 */
	private void drawLockedAvatarFrame(GuiGraphicsExtractor graphics, int left, int top, int size) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		int glow = launcher != null ? launcher.getGlowColor() : WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR;
		drawThickFrame(graphics, left - 2, top - 2, left + size + 2, top + size + 2,
				LOCK_FRAME_THICKNESS, 0xFF000000 | (glow & 0xFFFFFF));
	}

	/**
	 * 画一个「{@code thickness} 像素厚的实心方框」。
	 *
	 * <p>{@link GuiGraphicsExtractor#fill} 一次只能画实心矩形，画不了空心框，所以拆成四条边拼；
	 * 上下两条占满整宽、左右两条夹在它们之间 —— 这样四角只被画一次，
	 * 即使颜色带透明也不会叠出更深的角。
	 */
	private static void drawThickFrame(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2,
			int thickness, int color) {
		int t = Math.max(1, thickness);
		graphics.fill(x1, y1, x2, y1 + t, color);
		graphics.fill(x1, y2 - t, x2, y2, color);
		graphics.fill(x1, y1 + t, x1 + t, y2 - t, color);
		graphics.fill(x2 - t, y1 + t, x2, y2 - t, color);
	}

	/**
	 * 画「生物头像」：玩家用 2D 皮肤脸，其它生物用<b>头部的特写</b>
	 * （方框大小由 {@code size} 决定：地图上 {@link #MAP_AVATAR}、发射槽 {@link #AVATAR_SIZE}）。
	 *
	 * <p>这是<b>固定层级</b>的便捷入口（发射槽用它，旧实现是 z=200）；地图要按图层叠放，
	 * 走 {@link #extractHeadAvatarBody} 并自己开 stratum。
	 */
	private void extractHeadAvatar(GuiGraphicsExtractor graphics, LivingEntity entity, int left, int top, int size) {
		// 旧实现：GUI 的 z 是「越大越靠前」：物品图标画在 z=150、提示框在 z=400。
		// 头像直接画在 z=0 的话会被槽位里的物品图标（以及提示框背景）盖住，所以整体抬到 200。
		// 26.1.2：这一句等价于「单独开一层」—— 本方法一定是在槽位物品提交之后调用的。
		graphics.nextStratum();
		this.extractHeadAvatarBody(graphics, entity, left, top, size);
	}

	/**
	 * 头像的<b>本体</b>（底色 + 描边 + 头 + 最后补的一圈 1px 边框）——
	 * <b>不自己开层</b>，由调用方先把图层定好（地图按图层逐个 nextStratum）。
	 *
	 * <p>为什么边框要画在<b>头之后</b>（本单）：26.1.2 里 3D 头是 PIP render state，
	 * 由 {@code GuiEntityRenderer} 先渲染进一块 12×12 的小纹理再 blit 回来，
	 * 整个头像（含底色 / 头 / 边框）在同一层里按提交顺序叠加，边框放最后画最省心。
	 *
	 * <p>玩家：直接用 {@link PlayerFaceExtractor} 贴皮肤的 8×8 脸部（含帽子层），
	 * 就是原版玩家头像那种「纯 2D 皮肤贴图」。
	 *
	 * <p>其它生物：恢复「特写头部」的画法 —— 缩放统一按「一颗头 ≈ 0.55 格」算
	 * （玩家头 0.5 格），把<b>头部中心</b>（≈ 眼睛高度）对准方框中心，超出方框的部分由
	 * PIP 纹理本身裁掉（26.1.2 的 renderEntityInInventoryFollowsAngle 渲染进的就是
	 * (x0,y0)-(x1,y1) 这块大小的纹理，不再需要自己 enableScissor）。
	 * 相机角度固定正对（yaw = 180、pitch = 0），所以 3D 头在 GUI 的
	 * 正交投影下就是一张扁平的正脸图。
	 */
	private void extractHeadAvatarBody(GuiGraphicsExtractor graphics, LivingEntity entity, int left, int top,
			int size) {
		int border = entity.getType().getCategory() == MobCategory.MONSTER
				? 0xFFB03030
				: 0xFF2B2B2B;
		graphics.fill(left - 1, top - 1, left + size + 1, top + size + 1, 0xE0101010);
		graphics.fill(left, top, left + size, top + size, border);
		if (entity instanceof AbstractClientPlayer player) {
			// 26.1.2：PlayerFaceRenderer.draw → PlayerFaceExtractor.extractRenderState
			// （同一个 8×8 脸部 + 帽子层，参数顺序不变）。
			PlayerFaceExtractor.extractRenderState(graphics, player.getSkin(), left, top, size);
		} else {
			float eye = Math.max(0.2F, entity.getEyeHeight());
			float body = Math.max(0.4F, entity.getBbHeight());
			// 缩放统一按「一颗头 ≈ 0.55 格」（玩家头 0.5 格）算：所有生物头像大小一致，
			// 不会因为各体型估头高的公式不同而忽大忽小；超出方框的部分由 PIP 纹理裁掉。
			int scale = Math.max(4, Math.round(size / 0.55F));
			// 原版把「碰撞箱中点」对准方框中心（translate.y = bbHeight/2 + yOffset）。
			// 这里要的是「头部中心」对准方框中心：头的中心 ≈ 眼睛高度，所以 yOffset = eye - bbHeight/2。
			float yOffset = eye - body * 0.5F;
			// ★ 玩家要求：头像要是「正脸图像」，不是跟着鼠标转的实体。
			//   GUI 的投影是正交的，所以正对镜头的 3D 头看起来就是一张扁平的正脸图：
			//   角度固定 0（yaw = 180 ⇒ 正对镜头、pitch = 0 ⇒ 不抬头不低头）。
			InventoryScreen.renderEntityInInventoryFollowsAngle(graphics, left, top,
					left + size, top + size, scale, yOffset, 0.0F, 0.0F, entity);
		}
		// ★ 本单：头画完之后再补一圈 1px 深色边框 —— 保证这一只的方框是完整一圈，
		//   并且它属于<b>本图层</b>：上一层头像会整块（含框）盖住它，而不是所有框都浮在最上面。
		drawThickFrame(graphics, left - 1, top - 1, left + size + 1, top + size + 1, 1, 0xE0101010);
	}

	private void extractLandingMarker(GuiGraphicsExtractor graphics, int x0, int y0) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null) {
			return;
		}
		Optional<BlockPos> landing = launcher.getLandingPos();
		if (landing.isEmpty()) {
			return;
		}
		BlockPos pos = landing.get();
		double cell = this.cellPx();
		int sx = (int) Math.round(x0 + MAP_W * 0.5D + (pos.getX() + 0.5D - this.mapCenterX) * cell);
		int sy = (int) Math.round(y0 + MAP_H * 0.5D + (pos.getZ() + 0.5D - this.mapCenterZ) * cell);
		// ★ 玩家给了 X 图标（10×9 的贴图），直接贴图，不再用画线拼。
		int w = 10;
		int h = 9;
		// ★ 玩家要求（图三）：落点跑出地图显示范围时不能直接不画，而是把 X 贴到地图边缘，
		//   这样「落点在哪个方向」仍然一眼能看出来。
		int left = Mth.clamp(sx - w / 2, x0 + 1, x0 + MAP_W - w - 1);
		int top = Mth.clamp(sy - h / 2, y0 + 1, y0 + MAP_H - h - 1);
		// ★ 玩家要求：落点图标的图层要<b>低于</b>生物头像标志 ——
		//   头像按图层一个个 nextStratum 往上叠，所以这里单独占一层、并且必须在头像之前提交
		//   （见 {@link #extractMap} 的顺序说明）。
		graphics.nextStratum();
		graphics.blit(RenderPipelines.GUI_TEXTURED, LANDING_MARKER, left, top, 0.0F, 0.0F, w, h, w, h);
	}

	/**
	 * 地图上给落点那一格画一个「发光颜色的框」：贴着方块格边界的 1px 描边。
	 *
	 * <p>和取景画面里的落点方块是同一个颜色（发射器的发光色），画在头像之上、X 图标之下。
	 */
	private void extractLandingTile(GuiGraphicsExtractor graphics, int x0, int y0) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null) {
			return;
		}
		BlockPos pos = launcher.getLandingPos().orElse(null);
		if (pos == null) {
			return;
		}
		// 26.1.2：旧 z=0（在地形 / 圆圈之上、X 图标之下）⇒ 单独一层，垫在 X 图标下面。
		graphics.nextStratum();
		double cell = this.cellPx();
		int px = x0 + (int) Math.floor((pos.getX() - this.mapCenterX) * cell + MAP_W * 0.5D);
		int py = y0 + (int) Math.floor((pos.getZ() - this.mapCenterZ) * cell + MAP_H * 0.5D);
		// ★ 缩到最远时一格可能不足 1 像素，框会细到看不见 —— 保底 3 像素，
		//   保证缩到最远时落点依然是个能看见的小方框。
		int size = Math.max(3, (int) Math.round(cell));
		int x1 = Math.max(x0, px);
		int y1 = Math.max(y0, py);
		int x2 = Math.min(x0 + MAP_W, px + size);
		int y2 = Math.min(y0 + MAP_H, py + size);
		if (x2 <= x1 || y2 <= y1) {
			return;
		}
		int color = 0xFF000000 | launcher.getGlowColor();
		graphics.fill(x1, y1, x2, y1 + 1, color);
		graphics.fill(x1, y2 - 1, x2, y2, color);
		graphics.fill(x1, y1, x1 + 1, y2, color);
		graphics.fill(x2 - 1, y1, x2, y2, color);
	}

	// ------------------------------------------------------------------
	// 地图选点：某一列最高的方块 Y
	// ------------------------------------------------------------------

	/**
	 * <b>某一列最高的「可站立地表」方块 Y</b>（地图选点的默认 Y）。
	 *
	 * <p>★ 本次修复：改用 {@link Heightmap.Types#MOTION_BLOCKING_NO_LEAVES}（<b>忽略树叶</b>）
	 * 再往下找第一个真正挡人的方块。以前用的是 {@code WORLD_SURFACE}，也就是「这一列最高的
	 * 方块」—— 树林里点地面会落在树冠上、屋檐下点地面会落在屋顶上，落点比炮口还高好几格，
	 * 弹体自然在半路撞树 / 撞屋顶就炸了（玩家看到的「在空中命中、爆炸、然后被卸载」）。
	 *
	 * <p>想要<b>更低</b>的平地（洞穴、屋檐下、山坳）：按住 <b>Shift</b> 点 —— 见 {@link #pickLandingY}。
	 */
	private int surfaceY(double worldX, double worldZ) {
		return this.surfaceYAtOrBelow(worldX, worldZ, Integer.MAX_VALUE);
	}

	/**
	 * 某一列在 {@code notAbove} 之下、最高的「可站立地表」Y。
	 *
	 * @param notAbove 只在这个高度以下找（{@link Integer#MAX_VALUE} = 不限，取这一列最高的地表）
	 */
	private int surfaceYAtOrBelow(double worldX, double worldZ, int notAbove) {
		Level level = this.minecraft != null ? this.minecraft.level : null;
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (level == null) {
			return launcher != null ? Mth.floor(launcher.getY()) : 0;
		}
		int bx = Mth.floor(worldX);
		int bz = Mth.floor(worldZ);
		// MOTION_BLOCKING_NO_LEAVES 返回「最高的阻挡方块上面那一格」，所以方块 Y = height - 1。
		int height = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
		// 空列（height == 最小建造高度，整列没有方块）时退回发射器 Y，避免落点掉到地底。
		// 26.1.2：getMinBuildHeight() 改名为 getMinY()。
		if (height <= level.getMinY()) {
			return launcher != null ? Mth.floor(launcher.getY()) : level.getMinY();
		}
		int top = Math.min(height - 1, notAbove);
		// 从 top 往下走，遇到的第一个「挡人」的方块就是这一层的地表（空气 / 草 / 火把都跳过）。
		for (int y = top; y > level.getMinY(); y--) {
			BlockPos pos = new BlockPos(bx, y, bz);
			BlockState state = level.getBlockState(pos);
			if (state.isAir() || state.getCollisionShape(level, pos).isEmpty()) {
				continue;
			}
			return y;
		}
		return top;
	}

	/**
	 * 地图点击要用的落点 Y。
	 *
	 * <p>默认 = 这一列最高的可站立地表；<b>按住 Shift</b> = 从「上一次选中的那一格」继续往下
	 * 找下一层地表 —— 于是「点更低的平地（洞穴里 / 屋檐下 / 山坳里）」可以一层层点下去。
	 *
	 * <p>26.1.2：{@code Screen.hasShiftDown()} 这个静态工具没了，Shift 状态改为从
	 * {@link MouseButtonEvent#hasShiftDown()} 一路传进来（判定时刻与旧版相同：都在点击那一刻）。
	 */
	private int pickLandingY(int bx, int bz, double worldX, double worldZ, boolean shiftDown) {
		int top = this.surfaceY(worldX, worldZ);
		if (!shiftDown) {
			return top;
		}
		int from = top;
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		BlockPos current = launcher != null ? launcher.getLandingPos().orElse(null) : null;
		if (current != null && current.getX() == bx && current.getZ() == bz && current.getY() <= top) {
			// 同一列重复 Shift 点击：从上次落点的下一格继续往下钻。
			from = Math.max(minBuildY(), current.getY() - 1);
		}
		return this.surfaceYAtOrBelow(worldX, worldZ, from);
	}

	/** 当前维度最低可放置 Y（只给 {@link #pickLandingY} 夹取用）。 */
	private int minBuildY() {
		Level level = this.minecraft != null ? this.minecraft.level : null;
		// 26.1.2：getMinBuildHeight() 改名为 getMinY()。
		return level != null ? level.getMinY() : 0;
	}

	// ------------------------------------------------------------------
	// 落点锁定（右键地图上的生物）
	// ------------------------------------------------------------------

	/**
	 * 右键地图上的生物 = 把落点锁在它身上（玩家要求）；再右键它一次就解锁。
	 *
	 * <p>★ 本轮（玩家要求）：锁定后落点的 <b>Y 也同步到这只生物</b>（它在飞 / 站在山上，
	 * 落点 Y 跟着变），不再固定取发射器那一层。
	 */
	private void toggleLandingLock(LivingEntity entity) {
		// ★ 本次修复：锁定状态按<b>发射器</b>区分 —— 这台发射器锁谁只看它自己那条记录，
		//   不会因为另一台锁过谁就跟着显示/跟着改落点。
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		// ★ 本次修复：判「是不是同一只」除了 id 也比 UUID —— 实体 id 会在重进世界后被复用，
		//   只比 id 的话「再右键一次解锁」偶尔会失效（点在原来的生物上却当成新目标）。
		if (WhirlwindLauncherLandingLock.isLocked(launcher)
				&& (entity.getId() == WhirlwindLauncherLandingLock.entityId(launcher)
						|| WhirlwindLauncherLandingLock.matches(launcher, entity))) {
			this.clearLandingLock();
			FullFunnyMod.LOGGER.info("[wwl-landing-lock] 解锁 {}（再右键一次）",
					EntityType.getKey(entity.getType()));
			return;
		}
		WhirlwindLauncherLandingLock.lock(launcher, entity);
		FullFunnyMod.LOGGER.info("[wwl-landing-lock] 锁定 {} id={}：落点实时跟着它走",
				EntityType.getKey(entity.getType()), entity.getId());
		// 立刻挪一次：把 lastSavedLanding 清掉就是为了强制发包（不用等它跨方块）。
		this.lastSavedLanding = null;
		this.tickLandingLock(this.menu.getLauncher());
	}

	/**
	 * 解除落点锁定（落点停在原处）。手动改落点、点屏障按钮、生物消失都会走这里。
	 *
	 * <p>★ 本次修复：这里同时把「已同步」标记作废（{@code syncedLockId} 回到初始值），
	 * 于是下一刻的 {@link #syncLandingLock} 一定会把 {@code LOCK_TARGET -1} 发给服务端。
	 * 以前只清客户端静态状态，服务端那份锁定 UUID 一直留着 —— 高抛弹道还在追那只生物。
	 */
	private void clearLandingLock() {
		// ★ 本次修复：只清<b>这台发射器</b>的锁定，别的发射器锁着什么都照旧。
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		// 已经是「没锁定 + 已同步过取消」时直接返回，避免每刻重复发包。
		if (!WhirlwindLauncherLandingLock.isLocked(launcher) && this.syncedLockId == -1) {
			return;
		}
		WhirlwindLauncherLandingLock.clear(launcher);
		this.syncedLockId = Integer.MIN_VALUE;
	}

	/**
	 * 把客户端的锁定状态差量同步给服务端，并和服务端的同步镜像对账。
	 *
	 * <p>两个方向：
	 * <ul>
	 *   <li>客户端锁定变了（右键锁定 / 解锁 / 换目标）⇒ 发 {@code LOCK_TARGET}；</li>
	 *   <li>客户端还锁着，但服务端镜像已经是「无锁定」⇒ <b>客户端跟着退出</b>。
	 *       服务端会在这些情况下自己清掉：左上角「取消落点」、转向、目标死亡、
	 *       距离超过 128 格被拒。以前少了这一步，服务端清掉之后客户端下一刻
	 *       又把落点塞回那只生物身上，玩家看到的就是<b>「锁定取消不掉」</b>。</li>
	 * </ul>
	 */
	private void syncLandingLock(@Nullable WhirlwindLauncherEntity launcher) {
		if (launcher == null) {
			return;
		}
		int lockId = WhirlwindLauncherLandingLock.isLocked(launcher)
				? WhirlwindLauncherLandingLock.entityId(launcher) : -1;
		if (lockId != this.syncedLockId) {
			this.syncedLockId = lockId;
			this.lockSyncGrace = LOCK_SYNC_GRACE_TICKS;
			send(WhirlwindLauncherGuiMessage.Action.LOCK_TARGET, lockId, launcher.blockPosition());
			return;
		}
		if (this.lockSyncGrace > 0) {
			this.lockSyncGrace--;
			return;
		}
		if (lockId >= 0
				&& launcher.getLandingLockEntityId() == WhirlwindLauncherEntity.LANDING_LOCK_NONE) {
			FullFunnyMod.LOGGER.info("[wwl-landing-lock] 服务端已解除锁定，客户端同步退出");
			WhirlwindLauncherLandingLock.clear(launcher);
			// 已经和服务端一致了，不必再补发一条 -1。
			this.syncedLockId = -1;
			this.lastSavedLanding = null;
		}
	}

	/**
	 * 锁定期间每刻把落点挪到锁定生物所在的那一格。
	 *
	 * <p>★ 本轮（玩家要求）：Y 用<b>生物自己的 Y</b>（floor），不再取发射器那一层；
	 * 生物飞到半空 / 走上山坡时，落点的 Y 跟着它同步。
	 *
	 * <p>只在跨方块时发包：生物走路一秒也就跨几次方块，不会刷包。
	 */
	private void tickLandingLock(@Nullable WhirlwindLauncherEntity launcher) {
		// ★ 本单：把锁定状态同步给服务端（差量：只在变化那一刻发包）。
		//   高抛弹道要在发射之后追着目标微调速度，发射器（服务端）必须记住锁的是谁 ——
		//   只靠落点坐标跟着走不够：发射发生在界面之外，落点不会再更新了。
		//   带着旧锁定重新打开界面、解锁、换锁定目标，都走这一处。
		this.syncLandingLock(launcher);
		if (!WhirlwindLauncherLandingLock.isLocked(launcher) || launcher == null) {
			return;
		}
		Minecraft mc = this.minecraft;
		if (mc == null || mc.level == null) {
			return;
		}
		Entity entity = mc.level.getEntity(WhirlwindLauncherLandingLock.entityId(launcher));
		if (entity == null) {
			// 没加载出来（走远了 / 换了维度）：先不动，也别解锁 —— 回来还要接着跟。
			return;
		}
		if (!WhirlwindLauncherLandingLock.matches(launcher, entity)) {
			// id 被别的实体占用了（重进世界之类）：当作锁定作废。
			FullFunnyMod.LOGGER.info("[wwl-landing-lock] 锁定的实体 id 已换人，自动解锁");
			this.clearLandingLock();
			return;
		}
		if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
			// 死了：自动解锁，落点留在最后一格。
			this.clearLandingLock();
			return;
		}
		BlockPos pos = new BlockPos(Mth.floor(living.getX()), Mth.floor(living.getY()),
				Mth.floor(living.getZ()));
		if (pos.equals(this.lastSavedLanding)) {
			return;
		}
		this.lastSavedLanding = pos;
		send(WhirlwindLauncherGuiMessage.Action.SELECT_POINT, -1, pos);
	}

	// ------------------------------------------------------------------
	// 捕获生物的头像
	// ------------------------------------------------------------------

	private void extractCapturedAmmo(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null) {
			return;
		}
		int slotIndex = WhirlwindLauncherMenu.AMMO_SLOT;
		if (slotIndex >= this.menu.slots.size()) {
			return;
		}
		Slot slot = this.menu.slots.get(slotIndex);
		int slotX = this.leftPos + slot.x;
		int slotY = this.topPos + slot.y;
		// ★ 本次调整：玩家头像<b>不再放大 2 倍</b> —— 与生物弹药完全同一套「位置 + 尺寸」
		//   （槽位左上角 + {@link #AVATAR_SIZE}×{@link #AVATAR_SIZE}），画法与
		//   {@link #extractHeadAvatar} 里的玩家分支一致（同一圈描边 + 同一张皮肤脸）。
		//   玩家原话：「发射槽位内头像过大，位置和大小要和正常以生物为弹药一样」。
		// ★ 弹药是玩家 —— 直接按 UUID 画他的皮肤头（玩家没法用 EntityType.create 建模）。
		java.util.UUID playerId = launcher.getCapturedPlayerUuid();
		if (playerId != null) {
			this.extractPlayerHeadAvatar(graphics, playerId, slotX, slotY, AVATAR_SIZE);
			return;
		}
		if (!launcher.hasCapturedEntity()) {
			return;
		}
		Entity preview = this.capturedPreview();
		if (preview instanceof LivingEntity living) {
			// ★ 本单（玩家原话「生物作为弹药时头像过大，能塞满物品槽就行」）：
			//   生物头像改回 16×16、正对槽位 —— 不再放大 2 倍、不再溢出槽外，
			//   3D 头部特写由头像方框裁进方框，正好占满一个物品槽。
			this.extractHeadAvatar(graphics, living, slotX, slotY, AVATAR_SIZE);
		} else if (preview != null) {
			// 26.1.2：SpawnEggItem#byId 返回 Optional<Holder<Item>>（1.21.1 是 @Nullable SpawnEggItem），
			// 所以改成 ifPresent + ItemStack(Holder<Item>)。
			SpawnEggItem.byId(preview.getType()).ifPresent(egg ->
					graphics.item(new ItemStack(egg), slotX, slotY));
		}
	}

	/**
	 * 弹药槽里的玩家头像：与 {@link #extractHeadAvatar} 同一套
	 * 「深色底 + 描边 + 正脸」，只是脸来自在线玩家的皮肤（含帽子层）。
	 */
	private void extractPlayerHeadAvatar(GuiGraphicsExtractor graphics, java.util.UUID playerId, int left, int top,
			int size) {
		PlayerInfo info = this.minecraft != null && this.minecraft.getConnection() != null
				? this.minecraft.getConnection().getPlayerInfo(playerId)
				: null;
		if (info == null) {
			// 玩家不在线（离线存档 / 别的维度）：不画头像，槽位留空 —— 比画一个假头诚实。
			return;
		}
		// 26.1.2：旧 pose translate(0,0,200) → 单独一层（压住槽位里的物品图标）。
		graphics.nextStratum();
		graphics.fill(left - 1, top - 1, left + size + 1, top + size + 1, 0xE0101010);
		graphics.fill(left, top, left + size, top + size, 0xFF2B2B2B);
		PlayerFaceExtractor.extractRenderState(graphics, info.getSkin(), left, top, size);
	}

	private Entity capturedPreview() {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null || !launcher.hasCapturedEntity()) {
			return null;
		}
		CompoundTag tag = launcher.getCapturedEntity();
		if (this.capturedPreview == null || this.capturedPreviewTag == null
				|| !this.capturedPreviewTag.equals(tag)) {
			this.capturedPreviewTag = tag.copy();
			// 26.1.2：EntityType.create(CompoundTag, Level) 没有了 —— 实体数据改成走 ValueInput
			// 抽象，必须先用 TagValueInput 包一层，再带上 EntitySpawnReason（旧的 2 参重载内部
			// 用的就是 LOAD）。这是纯客户端预览实体，解码告警没有意义，用 DISCARDING 报告器。
			this.capturedPreview = this.minecraft != null && this.minecraft.level != null
					? EntityType.create(
							TagValueInput.create(ProblemReporter.DISCARDING,
									this.minecraft.level.registryAccess(), tag),
							this.minecraft.level, EntitySpawnReason.LOAD).orElse(null)
					: null;
		}
		return this.capturedPreview;
	}

	// ------------------------------------------------------------------
	// 按钮 / 点击
	// ------------------------------------------------------------------

	private boolean inMap(double mouseX, double mouseY) {
		return mouseX >= this.leftPos + MAP_X && mouseX < this.leftPos + MAP_X + MAP_W
				&& mouseY >= this.topPos + MAP_Y && mouseY < this.topPos + MAP_Y + MAP_H;
	}

	private int rotateX() {
		return this.leftPos + (this.menu.isUpFacing() ? 2 : 7);
	}

	private boolean inRotate(double mouseX, double mouseY) {
		return mouseX >= this.rotateX() && mouseX < this.rotateX() + ROTATE_W
				&& mouseY >= this.topPos + ROTATE_Y && mouseY < this.topPos + ROTATE_Y + ROTATE_H;
	}

	/**
	 * <b>★ 本轮新增：当前是否处于「有落点 / 有锁定」状态</b>（只有朝上地图会这样）。
	 * 状态下左上按钮从「转向」变成「取消落点」—— 贴图换成屏障图标、
	 * 悬停提示与点击行为一并切换（服务端 {@code rotateFacing()} 统一处理）。
	 */
	private boolean hasLandingSelection() {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		return launcher != null && launcher.hasLandingSelection();
	}

	/**
	 * 26.1.2：{@code mouseClicked(double, double, int)} 换成
	 * {@code mouseClicked(MouseButtonEvent, boolean doubleClick)}；
	 * 原来的 {@code hasShiftDown()} 静态工具也没了，Shift 状态从事件里取
	 * （{@link MouseButtonEvent#hasShiftDown()}）。
	 */
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		double mouseX = event.x();
		double mouseY = event.y();
		int button = event.button();
		if (button == 0 && this.inRotate(mouseX, mouseY)) {
			// 转向音效由服务端 rotateFacing() 统一播放（音量 2、音高 1）；
			// 这里不再叠一层 GUI 的 playClick()，否则会同时听到两个不同音高的点击声。
			// 转向前先记下光标位置：新 GUI 起来时放回去（否则会跳回屏幕中心）。
			this.rememberCursorForNextScreen();
			if (this.menu.isUpFacing() && this.hasLandingSelection()) {
				// ★ 本次修复：这一下是「取消落点」（屏障图标）—— 走独立的 CLEAR_LANDING，
				//   并且**当场清掉客户端那份静态锁定**。以前发的是 ROTATE，服务端清了、
				//   客户端没清，界面重开后第一刻又把 LOCK_TARGET 发回来 ⇒ 取消不掉。
				playClick();
				this.clearLandingLock();
				this.lastSavedLanding = null;
				send(WhirlwindLauncherGuiMessage.Action.CLEAR_LANDING, -1, BlockPos.ZERO);
				return true;
			}
			send(WhirlwindLauncherGuiMessage.Action.ROTATE, -1, BlockPos.ZERO);
			return true;
		}
		// ★ 本单：「左键发射自己」只在 <b>GUI 外面</b>生效（见 WhirlwindLauncherDriverInput）。
		//   界面里左键留给地图选点 / 槽位操作，不再顺手把自己打出去。
		if (button == 1 && this.menu.isMapMode() && this.inMap(mouseX, mouseY)) {
			// ★ 玩家要求：右键地图上的生物 = 把落点锁在它身上（落点实时跟着它走），
			//   再右键它一次解锁。点空白处不清落点，但会解除锁定（右键不改落点，改落点走左键）。
			if (this.hoveredMapEntity != null) {
				playClick();
				this.toggleLandingLock(this.hoveredMapEntity);
			} else if (WhirlwindLauncherLandingLock.isLocked(this.menu.getLauncher())) {
				// ★ 本次修复：锁定之后右键地图空白处也能解除 —— 锁定的生物在走动、或者被
				//   另一个头像盖住时，「再点中它一次」很不顺手，玩家会以为取消不了。
				playClick();
				this.clearLandingLock();
				FullFunnyMod.LOGGER.info("[wwl-landing-lock] 解锁（右键地图空白处）");
			}
			return true;
		}
		if (button == 0 && this.menu.isMapMode() && this.inMap(mouseX, mouseY)) {
			this.handleMapClick(mouseX, mouseY, event.hasShiftDown());
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (this.menu.isMapMode() && this.inMap(mouseX, mouseY) && scrollY != 0.0D) {
			// ★ 本单：缩放是「相对 1× 的倍率」，在 {@link #ZOOM_STEPS} 档位上一格一格走
			//   （向上 = 放大、向下 = 缩小），两端夹在 0.5× ~ 2×。
			int dir = scrollY > 0.0D ? 1 : -1;
			this.zoom = ZOOM_STEPS[Mth.clamp(this.zoomIndex() + dir, 0, ZOOM_STEPS.length - 1)];
			// ★ 本单：改缩放就点亮提示；但**文字已经显示时不再重播淡入**（见 refreshZoomHint）。
			this.refreshZoomHint();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	/** 当前倍率在 {@link #ZOOM_STEPS} 里的下标（找不到时取最接近的一档）。 */
	private int zoomIndex() {
		int best = 0;
		double bestDiff = Double.MAX_VALUE;
		for (int i = 0; i < ZOOM_STEPS.length; i++) {
			double diff = Math.abs(ZOOM_STEPS[i] - this.zoom);
			if (diff < bestDiff) {
				bestDiff = diff;
				best = i;
			}
		}
		return best;
	}

	/**
	 * 倍率的显示文本（{@code 0.5} / {@code 1} / {@code 1.25} / {@code 2}）。
	 *
	 * <p>整数不带小数点、小数最多两位并去掉尾零 —— 提示里写「缩放 ×0.5」「缩放 ×2」
	 * 而不是「×0.500000」「×2.0」。
	 */
	private String formatZoom() {
		double v = Mth.clamp(this.zoom, ZOOM_MIN, ZOOM_MAX);
		if (Math.abs(v - Math.rint(v)) < 1.0E-6D) {
			return Long.toString((long) Math.rint(v));
		}
		String text = String.format(java.util.Locale.ROOT, "%.2f", v);
		while (text.endsWith("0")) {
			text = text.substring(0, text.length() - 1);
		}
		if (text.endsWith(".")) {
			text = text.substring(0, text.length() - 1);
		}
		return text;
	}

	// ------------------------------------------------------------------
	// 缩放提示（地图右上方的上方、右对齐到地图右边缘；淡入 / 停留 / 淡出时长与
	//            「改变时是否重播」全部来自配置 旋风发射器 > GUI > 缩放显示文本）
	// ------------------------------------------------------------------

	/**
	 * 缩放提示被「刷新」：玩家刚改了缩放。
	 *
	 * <p>三档时长来自配置（{@code 旋风发射器 > GUI > 缩放显示文本}），行为由
	 * {@link #zoomHintReplay} 决定：
	 * <ul>
	 *   <li><b>是（默认）</b>：每次都当成一次全新显示 —— 从渐显重新放一遍，
	 *       连续滚轮时文字会跟着一下一下淡入；</li>
	 *   <li><b>否</b>：文字<b>已经在屏幕上</b>时<b>不重播淡入</b>，只把停留时间重新计时
	 *       （旧行为）；已经完全看不见时才从头开始。</li>
	 * </ul>
	 * 三个时长任意一个为 0 时整条提示不显示（见 {@link #zoomHintEnabled()}）。
	 */
	private void refreshZoomHint() {
		if (!this.zoomHintEnabled()) {
			this.zoomHintStart = Long.MIN_VALUE;
			this.zoomHintHoldStart = Long.MIN_VALUE;
			return;
		}
		long now = Util.getMillis();
		if (this.zoomHintReplay || this.zoomHintAlpha() <= 0.0F) {
			// 重播模式：每改一次都重新淡入。非重播模式：只有已经看不见时才从头放。
			this.zoomHintStart = now;
		}
		// 无论新旧，都把「停留」的截止时间从这一刻重新数。
		this.zoomHintHoldStart = now;
	}

	/** 从配置读一次时间轴（{@link #init()} 调用；秒 → 毫秒）。 */
	private void loadZoomHintConfig() {
		this.zoomHintFadeInMs = secondsToMillis(FullFunnyConfig.zoomHintFadeInSeconds());
		this.zoomHintHoldMs = secondsToMillis(FullFunnyConfig.zoomHintHoldSeconds());
		this.zoomHintFadeOutMs = secondsToMillis(FullFunnyConfig.zoomHintFadeOutSeconds());
		this.zoomHintReplay = FullFunnyConfig.zoomHintReplayOnChange();
	}

	private static long secondsToMillis(double seconds) {
		return Math.max(0L, Math.round(seconds * 1000.0D));
	}

	/** 三个时长任意一个为 0 ⇒ 不显示（配置项说明：「为 0 时将不显示」）。 */
	private boolean zoomHintEnabled() {
		return this.zoomHintFadeInMs > 0L && this.zoomHintHoldMs > 0L && this.zoomHintFadeOutMs > 0L;
	}

	/** 缩放提示此刻的不透明度（0 = 不画）。 */
	private float zoomHintAlpha() {
		if (!this.zoomHintEnabled() || this.zoomHintStart == Long.MIN_VALUE) {
			return 0.0F;
		}
		long now = Util.getMillis();
		long elapsed = now - this.zoomHintStart;
		if (elapsed < 0L) {
			return 0.0F;
		}
		// 淡入：0 → 1（时长由配置决定）。★ 非重播模式下刷新不会回到这里
		//   （refreshZoomHint 只在看不见时才重置 zoomHintStart）。
		if (elapsed < this.zoomHintFadeInMs) {
			return (float) elapsed / (float) this.zoomHintFadeInMs;
		}
		// 停留截止 = 最后一次刷新 + 停留时长（没刷新过就按淡入结束那一刻算）。
		long holdFrom = Math.max(this.zoomHintStart + this.zoomHintFadeInMs, this.zoomHintHoldStart);
		long holdEnd = holdFrom + this.zoomHintHoldMs;
		if (now < holdEnd) {
			return 1.0F;
		}
		// 淡出：1 → 0（时长由配置决定）
		long fadeElapsed = now - holdEnd;
		if (fadeElapsed >= this.zoomHintFadeOutMs) {
			return 0.0F;
		}
		return 1.0F - (float) fadeElapsed / (float) this.zoomHintFadeOutMs;
	}

	/**
	 * 画缩放提示：<b>GUI 右上角的上方</b>，右边缘对齐<b>地图矩形的右边缘</b>。
	 *
	 * <p>★ 本次：原来对齐的是 GUI 贴图右边缘（{@code leftPos + imageWidth}），
	 * 而地图面板贴图右侧还有一段空白边，文字就被顶到了面板外面（玩家截图可见）。
	 * 现在改成对齐 {@code leftPos + MAP_X + MAP_W}（地图透明区右边缘），
	 * 整体<b>左移约 32 像素</b>，正好停在面板上边框的上方。
	 *
	 * <p>只在有透明度（即刚改过缩放）时画，颜色是白色 + 当前 alpha ——
	 * {@link GuiGraphicsExtractor#text} 直接用 {@code 0xAARRGGBB} 里的 alpha，
	 * 所以淡入淡出是文字本身在变透明，不需要额外开混合。
	 */
	private void extractZoomHint(GuiGraphicsExtractor graphics) {
		if (!this.menu.isMapMode()) {
			return;
		}
		float alpha = this.zoomHintAlpha();
		if (alpha <= 0.004F) {
			return;
		}
		String text = Component.translatable(ZOOM_HINT_KEY, this.formatZoom()).getString();
		int x = this.leftPos + MAP_X + MAP_W - this.font.width(text);
		// 「右角的上方」= GUI 顶边上面一行；窗口太矮放不下时退回 GUI 里面贴顶。
		int y = this.topPos - this.font.lineHeight - 3;
		if (y < 0) {
			y = this.topPos + 3;
		}
		x = Math.max(0, x);
		int a = Mth.clamp((int) (alpha * 255.0F), 0, 255);
		// 这里的 0xFFFFFF 只是 RGB 部分，整体 (a << 24) | RGB 已带 alpha（淡入淡出用）
		graphics.text(this.font, text, x, y, (a << 24) | 0xFFFFFF, false); // alpha-ok
	}

	private void handleMapClick(double mouseX, double mouseY, boolean shiftDown) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher == null || this.minecraft == null || this.minecraft.level == null) {
			return;
		}
		if (this.hoveredMapEntity != null) {
			LivingEntity entity = this.hoveredMapEntity;
			boolean capturable = this.canCapture(entity);
			// 诊断：每点一次打一行，能直接看出「圈里为什么没反应」是哪一项不满足。
			double dx = entity.getX() - launcher.getX();
			double dz = entity.getZ() - launcher.getZ();
			FullFunnyMod.LOGGER.info(
					"[wwl-capture] click {} id={} dxz2={} inRange={} ammoEmpty={} captured={} => {}",
					EntityType.getKey(entity.getType()), entity.getId(),
					String.format("%.2f", dx * dx + dz * dz),
					this.withinCaptureRange(entity), this.ammoEmptyForCapture(entity),
					launcher.hasCapturedEntity(), capturable ? "CAPTURE" : "SELECT_POINT");
			if (capturable) {
				send(WhirlwindLauncherGuiMessage.Action.CAPTURE_ENTITY, entity.getId(), BlockPos.ZERO);
				return;
			}
			// ★ 本次修复：落点 Y 取「这一列最高的<b>可站立地表</b>」（忽略树叶），
			//   点地面不会再落到树冠 / 屋顶上；按住 Shift 点可以继续往下选更低的一层。
			int targetX = Mth.floor(entity.getX());
			int targetZ = Mth.floor(entity.getZ());
			int landingY = this.pickLandingY(targetX, targetZ, entity.getX(), entity.getZ(), shiftDown);
			// 手动选点 = 不再跟着之前锁定的生物走。
			this.clearLandingLock();
			send(WhirlwindLauncherGuiMessage.Action.SELECT_POINT, -1,
					new BlockPos(targetX, landingY, targetZ));
			return;
		}
		double cell = this.cellPx();
		double worldX = this.mapCenterX + (mouseX - (this.leftPos + MAP_X + MAP_W * 0.5D)) / cell;
		double worldZ = this.mapCenterZ + (mouseY - (this.topPos + MAP_Y + MAP_H * 0.5D)) / cell;
		int bx = Mth.floor(worldX);
		int bz = Mth.floor(worldZ);
		// 左键点空地：Y 取这一列最高的可站立地表；Shift + 左键 = 继续往下找更低的一层。
		int by = this.pickLandingY(bx, bz, worldX, worldZ, shiftDown);
		// 手动选点 = 不再跟着之前锁定的生物走。
		this.clearLandingLock();
		send(WhirlwindLauncherGuiMessage.Action.SELECT_POINT, -1, new BlockPos(bx, by, bz));
	}

	private void send(WhirlwindLauncherGuiMessage.Action action, int entityId, BlockPos pos) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (launcher != null) {
			// 26.1.2：客户端发包入口 → net.neoforged.neoforge.client.network.ClientPacketDistributor。
			ClientPacketDistributor.sendToServer(
					new WhirlwindLauncherGuiMessage(launcher.getId(), action, entityId, pos));
		}
	}

	private void playClick() {
		if (this.minecraft != null) {
			this.minecraft.getSoundManager().play(
					net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
							net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.0F, 2.0F));
		}
	}

	// ------------------------------------------------------------------
	// 键盘：地图平移 / 居中
	// ------------------------------------------------------------------

	/**
	 * 26.1.2：{@code keyPressed(int keyCode, int scanCode, int modifiers)} 换成
	 * {@code keyPressed(KeyEvent)}；{@link KeyMapping#matches} 也换成了按事件重载。
	 */
	@Override
	public boolean keyPressed(KeyEvent event) {
		// 平移键先走：借原版「前进 / 左移 / 后退 / 右移」，
		// 玩家在「选项 → 控制」里改过原版移动键，地图平移也跟着变（玩家要求）。
		if (this.handleMoveKey(event, true)) {
			return true;
		}
		if (FullFunnyKeyMappings.MAP_FOCUS_LANDING.matches(event)) {
			// O：地图居中到落点；一次都还没选过落点时退回「回到发射器」，别让按键像坏了一样。
			WhirlwindLauncherEntity launcher = this.menu.getLauncher();
			BlockPos landing = launcher != null ? launcher.getLandingPos().orElse(null) : null;
			if (landing != null) {
				this.focusOn(landing);
			} else if (launcher != null) {
				this.focusOn(launcher.blockPosition());
			}
			return true;
		}
		if (FullFunnyKeyMappings.MAP_FOCUS_LAUNCHER.matches(event)) {
			// P：地图居中到发射器所在的那一格。
			WhirlwindLauncherEntity launcher = this.menu.getLauncher();
			if (launcher != null) {
				this.focusOn(launcher.blockPosition());
			}
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean keyReleased(KeyEvent event) {
		// 平移键：和 keyPressed 里同一套（借原版键位）。
		if (this.handleMoveKey(event, false)) {
			return true;
		}
		return super.keyReleased(event);
	}

	/**
	 * 地图平移键：直接借原版「前进 / 左移 / 后退 / 右移」这四个键位。
	 *
	 * <p>★ 玩家要求「这些键位要能在控制里改」：用原版键位就自动满足 ——
	 * 玩家在「选项 → 控制」里改完原版移动键，地图平移立刻跟着变，不必再注册第二套。
	 *
	 * @return 这个键是不是平移键（是的话调用方就不再往父类派发了）
	 */
	private boolean handleMoveKey(KeyEvent event, boolean down) {
		Minecraft mc = this.minecraft;
		if (mc == null) {
			return false;
		}
		if (mc.options.keyUp.matches(event)) {
			this.keyW = down;
			return true;
		}
		if (mc.options.keyLeft.matches(event)) {
			this.keyA = down;
			return true;
		}
		if (mc.options.keyDown.matches(event)) {
			this.keyS = down;
			return true;
		}
		if (mc.options.keyRight.matches(event)) {
			this.keyD = down;
			return true;
		}
		return false;
	}

	// ------------------------------------------------------------------
	// 提示框
	// ------------------------------------------------------------------

	/** 生物信息卡的布局常量（像素）。 */
	private static final int CARD_PAD = 4;
	private static final int CARD_LINE = 10;
	private static final int CARD_ICON = 9;
	private static final int CARD_ICON_STEP = 8;
	private static final int CARD_ITEM = 16;
	private static final int CARD_ITEM_STEP = 18;

	/** 26.1.2：{@code renderTooltip} 改名为 {@code extractTooltip}。 */
	@Override
	protected void extractTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (this.inRotate(mouseX, mouseY)) {
			// ★ 本轮新增：有落点 / 锁定时左上按钮是「屏障 = 取消落点」（玩家要求的悬停文本）。
			String key = this.menu.isUpFacing() && this.hasLandingSelection()
					? "gui.full_funny.whirlwind_launcher.cancel_landing"
					: "gui.full_funny.whirlwind_launcher.rotate";
			// 26.1.2：GuiGraphics#renderTooltip(...) → GuiGraphicsExtractor#setTooltipForNextFrame(...)
			// （都是「本帧稍后在最上层统一画」，参数含义相同）。
			graphics.setTooltipForNextFrame(this.font, Component.translatable(key), mouseX, mouseY);
			return;
		}
		// ★ 本次调整：先判弹药槽，再判地图悬停。
		//   弹药槽画在地图区域上方；如果先走地图分支，槽位里的生物头像会被地图上
		//   同一位置的生物信息盖掉，看起来就是「悬停弹药槽没有信息」。
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		if (this.isAmmoSlotHovered(mouseX, mouseY)) {
			if (!this.ammoSlotEmpty()) {
				// 弹药槽有物品：只显示物品自己的提示，不显示任何「左键作为弹药」文本。
				super.extractTooltip(graphics, mouseX, mouseY);
				return;
			}
			if (launcher != null && launcher.hasCapturedPlayer()) {
				// ★ 本单：玩家弹药的提示 —— 只显示名字（没有可渲染的实体模型）。
				java.util.UUID playerId = launcher.getCapturedPlayerUuid();
				PlayerInfo info = playerId != null && this.minecraft.getConnection() != null
						? this.minecraft.getConnection().getPlayerInfo(playerId) : null;
				if (info != null) {
					// 26.1.2：GameProfile#getName() → 记录式访问器 name()。
					graphics.setTooltipForNextFrame(this.font,
							net.minecraft.network.chat.Component.literal(info.getProfile().name()),
							mouseX, mouseY);
				}
				return;
			}
			if (launcher != null && launcher.hasCapturedEntity()) {
				Entity preview = this.capturedPreview();
				if (preview instanceof LivingEntity living) {
					// 捕获生物只显示信息，不显示「左键取其为弹药」；它已经在弹药槽里了。
					this.extractEntityInfo(graphics, living, false, mouseX, mouseY);
					return;
				}
				// 客户端无法为这只生物建模时不退回地图卡片，避免把地图生物误当成槽里的生物。
				return;
			}
		}
		if (this.menu.isMapMode() && this.hoveredMapEntity != null && this.inMap(mouseX, mouseY)) {
			LivingEntity hovered = this.hoveredMapEntity;
			this.extractEntityInfo(graphics, hovered, this.canCapture(hovered), mouseX, mouseY);
			return;
		}
		super.extractTooltip(graphics, mouseX, mouseY);
	}

	/** 鼠标是否正压在弹药槽上。 */
	private boolean isAmmoSlotHovered(int mouseX, int mouseY) {
		if (WhirlwindLauncherMenu.AMMO_SLOT >= this.menu.slots.size()) {
			return false;
		}
		Slot slot = this.menu.slots.get(WhirlwindLauncherMenu.AMMO_SLOT);
		return this.isHovering(slot.x, slot.y, 16, 16, mouseX, mouseY);
	}

	/**
	 * 弹药槽此刻是不是空的。
	 *
	 * <p>直接读 GUI 槽里的 {@link ItemStack}，而不读实体容器：信息卡是否显示「左键取其为弹药」
	 * 必须和玩家眼前看到的槽位一致。槽里有物品时这里一定是 {@code false}，
	 * 不会因为容器同步时序而短暂放出收取提示。
	 */
	private boolean ammoSlotEmpty() {
		if (WhirlwindLauncherMenu.AMMO_SLOT >= this.menu.slots.size()) {
			return true;
		}
		return this.menu.slots.get(WhirlwindLauncherMenu.AMMO_SLOT).getItem().isEmpty();
	}

	private boolean ammoEmptyForCapture(LivingEntity entity) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		// ★ 本单：玩家只能「把自己」交进来（点自己 = 我当这颗弹药）；
		//   地图上点到别的玩家仍然只当「选落点」，不会把别人收走。
		boolean self = this.minecraft != null && entity == this.minecraft.player;
		return launcher != null
				&& (!(entity instanceof net.minecraft.world.entity.player.Player) || self)
				&& this.ammoSlotEmpty()
				&& !launcher.hasCapturedEntity()
				&& !launcher.hasCapturedPlayer();
	}

	/**
	 * 和服务端 {@code WhirlwindLauncherEntity#captureEntity} 完全同一套判定：
	 * 水平半径圆（{@link WhirlwindLauncherEntity#CAPTURE_RADIUS}）+ <b>竖直同半径</b>
	 * （{@link WhirlwindLauncherEntity#isWithinCaptureHeight}），直接复用
	 * {@link WhirlwindLauncherEntity#isCapturableAsAmmo}。
	 *
	 * <p>★ 本轮修复「过高时还是会显示作为弹药的文本」：地图是俯视图，正上方很高的生物
	 * 投影下来和脚下的生物重合 —— 旧实现只判水平圈，于是信息卡照样写「左键取其为弹药」，
	 * 点下去却收不进来。现在竖直方向也按<b>同一个 5 格半径</b>卡（上下各 5 格），
	 * 够不到的生物不会再冒出这句提示（左键退化成「选落点」，和原版行为一致）。
	 */
	private boolean withinCaptureRange(LivingEntity entity) {
		WhirlwindLauncherEntity launcher = this.menu.getLauncher();
		return launcher != null && WhirlwindLauncherEntity.isCapturableAsAmmo(launcher, entity);
	}

	/** 这只生物此刻能不能收成弹药：弹药槽空 + 不是玩家 + 在半径圆内。 */
	private boolean canCapture(LivingEntity entity) {
		return this.ammoEmptyForCapture(entity) && this.withinCaptureRange(entity);
	}

	/**
	 * 生物信息卡（玩家要求「记录方式和 Jade 一样」）：
	 * <ul>
	 *   <li>血量、护甲改成原版 HUD 图标（心形 / 护甲）；</li>
	 *   <li>主手 / 副手 / 护甲改成物品图标（和旋风发射器 GUI 里的包含物一样）；</li>
	 *   <li>没有对应属性的行整行不画（护甲 0、空手、没有状态效果）。</li>
	 * </ul>
	 */
	private void extractEntityInfo(GuiGraphicsExtractor graphics, LivingEntity entity, boolean canCapture,
			int mouseX, int mouseY) {
		int line = CARD_LINE;

		// ---------- 内容 ----------
		Component name = entity.getName().copy().withStyle(ChatFormatting.WHITE);
		Component baby = entity.isBaby()
				? Component.translatable("gui.full_funny.whirlwind_launcher.entity.adult.no")
						.withStyle(ChatFormatting.GRAY)
				: null;
		float maxHealth = Math.max(1.0F, entity.getMaxHealth());
		// ★ 玩家要求：血量不能「图标 + 数字」重复显示。规则：
		//   最大生命 ≤ 20（≤10 颗心）→ 只画原版心形图标（满 / 半 / 空容器都画，随状态换贴图）；
		//   最大生命 > 20（>10 颗心）→ 只画一颗心 + 「当前/最大」文字。
		boolean manyHearts = maxHealth > 20.0F;
		int hearts = Mth.clamp(Mth.ceil(maxHealth / 2.0F), 1, 10);
		String healthText = formatHealth(entity.getHealth()) + " / " + formatHealth(maxHealth);
		int healthRowW = manyHearts
				? CARD_ICON + 4 + this.font.width(healthText)
				: (hearts - 1) * CARD_ICON_STEP + CARD_ICON;
		int armorPoints = Math.max(0, entity.getArmorValue());
		int armorIcons = Mth.clamp(Mth.ceil(armorPoints / 2.0F), 0, 10);
		String armorText = Integer.toString(armorPoints);

		List<ItemStack> equipment = new ArrayList<>();
		if (!entity.getMainHandItem().isEmpty()) {
			equipment.add(entity.getMainHandItem());
		}
		if (!entity.getOffhandItem().isEmpty()) {
			equipment.add(entity.getOffhandItem());
		}
		List<ItemStack> armorStacks = new ArrayList<>();
		// 26.1.2：LivingEntity#getArmorSlots() 没了。原方法返回的是「脚 → 头」四个
		// 人形护甲槽（不含动物护甲 BODY），所以这里按 EquipmentSlotGroup.ARMOR 遍历、
		// 再筛 Type.HUMANOID_ARMOR，顺序与取值和 1.21.1 完全一致。
		for (EquipmentSlot slot : EquipmentSlotGroup.ARMOR) {
			if (slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR) {
				continue;
			}
			ItemStack stack = entity.getItemBySlot(slot);
			if (!stack.isEmpty()) {
				armorStacks.add(stack);
			}
		}
		// getArmorSlots() 是「脚 → 头」的顺序，倒过来显示（头在前）更符合直觉。
		for (int i = armorStacks.size() - 1; i >= 0; i--) {
			equipment.add(armorStacks.get(i));
		}

		BlockPos pos = entity.blockPosition();
		Component posText = Component.translatable("gui.full_funny.whirlwind_launcher.entity.pos",
				pos.getX(), pos.getY(), pos.getZ());
		boolean hasEffects = !entity.getActiveEffects().isEmpty();
		Component effectsText = Component.translatable("gui.full_funny.whirlwind_launcher.entity.effects",
				effects(entity));

		// ---------- 尺寸 ----------
		int armorW = armorIcons > 0 ? (armorIcons - 1) * CARD_ICON_STEP + CARD_ICON : 0;
		int equipmentW = equipment.isEmpty() ? 0 : (equipment.size() - 1) * CARD_ITEM_STEP + CARD_ITEM;
		int nameW = this.font.width(name);
		if (baby != null) {
			nameW += 4 + this.font.width(baby);
		}
		// ★ 之前漏算了「收取提示」这一行的宽度，提示框比文字窄、字直接溢出到框外（玩家反馈）。
		//   现在把所有会画出来的行都量一遍，框宽跟着最宽的那行走。
		Component captureHint = canCapture && this.ammoSlotEmpty()
				? Component.translatable("gui.full_funny.whirlwind_launcher.capture_hint")
				: null;
		// 玩家要求：超出半径的实体不显示「超出 5 格范围」那一行（点击照样是选落点）。
		int width = Math.max(nameW, healthRowW);
		if (armorIcons > 0) {
			width = Math.max(width, armorW + 4 + this.font.width(armorText));
		}
		width = Math.max(width, equipmentW);
		width = Math.max(width, this.font.width(posText));
		if (hasEffects) {
			width = Math.max(width, this.font.width(effectsText));
		}
		if (captureHint != null) {
			width = Math.max(width, this.font.width(captureHint));
		}
		int height = line * 2;
		if (armorIcons > 0) {
			height += line;
		}
		if (!equipment.isEmpty()) {
			height += CARD_ITEM + 1;
		}
		height += line;
		if (hasEffects) {
			height += line;
		}
		if (captureHint != null) {
			height += line;
		}

		// ---------- 位置 / 背景 ----------
		int x = Mth.clamp(mouseX + 12, 0, Math.max(0, this.width - width - 6));
		int y = Mth.clamp(mouseY - 12, 0, Math.max(0, this.height - height - 6));
		// ★ 关键：旧实现靠 GUI 的 z「越大越靠前」把整张卡抬到 z=400（原版提示框背景也是 400），
		//   而 drawString / blitSprite 默认 z=0 —— 不抬的话文字图标会全部躲在背景后面，
		//   只剩一个空黑框（玩家反馈的「信息渲染失败」就是这个）。
		//   26.1.2：z 没了，等价物是「单独开一层 stratum」：本方法由 extractTooltip 调用，
		//   此时其它内容都已提交完，开新层保证整张卡（背景 + 文字 + 物品）压在最上面。
		graphics.nextStratum();
		// 26.1.2：TooltipRenderUtil#renderTooltipBackground(graphics, x, y, w, h, backgroundColor)
		// → extractTooltipBackground(graphics, x, y, w, h, style)，第 6 个参数从「颜色（0 = 默认）」
		// 变成「样式 id（null = 默认）」，传 null 与原来的 0 完全等价。
		TooltipRenderUtil.extractTooltipBackground(graphics, x, y, width, height, null);

		// ---------- 逐行 ----------
		int cursor = y;
		graphics.text(this.font, name, x, cursor, CARD_TEXT, false);
		if (baby != null) {
			graphics.text(this.font, baby, x + this.font.width(name) + 4, cursor, CARD_TEXT_DIM, false);
		}
		cursor += line;
		// 血量：≤10 颗心只画图标；>10 颗心是一颗心 + 「当前/最大」文字（不重复）
		if (manyHearts) {
			this.drawHeartIcon(graphics, entity, x, cursor);
			graphics.text(this.font, healthText, x + CARD_ICON + 4, cursor + 1, CARD_TEXT, false);
		} else {
			this.drawHearts(graphics, entity, x, cursor, hearts);
		}
		cursor += line;
		// 护甲：护甲图标 + 数值（没有护甲就不画这行）
		if (armorIcons > 0) {
			this.drawArmorIcons(graphics, x, cursor, armorPoints, armorIcons);
			graphics.text(this.font, armorText, x + armorW + 4, cursor + 1, CARD_TEXT, false);
			cursor += line;
		}
		// 装备：物品图标（主手 / 副手 / 头盔 / 胸甲 / 护腿 / 靴子）
		if (!equipment.isEmpty()) {
			for (int i = 0; i < equipment.size(); i++) {
				int ix = x + i * CARD_ITEM_STEP;
				// 26.1.2：renderItem → item，renderItemDecorations → itemDecorations。
				graphics.item(equipment.get(i), ix, cursor);
				graphics.itemDecorations(this.font, equipment.get(i), ix, cursor);
			}
			cursor += CARD_ITEM + 1;
		}
		// 坐标
		graphics.text(this.font, posText, x, cursor, CARD_TEXT, false);
		cursor += line;
		// 状态效果
		if (hasEffects) {
			graphics.text(this.font, effectsText, x, cursor, CARD_TEXT, false);
			cursor += line;
		}
		// 收取提示（「超出 5 格范围」那一行按玩家要求不再显示）
		if (captureHint != null) {
			graphics.text(this.font, captureHint, x, cursor, CARD_TEXT_DIM, false);
		}
	}

	/**
	 * 血量心形：整颗 / 半颗 / 空容器，和原版 HUD 一致。
	 *
	 * <p>贴图跟着状态走（玩家要求「任何情况下图标都随状态变化」）：中毒 → poisoned、
	 * 凋零 → withered、冻住 → frozen、极限模式 → {@code *_hardcore} 那一套，
	 * 和原版 {@code Gui.HeartType} 用的是同一批 sprite。
	 *
	 * <p>26.1.2：{@code blitSprite(sprite, …)} → {@code blitSprite(RenderPipeline, sprite, …)}，
	 * 管线取 {@link RenderPipelines#GUI_TEXTURED}（与原版 HUD 画心形的写法一致）。
	 */
	private void drawHearts(GuiGraphicsExtractor graphics, LivingEntity entity, int x, int y, int hearts) {
		float health = entity.getHealth();
		String prefix = heartPrefix(entity);
		boolean hardcore = entity.level().getLevelData().isHardcore();
		Identifier container = hardcore ? HEART_CONTAINER_HARDCORE : HEART_CONTAINER;
		for (int i = 0; i < hearts; i++) {
			int ix = x + i * CARD_ICON_STEP;
			float hp = health - i * 2.0F;
			graphics.blitSprite(RenderPipelines.GUI_TEXTURED, container, ix, y, CARD_ICON, CARD_ICON);
			if (hp >= 2.0F) {
				graphics.blitSprite(RenderPipelines.GUI_TEXTURED, heart(prefix, hardcore, false), ix, y,
						CARD_ICON, CARD_ICON);
			} else if (hp > 0.0F) {
				graphics.blitSprite(RenderPipelines.GUI_TEXTURED, heart(prefix, hardcore, true), ix, y,
						CARD_ICON, CARD_ICON);
			}
		}
	}

	/** 一整颗心（血量超过 10 颗心时用，右边跟「当前/最大」文字）。 */
	private void drawHeartIcon(GuiGraphicsExtractor graphics, LivingEntity entity, int x, int y) {
		boolean hardcore = entity.level().getLevelData().isHardcore();
		graphics.blitSprite(RenderPipelines.GUI_TEXTURED, heart(heartPrefix(entity), hardcore, false), x, y,
				CARD_ICON, CARD_ICON);
	}

	/** 和原版 {@code Gui.HeartType#forPlayer} 一致的选型：中毒 &gt; 凋零 &gt; 冰冻 &gt; 普通。 */
	private static String heartPrefix(LivingEntity entity) {
		if (entity.hasEffect(MobEffects.POISON)) {
			return "poisoned_";
		}
		if (entity.hasEffect(MobEffects.WITHER)) {
			return "withered_";
		}
		if (entity.isFullyFrozen()) {
			return "frozen_";
		}
		return "";
	}

	private static Identifier heart(String prefix, boolean hardcore, boolean half) {
		return Identifier.withDefaultNamespace("hud/heart/" + prefix + (hardcore ? "hardcore_" : "")
				+ (half ? "half" : "full"));
	}

	/** 护甲图标：整格 / 半格 / 空格。 */
	private void drawArmorIcons(GuiGraphicsExtractor graphics, int x, int y, int armorPoints, int icons) {
		for (int i = 0; i < icons; i++) {
			int value = armorPoints - i * 2;
			Identifier sprite = value >= 2 ? ARMOR_FULL : (value > 0 ? ARMOR_HALF : ARMOR_EMPTY);
			graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, x + i * CARD_ICON_STEP, y, CARD_ICON, CARD_ICON);
		}
	}

	/** 血量数字：整数就不带小数点（「4 / 4」比「4.0 / 4.0」干净），有小数才保留一位。 */
	private static String formatHealth(float value) {
		return value == Mth.floor(value) ? Integer.toString((int) value) : String.format("%.1f", value);
	}

	private static Component effects(LivingEntity entity) {
		if (entity.getActiveEffects().isEmpty()) {
			return Component.translatable("gui.full_funny.whirlwind_launcher.entity.none");
		}
		Component joined = Component.empty();
		boolean first = true;
		for (MobEffectInstance effect : entity.getActiveEffects()) {
			if (!first) {
				joined = joined.copy().append(Component.literal(", "));
			}
			first = false;
			joined = joined.copy().append(effect.getEffect().value().getDisplayName().copy()
					.append(Component.literal(" " + (effect.getAmplifier() + 1))));
		}
		return joined;
	}

	// ------------------------------------------------------------------
	// 小工具
	// ------------------------------------------------------------------
}
