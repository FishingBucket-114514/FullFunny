package full_funny.client;

import java.util.List;

import com.mojang.datafixers.util.Either;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

import full_funny.FullFunnyMod;
import full_funny.client.gui.tooltip.ClientSupernovaWarhammerBeastlyTooltip;
import full_funny.procedures.SupernovaWarhammerTextProcedure;
import full_funny.util.HeavyMaceReference;
import full_funny.util.HeavyDiscReference;
import full_funny.item.tooltip.SupernovaWarhammerBeastlyTooltip;
import full_funny.item.tooltip.SupernovaWarhammerFrenzyTooltip;

/**
 * <b>「重锤」这一族物品的 tooltip 装饰 + 重锤的介绍文本。</b>
 *
 * <h3>1. 把「狂热」那一行换成「图标 + 狂热」</h3>
 * 玩家要的是「在『狂热』二字<b>前</b>插入图标」，也就是同一行里「图 + 文字」，
 * {@code appendHoverText} 只能追加纯文字 / 带样式的文字，画不了图。所以只能在原版把
 * tooltip 元素收集成 {@code List<Either<FormattedText, TooltipComponent>>} 之后、
 * 真正布局 / 绘制之前把它替换成自定义组件 —— 正好是
 * {@link RenderTooltipEvent.GatherComponents} 这条事件。
 *
 * <h3>2. 哪些物品算「重锤」</h3>
 * 重锤介绍文本的插入条件看物品标签 {@code full_funny:heavy_maces}
 * （{@link HeavyMaceReference#isHeavyMace}），以后再加别的重锤也自动生效。
 * 但「狂热」图标 / 右上角 beastly 图标<b>只给超新星巨锤</b>
 * （{@link HeavyMaceReference#isSupernova}）—— 重锤的展开介绍只有三行，
 * 没有狂热，也不需要右上角的图标。
 *
 * <h3>3. 重锤的介绍文本</h3>
 * 重锤不是本模组的物品，没有自己的 {@code appendHoverText}，所以用
 * {@link ItemTooltipEvent} 往 tooltip 里插那三行。玩家要求它显示在
 * <b>重锤名字的正下方</b>，所以不是 {@code add}（那是追加到属性 / 附魔后面），
 * 而是插到下标 1 —— 原版 {@code ItemStack#getTooltipLines} 先放名字（下标 0），
 * 最后才触发这个事件，此时列表里已有全部内容，往中间插正好落在名字下面。
 * 按住 Shift 展开时，它的标题行是灰色的「-重锤-」，正文只有摔落伤害那两句
 * （见 {@link SupernovaWarhammerTextProcedure#warhammerTooltipLines()}，机制那一行是 §6 金色）。
 *
 * <h2>26.1.2 迁移：两处 API 变动</h2>
 * <ol>
 *   <li>{@code Screen.hasShiftDown()} 没了（26.1.2 把「修饰键是否按下」挪到
 *       {@code Minecraft#hasShiftDown()}，直接读 GLFW 物理键状态）。</li>
 *   <li>{@code RenderTooltipEvent.Color} 整条事件被删除 —— 26.1.2 的 tooltip 不再经过
 *       「算颜色 + 画背景」那一趟。原来那一趟只用来量一遍所有组件的最大宽度（供 beastly 图标定位），
 *       现在改用 {@link RenderTooltipEvent.Pre}（真正绘制前必过、且同样带着
 *       {@code getComponents()} + {@code getFont()}）做同一件事，量的还是同一个值。</li>
 * </ol>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerTooltipEvents {

	/** 要换成图标的那一行的语言文件 key（玩家原话里的「狂热」，英文端是 "Frenzy"）。 */
	private static final String FRENZY_KEY = "tooltip.full_funny.supernova_warhammer.frenzy";

	private SupernovaWarhammerTooltipEvents() {
	}

	/**
	 * 重锤（及标签里其它<b>非</b>超新星巨锤）的说明文字：插在<b>物品名正下方</b>。
	 *
	 * <p>只认标签、不认具体物品，所以不会误伤别的工具 / 武器。
	 *
	 * <p>为什么是 {@code add(1 + i, …)} 而不是 {@code add(…)}：
	 * {@link ItemTooltipEvent} 是在原版把「名字 + 属性 + 附魔 + lore」全都收进列表<b>之后</b>
	 * 才触发的，{@code add} 会落到最下面（属性 / 附魔之后）。玩家要求「在重锤名字的下面」，
	 * 而下标 0 就是名字，所以从 1 开始往上顶。
	 */
	@SubscribeEvent
	public static void onItemTooltip(ItemTooltipEvent event) {
		if (!HeavyMaceReference.isHeavyMace(event.getItemStack())
				|| HeavyMaceReference.isSupernova(event.getItemStack())
				|| HeavyDiscReference.isHeavyDisc(event.getItemStack())) {
			// 超新星巨锤自己的 appendHoverText 已经写过这段，别写两遍。
			// 重盘虽然也在 heavy_maces 标签里，但它有专属的「-飞盘 重锤-」介绍
			// （ThrowingDiscTooltipEvents），这里不能再插一份普通「-重锤-」三行。
			return;
		}
		List<Component> tooltip = event.getToolTip();
		int insertAt = tooltip.isEmpty() ? 0 : 1;
		for (Component line : SupernovaWarhammerTextProcedure.warhammerTooltipLines()) {
			tooltip.add(insertAt++, line);
		}
	}

	@SubscribeEvent
	public static void onGatherTooltipComponents(RenderTooltipEvent.GatherComponents event) {
		if (!HeavyMaceReference.isHeavyMace(event.getItemStack())) {
			return;
		}
		List<Either<FormattedText, TooltipComponent>> elements = event.getTooltipElements();
		// 关键词按当前语言取：切英文后这一行是 "Frenzy"，硬编码「狂热」就再也匹配不到了。
		String frenzy = Component.translatable(FRENZY_KEY).getString();
		for (int i = 0; i < elements.size(); i++) {
			Either<FormattedText, TooltipComponent> element = elements.get(i);
			FormattedText formatted = element.left().orElse(null);
			if (formatted == null || !formatted.getString().contains(frenzy)) {
				continue;
			}
			Component text = Component.translatable(FRENZY_KEY)
					.withStyle(ChatFormatting.UNDERLINE, ChatFormatting.AQUA);
			elements.set(i, Either.right(new SupernovaWarhammerFrenzyTooltip(text)));
			break;
		}
		// 第一个 0×0 组件：绘制时拿到的位置就是 tooltip 左上角，
		// 用它把 beastly 图标画到右上角并与标题行对齐。只在按下 Shift 的详细信息里显示，
		// 且只给超新星巨锤 —— 重锤自己的介绍里没有「狂热」，右上角不放图标。
		if (HeavyMaceReference.isSupernova(event.getItemStack()) && Minecraft.getInstance().hasShiftDown()) {
			elements.add(0, Either.right(new SupernovaWarhammerBeastlyTooltip()));
		}
	}

	/**
	 * 量一遍这一帧 tooltip 的最大组件宽度，交给 beastly 图标定位。
	 *
	 * <p>26.1.2：{@code RenderTooltipEvent.Color} 已删除，改挂 {@link RenderTooltipEvent.Pre}
	 * （原版在真正绘制前触发，组件列表 / 字体都齐了，量的值和原来完全一致）。
	 * 宽度是给 beastly 图标定位用的：重锤不画图标，也就不需要参与统计。
	 */
	@SubscribeEvent
	public static void onTooltipPre(RenderTooltipEvent.Pre event) {
		if (!HeavyMaceReference.isSupernova(event.getItemStack())) {
			return;
		}
		int width = 0;
		for (ClientTooltipComponent component : event.getComponents()) {
			width = Math.max(width, component.getWidth(event.getFont()));
		}
		ClientSupernovaWarhammerBeastlyTooltip.setTooltipWidth(width);
	}
}
