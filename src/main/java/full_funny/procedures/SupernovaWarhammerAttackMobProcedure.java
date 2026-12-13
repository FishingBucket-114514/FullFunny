package full_funny.procedures;

import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;

import net.neoforged.neoforge.network.PacketDistributor;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;
import full_funny.network.ScreenShakeMessage;
import full_funny.util.SupernovaWarhammerMarks;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@EventBusSubscriber
public class SupernovaWarhammerAttackMobProcedure {
	// 震屏时长的基准曲线（「伤害缩短力度」= 2.5 时与旧版手感完全一致）。
	/** 基础震动秒数：任何触发震屏的一击至少按这个值计入时长进度。 */
	private static final double SHAKE_BASE_SECONDS = 1.75D;
	/** 每多击杀 1 只折算的秒数。 */
	private static final double SHAKE_SECONDS_PER_KILL = 0.05D;
	/** 超过「最小伤害」的每 1 点伤害折算的秒数。 */
	private static final double SHAKE_SECONDS_PER_DAMAGE = 0.05D;
	private static final String SYNC_ENCHANTMENT = "full_funny:information_sync";
	private static final String BLURRY_ENCHANTMENT = "full_funny:blurry_boundaries";

	@SubscribeEvent
	public static void onEntityAttacked(LivingIncomingDamageEvent event) {
		if (event.getEntity() != null) {
			// 上一次用超新星巨锤击杀后留下的 Frenzy：这次攻击的所有伤害翻倍。
			Entity attacker = event.getSource().getEntity();
			if (attacker instanceof LivingEntity living
					&& living.getMainHandItem().is(FullFunnyModItems.SUPERNOVA_WARHAMMER.get())
					&& attacker.getPersistentData().getBooleanOr("Frenzy", false)) {
				attacker.getPersistentData().putBoolean("Frenzy", false);
				event.setAmount(event.getAmount() * 2.0F);
			}
			execute(event, event.getEntity().level(), event.getEntity().getX(), event.getEntity().getY(), event.getEntity().getZ(), event.getSource(), event.getEntity(), event.getSource().getEntity(), event.getAmount());
		}
	}

	public static void execute(LevelAccessor world, double x, double y, double z, DamageSource damagesource, Entity entity, Entity sourceentity, double amount) {
		execute(null, world, x, y, z, damagesource, entity, sourceentity, amount);
	}

	private static void execute(@Nullable Event event, LevelAccessor world, double x, double y, double z, DamageSource damagesource, Entity entity, Entity sourceentity, double amount) {
		if (damagesource == null || entity == null || sourceentity == null)
			return;

		boolean supernova = sourceentity instanceof LivingEntity living
				&& living.getMainHandItem().is(FullFunnyModItems.SUPERNOVA_WARHAMMER.get());
		// ★ 配置：关闭震屏时连「这次攻击杀了多少同组复制体」的统计都不做。
		boolean screenShakeEnabled = supernova && FullFunnyConfig.supernovaScreenShakeEnabled();
		List<LivingEntity> before = new ArrayList<>();
		if (screenShakeEnabled) {
			Vec3 center = new Vec3(x, y, z);
			// 只统计「和本次目标同属一个标组」的复制体，屏幕震动的击杀数才不会被别的组刷高。
			before.addAll(world.getEntitiesOfClass(LivingEntity.class,
					new AABB(center, center).inflate(256.0D),
					e -> e.getType() == entity.getType() && e.isAlive()
							&& SupernovaWarhammerMarks.sharesGroup(entity, e)));
		}

		if (enchantmentLevel(world, sourceentity, SYNC_ENCHANTMENT) != 0) {
			boolean blurry = enchantmentLevel(world, sourceentity, BLURRY_ENCHANTMENT) != 0;
			Vec3 center = new Vec3(x, y, z);

			// 信息同步：把这一击的伤害复制给周围「同一个标组」的同类生物。
			// 旧实现按全局 SuperpowerImmunity 布尔比较，会连别的玩家的标组一起打；
			// 现在用 sharesGroup 只影响共享 owner 的实体。
			for (Entity other : world.getEntitiesOfClass(Entity.class,
					new AABB(center, center).inflate(256.0D),
					e -> !e.getPersistentData().getBooleanOr("Supernova Gargantuar", false))
					.stream().sorted(Comparator.comparingDouble(e -> e.distanceToSqr(center))).toList()) {
				if (sourceentity == entity || entity == other || sourceentity == other)
					continue;
				if (!blurry && other.getType() != entity.getType())
					continue;
				if (!SupernovaWarhammerMarks.sharesGroup(entity, other))
					continue;
				// 主人关系必须一致（和旧实现相同）：击杀者是自己宠物的那一组，或都不是。
				if ((sourceentity == ownerOf(entity)) != (sourceentity == ownerOf(other)))
					continue;

				if (entity instanceof LivingEntity dead && dead.isAlive()) {
					if (other instanceof LivingEntity living) {
						living.setHealth(dead.getHealth() - (float) amount);
					}
				} else {
					other.hurt(damagesource, (float) amount);
				}
			}
		}

		if (supernova && screenShakeEnabled && world instanceof ServerLevel
				&& sourceentity instanceof ServerPlayer player) {
			// 本次攻击对“原目标”的伤害：事件主伤害；程序内部对目标的额外伤害目前为 0，
			// 复制体 / AoE 造成的伤害不计入这个阈值。
			double damageToTarget = amount;
			double minFallHeight = FullFunnyConfig.supernovaScreenShakeMinFallHeight();
			double minDamage = FullFunnyConfig.supernovaScreenShakeMinDamage();
			double minAmplitude = Math.max(0.0D, FullFunnyConfig.supernovaScreenShakeMinAmplitude());
			double maxAmplitude = Math.max(minAmplitude,
					FullFunnyConfig.supernovaScreenShakeMaxAmplitude());
			int massKillCount = Math.max(1, FullFunnyConfig.supernovaScreenShakeMassKillCount());
			double minDuration = Math.max(0.0D, FullFunnyConfig.supernovaScreenShakeMinDuration());
			double maxDuration = Math.max(minDuration,
					FullFunnyConfig.supernovaScreenShakeMaxDuration());
			double damageRatio = Math.max(0.1D, FullFunnyConfig.supernovaScreenShakeDamageRatio());
			int kills = 0;
			double killedMaxHealth = 0.0D;

			// 原目标预计会被这次事件打死。
			if (entity instanceof LivingEntity original
					&& original.getHealth() - amount <= 0.0F) {
				kills++;
				killedMaxHealth += original.getMaxHealth();
			}
			// 流程内被 setHealth / hurt 打死的同组复制体。
			for (LivingEntity living : before) {
				if (living == entity) {
					continue;
				}
				if (!living.isAlive() || living.getHealth() <= 0.0F) {
					kills++;
					killedMaxHealth += living.getMaxHealth();
				}
			}

			// 阈值 / 振幅 / 多杀击杀数 / 时间都来自 full_funny-common.toml 的
			// [supernova_warhammer] 子页；两个触发阈值都是「严格大于」。
			boolean heavyHit = damageToTarget > minDamage;
			boolean massKill = kills >= massKillCount && killedMaxHealth >= 45.0D;
			float fallHeight = (float) player.fallDistance;
			boolean heavyImpact = fallHeight > minFallHeight;
			if ((heavyHit || massKill) && heavyImpact) {
				// 振幅从「最小下落高度」到 +6.5 格二次增长；默认 1.5 → 8 格封顶。
				float h = Math.max(0.0F, Math.min(1.0F,
						(fallHeight - (float) minFallHeight) / 6.5F));
				float amplitude = (float) (minAmplitude
						+ (maxAmplitude - minAmplitude) * h * h);
				// 这一击的「时长进度」：基础 1.75 秒；每击杀 1 只 +0.05 秒；
				// 超过伤害阈值的每 1 点 +0.05 秒。再除以配置的「伤害缩短力度」得到 0–1：
				// 力度越大，同样的伤害算出的进度越小（轻击震得更短）。
				double progress = (SHAKE_BASE_SECONDS
						+ kills * SHAKE_SECONDS_PER_KILL
						+ Math.max(0.0D, damageToTarget - minDamage) * SHAKE_SECONDS_PER_DAMAGE)
						/ damageRatio;
				progress = Math.max(0.0D, Math.min(1.0D, progress));
				// 在「最短 / 最长震动时间」之间按进度插值：轻击贴近最短，重击与多杀贴近最长。
				// 保留小数 tick，客户端按 20 tick/s 精确计时。
				double seconds = minDuration + (maxDuration - minDuration) * progress;
				float shakeTicks = (float) (seconds * 20.0D);
				// 打开 debug 日志即可核对「配置的最短 / 最长时间 → 实际发出的 tick 数」。
				FullFunnyMod.LOGGER.debug(
						"[full_funny] screen shake: min={}s max={}s ratio={} fall={} damage={} kills={}"
								+ " progress={} -> {}s ({} ticks)",
						minDuration, maxDuration, damageRatio, fallHeight, damageToTarget, kills,
						progress, seconds, shakeTicks);
				PacketDistributor.sendToPlayer(player, new ScreenShakeMessage(amplitude, shakeTicks));
			}
		}
	}

	/** 主手附魔等级：没有主手 / 没有附魔都是 0。 */
	private static int enchantmentLevel(LevelAccessor world, Entity entity, String enchantmentId) {
		if (!(entity instanceof LivingEntity living)) {
			return 0;
		}
		ItemStack mainHand = living.getMainHandItem();
		return mainHand.getEnchantmentLevel(
				world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
						.getOrThrow(ResourceKey.create(Registries.ENCHANTMENT,
								Identifier.parse(enchantmentId))));
	}

	private static Entity ownerOf(Entity entity) {
		return entity instanceof TamableAnimal tamable ? tamable.getOwner() : null;
	}
}
