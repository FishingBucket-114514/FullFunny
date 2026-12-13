package full_funny.entity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import full_funny.util.SculkSonicDamageSource;

/**
 * <b>幽匿飞盘累计条满后，下一次攻击直接发出的「音波」</b>（监守者式直线穿透）。
 *
 * <h2>玩家原话</h2>
 * 「累计攻击条满后下次攻击是直接发射音波（距离比玩家到目标生物距离远一点，没有生物的话和
 * 监守者一样）不发射飞盘，然后立刻清空累计攻击次数」。
 *
 * <p>所以这一下<b>不生成飞盘</b>：玩家右键的那一刻就从眼睛射出一道音波。
 * <ul>
 *   <li><b>射程</b>：有目标 = 玩家到目标距离 + 一点余量（保证贯穿目标）；
 *       没目标 = 监守者的 {@value #WARDEN_RANGE} 格；</li>
 *   <li><b>命中</b>：像监守者一样沿直线穿透，路径上的生物都吃 {@value #DAMAGE} 点音波伤害，
 *       但<b>不误伤友军</b>（{@link Player#isAlliedTo}）与玩家自己；</li>
 *   <li><b>命中效果</b>：每只被打中的生物都走一遍 {@link SculkDiscEffects#onSculkHit}
 *       —— 与飞盘本体命中完全一致：黑暗 / 失明、清空并封锁对主人的仇恨（普通生物 3 秒、
 *       监守者 5 秒并完整重置索敌 / 嘶吼）、静音、幽匿粒子；</li>
 *   <li><b>表现</b>：玩家身上响一声 {@code WARDEN_SONIC_BOOM}，沿线每格三颗 {@code SONIC_BOOM}。</li>
 * </ul>
 *
 * <p>伤害源是 {@link SculkSonicDamageSource}：既保留「被…用…砸扁了」的死亡消息，
 * 又把触发音波的那枚飞盘挂在上面，好让 {@link SculkDiscEffects#onDeath} 照常结算
 * 额外经验 / 幽匿蔓延 —— 音波这一下不扔飞盘，但击杀不能白打。
 */
public final class SculkSonicWave {

	/** 音波伤害（点 = 半颗心）：玩家指定的 40 点（原版监守者是 10 点，这里已上调）。 */
	private static final float DAMAGE = 40.0F;

	/** 没有目标时的射程（格）：监守者音波 16 格。 */
	private static final double WARDEN_RANGE = 16.0D;

	/** 有目标时，在到目标的距离上多留一点余量（格），保证贯穿它。 */
	private static final double TARGET_OVERSHOOT = 2.0D;

	/** 有目标时射程上限，防止超远目标拉出一条夸张的长线。 */
	private static final double TARGET_MAX_RANGE = 48.0D;

	/** 命中判定的采样步长（格）。 */
	private static final double STEP = 0.5D;

	/** 命中判定的半径（格）：略微放宽，避免高速掠过边缘时漏判。 */
	private static final double HIT_RADIUS = 0.6D;

	/** 粒子线的密度（每格多少颗）。 */
	private static final double PARTICLES_PER_BLOCK = 3.0D;

	private SculkSonicWave() {
	}

	/**
	 * 从玩家眼睛发射一道音波。
	 *
	 * @param level   发生的维度
	 * @param player  发声的玩家（也是伤害的凶手）
	 * @param carrier 触发音波的幽匿飞盘（保留形态组件，交给击杀结算）
	 * @param target  准星锁定的生物；可为 {@code null}（此时按监守者 16 格沿视线发射）
	 */
	public static void fire(ServerLevel level, Player player, ItemStack carrier,
			@Nullable LivingEntity target) {
		fire(level, (LivingEntity) player, carrier, target);
	}

	/**
	 * <b>任意生物版</b>：飞盘变种怪物（骷髅 / 猪灵射手）的幽匿盘累计满时，也用同一道音波
	 * 攻击它的目标，不再只有玩家能触发这个特殊攻击。
	 */
	public static void fire(ServerLevel level, LivingEntity shooter, ItemStack carrier,
			@Nullable LivingEntity target) {
		Vec3 from = shooter.getEyePosition();

		// 方向：有目标就精确朝它（lockTarget 允许 ±10° 锥，视线未必正中），否则沿视线
		Vec3 dir;
		double range;
		if (target != null && target.isAlive() && !target.isRemoved()) {
			Vec3 toTarget = target.getBoundingBox().getCenter().subtract(from);
			double distance = toTarget.length();
			if (distance < 1.0E-4D) {
				dir = shooter.getLookAngle().normalize();
			} else {
				dir = toTarget.scale(1.0D / distance);
			}
			range = Math.min(TARGET_MAX_RANGE, distance + TARGET_OVERSHOOT);
		} else {
			dir = shooter.getLookAngle().normalize();
			range = WARDEN_RANGE;
		}
		Vec3 to = from.add(dir.scale(range));

		level.playSound(null, from.x, from.y, from.z,
				SoundEvents.WARDEN_SONIC_BOOM, SoundSource.PLAYERS, 1.6F, 1.0F);

		int steps = Math.max(2, (int) (range * PARTICLES_PER_BLOCK));
		for (int i = 0; i <= steps; i++) {
			Vec3 at = from.add(dir.scale(range * (double) i / steps));
			level.sendParticles(ParticleTypes.SONIC_BOOM, at.x, at.y, at.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		}

		Component weaponName = carrier.isEmpty()
				? Component.translatable("death.full_funny.disc")
				: carrier.getHoverName();

		// 沿线采样命中：监守者式穿透一整条线，但跳过友军 / 自己 / 已死目标。
		// 用 UUID 去重，否则每只怪会在相邻好几个采样点被重复打到。
		Set<UUID> hit = new HashSet<>();
		for (double travelled = 0.0D; travelled <= range; travelled += STEP) {
			Vec3 point = from.add(dir.scale(travelled));
			AABB area = new AABB(point, point).inflate(HIT_RADIUS);
			for (Entity candidate : level.getEntities(shooter, area, e -> e instanceof LivingEntity)) {
				if (!(candidate instanceof LivingEntity living)) {
					continue;
				}
				if (living == shooter || !living.isAlive() || living.isRemoved()
						|| shooter.isAlliedTo(living) || !hit.add(living.getUUID())) {
					continue;
				}
				// ★ 弹射物口径（玩家要求）：音波是「飞盘打出去的那一下」，所以和飞盘本体一样
				//   不伤末影人、也不伤对弹射物免疫的生物。末影人走到这里会被原版
				//   EnderMan#hurtServer 直接传送走（掉不了血），干脆连结算都不做，
				//   免得白白触发幽匿效果 / 无敌帧。
				if (full_funny.util.DiscProjectileRules.blocksDiscDamage(level, living)) {
					continue;
				}
				DamageSourceHolder.apply(level, shooter, carrier, weaponName, living, dir);
			}
		}
	}

	/**
	 * 按目标类型重算音波伤害（玩家最新规则）。
	 *
	 * <ul>
	 *   <li>玩家：原版监守者音波 10 点；</li>
	 *   <li>玩家驯服生物：原版 ×2 = 20 点；</li>
	 *   <li>其它生物：基础 40 点，生命上限每满 50 格（从 100 起）多 0.5 倍；</li>
	 *   <li>末影龙上限 1.5 倍、凋零上限 2 倍。</li>
	 * </ul>
	 */
	private static float damageFor(LivingEntity victim) {
		if (victim instanceof Player) {
			return 10.0F;
		}
		if (victim instanceof TamableAnimal tamed && tamed.getOwner() instanceof Player) {
			return 20.0F;
		}
		double multiplier = 1.0D + 0.5D * Math.floor(Math.max(0.0D, victim.getMaxHealth() - 50.0D) / 50.0D);
		if (victim.getType() == EntityType.ENDER_DRAGON) {
			multiplier = Math.min(multiplier, 1.5D);
		} else if (victim.getType() == EntityType.WITHER) {
			multiplier = Math.min(multiplier, 2.0D);
		}
		return (float) (40.0D * multiplier);
	}

	/** 单独抽一层，纯粹为了让主循环的局部变量少一点、语义清楚。 */
	private static final class DamageSourceHolder {
		private static void apply(ServerLevel level, LivingEntity shooter, ItemStack carrier,
				Component weaponName, LivingEntity victim, Vec3 dir) {
			SculkSonicDamageSource source = new SculkSonicDamageSource(
					level.damageSources().sonicBoom(shooter).typeHolder(),
					shooter, shooter, weaponName, carrier);
			// ★ 玩家要求：飞盘的攻击无视无敌帧。音波每只生物只结算一次（外层 hit 集合去重），
			//   清空无敌帧不会重复扣血；不清的话目标刚被飞盘本体打过时这一下会被吞。
			victim.invulnerableTime = 0;
			boolean hurt = victim.hurtServer(level, source, damageFor(victim));
			victim.invulnerableTime = Math.max(victim.invulnerableTime, 20);

			// ★ 玩家追加要求：声波命中也要取消索敌，效果与飞盘普通命中一致。
			//   直接复用 onSculkHit：黑暗 / 失明、清空并封锁对施法者的仇恨（监守者 5 秒 +
			//   完整重置索敌 / 嘶吼）、静音与幽匿粒子。countAttack=false —— 音波是满条后的
			//   那一下，不该再给累计条加次数。
			if (hurt) {
				// 原版监守者音波的击退：水平 2.5、竖直 0.5，乘击退抗性折扣。
				double reduction = Math.max(0.0D, 1.0D - victim.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
				victim.push(dir.x * 2.5D * reduction, dir.y * 0.5D * reduction, dir.z * 2.5D * reduction);
				SculkDiscEffects.onSculkHit(level, victim, shooter,
						victim.getBoundingBox().getCenter(), carrier, false, null);
			}
		}
	}
}
