package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

import full_funny.FullFunnyMod;
import full_funny.FullFunnyConfig;
import full_funny.entity.ThrowingDiscEntity;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscReach;
import full_funny.util.DiscTargeting;
import full_funny.util.HeavyDiscReference;

/**
 * <b>飞盘的射程指示器</b> —— 画在快捷栏右侧（原版攻击指示器的位置再往右一点）。
 *
 * <p>玩家要求（最新版）—— 满盘（填充）判定 = 以下三条<b>任一</b>成立：
 * <ol>
 *   <li>手里的飞盘<b>扔出去能击中生物</b>：准星指着的生物在飞盘能飞到的范围内
 *       （{@link DiscReach 按材质区分的射程} + 寻猎等级，见 {@link #reachRange}）</li>
 *   <li>有生物<b>被设为寻猎 / 重盘的点名目标</b>（{@link DiscTargetClient#hasMark()}）</li>
 *   <li>寻猎 / 重盘<b>当前锁定了攻击目标</b>（{@link DiscTargetClient#attackTarget()}）</li>
 * </ol>
 * <ul>
 *   <li>上述任一成立 ⇒ 显示手里这枚飞盘<b>物品本体图标</b>；</li>
 *   <li>三条都不成立 ⇒ 显示玩家给的那张<b>空飞盘</b>图标；</li>
 *   <li>手里不是飞盘 ⇒ 什么都不画。</li>
 * </ul>
 *
 * <p>所以只要手里拿着飞盘，指示器旁边<b>永远有一个格子</b>：满盘 = 打得着，空盘 = 打不着。
 * 这样不用盯着距离数字，扫一眼就知道现在能不能扔。
 *
 * <p><b>手里拿任意一种飞盘都要显示</b>：以前这里只认「重盘本体」，普通飞盘（哪怕背包里有重盘、
 * 能借到重击特性）指到生物也不出图标 —— 那是 bug，射程提示属于「飞盘」这个大类，不是重盘专属。
 * 图标本身用 {@code graphics.item(held)} 画手里那枚飞盘，所以木 / 铁 / 金 / 下界合金显示各自的贴图。
 *
 * <p><b>为什么探测射线比射程长：</b>如果射线长度就等于射程，
 * 那么射线本身就打不到更远的目标 —— 「超出射程」分支永远进不去，灰色图一形同虚设。
 * 所以探测用 {@link #PROBE_RANGE}（80 格），先找到「看着的那只」，再拿它的距离和射程比。
 *
 * <p><b>为什么用客户端自己射线，而不是服务端同步一个目标 id：</b>这只是个 HUD 提示，
 * 每帧都在变；服务端每刻同步一次反而更重、还会有一帧到两帧的滞后。客户端用与出手时
 * <b>同一个</b> {@link DiscTargeting#lookedAt} 做判定，看到什么就显示什么，和实际锁定结果一致。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class DiscRangeIndicator {

	/** 打不着 / 没瞄人时画的「空飞盘」图标 —— 玩家给的「图一」，16 × 16。 */
	private static final Identifier OUT_OF_RANGE_ICON = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/mace_throwing_disc_out_of_range.png");

	/** 图标尺寸（原版物品图标 16 × 16）。 */
	private static final int ICON_SIZE = 16;

	/**
	 * 距快捷栏右端的偏移。
	 *
	 * <p>原版热键栏宽 182（半宽 91），hotbar 模式下的攻击指示器画在 {@code 91 + 6} 处、
	 * 16 × 16；这里再往右挪一格多一点，两者同时出现时不会叠在一起。
	 */
	private static final int HOTBAR_RIGHT_OFFSET = 91 + 24;

	/**
	 * 与攻击指示器同一水平线。
	 *
	 * <p>原版 hotbar 模式的攻击指示器是 <b>18 × 18</b>，画在 {@code guiHeight - 20}；
	 * 我们的飞盘图标是 <b>16 × 16</b>，如果也按 {@code -20} 顶对齐，看起来会比指示器高 2 像素。
	 * 玩家要求「下移一点、和指示器齐平」⇒ 画在 {@code guiHeight - 18}，底边和 18 高的指示器对齐。
	 */
	private static final int HOTBAR_Y_OFFSET = 18;

	/**
	 * 每 tick 只算一次判定结果（HUD 是每帧画的，60~200 fps 下没必要帧帧做 64 格实体射线）。
	 *
	 * <p>顺带解决「帧间抖动」：实体位置逐帧插值，若每帧重算，图标会在满盘 / 空盘之间闪。
	 * 按 tick 缓存后，一秒只变 20 次，观感和实际锁定节奏一致。
	 */
	private static int cachedTick = Integer.MIN_VALUE;
	private static Player cachedPlayer;
	private static LivingEntity cachedTarget;

	private DiscRangeIndicator() {
	}

	@SubscribeEvent
	public static void onRenderGuiPost(RenderGuiEvent.Post event) {
		Minecraft minecraft = Minecraft.getInstance();
		Player player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.screen != null || minecraft.options.hideGui) {
			return;
		}

		// 手里不是飞盘（任意材质、含重盘）就什么都不显示
		ItemStack held = heldDisc(player);
		if (held.isEmpty()) {
			SupernovaWarhammerClientGlow.setIndicatorOutline(null);
			return;
		}
		// ★ 配置：玩家可以在「飞盘」页关掉这个指示器。
		if (!FullFunnyConfig.discIndicatorEnabled()) {
			SupernovaWarhammerClientGlow.setIndicatorOutline(null);
			return;
		}

		// ★ 与投掷共用同一个锁定口径：准星直接指着的目标优先，否则在空地落点半径 n 内找。
		//   指示器亮的这一刻，扔出去的飞盘锁定的就是这一只，并且它会跟着描边。
		double reach = reachRange(minecraft, held);
		int hunting = huntingLevel(minecraft, held);
		if (player != cachedPlayer || player.tickCount != cachedTick) {
			cachedPlayer = player;
			cachedTick = player.tickCount;
			cachedTarget = DiscTargeting.huntingTarget(player, reach, hunting);
		}
		// ★ 白色描边是「寻猎锁定目标」的提示：没有寻猎附魔就不该给任何生物描边。
		//   HUD 的满盘 / 空盘图标照旧按射程显示，只是不写这条额外描边。
		SupernovaWarhammerClientGlow.setIndicatorOutline(hunting > 0 ? cachedTarget : null);
		// 缓存的目标可能在两个 tick 之间被移除了，用之前确认一下
		LivingEntity target = cachedTarget != null && !cachedTarget.isRemoved() ? cachedTarget : null;

		GuiGraphicsExtractor graphics = event.getGuiGraphics();
		int x = graphics.guiWidth() / 2 + HOTBAR_RIGHT_OFFSET;
		int y = graphics.guiHeight() - HOTBAR_Y_OFFSET;

		// ★ 玩家要求：满盘（填充）判定 = 以下三条任一成立：
		//   (1) 手里这枚飞盘扔出去能击中准星瞄准的生物（在射程内）—— 与出手锁定同一口径；
		//   (2) 有生物被设为寻猎 / 重盘的点名目标（DiscTargetClient#hasMark）；
		//   (3) 寻猎 / 重盘当前锁定了攻击目标（DiscTargetClient#attackTarget）。
		// 三者是「或」关系：任一成立就画满盘，三条都不成立才画空盘。
		boolean throwHits = target != null && player.distanceTo(target) <= reach;
		boolean markedTarget = DiscTargetClient.hasMark();
		boolean lockedTarget = DiscTargetClient.attackTarget() != null;
		if (throwHits || markedTarget || lockedTarget) {
			// 画手里这枚飞盘的物品图标（带附魔光效、数量角标照旧）
			graphics.item(held, x, y);
		} else {
			// 三条都不成立：画空盘图标
			graphics.blit(RenderPipelines.GUI_TEXTURED, OUT_OF_RANGE_ICON,
					x, y, 0.0F, 0.0F, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);
		}
	}

	/**
	 * 这枚飞盘实际能飞到多远（格）。
	 *
	 * <p>和出手锁定<b>同一个函数</b>（{@link ThrowingDiscEntity#reachRange})：
	 * 材质射程（{@link DiscReach}：铜 24 / 铁 32 / 钻石 = 幽匿 = 末影 40 / 下界合金 = 重盘 48 / 金 64）
	 * 再加寻猎每级 1 格。所以这里画满盘的判定，和扔出去之后服务端会不会锁住这只怪完全等价。
	 *
	 * <p>客户端读附魔注册表理论上一定存在；万一数据包还没同步好（进世界那一瞬），
	 * 退回「没有寻猎」，HUD 不能因为查附魔把渲染循环抛崩。
	 */
	private static double reachRange(Minecraft minecraft, ItemStack held) {
		// ★ 玩家要求：带忠诚的飞盘，指示器按「跟随飞盘的攻击范围」充满，
		//   而不是投掷射程 —— 忠诚形态靠环绕体攻击，射程是 DiscOrbit.seekRadius
		//   （飞盘 7.5+3.5n，水中 ×1.5），不是材质的 24~64 格。这样所见生物在
		//   跟随盘够得到的地方才亮满盘，和右键点名 / 环绕体索敌同一口径。
		if (minecraft.level != null && minecraft.player != null) {
			try {
				int loyalty = DiscOrbit.loyalty(held, minecraft.level.registryAccess());
				if (loyalty > 0) {
					return DiscOrbit.seekRadius(held, loyalty, minecraft.player.isInWater());
				}
			} catch (RuntimeException ignored) {
				// 附魔注册表还没同步好：退回下面的投掷射程兜底。
			}
		}
		return ThrowingDiscEntity.reachRange(held, huntingLevel(minecraft, held));
	}

	/** 手里这枚飞盘的寻猎等级（附魔表还没同步好时退回 0，HUD 不能因此抛崩）。 */
	private static int huntingLevel(Minecraft minecraft, ItemStack held) {
		if (minecraft.level == null) {
			return 0;
		}
		try {
			return DiscEnchantments.level(minecraft.level.registryAccess(), held,
					DiscEnchantments.HUNTING);
		} catch (RuntimeException ignored) {
			return 0;
		}
	}

	/** 主手 / 副手里的飞盘（两种都没有就返回空栈）。 */
	private static ItemStack heldDisc(Player player) {
		ItemStack main = player.getMainHandItem();
		if (HeavyDiscReference.isThrowingDisc(main)) {
			return main;
		}
		ItemStack off = player.getOffhandItem();
		return HeavyDiscReference.isThrowingDisc(off) ? off : ItemStack.EMPTY;
	}
}
