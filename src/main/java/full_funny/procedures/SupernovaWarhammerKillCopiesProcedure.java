package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerLevel;

import org.jspecify.annotations.Nullable;

@EventBusSubscriber
public class SupernovaWarhammerKillCopiesProcedure {

	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Pre event) {
		execute(event, event.getEntity().level(),
				event.getEntity().getX(),
				event.getEntity().getY(),
				event.getEntity().getZ(),
				event.getEntity());
	}

	public static void execute(LevelAccessor world, double x, double y, double z, Entity entity) {
		execute(null, world, x, y, z, entity);
	}

	private static void execute(@Nullable Event event, LevelAccessor world,
								double x, double y, double z, Entity entity) {
		if (entity == null)
			return;

		if (entity.getPersistentData().getBooleanOr("KillCopies", false)) {
			entity.getPersistentData().putBoolean("KillCopies", false);

			if (!entity.isAlive()) {
				// 【不要再 entity.discard()】
				// 其他模组的生物可能在死亡流程里"延迟"掉物品（例如在 tickDeath / die 的后续
				// 阶段才掉落，或者掉落依赖尸体继续存在）。原来这里在死亡的下一 tick 就把实体
				// discard 掉，会把这些延迟掉落一起抹掉。
				// 原版 LivingEntity 自己的 tickDeath() 会在 deathTime 到 20 时移除尸体，
				// 所以交给原版处理既不会留下永久尸体，也不会吞掉别人的掉落。

				// ===== 超新星爆炸：参考 PvZ Heroes 中 Supernova Gargantuar 被消灭的动画 =====
				if (world instanceof ServerLevel _level) {
					SupernovaWarhammerKillEffect.spawn(_level, entity);
				}
			}
		}
	}
}