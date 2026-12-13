package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
// 26.1.2：客户端 → 服务端的发包入口挪到了 client.network.ClientPacketDistributor。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.event.entity.living.LivingEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.network.LauncherMountJumpMessage;

/**
 * <b>★ 本单第 2 条：玩家站在「绑定自己的」旋风发射器头顶按跳跃时，
 * 取消玩家自己的跳跃，改成发射器大跳。</b>
 *
 * <h3>触发方式：<b>跳跃键「按下的那一下」</b>（边沿触发）</h3>
 * <p>玩家要求：<i>「只要检测到空格按下就立刻触发，没有冷却；按住空格不应该连跳」</i>。
 * 所以这里<b>不再</b>用 {@code LivingJumpEvent} 当触发点，改成每刻在
 * {@link ClientTickEvent.Post}（= 本地玩家自己的 tick 跑完之后）轮询
 * {@code options.keyJump.isDown()}，只在「上一刻没按、这一刻按下」时发一次请求。
 *
 * <p>为什么必须这样做：原版 {@code LivingEntity#aiStep} 在<b>按住</b>跳跃键时会
 * 每 {@code noJumpDelay = 10} 刻就 {@code jumpFromGround()} 一次（原版的连跳）。
 * 旧实现把请求发在 {@code LivingJumpEvent} 里，于是「一直按着空格」会每 10 刻
 * 就触发一次发射器大跳 —— 落地那一刻如果玩家的 10 刻节奏正好走到，就表现为
 * 「落地同一瞬间又弹起来」。改成按键边沿之后：按住 = 一次起跳，想再跳必须松手重按。
 *
 * <p><b>★ 本次调整：上到顶面的那一次跳跃不再自动带人。</b>
 * 从地面跳上发射器头顶只负责「上去」；落地后必须松手、再按第二次，
 * 才会触发发射器起跳并把玩家顶在头顶一起走。
 *
 * <h3>为什么还要钩 {@code LivingJumpEvent}</h3>
 * <p>玩家跳跃走 {@code LivingEntity#aiStep} → {@code jumpFromGround()}，而
 * {@code CommonHooks.onLivingJump(...)}（= {@link LivingEvent.LivingJumpEvent}）
 * 就在 {@code jumpFromGround()} 的<b>最后</b>、把竖直速度写进
 * {@code deltaMovement} 之后触发。所以在这个事件里把 {@code deltaMovement.y}
 * 清零，本刻后续的 {@code travel} / {@code move} 就没有向上的速度了 ——
 * 视觉与位移上「玩家没有跳」，但起跳统计 / 饥饿消耗仍由原版 {@code Player#jumpFromGround}
 * 走完（那两行在事件之后，属于原版行为，本类不拦）。
 * 这一步与触发解耦：按住空格时原版仍会自己跳，那些跳全部抹掉（人不会在发射器顶上蹦），
 * 但<b>不会</b>因此再发请求。
 *
 * <h3>为什么还要发网络包</h3>
 * 服务端的 {@code ServerPlayer} <b>不会</b>收到「跳跃」这个输入
 * （{@code setPlayerInput} 只在 {@code isPassenger()} 时写 {@code jumping}），
 * 所以 {@code LivingJumpEvent} 在服务端对普通玩家不触发。发射器的大跳是
 * 服务端权威的，只能由客户端显式通知（{@link LauncherMountJumpMessage}）。
 *
 * <h3>触发条件</h3>
 * <ul>
 *   <li>必须是<b>本地玩家</b>（{@code LocalPlayer}）—— 别人的跳跃由他们自己的客户端处理；</li>
 *   <li>脚下必须有一台 {@code isPlayerStandingOnTop} 的发射器；</li>
 *   <li>那台发射器必须<b>绑定在这个玩家名下</b>（{@code getOwnerUUID()}；
 *       客户端的 {@code getOwner()} 只在服务端有效，见那个方法）。</li>
 * </ul>
 * 不满足时什么都不做（玩家的普通跳跃照旧）。
 *
 * <p>只在物理客户端加载（{@code value = Dist.CLIENT}），专用服务端不会碰客户端类。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherMountJump {

	/**
	 * 搜索「玩家脚下那台发射器」时给玩家碰撞箱加的余量（格）——
	 * 与 {@code WhirlwindLauncherCarriedBob} 保持同一组数值：
	 * 水平 0.35（玩家 0.6 宽、发射器 1.0 宽，站在边缘时只相切）、竖直 0.5（脚底与顶面相切）。
	 */
	private static final double SEARCH_INFLATE_XZ = 0.35D;

	private static final double SEARCH_INFLATE_Y = 0.5D;

	/** 上一刻跳跃键是否按下。用来把「按住」变成「只在按下的那一下触发」（边沿触发）。 */
	private static boolean jumpKeyDownLastTick;

	/**
	 * 本次「按下」是否已经发过请求。
	 * <p>同一刻里 {@link #onLivingJump} 与 {@link #onClientTick} 都可能走到，
	 * 这个标记保证一次按键只发一个包。松手时清掉 —— 松手重按才算新的一次。
	 */
	private static boolean requestSentForThisPress;

	/**
	 * 第 28 轮：mayfly（创造 / /fly）玩家上一次「跳跃键按下」的客户端 tick。
	 *
	 * <p>用来区分单击与双击：单击 = 发射器骑乘跳（要带动）；7 刻内第二次按下 = 原版双击切飞行
	 * （不拦截、不请求、抹跳跃也放行）。{@code -1} = 还没按过。
	 */
	private static long lastMayflyJumpPressTick = -1L;

	/** 双击判定的窗口（刻），与原版创造飞行双击窗口一致（{@code jumpTriggerTime = 7}）。 */
	private static final int DOUBLE_TAP_TICKS = 7;

	private WhirlwindLauncherMountJump() {
	}

	/**
	 * <b>唯一触发点</b>：每刻检查跳跃键，只在「上一刻没按 → 这一刻按下」时触发一次。
	 *
	 * <p>放在 {@link ClientTickEvent.Post}：本地玩家自己的 tick（含 {@code aiStep} /
	 * {@code jumpFromGround}）已经跑完，所以这里清零竖直速度不会又被原版写回去；
	 * 也保证与 {@link #onLivingJump} 的取消在同一刻内完成。
	 */
	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.options == null) {
			// 不在世界里（或正在退出）：把状态清干净，免得下次进世界带着上一次的按键状态。
			jumpKeyDownLastTick = false;
			requestSentForThisPress = false;
			return;
		}
		boolean down = mc.options.keyJump.isDown();
		if (!down) {
			// ★ 松手：允许「下一次按下」重新触发。这就是「按住空格不会连跳」的那一句。
			requestSentForThisPress = false;
		}
		boolean pressed = down && !jumpKeyDownLastTick;
		jumpKeyDownLastTick = down;
		if (!down || player.isSpectator()) {
			return;
		}
		if (!pressed) {
			// ★ 本次修复：按住空格落地不再自动补跳。
			//   上到发射器头顶的第一次跳跃（从地面跳上去的那一次）只负责上去；
			//   必须松手、再按第二次，才会触发射器带人起跳。
			return;
		}
		// ★ 玩家第 28 轮：创造（mayfly）玩家单击空格仍要触发发射器骑乘跳 / 被带动；
		//   只有「双击」（7 刻内第二次按下）才让位给原版切飞行，并在起飞后脱离。
		//   已经处于飞行状态则完全不触发。
		if (player.getAbilities().flying) {
			return;
		}
		boolean mayfly = player.getAbilities().mayfly;
		if (mayfly) {
			long now = player.level().getGameTime();
			if (lastMayflyJumpPressTick >= 0L && now - lastMayflyJumpPressTick <= DOUBLE_TAP_TICKS) {
				// 双击：不请求发射器、不抹跳跃，交给原版切飞行。
				lastMayflyJumpPressTick = now;
				return;
			}
			lastMayflyJumpPressTick = now;
		}
		requestJump(player);
	}

	/**
	 * 发出「让发射器起跳」的请求（一次按下最多一次）。
	 *
	 * <p>方向 / 落点由服务端按玩家视线与位置现算；服务端会重新做全部校验
	 * （是否绑定、是否真的站在顶上、发射器自己是否在地面上 / 是否已经在跳），
	 * 这里的包只是「我按下了跳跃键」这一条输入。
	 */
	private static void requestJump(LocalPlayer player) {
		if (requestSentForThisPress) {
			return;
		}
		WhirlwindLauncherEntity launcher = findLauncherUnder(player);
		if (launcher == null || !isSettledOnTop(player, launcher)) {
			// 必须真的已经站到顶面上（不是还在往顶上落的那几刻）再按第二次跳。
			return;
		}
		requestSentForThisPress = true;
		cancelOwnJump(player);
		// ★ 给客户端一个 20 刻的自举宽限：服务端设置 DATA_WIND_JUMP_AGE 的包还没回来时，
		//   客户端也先按自举骑乘搬人，否则这一两刻会按普通 0.35 / 0.15 判据把人漏掉。
		launcher.hintClientWindJump(player);
		ClientPacketDistributor.sendToServer(new LauncherMountJumpMessage(launcher.getId()));
	}

	/**
	 * 玩家是不是已经<b>落到</b>顶面上，而不是还在往顶上落。
	 *
	 * <p>不能只看 {@code player.onGround()}：跟随时发射器本身在移动，玩家由
	 * {@code carryStandingEntities} 搬着走，原版 {@code onGround} 可能暂时是 false。
	 * 所以再认一次「脚底贴住顶面且竖直速度不再向上」。
	 */
	private static boolean isSettledOnTop(LocalPlayer player, WhirlwindLauncherEntity launcher) {
		if (player.onGround()) {
			return true;
		}
		double feet = player.getBoundingBox().minY;
		double top = launcher.getBoundingBox().maxY;
		return Math.abs(feet - top) <= 0.06D && player.getDeltaMovement().y <= 0.0D;
	}

	/**
	 * 抹掉玩家自己的跳跃：只清竖直那一份，水平动量保留（玩家可能正边走边按跳）。
	 *
	 * <p>与「触发」解耦：按住空格时原版每 10 刻自己跳的那几次也走 {@link #onLivingJump}，
	 * 这里一律抹掉，人在发射器顶上就不会自己蹦。
	 */
	@SubscribeEvent
	public static void onLivingJump(LivingEvent.LivingJumpEvent event) {
		if (!(event.getEntity() instanceof LocalPlayer player)) {
			return;
		}
		// 有飞行能力的玩家：双击时放行（不抹跳跃），否则原版双击飞行永远切不出来。
		// 注意这里的时间基准：第一次按下到第二次按下在 7 刻内 ⇒ 认为是双击。
		if (player.getAbilities().flying) {
			return;
		}
		if (player.getAbilities().mayfly && lastMayflyJumpPressTick >= 0L
				&& player.level().getGameTime() - lastMayflyJumpPressTick <= DOUBLE_TAP_TICKS) {
			return;
		}
		if (findLauncherUnder(player) == null) {
			// 不在顶面上：如果正贴着发射器起跳，给一点额外上冲，让玩家能直接跳上 1.375 格高的顶面。
			boostJumpOntoLauncher(player);
			return;
		}
		cancelOwnJump(player);
	}

	/** 普通跳跃贴着发射器时补一点竖直初速，使跳跃高度足以落到顶面。 */
	private static void boostJumpOntoLauncher(LocalPlayer player) {
		AABB search = player.getBoundingBox().inflate(2.5D);
		for (WhirlwindLauncherEntity launcher : player.level()
				.getEntitiesOfClass(WhirlwindLauncherEntity.class, search)) {
			AABB box = launcher.getBoundingBox();
			if (!box.inflate(0.35D).intersects(player.getBoundingBox())) {
				continue;
			}
			if (player.getY() >= box.maxY - 0.05D) {
				continue;
			}
			Vec3 velocity = player.getDeltaMovement();
			player.setDeltaMovement(velocity.x, velocity.y + 0.06D, velocity.z);
			return;
		}
	}

	private static void cancelOwnJump(LocalPlayer player) {
		Vec3 velocity = player.getDeltaMovement();
		if (velocity.y > 0.0D) {
			player.setDeltaMovement(velocity.x, 0.0D, velocity.z);
		}
	}

	/**
	 * 找出「{@code player} 此刻站在其顶面上」的那台发射器。
	 *
	 * <p>骑乘跳仍然要求发射器绑定在这名玩家名下；同时还要通过
	 * {@link FullFunnyConfig#isCarryable(net.minecraft.world.entity.Entity, java.util.UUID, boolean)}
	 * 的承载模式与承载方条件。
	 * 客户端不能用 {@code getOwner()}（服务端才查玩家列表），所以这里用同步的 owner UUID。
	 */
	private static WhirlwindLauncherEntity findLauncherUnder(Player player) {
		AABB search = player.getBoundingBox().inflate(SEARCH_INFLATE_XZ, SEARCH_INFLATE_Y, SEARCH_INFLATE_XZ);
		for (WhirlwindLauncherEntity launcher : player.level()
				.getEntitiesOfClass(WhirlwindLauncherEntity.class, search)) {
			if (launcher.isPlayerStandingOnTop(player)
					&& player.getUUID().equals(launcher.getOwnerUUID())
					&& FullFunnyConfig.isCarryable(player, launcher.getOwnerUUID(), launcher.isBound())) {
				return launcher;
			}
		}
		return null;
	}
}
