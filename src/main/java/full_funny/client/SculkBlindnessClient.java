package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModMobEffects;

/**
 * <b>幽闭</b>的客户端状态与视觉开关。
 *
 * <p>效果本身由服务端施加「幽闭」（{@code saturation_blindness}），客户端负责三件事：
 * <ul>
 *   <li><b>黑白滤镜</b>：每刻把后处理链切成 {@code full_funny:sculk_blind*}；</li>
 *   <li><b>结束缓冲</b>：效果消失后<b>按真实时间</b>淡出（前段散雾、后段恢复饱和度）；</li>
 *   <li><b>光影兼容</b>：效果期间给本地玩家补一个隐藏的原版 {@code BLINDNESS}，
 *       让 BSL 这类光影包用它自己的 {@code blindFactor} 画黑雾（光影包的失明实现
 *       只认这个 uniform，改雾距 / 雾密度它们不一定读）。</li>
 * </ul>
 *
 * <p>★ 淡出必须用<b>毫秒</b>而不是游戏刻：玩家测试时可能把刻率调到 2 刻/秒，
 * 这时「20 刻」等于 10 秒，淡出会被拉得极长，看起来就像「雾没了但画面还是灰的、
 * 远处也看得见」。改用真实时间后，无论刻率多少淡出都稳定在 0.9 秒。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SculkBlindnessClient {

	/** 满灰后处理链 id（对应 {@code assets/full_funny/post_effect/sculk_blind.json}）。 */
	public static final Identifier POST_EFFECT =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "sculk_blind");

	/** 淡出期的 10 级后处理链（Fade = 1.0 / 0.9 / … / 0.1）。 */
	private static final Identifier[] FADE_CHAINS = buildFadeChains();

	private static Identifier[] buildFadeChains() {
		Identifier[] chains = new Identifier[11];
		chains[10] = POST_EFFECT;
		for (int i = 1; i <= 9; i++) {
			chains[i] = Identifier.fromNamespaceAndPath(
					FullFunnyMod.MODID, "sculk_blind_f" + (i * 10));
		}
		return chains;
	}

	/** 网络消息兜底窗口（游戏刻）：幽闭效果刚被牛奶 / 指令清掉的那几刻。 */
	private static long blindUntil;

	/** 淡出总时长（毫秒）：约 0.9 秒。 */
	private static final long FADE_MS = 900L;
	/** 雾散阶段（毫秒）：前 0.5 秒把雾距 / 雾色恢复。 */
	private static final long FOG_FADE_MS = 500L;
	/** 饱和度恢复的起始延迟（毫秒）：雾散开一点之后颜色再回来。 */
	private static final long COLOR_DELAY_MS = 150L;

	/** 淡出开始时刻（毫秒）；0 = 不在淡出。 */
	private static long fadeStartMs;

	/** 上一次刻是否处于幽闭（用来识别「刚结束」）。 */
	private static boolean wasActive;

	/** 本地玩家身上的原版失明是不是我们补的（结束时只撤自己补的）。 */
	private static boolean clientBlindness;

	private SculkBlindnessClient() {
	}

	/** 服务端通知：接下来 {@code ticks} 刻进入幽闭。 */
	public static void onBlind(int ticks) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || ticks == 0) {
			return;
		}
		if (ticks > 0) {
			blindUntil = Math.max(blindUntil, mc.level.getGameTime() + ticks);
		} else {
			// ★ 负数 = 回收结算：把本盘借出的那段时间从这个兜底窗口里扣掉，
			//   与服务端的 ENCLOSURE 时长保持一致（只扣本盘的，其它来源加的时间不受影响）。
			blindUntil = Math.max(0L, blindUntil + ticks);
		}
	}

	/** 当前是否处于幽闭（效果在身 / 网络兜底 / 淡出中）。 */
	public static boolean isActive() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return false;
		}
		return effective(mc) || fadeActive();
	}

	/** 效果是否真的还在（不看淡出）。 */
	private static boolean effective(Minecraft mc) {
		if (mc.player == null || mc.level == null) {
			return false;
		}
		if (mc.player.getEffect(FullFunnyModMobEffects.ENCLOSURE) != null) {
			return true;
		}
		return mc.level.getGameTime() < blindUntil;
	}

	private static boolean fadeActive() {
		return fadeStartMs != 0L && System.currentTimeMillis() - fadeStartMs < FADE_MS;
	}

	/** <b>雾强度</b>（0~1）：效果在身 = 1；结束后前 0.5 秒线性降到 0（先散雾）。 */
	public static float fadeFogStrength() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return 0.0F;
		}
		if (effective(mc)) {
			return 1.0F;
		}
		if (fadeStartMs == 0L) {
			return 0.0F;
		}
		long elapsed = System.currentTimeMillis() - fadeStartMs;
		if (elapsed >= FOG_FADE_MS) {
			return 0.0F;
		}
		return 1.0F - (float) elapsed / (float) FOG_FADE_MS;
	}

	/** <b>去色强度</b>（0~1）：效果在身 = 1；结束 0.15 秒后才开始降到 0（颜色后恢复）。 */
	public static float fadeColorStrength() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return 0.0F;
		}
		if (effective(mc)) {
			return 1.0F;
		}
		if (fadeStartMs == 0L) {
			return 0.0F;
		}
		long elapsed = System.currentTimeMillis() - fadeStartMs;
		if (elapsed <= COLOR_DELAY_MS) {
			return 1.0F;
		}
		if (elapsed >= FADE_MS) {
			return 0.0F;
		}
		return 1.0F - (float) (elapsed - COLOR_DELAY_MS)
				/ (float) (FADE_MS - COLOR_DELAY_MS);
	}

	/** 按幽闭强度挑后处理链：强度越高越灰。 */
	private static Identifier effectForFade(float strength) {
		int level = (int) Math.ceil(strength * 10.0F);
		if (level < 1) {
			level = 1;
		} else if (level > 10) {
			level = 10;
		}
		return FADE_CHAINS[level];
	}

	/** 当前后处理是不是我们这组链之一（撤的时候只撤自己的）。 */
	private static boolean isOurEffect(Identifier id) {
		return id != null && id.toString().startsWith(FullFunnyMod.MODID + ":sculk_blind");
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			blindUntil = 0L;
			fadeStartMs = 0L;
			wasActive = false;
			clientBlindness = false;
			return;
		}
		boolean activeNow = effective(mc);
		if (activeNow) {
			fadeStartMs = 0L;
			wasActive = true;
		} else if (wasActive) {
			fadeStartMs = System.currentTimeMillis();
			wasActive = false;
		}
		if (fadeStartMs != 0L && System.currentTimeMillis() - fadeStartMs >= FADE_MS) {
			fadeStartMs = 0L;
		}

		syncClientBlindness(mc, activeNow);

		if (mc.gameRenderer == null) {
			return;
		}
		if (isActive()) {
			Identifier target = effectForFade(fadeColorStrength());
			if (!target.equals(mc.gameRenderer.currentPostEffect())) {
				mc.gameRenderer.setPostEffect(target);
			}
		} else if (isOurEffect(mc.gameRenderer.currentPostEffect())) {
			mc.gameRenderer.clearPostEffect();
		}
	}

	/**
	 * 光影包兼容：幽闭期间给本地玩家补一个隐藏的原版失明。
	 *
	 * <p>BSL 等光影包的黑雾完全由 {@code blindFactor}（原版失明剩余时长推导）驱动，
	 * 不读雾距 / 雾密度；而「用指令直接给幽闭」时玩家身上并没有原版失明，
	 * 光影包就完全不出黑雾。这里每刻补一个 {@code duration=30} 的隐藏失明
	 * （≥20 刻，{@code blindFactor} 才能满值），效果结束立刻撤掉自己补的那一份。
	 */
	private static void syncClientBlindness(Minecraft mc, boolean activeNow) {
		if (mc.player == null) {
			return;
		}
		if (activeNow) {
			MobEffectInstance existing = mc.player.getEffect(MobEffects.BLINDNESS);
			if (existing == null) {
				mc.player.addEffect(new MobEffectInstance(
						MobEffects.BLINDNESS, 30, 0, false, false, false));
				clientBlindness = true;
			} else if (clientBlindness) {
				// 自己补的那份持续续期（服务端给的不动）。
				mc.player.addEffect(new MobEffectInstance(
						MobEffects.BLINDNESS, 30, 0, false, false, false));
			}
			return;
		}
		if (clientBlindness) {
			mc.player.removeEffect(MobEffects.BLINDNESS);
			clientBlindness = false;
		}
	}
}
