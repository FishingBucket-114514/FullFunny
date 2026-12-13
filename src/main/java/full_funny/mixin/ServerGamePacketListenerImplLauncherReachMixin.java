package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

import full_funny.entity.WhirlwindLauncherEntity;

/**
 * <b>让发射器的左键触发不再被服务端距离误判；右键按当前速度补距离。</b>
 *
 * <h3>要修的现象</h3>
 * 玩家反馈：<i>「旋风发射器下落速度过快时无法触发」</i> ——
 * 左键点它不发射、右键也打不开 GUI，落得越快越容易失效。
 *
 * <h3>根因：客户端为了平滑而落后于服务端</h3>
 * 发射器的位置包由 {@code ServerEntity#sendChanges} 按 {@code updateInterval} 发送；
 * 客户端收到后还要按 {@code lerpTo} 摊几刻插值。结果是<b>客户端看到的位置</b>
 * 永远比服务端真实位置「晚一点」。慢速时这点误差看不见，但自由落体每刻可以移动数格，
 * 晚 1~3 刻就是好几格。
 *
 * <p>而服务端对<b>攻击 / 交互</b>的合法性判定都是「眼睛到碰撞箱」约 4 格
 * （{@code entityInteractionRange + 3.0}）。玩家对着<b>客户端看到的</b>发射器点下去，
 * 服务端拿<b>自己那份</b>位置一算，发现目标已经落下去好几格 ⇒ 直接 {@code return}，
 * 事件与交互都不会发生。下落越快，差得越多，于是就成了「下落速度过快时无法触发」。
 *
 * <h3>26.1.2 的注入点变化（逐条对着反编译源码与 javap 的字节码核实）</h3>
 * 1.21.1 里「攻击」和「交互」是<b>同一个</b> {@code ServerboundInteractPacket}
 * （内部带 Action 枚举，靠 {@code dispatch(Handler)} 分辨），所以老版本只需在
 * {@code handleInteract} 里 Redirect 一次 {@code canInteractWithEntity}。
 *
 * <p>26.1.2 把它<b>拆成了两个包、两个 handler</b>：
 * <ul>
 *   <li>攻击 → {@code ServerboundAttackPacket} / {@code handleAttack}
 *       （{@code ServerGamePacketListenerImpl.java:1817}），距离判定是
 *       {@code ServerPlayer#isWithinAttackRange(ItemStack, AABB, double)}；</li>
 *   <li>交互（右键） → {@code ServerboundInteractPacket} / {@code handleInteract}
 *       （:1846），距离判定是 {@code ServerPlayer#isWithinEntityInteractionRange(AABB, double)}；</li>
 * </ul>
 * 老的 {@code Player#canInteractWithEntity(AABB, double)} 和
 * {@code ServerboundInteractPacket.Handler} 都已不存在（包本身退化成一个
 * {@code record(int entityId, InteractionHand hand, Vec3 location, boolean usingSecondaryAction)}）。
 *
 * <p>所以本 mixin 改成<b>四个 Redirect</b>：两条 handler 里各 Redirect 一次
 * {@code ServerLevel#getEntityOrPart(int)}（把这次操作的目标实体记下来）、
 * 再各 Redirect 一次距离判定。<b>为什么需要「记下来」</b>：两个距离判定的参数里
 * 都没有目标实体，只有它的 {@code AABB}；而 {@code AABB} 无法反查实体。
 * 记在静态字段里是安全的 —— {@code handleAttack}/{@code handleInteract} 的第一行就是
 * {@code PacketUtils.ensureRunningOnSameThread}，两个方法都在<b>服务端主线程串行执行</b>，
 * 「记录 → 判定」之间不会被别的玩家插进来。
 *
 * <h3>修法（与原版语义一一对应）</h3>
 * <ul>
 *   <li><b>左键（攻击）直接放行</b>：客户端只有在准星真的点中发射器时才会发这个包，
 *       而触发一次发射不涉及距离收益。直接放行才能真正做到「无论下落多快都能触发」。
 *       手拿镐子时除外 —— 回收仍按原版距离，避免隔着半张地图把发射器收走。
 *       其余校验（世界边界、物品是否启用、{@code cannotAttackWithItem}）原样保留，
 *       因为我们只替换了「距离」这一个条件。</li>
 *   <li><b>右键（开 GUI 等）</b>按发射器本刻的真实速度补距离
 *       （{@code speed × 4} 格，封顶 24 格）。4 ≈ 位置包周期 + 攻击包处理延迟的安全余量；
 *       静止时 {@code speed = 0}，判定与原来完全一致。</li>
 * </ul>
 *
 * <p>客户端侧另有一半修复：{@code WhirlwindLauncherEntity#snapClientRenderPositionWhenFast}
 * 让「画出来的位置」与「拾取用的碰撞箱」在高速移动时重合；否则客户端会先因为
 * 渲染滞后而判 Miss，连包都不会发。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplLauncherReachMixin {

	/**
	 * 额外交互距离 = 发射器速度 × 这个系数（格）。
	 *
	 * <p>发射器的位置包每刻发一次（{@code updateInterval(1)}），客户端最多晚一个包周期；
	 * 再加上攻击包到服务端处理的一刻，取 4 刻的余量足够，且不会大到能隔着墙点。
	 */
	private static final double REACH_PER_SPEED = 4.0D;

	/** 额外距离上限，防止被爆炸/活塞弹到极高速度时把范围放得离谱。 */
	private static final double MAX_EXTRA_REACH = 24.0D;

	/**
	 * 本次 {@code handleAttack} / {@code handleInteract} 正在处理的实体。
	 * 只在同一个服务端线程的同一次调用内「写 → 读」，见类注释。
	 */
	private static Entity fullfunny$target;

	// ------------------------------------------------------------------
	// 左键：攻击（ServerboundAttackPacket）
	// ------------------------------------------------------------------

	/** 记下 handleAttack 解析出的目标实体。 */
	@Redirect(
			method = "handleAttack",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ServerLevel;getEntityOrPart(I)Lnet/minecraft/world/entity/Entity;"))
	private Entity fullfunny$captureAttackTarget(ServerLevel level, int entityId) {
		Entity target = level.getEntityOrPart(entityId);
		fullfunny$target = target;
		return target;
	}

	/**
	 * 攻击发射器时跳过距离判定（拿镐子时除外）。
	 *
	 * <p>返回 {@code true} 只是「这一条距离校验通过」，handleAttack 里的其余分支
	 * （非法目标断线、物品未启用、攻击冷却）都照常执行。
	 */
	@Redirect(
			method = "handleAttack",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ServerPlayer;isWithinAttackRange(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/phys/AABB;D)Z"))
	private boolean full_funny$alwaysAllowLauncherAttack(ServerPlayer player, ItemStack weapon, AABB box, double distance) {
		// ★ 左键（攻击）对发射器直接放行：客户端只有在「准星真的点中」时才会发这个包，
		//   而发射器下落快时服务端位置与客户端看到的位置仍可能差几格。
		//   触发一次发射不涉及距离收益，直接放行才能真正做到「无论如何都能触发」。
		//   镐子不在此列：回收必须按原版距离来，避免隔着半张地图把发射器收走。
		if (fullfunny$target instanceof WhirlwindLauncherEntity && !WhirlwindLauncherEntity.isPickaxe(weapon)) {
			return true;
		}
		return player.isWithinAttackRange(weapon, box, distance);
	}

	// ------------------------------------------------------------------
	// 右键：交互（ServerboundInteractPacket）
	// ------------------------------------------------------------------

	/** 记下 handleInteract 解析出的目标实体。 */
	@Redirect(
			method = "handleInteract",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ServerLevel;getEntityOrPart(I)Lnet/minecraft/world/entity/Entity;"))
	private Entity fullfunny$captureInteractTarget(ServerLevel level, int entityId) {
		Entity target = level.getEntityOrPart(entityId);
		fullfunny$target = target;
		return target;
	}

	/** 右键发射器（开 GUI 等）按当前速度补距离：速度越快，位置滞后越多。 */
	@Redirect(
			method = "handleInteract",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/server/level/ServerPlayer;isWithinEntityInteractionRange(Lnet/minecraft/world/phys/AABB;D)Z"))
	private boolean full_funny$extendLauncherReach(ServerPlayer player, AABB box, double distance) {
		if (fullfunny$target instanceof WhirlwindLauncherEntity launcher) {
			double speed = launcher.getDeltaMovement().length();
			double extra = Math.min(MAX_EXTRA_REACH, speed * REACH_PER_SPEED);
			return player.isWithinEntityInteractionRange(box, distance + extra);
		}
		return player.isWithinEntityInteractionRange(box, distance);
	}
}
