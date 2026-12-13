package full_funny.entity;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器」的拴绳绑定：<b>手持拴绳（{@link Items#LEAD}）右键该实体</b>即可让它跟着你走。
 *
 * <h2>玩家规格的逐条落地</h2>
 * <table border="1">
 *   <caption>手持拴绳右键一个旋风发射器</caption>
 *   <tr><th>情形</th><th>结果</th></tr>
 *   <tr><td>它<b>没有</b>被绑定</td><td>绑定给这名玩家：开始发光 + 开始受重力 + 跟着他走</td></tr>
 *   <tr><td>它<b>已经</b>绑给这名玩家</td><td><b>解除绑定</b>（不再发光、重新无视重力、停住不动）</td></tr>
 *   <tr><td>它绑给了<b>别人</b></td><td>不会抢：什么也不做（避免两个玩家互相把对方的发射器解绑）</td></tr>
 *   <tr><td>这名玩家<b>另外</b>已经绑了别的发射器</td><td>先把旧的那个解绑，再让<b>这一个</b>跟 —— 即「一个玩家同时只能绑定一个旋风发射器」</td></tr>
 *   <tr><td>手里拿的<b>不是</b>拴绳</td><td>完全不管，交给原版与其它模组（含本实体自己的潜行交互）</td></tr>
 *   <tr><td><b>潜行</b> + 手持拴绳</td><td>不管，保留「潜行 + 右键 = 转向」的手感</td></tr>
 * </table>
 *
 * <h2>为什么用事件而不是覆盖 {@code Entity#interact}</h2>
 * 本实体已经覆盖了 {@code interact}，但那里面的语义是「潜行 + 右键」这一套
 * （潜行 + 右键 = 转向，见
 * {@link WhirlwindLauncherEntity#interact}；镐子回收已经改成左键，见
 * {@code WhirlwindLauncherRetract}）。把拴绳逻辑塞进去会让那个方法的
 * 分支表变成四层，而且「手持拴绳」这件事本质上是<b>玩家与实体的交互</b>，
 * NeoForge 已经有一条专门的事件：{@link PlayerInteractEvent.EntityInteract}，
 * 它在 {@code Entity#interact} 之前 post，两端都会触发（见该事件的类注释）。
 * 也正因为两端都会触发，本类<b>只在服务端改世界</b>，客户端只负责返回结果。
 *
 * <h2>为什么必须调用 {@code setCanceled(true)}</h2>
 * {@code EntityInteract} 是 {@code ICancellableEvent}：不取消的话原版会继续调用
 * {@code Entity#interact} 与 {@code Item#interactLivingEntity}。
 * 对「拴绳」这个具体情形，继续走下去会出现两件我们不想要的事：
 * <ol>
 *   <li>{@link net.minecraft.world.entity.Mob} 之外的原版路径里，拴绳还有一个
 *       {@code LeadItem} 的附着逻辑（1.21.1 里 {@code Leashable} 接口那一套）；
 *       本实体不实现 {@code Leashable}，让它继续走只会在某些分支上产生无意义的调用；</li>
 *   <li>更重要的是<b>语义</b>：玩家明确要求「右键 = 跟随绑定 / 解绑」，
 *       所以这一次右键的归属是确定的，不该再被别的交互顺手接管
 *       （这一点和 {@link WhirlwindLauncherPlacement} 里
 *       {@code cancelWithResult} 的理由完全一样）。</li>
 * </ol>
 * 取消时把 {@code cancellationResult} 设成
 * {@link InteractionResult#sidedSuccess(boolean)}：两端都认为「这次交互成功了」，
 * 于是手臂会摆动、且不会继续尝试后续交互；同时它<b>不是</b>
 * {@code InteractionResult#SUCCESS} 那一个「通用成功」，所以客户端不会额外做
 * {@code RightClickItem} 的回退。
 *
 * <h2>为什么手里不是拴绳时连「不取消」都要小心</h2>
 * 本类在 {@link #onEntityInteract} 的第一句就把非拴绳的情形全部 {@code return} 掉，
 * 一行都不碰事件状态。这是刻意的：本实体周围的交互本来就不少
 * （潜行轮换朝向 / 镐子左键回收 / <b>「打开 GUI」</b> / 放置逻辑的取消），
 * 任何「顺手取消一下」都会破坏它们。
 *
 * <p><b>★ 本单新增（打开 GUI）带来的一个交叉点</b>：「取消」在这里会<b>连
 * 后续的 {@code Entity#interact} 一起跳过</b> —— NeoForge 的
 * {@code CommonHooks.onInteractEntity} 在被取消时直接返回 cancellation result，
 * {@code Player#interactOn} 头一句就是 {@code if (cancelResult != null) return cancelResult;}
 * （{@code Player.java:1058-1059}）。所以：
 * <ul>
 *   <li><b>手里是拴绳</b>（主手、不潜行）⇒ 本类一定会取消（{@code changed} 为 false
 *       时回的是 {@code PASS}，但<b>照样取消</b>）⇒ {@code interact} 根本不会被调用
 *       ⇒ <b>拿拴绳右键不会弹 GUI</b>；</li>
 *   <li><b>手里不是拴绳</b> ⇒ 本类放行，右键会走到
 *       {@link WhirlwindLauncherEntity#interact}，由那边的
 *       {@code hasLauncherRightClickEffect} 决定「这个物品是不是特殊物品 ⇒ 不弹 GUI」。
 *       两条通路各管一半，没有重叠也没有缝。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherBind {

	private WhirlwindLauncherBind() {
	}

	@SubscribeEvent
	public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
		// 只认主手：副手拿着拴绳右键不应该触发（原版的双持交互会各 post 一次，
		// 只处理主手可以避免同一次右键被处理两遍）。
		if (event.getHand() != InteractionHand.MAIN_HAND) {
			return;
		}
		if (!(event.getTarget() instanceof WhirlwindLauncherEntity launcher)) {
			return;
		}
		Player player = event.getEntity();
		ItemStack held = event.getItemStack();
		if (held.isEmpty() || !held.is(Items.LEAD)) {
			// 手里不是拴绳 → 完全放行（原版、其它模组、以及本实体自己的潜行交互照旧）
			return;
		}
		// 潜行时不接管：潜行 + 右键在这个实体上已经有明确含义（轮换朝向）,
		// 而「蹲下拿拴绳点一下」是很常见的误触姿势。
		if (player.isShiftKeyDown()) {
			return;
		}

		if (event.getLevel().isClientSide()) {
			// 客户端只回答「这次交互归我」，不改任何状态（改状态会让两端不一致）
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
			return;
		}

		boolean changed = handleLeadRightClick(launcher, player, held);
		event.setCancellationResult(changed ? InteractionResult.SUCCESS : InteractionResult.PASS);
		event.setCanceled(true);
	}

	/**
	 * 服务端的实际处理。返回「这次右键是不是被我们消费掉了」。
	 *
	 * @return {@code true} = 发生了绑定或解绑（要扣一根拴绳 / 要摆手臂）；
	 *         {@code false} = 什么都没做（例如它绑给了别人）
	 */
	private static boolean handleLeadRightClick(WhirlwindLauncherEntity launcher, Player player, ItemStack held) {
		java.util.UUID playerId = player.getUUID();
		java.util.UUID ownerId = launcher.getOwnerUUID();

		// ---- 情形 1：本来就绑给了别人 → 不抢，也不扣物品 ----
		if (ownerId != null && !ownerId.equals(playerId)) {
			return false;
		}

		// ---- 情形 2：已经绑给了自己 → 解除绑定（玩家要求：再右击一次就解绑）----
		if (ownerId != null) {
			launcher.unbind();
			FullFunnyMod.LOGGER.info("[whirlwind_launcher] unbind: entity={} owner={} (再次右键解绑)",
					launcher.getId(), player.getGameProfile().name());
			return true;
		}

		// ---- 情形 3：本来没绑定 → 先解绑这名玩家名下的旧发射器，再绑这一个 ----
		unbindOtherLaunchersOf(player);
		boolean bound = launcher.bindTo(player);
		if (bound) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] bind: entity={} at ({}, {}, {}) owner={} team={} glowing={} gravity={}",
					launcher.getId(),
					(int) Math.floor(launcher.getX()), (int) Math.floor(launcher.getY()), (int) Math.floor(launcher.getZ()),
					player.getGameProfile().name(),
					launcher.getTeam() == null ? "(none)" : launcher.getTeam().getName(),
					launcher.isCurrentlyGlowing(), !launcher.isNoGravity());
			// 消耗一根拴绳（创造模式不消耗）——与放置逻辑里的
			// 「生成成功才扣物品」保持同一套规则：绑定没成立就不会走到这里。
			if (!player.hasInfiniteMaterials()) {
				held.shrink(1);
			}
		}
		return bound;
	}

	/**
	 * 把「这名玩家名下、但不是这个实体」的发射器全部解绑。
	 *
	 * <p>这就是玩家规格里的「右键新的旋风发射器时，旧的那个解绑」——
	 * 用「一个玩家同时只能绑定一个旋风发射器」这条更强的规则来实现它，
	 * 于是「右键同一个解绑」与「右键别的换绑」是两条自然的结果，不需要额外记状态。
	 *
	 * <p>★ 本轮起它只是 {@link #unbindBoundTo} 的一层薄包装：放置带绑定属性的物品时
	 * （{@code WhirlwindLauncherPlacement}）也要用同一套「解绑旧的那台」，
	 * 而那边手里没有 {@code Player}、只有新实体的 owner UUID。
	 */
	private static void unbindOtherLaunchersOf(Player player) {
		unbindBoundTo(player.getUUID(), player, "换绑到新的发射器");
	}

	/**
	 * <b>★ 本轮新增：把「{@code ownerId} 名下、但不是 {@code context} 这台」的发射器全部解绑。</b>
	 *
	 * <p>玩家原话：「<i>保存绑定属性放置时，旧的绑定旋风发射器会直接解绑</i>」——
	 * 也就是「一个玩家同时只能有一台绑定的旋风发射器」这条既有规则，必须在<b>放置</b>
	 * 这条路上也成立：手里那个物品带着 {@code BoundOwner}，放下来就是「已绑定」，
	 * 此时旧的那台必须当场解绑，否则会出现两只同时跟着同一个人走。
	 *
	 * <p>扫描方式与绑定那条路完全一致（理由见下）：用 {@link MinecraftServer#getAllLevels()}
	 * 逐维度按超大 AABB 查询，查询盒取 {@code ±30000}（远大于任何加载区块半径），
	 * 所以实际上等于「该维度已加载的全部实体」。
	 *
	 * @param ownerId 主人 UUID（从物品里的 {@code BoundOwner} 读出来的那个）
	 * @param context 用来拿 {@code level()/getServer()} 的载体，<b>同时</b>被排除在解绑名单外
	 *                （放置那条路上传的是<b>还没进世界</b>的新实体；绑定那条路上传的是玩家）
	 * @param reason  日志里说明「为什么解绑」
	 * @return 真的被解绑了几台
	 */
	public static int unbindBoundTo(java.util.UUID ownerId, net.minecraft.world.entity.Entity context, String reason) {
		if (ownerId == null || !(context.level() instanceof ServerLevel)) {
			return 0;
		}
		MinecraftServer server = context.level().getServer();
		if (server == null) {
			return 0;
		}
		// 先收集再解绑：解绑会改计分板队伍、进而可能改动实体列表相关的状态，
		// 在遍历过程中直接改容易踩并发修改。
		List<WhirlwindLauncherEntity> stale = new ArrayList<>();
		for (ServerLevel level : server.getAllLevels()) {
			net.minecraft.world.phys.AABB all = new net.minecraft.world.phys.AABB(
					// 26.1.2：Level#getMinBuildHeight/getMaxBuildHeight 更名为 getMinY/getMaxY
					-30000000.0D, level.getMinY(), -30000000.0D,
					30000000.0D, level.getMaxY(), 30000000.0D);
			for (WhirlwindLauncherEntity other : level.getEntitiesOfClass(WhirlwindLauncherEntity.class, all)) {
				if (ownerId.equals(other.getOwnerUUID()) && other != context) {
					stale.add(other);
				}
			}
		}
		for (WhirlwindLauncherEntity other : stale) {
			other.unbind();
			FullFunnyMod.LOGGER.info("[whirlwind_launcher] unbind: entity={} owner={} ({})",
					other.getId(), ownerId, reason);
		}
		return stale.size();
	}

	// ------------------------------------------------------------------
	// 启动期自检（本环境没有图形界面，把「跟随参数」的结论钉进日志）
	// ------------------------------------------------------------------

	/**
	* 专用服务端/客户端启动完成后打一组自检结论。
	*
	* <p>它检查的是<b>常量之间的关系</b>，不依赖任何实体实例，所以在
	* {@code runServer} 的日志里就能证明这套参数是自洽的：
	* <ol>
	*   <li>三档距离必须严格递增：{@code 停 ≤ 走 ≤ 跳}；</li>
	*   <li>「大跳可达距离」是否与 13.5 格这一个门槛匹配 ——
	*       用抛物线公式反推「初速上限 1.4、45° 仰角、平地」时的水平射程，
	*       和玩家规格的 13.5 对照（这是本单唯一一个「不是逐字照抄原版」的参数，
	*       所以值得在日志里给出它的物理含义）；</li>
	*   <li>「寻路范围上限」与「恢复距离」的滞回关系：13.5 之外停止寻路、
	*       12.5 以内恢复（本单按玩家反馈新增，见
	*       {@link WhirlwindLauncherEntity#FOLLOW_LEASH_RANGE} /
	*       {@link WhirlwindLauncherEntity#FOLLOW_RESUME_RANGE}）；</li>
	*   <li>原版颜色里 {@link WhirlwindLauncherEntity#TEAM_COLOR_FORMATTING} 与
	*       {@link WhirlwindLauncherEntity#DEFAULT_TEAM_COLOR} 的关系（说明为什么轮廓色要覆盖
	*       {@code getTeamColor()} 而不是靠队伍色）。</li>
	* </ol>
	*/
	@SubscribeEvent
	public static void onServerStarted(net.neoforged.neoforge.event.server.ServerStartedEvent event) {
		double walk = WhirlwindLauncherEntity.FOLLOW_WALK_RANGE;
		double jump = WhirlwindLauncherEntity.FOLLOW_JUMP_RANGE;
		double stop = WhirlwindLauncherEntity.FOLLOW_STOP_RANGE;
		boolean ordered = stop < walk && walk < jump;
		double leash = WhirlwindLauncherEntity.FOLLOW_LEASH_RANGE;
		double resume = WhirlwindLauncherEntity.FOLLOW_RESUME_RANGE;
		boolean hysteresis = resume < leash;
		double g = WhirlwindLauncherEntity.GRAVITY;
		float v = WhirlwindLauncherEntity.MAX_JUMP_VELOCITY;
		// 平地 45° 的水平射程（v²·sin(2θ)/g，原版公式里那句 scale(0.95) 的收尾忽略不计）
		double range45 = v * v * Math.sin(Math.toRadians(90.0D)) / g;
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] follow self-check: stop={} walk={} jump={} 格 (严格递增={}) | "
						+ "寻路范围上限={} 格（超过即完全停止寻路：水平速度清零 / 不再大跳 / 移动动画停，"
						+ "但重力与碰撞照旧），恢复距离={} 格 (滞回={}) | "
						+ "gravity={} maxJumpVelocity={} ⇒ 平地45°射程≈{} 格 | "
						+ "团队近似色={} 而轮廓精确色=#{}{}（轮廓走 Entity#getTeamColor 覆盖，"
						+ "不走 PlayerTeam#getColor —— 后者只有 16 个 ChatFormatting 固定色）",
				stop, walk, jump, ordered,
				leash, resume, hysteresis,
				g, v, String.format("%.2f", range45),
				WhirlwindLauncherEntity.TEAM_COLOR_FORMATTING,
				String.format("%06X", WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR),
				(ordered && hysteresis) ? "" : "  ★★ 距离门槛顺序不对！");

		// ---- ★ 本次修复：爬坑跳（「掉坑里跳不出来」）的物理自洽性 ----
		// 与 WhirlwindLauncherEntity#tryClimbJump 里那段「离散顶点校正」逐字同一套算法。
		// 对 1 / 2 / 3 格台面各算一遍，于是日志里能同时看到「竖直初速、离散顶点、
		// 脚底高于台面的窗口刻数」—— 窗口就是水平那一份真的横移得出去的时间，
		// 它必须 ≥ 5 刻（依据见 CLIMB_JUMP_LANDING_MAX_DISTANCE 的注释）。
		double maxRise = WhirlwindLauncherEntity.CLIMB_JUMP_MAX_RISE;
		double clearance = WhirlwindLauncherEntity.CLIMB_JUMP_CLEARANCE;
		StringBuilder climb = new StringBuilder();
		boolean climbOk = true;
		for (double rise = 1.0D; rise <= maxRise + 1.0E-6D; rise += 1.0D) {
			double cvy = Math.sqrt(2.0D * g * (rise + clearance));
			while (cvy < (double) v
					&& WhirlwindLauncherEntity.jumpApexHeight(cvy) < rise + clearance) {
				cvy = Math.min((double) v, cvy + 0.02D);
			}
			double apex = WhirlwindLauncherEntity.jumpApexHeight(cvy);
			int window = 0;
			for (int k = 1; k <= 40; k++) {
				// 与 jumpApexHeight 同一个离散式：第 k 刻移动后的累计高度
				if (k * cvy - g * k * (k + 1) / 2.0D >= rise) {
					window++;
				}
			}
			boolean ok = cvy <= (double) v && apex >= rise + clearance && window >= 5;
			climbOk = climbOk && ok;
			climb.append(String.format(" | %.0f格: vy=%.3f 顶点=%.3f 窗口=%d刻%s",
					rise, cvy, apex, window, ok ? "" : " ★★ 不达标"));
		}
		boolean pathOk = WhirlwindLauncherEntity.CLIMB_JUMP_PATH_MAX_RISE <= maxRise;
		boolean distanceOk = WhirlwindLauncherEntity.CLIMB_JUMP_LANDING_MAX_DISTANCE > 0.5D
				&& WhirlwindLauncherEntity.CLIMB_JUMP_LANDING_MAX_DISTANCE <= 1.5D;
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] climb-jump self-check: 台面高差上限={} 格"
						+ "（沿路径走那一档={} 格，≤ 上限={}）| 落点中心上限={} 格（合理={}）| "
						+ "净空={} 格、水平下限={} 格/刻{}",
				maxRise, WhirlwindLauncherEntity.CLIMB_JUMP_PATH_MAX_RISE, pathOk,
				WhirlwindLauncherEntity.CLIMB_JUMP_LANDING_MAX_DISTANCE, distanceOk,
				clearance, WhirlwindLauncherEntity.CLIMB_JUMP_MIN_HORIZONTAL,
				climb.toString() + ((climbOk && pathOk && distanceOk)
						? "" : " ★★ 爬坑跳参数不自洽！"));

		// ---- ★ 本次修复：上岸跳（玩家报「在水上悬浮的发射器不会上岸」）的物理自洽性 ----
		// 与 WhirlwindLauncherEntity#tryBankJump 共用同一个解算函数 solveBankJump()，
		// 再用同一个「够得着」判据 bankJumpReach() 检查四档代表性地形：
		//   0.111 = 河滩（本次修复新增，旧门槛 0.6 把它滤掉了 ⇒ 明明贴着岸却上不去）
		//   1.111 / 2.111 / 3.111 = 高一 / 两 / 三格的岸（原有档位，必须保持能跳上去）
		// 落点中心距离取「贴着岸壁」时的值 1/2/3/4 格（岸越高，第一个可站立的格离它越远）。
		// 每一档都算两遍：从水面起跳、以及从「允许的最深入水」起跳
		// （后者直接验证 BANK_JUMP_MAX_START_DEPTH 这个新门槛不会把这一跳挤到够不着）。
		double bankMinRise = WhirlwindLauncherEntity.BANK_MIN_RISE;
		double bankTargetMin = WhirlwindLauncherEntity.BANK_TARGET_MIN_ABOVE_SURFACE;
		double startDepth = WhirlwindLauncherEntity.BANK_JUMP_MAX_START_DEPTH;
		double bankSlack = WhirlwindLauncherEntity.BANK_JUMP_REACH_SLACK;
		StringBuilder bank = new StringBuilder();
		boolean bankOk = true;
		for (int step = 0; step <= 3; step++) {
			double rise = 0.1111111111111111D + step;
			double distance = 1.0D + step;
			double[] sol = WhirlwindLauncherEntity.solveBankJump(rise, distance);
			double reachSurface = WhirlwindLauncherEntity.bankJumpReach(rise, sol[0], sol[1]);
			double reachDepth =
					WhirlwindLauncherEntity.bankJumpReach(rise + startDepth, sol[0], sol[1]);
			boolean ok = sol[0] <= (double) v
					&& distance <= reachSurface + bankSlack && distance <= reachDepth + bankSlack;
			bankOk = bankOk && ok;
			bank.append(String.format(" | %.3f格(落点%.1f格): vy=%.3f v水平=%.3f 够得着=%.2f/%.2f格%s",
					rise, distance, sol[0], sol[1], reachSurface, reachDepth,
					ok ? "" : " ★★ 够不着"));
		}
		// 门槛之间的自洽：河滩（0.111）必须同时通过「岸顶门槛」与「目标在岸上门槛」，
		// 而且起跳深度门槛不能大于一个方块（否则它会在明显还算「沉在水里」时起跳）。
		boolean bankThresholdsOk = bankMinRise > 0.0D && bankMinRise < 0.1111111111111111D
				&& bankTargetMin > 0.0D && bankTargetMin <= bankMinRise
				&& startDepth > 0.0D && startDepth < 0.5D;
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] bank-jump self-check: 岸顶门槛={} 格（河滩 0.111 已覆盖={}）| "
						+ "「目标在岸上」门槛={} 格 | 起跳最大入水深度={} 格（门槛自洽={}）{}",
				bankMinRise, bankMinRise < 0.1111111111111111D, bankTargetMin, startDepth,
				bankThresholdsOk,
				bank.toString() + ((bankOk && bankThresholdsOk) ? "" : " ★★ 上岸跳参数不自洽！"));
	}
}
