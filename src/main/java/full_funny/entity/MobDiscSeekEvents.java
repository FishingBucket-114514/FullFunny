package full_funny.entity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyMod;

/**
 * <b>被缴械射手的「找盘」检测</b>（每 tick 驱动，和有没有仇恨目标无关）。
 *
 * <p>为什么不放进 {@link ThrowingDiscMobGoal} / {@link PiglinDiscBrain}：那两条 AI 的启动条件都
 * 要求「有攻击目标」。可怪物被缴械后，玩家可能已经跑远 / 死了 —— 这时目标为空，
 * 攻击 AI 根本不启动，找盘也就不会发生，最后只能傻站着。
 *
 * <p>所以找盘单独走 {@link EntityTickEvent.Post}：搜索半径内（按难度 8/12/16）有盘就
 * 走过去，<b>贴身接触</b>了才捡（自己的老盘优先）。寻路做了节流，也不会在这里转朝向
 * —— 之前「原地转圈」就是每 tick 重算路径 + 两套控制抢朝向造成的。
 * 攻击 AI 在待取件期间被 {@code canUse} 关掉；取件失败累计到阈值时，
 * {@link MobLoyaltyAutoOrbit} 的巡检会调 {@link MobDiscEquipment#retireArcher} 转弱化近战。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class MobDiscSeekEvents {

	private MobDiscSeekEvents() {
	}

	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		if (!(event.getEntity() instanceof Mob mob) || mob.level().isClientSide()) {
			return;
		}
		if (!(mob.level() instanceof ServerLevel)) {
			return;
		}
		if (!MobDiscEquipment.isSeeking(mob)) {
			return;
		}
		MobDiscEquipment.tickSeek(mob);
	}
}
