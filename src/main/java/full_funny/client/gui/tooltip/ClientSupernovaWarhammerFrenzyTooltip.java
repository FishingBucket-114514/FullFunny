package full_funny.client.gui.tooltip;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import full_funny.FullFunnyMod;
import full_funny.item.tooltip.SupernovaWarhammerFrenzyTooltip;

/**
 * 「超新星巨锤」tooltip 里「狂热」那一行的客户端绘制：<b>图标 + 文字</b>。
 *
 * <p>玩家要求「为超新星巨锤的物品信息介绍文本中的『狂热』二字前插入图标」，
 * 图标路径 {@code C:\Users\Administrator\Desktop\frenzy.png}（40 × 40 的星芒）。
 * 工程里的副本放在 {@code assets/full_funny/textures/gui/frenzy.png}（已清掉
 * 原图透明边缘里的纯红 / 纯绿低 alpha 像素），实际渲染用的是同目录下的
 * {@code frenzy_16.png}。
 *
 * <h3>为什么渲染 16 × 16 的预缩放图，而不是在游戏里把 40 × 40 缩到 16 × 16</h3>
 * 玩家截图里图标周围出现<b>红边 / 绿边</b>：原图虽然看起来是透明背景，
 * 但边缘有一圈 {@code alpha = 1..4} 的<b>纯红 (255,0,0) 和纯绿 (0,255,0)</b> 像素
 * （图像编辑器留下的色边）。在 GUI 里缩放采样时这些像素会被读到，于是星芒周围
 * 出现红 / 绿描边。这里做两步：
 * <ol>
 *   <li>把原图 {@code alpha < 32} 的像素全部清成透明，并把 40 × 40 的原图保存到
 *       {@code frenzy.png}（保留给以后替换 / 查看）；</li>
 *   <li>用<b>预乘 alpha</b>的盒式采样预缩成 16 × 16（{@code frenzy_16.png}），
 *       渲染时按 1:1 画，不再经过缩放。预乘采样保证低 alpha 的红 / 绿像素不会污染边缘颜色；
 *       1:1 绘制则彻底绕开缩放过滤，红绿边不会再出现。</li>
 * </ol>
 *
 * <h3>行高 / 对齐</h3>
 * 原版物品图标行是 16 px；这里也用 16 px，文字按字体行高 9 px 在 16 px 里居中，
 * 于是它和「包含 / 改装物」那两行物品图标的行高一致，tooltip 不会突然多出一大块空白。
 *
 * <h3>26.1.2 迁移要点</h3>
 * <ol>
 *   <li>{@code GuiGraphics} 没了（GUI 改 render state 范式）：
 *       {@code renderImage(Font,int,int,GuiGraphics)} → {@link #extractImage}
 *       （多出 {@code w}/{@code h} 两个「整块 tooltip 尺寸」参数，这里用不到）。
 *       <b>文字仍旧在图片这一趟里画</b>：原版是「所有组件先 extractText、再 extractImage」，
 *       与 1.21.1 的「先 renderText、再 renderImage」顺序完全对应，
 *       所以图标与文字的相对层次和移植前一致。</li>
 *   <li>{@code getHeight()} 要带 {@code Font}：{@link #getHeight(Font)}。</li>
 *   <li>{@code ResourceLocation} 改名 {@link Identifier}。</li>
 *   <li>{@code blit} 第一个参数要显式给 {@code RenderPipeline}；1.21.1 那次调用内部走
 *       {@code RenderType.guiTextured(...)}，对应 {@link RenderPipelines#GUI_TEXTURED}。</li>
 *   <li>{@code drawString} → {@code GuiGraphicsExtractor#text}（参数含义相同）。</li>
 * </ol>
 */
public final class ClientSupernovaWarhammerFrenzyTooltip implements ClientTooltipComponent {

	/** 图标在 tooltip 里的显示边长（与原版物品图标一致）。 */
	private static final int ICON_SIZE = 16;

	/** 图标与文字之间的间距。 */
	private static final int GAP = 2;

	/**
	 * 实际渲染的贴图：已经用预乘 alpha 从 40 × 40 缩到 16 × 16 的干净版本。
	 * 原图（清掉红 / 绿低 alpha 像素后）保存在同目录的 {@code frenzy.png}。
	 */
	private static final Identifier ICON =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/gui/frenzy_16.png");

	/** 要画在图标右边的文字（「狂热」，带下划线与青色）。 */
	private final Component text;

	public ClientSupernovaWarhammerFrenzyTooltip(SupernovaWarhammerFrenzyTooltip tooltip) {
		this.text = tooltip.text();
	}

	@Override
	public int getHeight(Font font) {
		// 图标 16 px 比文字 9 px 高，行高按图标算。
		return ICON_SIZE;
	}

	@Override
	public int getWidth(Font font) {
		return ICON_SIZE + GAP + font.width(this.text);
	}

	@Override
	public void extractImage(Font font, int x, int y, int w, int h, GuiGraphicsExtractor graphics) {
		// 1:1 画预缩放好的 16 × 16 贴图：不做任何缩放，避免边缘过滤。
		graphics.blit(RenderPipelines.GUI_TEXTURED, ICON, x, y,
				0, 0, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);

		// 文字在 16 px 行高里居中（字体 9 px）。Component 自带样式（下划线 / 青色），
		// 这里的颜色只是兜底，不会被已设置的 style 覆盖。
		graphics.text(font, this.text,
				x + ICON_SIZE + GAP,
				y + (ICON_SIZE - font.lineHeight) / 2,
				0xFFFFFFFF,
				true);
	}
}
