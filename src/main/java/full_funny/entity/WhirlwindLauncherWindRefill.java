package full_funny.entity;

import java.util.List;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyMod;

/**
 * <b>★ 玩家要求：往「旋风发射器实体」上扔风弹 ⇒ 和不透明度有关的「补风」效果一样</b>
 * （不透明度恢复 100%），<b>但风弹实体要被移除</b>（不爆炸、不伤害、不推人）。
 *
 * <h3>为什么以「每刻扫掠 AABB」为主、{@code ProjectileImpactEvent} 为兜底</h3>
 * 直觉上只挂 {@code ProjectileImpactEvent} 就够了（风弹的命中链正好在
 * {@code AbstractHurtingProjectile#tick} 里 {@code EventHooks.onProjectileImpact}），
 * 但那条事件<b>到不了未绑定的发射器</b>：
 * <pre>
 *   Projectile#canHitEntity(target)
 *     → target.canBeHitByProjectile()            // Entity: isAlive() &amp;&amp; isPickable()
 *     → AbstractHurtingProjectile#canHitEntity   // ... &amp;&amp; !target.noPhysics   ← 这里
 * </pre>
 * 而发射器为了「站着不挡路 / 不与玩家推挤」把 {@code noPhysics} 设成
 * {@code !isBound()}（放置后未绑定 ⇒ {@code true}，见 {@code readStateFromItem}）。
 * 于是风弹会<b>直接穿过去</b>，事件永远不触发 —— 玩家实测（自检 PHASE3）正是这个结果。
 *
 * <p>所以这里改成在<b>风弹自己 tick 之前</b>（{@link EntityTickEvent.Pre}）用
 * 「当前碰撞箱 + 本刻位移 + 0.3 格」做一个扫掠盒，与所有发射器求交：
 * <ul>
 *   <li>{@code + 位移}：风弹速度约 1 格/刻，不扫掠会在两帧之间穿过去；</li>
 *   <li>{@code + 0.3}：与 {@code ProjectileUtil} 判定「撞到实体」时用的 margin 一致；</li>
 *   <li>在 {@code Pre}：此时风弹还没 {@code move()}、也没做命中检测，
 *       把它 {@code discard()} 掉就等于「命中但没爆炸」—— 玩家要的「卸载风弹实体」；</li>
 *   <li>与 {@code noPhysics} 无关：{@code level.getEntitiesOfClass} 只看碰撞箱。</li>
 * </ul>
 *
 * <p><b>只认 {@link WindCharge}</b>（玩家扔的 {@code minecraft:wind_charge}）；
 * 旋风人的 {@code BreezeWindCharge} 是另一个类，故意不算 —— 玩家说的是「扔风弹」。
 *
 * <p><b>★ 第 13 / 15 轮两条修正（都是玩家实测反馈）</b>：
 * <ol>
 *   <li><b>发射器自己射出的风弹不补风</b>：它们带 {@code WhirlwindLauncherFiring#LAUNCHED_TAG}
 *       与 {@code NO_WIND_REFILL_TAG}。出膛点离碰撞箱 0.5 格、扫掠盒再放宽 0.3 格 ⇒
 *       自己射出的风弹会在出膛那一刻被扫回来，当场被当成补风 `discard` 并把不透明度回满
 *       （玩家报的「射风弹自动回满」）。</li>
 *   <li><b>玩家扔来的风弹对任何朝向都补风</b>：第 13 轮曾把「朝下」也改成自举，导致玩家
 *       扔风弹补不了不透明度；第 15 轮按玩家要求恢复。朝下发射器**自己射出的**风弹不生成
 *       实体（见 {@code windChargeLaunch}），所以不会和本条冲突。</li>
 * </ol>
 *
 * <p><b>★ 第 19 轮兜底：命中帧也补风。</b>上面那条每刻扫掠在「风弹出生后的第一刻」和
 * 「贴脸扔」时不一定来得及：风弹出膛 1.5 格/刻，且 {@code WindCharge} 前 5 刻
 * {@code noDeflectTicks > 0}，一旦它在扫掠之前撞上发射器，原版会直接爆炸并移除。
 * 所以再加一条 {@link ProjectileImpactEvent}：在 {@code onHit} / 爆炸之前补风并取消事件，
 * 风弹不会炸、不会伤害。未绑定的发射器（{@code noPhysics = true}）不会被弹射物命中，
 * 仍由扫掠负责。
 *
 * <p>多个发射器同时命中时只补最近的<b>一个</b>（风弹只有一个，效果也只该给一个）。
 *
 * <p><b>两类风弹的语义</b>：
 * <pre>
 *   玩家扔出的风弹          → 补风（本类，不透明度回满，风弹被移除）
 *   发射器自己射出的风弹    → 不补风（带 LAUNCHED_TAG / NO_WIND_REFILL_TAG）
 *   朝下发射的风弹          → 不生成实体，直接脚底炸开 + 五格大跳（windChargeLaunch）
 * </pre>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherWindRefill {

	/** 与 {@code ProjectileUtil#getHitResult(...)} 里判定实体命中的 margin 一致。 */
	private static final double HIT_MARGIN = 0.3D;

	private WhirlwindLauncherWindRefill() {
	}

	@SubscribeEvent
	public static void onWindChargeTick(EntityTickEvent.Pre event) {
		if (!(event.getEntity() instanceof WindCharge charge)) {
			return;
		}
		if (!(charge.level() instanceof ServerLevel level)) {
			return;
		}
		if (charge.isRemoved()) {
			return;
		}
		// ★★ 本轮修复：<b>发射器自己射出去的风弹不算补风</b>。
		//    出膛点离碰撞箱 0.5 格，而下面的扫掠盒还会再放宽 0.3 格 ⇒ 自己射出的风弹在
		//    出膛那一刻的扫掠盒会压回碰撞箱里 0.05 格，当场被当成「玩家扔上来的补风」：
		//    风弹被 discard、不透明度回满。玩家报的「朝下射风弹会自动回满所有不透明度」
		//    在日志里就是 `fire: ... payload=wind_charge` 之后 4ms 紧跟一条
		//    `refill by wind charge`。这里用 {@code WhirlwindLauncherFiring#LAUNCHED_TAG}
		//    把它与玩家扔出的风弹分开（玩家扔的没有这个 tag，仍然照常补风）。
		if (isNoRefill(charge)) {
			return;
		}
		// 扫掠盒：这一刻的碰撞箱 + 这一刻的位移（下一刻会走到的位置），再放宽 0.3 格。
		AABB sweep = charge.getBoundingBox().expandTowards(charge.getDeltaMovement()).inflate(HIT_MARGIN);
		List<WhirlwindLauncherEntity> candidates = level.getEntitiesOfClass(WhirlwindLauncherEntity.class, sweep);
		if (candidates.isEmpty()) {
			return;
		}
		WhirlwindLauncherEntity launcher = candidates.get(0);
		double best = launcher.distanceToSqr(charge);
		for (int i = 1; i < candidates.size(); i++) {
			double distance = candidates.get(i).distanceToSqr(charge);
			if (distance < best) {
				best = distance;
				launcher = candidates.get(i);
			}
		}

		// ★★ 本轮恢复：<b>玩家扔过来的风弹对任何朝向都补风</b>（包括朝下）。
		//    上一版把「朝下」也改成自举了，结果玩家扔风弹补不了不透明度；玩家本轮明确要求
		//    「向旋风发射器扔风弹要恢复不透明度」。朝下发射器**自己射出的**风弹并不会生成
		//    实体（见 windChargeLaunch，直接在脚底炸开），所以这里不会与「自己的风弹不补风」冲突；
		//    自己射出的水平风弹带 NO_WIND_REFILL_TAG / LAUNCHED_TAG，上面已经跳过。
		refill(launcher, charge, level);

		// 在风弹自己的 tick 之前移除：不会爆炸、不会伤害、也不会被 onHit 再处理一遍。
		// 同时取消本刻的 tick（ServerLevel 里写着
		// `if (!EventHooks.fireEntityTickPre(entity).isCanceled()) entity.tick();`）——
		// 否则它虽然已经 removed，这一帧仍会跑完 tick()，若正好贴着地面就会照样炸一次。
		event.setCanceled(true);
		charge.discard();
	}

	/**
	 * <b>兜底：风弹已经走到「命中判定」这一步时的补风。</b>
	 *
	 * <p>为什么有了每刻扫掠还需要这一条：风弹出膛速度是 {@code 1.5} 格/刻
	 * （{@code WindChargeItem#use} 的 {@code shootFromRotation(..., 1.5F, 1.0F)}），
	 * 而且 {@link WindCharge} 前 5 刻 {@code noDeflectTicks > 0}，不能靠
	 * {@code deflection} 拦住它。玩家贴脸扔 / 网络时序刚好卡在命中那一帧时，
	 * 扫掠可能在它已经撞上发射器之后才轮到 —— 那时 {@code AbstractWindCharge#onHitEntity}
	 * 会直接爆炸并 {@code discard()}，补风就永远不会发生。
	 *
	 * <p>{@link ProjectileImpactEvent} 就在 {@code hitTargetOrDeflectSelf} 之前、
	 * 真正的 {@code onHit} / 爆炸之前触发；在这里补风并取消事件，风弹不会炸、
	 * 也不会伤害发射器或站在上面的生物。未绑定的发射器因为 {@code noPhysics = true}
	 * 不会被弹射物命中（{@code canHitEntity} 过滤），仍然由上面那条每刻扫掠负责。
	 */
	@SubscribeEvent
	public static void onProjectileImpact(ProjectileImpactEvent event) {
		if (!(event.getProjectile() instanceof WindCharge charge)) {
			return;
		}
		if (!(charge.level() instanceof ServerLevel level) || charge.isRemoved()) {
			return;
		}
		if (isNoRefill(charge)) {
			return;
		}
		if (!(event.getRayTraceResult() instanceof EntityHitResult hit)) {
			return;
		}
		if (!(hit.getEntity() instanceof WhirlwindLauncherEntity launcher)) {
			return;
		}
		refill(launcher, charge, level);
		// 取消 = 不跑 hitTargetOrDeflectSelf ⇒ 不爆炸、不伤害、不推人；
		// 再 discard 掉风弹本体（事件文档明确说「取消后实体怎么处理由模组决定」）。
		event.setCanceled(true);
		charge.discard();
	}

	/** 发射器自己射出的风弹（带两种 tag 的）不补风；玩家扔的才补。 */
	private static boolean isNoRefill(WindCharge charge) {
		return WhirlwindLauncherFiring.isLaunchedByLauncher(charge)
				// 26.1.2：Entity#getTags() 更名为 entityTags()（同一份持久标签集合）
				|| charge.entityTags().contains(WhirlwindLauncherFiring.NO_WIND_REFILL_TAG);
	}

	/** 两条入口共用的补风效果：不透明度回满 + 小风爆粒子 / 音效 + 日志。 */
	private static void refill(WhirlwindLauncherEntity launcher, WindCharge charge, ServerLevel level) {
		launcher.setWindOpacity(WhirlwindLauncherEntity.WIND_OPACITY_MAX);

		double x = launcher.getX();
		double y = launcher.getY() + launcher.getBbHeight() * 0.5D;
		double z = launcher.getZ();
		// 「被吸进去」的观感：原版风弹爆炸用的就是这些粒子 + 这个音效（见 WindCharge#explode），
		// 这里只保留小尺寸的那一下，不震屏、不炸方块。
		level.sendParticles(ParticleTypes.GUST_EMITTER_SMALL, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.playSound(null, x, y, z, SoundEvents.WIND_CHARGE_BURST, SoundSource.NEUTRAL, 0.9F, 1.2F);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] refill by wind charge: entity={} charge={} opacity → {} (bound={})",
				launcher.getId(), charge.getId(), launcher.getWindOpacity(), launcher.isBound());
	}
}
