package full_funny.entity;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;

import full_funny.FullFunnyMod;
import full_funny.util.DiscOrbit;

/**
 * <b>跟随状态下的物品不能攻击生物</b>（玩家要求）。
 *
 * <p>手持正在环绕（带 {@code full_funny:orbit_deployed} 组件）的飞盘 / 三叉戟左键攻击生物时，
 * 直接取消这次攻击：不结算伤害、不击退、不吸引仇恨。飞盘本身已经在主人身边绕圈，
 * 手里的那一份只是「宿主」，再让它顺手打近战既不合理、也容易和环绕体的伤害重复。
 *
 * <p>★ 后续要求：这一下左键不再是「什么都不做」，而是<b>回收 / 取消标记</b> ——
 * 客户端在 {@code OrbitGestureClient} 里既取消攻击，又按「点的是谁」分流：
 * 点<b>已经标着的那一只</b> ⇒ 发 {@code DiscMarkMessage(-1)} + {@code DiscSuppressMessage}
 * 取消标记；点<b>别的生物</b> ⇒ 发 {@code OrbitToggleMessage} 把跟随中的盘 /
 * 三叉戟回收。服务端这一层只负责「绝不结算近战伤害」。
 *
 * <p>两条路径：
 * <ul>
 *   <li>本类订阅 {@link AttackEntityEvent}（双端都 post）：服务端取消后伤害不会发生；
 *       客户端取消后连攻击包都不会发给服务端。</li>
 *   <li>客户端还会在 {@code InteractionKeyMappingTriggered#isAttack()} 里压掉挥手动画
 *       —— 只针对「准星指着实体」的情况，挖掘方块不受影响（见 {@code OrbitGestureClient}）。</li>
 * </ul>
 *
 * <p>只认<b>主手</b>：攻击用主手结算，副手拿着的跟随物不该妨碍主手的剑 / 斧。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class OrbitAttackGuard {

	private OrbitAttackGuard() {
	}

	@SubscribeEvent
	public static void onAttackEntity(AttackEntityEvent event) {
		if (!(event.getEntity() instanceof Player player)) {
			return;
		}
		if (isFollowing(player.getMainHandItem())) {
			event.setCanceled(true);
		}
	}

	/** 这一件是不是「正在跟随」的物品（只看部署组件；飞盘 / 三叉戟都会带）。 */
	private static boolean isFollowing(ItemStack stack) {
		return !stack.isEmpty() && DiscOrbit.isDeployed(stack);
	}
}
