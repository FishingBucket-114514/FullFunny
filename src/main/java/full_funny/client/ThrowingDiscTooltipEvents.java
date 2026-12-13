package full_funny.client;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;
import full_funny.util.DiscOrbit;
import full_funny.util.HeavyDiscReference;
import full_funny.util.SculkDiscTraits;

/**
 * <b>「飞盘」一族的 Shift 介绍文本 + 碰撞伤害。</b>
 *
 * <p>和重锤一样：不按 Shift 时只有一行「按下[Shift]以显示详细信息」，按住 Shift 才展开，
 * 而且用 {@link ItemTooltipEvent} 插在<b>物品名正下方</b>（下标 1），不是追加到属性 / 附魔后面。
 *
 * <h3>文本格式（玩家指定）</h3>
 * <ul>
 *   <li><b>重盘</b>：灰 {@code -飞盘 重锤-} → 金色金句 → 灰色机制说明 → <b>一个空行</b>
 *       → 深绿（{@code §2}）「X 碰撞伤害」；</li>
 *   <li><b>其它带 {@code full_funny:throwing_discs} 标签的飞盘</b>：灰 {@code -飞盘-}
 *       → <b>一个空行</b> → 深绿（{@code §2}）「X 碰撞伤害」。</li>
 * </ul>
 *
 * <p>除了碰撞伤害以外不再显示别的信息（耐久等都按玩家要求删掉了）。
 *
 * <p><b>与重锤 tooltip 的互斥：</b>重盘也在 {@code full_funny:heavy_maces} 标签里，
 * 所以 {@link SupernovaWarhammerTooltipEvents#onItemTooltip} 必须显式跳过重盘，
 * 否则它会被当成普通重锤插一份 {@code -重锤-} 三行，出现两套介绍。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class ThrowingDiscTooltipEvents {

	private static final String KEY_EXPAND_HINT = "tooltip.full_funny.expand_hint";

	private static final String KEY_HEAVY_HEADER = "tooltip.full_funny.heavy_disc.header";
	private static final String KEY_HEAVY_FLAVOR = "tooltip.full_funny.heavy_disc.flavor";
	private static final String KEY_HEAVY_MECHANIC = "tooltip.full_funny.heavy_disc.mechanic";

	private static final String KEY_DISC_HEADER = "tooltip.full_funny.throwing_disc.header";
	private static final String KEY_INFO_DAMAGE = "tooltip.full_funny.throwing_disc.collision_damage";
	/** 药水飞盘：不再逐条列残留，改为一行灰色打开提示。 */
	private static final String KEY_POTION_MANAGER_HINT = "tooltip.full_funny.potion_disc.manager_hint";

	/** 末影飞盘的三行介绍（玩家要求的灰 / 金 / 灰排版）。 */
	private static final String KEY_ENDER_HEADER = "tooltip.full_funny.ender_disc.header";
	private static final String KEY_ENDER_FLAVOR = "tooltip.full_funny.ender_disc.flavor";
	private static final String KEY_ENDER_MECHANIC = "tooltip.full_funny.ender_disc.mechanic";

	private static final String KEY_SCULK_HEADER = "tooltip.full_funny.sculk_disc.header";
	private static final String KEY_SCULK_FLAVOR = "tooltip.full_funny.sculk_disc.flavor";
	/** 第三行的前半句（与形态无关）。 */
	private static final String KEY_SCULK_PREFIX = "tooltip.full_funny.sculk_disc.mechanic_prefix";
	/** 形态一「获得并带回额外经验值」/ 形态二「触发幽匿蔓延」—— 拼在第三行中间。 */
	private static final String KEY_SCULK_XP = "tooltip.full_funny.sculk_disc.mechanic_xp";
	private static final String KEY_SCULK_SPREAD = "tooltip.full_funny.sculk_disc.mechanic_spread";
	/** 第三行的后半句（音波攻击 + 操作提示），与形态无关。 */
	private static final String KEY_SCULK_SUFFIX = "tooltip.full_funny.sculk_disc.mechanic_suffix";

	/** 三叉戟的介绍头（与飞盘同样的排版，玩家要求把「-飞盘-」换成「-三叉戟-」）。 */
	private static final String KEY_TRIDENT_HEADER = "tooltip.full_funny.trident.header";
	/** 带忠诚的三叉戟：启用跟随的操作提示（灰色斜体）。 */
	private static final String KEY_FOLLOW_TRIDENT_HINT = "tooltip.full_funny.follow_trident_hint";
	/** 带忠诚的飞盘：启用跟随的操作提示（灰色斜体）。 */
	private static final String KEY_FOLLOW_DISC_HINT = "tooltip.full_funny.follow_disc_hint";

	/** 介绍文本与「碰撞伤害」之间空出来的行数（玩家要求空一行）。 */
	private static final int BLANK_LINES_BEFORE_DAMAGE = 1;

	private ThrowingDiscTooltipEvents() {
	}

	@SubscribeEvent
	public static void onItemTooltip(ItemTooltipEvent event) {
		ItemStack stack = event.getItemStack();
		addDiscTooltip(event, stack);
		// ★ 最后补「所属创造标签页」的蓝字：此时本模组那些介绍行已经插好，
		//   再插到下标 1 才能落在物品名正下方，与原生那行的位置一致。
		//   只有在原版（或 CreativeTabLabelMixin 放宽后）认不出这个带组件的物品时才真的补。
		CreativeTabLabel.maybeAdd(event.getToolTip(), stack);
	}

	private static void addDiscTooltip(ItemTooltipEvent event, ItemStack stack) {

		// ★ 三叉戟：与飞盘同样支持「按住 Shift 展开详情」。
		//   原实现无条件显示「-三叉戟-」，没按 Shift 时也不会出现「按 Shift 查看」的提示，
		//   与飞盘的行为不一致（玩家反馈「三叉戟没有飞盘的按下shift显示详细信息」）。
		if (stack.getItem() == net.minecraft.world.item.Items.TRIDENT) {
			List<Component> triLines = new ArrayList<>();
			if (!Minecraft.getInstance().hasShiftDown()) {
				// 未按 Shift ⇒ 只显示展开提示（与飞盘完全一致）
				triLines.add(Component.translatable(KEY_EXPAND_HINT).withStyle(ChatFormatting.GRAY));
			} else {
				// 按了 Shift ⇒ 显示介绍头
				triLines.add(Component.translatable(KEY_TRIDENT_HEADER).withStyle(ChatFormatting.GRAY));
			}
			List<Component> triTooltip = event.getToolTip();
			int triAt = triTooltip.isEmpty() ? 0 : 1;
			for (Component line : triLines) {
				triTooltip.add(triAt++, line);
			}
			appendFollowHint(event, stack);
			appendOrbitPoints(event, stack);
			return;
		}

		if (!HeavyDiscReference.isThrowingDisc(stack)) {
			return;
		}

		List<Component> lines = new ArrayList<>();
		if (!Minecraft.getInstance().hasShiftDown()) {
			lines.add(Component.translatable(KEY_EXPAND_HINT).withStyle(ChatFormatting.GRAY));
		} else if (full_funny.util.EnderDiscTraits.isEnderDisc(stack)) {
			// 末影飞盘：灰标题 → 金金句 → 灰机制 → 空一行 → 绿色碰撞伤害
			lines.add(Component.translatable(KEY_ENDER_HEADER).withStyle(ChatFormatting.GRAY));
			lines.add(Component.translatable(KEY_ENDER_FLAVOR).withStyle(ChatFormatting.GOLD));
			lines.add(Component.translatable(KEY_ENDER_MECHANIC).withStyle(ChatFormatting.GRAY));
			addDamage(lines, stack);
		} else if (SculkDiscTraits.isSculkDisc(stack)) {
			// 幽匿飞盘（玩家给的排版）：灰标题 → 金金句 → 灰机制（第一行随形态变）→ 空一行 → 绿色碰撞伤害
			lines.add(Component.translatable(KEY_SCULK_HEADER).withStyle(ChatFormatting.GRAY));
			lines.add(Component.translatable(KEY_SCULK_FLAVOR).withStyle(ChatFormatting.GOLD));
			// ★ 玩家要求：介绍只剩<b>第三行</b>一段话，里面按形态切换「额外经验 / 幽匿蔓延」。
			//   必须拼成<b>一个</b> Component：原版是按 Component 逐个换行排版的，
			//   分成三段塞进 List 会被拆成三行。
			lines.add(Component.empty()
					.append(Component.translatable(KEY_SCULK_PREFIX).withStyle(ChatFormatting.GRAY))
					.append(Component.translatable(
							SculkDiscTraits.isSpread(stack) ? KEY_SCULK_SPREAD : KEY_SCULK_XP)
							.withStyle(ChatFormatting.GRAY))
					.append(Component.translatable(KEY_SCULK_SUFFIX).withStyle(ChatFormatting.GRAY)));
			addDamage(lines, stack);
		} else if (HeavyDiscReference.isHeavyDisc(stack)) {
			// 玩家指定的顺序：灰标题 → 金金句 → 灰机制 → 空两行 → 绿色碰撞伤害
			lines.add(Component.translatable(KEY_HEAVY_HEADER).withStyle(ChatFormatting.GRAY));
			lines.add(Component.translatable(KEY_HEAVY_FLAVOR).withStyle(ChatFormatting.GOLD));
			lines.add(Component.translatable(KEY_HEAVY_MECHANIC).withStyle(ChatFormatting.GRAY));
			addDamage(lines, stack);
		} else {
			// 普通飞盘：-飞盘- → 空两行 → 绿色碰撞伤害（其它信息按要求全部删掉）
			lines.add(Component.translatable(KEY_DISC_HEADER).withStyle(ChatFormatting.GRAY));
			addDamage(lines, stack);
		}

		List<Component> tooltip = event.getToolTip();
		int insertAt = tooltip.isEmpty() ? 0 : 1;
		for (Component line : lines) {
			tooltip.add(insertAt++, line);
		}
		appendFollowHint(event, stack);
		appendOrbitPoints(event, stack);
	}

	/**
	 * 带忠诚（能启用跟随）的三叉戟 / 飞盘：追加一行<b>灰色斜体</b>操作提示。
	 *
	 * <p>玩家最新指定的文案（统一为 Shift+Ctrl+右键）：
	 * <ul>
	 *   <li>三叉戟 / 飞盘：「Shift+Ctrl+右键切换跟随 占用点数：占用的点数」</li>
	 * </ul>
	 */
	private static void appendFollowHint(ItemTooltipEvent event, ItemStack stack) {
		var player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		// 只有带忠诚（能进入环绕）的物品才提示
		if (DiscOrbit.loyalty(stack, player.level().registryAccess()) <= 0) {
			return;
		}
		boolean trident = stack.getItem() == net.minecraft.world.item.Items.TRIDENT;
		String key = trident ? KEY_FOLLOW_TRIDENT_HINT : KEY_FOLLOW_DISC_HINT;
		// 「占用的点数」= 这一件自己会花多少点
		int cost = DiscOrbit.pointsCostFor(stack, player);
		event.getToolTip().add(Component.translatable(key, cost)
				.withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
	}

	/**
	 * 「环绕点数：占用/上限」——玩家要求：<b>只有这一行</b>，放在物品介绍最后一行；
	 * 未超上限时灰色斜体，<b>占用超过上限时改成暗红色</b>（不再额外写警告文本）。
	 *
	 * <p>★ 玩家修 bug：上限原本被误写成「背包内可环绕件数」，于是多带一件 / 多一枚跟随物
	 * 就把上限一起抬高，永远超不过、暗红色再也不出现。改回固定点数上限
	 * （{@link DiscOrbit#cap}，飞盘 / 三叉戟都是 3 点）。
	 *
	 * <p>占用点数口径（玩家指定）：初始 3 点，忠诚每升一级少 1 点，最低 1 点 —— 见
	 * {@link DiscOrbit#pointsCost(int)}。跟随<b>数量</b>仍按背包物品件数决定，
	 * 这一行只报「点数占用 / 固定上限」，两者互不干扰。
	 */
	private static void appendOrbitPoints(ItemTooltipEvent event, ItemStack stack) {
		var player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		if (DiscOrbit.loyalty(stack, player.level().registryAccess()) <= 0) {
			return;
		}
		int cap = DiscOrbit.cap(stack);
		int used = DiscOrbit.usedPoints(player, stack);
		// ★ 占用超过配置上限（max_orbit_points，默认 4）→ 暗红色（玩家要求，原为金色）。
		ChatFormatting color = used > cap ? ChatFormatting.DARK_RED : ChatFormatting.GRAY;
		event.getToolTip().add(Component.translatable("tooltip.full_funny.orbit_points", used, cap)
				.withStyle(color, ChatFormatting.ITALIC));
	}

	/** 先空一行，再写一行深绿（{@code §2}）「X 碰撞伤害」（数值在前，玩家指定）。 */
	private static void addDamage(List<Component> lines, ItemStack stack) {
		for (int i = 0; i < BLANK_LINES_BEFORE_DAMAGE; i++) {
			lines.add(Component.empty());
		}
		// ★ 药水飞盘：在碰撞伤害<b>上面</b>加一行显示残余量 / 药水形态 / 药水名 / 效果名。
		addPotionLine(lines, stack);
		float damage = stack.getItem() instanceof ThrowingDiscItem disc ? disc.getAttackDamage() : 5.0F;
		// 玩家指定 §2：Minecraft 的聊天色码 2 就是 DARK_GREEN（深绿）。
		lines.add(Component.translatable(KEY_INFO_DAMAGE, formatDamage(damage))
				.withStyle(ChatFormatting.DARK_GREEN));
	}

	/**
	 * 药水飞盘 tooltip：玩家要求不再逐条列出残留效果，改为一行灰色操作提示。
	 * 详细信息统一到药水配置界面里查看（Tab + Shift + 右键打开）。
	 */
	private static void addPotionLine(List<Component> lines, ItemStack stack) {
		full_funny.potion.PotionDiscData data = stack.get(
				full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || data.entries().isEmpty()) {
			return;
		}
		lines.add(Component.translatable(KEY_POTION_MANAGER_HINT).withStyle(ChatFormatting.GRAY));
	}

	/**
	 * 效果时长 → <b>「分:秒」</b>（玩家指定，分钟两位补零、<b>不封顶</b>）。
	 *
	 * <p>为什么不直接用原版 {@code MobEffectUtil.formatDuration}：
	 * <ul>
	 *   <li>它超过 1 小时就切成 {@code H:MM:SS}（{@code 01:30:00}），玩家要求永远只有
	 *       「分:秒」；</li>
	 *   <li>它的第二个参数是「每秒刻数」（原版 tooltip 传 {@code 20.0F}），之前这里误传
	 *       {@code 1.0F}，于是 3 分钟的药水（3600 刻）被算成 3600 秒 → {@code 01:00:00}。</li>
	 * </ul>
	 *
	 * <p>这里按 {@code 20 刻 = 1 秒} 整除（与服务端效果计时同口径），例如：
	 * 90 秒 → {@code 01:30}、3 分钟 → {@code 03:00}、1 小时 30 分 → {@code 90:00}。
	 *
	 * @param ticks 效果剩余时长（游戏刻）
	 */
	private static String formatMinutesSeconds(int ticks) {
		int totalSeconds = Math.max(0, ticks / 20);
		return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60, totalSeconds % 60);
	}

	/**
	 * 伤害数值的显示规则（玩家指定）：
	 * <ul>
	 *   <li><b>没有伤害</b>（0、负数、NaN）→ {@code 0}；</li>
	 *   <li>有伤害时<b>至少保留一位小数</b> —— {@code 7} 显示成 {@code 7.0}，{@code 7.5} 还是 {@code 7.5}；</li>
	 *   <li>小数位<b>原样保留、不做四舍五入</b> —— {@code 0.05 → 0.05}、{@code 0.005 → 0.005}，
	 *       不会变成 {@code 0.1} / {@code 0.0}，也不会被当成 0 吃掉。</li>
	 * </ul>
	 *
	 * <p>用 {@link BigDecimal} 而不是 {@code String.format("%.1f")}：格式化的 {@code %.1f} 只有一位小数，
	 * 像 0.05 这样更细的数值会被四舍五入掉。这里的输入是 {@code float}，
	 * 用 {@link Float#toString(float)} 取它「最短且能还原」的十进制写法（0.05f → "0.05"），
	 * 再只做「补足一位小数 / 去掉多余的 0」，不改变数值本身。
	 */
	private static String formatDamage(float damage) {
		if (!(damage > 0.0F)) {
			// 0 / 负数 / NaN：没有伤害
			return "0";
		}
		BigDecimal value = new BigDecimal(Float.toString(damage)).stripTrailingZeros();
		if (value.scale() < 1) {
			// 至少一位小数：7 → 7.0
			value = value.setScale(1);
		}
		return value.toPlainString();
	}
}
