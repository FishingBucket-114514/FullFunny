package full_funny.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import full_funny.FullFunnyMod;

/**
 * <b>ReplayMod 回放状态检测（纯反射，无编译期依赖）。</b>
 *
 * <p>用户要求：<i>「旋风发射器带着玩家跳跃时，在回放下明显是发射器先改变速度、玩家再改变速度，
 * 看上去像发射器拽着玩家走；改成和客户端下发射器拖着玩家跳跃一样。」</i>
 *
 * <p>根因在回放的<b>实体位置来源</b>不同：
 * <ul>
 *   <li>实时客户端：本地玩家位置是客户端权威的，{@code carryStandingEntities} 每刻直接
 *       {@code setPos}，人和发射器同刻到位；</li>
 *   <li>回放：录制玩家是普通的 {@code RemotePlayer}，位置由回放位置包驱动，走原版
 *       {@code LivingEntity} 的 <b>3 步插值</b>；而本模组的发射器注册成
 *       {@code updateInterval(1)} 且自举期间只插 1 步，最多落后 1 刻。两者相差 2~3 刻，
 *       画面上就是「发射器先动、玩家后动」。</li>
 * </ul>
 *
 * <p>修法：回放期间由 {@code WhirlwindLauncherEntity} 把「同步字段记录的触发者」按实时客户端的
 * 搬人逻辑粘回发射器顶面（见 {@code isReplayCarryTarget}）。本类只负责回答
 * 「现在是不是在回放里」。
 *
 * <h3>为什么必须用反射</h3>
 * ReplayMod 是可选前置：本模组不声明依赖它，编译期 classpath 里没有它的类，
 * 独占服务器上也没有。任何 {@code import com.replaymod.*} 都会在无 ReplayMod 的客户端 /
 * 服务端炸 {@link NoClassDefFoundError}。这里只用 {@link Class#forName(String, boolean, ClassLoader)}
 * 探测一次（不初始化目标类），拿不到就永久返回 {@code false}，行为与改动前完全一致。
 */
public final class ReplayModCompat {

	/** ReplayMod 的主模块类（{@code instance} 静态字段 + {@code getReplayHandler()}）。 */
	private static final String REPLAY_MOD_CLASS = "com.replaymod.replay.ReplayModReplay";

	/** 是否已经探测过（只探测一次，之后不再 forName）。 */
	private static boolean resolved;

	/** {@code ReplayModReplay.instance}（静态）；{@code null} = 没有 ReplayMod。 */
	private static Field instanceField;

	/** {@code ReplayModReplay#getReplayHandler()}；回放中返回非 null。 */
	private static Method getReplayHandler;

	private ReplayModCompat() {
	}

	/**
	 * <b>此刻是否处于 ReplayMod 的回放（含暂停 / 渲染视频）中。</b>
	 *
	 * <p>没有 ReplayMod、还停留在录制阶段、或单人正常游戏时都返回 {@code false} ——
	 * 调用方只在 {@code true} 时才改变搬人策略，所以无 ReplayMod 环境零影响。
	 *
	 * <p>判断依据：{@code ReplayModReplay.instance} 非空（模组已加载）且
	 * {@code getReplayHandler()} 非空（已经打开了一个回放）。
	 */
	public static boolean isPlaybackActive() {
		if (!resolve()) {
			return false;
		}
		try {
			Object module = instanceField.get(null);
			if (module == null) {
				return false;
			}
			return getReplayHandler.invoke(module) != null;
		} catch (ReflectiveOperationException | RuntimeException ignored) {
			// ReplayMod 正在启动 / 卸载，或字段被混淆改掉：当作不在回放，走原逻辑。
			return false;
		}
	}

	/**
	 * 探测 ReplayMod 的类和方法（只做一次）。
	 *
	 * @return 是否拿到了可用的反射句柄
	 */
	private static boolean resolve() {
		if (resolved) {
			return instanceField != null;
		}
		resolved = true;
		try {
			Class<?> clazz = Class.forName(REPLAY_MOD_CLASS, false, ReplayModCompat.class.getClassLoader());
			instanceField = clazz.getField("instance");
			getReplayHandler = clazz.getMethod("getReplayHandler");
			FullFunnyMod.LOGGER.info("[replay-compat] ReplayMod detected: launcher carry will follow playback players");
			return true;
		} catch (ClassNotFoundException | NoSuchFieldException | NoSuchMethodException absentOrChanged) {
			// 没装 ReplayMod（或 API 变了）：永久关闭回放专用逻辑。
			instanceField = null;
			getReplayHandler = null;
			return false;
		}
	}
}
