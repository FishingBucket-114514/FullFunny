package full_funny.client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
// 26.1.2：客户端 → 服务端的发包入口挪到了 client.network.ClientPacketDistributor。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.network.SupernovaMarkTargetMessage;
import full_funny.util.SupernovaWarhammerMarks;

/**
 * 给生物<b>标组 / 取消标组</b>的客户端触发 —— 玩家要求的规则：
 *
 * <blockquote>标组 = <b>按住潜行键 + 按下键位设置的按键</b>（{@link FullFunnyKeyMappings#MARK_CREATURE}，
 * 默认就是<b>鼠标右键</b>）。改键之后旧键（右键）就<b>不再</b>生效 —— 不存在两个键都行。</blockquote>
 *
 * <p>所以这里只有<b>一条触发路径</b>：每 tick 轮询 {@code MARK_CREATURE.consumeClick()}
 * （原版给「一次性动作」的接口，自带「按下只算一次」的语义），前提是潜行、手持巨锤、
 * 没开界面、准星指着生物。
 *
 * <h2>为什么要一个输入拦截</h2>
 * 标组键的<b>默认值</b>就是原版「使用物品」的鼠标右键。潜行右击村民这类生物时，
 * 原版会先让生物自己处理右键（{@code Player#interactOn}）—— 开交易、开马背包，
 * 标组就和交易同时发生了。所以在 {@link InputEvent.InteractionKeyMappingTriggered}
 * 里把这次原版交互拦掉。<b>拦的 Condition 很克制</b>：只有当标组键当前绑定的
 * 就是「使用物品」那个键（默认如此；改键后就不是了）时才拦 —— 这也正是玩家说的
 * 「不能改了键位之后两个都行」：改键后右键完全还给原版。
 *
 * <p>拦截处<b>只负责取消原版行为，不发包</b>；发包统一在 tick 轮询里做，
 * 保证一次点击恰好切一次标记。
 *
 * <h2>「指着谁」怎么判断</h2>
 * 用原版的 {@code Minecraft#hitResult}（{@code GameRenderer#pick} 每帧重算）：
 * 它就是原版这次右键会作用到的目标，<b>方块挡在前面时就不是实体命中结果</b> ——
 * 所以隔着墙标不到东西，和原版右键一样要求「看得见、够得着」
 * （{@code Player#entityInteractionRange()}，默认 3 格）。
 *
 * <p>服务端收到的是<b>实体 id</b>（不可信输入），那边会重新校验距离 / 类型 / 是否拿着巨锤，
 * 并对按住不放的重发做去抖，见 {@link SupernovaMarkTargetMessage}。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerMarkKey {

	private SupernovaWarhammerMarkKey() {
	}

	/**
	 * 标组键的绑定值和原版「使用物品」相同时（默认都是鼠标右键），
	 * 拦掉潜行右击的原版交互，免得「既标组又开交易 / 喂食」。
	 *
	 * <p>只处理主手那一次：{@code Minecraft#startUseItem} 会按「主手 → 副手」各问一次，
	 * 主手这里一旦取消它就 {@code return} 了。按住不放时原版每 4 tick 重发一次交互，
	 * 这里每次都会拦（点数不会重复累加，标组只有 tick 轮询那一次）。
	 */
	@SubscribeEvent
	public static void onInteractionKeyMapping(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isUseItem() || event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		Player player = mc.player;
		if (player == null || mc.level == null || mc.screen != null) {
			return;
		}
		// 改键之后（绑定值和「使用物品」不同）右键完全不归我们管 —— 直接放过。
		if (!sameKeyAsUse(mc.options.keyUse)) {
			return;
		}
		// 只有「潜行 + 手持巨锤 + 准星指着生物」才拦，其余一律放过原版逻辑。
		if (!player.isShiftKeyDown() || player.isSpectator() || !SupernovaWarhammerMarks.holdsWarhammerMainHand(player)) {
			return;
		}
		LivingEntity target = pickedLivingEntity(mc);
		if (target == null || target == player) {
			return;
		}

		// 只取消原版交互；标组发包由 tick 轮询统一做（见 onClientTick）。
		event.setCanceled(true);
		event.setSwingHand(false);
	}

	/**
	 * 每 tick 轮询标组键：<b>潜行 + 按下标组键</b> = 切换准星生物的标组。
	 *
	 * <p>标组的<b>唯一</b>触发点（输入拦截只取消原版行为，不在这发包）。
	 * 界面打开时把攒下的 click 清掉，免得关掉界面后突然标一只生物。
	 */
	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		Player player = mc.player;

		if (player == null || mc.level == null || mc.screen != null) {
			drain();
			return;
		}

		if (!FullFunnyKeyMappings.MARK_CREATURE.consumeClick()) {
			return;
		}

		// 玩家要求的硬性前提：必须按住潜行键。
		if (!player.isShiftKeyDown() || player.isSpectator() || !SupernovaWarhammerMarks.holdsWarhammerMainHand(player)) {
			return;
		}

		LivingEntity target = pickedLivingEntity(mc);
		if (target == null || target == player) {
			return;
		}

		player.swing(SupernovaWarhammerMarks.warhammerHand(player));
		ClientPacketDistributor.sendToServer(new SupernovaMarkTargetMessage(target.getId()));
	}

	/** 标组键当前绑定的物理按键是否就是原版「使用物品」的按键（默认：都是鼠标右键）。 */
	private static boolean sameKeyAsUse(KeyMapping useKey) {
		return FullFunnyKeyMappings.MARK_CREATURE.getKey().equals(useKey.getKey());
	}

	/** 准星指着的那只生物；指着方块 / 空气 / 非生物时返回 {@code null}。 */
	private static LivingEntity pickedLivingEntity(Minecraft mc) {
		return mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof LivingEntity living
				? living
				: null;
	}

	/** 清掉积压的点击计数（只读不重建，键位实例是静态的）。 */
	private static void drain() {
		while (FullFunnyKeyMappings.MARK_CREATURE.consumeClick()) {
			// 故意的空循环：把攒下的 click 全消费掉。
		}
	}
}
