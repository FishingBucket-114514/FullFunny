package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.entity.WhirlwindLauncherEntity;

/**
 * <b>站在旋风发射器顶面上的玩家，渲染时跟着本体一起上下浮动。</b>
 *
 * <p>玩家要求：「托着玩家时玩家位置也会随着模型的发射器部分的变化而变化（y坐标）」。
 *
 * <h3>为什么必须单独做一次渲染补偿</h3>
 * 本体（模型里的 {@code block}）有一层<b>纯视觉</b>的待机浮动
 * （{@code WhirlwindLauncherRenderer#bodyBobWorldOffset}，世界 ±0.03×0.8 格、30 刻一个来回），
 * 但这层浮动<b>只写在那一次绘制的 PoseStack 里</b>：
 * <ul>
 *   <li>实体的真实坐标不变（服务端/客户端都不会因为浮动而 {@code setPos}）；</li>
 *   <li>碰撞箱顶面也不变（永远是 {@code y + 1.375}，见 {@code FullFunnyModEntities}），
 *       玩家站着时脚底就钉在这个高度上。</li>
 * </ul>
 * 于是画面上「本体在浮、玩家不动」—— 玩家看起来和脚下的发射器脱开了。
 *
 * <h3>为什么不能直接用 {@code setPos} 改玩家真实 Y</h3>
 * 试过把同一个浮动量加进玩家坐标（在 {@code carryStandingPlayers} 里）会立刻出问题：
 * <ol>
 *   <li>玩家自己的 tick 每刻都会施加重力（约 0.08 格/刻），远大于浮动的每刻增量
 *       （最大约 0.03×0.8×2π/30 ≈ 0.005 格/刻）⇒ 玩家被抬高后下一脚就落回碰撞箱顶面，
 *       屏幕上是<b>锯齿式抖动</b>，不是平滑浮动；</li>
 *   <li>浮动往下时玩家会被压进碰撞箱里，实体的碰撞解算又会把人往上顶。</li>
 * </ol>
 * 所以这里只改<b>渲染姿态</b>：{@link RenderPlayerEvent.Pre} 的 PoseStack 此时已经
 * 由 {@code EntityRenderDispatcher} 平移到玩家的插值位置，且是世界对齐的，
 * 直接 {@code translate(0, 浮动量, 0)} 就能让玩家模型（连同手持物、名字牌、其它层）
 * 跟着本体浮，而真实坐标、碰撞、寻路、服务端判定全部保持原样。
 *
 * <h3>只在「站在顶面上」时生效</h3>
 * 判据复用实体里的 {@link WhirlwindLauncherEntity#isPlayerStandingOnTop(Player)}
 * （与 {@code carryStandingPlayers} 同一套水平/竖直容差），所以：
 * <ul>
 *   <li>站在旁边、跳在半空、坐船 / 被别的载具带着走（{@code isPassenger()}）都不会被加偏移；</li>
 *   <li>刚走上去 / 刚跳下来的那一两刻，容差（−0.35 .. +0.30 格）保证过渡自然，
 *       不会在边缘闪一下。</li>
 * </ul>
 *
 * <h3>26.1.2 迁移：不再直接从事件拿实体</h3>
 * <p>26.1.2 的实体渲染拆成「提取渲染状态 → 提交绘制」两段，{@link RenderPlayerEvent.Pre}
 * 现在只带 {@link AvatarRenderState}（不再有 {@code getEntity()}），实体本身在渲染阶段根本
 * 不在手边。好在 {@code AvatarRenderer} 提取状态时会写 {@code state.id = entity.getId()}，
 * 所以这里用实体 id 从客户端世界反查玩家 —— O(1) 的按 id 查表，不额外分配。
 * {@code getPoseStack()} / {@code getPartialTick()} 仍然在，渲染补偿的做法一字未变。
 *
 * <p>⚠️ 本类只在物理客户端加载（{@code @EventBusSubscriber(value = Dist.CLIENT)}），
 * 并且完全不动任何游戏状态：删掉它只是「玩家不再跟着浮」，不会影响发射器的任何功能。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherCarriedBob {

	/**
	 * 搜索「玩家脚下那台发射器」时给玩家碰撞箱加的余量（格）。
	 *
	 * <p>水平方向：玩家宽 0.6 格、发射器宽 1.0 格，玩家站在边缘时两个碰撞箱只在角上挨着，
	 * 原版 {@code AABB#intersects} 对「正好相切」不算相交，所以给 0.35 格；
	 * 竖直方向：玩家脚底正好在发射器顶面上（相切），给 0.5 格就足够把整台发射器框进来。
	 */
	private static final double SEARCH_INFLATE_XZ = 0.35D;

	/** 竖直方向的搜索余量，见 {@link #SEARCH_INFLATE_XZ}。 */
	private static final double SEARCH_INFLATE_Y = 0.5D;

	private WhirlwindLauncherCarriedBob() {
	}

	@SubscribeEvent
	public static void onRenderPlayer(RenderPlayerEvent.Pre<?> event) {
		Player player = renderedPlayer(event.getRenderState());
		if (player == null) {
			return;
		}
		WhirlwindLauncherEntity launcher = findLauncherUnder(player);
		if (launcher == null) {
			return;
		}
		// 与渲染器同一份相位（tickCount + partialTick），帧间连续；世界偏移的符号/缩放
		// 也由渲染器那个方法统一解释（本地 +Y 经过 scale(-1,-1,1) 后落到世界是 -Y）。
		float offset = WhirlwindLauncherRenderer.bodyBobWorldOffset(launcher.tickCount + event.getPartialTick());
		if (offset != 0.0F) {
			event.getPoseStack().translate(0.0D, offset, 0.0D);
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

	/**
	 * 找出「{@code player} 此刻站在其顶面上的那台发射器」；没有则返回 {@code null}。
	 *
	 * <p>一台发射器宽 1.0 格、玩家宽 0.6 格，正常只会命中 ≤1 台；万一命中多台
	 * （叠放 / 相邻），取第一个满足站立案的 —— 与 {@code carryStandingPlayers} 的遍历顺序
	 * 无关紧要（它们的浮动相位各自独立，玩家只可能真正站在其中一台上）。
	 */
	private static WhirlwindLauncherEntity findLauncherUnder(Player player) {
		AABB search = player.getBoundingBox().inflate(SEARCH_INFLATE_XZ, SEARCH_INFLATE_Y, SEARCH_INFLATE_XZ);
		for (WhirlwindLauncherEntity launcher : player.level()
				.getEntitiesOfClass(WhirlwindLauncherEntity.class, search)) {
			if (launcher.isPlayerStandingOnTop(player)
					&& FullFunnyConfig.isCarryable(player, launcher.getOwnerUUID(), launcher.isBound())) {
				return launcher;
			}
		}
		return null;
	}
}
