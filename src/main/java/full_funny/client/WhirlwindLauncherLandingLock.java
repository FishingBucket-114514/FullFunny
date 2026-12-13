package full_funny.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

// 26.1.2：javax.annotation（JSR-305）不在 JDK 里了，统一换成 jspecify。
import org.jspecify.annotations.Nullable;

import net.minecraft.world.entity.Entity;

/**
 * 「落点锁定」的客户端状态：<b>每台发射器各记各的</b>（玩家要求：不同发射器的锁定互相独立）。
 *
 * <p>为什么存成<b>静态</b>而不是屏幕里的字段：玩家那句「直到再次右键这个生物或者手动改变落点」
 * 意味着退出界面再进来锁定还在 —— 界面（{@code WhirlwindLauncherScreen}）每次打开都是新实例，
 * 字段会被丢掉。这里按<b>发射器 UUID</b> 分别记「它锁的是哪一只生物」。
 *
 * <p><b>★ 本次修复：以前是全客户端只有一份锁定。</b>于是 A 发射器锁了某只生物之后，
 * 打开 B 发射器的界面也会看到那只生物被白框框住，并且第一刻就把 B 的落点也拽到它身上 ——
 * 也就是「多个发射器锁同一个生物」。服务端本来就把锁定 id 存在各自的
 * {@code entityData}（{@code DATA_LANDING_LOCK_ID}）里，天然独立；串的只是这份客户端镜像。
 *
 * <p>同时记 UUID：实体 id 只在当前存档里唯一，重进世界后可能被别的实体占用，
 * 拿 id 去查出来一只对不上号的生物会让落点莫名其妙地乱跳，所以查到了还要比对 UUID
 * （比对不上就丢掉锁定；查不到 = 生物没加载，锁定保留、等它回来）。
 *
 * <p>⚠️ 跟随只在<b>界面打开期间</b>推进：服务端只接受「玩家此刻开着这个发射器的界面」
 * 发来的落点请求（见 {@code WhirlwindLauncherGuiMessage#handle}），界面关了客户端就没法改落点了。
 */
public final class WhirlwindLauncherLandingLock {

	/** 每台发射器各自的锁定目标：key = 发射器 UUID。 */
	private static final Map<UUID, Locked> LOCKS = new HashMap<>();

	/** 一条锁定记录：生物 id + 生物 UUID（防 id 复用）。 */
	private record Locked(int entityId, UUID entityUuid) {
	}

	private WhirlwindLauncherLandingLock() {
	}

	@Nullable
	private static Locked get(@Nullable Entity launcher) {
		return launcher == null ? null : LOCKS.get(launcher.getUUID());
	}

	/** 这台发射器现在锁着生物吗？{@code launcher == null}（界面失效）时一律当作没锁。 */
	public static boolean isLocked(@Nullable Entity launcher) {
		return get(launcher) != null;
	}

	/** 这台发射器锁定的生物 id；没锁返回 {@code -1}。 */
	public static int entityId(@Nullable Entity launcher) {
		Locked locked = get(launcher);
		return locked == null ? -1 : locked.entityId();
	}

	/** 锁定一只生物（右键地图上的它）。只影响 {@code launcher} 这一台。 */
	public static void lock(@Nullable Entity launcher, Entity target) {
		if (launcher == null) {
			return;
		}
		LOCKS.put(launcher.getUUID(), new Locked(target.getId(), target.getUUID()));
	}

	/** 解除这台发射器的锁定（再右键一次 / 手动改落点 / 进自由视角）。其它发射器不受影响。 */
	public static void clear(@Nullable Entity launcher) {
		if (launcher != null) {
			LOCKS.remove(launcher.getUUID());
		}
	}

	/** 换世界 / 登出：所有发射器的 UUID 都作废，整表清掉，避免跨存档残留。 */
	public static void clearAll() {
		LOCKS.clear();
	}

	/**
	 * 这只「当前加载出来的实体」还是当初锁定的那一只吗？
	 *
	 * <p>用实体 id 查出来的东西可能是另一只（重进世界 / 换维度之后 id 复用了），
	 * 所以还要比对 UUID；对不上就当锁定作废。
	 */
	public static boolean matches(@Nullable Entity launcher, Entity entity) {
		Locked locked = get(launcher);
		return locked != null && locked.entityUuid().equals(entity.getUUID());
	}
}
