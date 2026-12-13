package full_funny.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.entity.OrbitingDiscEntity;

/**
 * <b>环绕飞盘的「残影」轨迹记录</b>（玩家要求：拖尾要做成残影拖像，不是粒子）。
 *
 * <p>渲染阶段是每帧跑的、拿不到「历史位置」，而残影恰恰需要<b>过去几刻的位置</b>。
 * 所以在客户端每刻把环绕体的位置记进一个短队列（{@link #HISTORY_TICKS} 刻），
 * 由 {@link OrbitingDiscRenderer} 在 {@code extractRenderState} 里取走，
 * 再沿着这条历史轨迹画几份半透明的盘子副本 —— 那就是残影。
 *
 * <p>为什么不在渲染器里直接存：{@code EntityRenderer} 的渲染状态每帧重建，
 * 存不住跨刻数据；而这个队列的生命周期跟实体走，实体消失就顺手清掉。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class OrbitTrailClient {

	/**
	 * 记录多少刻的历史（原始采样，旧 → 新）。
	 *
	 * <p>这里只负责「留够料」：真正画多长由渲染器的 {@code GHOST_TRAIL_LENGTH}（按<b>路径长度</b>）
	 * 决定，刻间空隙由 {@code GHOST_SUBSTEPS} 插值补满。留 10 刻是为了让环绕这种慢速运动
	 * 也能凑满那一段长度，快速冲刺则由长度裁剪截短 —— 速度变了拖尾长度不变，看起来才稳。
	 */
	public static final int HISTORY_TICKS = 10;

	/** 外轮廓颜色：D97AFE（旋风发射器召唤物同色，玩家指定）。 */
	public static final int ORBIT_OUTLINE_COLOR = 0xFFD97AFE;

	/** 实体 id → 位置历史（旧 → 新）。 */
	private static final Map<Integer, Deque<Vec3>> HISTORY = new HashMap<>();

	private OrbitTrailClient() {
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		Entity camera = mc.getCameraEntity();
		if (level == null || camera == null) {
			HISTORY.clear();
			return;
		}

		Set<Integer> seen = new HashSet<>();

		// 外轮廓：每刻重填一次「要描边的目标」，交给超新星巨锤那套剪影管线。
		SupernovaWarhammerClientGlow.clearExtraOutlines();
		SupernovaWarhammerClientGlow.clearOrbitBodies();
		for (OrbitingDiscEntity disc : level.getEntitiesOfClass(OrbitingDiscEntity.class,
				camera.getBoundingBox().inflate(96.0D))) {
			seen.add(disc.getId());
			Deque<Vec3> queue = HISTORY.computeIfAbsent(disc.getId(), id -> new ArrayDeque<>());
			queue.addLast(new Vec3(disc.getX(), disc.getY(), disc.getZ()));
			while (queue.size() > HISTORY_TICKS) {
				queue.removeFirst();
			}
			// ★ 本体描边：飞盘 / 三叉戟的模型自己也要一圈紫色轮廓（玩家要求）。
			//   单独登记在 ORBIT_BODIES、单独一层剪影 —— 不能和它锁定的目标画进同一张，
			//   否则两个模型之间的空白也会被膨胀出边（就是「描边浮在空气里」的老问题）。
			SupernovaWarhammerClientGlow.setOrbitBody(disc.getId(), ORBIT_OUTLINE_COLOR);
			//
			//   ★ 轨道拖尾（HISTORY）照旧记录，它走的是另一条渲染路径，与描边无关。
		}
		// 飞盘此刻真正锁定的攻击目标也描一圈同色轮廓。服务端在 findTarget 选中时把实体 id
		// 同步过来（见 DiscAttackTargetMessage），来源可以是「我观看 / 被攻击 / 主动攻击 /
		// 右键点名」中的任意一种 —— 描边和飞盘真正要打的那只始终一致。
		// （只有「我右键 / 对我索敌」模式能潜行右键取消；「我观看」移开视线即取消。）
		Entity target = DiscTargetClient.attackTarget();
		if (target != null) {
			SupernovaWarhammerClientGlow.setExtraOutline(target.getId(), ORBIT_OUTLINE_COLOR);
		}
		// CLICK 模式下本地点名的那只也描（服务端同步到达前的即时反馈；不与上面冲突）。
		if (FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.CLICK) {
			Entity marked = DiscTargetClient.marked();
			if (marked != null) {
				SupernovaWarhammerClientGlow.setExtraOutline(marked.getId(), ORBIT_OUTLINE_COLOR);
			}
		}
		// ★ 光影包不再需要任何回退：自定义剪影 + 边圈在 Iris 下照常工作
		//   （Iris 只对 minecraft: 命名空间的原版管线做 program override，
		//   我们的派生管线它认不出来时只记一条日志、然后原样放行编译，行为正确）。
		//   旧版的「光影下改用原版发光（setGlowingTag）」实测无效且会和自绘描边打架，已删除。
		HISTORY.keySet().removeIf(id -> !seen.contains(id));
		// ★ 描边诊断：每 5 秒一行，区分「服务端没同步目标」和「同步了但渲染管线没画」。
		if (camera.tickCount % 100 == 0) {
			full_funny.FullFunnyMod.LOGGER.info(
					"[snw-outline-diag] tick={} attackTarget={} extraOutlines={} orbitBodies={} nearbyDiscs={}",
					camera.tickCount, DiscTargetClient.attackTarget() == null ? -1
							: DiscTargetClient.attackTarget().getId(),
					SupernovaWarhammerClientGlow.extraOutlineCount(),
					SupernovaWarhammerClientGlow.orbitBodyCount(), seen.size());
		}
	}

	/**
	 * 取某个环绕体的历史位置（<b>旧 → 新</b>，最后一个是最新一刻）。
	 *
	 * <p>返回的是只读副本，渲染器可以安全持有到这一帧结束。
	 */
	public static List<Vec3> history(int entityId) {
		Deque<Vec3> queue = HISTORY.get(entityId);
		if (queue == null || queue.isEmpty()) {
			return List.of();
		}
		return new ArrayList<>(queue);
	}

}
