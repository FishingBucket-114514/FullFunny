package full_funny.client;

import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;

import full_funny.FullFunnyMod;
import full_funny.entity.WhirlwindLauncherEntity;

/**
 * <b>「镐子左键回收发射器」这一下点击，不要继续落到发射器背后的方块上。</b>
 *
 * <h2>要修的现象</h2>
 * 创造模式里拿着镐子左键回收旋风发射器，会把准星所对（也就是发射器背后）的方块一起打掉。
 * 生存模式里则是按住左键回收完之后，立刻开始挖背后那块方块。
 *
 * <h2>根因：原版的「持续攻击」会把这一次点击顺延给下一个目标</h2>
 * 客户端一次点击的处理顺序是：先 {@code keyAttack.consumeClick()} 走「攻击实体」
 * （发攻击包、走 {@code AttackEntityEvent}），紧接着 {@code continueAttack(...)}；
 * 后者只看「左键现在还按着吗」，<b>不看前一步打的是什么</b>。回收是服务端完成的，
 * 发射器被移除后客户端下一帧的射线就落到背后的方块上；只要鼠标还没松开，
 * {@code continueAttack} 就会走 {@code continueDestroyBlock} —— 创造模式里那是<b>瞬间破坏</b>，
 * 于是「回收发射器」变成了「回收发射器 + 挖掉后面的方块」。
 *
 * <h2>修法：把「这次按下」标记成已经用完，直到松开为止</h2>
 * <ul>
 *   <li>客户端侧收到 {@link AttackEntityEvent}（目标 = 发射器、主手 = 镐子）时置位
 *       {@link #suppressBlockBreaking}。这就是回收那一下；</li>
 *   <li>置位期间取消 NeoForge 的 {@link InputEvent.InteractionKeyMappingTriggered}
 *       （{@code startAttack} / {@code continueAttack} 都会先问它）：取消后
 *       {@code continueDestroyBlock} 根本不会被调用，也就不会发
 *       {@code ServerboundPlayerActionPacket(START_DESTROY_BLOCK)}，服务端自然不会破坏方块。
 *       同时 {@code setSwingHand(false)}，避免被取消后原版还补一次挥臂 / 方块粒子；</li>
 *   <li>鼠标松开（或玩家退出世界）后由 {@link ClientTickEvent.Post} 复位，
 *       下一次点击该挖方块照常挖，不做任何长期限制。</li>
 * </ul>
 *
 * <p><b>为什么只挂客户端事件</b>：破坏方块是客户端发起的（{@code MultiPlayerGameMode}），
 * 服务端只是执行收到的包；把包掐掉最直接。这个类带 {@code @OnlyIn(Dist.CLIENT)} +
 * {@code @EventBusSubscriber(value = Dist.CLIENT)}，专用服务端根本不会加载它。
 *
 * <p><b>为什么不在回收时直接改 {@code Minecraft#missTime}</b>：那是私有的「打空冷却」，
 * 到时间就会自己结束；而这里要表达的是「<b>这一次按下</b>已经用掉了」——按住不放也不该
 * 顺着挖后面的方块，一松开就恢复，语义正好对应。
 *
 * <p>26.1.2 迁移：{@code Level#isClientSide} 字段已私有化，改用方法 {@code isClientSide()}。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherRetractClickGuard {

	/** 本次「按下左键」是否已经花在回收发射器上（true 期间不处理方块破坏）。 */
	private static boolean suppressBlockBreaking;

	private WhirlwindLauncherRetractClickGuard() {
	}

	/**
	 * 客户端预测的这一下左键命中了发射器，且主手是镐子 ⇒ 就是回收那一下。
	 *
	 * <p>{@code isClientSide()} 判断是必要的：单人游戏里集成服务端也会 post 同一个事件，
	 * 那个 pass 的 {@code player} 是 {@code ServerPlayer}；只有客户端这个 pass 才对应
	 * 本地玩家的真实点击。
	 */
	@SubscribeEvent
	public static void onAttackEntity(AttackEntityEvent event) {
		if (!(event.getTarget() instanceof WhirlwindLauncherEntity)) {
			return;
		}
		if (!event.getEntity().level().isClientSide()) {
			return;
		}
		if (!WhirlwindLauncherEntity.isPickaxe(event.getEntity().getMainHandItem())) {
			return;
		}
		suppressBlockBreaking = true;
	}

	/**
	 * 按住左键期间原版每刻都会问一次；取消 = 这一下不对任何方块生效。
	 *
	 * <p>{@link InputEvent.InteractionKeyMappingTriggered#isAttack()} 已经涵盖
	 * 「鼠标左键 + 主手」，与 {@code Minecraft#continueAttack} 传进来的参数一致。
	 */
	@SubscribeEvent
	public static void onClickInput(InputEvent.InteractionKeyMappingTriggered event) {
		if (!suppressBlockBreaking || !event.isAttack()) {
			return;
		}
		event.setCanceled(true);
		// 被取消后原版仍会按这个标志补挥臂 / 方块命中粒子，这里一起关掉。
		event.setSwingHand(false);
	}

	/** 松开左键（或离开世界）就复位，保证下一次点击完全正常。 */
	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		if (!suppressBlockBreaking) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || !mc.options.keyAttack.isDown()) {
			suppressBlockBreaking = false;
		}
	}
}
