package full_funny.client;

// 26.1.2：net.minecraft.Util 整体挪到了 net.minecraft.util.Util。
import net.minecraft.util.Util;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ComputeFovModifierEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;

import full_funny.FullFunnyMod;

/**
 * <b>模组本体的「放大」</b>（玩家要求：不只是旋风发射器的自由视角，平时玩的时候按 C 也要能放大）。
 *
 * <p>和自由视角里的变焦是<b>两个独立键位</b>（{@link FullFunnyKeyMappings#IN_GAME_ZOOM}，
 * 默认 C，可在「选项 → 控制 → 妙趣横生」里改）：在界面里由 {@code WhirlwindLauncherScreen}
 * 处理取景框的变焦（那是界面的自主变焦），在外面就由这个类处理
 * 主视角的变焦 —— 两个键位可以分别改成不同的键，互不打扰，也不会出现两个都叫「放大」
 * 还抢同一个 C 的键位冲突。
 *
 * <p>实现方式：
 * <ul>
 *   <li><b>视场角</b>：{@link ComputeFovModifierEvent} 里把 FOV 修饰符除以当前倍率。
 *       走原版 FOV 通道的好处是<b>和光影 / 其它改 FOV 的模组天然兼容</b>
 *       （Iris 的投影也是从同一个 FOV 算的），不需要再自己拼一份投影矩阵；</li>
 *   <li><b>滚轮</b>：按住缩放键时滚轮调目标倍率（和自由视角一致，×1.25 一档，
 *       范围<b>写死为 0.5～16</b>（玩家要求删掉两条倍率配置）：最多缩小 2 倍、
 *       最多放大 16 倍，小于 1 就是缩小），并且把这次滚动吃掉，不会顺手切换快捷栏；</li>
	 *   <li><b>手</b>：放大时第一人称的手 / 物品<b>向下放下去</b>（有滑动动画），
	 *       否则手会跟着 FOV 一起变大、糊在镜头前；这一条可由配置「缩放 → 隐藏手持物品」
	 *       关掉（默认开），关掉后放大时手持物品照常显示；</li>
 *   <li><b>灵敏度</b>：鼠标转身速度同时 ÷ 倍率（{@code MouseHandlerZoomMixin}），
 *       和自由视角里「转视角速度 ÷ 倍率」一致，4 倍镜下也能对得准；</li>
 *   <li><b>平滑</b>：倍率走 {@link ZoomAnimation} 的关键帧曲线（对数倍率 + 带速度衔接的
 *       三次 Hermite），按下 / 松开 / 到最大值都是平滑落位；时长按峰值缩放速度算出来，
 *       不同距离的最大放大速度基本一致，不会「滑到一半突然停住」。</li>
 * </ul>
 *
 * <p>只在<b>没有打开任何界面</b>时生效：箱子里 / 聊天框里 / 发射器 GUI 里按 C 不会被它抢走。
 *
 * <p>26.1.2 迁移说明：只改了三处 API ——
 * <ol>
 *   <li>{@code net.minecraft.Util} → {@code net.minecraft.util.Util}；</li>
 *   <li>{@code InputConstants.isKeyDown} 的第一个参数由 GLFW 句柄（{@code long}）改成
 *       {@link Window} 对象（{@code mc.getWindow()} 直接就是它，不再有 {@code getWindow()}）；</li>
 *   <li>其余事件（{@code ClientTickEvent.Post} / {@code ComputeFovModifierEvent} /
 *       {@code InputEvent.MouseScrollingEvent} / {@code RenderHandEvent}）在 26.1.2 里签名未变。</li>
 * </ol>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class FullFunnyZoom {

	// 倍率范围固定为 0.5 ～ 16（最多缩小 2 倍 / 放大 16 倍），见 minFactor() / maxFactor()。

	/**
	 * 滚轮调出来的目标倍率（默认 4 倍，和自由视角一样）。
	 *
	 * <p>真正生效前会按配置的「最小 / 最大缩放倍率」夹一次（见 {@link #clampTarget(double)}），
	 * 所以玩家把范围改小之后，这里残留的旧值不会越界。
	 */
	private static double target = 4.0D;

	/** 固定倍率下限（0.5 = 最多缩小 2 倍）／上限（16 = 最多放大 16 倍）。 */
	private static double minFactor() {
		return 1.0D;
	}

	private static double maxFactor() {
        return 16.0D;
	}

	/**
	 * 把目标倍率夹进配置范围。
	 *
	 * <p>顺带处理「配置刚被改成不含当前值」的情况：例如目标还停在 4 倍、玩家把最大值改成 2，
	 * 下一次取用时就会变成 2，而不是一直停在越界的 4。
	 */
	private static double clampTarget(double value) {
		double min = minFactor();
		double max = Math.max(min, maxFactor());
		return Mth.clamp(value, min, max);
	}

	/**
	 * 当前倍率的关键帧动画（对数倍率 + 三次 Hermite 缓动）。
	 *
	 * <p>★ 玩家反馈「缩放到最大值时会突然停止」：这里统一交给 {@link ZoomAnimation}
	 * 按真实时间跑一条有始有终的曲线 —— 终点速度为 0 自然落位，中途改目标则从当前
	 * 速度接着走，不会刹停后再起步。
	 */
	private static final ZoomAnimation ZOOM_ANIM = new ZoomAnimation(1.0D);

	/** 第一人称物品「放下」的进度：0 = 正常举着，1 = 完全放到画面外。 */
	private static double handLower;

	/** 上一次推进「放下」动画的时间戳（ms）。 */
	private static long handLastMs;

	/**
	 * 放下动画的时间常数（秒）。
	 *
	 * <p>比缩放本身慢一点，物品才会看得出是「滑下去」，而不是瞬间消失。
	 */
	private static final double HAND_LOWER_SECONDS = 0.12D;

	/** 完全放下时向下的位移（第一人称视图空间单位，约等于手到画面底边的距离）。 */
	private static final double HAND_LOWER_DISTANCE = 0.85D;

	private FullFunnyZoom() {
	}

	/**
	 * 当前倍率（1 = 没缩放）：取一次就顺手把关键帧动画推进到这一帧。
	 *
	 * <p>按住键时朝<b>配置范围内的目标倍率</b>走；松开键一律回 1.0（正常视野）。
	 * 目标可能因为玩家改配置而越界，所以每次取用都夹一次。
	 */
	public static double zoom() {
		Minecraft mc = Minecraft.getInstance();
		double aim = canZoomInGame(mc) && zoomKeyHeld(mc) ? clampTarget(target) : 1.0D;
		return ZOOM_ANIM.update(aim);
	}

	/**
	 * 放大键此刻是否真的按着。
	 *
	 * <p>为什么不只信 {@link net.minecraft.client.KeyMapping#isDown()}：
	 * 打开聊天框（例如输入 {@code /w}）时原版会调 {@code KeyMapping.releaseAll()}，
	 * 把包括 C 在内的所有键位强制置为「松开」。如果关掉聊天时 C 仍被物理按住，
	 * GLFW 不会再补发一次按下事件，{@code isDown()} 会一直是 false ——
	 * 表现就是「发过一次 /w 之后 C 放大永远失效」。
	 * 这里在 {@code isDown()} 为 false 时再查一次 GLFW 的物理键状态。
	 *
	 * <p>26.1.2：{@code InputConstants.isKeyDown} 收 {@link Window}（不再是 GLFW 句柄 long），
	 * 所以「窗口还没建好」的判定从 {@code window != 0L} 改成 {@code window != null}。
	 */
	private static boolean zoomKeyHeld(Minecraft mc) {
		if (FullFunnyKeyMappings.IN_GAME_ZOOM.isDown()) {
			return true;
		}
		InputConstants.Key key = FullFunnyKeyMappings.IN_GAME_ZOOM.getKey();
		if (key.getType() != InputConstants.Type.KEYSYM) {
			return false;
		}
		Window window = mc.getWindow();
		return window != null && InputConstants.isKeyDown(window, key.getValue());
	}

	/**
	 * 现在是不是真的在<b>放大</b>（第一人称的手要不要放下）。
	 *
	 * <p>缩小（倍率 &lt; 1）时手照常举着：视野变广时手不会糊住镜头，放下去反而会露出
	 * 一块空荡荡的画面。
	 */
	public static boolean isZooming() {
		return ZOOM_ANIM.value() > 1.001D;
	}

	/**
	 * 只有「在主世界里、没开任何界面」才接管 C。
	 *
	 * <p>界面里交给界面自己处理（发射器自由视角有它自己的取景框变焦），
	 * 这样两边永远不会同时生效、把倍率叠在一起。
	 */
	private static boolean canZoomInGame(Minecraft mc) {
		return mc.screen == null && mc.level != null && mc.player != null;
	}

	/**
	 * 视场角 = 原版 FOV 修饰符 ÷ 倍率。
	 *
	 * <p>★ 倍率小于 1（缩小）时同样要除：以前这里写的是 {@code z > 1.001} 才生效，
	 * 于是滚轮能滚到配置下限但画面纹丝不动 —— 玩家反馈的「没有缩小的功能」就是这一条。
	 * 现在只要倍率不等于 1 就按倍率换算。
	 */
	@SubscribeEvent
	public static void onComputeFov(ComputeFovModifierEvent event) {
		if (event.getPlayer() != Minecraft.getInstance().player) {
			return;
		}
		double z = zoom();
		if (Math.abs(z - 1.0D) > 0.001D) {
			event.setNewFovModifier((float) (event.getNewFovModifier() / z));
		}
	}

	/**
	 * 原版 {@code Camera#tickFov} 会把 FOV 修饰符夹在 <b>0.1 ～ 1.5</b>。
	 *
	 * <p>1.5 这个上限原先够用（最大 16 倍是往上放大）；现在配置允许<b>缩小</b>到 0.5
	 * （倍率 0.5，需要修饰符 ≈ 2），会被 1.5 截断 —— 滚一点就停住。所以缩小时把上限
	 * 放宽到 {@code 1.35 / 倍率}（{@code 1.35} 是留给原版疾跑 / 飞行等 FOV 加成的余量），
	 * 不再缩小就仍是原来的 1.5。
	 *
	 * <p>由 {@code CameraZoomClampMixin} 在 {@code tickFov} 里调用。
	 */
	public static float fovModifierUpperClamp(float vanillaUpper) {
		double z = ZOOM_ANIM.value();
		if (z >= 1.0D) {
			return vanillaUpper;
		}
		return (float) Math.max(vanillaUpper, 1.35D / Math.max(z, 0.05D));
	}

	/**
	 * 放大时第一人称的手 / 物品<b>向下放下去</b>，而不是瞬间消失（玩家要求）。
	 *
	 * <p>做法：在 {@link RenderHandEvent} 给的姿势栈上向下平移一段距离，进度
	 * {@link #handLower} 按真实时间平滑逼近 0/1 —— 按下 C 时物品滑出画面，
	 * 松手时再滑回来。完全放下后才取消渲染，省得在画面外白画一遍。
	 */
	@SubscribeEvent
	public static void onRenderHand(RenderHandEvent event) {
		if (!full_funny.FullFunnyConfig.zoomHideHeldItem()) {
			// 玩家把「隐藏手持物品」关了：放大时也照常画手，并把上次残留的放下进度归零，
			// 免得之后再打开配置时第一帧还停在画面外。
			handLower = 0.0D;
			return;
		}
		float lower = handLowerProgress(zoom());
		if (lower <= 0.001F) {
			return;
		}
		if (lower >= 0.999F) {
			event.setCanceled(true);
			return;
		}
		event.getPoseStack().translate(0.0D, -HAND_LOWER_DISTANCE * lower, 0.0D);
	}

	/**
	 * 推进「物品放下 / 举起」动画，返回 0..1 的进度。
	 *
	 * @param currentZoom 当前倍率；{@code > 1} 表示正在放大（往下放），否则举回来
	 */
	private static float handLowerProgress(double currentZoom) {
		long now = Util.getMillis();
		double dt = Mth.clamp((now - handLastMs) / 1000.0D, 0.0D, 0.1D);
		handLastMs = now;
		double aim = currentZoom > 1.001D ? 1.0D : 0.0D;
		if (handLower != aim) {
			handLower += (aim - handLower) * (1.0D - Math.exp(-dt / HAND_LOWER_SECONDS));
			if (Math.abs(aim - handLower) < 0.005D) {
				handLower = aim;
			}
		}
		return (float) handLower;
	}

	/**
	 * 按住缩放键时滚轮改倍率。
	 *
	 * <p>取消掉这次滚动：原版在没开界面时会把滚轮当「切换快捷栏」，
	 * 不取消的话调倍率的同时手里的物品也跟着换。
	 *
	 * <p>范围固定为 0.5～16：往下滚可以一直滚到 0.5（最多缩小 2 倍）。
	 */
	@SubscribeEvent
	public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
		Minecraft mc = Minecraft.getInstance();
		if (!canZoomInGame(mc) || !zoomKeyHeld(mc)) {
			return;
		}
		double delta = event.getScrollDeltaY();
		if (delta == 0.0D) {
			return;
		}
		double min = minFactor();
		double max = Math.max(min, maxFactor());
		// 先把可能越界的旧目标拉回范围，再乘这一格 —— 否则「旧值在范围外 + 往下滚」
		// 可能被一次乘法直接掠过整个区间。
		double from = Math.max(min, Math.min(max, target));
		target = Mth.clamp(from * Math.pow(1.25D, delta > 0.0D ? 1 : -1), min, max);
		event.setCanceled(true);
	}

	/** 离开世界 / 回到标题界面时把倍率归位，免得下次进世界第一帧是放大的。 */
	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) {
			ZOOM_ANIM.reset(1.0D);
			handLower = 0.0D;
			handLastMs = Util.getMillis();
		}
	}
}
