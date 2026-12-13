package full_funny.client.gui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

// 26.1.2：javax.annotation（JSR-305）不再随 JDK 提供，原版自己用的是 org.jspecify.annotations.Nullable。
import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
// 26.1.2：GuiGraphics 不存在了，GUI 走 render-state 范式，绘制参数是 GuiGraphicsExtractor。
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
// 26.1.2：ResourceLocation → net.minecraft.resources.Identifier。
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

// 26.1.2：客户端 → 服务端的发包入口从 PacketDistributor.sendToServer 拆到了
// net.neoforged.neoforge.client.network.ClientPacketDistributor（PacketDistributor 里只剩发往客户端的重载）。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.client.SupernovaGroupClientData;
import full_funny.network.SupernovaGroupActionMessage;
import full_funny.util.SupernovaGroup;

/**
 * 「分组设置」主界面：分组列表 + 新建 / 编辑 / 选择 / 删除 / 批量管理。
 *
 * <p>新建 / 编辑不另开整页，而是直接在主界面中间弹出一个紧凑的颜色选择面板；
 * 该面板没有玩家模型预览，只保留色号、命名、色盘和颜色预览。
 */
public class SupernovaGroupScreen extends Screen {

	private static final int PANEL_W = 340;
	private static final int PANEL_H = 246;
	private static final int ROW_H = 28;
	private static final int MAX_ROWS = 5;
	private static final int ROW_W = 304;
	private static final int ACTIONS_W = 118;
	/** 右侧留白：让行框比三个按钮更长，完整包住后面的按钮。 */
	private static final int ROW_RIGHT_PAD = 10;

	private static final int EDIT_W = 300;
	private static final int EDIT_H = 190;
	private static final int PICKER_SIZE = 90;
	private static final int EDIT_TEXT = 0xFFFFFFFF;

	private static final Identifier DELETE_ICON = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/screens/map_marker_x.png");
	private static final Identifier BUTTON_TEXTURE = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/group_button.png");
	private static final Identifier BUTTON_TEXTURE_HOVER = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/group_button_hover.png");
	/**
	 * 不可点击的按钮底图（玩家提供的深色版本）。
	 *
	 * <p>用在哪：当前分组已经选中时那行「选择」按钮是灰的（{@code select.active = false}），
	 * 批量管理时「编辑」也是灰的 —— 这些「这个分组没法再选 / 没法点」的按钮统一用这张
	 * 深色底图，和可点击的普通 / 悬停两种状态区分开。
	 */
	private static final Identifier BUTTON_TEXTURE_DISABLED = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/group_button_disabled.png");
	/** 普通 / 悬停底图的实际尺寸（历史常量，九宫格按它取 UV）。 */
	private static final int BUTTON_TEX_W = 312;
	private static final int BUTTON_TEX_H = 80;
	/** 不可点击底图的实际尺寸（306×74，比普通底图略大一圈）。 */
	private static final int BUTTON_DISABLED_TEX_W = 306;
	private static final int BUTTON_DISABLED_TEX_H = 74;
	private static final int BUTTON_BORDER = 4;

	private int leftPos;
	private int topPos;
	private int scroll;
	private boolean batchMode;
	private final Set<UUID> batchSelected = new HashSet<>();
	private final List<DeleteIconButton> deleteIcons = new ArrayList<>();

	// 内嵌编辑面板
	private boolean editorOpen;
	@Nullable
	private SupernovaGroup editorOriginal;
	private EditBox hexBox;
	private EditBox nameBox;
	private int editColor;
	private float editHue;
	private float editSaturation;
	private float editValue;
	private boolean updatingHex;
	private int dragging;
	private int editX;
	private int editY;
	private int pickerX;
	private int pickerY;
	private int hueX;

	public SupernovaGroupScreen() {
		super(Component.translatable("gui.full_funny.supernova_groups.title"));
	}

	@Override
	protected void init() {
		this.leftPos = (this.width - PANEL_W) / 2;
		this.topPos = (this.height - PANEL_H) / 2;
		this.deleteIcons.clear();

		if (this.editorOpen) {
			this.initEditor();
			return;
		}

		List<SupernovaGroup> groups = SupernovaGroupClientData.groups();
		int maxScroll = Math.max(0, groups.size() - MAX_ROWS);
		this.scroll = Mth.clamp(this.scroll, 0, maxScroll);

		int rowX = this.leftPos + 18;
		int rowY = this.topPos + 42;
		int actionsRight = rowX + ROW_W - ROW_RIGHT_PAD;
		UUID active = SupernovaGroupClientData.active();
		boolean showDelete = groups.size() > 1;
		for (int row = 0; row < MAX_ROWS; row++) {
			int index = this.scroll + row;
			if (index >= groups.size()) {
				break;
			}
			SupernovaGroup group = groups.get(index);
			int y = rowY + row * ROW_H;
			boolean current = group.id().equals(active);

			// 开启批量选取后，整张列表统一隐藏删除键（批量删除走底部按钮）。
			boolean hideDelete = this.batchMode;
			if (showDelete && !hideDelete) {
				DeleteIconButton delete = new DeleteIconButton(
						actionsRight - ACTIONS_W, y + 4, 20, 20,
						button -> deleteGroup(group.id()));
				this.deleteIcons.add(delete);
				this.addRenderableWidget(delete);
			}

			GroupButton edit = new GroupButton(
					Component.translatable("gui.full_funny.supernova_groups.edit"),
					actionsRight - ACTIONS_W + 26, y + 4, 44, 20,
					button -> this.openEditor(group));
			edit.active = !this.batchMode;
			this.addRenderableWidget(edit);

			GroupButton select = new GroupButton(selectLabel(group.id()),
					actionsRight - ACTIONS_W + 74, y + 4, 44, 20,
					button -> {
						if (this.batchMode) {
							toggleBatch(group.id());
						} else if (!group.id().equals(SupernovaGroupClientData.active())) {
							ClientPacketDistributor.sendToServer(new SupernovaGroupActionMessage(
									SupernovaGroupActionMessage.Action.SELECT,
									group.id(), "", 0));
						}
					});
			// 当前选中的分组不能再点「选择」。
			select.active = !current;
			this.addRenderableWidget(select);
		}

		int bottomX = this.leftPos + 29;
		int bottomY = this.topPos + 214;
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.cancel"),
				bottomX, bottomY, 66, 20, button -> this.onClose()));
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.new"),
				bottomX + 72, bottomY, 66, 20, button -> this.openEditor(null)));
		this.addRenderableWidget(new GroupButton(
				batchLabel(),
				bottomX + 144, bottomY, 66, 20, button -> this.onBatchPressed()));
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.done"),
				bottomX + 216, bottomY, 66, 20, button -> this.onClose()));
	}

	private void initEditor() {
		this.editX = (this.width - EDIT_W) / 2;
		this.editY = (this.height - EDIT_H) / 2;
		this.pickerX = this.editX + 20;
		this.pickerY = this.editY + 72;
		this.hueX = this.pickerX + PICKER_SIZE + 8;

		this.hexBox = new EditBox(this.font, this.editX + 20, this.editY + 34,
				100, 18, Component.translatable("gui.full_funny.supernova_groups.color_code"));
		this.hexBox.setMaxLength(6);
		this.hexBox.setValue(String.format(Locale.ROOT, "%06X", this.editColor));
		this.hexBox.setTextColor(0xFF000000 | this.editColor);
		this.hexBox.setResponder(this::onHexChanged);
		this.addRenderableWidget(this.hexBox);

		this.nameBox = new EditBox(this.font, this.editX + 150, this.editY + 34,
				130, 18, Component.translatable("gui.full_funny.supernova_groups.name"));
		this.nameBox.setMaxLength(32);
		this.nameBox.setValue(this.editorOriginal != null ? this.editorOriginal.name() : "");
		this.addRenderableWidget(this.nameBox);

		int buttonY = this.editY + 166;
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.cancel"),
				this.editX + 18, buttonY, 78, 20, button -> this.closeEditor()));
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.reset"),
				this.editX + 111, buttonY, 78, 20, button -> this.resetEditor()));
		this.addRenderableWidget(new GroupButton(
				Component.translatable("gui.full_funny.supernova_groups.done"),
				this.editX + 204, buttonY, 78, 20, button -> this.saveEditor()));
	}

	private void openEditor(@Nullable SupernovaGroup group) {
		this.editorOpen = true;
		this.editorOriginal = group;
		this.editColor = group != null ? group.color() : SupernovaGroup.DEFAULT_COLOR;
		this.rgbToHsv(this.editColor);
		this.rebuildWidgets();
	}

	private void closeEditor() {
		this.editorOpen = false;
		this.editorOriginal = null;
		this.dragging = 0;
		this.rebuildWidgets();
	}

	private void resetEditor() {
		this.editColor = this.editorOriginal != null
				? this.editorOriginal.color()
				: SupernovaGroup.DEFAULT_COLOR;
		this.rgbToHsv(this.editColor);
		this.updatingHex = true;
		this.hexBox.setValue(String.format(Locale.ROOT, "%06X", this.editColor));
		this.updatingHex = false;
		this.hexBox.setTextColor(0xFF000000 | this.editColor);
		this.nameBox.setValue(this.editorOriginal != null ? this.editorOriginal.name() : "");
	}

	private void saveEditor() {
		String name = this.nameBox.getValue().strip();
		if (name.isEmpty()) {
			name = "未命名分组";
		}
		UUID id = this.editorOriginal != null ? this.editorOriginal.id() : new UUID(0L, 0L);
		ClientPacketDistributor.sendToServer(new SupernovaGroupActionMessage(
				SupernovaGroupActionMessage.Action.SAVE, id, name, this.editColor));
		this.closeEditor();
	}

	private Component selectLabel(UUID groupId) {
		if (!this.batchMode) {
			return Component.translatable("gui.full_funny.supernova_groups.select");
		}
		return Component.translatable(this.batchSelected.contains(groupId)
				? "gui.full_funny.supernova_groups.unselect"
				: "gui.full_funny.supernova_groups.batch_select");
	}

	private Component batchLabel() {
		if (!this.batchMode) {
			return Component.translatable("gui.full_funny.supernova_groups.batch");
		}
		return Component.translatable(this.batchSelected.isEmpty()
				? "gui.full_funny.supernova_groups.exit_batch"
				: "gui.full_funny.supernova_groups.delete_selected");
	}

	private void toggleBatch(UUID groupId) {
		if (!this.batchSelected.add(groupId)) {
			this.batchSelected.remove(groupId);
		}
		this.rebuildWidgets();
	}

	private void onBatchPressed() {
		if (!this.batchMode) {
			this.batchMode = true;
			this.batchSelected.clear();
			this.rebuildWidgets();
			return;
		}
		if (this.batchSelected.isEmpty()) {
			this.batchMode = false;
			this.rebuildWidgets();
			return;
		}
		for (UUID id : List.copyOf(this.batchSelected)) {
			ClientPacketDistributor.sendToServer(new SupernovaGroupActionMessage(
					SupernovaGroupActionMessage.Action.DELETE, id, "", 0));
		}
		this.batchSelected.clear();
		this.batchMode = false;
		this.rebuildWidgets();
	}

	private void deleteGroup(UUID id) {
		ClientPacketDistributor.sendToServer(new SupernovaGroupActionMessage(
				SupernovaGroupActionMessage.Action.DELETE, id, "", 0));
	}

	/** 服务端列表更新后刷新控件；由网络处理器调用。 */
	public void refreshFromData() {
		if (this.minecraft != null && !this.editorOpen) {
			this.rebuildWidgets();
		}
	}

	/**
	 * 26.1.2：{@code render} 改名为 {@code extractRenderState}，绘制参数是
	 * {@link GuiGraphicsExtractor}（只是「登记渲染状态」，真正提交给 GPU 由 GuiRenderer 统一做）。
	 *
	 * <p>★ 原 1.21.1 实现的第一行是 {@code this.renderBackground(...)}（只画一次原版模糊背景）。
	 * 26.1.2 里这一步由框架统一做：{@code Screen#extractRenderStateWithTooltipAndSubtitles} 会先
	 * {@code extractBackground}（模糊 + 菜单底色 / 游戏内半透明黑）再调本方法，
	 * 所以这里<b>不能</b>再画一遍（会叠成两层暗底）。原版所有 Screen 子类也是这么写的。
	 */
	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		if (this.editorOpen) {
			this.renderEditor(graphics, mouseX, mouseY, partialTick);
			return;
		}

		graphics.centeredText(this.font, this.title, this.leftPos + PANEL_W / 2,
				this.topPos + 12, 0xFFFFFFFF);

		List<SupernovaGroup> groups = SupernovaGroupClientData.groups();
		if (groups.isEmpty()) {
			graphics.centeredText(this.font,
					Component.translatable("gui.full_funny.supernova_groups.empty"),
					this.leftPos + PANEL_W / 2, this.topPos + 105, 0xFFFFFFFF);
		}

		int rowX = this.leftPos + 18;
		int rowY = this.topPos + 42;
		int actionsRight = rowX + ROW_W - ROW_RIGHT_PAD;
		UUID active = SupernovaGroupClientData.active();
		for (int row = 0; row < MAX_ROWS; row++) {
			int index = this.scroll + row;
			if (index >= groups.size()) {
				break;
			}
			SupernovaGroup group = groups.get(index);
			int y = rowY + row * ROW_H;
			boolean isActive = group.id().equals(active);
			boolean isSelected = this.batchSelected.contains(group.id());

			graphics.fill(rowX, y, rowX + ROW_W, y + ROW_H - 2,
					isSelected ? 0xFF2A3340 : 0xFF191D24);
			if (isActive || isSelected) {
				int border = isSelected ? 0xFFFFFFFF : group.argb();
				graphics.fill(rowX, y, rowX + ROW_W, y + 1, border);
				graphics.fill(rowX, y + ROW_H - 3, rowX + ROW_W, y + ROW_H - 2, border);
				graphics.fill(rowX, y, rowX + 1, y + ROW_H - 2, border);
				graphics.fill(rowX + ROW_W - 1, y, rowX + ROW_W, y + ROW_H - 2, border);
			}

			graphics.fill(rowX + 8, y + 8, rowX + 20, y + 20, 0xFF000000);
			graphics.fill(rowX + 9, y + 9, rowX + 19, y + 19, group.argb());

			int textX = rowX + 26;
			int textY = y + 9;
			int nameMaxWidth = actionsRight - ACTIONS_W - 8 - textX;
			String clipped = this.font.plainSubstrByWidth(group.name(), Math.max(20, nameMaxWidth));
			graphics.text(this.font, clipped, textX, textY, 0xFFFFFFFF, false);
			if (isActive) {
				// 「当前」跟在组名后面，不再单独占下一行。
				Component currentText = Component.translatable("gui.full_funny.supernova_groups.current");
				int statusX = textX + this.font.width(clipped) + 6;
				int actionsLeft = actionsRight - ACTIONS_W - 6;
				if (statusX + this.font.width(currentText) <= actionsLeft) {
					graphics.text(this.font, currentText, statusX, textY,
							0xFFFFFFFF, false);
				}
			}
		}

		for (Renderable renderable : this.renderables) {
			renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}

		for (DeleteIconButton button : this.deleteIcons) {
			if (button.active && button.visible) {
				// 26.1.2 的 blit 必须显式指定 RenderPipeline；这里和原 1.21.1 一样是「带纹理 + 混合」。
				graphics.blit(RenderPipelines.GUI_TEXTURED, DELETE_ICON, button.getX() + 5, button.getY() + 5,
						0.0F, 0.0F, 10, 9, 10, 9);
			}
		}
	}

	private void renderEditor(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		// 不再绘制米黄色外框；色盘、输入框和按钮直接浮在原版模糊背景上。
		// 这样色盘下方不会再突然多出一条黄色面板边。
		Component title = Component.translatable(this.editorOriginal == null
				? "gui.full_funny.supernova_groups.new_title"
				: "gui.full_funny.supernova_groups.edit_title");
		graphics.centeredText(this.font, title, this.editX + EDIT_W / 2,
				this.editY + 10, EDIT_TEXT);

		graphics.text(this.font,
				Component.translatable("gui.full_funny.supernova_groups.color_code"),
				this.editX + 20, this.editY + 22, EDIT_TEXT, true);
		graphics.text(this.font,
				Component.translatable("gui.full_funny.supernova_groups.name"),
				this.editX + 150, this.editY + 22, EDIT_TEXT, true);

		this.renderPicker(graphics);

		for (Renderable renderable : this.renderables) {
			renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}
	}

	private void renderPicker(GuiGraphicsExtractor graphics) {
		for (int x = 0; x < PICKER_SIZE; x++) {
			for (int y = 0; y < PICKER_SIZE; y++) {
				float s = x / (float) (PICKER_SIZE - 1);
				float v = 1.0F - y / (float) (PICKER_SIZE - 1);
				int rgb = Mth.hsvToRgb(this.editHue, s, v) & 0xFFFFFF;
				graphics.fill(this.pickerX + x, this.pickerY + y,
						this.pickerX + x + 1, this.pickerY + y + 1, 0xFF000000 | rgb);
			}
		}
		graphics.fill(this.pickerX - 1, this.pickerY - 1,
				this.pickerX + PICKER_SIZE + 1, this.pickerY, 0xFF000000);
		graphics.fill(this.pickerX - 1, this.pickerY + PICKER_SIZE,
				this.pickerX + PICKER_SIZE + 1, this.pickerY + PICKER_SIZE + 1, 0xFF000000);
		graphics.fill(this.pickerX - 1, this.pickerY,
				this.pickerX, this.pickerY + PICKER_SIZE, 0xFF000000);
		graphics.fill(this.pickerX + PICKER_SIZE, this.pickerY,
				this.pickerX + PICKER_SIZE + 1, this.pickerY + PICKER_SIZE, 0xFF000000);

		for (int y = 0; y < PICKER_SIZE; y++) {
			float h = y / (float) (PICKER_SIZE - 1);
			int rgb = Mth.hsvToRgb(h, 1.0F, 1.0F) & 0xFFFFFF;
			graphics.fill(this.hueX, this.pickerY + y,
					this.hueX + 14, this.pickerY + y + 1, 0xFF000000 | rgb);
		}
		graphics.fill(this.hueX - 1, this.pickerY - 1,
				this.hueX + 15, this.pickerY, 0xFF000000);
		graphics.fill(this.hueX - 1, this.pickerY + PICKER_SIZE,
				this.hueX + 15, this.pickerY + PICKER_SIZE + 1, 0xFF000000);
		graphics.fill(this.hueX - 1, this.pickerY,
				this.hueX, this.pickerY + PICKER_SIZE, 0xFF000000);
		graphics.fill(this.hueX + 14, this.pickerY,
				this.hueX + 15, this.pickerY + PICKER_SIZE, 0xFF000000);

		int markerX = this.pickerX + Math.round(this.editSaturation * (PICKER_SIZE - 1));
		int markerY = this.pickerY + Math.round((1.0F - this.editValue) * (PICKER_SIZE - 1));
		graphics.fill(markerX - 2, markerY, markerX + 3, markerY + 1, 0xFFFFFFFF);
		graphics.fill(markerX, markerY - 2, markerX + 1, markerY + 3, 0xFFFFFFFF);

		int hueY = this.pickerY + Math.round(this.editHue * (PICKER_SIZE - 1));
		graphics.fill(this.hueX - 2, hueY, this.hueX + 16, hueY + 1, 0xFFFFFFFF);
	}

	private void onHexChanged(String raw) {
		if (this.updatingHex || raw == null) {
			return;
		}
		if (raw.length() != 6 || !raw.matches("[0-9a-fA-F]{6}")) {
			this.hexBox.setTextColor(0xFFFF5555);
			return;
		}
		try {
			this.editColor = Integer.parseInt(raw, 16) & 0xFFFFFF;
			this.rgbToHsv(this.editColor);
			this.hexBox.setTextColor(0xFF000000 | this.editColor);
		} catch (NumberFormatException ignored) {
			this.hexBox.setTextColor(0xFFFF5555);
		}
	}

	private void updateFromPicker() {
		this.editColor = Mth.hsvToRgb(this.editHue, this.editSaturation, this.editValue) & 0xFFFFFF;
		this.updatingHex = true;
		this.hexBox.setValue(String.format(Locale.ROOT, "%06X", this.editColor));
		this.updatingHex = false;
		this.hexBox.setTextColor(0xFF000000 | this.editColor);
	}

	/**
	 * 26.1.2：鼠标事件从 {@code (double mouseX, double mouseY, int button)} 改成
	 * {@link MouseButtonEvent} 记录（{@code event.x()} / {@code event.y()} / {@code event.button()}）。
	 */
	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (this.editorOpen && event.button() == 0) {
			if (this.isInPicker(event.x(), event.y())) {
				this.dragging = 1;
				this.updatePicker(event.x(), event.y());
				return true;
			}
			if (this.isInHue(event.x(), event.y())) {
				this.dragging = 2;
				this.updateHue(event.y());
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (this.editorOpen && this.dragging == 1) {
			this.updatePicker(event.x(), event.y());
			return true;
		}
		if (this.editorOpen && this.dragging == 2) {
			this.updateHue(event.y());
			return true;
		}
		return super.mouseDragged(event, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		this.dragging = 0;
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!this.editorOpen && this.isMouseOver(mouseX, mouseY) && scrollY != 0.0D) {
			int maxScroll = Math.max(0, SupernovaGroupClientData.groups().size() - MAX_ROWS);
			if (maxScroll > 0) {
				this.scroll = Mth.clamp(this.scroll - (int) Math.signum(scrollY), 0, maxScroll);
				this.rebuildWidgets();
				return true;
			}
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	private boolean isInPicker(double mouseX, double mouseY) {
		return mouseX >= this.pickerX && mouseX < this.pickerX + PICKER_SIZE
				&& mouseY >= this.pickerY && mouseY < this.pickerY + PICKER_SIZE;
	}

	private boolean isInHue(double mouseX, double mouseY) {
		return mouseX >= this.hueX && mouseX < this.hueX + 14
				&& mouseY >= this.pickerY && mouseY < this.pickerY + PICKER_SIZE;
	}

	private void updatePicker(double mouseX, double mouseY) {
		this.editSaturation = Mth.clamp((float) ((mouseX - this.pickerX) / (PICKER_SIZE - 1)), 0.0F, 1.0F);
		this.editValue = 1.0F - Mth.clamp((float) ((mouseY - this.pickerY) / (PICKER_SIZE - 1)), 0.0F, 1.0F);
		this.updateFromPicker();
	}

	private void updateHue(double mouseY) {
		this.editHue = Mth.clamp((float) ((mouseY - this.pickerY) / (PICKER_SIZE - 1)), 0.0F, 1.0F);
		this.updateFromPicker();
	}

	private void rgbToHsv(int rgb) {
		float r = ((rgb >> 16) & 0xFF) / 255.0F;
		float g = ((rgb >> 8) & 0xFF) / 255.0F;
		float b = (rgb & 0xFF) / 255.0F;
		float max = Math.max(r, Math.max(g, b));
		float min = Math.min(r, Math.min(g, b));
		float delta = max - min;
		this.editValue = max;
		this.editSaturation = max <= 0.0F ? 0.0F : delta / max;
		if (delta <= 1.0E-6F) {
			this.editHue = 0.0F;
		} else if (max == r) {
			this.editHue = ((g - b) / delta + (g < b ? 6.0F : 0.0F)) / 6.0F;
		} else if (max == g) {
			this.editHue = ((b - r) / delta + 2.0F) / 6.0F;
		} else {
			this.editHue = ((r - g) / delta + 4.0F) / 6.0F;
		}
	}

	@Override
	public void onClose() {
		if (this.editorOpen) {
			this.closeEditor();
			return;
		}
		if (this.minecraft != null) {
			// 与 1.21.1 一致：本界面是 setScreen 打开的（不是 pushGuiLayer 叠层），
			// setScreen(null) 会顺带清空 NeoForge 的 GUI 层栈，不需要再 popGuiLayer。
			this.minecraft.setScreen(null);
		}
	}

	/**
	 * 图三 / 图四作为普通 / 悬停按钮底图，九宫格拉伸，避免窄按钮把边框压扁；
	 * 不可点击时换成玩家提供的深色底图（{@link #BUTTON_TEXTURE_DISABLED}）。
	 */
	private class GroupButton extends Button {

		private GroupButton(Component message, int x, int y, int width, int height, OnPress onPress) {
			super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
		}

		/**
		 * 26.1.2：按钮不再覆写 {@code renderWidget}，而是覆写
		 * {@code extractContents(GuiGraphicsExtractor, int, int, float)}
		 * （{@code AbstractButton.extractWidgetRenderState} 会先调它、再处理光标形状）。
		 */
		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			if (!this.active) {
				// 这一行 / 这个分组的按钮点不了（当前分组的选择键、批量模式下的编辑键等）：
				// 底图换成深色版本，一眼能看出「无法选择」。
				drawNineSlice(graphics, BUTTON_TEXTURE_DISABLED, this.getX(), this.getY(),
						this.getWidth(), this.getHeight(),
						BUTTON_DISABLED_TEX_W, BUTTON_DISABLED_TEX_H);
			} else {
				Identifier texture = this.isHoveredOrFocused()
						? BUTTON_TEXTURE_HOVER
						: BUTTON_TEXTURE;
				drawNineSlice(graphics, texture, this.getX(), this.getY(),
						this.getWidth(), this.getHeight(), BUTTON_TEX_W, BUTTON_TEX_H);
			}
			int color = this.active ? 0xFFFFFFFF : 0xFF9A9A9A;
			graphics.centeredText(Minecraft.getInstance().font, this.getMessage(),
					this.getX() + this.getWidth() / 2,
					this.getY() + (this.getHeight() - 8) / 2, color);
		}
	}

	private static void drawNineSlice(GuiGraphicsExtractor graphics, Identifier texture,
			int x, int y, int width, int height, int texW, int texH) {
		int border = Math.min(BUTTON_BORDER, Math.min(width / 2, height / 2));
		if (border <= 0) {
			return;
		}
		int innerW = texW - border * 2;
		int innerH = texH - border * 2;

		// 中间先铺，四边和四角后盖，避免缩放接缝。
		drawTexturePatch(graphics, texture, x + border, y + border,
				width - border * 2, height - border * 2,
				border, border, innerW, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x + border, y, width - border * 2, border,
				border, 0, innerW, border, texW, texH);
		drawTexturePatch(graphics, texture, x + border, y + height - border,
				width - border * 2, border, border, texH - border, innerW, border, texW, texH);
		drawTexturePatch(graphics, texture, x, y + border, border, height - border * 2,
				0, border, border, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y + border,
				border, height - border * 2, texW - border, border, border, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x, y, border, border, 0, 0, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y, border, border,
				texW - border, 0, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x, y + height - border, border, border,
				0, texH - border, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y + height - border,
				border, border, texW - border, texH - border, border, border, texW, texH);
	}

	private static void drawTexturePatch(GuiGraphicsExtractor graphics, Identifier texture,
			int x, int y, int width, int height, int u, int v, int sourceWidth, int sourceHeight,
			int texW, int texH) {
		if (width <= 0 || height <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
			return;
		}
		// 26.1.2：pose 从 PoseStack 换成 JOML 的 Matrix3x2fStack
		// （pushPose/popPose → pushMatrix/popMatrix，translate/scale 各少一个 z 分量）。
		var pose = graphics.pose();
		pose.pushMatrix();
		pose.translate((float) x, (float) y);
		pose.scale(width / (float) sourceWidth, height / (float) sourceHeight);
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture, 0, 0,
				(float) u, (float) v, sourceWidth, sourceHeight, texW, texH);
		pose.popMatrix();
	}

	private final class DeleteIconButton extends GroupButton {

		private DeleteIconButton(int x, int y, int width, int height, OnPress onPress) {
			super(Component.empty(), x, y, width, height, onPress);
			this.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
					Component.translatable("gui.full_funny.supernova_groups.delete")));
		}
	}
}
