package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModSounds;

/**
 * <b>幽匿飞盘命中时的「静音 0.3 秒 + 一声圆盘命中」</b>（纯客户端）。
 *
 * <p>玩家要求：命中生物时「停止所有播放的声音静音，并播放所有玩家都能听到的圆盘命中的声音 0.3，
 * 播放完毕后恢复声音音量」。
 *
 * <p>做法：服务端只发一个 {@link full_funny.network.SculkSilenceMessage}（带命中坐标），
 * 客户端收到后做两件事：
 * <ol>
 *   <li>把「静音到第几刻」推到 {@value #MUTE_TICKS} 刻之后（0.3 秒 = 6 刻）；</li>
 *   <li>立刻在命中点放一声圆盘命中音（{@code DISC_HIT}，与飞盘平时砸中生物的
 *       {@code applyHit} 里那一声完全一致），并用 {@link #bypass} 让这一声穿过静音。</li>
 * </ol>
 *
 * <h2>静音的两个例外（玩家要求）</h2>
 * <ul>
 *   <li>紧贴命中点这一下砸出来的<b>重击音效</b>（{@code MACE_SMASH_*}）与
 *       <b>风爆音效</b>（{@code WIND_CHARGE_BURST}）<b>不被静音</b> —— 否则「重锤砸中」
 *       最爽的那一声会被自己的静音吃掉；</li>
 *   <li>但这些声音<b>必须是这一下自己触发的</b>：所以还要判「声源就在命中点附近」
 *       （{@link #ALLOW_RADIUS} 格内）。别处玩家的重锤、远处的风弹照样被静音。</li>
 * </ul>
 *
 * <p>为什么拦 {@link PlaySoundEvent} 而不是 {@code stopSound}：{@code stopSound} 只能停
 * <b>指定</b>的声音事件，停不掉「此刻正在播的所有声音」（环境音、音乐、别人的脚步都还在）。
 * 在声音引擎真正开始播放前把它换成 {@code null}，才是玩家要的「整个世界突然静了一下」。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SculkSilenceClient {

	/** 静音时长（刻）：玩家指定的 0.3 秒 = 6 刻。 */
	public static final int MUTE_TICKS = 6;

	/** 圆盘命中音的体积（音源音量，不是「0.3 秒」）。玩家要「所有玩家都能听到」，所以给满音量。 */
	private static final float HIT_VOLUME = 1.0F;
	private static final float HIT_PITCH = 1.0F;

	/**
	 * 「这一下自己触发的」判定半径（格）。
	 *
	 * <p>重击音与风爆音都是打在目标身上那一瞬播的，离命中点几乎为 0 格；
	 * 给 4 格只是容忍插值 / 目标体积带来的偏差。再远的同名声音就不是这一下打出来的了。
	 */
	private static final double ALLOW_RADIUS = 4.0D;

	/** 静音到客户端的第几游戏刻。 */
	private static long muteUntil;

	/** 这一下命中在哪（用来判「声音是不是它触发的」）。 */
	private static Vec3 mutePos = Vec3.ZERO;

	/** 正在放「圆盘命中」音：这一声放行，不受静音影响。 */
	private static boolean bypass;

	private SculkSilenceClient() {
	}

	/** 服务端说「这里炸了一下」：静音 0.3 秒，并放一声圆盘命中。 */
	public static void onSilence(double x, double y, double z) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null) {
			return;
		}
		muteUntil = minecraft.level.getGameTime() + MUTE_TICKS;
		mutePos = new Vec3(x, y, z);
		bypass = true;
		try {
			minecraft.level.playLocalSound(x, y, z, FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS,
					HIT_VOLUME, HIT_PITCH, false);
		} finally {
			bypass = false;
		}
	}

	/** 现在是不是处在「被幽匿吞掉声音」的窗口里。 */
	public static boolean isMuted() {
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.level != null && minecraft.level.getGameTime() < muteUntil;
	}

	/**
	 * 所有要开始播放的声音都经过这里。
	 *
	 * <p>{@code setSound(null)} 是 NeoForge 官方认可的「这一声别放了」写法
	 * （{@code SoundEngine#play} 拿到 null 就直接 return）。
	 *
	 * <p>唯一的放行口子是 {@link #isOwnImpactSound(SoundInstance)}：重击 / 风爆这两类音效，
	 * 且声源紧贴这一下的命中点。
	 */
	@SubscribeEvent
	public static void onPlaySound(PlaySoundEvent event) {
		if (bypass) {
			return;
		}
		if (!isMuted()) {
			return;
		}
		if (isOwnImpactSound(event.getSound())) {
			return;
		}
		event.setSound(null);
	}

	/**
	 * 这一声是不是「幽匿飞盘这一下自己砸出来的重击 / 风爆音」。
	 *
	 * @return {@code true} 时放行（不静音）
	 */
	private static boolean isOwnImpactSound(SoundInstance sound) {
		if (sound == null) {
			return false;
		}
		Identifier id = sound.getIdentifier();
		boolean impact = id.equals(SoundEvents.MACE_SMASH_AIR.location())
				|| id.equals(SoundEvents.MACE_SMASH_GROUND.location())
				|| id.equals(SoundEvents.MACE_SMASH_GROUND_HEAVY.location())
				|| id.equals(SoundEvents.WIND_CHARGE_BURST.value().location());
		if (!impact) {
			return false;
		}
		return mutePos.distanceToSqr(sound.getX(), sound.getY(), sound.getZ())
				<= ALLOW_RADIUS * ALLOW_RADIUS;
	}
}
