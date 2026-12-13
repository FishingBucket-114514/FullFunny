package full_funny.client.gui;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.client.PotionDiscClientData;
import full_funny.network.PotionDiscActionMessage;
import full_funny.potion.PotionDiscData;
import full_funny.util.HeavyDiscReference;

/**
 * <b>药水飞盘 - 药水配置界面</b>（Tab + Shift + 右键 打开）。
 *
 * <p>上半区把飞盘上的每个药水条目平铺成一行（合成阶段已保证「一条 = 一种形态 + 一种效果」），
 * 行文本直接给出剂数 / 形态 / 效果名 / 等级 / 作用时长；多余条目带 {@code [多余]} 前缀。
 * 因每条只有一种效果，原先「展开看子效果」的层级已无意义，故去掉展开箭头与子行。
 */
public class PotionDiscManagerScreen extends Screen {
	private static final int PANEL_W = 420;
	private static final int PANEL_H = 300;

	// —— 药水列表区 ——
	private static final int ROW_H = 22;
	/** 可见行上限；实际行数按面板高度自适应（小窗口 / 高 GUI 缩放下自动减少）。 */
	private static final int MAX_VISIBLE_ROWS = 6;
	private static final int ROW_X_PAD = 12;

	// —— 行右侧删除按钮 ——
	/** 每行唯一的删除键：「删除此条目」，剂量为 0 时即整条删，无需再单列「删除主条目」。 */
	/** 压窄到 48：按钮宽度不超过条目浅色文字区，避免整行被按钮占满。 */
	private static final int DELETE_W = 48;

	// —— 按钮纹理（玩家提供的三态底图，九宫格拉伸）——
	private static final Identifier BUTTON_TEXTURE = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/potion_button.png");
	private static final Identifier BUTTON_TEXTURE_HOVER = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/potion_button_hover.png");
	private static final Identifier BUTTON_TEXTURE_DISABLED = Identifier.fromNamespaceAndPath(
			FullFunnyMod.MODID, "textures/gui/potion_button_disabled.png");
	/** 普通 / 悬停底图尺寸 300×64，不可点击底图 306×74。 */
	private static final int BUTTON_TEX_W = 300;
	private static final int BUTTON_TEX_H = 64;
	private static final int BUTTON_DISABLED_TEX_W = 306;
	private static final int BUTTON_DISABLED_TEX_H = 74;
	private static final int BUTTON_BORDER = 4;

	// —— 背包选择区（单行横向滚动）——
	private static final int SLOT = 28;
	private static final int SLOT_GAP = 3;

	private int panelW;
	private int panelH;
	private int maxRows;
	private int leftPos;
	private int topPos;
	private int scroll;

	/** 背包区横向滚动偏移与当前可见列数。 */
	private int invOffset;
	private int invCols;

	/** 选中的背包格子下标（单选，-1 表示未选，不转换物品）。 */
	private int selectedSlot = -1;

	/** 删除 / 转移各自独立的剂量数；0 = 不处理（Ctrl+A + 左键才是整条处理）。 */
	private int deleteDoses = 1;
	private int transferDoses = 1;
	private EditBox doseBox;

	/** Ctrl+A 全选条目：左键按钮整条删除 / 转移所有条目，忽略剂量框。 */
	private boolean selectAll;

	/** 上一次刷新时界面能看到的背包槽位；用来把新生成的物品自动滚进可见区。 */
	private List<Integer> lastInventorySlots = List.of();

	/** 删除二次确认：记录待确认的按钮 key 与截止时间。 */
	private String confirmKey;
	private long confirmUntil;

	/** 一行 = 一个药水条目。无子行、无展开状态。 */
	private static final class DisplayRow {
		final int entryIndex;
		final int y;

		DisplayRow(int entryIndex, int y) {
			this.entryIndex = entryIndex;
			this.y = y;
		}
	}

	public PotionDiscManagerScreen() {
		super(Component.translatable("gui.full_funny.potion_disc_manager.title"));
	}

	/** 服务端删除后的数据刷新进来时重建按钮。 */
	public void refreshFromData() {
		List<Integer> before = this.lastInventorySlots;
		List<Integer> after = inventorySlots();
		// 转移生成的新物品若符合背包筛选，自动滚进可见区并选中，
		// 避免它被 inventory.add 塞到后面的槽位后，界面却还停在旧滚动位置而看不到。
		for (int slot : after) {
			if (!before.contains(slot)) {
				int index = after.indexOf(slot);
				this.invOffset = Mth.clamp(index - this.invCols + 1, 0,
						Math.max(0, after.size() - this.invCols));
				this.selectedSlot = slot;
				break;
			}
		}
		this.lastInventorySlots = after;
		this.rebuildControls();
	}

	@Override
	protected void init() {
		// 面板尺寸自适应逻辑屏幕：高 GUI 缩放 / 小窗口时逻辑宽高会变小，
		// 固定尺寸会溢出屏幕（截图里背包区被裁就是这个原因）。
		this.panelW = Math.min(PANEL_W, Math.max(240, this.width - 16));
		this.panelH = Math.min(PANEL_H, Math.max(200, this.height - 16));
		// 列表可用高度 = 面板高 - 固定开销（标题 56 + 列表下边距 8 + 背包标题 18 +
		// 格子 28 + 剂量标签行 16 + 底部按钮行 30 + 底边距 4）。
		int fixed = 56 + 8 + 18 + SLOT + 46 + 4;
		int rows = (this.panelH - fixed) / ROW_H;
		this.maxRows = Mth.clamp(rows, 1, MAX_VISIBLE_ROWS);
		// 行数减少后按实际内容高度收缩面板，避免底部留一大片空白。
		this.panelH = Math.min(this.panelH, 56 + this.maxRows * ROW_H + 8 + 18 + SLOT + 46 + 4);

		// 背包可见列数：面板宽度容不下 9 列时按比例减少，至少 3 列。
		this.invCols = Mth.clamp((this.panelW - 12 + SLOT_GAP) / (SLOT + SLOT_GAP), 3, 9);

		this.leftPos = (this.width - this.panelW) / 2;
		this.topPos = Math.max(4, (this.height - this.panelH) / 2);
		this.lastInventorySlots = inventorySlots();
		buildControls();
	}

	private void rebuildControls() {
		this.clearWidgets();
		buildControls();
	}

	/**
	 * 背包里可展示的格子：只列出各种药水 / 箭矢 / 药水箭 / 玻璃瓶，且排除手持的飞盘。
	 * 其余杂物（工具、方块等）不进入选取列表。
	 */
	private List<Integer> inventorySlots() {
		List<Integer> slots = new ArrayList<>();
		if (this.minecraft == null || this.minecraft.player == null) {
			return slots;
		}
		var player = this.minecraft.player;
		ItemStack mainHand = player.getMainHandItem();
		ItemStack offHand = player.getOffhandItem();
		var inv = player.getInventory();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack stack = inv.getItem(i);
			if (stack.isEmpty() || !isBrowsable(stack)) {
				continue;
			}
			// 手持的飞盘（正在编辑的那枚，以及另一只手若也拿着飞盘）不进入物品选取列表。
			boolean heldDisc = (stack == mainHand || stack == offHand)
					&& HeavyDiscReference.isThrowingDisc(stack);
			if (heldDisc) {
				continue;
			}
			slots.add(i);
		}
		return slots;
	}

	/** 只在背包栏展示与药水转换相关的物品（含玻璃瓶——可转成瓶装药水）。 */
	private static boolean isBrowsable(ItemStack stack) {
		return stack.is(Items.POTION) || stack.is(Items.SPLASH_POTION) || stack.is(Items.LINGERING_POTION)
				|| stack.is(Items.ARROW) || stack.is(Items.TIPPED_ARROW)
				|| stack.is(Items.GLASS_BOTTLE);
	}

	/** 背包区当前可见的格子下标（单行，受 invOffset 限制）。 */
	private List<Integer> visibleInventorySlots() {
		List<Integer> all = inventorySlots();
		List<Integer> out = new ArrayList<>();
		for (int n = this.invOffset; n < Math.min(all.size(), this.invOffset + this.invCols); n++) {
			out.add(all.get(n));
		}
		return out;
	}

	private int listTop() {
		return this.topPos + 56;
	}

	private int invTitleY() {
		return this.listTop() + this.maxRows * ROW_H + 8;
	}

	private int invTop() {
		return this.invTitleY() + 18;
	}

	private int invX() {
		return this.leftPos + (this.panelW - invWidth()) / 2;
	}

	/** 物品行按「实际可见个数」居中：不足 invCols 个时整体居中，而不是靠左留右空。 */
	private int invWidth() {
		int n = visibleInventorySlots().size();
		if (n <= 0) {
			return 0;
		}
		return n * (SLOT + SLOT_GAP) - SLOT_GAP;
	}

	/** 一条药水的所有效果（拆分后通常只有一种）。 */
	private static List<MobEffectInstance> effectsOf(PotionDiscData.Entry entry) {
		List<MobEffectInstance> out = new ArrayList<>();
		for (MobEffectInstance e : entry.potion().getAllEffects()) {
			out.add(e);
		}
		return out;
	}

	/** 构建全部行（不截断），供滚动定位与可见区切片共用。每个条目一行。 */
	private List<DisplayRow> allRows() {
		List<PotionDiscData.Entry> entries = PotionDiscClientData.data().entries();
		List<DisplayRow> rows = new ArrayList<>();
		int y = listTop();
		for (int i = 0; i < entries.size(); i++) {
			rows.add(new DisplayRow(i, y));
			y += ROW_H;
		}
		return rows;
	}

	/** 按当前滚动偏移截取可见行，并重排 y（保证从列表顶部连续排列）。 */
	private List<DisplayRow> displayRows() {
		List<DisplayRow> all = allRows();
		int from = Mth.clamp(this.scroll, 0, Math.max(0, all.size() - 1));
		int to = Math.min(all.size(), from + this.maxRows);
		List<DisplayRow> rows = new ArrayList<>();
		int y = listTop();
		for (int i = from; i < to; i++) {
			rows.add(new DisplayRow(all.get(i).entryIndex, y));
			y += ROW_H;
		}
		return rows;
	}

	private void buildControls() {
		// 可展示格子变化后，失效的选中格 / 滚动偏移要收口，避免指向隐藏槽位。
		int available = inventorySlots().size();
		if (this.selectedSlot >= 0 && !inventorySlots().contains(this.selectedSlot)) {
			this.selectedSlot = -1;
		}
		this.invOffset = Mth.clamp(this.invOffset, 0, Math.max(0, available - this.invCols));

		List<PotionDiscData.Entry> entries = PotionDiscClientData.data().entries();
		int rowX = this.leftPos + ROW_X_PAD;
		int rowW = this.panelW - ROW_X_PAD * 2;
		List<DisplayRow> rows = displayRows();

		boolean transferring = transferMode();
		String rowLabelKey = transferring
				? (this.selectAll ? "gui.full_funny.potion_disc_manager.transfer_all"
						: "gui.full_funny.potion_disc_manager.transfer_row")
				: (this.selectAll ? "gui.full_funny.potion_disc_manager.delete_all"
						: "gui.full_funny.potion_disc_manager.delete_row");
		for (DisplayRow row : rows) {
			int finalIndex = row.entryIndex;
			int y = row.y;
			// 未选物品 = 删除；选中物品 = 转移到选中格；Ctrl+A 后左键 = 整条处理全部条目。
			int delBtnX = rowX + rowW - DELETE_W - 6;

			String rowKey = "row:" + finalIndex;
			Button rowBtn = coloredButton(labelFor(rowKey, rowLabelKey),
					armed(rowKey) ? 0xFFFF5555 : 0xFFFFFFFF,
					button -> runConfirmed(rowKey, () -> {
						if (this.selectAll) {
							sendDelete(allIndices(entries.size()), Integer.MAX_VALUE);
						} else {
							sendDelete(List.of(finalIndex), currentDoses());
						}
					}));
			rowBtn.setX(delBtnX);
			// 与浅色条目块同高同纵向位置：条目块画在 y ~ y+ROW_H-2，按钮上下边缘必须完全齐平。
			rowBtn.setY(y);
			rowBtn.setSize(DELETE_W, ROW_H - 2);
			this.addRenderableWidget(rowBtn);
		}

		// ——— 底部操作按钮（紧凑一行，按 panelW 等比压缩，避免小面板重叠 / 越界）———
		int buttonY = this.topPos + this.panelH - 30;
		int inner = this.panelW - 12;
		int gap = 4;
		int usable = inner - gap * 4;
		int[] ratio = { 18, 40, 18, 88, 58 }; // -, 剂量输入框, +, 按量全部, 关闭
		int total = 0;
		for (int w : ratio) {
			total += w;
		}
		int[] widths = new int[5];
		int[] xs = new int[5];
		int cursor = this.leftPos + 6;
		for (int i = 0; i < ratio.length; i++) {
			widths[i] = Math.max(16, usable * ratio[i] / total);
			xs[i] = cursor;
			cursor += widths[i] + gap;
		}

		Button minusBtn = texturedButton(Component.literal("-"),
				button -> setCurrentDoses(currentDoses() - 1));
		minusBtn.setX(xs[0]);
		minusBtn.setY(buttonY);
		minusBtn.setSize(widths[0], 20);
		this.addRenderableWidget(minusBtn);

		// - 与 + 之间：当前模式的独立剂量。删除与转移分开记忆，0 = 不处理。
		this.doseBox = new EditBox(this.font, xs[1], buttonY, widths[1], 20,
				Component.translatable("gui.full_funny.potion_disc_manager.dose_box"));
		this.doseBox.setMaxLength(2);
		this.doseBox.setFilter(text -> text.isEmpty()
				|| (text.length() <= 2 && text.chars().allMatch(Character::isDigit)));
		this.doseBox.setValue(Integer.toString(currentDoses()));
		this.doseBox.setResponder(text -> {
			try {
				setDoseField(Mth.clamp(text.isEmpty() ? 0 : Integer.parseInt(text), 0, 64));
			} catch (NumberFormatException ignored) {
				setDoseField(0);
			}
		});
		this.addRenderableWidget(this.doseBox);

		Button plusBtn = texturedButton(Component.literal("+"),
				button -> setCurrentDoses(currentDoses() + 1));
		plusBtn.setX(xs[2]);
		plusBtn.setY(buttonY);
		plusBtn.setSize(widths[2], 20);
		this.addRenderableWidget(plusBtn);

		// 底部批量键始终按当前剂量处理全部条目，不受 Ctrl+A 影响；
		// 整条全删/全转只有 Ctrl+A + 行按钮那一条路径。
		String allKey = "all";
		Button allBtn = coloredButton(
				labelFor(allKey, transferring
						? "gui.full_funny.potion_disc_manager.transfer_all_dose"
						: "gui.full_funny.potion_disc_manager.delete_all_dose"),
				armed(allKey) ? 0xFFFF5555 : 0xFFFFFFFF,
				button -> runConfirmed(allKey, () ->
						sendDelete(allIndices(entries.size()), currentDoses())));
		allBtn.setX(xs[3]);
		allBtn.setY(buttonY);
		allBtn.setSize(widths[3], 20);
		this.addRenderableWidget(allBtn);

		Button closeBtn = texturedButton(
				Component.translatable("gui.full_funny.potion_disc_manager.close"),
				button -> this.onClose());
		closeBtn.setX(xs[4]);
		closeBtn.setY(buttonY);
		closeBtn.setSize(widths[4], 20);
		this.addRenderableWidget(closeBtn);

		// ——— 背包格子按钮（透明按钮提供点击区域，图标在 extractRenderState 里画在上层）———
		int invTop = invTop();
		int invX = invX();
		List<Integer> visible = visibleInventorySlots();
		for (int n = 0; n < visible.size(); n++) {
			int slot = visible.get(n);
			int x = invX + n * (SLOT + SLOT_GAP);
			int finalSlot = slot;

			this.addRenderableWidget(Button.builder(Component.literal(""), button -> {
				// 单选：再点一次取消；点别的格子改选它。
				// 切换目标时清掉未完成的删除确认，避免确认态跨「删除 / 转移」语义残留。
				this.selectedSlot = this.selectedSlot == finalSlot ? -1 : finalSlot;
				clearConfirm();
				this.rebuildControls();
			}).pos(x, invTop).size(SLOT, SLOT).build());
		}
	}

	// ——— 删除二次确认 ———

	private boolean armed(String key) {
		return key.equals(this.confirmKey) && System.currentTimeMillis() < this.confirmUntil;
	}

	private void clearConfirm() {
		this.confirmKey = null;
		this.confirmUntil = 0L;
	}

	private Component confirmLabel() {
		String key = transferMode()
				? "gui.full_funny.potion_disc_manager.confirm_transfer"
				: "gui.full_funny.potion_disc_manager.confirm";
		return Component.translatable(key).withStyle(ChatFormatting.RED, ChatFormatting.BOLD);
	}

	/** 用控件前景色给按钮文字上色：26.1.2 的渲染管线会忽略 Component 上的 ChatFormatting 颜色。 */
	private static Button coloredButton(Component label, int color, Button.OnPress onPress) {
		return texturedButton(label, color, onPress);
	}

	/** 同 coloredButton，但用默认文字色（底部 - / + / 关闭）。 */
	private static Button texturedButton(Component label, Button.OnPress onPress) {
		TexturedButton button = new TexturedButton(label, onPress);
		return button;
	}

	private static TexturedButton texturedButton(Component label, int color, Button.OnPress onPress) {
		TexturedButton button = new TexturedButton(label, onPress);
		button.setFGColor(color);
		return button;
	}

	/**
	 * 用玩家提供的三态底图绘制的按钮：普通 / 悬停 / 不可点击各一张。
	 *
	 * <p>26.1.2 不再覆写 {@code renderWidget}，改为覆写 {@code extractContents}
	 * （{@code AbstractButton.extractWidgetRenderState} 会先调它）。底图走九宫格拉伸，
	 * 文字用 {@link #getFGColor()} 上色，保留原来的红 / 白 / 蓝字语义。
	 */
	private static class TexturedButton extends Button {
		private TexturedButton(Component message, OnPress onPress) {
			super(0, 0, 0, 0, message, onPress, DEFAULT_NARRATION);
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			Identifier tex;
			int texW, texH;
			if (!this.active) {
				tex = BUTTON_TEXTURE_DISABLED;
				texW = BUTTON_DISABLED_TEX_W;
				texH = BUTTON_DISABLED_TEX_H;
			} else {
				boolean hover = this.isHoveredOrFocused();
				tex = hover ? BUTTON_TEXTURE_HOVER : BUTTON_TEXTURE;
				texW = BUTTON_TEX_W;
				texH = BUTTON_TEX_H;
			}
			drawNineSlice(graphics, tex, this.getX(), this.getY(),
					this.getWidth(), this.getHeight(), texW, texH);
			graphics.centeredText(Minecraft.getInstance().font, this.getMessage(),
					this.getX() + this.getWidth() / 2,
					this.getY() + (this.getHeight() - 8) / 2, this.getFGColor());
		}
	}

	/** 九宫格：四角不拉伸，四边单向拉伸，中间双向拉伸。 */
	private static void drawNineSlice(GuiGraphicsExtractor graphics, Identifier texture,
			int x, int y, int width, int height, int texW, int texH) {
		int border = Math.min(BUTTON_BORDER, Math.min(width / 2, height / 2));
		if (border <= 0) {
			return;
		}
		int innerW = texW - border * 2;
		int innerH = texH - border * 2;
		drawTexturePatch(graphics, texture, x + border, y + border,
				width - border * 2, height - border * 2, border, border, innerW, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x + border, y,
				width - border * 2, border, border, 0, innerW, border, texW, texH);
		drawTexturePatch(graphics, texture, x + border, y + height - border,
				width - border * 2, border, border, texH - border, innerW, border, texW, texH);
		drawTexturePatch(graphics, texture, x, y + border, border,
				height - border * 2, 0, border, border, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y + border, border,
				height - border * 2, texW - border, border, border, innerH, texW, texH);
		drawTexturePatch(graphics, texture, x, y, border, border, 0, 0, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y, border, border,
				texW - border, 0, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x, y + height - border, border, border,
				0, texH - border, border, border, texW, texH);
		drawTexturePatch(graphics, texture, x + width - border, y + height - border, border, border,
				texW - border, texH - border, border, border, texW, texH);
	}

	private static void drawTexturePatch(GuiGraphicsExtractor graphics, Identifier texture,
			int x, int y, int width, int height, int u, int v, int sourceWidth, int sourceHeight,
			int texW, int texH) {
		if (width <= 0 || height <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
			return;
		}
		var pose = graphics.pose();
		pose.pushMatrix();
		pose.translate((float) x, (float) y);
		pose.scale(width / (float) sourceWidth, height / (float) sourceHeight);
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture, 0, 0,
				(float) u, (float) v, sourceWidth, sourceHeight, texW, texH);
		pose.popMatrix();
	}

	/** 当前模式（删除 / 转移）的独立剂量。 */
	private int currentDoses() {
		return transferMode() ? this.transferDoses : this.deleteDoses;
	}

	/** 只改字段，不回写输入框——给 EditBox 的 responder 用，避免递归。 */
	private void setDoseField(int value) {
		if (transferMode()) {
			this.transferDoses = value;
		} else {
			this.deleteDoses = value;
		}
	}

	/** 改当前模式的剂量并回写输入框（- / + 按钮走这里）。 */
	private void setCurrentDoses(int value) {
		int clamped = Mth.clamp(value, 0, 64);
		setDoseField(clamped);
		if (this.doseBox != null) {
			this.doseBox.setValue(Integer.toString(clamped));
		}
	}

	/** 0..size-1 的条目下标列表。 */
	private static List<Integer> allIndices(int size) {
		List<Integer> indices = new ArrayList<>(size);
		for (int i = 0; i < size; i++) {
			indices.add(i);
		}
		return indices;
	}

	private Component labelFor(String key, String translationKey) {
		return armed(key) ? confirmLabel() : Component.translatable(translationKey);
	}

	/** 第一次点击把该键设为待确认并重建按钮（文案变红）；5 秒内再点同一键才执行。 */
	private void runConfirmed(String key, Runnable action) {
		if (armed(key)) {
			clearConfirm();
			action.run();
		} else {
			this.confirmKey = key;
			this.confirmUntil = System.currentTimeMillis() + 5000L;
			this.rebuildControls();
		}
	}

	/**
	 * 是否处于「转移」语义：玩家点选了背包里的目标格。
	 * 此时同一删除操作会把飞盘上的药效写入选中物品，按钮文案随之切换。
	 */
	private boolean transferMode() {
		if (this.selectedSlot < 0 || this.minecraft == null || this.minecraft.player == null) {
			return false;
		}
		return !this.minecraft.player.getInventory().getItem(this.selectedSlot).isEmpty();
	}

	/** 单选模式下传给服务端的背包格子列表；空列表 = 不转换任何物品。 */
	private List<Integer> chosenSlots() {
		return this.selectedSlot >= 0 ? List.of(this.selectedSlot) : List.of();
	}

	private void sendDelete(List<Integer> indices, int doses) {
		ClientPacketDistributor.sendToServer(
				PotionDiscActionMessage.delete(PotionDiscClientData.offhand(), indices, doses, chosenSlots()));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		graphics.fill(0, 0, this.width, this.height, 0x99000000);
		graphics.fill(this.leftPos, this.topPos, this.leftPos + this.panelW, this.topPos + this.panelH, 0xFF11151C);
		graphics.centeredText(this.font, this.title, this.leftPos + this.panelW / 2, this.topPos + 10, 0xFFFFFFFF);

		List<PotionDiscData.Entry> entries = PotionDiscClientData.data().entries();
		// 没有任何条目时不显示「共0条」，避免与空列表提示重复。
		if (!entries.isEmpty()) {
			graphics.text(this.font, Component.translatable("gui.full_funny.potion_disc_manager.count", entries.size()),
					this.leftPos + 16, this.topPos + 30, 0xFFAAAAAA, false);
		}
		if (this.selectAll) {
			graphics.text(this.font,
					Component.translatable("gui.full_funny.potion_disc_manager.select_all_hint"),
					this.leftPos + 16, this.topPos + 42, 0xFFFFD45A, false);
		}

		int rowX = this.leftPos + ROW_X_PAD;
		int rowW = this.panelW - ROW_X_PAD * 2;
		int textX = rowX + 6;
		// 右侧一列按钮：未选物品时删除此条目，选中物品后转移此条目。
		int rightBtns = DELETE_W + 6;
		int textW = Math.max(20, rowW - 12 - rightBtns);

		List<DisplayRow> rows = displayRows();
		for (DisplayRow row : rows) {
			int y = row.y;
			PotionDiscData.Entry entry = entries.get(row.entryIndex);
			// 多余条目用褐色背景，普通条目用深蓝灰，视觉上区分但仍在同一层级。
			graphics.fill(rowX, y, rowX + rowW, y + ROW_H - 2,
					entry.pending() ? 0xFF232016 : 0xFF191D24);
			if (this.selectAll) {
				// 全选态：左右两侧金色竖条标出「左键将整条处理」的行。
				graphics.fill(rowX, y, rowX + 2, y + ROW_H - 2, 0xFFFFD45A);
				graphics.fill(rowX + rowW - 2, y, rowX + rowW, y + ROW_H - 2, 0xFFFFD45A);
			}
			List<MobEffectInstance> effects = effectsOf(entry);
			String prefix = describePrefix(entry);       // [主条目]/[多余] + 形态
			String tinted = describeEffects(effects);    // 效果名 + 等级 + 时长
			String count = " ×" + entry.charges();       // ×n 排在行尾
			int tint = effects.isEmpty() ? 0xFFBBD0E0 : effectColor(effects.get(0));
			// 文本靠左、不缩进：两类条目用 [主条目] / [多余] 前缀区分，剂数放行尾。
			drawTinted(graphics, prefix, tinted, count, textX, textW, y + 6, 0xFFAAAAAA, tint, 0xFFAAAAAA);
		}

		if (entries.isEmpty()) {
			graphics.centeredText(this.font,
					Component.translatable("gui.full_funny.potion_disc_manager.empty"),
					this.leftPos + this.panelW / 2, listTop() + 24, 0xFFAAAAAA);
		}

		// ——— 剂量标签（绿色，位于背包格子与底部按钮之间；随「删除 / 转移」语义切换）———
		graphics.text(this.font,
				Component.translatable(transferMode()
						? "gui.full_funny.potion_disc_manager.transfer_dose_label"
						: "gui.full_funny.potion_disc_manager.dose_label"),
				this.leftPos + 16, invTop() + SLOT + 4, 0xFF55FF55, false);

		// ——— 背包选择区标题 / 提示 ———
		int invTop = invTop();
		graphics.text(this.font, Component.translatable("gui.full_funny.potion_disc_manager.inv_title"),
				this.leftPos + 16, invTitleY(), 0xFFFFD45A, false);
		// 未选中物品时给出操作提示；选中后才套「选中：<物品名>」模板。
		String hint = this.selectedSlot < 0
				? Component.translatable("gui.full_funny.potion_disc_manager.inv_none").getString()
				: Component.translatable("gui.full_funny.potion_disc_manager.inv_hint",
						selectedSlotLabel()).getString();
		// 标题较宽，小面板下与之重叠；空间不足时省略这行提示。
		int hintX = this.leftPos + Math.max(230, this.panelW / 2);
		int hintW = Math.max(0, this.leftPos + this.panelW - 8 - hintX);
		if (hintW > 40) {
			graphics.text(this.font, this.font.plainSubstrByWidth(hint, hintW),
					hintX, invTitleY(), 0xFFAAAAAA, false);
		}

		for (var renderable : this.renderables) {
			renderable.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}

		if (this.minecraft != null && this.minecraft.player != null) {
			var inv = this.minecraft.player.getInventory();
			int invX = invX();
			List<Integer> visible = visibleInventorySlots();
			for (int n = 0; n < visible.size(); n++) {
				int slot = visible.get(n);
				int x = invX + n * (SLOT + SLOT_GAP);
				int y = invTop;
				graphics.fill(x, y, x + SLOT, y + SLOT, 0xFF20262F);
				ItemStack stack = inv.getItem(slot);
				graphics.item(stack, x + 6, y + 6);
				graphics.itemDecorations(this.font, stack, x + 6, y + 6);
				if (this.selectedSlot == slot) {
					graphics.fill(x, y, x + SLOT, y + 2, 0xFFFFD45A);
					graphics.fill(x, y + SLOT - 2, x + SLOT, y + SLOT, 0xFFFFD45A);
					graphics.fill(x, y, x + 2, y + SLOT, 0xFFFFD45A);
					graphics.fill(x + SLOT - 2, y, x + SLOT, y + SLOT, 0xFFFFD45A);
				}
			}
			// 左右滚动指示：左箭头 X 保持现状，右箭头按相同间距镜像，整体下移一点。
			List<Integer> all = inventorySlots();
			int arrowY = invTop + 10;
			int arrowW = this.font.width("<"); // < 与 > 字形等宽
			int leftArrowX = Math.max(this.leftPos + 2, invX - 14);
			int rightArrowX = Math.min(this.leftPos + this.panelW - arrowW - 2,
					invX + invWidth() + 14 - arrowW);
			if (this.invOffset > 0) {
				graphics.text(this.font, Component.literal("<"), leftArrowX, arrowY, 0xFFFFFFFF, false);
			}
			if (this.invOffset + this.invCols < all.size()) {
				graphics.text(this.font, Component.literal(">"), rightArrowX, arrowY, 0xFFFFFFFF, false);
			}
		}
		// 所有内容画完后登记 tooltip：本帧最上层统一绘制。
		this.extractItemTooltip(graphics, mouseX, mouseY);
	}

	/**
	 * 三段式绘制：前缀（[主条目]/[多余] + 形态）与行尾 ×n 用中性色，
	 * 中间的效果名 + 等级 + 作用时间用强调色。文本靠左、无缩进；整行一起跑马灯避免错位。
	 */
	private void drawTinted(GuiGraphicsExtractor graphics, String prefix, String tinted, String tail,
			int x, int width, int y, int prefixColor, int tintColor, int tailColor) {
		String full = prefix + tinted + tail;
		String shown = marquee(full, width, full.hashCode());
		int drawX = x;
		int prefixLen = prefix.length();
		int tintedLen = tinted.length();
		// 跑马灯可能从中间开始：此时段边界已被滚出，只画整段文本即可。
		if (shown.startsWith(prefix)) {
			graphics.text(this.font, prefix, drawX, y, prefixColor, false);
			int x1 = drawX + this.font.width(prefix);
			String mid = shown.length() > prefixLen
					? shown.substring(prefixLen, Math.min(shown.length(), prefixLen + tintedLen))
					: "";
			graphics.text(this.font, mid, x1, y, tintColor, false);
			int x2 = x1 + this.font.width(mid);
			if (shown.length() > prefixLen + tintedLen) {
				graphics.text(this.font, shown.substring(prefixLen + tintedLen), x2, y, tailColor, false);
			}
		} else {
			graphics.text(this.font, shown, drawX, y, tintColor, false);
		}
	}

	/** 选中格的名字（用于提示行）。 */
	private String selectedSlotLabel() {
		if (this.selectedSlot < 0 || this.minecraft == null || this.minecraft.player == null) {
			return Component.translatable("gui.full_funny.potion_disc_manager.inv_none").getString();
		}
		ItemStack stack = this.minecraft.player.getInventory().getItem(this.selectedSlot);
		if (stack.isEmpty()) {
			return Component.translatable("gui.full_funny.potion_disc_manager.inv_none").getString();
		}
		return stack.getHoverName().getString();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (scrollY == 0.0D) {
			return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
		}
		int invY = invTop();

		// 光标停在背包物品区：滚轮左右滚动展示包内物品。
		if (mouseX >= this.leftPos && mouseX <= this.leftPos + this.panelW
				&& mouseY >= invY - 2 && mouseY <= invY + SLOT + 2) {
			int maxOffset = Math.max(0, inventorySlots().size() - this.invCols);
			if (maxOffset > 0) {
				int next = Mth.clamp(this.invOffset + (scrollY < 0 ? 1 : -1), 0, maxOffset);
				if (next != this.invOffset) {
					this.invOffset = next;
					this.rebuildControls();
				}
				return true;
			}
		}

		// 否则在药水列表区：逐行滚动。
		int listBottom = listTop() + this.maxRows * ROW_H;
		if (mouseX >= this.leftPos && mouseX <= this.leftPos + this.panelW
				&& mouseY >= listTop() && mouseY <= listBottom) {
			int maxScroll = Math.max(0, allRows().size() - this.maxRows);
			if (maxScroll > 0) {
				this.scroll = Mth.clamp(this.scroll - (int) Math.signum(scrollY), 0, maxScroll);
				this.rebuildControls();
				return true;
			}
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	/** Ctrl+A 切换「全选条目」：此时左键按钮整条处理全部条目，不受剂量框控制。 */
	@Override
	public boolean keyPressed(KeyEvent event) {
		// 26.1.2：keyPressed 入参改为 KeyEvent，Ctrl+A 直接用 InputWithModifiers#isSelectAll()。
		if (event.isSelectAll()) {
			this.selectAll = !this.selectAll;
			clearConfirm();
			this.rebuildControls();
			return true;
		}
		return super.keyPressed(event);
	}

	/** 增益效果用蓝色，有害效果用红色；颜色只作用于药水名 / 等级 / 时长。 */
	private static int effectColor(MobEffectInstance effect) {
		return effect.getEffect().value().isBeneficial() ? 0xFF6FBEFF : 0xFFFF6B6B;
	}

	/** 效果的可读名 + 罗马数字等级。 */
	private static String effectName(MobEffectInstance effect) {
		String name = effect.getEffect().value().getDisplayName().getString();
		int level = effect.getAmplifier() + 1;
		return name + " " + roman(level);
	}

	private static String roman(int n) {
		return switch (n) {
			case 1 -> "I"; case 2 -> "II"; case 3 -> "III"; case 4 -> "IV"; case 5 -> "V";
			default -> String.valueOf(n);
		};
	}

	private static String durationText(MobEffectInstance effect) {
		if (effect.isInfiniteDuration()) {
			return "∞";
		}
		int seconds = effect.getDuration() / 20;
		return (seconds / 60) + ":" + String.format("%02d", seconds % 60);
	}

	/** 条目前缀：[主条目]/[多余] + 形态（中性色部分）；剂数已移到行尾。 */
	private static String describePrefix(PotionDiscData.Entry entry) {
		StringBuilder sb = new StringBuilder();
		sb.append(entry.pending() ? "[多余] " : "[主条目] ");
		sb.append(entry.isLingering() ? "滞留" : entry.isSplash() ? "喷溅" : "饮用").append("  ");
		return sb.toString();
	}

	/** 效果名 + 等级 + 作用时长（强调色部分），时长直接放在同一行。 */
	private static String describeEffects(List<MobEffectInstance> effects) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < effects.size(); i++) {
			if (i > 0) {
				sb.append(" + ");
			}
			MobEffectInstance effect = effects.get(i);
			sb.append(effectName(effect)).append(" (").append(durationText(effect)).append(")");
		}
		return sb.toString();
	}

	/** 文本超出可用宽度时做跑马灯滚动。 */
	private String marquee(String text, int maxWidth, int rowSeed) {
		int tw = this.font.width(text);
		if (tw <= maxWidth) {
			return text;
		}
		int gap = 30;
		int cycle = tw + gap;
		int shift = (int) ((System.currentTimeMillis() / 45L + rowSeed * 37L) % cycle);
		String head = this.font.plainSubstrByWidth(text, Math.min(shift, tw));
		String rest = text.substring(head.length());
		String visible = this.font.plainSubstrByWidth(rest, maxWidth);
		if (this.font.width(visible) < maxWidth) {
			int need = maxWidth - this.font.width(visible) - 8;
			if (need > 0) {
				visible = visible + "   " + this.font.plainSubstrByWidth(text, need);
			}
		}
		return visible;
	}

	/**
	 * 光标悬停在背包物品格上时显示该物品的原生提示（名字 / 描述 / 附魔 / NBT 等）。
	 * 本类继承 {@link Screen}，没有 {@code AbstractContainerScreen#extractTooltip} 可覆写，
	 * 所以在 {@link #extractRenderState} 末尾、所有内容画完之后直接提交给下一帧绘制。
	 */
	private void extractItemTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (this.minecraft == null || this.minecraft.player == null) {
			return;
		}
		int invTop = invTop();
		int invX = invX();
		List<Integer> visible = visibleInventorySlots();
		for (int n = 0; n < visible.size(); n++) {
			int x = invX + n * (SLOT + SLOT_GAP);
			if (mouseX >= x && mouseX < x + SLOT && mouseY >= invTop && mouseY < invTop + SLOT) {
				ItemStack stack = this.minecraft.player.getInventory().getItem(visible.get(n));
				if (!stack.isEmpty()) {
					graphics.setTooltipForNextFrame(this.font, stack, mouseX, mouseY);
				}
				return;
			}
		}
	}

	/**
	 * 关闭界面时清掉残留的右键 click。
	 *
	 * <p>界面是用 {@code Tab + Shift + 右键} 打开的，且 {@link #isPauseScreen()} 暂停游戏：
	 * 暂停期间原版不会消费右键的 {@code keyUse.consumeClick()}，于是那一下右手的「点击」状态
	 * 一直挂着。界面一关、游戏恢复，下一帧就被当成「使用物品」→ 飞盘被立刻扔出去。
	 * 这里在离开界面时主动消费掉它，保证关界面这一段不会顺带投掷；之后的正常右键不受影响。
	 */
	@Override
	public void onClose() {
		if (this.minecraft != null) {
			this.minecraft.options.keyUse.consumeClick();
		}
		super.onClose();
	}

	/** 打开药水管理界面时暂停游戏，右键被界面消费，避免误触把飞盘扔出去。 */
	@Override
	public boolean isPauseScreen() {
		return true;
	}
}
