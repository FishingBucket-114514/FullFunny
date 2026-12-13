package full_funny.entity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;

/**
 * <b>旋风发射器的「单向平台」：只从上面接住实体，四面和下面直接穿过。</b>
 *
 * <p>玩家第 13 轮原话：「玩家从东南西北和从下往上方向可以直接穿过它」。
 * 原版实体碰撞没有「只挡上面」这个开关，所以 {@code canBeCollidedWith()} 被
 * {@link WhirlwindLauncherEntity#canBeCollidedWith()} 恒置为 {@code false}，
 * 这里在<b>每刻所有实体 tick 完之后</b>（{@link ServerTickEvent.Post}）做钳制：
 *
 * <pre>
 *   条件（同时成立）：
 *     · 实体与发射器顶面在 XZ 上有重叠（±0.15 格）
 *     · 实体的「上一刻脚底」在顶面之上（oldFeet ≥ top − 0.3）  ← 排除从下面/侧面来的
 *     · 实体的「这一刻脚底」没有高出顶面很多（feet ≤ top + 0.3）
 *     · 竖直速度 ≤ 0（向上跳的不管，允许从下面穿上来）
 *   动作：
 *     setPos(x, top, z) / vy = 0 / onGround = true / fallDistance = 0
 * </pre>
 *
 * <p>这样：
 * <ul>
 *   <li><b>从侧面走/跳过来</b>：上一刻脚底在顶面以下 ⇒ 不钳制 ⇒ 穿过；</li>
 *   <li><b>从下面往上跳</b>：上一刻脚底在顶面以下 ⇒ 不钳制 ⇒ 穿过；</li>
 *   <li><b>从上面落下来 / 站在上面</b>：上一刻脚底在顶面以上、这一刻到顶面 ⇒ 接住；</li>
 *   <li><b>站在上面每刻被重力拉下 0.08</b>：上一刻脚底 = 顶面 ⇒ 每刻接住（等效于站住）。</li>
 * </ul>
 *
 * <p><b>为什么在 Post 里做</b>：实体自己的 {@code move()} 已经跑完，才知道它这一刻有没有
 * 穿过顶面；放在发射器自己的 {@code tick()} 里会被实体 tick 顺序影响（发射器比玩家先 tick
 * 时拿不到玩家本刻的位置）。
 *
 * <p><b>客户端</b>：本地玩家的位置是客户端权威的，所以另有一个客户端 Post 处理器
 * {@code full_funny.client.WhirlwindLauncherPlatformClient} 对本地玩家做同一件事；
 * 否则服务端把人放回顶面、客户端下一帧又把自己拉下去（橡皮筋）。
 *
 * <p><b>★ 本轮：不再要求「已绑定」</b>。以前只有绑定过的发射器才有这块顶面，
 * 未绑定的从任何方向都能穿过；现在平台只看 {@code isAlive()} 与承载方条件，
 * 所以没绑定的发射器在 {@code carrier_condition = UNCONDITIONAL / UNBOUND_ONLY} 时
 * 同样能接住站在上面的玩家 / 驯服生物。
 *
 * <p><b>★ 谁能站上来</b>：完全由 {@code config/full_funny-common.toml} 的
 * {@code carryable_creatures} 下拉选项决定（所有生物 / 所有玩家 / 所有玩家及其驯服生物 /
 * 绑定者 / 绑定者及其驯服生物 / 非绑定者 / 非绑定者及绑定者驯服生物 / 非绑定者驯服生物 /
 * 玩家驯服生物 / 非玩家驯服生物 / 非绑定者及非绑定者驯服生物 / 否）。
 * 绑定者相关模式按这台发射器自己的主人 UUID 判断。
 * 另外 {@code carrier_condition} 决定「哪些发射器」能承载：无条件（默认）/ 仅绑定 / 仅非绑定 / 无法承载。
 * 不允许的对象对这块顶面「不存在」：从上面落下来也会穿过去，移动时也不会被带着走
 * （见 {@link FullFunnyConfig#isCarryable(Entity, java.util.UUID, boolean)}）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherPlatform {

	/** 水平方向允许伸出顶面边缘多少格仍算「踩在上面」。 */
	private static final double EDGE_TOLERANCE = 0.15D;

	/** 竖直方向的判定余量（格）：上一刻/这一刻脚底与顶面的距离。 */
	private static final double VERTICAL_TOLERANCE = 0.30D;

	/**
	 * 「从上方落到顶面」的接住容差（格）。
	 * 第 37 轮曾收紧到 0.0，结果原地跳落地时 carry 已经断开、玩家脚底还差几厘米，
	 * 平台不接 ⇒ 直接穿过顶面。现在给 0.25 格：修正量仍然很小，但能可靠接住
	 * 服务端/客户端插值造成的落地误差。
	 */
	private static final double LANDING_CATCH_TOLERANCE = 0.25D;

	/** 搜索盒向下/向上扩多少（格）：向下要覆盖一 tick 的自由落体（终端速度约 3.9 格/刻）。 */
	private static final double SEARCH_BELOW = 4.0D;
	private static final double SEARCH_ABOVE = 2.5D;

	/**
	 * 场上所有「已加入服务端世界」的发射器（弱引用集合：实体被丢弃/卸载后自动释放，
	 * 不需要额外维护；每次遍历还会再判一次 {@code isAlive()} / {@code isBound()}）。
	 */
	private static final Set<WhirlwindLauncherEntity> LAUNCHERS =
			Collections.newSetFromMap(new WeakHashMap<>());
	/** 已经确认站在某台发射器顶面上的实体（UUID → 发射器 id）。 */
	private static final Map<UUID, Integer> SUPPORTED = new HashMap<>();

	private WhirlwindLauncherPlatform() {
	}

	/** 实体加入服务端世界时登记（由 {@link WhirlwindLauncherEntity#onAddedToLevel()} 调用）。 */
	static void register(WhirlwindLauncherEntity launcher) {
		LAUNCHERS.add(launcher);
	}

	/** 实体离开世界时注销。 */
	static void unregister(WhirlwindLauncherEntity launcher) {
		LAUNCHERS.remove(launcher);
		int id = launcher.getId();
		SUPPORTED.values().removeIf(value -> value == id);
	}

	/**
	 * <b>实体 tick 之前</b>把「已经站在顶面上 / 刚掉下去不到一格」的生物按回顶面。
	 *
	 * <p>原实现只在 {@link ServerTickEvent.Post} 兜底，实体先跑完重力与 AI 才轮到平台；
	 * 对卫道士这类每刻都被重力拉一下的生物，等 Post 时脚底已经低于顶面，若同时满足
	 * 「上一刻也在下面」就会被拒绝，看起来就是先掉下去、平台才判断。Pre 先把脚底钉住，
	 * 让顶面在整刻内都像方块一样有支撑。
	 */
	@SubscribeEvent
	public static void onServerTickPre(ServerTickEvent.Pre event) {
		if (LAUNCHERS.isEmpty()) {
			return;
		}
		for (WhirlwindLauncherEntity launcher : new ArrayList<>(LAUNCHERS)) {
			if (launcher.level() instanceof ServerLevel level && launcher.isAlive()) {
				preClampNearby(level, launcher);
			}
		}
	}

	private static void preClampNearby(ServerLevel level, WhirlwindLauncherEntity launcher) {
		AABB box = launcher.getBoundingBox();
		double top = box.maxY;
		AABB search = new AABB(
				box.minX - EDGE_TOLERANCE, top - SEARCH_BELOW, box.minZ - EDGE_TOLERANCE,
				box.maxX + EDGE_TOLERANCE, top + SEARCH_ABOVE, box.maxZ + EDGE_TOLERANCE);
		for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, search)) {
			if (entity instanceof Player || entity.isSpectator() || entity.isPassenger()) {
				continue;
			}
			UUID uuid = entity.getUUID();
			boolean supported = Integer.valueOf(launcher.getId()).equals(SUPPORTED.get(uuid));
			AABB entityBox = entity.getBoundingBox();
			boolean overlappingXZ = entityBox.maxX >= box.minX - EDGE_TOLERANCE
					&& entityBox.minX <= box.maxX + EDGE_TOLERANCE
					&& entityBox.maxZ >= box.minZ - EDGE_TOLERANCE
					&& entityBox.minZ <= box.maxZ + EDGE_TOLERANCE;
			if (!overlappingXZ) {
				if (supported) {
					SUPPORTED.remove(uuid);
				}
				continue;
			}
			double feet = entityBox.minY;
			boolean nearTop = feet >= top - 0.65D && feet <= top + LANDING_CATCH_TOLERANCE;
			if (!supported && !nearTop) {
				continue;
			}
			if (!FullFunnyConfig.isCarryable(entity, launcher.getOwnerUUID(), launcher.isBound())) {
				SUPPORTED.remove(uuid);
				continue;
			}
			if (supported && feet < top - SEARCH_BELOW) {
				SUPPORTED.remove(uuid);
				continue;
			}
			// 自己往上跳：不抢它的竖直速度；落下来后下一 tick 再接管。
			if (entity.getDeltaMovement().y > 1.0E-4D
					|| feet > top + LANDING_CATCH_TOLERANCE) {
				continue;
			}
			Vec3 velocity = entity.getDeltaMovement();
			moveSynced(entity, entity.getX(), top, entity.getZ());
			entity.setDeltaMovement(velocity.x, 0.0D, velocity.z);
			entity.setOnGround(true);
			entity.resetFallDistance();
			SUPPORTED.put(uuid, launcher.getId());
		}
	}

	@SubscribeEvent
	public static void onServerTick(ServerTickEvent.Post event) {
		if (LAUNCHERS.isEmpty()) {
			return;
		}
		// 复制一份再遍历：钳制过程中若有实体被移除 / 注销，不会 ConcurrentModificationException。
		for (WhirlwindLauncherEntity launcher : new ArrayList<>(LAUNCHERS)) {
			if (!(launcher.level() instanceof ServerLevel level) || !launcher.isAlive()) {
				continue;
			}
			clampNearby(level, launcher);
			bounceFallingBlocks(level, launcher);
		}
	}

	/**
	 * <b>★ 本轮：落到发射器上的方块实体（沙子 / 砾石 / 下落方块弹药…）一律被弹开。</b>
	 *
	 * <p>背景：发射器的碰撞对实体是关闭的（{@code canBeCollidedWith() = false}，
	 * 单向平台是自实现的，而且只接 {@link LivingEntity}），所以下落方块会直接
	 * <b>穿过机器</b>，然后在机器脚下的地面上落定 —— 落定那一格就是发射器自己
	 * 占用的空气格，方块「原地长在机器身上」，观感就是截图里那块卡在机器上的沙块。
	 *
	 * <p>做法：方块实体的碰撞箱与发射器（略微外扩）相交、且在往下掉 ⇒ 本刻就给
	 * 「向外 + 向上」的速度，把它从机器这一列甩出去，落到旁边的地面上。
	 * 弹开的瞬间播一声轻的石头碰撞音作为反馈。
	 */
	private static void bounceFallingBlocks(ServerLevel level, WhirlwindLauncherEntity launcher) {
		AABB box = launcher.getBoundingBox();
		AABB search = box.inflate(0.1D, 0.6D, 0.1D);
		for (FallingBlockEntity block : level.getEntitiesOfClass(FallingBlockEntity.class, search)) {
			Vec3 velocity = block.getDeltaMovement();
			if (velocity.y > 0.1D) {
				// 已经在往上飞（刚被弹过 / 被活塞弹起）：别再补一脚。
				continue;
			}
			double dx = block.getX() - launcher.getX();
			double dz = block.getZ() - launcher.getZ();
			double len = Math.hypot(dx, dz);
			if (len < 1.0E-3D) {
				// 正对机器正中（默认自射那一列就是格中心）：随机挑一个方向甩出去。
				double angle = level.getRandom().nextDouble() * Math.PI * 2.0D;
				dx = Math.cos(angle);
				dz = Math.sin(angle);
				len = 1.0D;
			}
			block.setDeltaMovement(dx / len * 0.45D, 0.4D, dz / len * 0.45D);
			block.resetFallDistance();
			level.playSound(null, block.getX(), block.getY(), block.getZ(),
					SoundEvents.STONE_HIT, SoundSource.BLOCKS, 0.4F, 1.2F);
		}
	}

	private static void clampNearby(ServerLevel level, WhirlwindLauncherEntity launcher) {
		AABB box = launcher.getBoundingBox();
		double top = box.maxY;
		AABB search = new AABB(
				box.minX - EDGE_TOLERANCE, top - SEARCH_BELOW, box.minZ - EDGE_TOLERANCE,
				box.maxX + EDGE_TOLERANCE, top + SEARCH_ABOVE, box.maxZ + EDGE_TOLERANCE);
		// 玩家不在 ServerLevel#getEntities() 里，必须显式遍历（与 carryStandingEntities 同一个坑）。
		// ServerLevel#players() 的静态类型是 List<ServerPlayer>，用 List<? extends Player> 接。
		List<? extends Player> players = level.players();
		for (int i = 0; i < players.size(); i++) {
			Player player = players.get(i);
			// ★ 飞行玩家直接脱离发射器；潜行玩家仍然被钳制（潜行+跳跃 = 竖直起跳）。
			if (player.getAbilities().flying) {
				continue;
			}
			// ★ 真实 ServerPlayer 由客户端权威，服务端不再 setPos（避免和客户端搬人拉扯）。
			//   FakePlayer 不是精确的 ServerPlayer 类，自检仍走服务端钳制。
			if (player.getClass() == ServerPlayer.class) {
				continue;
			}
			if (search.intersects(player.getBoundingBox())) {
				clamp(launcher, player);
			}
		}
		for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, search)) {
			if (!(entity instanceof Player)) {
				clamp(launcher, entity);
			}
		}
	}

	/**
	 * 对单个实体做单向平台钳制（供服务端 Post 事件与客户端 Post 事件共用）。
	 *
	 * <p>不是「站在上面」的实体一律不动；条件见类注释。
	 */
	/**
	 * 玩家按住 Shift 的连续刻数（按实体 id）。玩家第 35 轮要求：
	 * <b>按住 Shift 超过 4 tick 就掉下去</b>（主动脱离单向平台）。
	 * 每游戏刻只加一次，松手立即清零。
	 */
	private static final Map<Integer, long[]> SNEAK_HOLD = new HashMap<>();

	/**
	 * 玩家是否已经「按住 Shift 超过 4 tick」⇒ 应当从平台掉下去。
	 *
	 * <p>只在玩家身上生效；生物 / 非潜行玩家返回 false。同刻多次调用（多台发射器 /
	 * 服务端+客户端）只记一次，靠 {@link net.minecraft.world.level.Level#getGameTime()} 去重。
	 */
	public static void resetSneakHold(LivingEntity entity) {
		if (entity != null) {
			SNEAK_HOLD.remove(entity.getId());
		}
	}

	public static boolean isSneakDetached(LivingEntity entity) {
		if (!(entity instanceof Player player)) {
			return false;
		}
		if (!player.isShiftKeyDown()) {
			SNEAK_HOLD.remove(player.getId());
			return false;
		}
		long now = player.level().getGameTime();
		long[] state = SNEAK_HOLD.computeIfAbsent(player.getId(), key -> new long[] { now, 0L });
		if (state[0] != now) {
			state[0] = now;
			state[1]++;
		}
		return state[1] > 4L;
	}

	/**
	 * 对单个实体做单向平台钳制（供服务端 Post 事件与客户端 Post 事件共用）。
	 *
	 * <p>不是「站在上面」的实体一律不动；条件见类注释。
	 */
	public static void clamp(WhirlwindLauncherEntity launcher, Entity entity) {
		if (!(entity instanceof LivingEntity) || entity == launcher) {
			return;
		}
		// ★ 本次修复：<b>玩家弹药不算「站在顶面上」</b>。
		//   他被钉在驾驶位（脚底在顶面下方约 2 格），而 {@code yo}（上一刻脚底）此刻
		//   还留在顶面上 —— 上来那一下 {@code feet < top} 但 {@code oldFeet >= top}，
		//   正好命中下面「从上面落下来」那一条判据，于是每刻被 setPos 顶回顶面：
		//   相机被抬高 2.045 格、看出去只剩天空，玩家报的「再次把自己做弹药后不再面向发射口、
		//   相机位置不对」就是这一条（日志 {@code [wwl-platform] clamp ... delta=-2.0450}）。
		//   驾驶位由 {@code tickCapturedPlayer} / {@code pinToSeat} 独占，平台必须让开。
		if (launcher.isPlayerDrivenBy(entity)) {
			return;
		}
		// ★ 重写后的带人：只有「本 tick 真的由 carryRider 搬过」时才让平台退出。
		//   不能因为 isWindJumpCarryActive() 就整段退出 —— 落地前 carry 可能因为
		//   客户端触发者记录/高度差提前断开，这时平台必须能把人接住，否则原地跳
		//   落地会直接穿过顶面。
		if (launcher.wasCarriedThisTick(entity) || launcher.isTowDetached(entity)) {
			return;
		}
		// ★ 玩家第 35 轮：按住 Shift 超过 4 tick ⇒ 主动掉下去（不再被平台接住）。
		//   ★ 第 38 轮：自举 / 骑乘跳期间不生效 —— 跳跃时潜行被取消，玩家必须始终被带动。
		if (!launcher.isWindJumpCarryActive() && entity instanceof LivingEntity living && isSneakDetached(living)) {
			return;
		}
		// 飞行 / 旁观玩家直接脱离平台（潜行不再脱离：潜行+跳跃 = 竖直起跳，仍需被带动）。
		if (entity instanceof Player player
				&& (player.isSpectator() || player.getAbilities().flying)) {
			return;
		}
		// ★ 承载模式由 carryable_creatures 决定；承载方条件（绑定 / 未绑定）由 carrier_condition 决定。
		//   不在允许范围内的生物：这块顶面对它不存在（从上面落也会穿过去）。
		if (!FullFunnyConfig.isCarryable(entity, launcher.getOwnerUUID(), launcher.isBound())) {
			return;
		}
		if (!launcher.isAlive() || entity.isSpectator() || entity.isPassenger()) {
			return;
		}
		AABB box = launcher.getBoundingBox();
		double top = box.maxY;
		AABB entityBox = entity.getBoundingBox();
		if (entityBox.maxX < box.minX - EDGE_TOLERANCE || entityBox.minX > box.maxX + EDGE_TOLERANCE) {
			return;
		}
		if (entityBox.maxZ < box.minZ - EDGE_TOLERANCE || entityBox.minZ > box.maxZ + EDGE_TOLERANCE) {
			return;
		}
		double feet = entityBox.minY;
		double oldFeet = entity.yo;
		// ★ 修复「即将落地时莫名位移」：如果脚底已经在顶面下方，而且上一刻也在下方，
		//   说明玩家已经陷进去了，这时再 setPos 到 top 就是每 tick 把人往上吸。
		//   但如果是「上一刻还在顶面上方、这一 tick 快速下落穿过顶面」，必须允许接住
		//   （否则从上面跳/落到发射器上会直接穿过去）。
		if (feet < top - 1.0E-3D && oldFeet < top - 1.0E-3D) {
			return;
		}
		// 从下面 / 侧面来：上一刻脚底就在顶面以下 —— 直接穿过。
		if (oldFeet < top - VERTICAL_TOLERANCE) {
			return;
		}
		// 还在顶面上方很多（正在下落但还没到）：先不管。
		// ★ 第 37 轮：上方容差从 VERTICAL_TOLERANCE(0.3) 收紧到 0.05。
		//   原来玩家在顶面上方 0.28 格时就被直接 setPos 到顶面（日志 delta=0.2816），
		//   看起来就是「快落地时速度被瞬间篡改」。现在让他自然落到 0.05 格内再接住，
		//   和发射器同时落地，修正量只有几厘米。
		if (feet > top + LANDING_CATCH_TOLERANCE) {
			return;
		}
		// 向上运动（从下面跳上来 / 站在上面起跳）：直接穿过。
		if (entity.getDeltaMovement().y > 1.0E-4D) {
			return;
		}
		// 接住：放到顶面、竖直速度清零、清摔落距离。
		double beforeY = entity.getY();
		moveSynced(entity, entity.getX(), top, entity.getZ());
		// ★ 诊断（第 36 轮）：只记录「一次修正超过 0.2 格」的落地，用来定位
		//   「跳到发射器上抽搐 / 快落地速度被篡改」到底是哪一侧在拽位置。
		if (entity instanceof Player && Math.abs(beforeY - top) > 0.2D) {
			FullFunnyMod.LOGGER.info(
					"[wwl-platform] clamp player={} fromY={} toY={} top={} delta={} onGround={} windJump={} isClient={}",
					entity.getName().getString(), String.format("%.4f", beforeY), String.format("%.4f", top),
					String.format("%.4f", top), String.format("%.4f", beforeY - top),
					entity.onGround(), launcher.isWindJumpCarryActive(), entity.level().isClientSide());
		}
		Vec3 velocity = entity.getDeltaMovement();
		entity.setDeltaMovement(velocity.x, 0.0D, velocity.z);
		// 真正接住了：脚底在顶面上，设为 onGround。能走到这里说明竖直速度已经不大于 0，
		// 不存在“上升中 onGround=true”的橡皮筋问题。
		entity.setOnGround(true);
		entity.resetFallDistance();
	}

	/**
	 * 移动实体，并保证<b>服务端玩家</b>的区块登记跟着走。
	 *
	 * <p>直接 {@code setPos} 一个 {@link ServerPlayer} 是很危险的：位置变了，
	 * 但 {@code ChunkMap} 里「玩家 → 上一个区块」的登记（以及
	 * {@code DistanceManager#playersPerChunk}）没有同步更新，下一次玩家 move 包会在
	 * {@code ChunkMap#move → DistanceManager#removePlayer} 抛
	 * {@code NullPointerException: objectset is null}，之后客户端连区块都收不到，
	 * 永远停在「正在加载地形」。这里补一次 {@link ServerChunkCache#move(ServerPlayer)}，
	 * 让位置和登记一起更新。
	 */
	public static void moveSynced(Entity entity, double x, double y, double z) {
		entity.setPos(x, y, z);
		// FakePlayer（自检 / 某些模组的假玩家）没有在 ChunkMap 里登记过；
		// 对它调 ChunkMap#move 会在 DistanceManager#removePlayer 里 NPE
		// （objectset is null）。假玩家不需要区块登记，直接跳过。
		if (!entity.level().isClientSide() && entity instanceof ServerPlayer player
				&& !(player instanceof net.neoforged.neoforge.common.util.FakePlayer)) {
			// 26.1.2：ServerPlayer#serverLevel() 移除，ServerPlayer#level() 本身就返回 ServerLevel
			player.level().getChunkSource().move(player);
		}
	}
}
