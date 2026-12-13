package full_funny.entity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;

import full_funny.FullFunnyMod;

/**
 * <b>旋风发射器的「左键」处理：镐子 = 回收，其它物品 = 触发发射。</b>
 *
 * <h2>手感（★ 本轮改了左键的含义）</h2>
 * <table border="1">
 *   <caption>对着旋风发射器按下左键（攻击）</caption>
 *   <tr><th>手里拿的</th><th>结果</th></tr>
 *   <tr><td><b>镐子类物品</b>（{@link WhirlwindLauncherEntity#isPickaxe}）</td>
 *       <td><b>回收</b>：在实体所在处掉出一个带完整状态的发射器物品；
 *       生存模式扣镐子 1 点耐久（创造模式不扣）</td></tr>
 *   <tr><td>其它任何物品 / 空手（<b>没有特殊左键效果</b>）</td>
 *       <td><b>触发发射</b>（{@link WhirlwindLauncherEntity#fireNow}）：
 *       立即出膛，和红石那一路的「蓄力 0.4 秒」不同；<b>不再要求先绑定</b></td></tr>
 * </table>
 *
 * <p>玩家原话：「没有特殊左键效果的物品左键时触发」。所以这里把「特殊左键」定义为
 * <b>镐子（回收）</b> —— 本模组里唯一一个左键自带含义的物品；其余物品（剑、空手、方块……）
 * 左键都只是「点一下发射器」，交给发射。
 *
 * <p><b>★ 触发者会一路传下去</b>：{@code fireNow(level, player)} —— 朝下射风弹时那一跳的
 * 水平方向 / 要不要水平位移都按<b>扣下左键的这个玩家</b>算（以前认的是主人）。
 * 既然发射器不再要求绑定，「谁点的这一下」才是唯一说得通的目标。
 *
 * <h2>为什么用 {@link AttackEntityEvent} 而不是覆盖 {@code hurt}</h2>
 * 左键在服务端的调用链是
 * {@code ServerGamePacketListenerImpl#onAttack → Player#attack(Entity)}；
 * 而 {@code Player#attack} 的第一句就是
 * {@code if (!CommonHooks.onPlayerAttackTarget(this, target)) return;}，
 * 也就是<b>先</b> post {@link AttackEntityEvent}，<b>之后</b>才判断
 * {@code target.isAttackable()}。
 * 本实体故意让 {@code isAttackable()} 返回 {@code false}（免疫一切伤害），
 * 所以 {@code hurt()} 这条路上根本收不到左键 —— 只能挂在事件上。
 *
 * <h2>为什么必须 {@code setCanceled(true)}</h2>
 * 不取消的话 {@code Player#attack} 会继续走原版流程：虽然
 * {@code isAttackable() == false} 让它不会掉血，但还会继续问
 * {@code Item#onLeftClickEntity}，并且给客户端/其它模组留下「这次攻击还没被处理」的印象。
 * 回收是确定归属的一次左键，取消掉最干净 —— 与
 * {@link WhirlwindLauncherBind#onEntityInteract} 里「右键归我，就取消」是同一条思路。
 *
 * <h2>为什么客户端也要取消、但只在服务端改世界</h2>
 * {@code Player#attack} 在客户端（预测）与服务端（权威）都会执行，事件两端都会 post。
 * 回收会掉物品、移除实体、扣耐久，这些<b>只能</b>在 {@link ServerLevel} 里做；
 * 客户端只负责把事件取消掉（不出本地音效/不跑后续原版逻辑）。
 * 这样不会出现「两端各掉一个物品」。
 *
 * <p>扣耐久放在「真的回收成功」之后：{@link WhirlwindLauncherEntity#retractInto}
 * 返回 {@code false}（例如物品加不进世界且兜底也失败）时不白扣。
 * {@code ItemStack#hurtAndBreak} 内部会跳过创造模式（{@code hasInfiniteMaterials}）
 * 与不可损坏物品，所以这里不需要额外判断。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherRetract {

	private WhirlwindLauncherRetract() {
	}

	@SubscribeEvent
	public static void onAttackEntity(AttackEntityEvent event) {
		if (!(event.getTarget() instanceof WhirlwindLauncherEntity launcher)) {
			return;
		}
		Player player = event.getEntity();
		// 旁观者不参与世界交互（原版也不会真的调用 attack，这里只是防御）
		if (player.isSpectator()) {
			return;
		}
		// 左键只认主手：原版攻击始终用主手武器（getMainHandItem），副手不参与
		ItemStack held = player.getMainHandItem();
		if (WhirlwindLauncherEntity.isPickaxe(held)) {
			// ---- 有「特殊左键效果」的物品：镐子 ⇒ 回收 ----
			// 这次左键归回收：先掐掉原版后续流程（两端都取消）
			event.setCanceled(true);

			if (!(player.level() instanceof ServerLevel)) {
				// 客户端：这一下左键已经花在「回收」上了。回收由服务端执行，发射器被移除后
				// 若玩家还按着左键，原版会把同一次按下顺延到发射器背后的方块上（创造模式 = 秒破）。
				// 挡住那段「顺延」的逻辑在
				// {@code full_funny.client.WhirlwindLauncherRetractClickGuard}（只在客户端加载）。
				return;
			}
			if (launcher.retractInto(player)) {
				// ★ 玩家要求：生存模式里回收要扣镐子的耐久（= 用镐子挖掉一个方块那一下）。
				held.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
			}
			return;
		}

		// ---- 没有特殊左键效果的物品（空手 / 剑 / 方块 / 任何普通物品）⇒ 左键 = 触发发射 ----
		// 和以前的右键发射路径一样：立即出膛（不经过 0.4 秒蓄力），
		// 只不过入口换成了左键，而且<b>不再要求发射器已绑定</b>。
		event.setCanceled(true);
		// 26.1.2：Level#isClientSide 字段私有化，改用方法
		if (player.level().isClientSide()) {
			// 客户端只做「举臂提示」那一层（站在顶面上发射会被风弹弹起来）。
			if (launcher.isPlayerStandingOnTop(player)) {
				launcher.hintClientWindJump(player);
			}
			return;
		}
		launcher.fireNow((ServerLevel) player.level(), player);
	}
}
