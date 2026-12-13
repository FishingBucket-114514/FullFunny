package full_funny.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;

import full_funny.FullFunnyMod;

/**
 * <b>本单第 2 条：手持拴绳右键「方块顶面」→ 让它寻路过去，到达后丢失绑定。</b>
 *
 * <h2>交互表</h2>
 * <table border="1">
 *   <caption>手持拴绳（{@link Items#LEAD}）时的右键</caption>
 *   <tr><th>操作</th><th>结果</th><th>由谁处理</th></tr>
 *   <tr><td>右键<b>实体</b>（那只旋风发射器）</td>
 *       <td>绑定 / 解绑（既有行为，一字未动）</td>
 *       <td>{@link WhirlwindLauncherBind}（{@code EntityInteract}）</td></tr>
 *   <tr><td><b>右键方块顶面</b>（{@link Direction#UP}）且<b>自己名下绑了</b>一只</td>
 *       <td><b>那一只</b>进入「前往目标点」：寻路到 {@code clickedPos.above()} 的中心，
 *           到达后<b>丢失绑定</b></td>
 *       <td>本类（{@code UseItemOnBlockEvent}）</td></tr>
 *   <tr><td>右键方块顶面，但<b>没有</b>绑定的发射器</td>
 *       <td><b>什么都不做</b>，并且<b>不取消事件</b>（让原版照旧处理）</td>
 *       <td>本类只读不写</td></tr>
 *   <tr><td>右键方块<b>侧面 / 底面</b></td>
 *       <td>完全不管（原版行为：见下面「原版对「拴绳右键方块」本来做什么」）</td>
 *       <td>原版</td></tr>
 *   <tr><td>手里<b>不是</b>拴绳</td>
 *       <td>完全不管，一行都不碰事件状态</td>
 *       <td>原版 / 其它模组</td></tr>
 *   <tr><td><b>潜行</b> + 手上任何东西</td>
 *       <td>完全不管（与另外两个交互类保持同一条「潜行一律放行」的规矩）</td>
 *       <td>原版 / 本实体自己的交互</td></tr>
 * </table>
 *
 * <h2>原版对「拴绳右键方块」本来做什么（源码核对，玩家点名要说明）</h2>
 * {@code net.minecraft.world.item.LeadItem#useOn}（{@code LeadItem.java:23-38}）：
 * <pre>
 *   BlockState blockstate = level.getBlockState(clickedPos);
 *   if (blockstate.is(BlockTags.FENCES)) {           ← 只认「栅栏」
 *       if (!level.isClientSide &amp;&amp; player != null) { bindPlayerMobs(player, level, clickedPos); }
 *       return InteractionResult.sidedSuccess(level.isClientSide);
 *   }
 *   return InteractionResult.PASS;                   ← 其它所有方块：什么都不做
 * </pre>
 * 也就是说：<b>原版对「拴绳右键方块顶面」本身没有任何行为</b>，
 * 「挂上去」这件事只发生在<b>被点方块是栅栏</b>（{@code BlockTags.FENCES}）时
 * ——而且挂的也不是方块，是 {@code LeashFenceKnotEntity}（栅栏结），
 * 并且它只处理 {@code Leashable} 且当前就被这名玩家拴着的生物
 * （{@code leashableInArea(..., getLeashHolder() == player)}）。
 * 本实体的 {@code canBeLeashed()} 恒为 false ⇒ 它<b>永远</b>不会出现在那个集合里，
 * 所以即使玩家拿拴绳点栅栏，也不会有任何东西被挂到方块上（既有的设计，本次未改动）。
 *
 * <p>因此本类的介入<b>唯一</b>覆盖到的原版行为是「点栅栏 = 把名下的宠物拴到栅栏结上」
 * （见下面「取舍」一节，这一条已如实记录在交付说明里）。
 *
 * <h2>为什么用 {@code UseItemOnBlockEvent} 的 {@code ITEM_BEFORE_BLOCK} 阶段</h2>
 * 与 {@link WhirlwindLauncherPlacement} 同一套路，三条理由：
 * <ol>
 *   <li>它是 NeoForge 为「右击方块」提供的三段式事件里<b>最早</b>的一段
 *       （{@code ItemStack#onItemUseFirst} → {@code BlockBehaviour#useItemOn} →
 *       {@code Item#useOn}），在这一段 {@code cancelWithResult(SUCCESS)} 可以一次性挡掉
 *       后面两段（{@link UseItemOnBlockEvent#cancelWithResult} 的文档写明：
 *       {@code SUCCESS} 会「阻止后续类型的交互尝试」）。于是在这里取消，
 *       {@code LeadItem#useOn} 那个栅栏分支<b>根本不会被执行</b>；</li>
 *   <li>它带着本类需要的全部信息：{@link UseItemOnBlockEvent#getPos()}（被点方块）、
 *       {@link UseItemOnBlockEvent#getFace()}（被点面）、{@link UseItemOnBlockEvent#getHand()}、
 *       {@link UseItemOnBlockEvent#getUseOnContext()}；</li>
 *   <li>它与放置逻辑<b>互斥</b>（一个认拴绳、一个认发射器物品），两者放在同一个阶段
 *       不会互相吞掉：本类第一步就把「不是拴绳」的全部 return。</li>
 * </ol>
 *
 * <h2>只在服务端改世界</h2>
 * 事件两端都会 post。世界状态的改动（{@code beginGoto}）只在
 * {@code !level.isClientSide} 时执行；客户端只做一件事：如果这一下确实被我们接管了
 * （说明服务端也有绑定的发射器……客户端拿不到这个结论），客户端不取消事件 ——
 * 让原版自己跑完它的客户端那一半（{@code LeadItem#useOn} 在客户端对非栅栏方块返回 PASS，
 * 什么也不会发生）。这样<b>不需要</b>任何额外的同步字段：
 * 「有没有进入前往目标点」这个状态只影响服务端的位置与绑定，客户端会通过
 * 既有的实体位置同步与 {@code DATA_OWNER_UUID} 同步字段自动跟上
 * （解绑后轮廓消失、重力恢复、停止跟随，全部是既有同步字段的效果）。
 *
 * <h2>取舍（如实记录）</h2>
 * <ul>
 *   <li><b>只在「被点面 = 顶面」时接管</b>：玩家明确写的是「右键方块顶面」。
 *       点侧面/底面时本类直接 return（不取消），原版照旧 —— 于是
 *       「拴绳点栅栏侧面」这类原生操作完全不受影响；</li>
 *   <li><b>点栅栏顶面且手上是拴绳时会抢掉原版的「把宠物拴到栅栏上」</b>：
 *       这是本条件（顶面 + 拴绳）与原版唯一重叠的地方。我们选择接管，理由是
 *       玩家在本模组里拿拴绳点方块顶面的第一意图是「派发射器过去」，
 *       而「拴栅栏」有更明确的替代手法（对着栅栏侧面点，或先走到栅栏根下）。
 *       如果将来要避免这个重叠，把 {@link #onUseItemOnBlock} 里的
 *       「被点方块是 {@code BlockTags.FENCES} 就 return」加回去即可（一行）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherBindNBlock {

	private WhirlwindLauncherBindNBlock() {
	}

	@SubscribeEvent
	public static void onUseItemOnBlock(UseItemOnBlockEvent event) {
		// 只处理「原版方块交互之前」这一个阶段（理由见类注释）
		if (event.getUsePhase() != UseItemOnBlockEvent.UsePhase.ITEM_BEFORE_BLOCK) {
			return;
		}
		// 只处理主手：副手拿拴绳不属于玩家描述的姿势，也让「一次右键只处理一次」成立
		if (event.getHand() != InteractionHand.MAIN_HAND) {
			return;
		}
		ItemStack held = event.getItemStack();
		if (held.isEmpty() || !held.is(Items.LEAD)) {
			// 手里不是拴绳 → 一行都不碰事件状态，完整放行给原版与其它模组
			return;
		}
		// 潜行时不接管：与另外两个交互类保持同一条规矩（潜行留给自己/原版）
		if (event.getUseOnContext().isSecondaryUseActive()) {
			return;
		}
		// 玩家要求的是「方块顶面」；侧面/底面不接管，原版照旧（含拴绳点栅栏）
		if (event.getFace() != Direction.UP) {
			return;
		}
		Player player = event.getPlayer();
		if (player == null) {
			return;
		}
		// 只在服务端改世界（事件两端都会 post；改状态的只有下面这一支）
		if (event.getLevel().isClientSide()) {
			return;
		}

		// ---- 目标格 = 被点方块上面那一格（玩家要求：clickedPos.above() 的中心）----
		BlockPos goal = event.getPos().above();
		if (!event.getLevel().isInWorldBounds(goal)) {
			return;
		}

		// ---- 找「这名玩家当前绑定的那一只」----
		WhirlwindLauncherEntity bound = WhirlwindLauncherEntity.findBoundFor(player);
		if (bound == null) {
			// ★ 玩家要求：没有绑定的发射器 → 什么都不做（绝不误绑）。
			//   注意这里【不取消】事件：手上是拴绳、点的是方块顶面，原版该做什么就做什么。
			return;
		}

		boolean started = bound.beginGoto(goal);
		if (!started) {
			return;
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] goto start: entity={} owner={} from=({}, {}, {}) goal=({}, {}, {}) "
						+ "distance={}",
				bound.getId(), player.getGameProfile().name(),
				String.format("%.4f", bound.getX()), String.format("%.4f", bound.getY()),
				String.format("%.4f", bound.getZ()),
				goal.getX(), goal.getY(), goal.getZ(),
				String.format("%.4f",
						Math.hypot(goal.getX() + 0.5D - bound.getX(), goal.getZ() + 0.5D - bound.getZ())));

		// 取消并报告成功：客户端摆手臂、服务端不再走 BLOCK / ITEM_AFTER_BLOCK 两个阶段
		// （于是 LeadItem#useOn 的栅栏分支不会执行，见类注释的取舍）。
		// 26.1.2：ItemInteractionResult 已并入 InteractionResult（SUCCESS 语义不变）
		event.cancelWithResult(InteractionResult.SUCCESS);
	}
}
