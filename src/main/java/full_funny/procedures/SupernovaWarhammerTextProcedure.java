package full_funny.procedures;

import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import full_funny.FullFunnyConfig;
import full_funny.init.FullFunnyModItems;

/**
 * 重锤的悬停说明文本（超新星巨锤 / 原版重锤各有一套）。
 *
 * <p>两把武器都是「不按 Shift 时只有一行『按下[Shift]以显示详细信息』，按住才展开」，
 * 但展开后的内容<b>不再共用</b>：
 * <ul>
 *   <li><b>超新星巨锤</b>：标题行 {@code §7-科学家 重锤-} + 「狂热」+ 复制体抹杀那几行；</li>
 *   <li><b>重锤</b>（重锤标签里不是超新星巨锤的物品）：只有三行 ——
 *       灰色的 {@code -重锤-}、{@code §6} 金色的摔落伤害说明、以及灰色的那句俗话。
 *       玩家明确要求「展开后只有」这三行，所以重锤<b>不再</b>套用超新星巨锤的
 *       「狂热 / 抹杀复制体」介绍。</li>
 * </ul>
 *
 * <p>重锤不是本模组的物品，没有自己的 {@code appendHoverText}，这三行由
 * {@code SupernovaWarhammerTooltipEvents#onItemTooltip} 往 tooltip 里插 —— 而且是插在
 * <b>物品名正下方</b>（列表下标 1），不是追加到属性 / 附魔后面。
 *
 * <p>超新星巨锤那边仍然是「一整段带 {@code §} 颜色码的字符串」（它走的是
 * {@code appendHoverText}）；重锤这边返回 {@link Component} 列表，方便逐行控制样式
 * （机制行 {@code §6} 金色，与超新星巨锤那条机制说明同色）。
 */
public class SupernovaWarhammerTextProcedure {

	// 所有玩家可见文字都走语言文件（assets/full_funny/lang/*.json）：
	// 以前是硬编码中文，切到英文还是显示中文。
	private static final String KEY_EXPAND_HINT = "tooltip.full_funny.expand_hint";
	private static final String KEY_SNW_HEADER = "tooltip.full_funny.supernova_warhammer.header";
	private static final String KEY_SNW_BODY = "tooltip.full_funny.supernova_warhammer.body";
	private static final String KEY_WARHAMMER_HEADER = "tooltip.full_funny.warhammer.header";
	private static final String KEY_WARHAMMER_MECHANIC = "tooltip.full_funny.warhammer.mechanic";
	private static final String KEY_WARHAMMER_FLAVOR = "tooltip.full_funny.warhammer.flavor";

	/** 取当前语言下的原文（保留 lang 里的 § 颜色码，appendHoverText 仍按行拆）。 */
	private static String tr(String key) {
		return Component.translatable(key).getString();
	}

	/**
	 * 超新星巨锤用（一整段带颜色码的字符串，走 {@code appendHoverText}）。
	 *
	 * <p>★ <b>标题行必须自己占一行</b>：以前是 {@code "§7" + 标题 + 正文} 直接拼，
	 * 于是「{@code -科学家 重锤-}」和正文第一行「{@code 狂热}」被拼成了<b>同一行</b>。
	 * 而 {@code SupernovaWarhammerTooltipEvents#onGatherTooltipComponents} 会把含
	 * 「狂热」的<b>整行</b>换成「图标 + 狂热」组件 —— 标题行就跟着一起被替换掉，
	 * 玩家看到的就是「『-科学家 重锤-』这行文本丢失」。这里补一个换行即可。
	 *
	 * <p>金色机制行（{@code §6} 那句）的主语随「借用攻击」开关变化：
	 * 开着时泛指<b>重锤</b>（别的重锤击杀也借用效果），关掉后只有<b>超新星巨锤</b>
	 * 本体能触发，所以换成本体名 —— 见 {@link #mechanicSubject()}。
	 */
	public static String execute() {
		if (!Minecraft.getInstance().hasShiftDown()) {
			return "\u00A77" + tr(KEY_EXPAND_HINT);
		}
		String body = Component.translatable(KEY_SNW_BODY, mechanicSubject()).getString();
		return "\u00A77" + tr(KEY_SNW_HEADER) + "\n" + body;
	}

	/**
	 * 金色机制行里的<b>主语物品名</b>。
	 *
	 * <ul>
	 *   <li>{@code supernova_borrow_attack = 开}（默认）：{@code 重锤} —— 别的重锤击杀也能借用效果，
	 *       说的是整个重锤族；</li>
	 *   <li>{@code = 关}：{@code 超新星巨锤} —— 只有本体能触发，写成「重锤」会让人以为别的重锤
	 *       还有效果。</li>
	 * </ul>
	 *
	 * <p>名字直接取物品的悬停名，所以四种语言、以及以后改名都自动跟着走，不用另建翻译键。
	 */
	private static Component mechanicSubject() {
		if (FullFunnyConfig.supernovaBorrowAttackEnabled()) {
			return new ItemStack(Items.MACE).getHoverName();
		}
		return new ItemStack(FullFunnyModItems.SUPERNOVA_WARHAMMER.get()).getHoverName();
	}

	/**
	 * 重锤（巨锤标签里不是超新星巨锤的物品）用：返回要插进 tooltip 的那几行。
	 *
	 * <p>不按 Shift 时只有灰色的「按下[Shift]以显示详细信息」；按住时是
	 * 灰 {@code -重锤-} + {@code §6} 金色机制说明 + 灰风味文本。
	 */
	public static List<Component> warhammerTooltipLines() {
		if (!Minecraft.getInstance().hasShiftDown()) {
			return List.of(Component.translatable(KEY_EXPAND_HINT).withStyle(ChatFormatting.GRAY));
		}
		return List.of(
				Component.translatable(KEY_WARHAMMER_HEADER).withStyle(ChatFormatting.GRAY),
				Component.translatable(KEY_WARHAMMER_MECHANIC).withStyle(ChatFormatting.GOLD),
				Component.translatable(KEY_WARHAMMER_FLAVOR).withStyle(ChatFormatting.GRAY));
	}
}
