package full_funny.client.gui.tooltip;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import full_funny.FullFunnyMod;
import full_funny.item.tooltip.SupernovaWarhammerBeastlyTooltip;

/**
 * 「超新星巨锤」tooltip 右上角的 beastly 图标。
 *
 * <p>组件本身宽高都是 0，只负责在 tooltip 已经布局好之后，按
 * {@link #tooltipWidth} 画到右上角，不参与文字排版，所以不会改变 tooltip 的大小或行距。
 *
 * <h3>26.1.2 迁移要点</h3>
 * <ol>
 *   <li>{@code GuiGraphics} 没了（GUI 改 render state 范式）：
 *       {@code renderImage(Font,int,int,GuiGraphics)} → {@link #extractImage}
 *       （多出 {@code w}/{@code h} 两个「整块 tooltip 尺寸」参数，这里仍用事件里量好的
 *       {@link #tooltipWidth}，坐标一字不改）。</li>
 *   <li>{@code getHeight()} 要带 {@code Font}：{@link #getHeight(Font)}。</li>
 *   <li>{@code ResourceLocation} 改名 {@link Identifier}，
 *       {@code fromNamespaceAndPath} 不变。</li>
 *   <li>{@code GuiGraphics#blit(ResourceLocation,x,y,u,v,w,h,tw,th)} 没了：
 *       26.1.2 的 {@code blit} 第一个参数要显式给 {@code RenderPipeline}。1.21.1 那次调用
 *       内部就是 {@code RenderType.guiTextured(...)}，对应 {@link RenderPipelines#GUI_TEXTURED}，
 *       所以像素输出与移植前完全一致。</li>
 * </ol>
 */
public final class ClientSupernovaWarhammerBeastlyTooltip implements ClientTooltipComponent {

	private static final int ICON_SIZE = 16;
	private static final int MARGIN = 3;

	private static final Identifier ICON =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/gui/beastly_16.png");

	private static int tooltipWidth;

	public ClientSupernovaWarhammerBeastlyTooltip(SupernovaWarhammerBeastlyTooltip tooltip) {
	}

	/** 由 {@code SupernovaWarhammerTooltipEvents} 在 tooltip 布局前写入。 */
	public static void setTooltipWidth(int width) {
		tooltipWidth = width;
	}

	@Override
	public int getHeight(Font font) {
		return 0;
	}

	@Override
	public int getWidth(Font font) {
		return 0;
	}

	@Override
	public void extractImage(Font font, int x, int y, int w, int h, GuiGraphicsExtractor graphics) {
		// 组件放在 tooltip 第一个位置，所以这里拿到的 x/y 就是提示框左上角；
		// 16×16 图标画在右上角，并与第一行标题的顶部对齐。
		int drawX = x + tooltipWidth - ICON_SIZE - MARGIN;
		int drawY = y;
		graphics.blit(RenderPipelines.GUI_TEXTURED, ICON, drawX, drawY,
				0, 0, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);
	}
}
