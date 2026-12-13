package full_funny.client.gui;

import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
// 26.1.2：ResourceLocation 整体改名 net.minecraft.resources.Identifier（工厂 parse / fromNamespaceAndPath）。
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
// 26.1.2：GUI 是 render-state 范式，GuiGraphics 不存在了，绘制参数换成 GuiGraphicsExtractor。
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.RenderPipelines;

import full_funny.world.inventory.GalacticAnvil1Menu;

import full_funny.init.FullFunnyModScreens;

public class GalacticAnvil1Screen extends AbstractContainerScreen<GalacticAnvil1Menu> implements FullFunnyModScreens.ScreenAccessor {
	private final Level world;
	private final int x, y, z;
	private final Player entity;
	private boolean menuStateUpdateActive = false;
	private static final Identifier BACKGROUND = Identifier.parse("full_funny:textures/screens/galactic_anvil.png");

	public GalacticAnvil1Screen(GalacticAnvil1Menu container, Inventory inventory, Component text) {
		// 26.1.2：AbstractContainerScreen 的 imageWidth / imageHeight 改成了 final 字段，
		// 不能再像 1.21.1 那样在构造里赋值，只能走 5 参构造传进去（数值与原来一致：196 × 186）。
		super(container, inventory, text, 196, 186);
		this.world = container.world;
		this.x = container.x;
		this.y = container.y;
		this.z = container.z;
		this.entity = container.entity;
	}

	@Override
	public void updateMenuState(int elementType, String name, Object elementState) {
		menuStateUpdateActive = true;
		menuStateUpdateActive = false;
	}

	/*
	 * 原 1.21.1 这里还有一个纯转发的 render(GuiGraphics, ...) 覆写：
	 *
	 *     super.render(guiGraphics, mouseX, mouseY, partialTicks);
	 *     this.renderTooltip(guiGraphics, mouseX, mouseY);
	 *
	 * 26.1.2 里 AbstractContainerScreen.extractRenderState 本身就是这么做的
	 * （extractContents → 物品 → 拖拽物 → extractTooltip），所以这个覆写没有任何
	 * 额外语义可言，等于基类行为；直接沿用基类实现（不减少任何绘制 / 提示框行为）。
	 */

	/**
	 * 26.1.2 用 {@code extractBackground} 取代 1.21.1 的 {@code renderBg}。
	 *
	 * <p>调用顺序也变了：基类的 {@code extractRenderStateWithTooltipAndSubtitles} 会先
	 * {@code extractBackground}（原版模糊 / 半透明底），再 {@code extractRenderState}，
	 * 所以这里要先 {@code super.extractBackground(...)}（等价于原来的 {@code renderBackground}），
	 * 再画自己的面板底图。和原版 {@code ContainerScreen} / {@code CrafterScreen} 的写法一致。
	 */
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTicks) {
		super.extractBackground(graphics, mouseX, mouseY, partialTicks);
		// 原 1.21.1 的 RenderSystem.setShaderColor / enableBlend / defaultBlendFunc / disableBlend
		// 在 26.1.2 全部取消了：GUI 绘制统一走 RenderPipelines，颜色与混合由管线自带
		// （GUI_TEXTURED 就是「带纹理 + 混合」的那条），没有全局状态可设。
		// 底图尺寸参数保持原样：源区域 196 × 186 拉伸到面板 196 × 186。
		int xo = this.leftPos;
		int yo = this.topPos;
		graphics.blit(RenderPipelines.GUI_TEXTURED, BACKGROUND, xo, yo, 0.0F, 0.0F, this.imageWidth, this.imageHeight, this.imageWidth, this.imageHeight);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		// 26.1.2：keyPressed 的入参从 (key, scanCode, modifiers) 变成 KeyEvent 记录，
		// 判断 Esc 用 InputWithModifiers#isEscape()（= 原来写死的 256）。
		if (event.isEscape()) {
			this.minecraft.player.closeContainer();
			return true;
		}
		return super.keyPressed(event);
	}

	/**
	 * 26.1.2 用 {@code extractLabels} 取代 1.21.1 的 {@code renderLabels}。
	 *
	 * <p>坐标语义没变：基类先 {@code graphics.pose().translate(leftPos, topPos)}，再调本方法，
	 * 所以这里的 (16, 16) / (16, 82) 仍然是相对面板左上角的偏移。
	 *
	 * <p>原实现没有调 {@code super.renderLabels(...)}（也就是不画容器的标题与「物品栏」字样），
	 * 这里同样不调。
	 */
	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		graphics.text(this.font, Component.translatable("gui.full_funny.galactic_anvil.label_galactic_anvil"), 16, 16, -25856, true);
		graphics.text(this.font, Component.translatable("gui.full_funny.galactic_anvil.label_empty"), 16, 82, -25856, true);
	}

	@Override
	public void init() {
		super.init();
	}
}
