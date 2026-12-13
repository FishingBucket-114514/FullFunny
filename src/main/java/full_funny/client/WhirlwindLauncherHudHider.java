package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

import full_funny.FullFunnyMod;
import full_funny.client.gui.WhirlwindLauncherScreen;

/**
 * <b>「看不见」的那一类遮挡：HUD、第一人称的手、以及玩家作为弹药时的整具模型。</b>
 *
 * <h3>① 发射器界面打开时</h3>
 * 把原版 HUD（准星、快捷栏、血条……）整层关掉：原版绘制顺序是「先 HUD，再 Screen」，
 * 发射器界面在取景框以外只盖了一层压暗的黑色，于是屏幕正中的原版<b>准星</b>会透出来、
 * 底部的<b>快捷栏</b>也会压在 GUI 贴图上。
 * {@link RenderGuiEvent.Pre} 是可取消事件，取消后 HUD 图层不画，
 * 但 Screen 本身（{@code ClientHooks#drawScreen}）照常绘制。
 * <p>★ 本次调整：<b>第一人称的手 / 手持物不再跟着一起隐藏</b>（玩家要求「打开 GUI 后不要藏手持物」）。
 * 手在世界层（{@code renderLevel}）之后才轮到 GUI 绘制，所以它只会出现在界面底层，
 * 不会被画到按钮上面。
 *
 * <h3>② 玩家自己是这颗弹药时（★ 本单）</h3>
 * 玩家原话：「隐藏玩家模型 手持物品 身上的装备」。分两层处理：
 * <ul>
 *   <li><b>别人 / 自己第三人称</b>：{@link RenderPlayerEvent.Pre} 直接 {@code setCanceled(true)}，
 *       整个玩家渲染器都不跑 —— 模型、装备层（头盔 / 胸甲 / 护腿 / 靴子）、
 *       主手 / 副手物品、披风、名字牌<b>一次全没</b>。比逐层取消稳，也不会漏掉模组加的层。</li>
 *   <li><b>自己第一人称</b>：手是单独一层（{@link RenderHandEvent}），取消它。</li>
 * </ul>
 *
 * <p>为什么还要在客户端拦一遍（服务端已经 {@code setInvisible(true)} 了）：
 * 隐身对「自己看自己」的边角情况（第三人称 / 部分光影模组）不一定生效，
 * 而且发射出去之后本体的可见性会被 {@code releaseCapturedPlayer} 重置 ——
 * 客户端这一层是<b>兜底</b>，保证只要「我是弹药」就一定看不见。
 *
 * <h2>26.1.2 迁移：{@code RenderPlayerEvent.Pre} 不再直接带实体</h2>
 * <p>新的事件只带 {@link AvatarRenderState}（提取渲染状态与提交绘制已经拆成两段）。
 * {@code AvatarRenderer} 提取状态时会写 {@code state.id = entity.getId()}，
 * 所以这里用实体 id 从客户端世界反查玩家，再走原来那套
 * 「隐身 + 无重力 / 被某台发射器当成弹药」的判定 —— 判据和语义完全不变。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherHudHider {

	private WhirlwindLauncherHudHider() {
	}

	@SubscribeEvent
	public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
		if (isLauncherScreenOpen()) {
			event.setCanceled(true);
		}
	}

	@SubscribeEvent
	public static void onRenderHand(RenderHandEvent event) {
		// ★ 本次调整：界面打开时<b>不再</b>隐藏第一人称的手 / 手持物（玩家要求保留）。
		//   只有「自己就是这颗弹药」时才藏 —— 那时人已经被钉在壳体里、整具模型都不可见，
		//   再画一只手会浮在炮口前面。
		if (isAmmoPlayer(Minecraft.getInstance().player)) {
			event.setCanceled(true);
		}
	}

	/**
	 * <b>★ 本单：玩家作为弹药时，整具模型（连装备 / 手持物）都不画。</b>
	 *
	 * <p>取消 {@link RenderPlayerEvent.Pre} 等于跳过玩家渲染器，于是本体模型、
	 * 四个装备层、主副手物品层、披风 / 鞘翅层、名字牌全部不出画 ——
	 * 这正是「隐藏玩家模型、手持物品、身上的装备」想要的效果。
	 */
	@SubscribeEvent
	public static void onRenderPlayer(RenderPlayerEvent.Pre<?> event) {
		Player player = renderedPlayer(event.getRenderState());
		if (player != null && isAmmoPlayer(player)) {
			event.setCanceled(true);
		}
	}

	/**
	 * 渲染状态 → 玩家实体（26.1.2 的渲染状态不持有实体引用，靠 {@code AvatarRenderState#id} 反查）。
	 *
	 * @return 反查不到（不在世界里 / 实体已卸载）时返回 {@code null}
	 */
	private static Player renderedPlayer(AvatarRenderState state) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return null;
		}
		return level.getEntity(state.id) instanceof Player player ? player : null;
	}

	private static boolean isLauncherScreenOpen() {
		return Minecraft.getInstance().screen instanceof WhirlwindLauncherScreen;
	}

	/**
	 * <b>{@code player} 现在是不是「某台发射器里装着的弹药」。</b>
	 *
	 * <p>两种情况都算：
	 * <ol>
	 *   <li><b>装填中</b>：玩家被钉在发射位里 → 附近那台发射器的 {@code CapturedPlayer} 就是他
	 *       （{@link WhirlwindLauncherDriverInput#findDrivenLauncher}，客户端能读到同步过来的 UUID）；</li>
	 *   <li><b>飞行中</b>：发射器在整段弹道里把玩家保持 {@code setInvisible(true) + setNoGravity(true)}
	 *       （见 {@code fireCapturedPlayer} / {@code endBoost}），这两项都是同步字段，
	 *       客户端直接读得到，不必再引入一个新的自定义状态位。</li>
	 * </ol>
	 *
	 * <p>⚠️ 飞行那一条对「喝了隐身药水 + 飘浮」的普通玩家也会成立，但那是极端叠加，
	 * 观感上本来就该看不见，不额外区分。
	 */
	public static boolean isAmmoPlayer(Player player) {
		if (player == null || player.level() == null) {
			return false;
		}
		// 快速短路：绝大多数渲染调用都在这里返回（只是读两个同步字段，零分配、零实体查询）。
		if (!player.isInvisible()) {
			return false;
		}
		// 装填中（捕获时就设了 invisible + noGravity）与飞行中（整段弹道保持这两项）都命中。
		if (player.isNoGravity()) {
			return true;
		}
		// 兜底：万一 noGravity 被别的路径改回去了，再用「本发射器的 CapturedPlayer 是我」确认一次。
		return WhirlwindLauncherDriverInput.findDrivenLauncher(player) != null;
	}
}
