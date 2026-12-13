package full_funny.client;

import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;

import full_funny.FullFunnyMod;

/**
 * 本模组的<b>全部键位</b>（控制菜单里单开一栏：「妙趣横生」）。
 *
 * <p>★ 玩家要求：这些键位要能在「选项 → 控制」里改。所以它们都是原版 {@link KeyMapping}
 * （注册在 mod 总线上、有自己的分类），界面里用 {@link KeyMapping#matches} 判断，
 * 而不是写死 {@code GLFW_KEY_O} 这类常量。
 *
 * <p>地图平移（W/A/S/D）<b>不</b>在这里注册：它们直接借用原版「前进 / 左移 /
 * 后退 / 右移」这几个键位，所以玩家改完原版移动键，地图平移跟着变。
 *
 * <p>★ 本单：相机自由视角的键位（相机缩放 / 位置模式 / 呼出光标 / 确定位置）
 * 已随自由视角功能整体删除。
 *
 * <p>⚠️ 只在物理客户端加载（{@code value = Dist.CLIENT}）：{@link KeyMapping} 是客户端类。
 *
 * <h2>26.1.2 迁移：分类从字符串变成 {@code KeyMapping.Category}</h2>
 * <p>1.21.1 里分类只是传给 {@code KeyMapping} 构造器的翻译键字符串；26.1.2 里
 * {@code KeyMapping.Category} 变成一个 record（带 {@link Identifier}），
 * 并且要在 {@link RegisterKeyMappingsEvent} 里用 {@code registerCategory(...)} <b>显式注册</b>
 * （NeoForge 把 {@code Category.register} 标成了 {@code @Deprecated}，推荐走事件注册）。
 * 分类的显示名由 {@code Category#label()} 用
 * {@code id.toLanguageKey("key.category")} 现算，所以 lang 里的键变成
 * {@code key.category.full_funny.full_funny}（见下面 {@link #CATEGORY_ID}）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class FullFunnyKeyMappings {

	/**
	 * 控制菜单里的分类 id。
	 *
	 * <p>26.1.2 起分类名是从这个 id 现算的：{@code "full_funny:full_funny"} ⇒
	 * 翻译键 {@code key.category.full_funny.full_funny}（1.21.1 用的是固定的
	 * {@code key.categories.full_funny}，lang 里两个键都留着即可）。
	 */
	public static final Identifier CATEGORY_ID = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "full_funny");

	/** 控制菜单里的分类（原版会把它当翻译键，见 {@link #CATEGORY_ID}）。 */
	public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(CATEGORY_ID);

	/** O：回到落点（地图视野居中到落点）。 */
	public static final KeyMapping MAP_FOCUS_LANDING =
			new KeyMapping("key.full_funny.map_focus.landing", GLFW.GLFW_KEY_O, CATEGORY);

	/** P：回到旋风发射器（地图视野居中到发射器本体）。 */
	public static final KeyMapping MAP_FOCUS_LAUNCHER =
			new KeyMapping("key.full_funny.map_focus.launcher", GLFW.GLFW_KEY_P, CATEGORY);

	/**
	 * C（<b>按住</b>）：主视角放大（{@link FullFunnyZoom}，滚轮改倍率）。
	 *
	 * <p>只在没开任何界面时生效，所以不会和 GUI 里的操作抢键。
	 */
	public static final KeyMapping IN_GAME_ZOOM =
			new KeyMapping("key.full_funny.zoom", GLFW.GLFW_KEY_C, CATEGORY);

	/**
	 * G：<b>手持超新星巨锤</b>时打开「分组设置」界面。
	 *
	 * <p>★ 玩家要求：分组界面原来靠<b>右击空气 / 方块</b>打开，现在改成按 G。
	 * 右击不再弹界面；给生物标组统一走 {@link #MARK_CREATURE}（默认就是鼠标右键，
	 * 需配合潜行键），所以右键不会再莫名其妙弹界面，也不会因为
	 * 误点方块而打断操作。
	 *
	 * <p>判定在 {@code SupernovaWarhammerGroupKey} 里：只在没开任何界面、
	 * 并且主手或副手持着巨锤时才发包请求。
	 */
	public static final KeyMapping OPEN_GROUPS =
			new KeyMapping("key.full_funny.supernova_groups", GLFW.GLFW_KEY_G, CATEGORY);

	/**
	 * 给<b>准星指着的生物</b>切换标组。<b>必须同时按住潜行键</b>才生效。
	 *
	 * <p>★ 玩家要求：标组 = 「<b>潜行键 + 这个键位</b>」，且<b>只有这一条路</b>：
	 * 默认值就是<b>鼠标右键</b>（所以默认手感 = 潜行 + 右击生物）；
	 * 在「选项 → 控制 → 妙趣横生」里改键后（比如绑到 V），右键就<b>不再</b>标组，
	 * 变成「潜行 + 按新键」—— 不存在「改了键位之后新旧两个键都行」。
	 *
	 * <p>只在<b>手持巨锤</b>、没开界面、准星确实指着生物（原版准星拾取，
	 * 会被方块挡住）时生效，见 {@code SupernovaWarhammerMarkKey}。
	 * 绑定值和原版「使用物品」相同时（默认就是），客户端会顺手拦掉这次原版交互，
	 * 免得潜行右击村民既标组又开交易。
	 */
	public static final KeyMapping MARK_CREATURE =
			new KeyMapping("key.full_funny.supernova_mark", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, CATEGORY);

	/**
	 * `（反引号，<b>按住</b>）：配合<b>右键</b>切换跟随物（忠诚飞盘 / 忠诚三叉戟）的索敌方式。
	 *
	 * <p>★ 玩家要求：手持忠诚飞盘或忠诚三叉戟时按 {@code `} + 右键，在
	 * 「我观看 / 我右键 / 对我索敌」之间循环切换（改的就是配置里的「主动索敌方式」），
	 * 屏幕底部（动作栏）提示当前是哪一种。判定见 {@code DiscSeekModeGestureClient}。
	 *
	 * <p>用「按住某个键 + 右键」而不是单按某个键：单按一个键很容易和移动 / 快捷栏撞车，
	 * 而右键本来就是飞盘的手势键（潜行右键点名、Ctrl+Shift 右键切换跟随形态），
	 * 再加一个修饰键既不会误触，也不用记住新的独立按键。
	 */
	public static final KeyMapping CYCLE_SEEK_MODE =
			new KeyMapping("key.full_funny.seek_mode_cycle", GLFW.GLFW_KEY_GRAVE_ACCENT, CATEGORY);

	/**
	 * <b>本模组注册过的全部键位</b>（注册顺序；游戏里按分类分组显示）。
	 *
	 * <p>新增键位时只要加进这个 List，注册就会自动跟上；朝上 GUI 下方那行 Tips
	 * 用的是 lang 里的固定文本 + 这里的键位名（{@code getTranslatedKeyMessage()}），
	 * 所以改键后提示里的按键字母也会自动变。
	 */
	public static final List<KeyMapping> ALL = List.of(MAP_FOCUS_LANDING, MAP_FOCUS_LAUNCHER, IN_GAME_ZOOM,
			OPEN_GROUPS, MARK_CREATURE, CYCLE_SEEK_MODE);

	private FullFunnyKeyMappings() {
	}

	@SubscribeEvent
	public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
		// 26.1.2：分类要在 mod 总线上显式注册（顺序决定「选项 → 控制」里的排列）。
		event.registerCategory(CATEGORY);
		for (KeyMapping key : ALL) {
			event.register(key);
		}
	}
}
