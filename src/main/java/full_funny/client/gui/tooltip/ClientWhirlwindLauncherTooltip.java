package full_funny.client.gui.tooltip;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;

import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.item.tooltip.WhirlwindLauncherTooltip;

/**
 * 「旋风发射器」物品 tooltip 的自定义内容（客户端绘制）：
 *
 * <pre>
 *   朝向：东                       ← 物品里保存的朝向（东/西/南/北/上/下），始终显示
 *   跟随中……                      ← 只在物品绑定了主人（会跟随）时显示
 *   剩余风量：37%
 *   包含：[物品图标 × 数量]        ← 槽位 1（弹药）
 *   改装物：[物品图标 × 数量]      ← 槽位 2、3（暂时不在 GUI 里显示）
 * </pre>
 *
 * <h3>数据从哪来</h3>
 * 物品的 {@code CUSTOM_DATA → full_funny:launcher}：
 * <ul>
 *   <li>{@code BoundOwner} = 绑定的主人（非空 ⇒ 「跟随中……」）；</li>
 *   <li>{@code GlowColor} = 跟随时的发光轮廓色（默认色 {0xbfcee7} 时「跟随中」用普通文字色）；</li>
 *   <li>{@code WindOpacity} = 剩余风量（没有这个键 = 100）；</li>
 *   <li>{@code Ammo} = 3 格容器的列表（由 {@link WhirlwindLauncherEntity#saveAmmo} 写入，
 *       带槽位下标；读取用 {@link WhirlwindLauncherEntity#loadAmmoInto}，同时兼容旧格式）。</li>
 * </ul>
 *
 * <p><b>★ 第 15 轮：空槽位不显示对应行</b>（玩家：「这些槽位必须有物品的时候才会显示信息」）：
 * 「包含：」只在槽位 1 有物品时出现，「改装物：」只在槽位 2/3 有物品时出现；
 * 「剩余风量」始终显示。空槽位不会留下一条只有标签的空白行。
 *
 * <p><b>★ 本轮：默认只显示一行「按下[Shift]显示更多信息」</b>（玩家要求）：按住 Shift 才展开
 * 上面那整块信息；松开即收回。准星指向发射器时走的是 Jade 那套（始终完整，见
 * {@code JadeWindOpacityPlugin}），与这里互不影响。
 *
 * <p><b>★ 第 18 轮：行距改成 Word 式 + 顶部「跟随中……」</b>：纯文字行高 10、物品行高 16，
 * 不再用统一的 18（那会在文字行之间空出将近一整行）；总高度按实际行累加。
 *
 * <h3>为什么用 {@link ClientTooltipComponent} 而不是 {@code appendHoverText}</h3>
 * 后者只能往 tooltip 里塞纯文字，画不了「物品图标 + 数量」。这里的
 * {@link #extractImage} 用 {@code GuiGraphicsExtractor#item} +
 * {@code itemDecorations} 画图标和数量（与 GUI 里看到的完全一致）。
 *
 * <p>图标一行最多 3 个（1 个弹药 + 2 个改装物），宽度按最宽一行算；
 * 背景由原版 tooltip 按 {@link #getWidth}/{@link #getHeight} 自动画。
 *
 * <h3>26.1.2 迁移要点</h3>
 * <ol>
 *   <li>{@code GuiGraphics} 整个类没了（GUI 改 render state 范式），
 *       {@code renderImage} → {@link #extractImage}（多带
 *       {@code w}/{@code h} 两个「整块 tooltip 尺寸」参数，这里用不到）。</li>
 *   <li>{@code getHeight()} 要带 {@code Font}：{@link #getHeight(Font)}。</li>
 *   <li>{@code drawString} → {@code GuiGraphicsExtractor#text} 、
 *       {@code renderItem} → {@code #item}、{@code renderItemDecorations} → {@code #itemDecorations}
 *       （参数与含义一一对应；{@code #item} 的 3 参重载仍是 seed = 0，与 1.21.1 一致）。</li>
 *   <li>{@code Screen.hasShiftDown()} 没了，改读 {@code Minecraft#hasShiftDown()}
 *       （同一份 GLFW 物理键状态；同一帧内 {@code getHeight}/{@code getWidth}/{@code extractImage}
 *       读到的一致）。</li>
 *   <li>{@code CompoundTag} 的读取改成 {@code Optional}（{@code getCompoundOrEmpty}、
 *       {@code getInt(...).orElse(def)}…），读出来的值 / 默认值与移植前完全相同。</li>
 * </ol>
 */
public final class ClientWhirlwindLauncherTooltip implements ClientTooltipComponent {

	/** 纯文字行的高度：字体 9px + 1px 间隙（Word 式单倍行距，不再空一整行）。 */
	private static final int TEXT_ROW_HEIGHT = 10;

	/** 带物品图标行的高度（原版图标 16×16，不能再压）。 */
	private static final int ITEM_ROW_HEIGHT = 16;

	/** 物品图标边长（原版格子 16×16）。 */
	private static final int ICON_SIZE = 16;

	/** 图标之间的水平间距。 */
	private static final int ICON_GAP = 2;

	private static final int TEXT_COLOR = 0xFFE0E0E0;
	private static final int LABEL_COLOR = 0xFFAAAAAA;

	private static final Component CONTAINED_LABEL =
			Component.translatable("tooltip.full_funny.whirlwind_launcher.contained");
	private static final Component EXTRAS_LABEL =
			Component.translatable("tooltip.full_funny.whirlwind_launcher.extras");
	private static final Component FOLLOWING_LINE =
			Component.translatable("tooltip.full_funny.whirlwind_launcher.following");

	/** 槽位 1（弹药）里的物品（通常 1 个）。 */
	private final List<ItemStack> contained = new ArrayList<>();

	/** 槽位 2、3（改装物）里的物品。 */
	private final List<ItemStack> extras = new ArrayList<>();

	/** 剩余风量（1..100）。 */
	private final int opacity;

	/** 是否绑定主人（会跟随）。 */
	private final boolean following;

	/** 「跟随中……」那一行的颜色：默认发光色时就是普通文字色。 */
	private final int followingColor;

	/** 物品里保存的朝向（东/西/南/北/上/下）；物品没有状态时按 {@link WhirlwindLauncherEntity#DEFAULT_FACING}（= 上）显示。 */
	private final Direction facing;

	/**
	 * <b>★ 本轮新增：未按 Shift 时那一行的提示文案</b>（玩家：「将信息改为『按下[Shift]显示更多信息』，
	 * 按下后改成之前的完整信息」）。
	 */
	private static final Component EXPAND_HINT =
			Component.translatable("tooltip.full_funny.whirlwind_launcher.expand_hint");

	/**
	 * 当前是否展开完整信息。
	 *
	 * <p>直接读 {@code Minecraft#hasShiftDown()}（26.1.2 把 {@code Screen#hasShiftDown()} 删了，
	 * 挪到了 {@link Minecraft} 上，读的还是同一份 GLFW 物理键状态）：
	 * {@code getHeight}/{@code getWidth}/{@code extractImage} 都在同一帧里被调用，
	 * 三次读到的按键状态一致，不会出现「背景按展开算、文字按收起画」的错位。
	 */
	private static boolean expanded() {
		return Minecraft.getInstance().hasShiftDown();
	}

	public ClientWhirlwindLauncherTooltip(WhirlwindLauncherTooltip tooltip) {
		ItemStack stack = tooltip.stack();
		int windOpacity = 100;
		boolean bound = false;
		int followColor = TEXT_COLOR;
		// ★ 这里必须和「放置时真正用的朝向」一致：物品没有状态 ⇒ 放下去就是朝上
		//   （WhirlwindLauncherPlacement 用 WhirlwindLauncherEntity.DEFAULT_FACING 建实体）。
		//   以前写死 Direction.NORTH，于是「默认朝上的发射器」tooltip 却写「朝向：北」。
		Direction facing = WhirlwindLauncherEntity.DEFAULT_FACING;
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data != null && !data.isEmpty()) {
			CompoundTag root = data.copyTag();
			// 26.1.2：CompoundTag#getCompound 返回 Optional，getCompoundOrEmpty 保持
			// 「不是复合标签就是空标签」的语义（与移植前完全一致）。
			CompoundTag state = root.getCompoundOrEmpty(WhirlwindLauncherEntity.ITEM_STATE_KEY);
			if (!state.isEmpty()) {
				// 26.1.2：getInt/getByte/getString 返回 Optional，这里用 orElse / isPresent
				// 还原移植前「有键就读、没键用默认值」的语义。
				windOpacity = state.getInt("WindOpacity").orElse(100);
				Optional<Byte> facingTag = state.getByte("Facing");
				if (facingTag.isPresent()) {
					facing = Direction.from3DDataValue(facingTag.get());
				}
				bound = state.getString("BoundOwner").filter(owner -> !owner.isEmpty()).isPresent();
				if (bound) {
					int glow = state.getInt("GlowColor").orElse(WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR);
					// 默认发光色（DEFAULT_TEAM_COLOR）不染色：和其他几行文本一样。
					if (glow != WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR) {
						followColor = 0xFF000000 | (glow & 0xFFFFFF);
					}
				}
				Level level = Minecraft.getInstance().level;
				HolderLookup.Provider registries = level != null
						? level.registryAccess()
						: RegistryAccess.EMPTY;
				SimpleContainer container = new SimpleContainer(WhirlwindLauncherEntity.CONTAINER_SIZE);
				// 26.1.2：getList(name, type) 两参版没了；getListOrEmpty 直接取列表，
				// 元素不是复合标签时 loadAmmoInto 内部按空标签处理，行为与移植前一致。
				ListTag ammo = state.getListOrEmpty("Ammo");
				WhirlwindLauncherEntity.loadAmmoInto(container, ammo, registries);
				for (int slot = 0; slot < container.getContainerSize(); slot++) {
					ItemStack item = container.getItem(slot);
					if (item.isEmpty()) {
						continue;
					}
					if (slot == WhirlwindLauncherEntity.AMMO_INDEX) {
						this.contained.add(item.copy());
					} else {
						this.extras.add(item.copy());
					}
				}
			}
		}
		this.opacity = windOpacity;
		this.following = bound;
		this.followingColor = followColor;
		this.facing = facing;
	}

	/** 「朝向：东」这一行；方向名走本地化（东/西/南/北/上/下）。 */
	private Component facingLine() {
		return Component.translatable("tooltip.full_funny.whirlwind_launcher.facing",
				Component.translatable(facingKey(this.facing)));
	}

	private static String facingKey(Direction direction) {
		String suffix = switch (direction) {
			case EAST -> "east";
			case WEST -> "west";
			case SOUTH -> "south";
			case NORTH -> "north";
			case UP -> "up";
			case DOWN -> "down";
		};
		return "tooltip.full_funny.whirlwind_launcher.facing." + suffix;
	}

	private Component windLine() {
		return Component.translatable("tooltip.full_funny.whirlwind_launcher.wind_opacity", this.opacity);
	}

	// 26.1.2：ClientTooltipComponent#getHeight 现在要带 Font（原版布局那一趟有字体可用）。
	@Override
	public int getHeight(Font font) {
		// 未按 Shift：只显示一行提示。
		if (!expanded()) {
			return TEXT_ROW_HEIGHT;
		}
		// 纯文字行 10、物品行 16，按实际显示的行累加（Word 式，不再每行 18）。
		// 基准两行 = 「朝向」+「剩余风量」。
		int height = TEXT_ROW_HEIGHT * 2;
		if (this.following) {
			height += TEXT_ROW_HEIGHT;
		}
		if (!this.contained.isEmpty()) {
			height += ITEM_ROW_HEIGHT;
		}
		if (!this.extras.isEmpty()) {
			height += ITEM_ROW_HEIGHT;
		}
		return height;
	}

	@Override
	public int getWidth(Font font) {
		if (!expanded()) {
			return font.width(EXPAND_HINT);
		}
		int width = font.width(this.windLine());
		width = Math.max(width, font.width(this.facingLine()));
		if (this.following) {
			width = Math.max(width, font.width(FOLLOWING_LINE));
		}
		if (!this.contained.isEmpty()) {
			width = Math.max(width, rowWidth(font, CONTAINED_LABEL, this.contained));
		}
		if (!this.extras.isEmpty()) {
			width = Math.max(width, rowWidth(font, EXTRAS_LABEL, this.extras));
		}
		return width;
	}

	// 26.1.2：ClientTooltipComponent#renderImage(Font,int,int,GuiGraphics) →
	// extractImage(Font,int,int,int w,int h,GuiGraphicsExtractor)。w/h 是整块 tooltip 的尺寸，
	// 原版同时供 BundleTooltip 那种「按整宽居中」的组件用；这里的排版全部按自身坐标，
	// 与移植前一样不使用它们。
	@Override
	public void extractImage(Font font, int x, int y, int w, int h, GuiGraphicsExtractor graphics) {
		if (!expanded()) {
			graphics.text(font, EXPAND_HINT, x, y + 1, TEXT_COLOR, true);
			return;
		}
		int rowY = y;
		graphics.text(font, this.facingLine(), x, rowY + 1, TEXT_COLOR, true);
		rowY += TEXT_ROW_HEIGHT;
		if (this.following) {
			graphics.text(font, FOLLOWING_LINE, x, rowY + 1, this.followingColor, true);
			rowY += TEXT_ROW_HEIGHT;
		}
		graphics.text(font, this.windLine(), x, rowY + 1, TEXT_COLOR, true);
		rowY += TEXT_ROW_HEIGHT;
		if (!this.contained.isEmpty()) {
			drawRow(graphics, font, x, rowY, CONTAINED_LABEL, this.contained);
			rowY += ITEM_ROW_HEIGHT;
		}
		if (!this.extras.isEmpty()) {
			drawRow(graphics, font, x, rowY, EXTRAS_LABEL, this.extras);
		}
	}

	private static int rowWidth(Font font, Component label, List<ItemStack> items) {
		int width = font.width(label);
		if (!items.isEmpty()) {
			width += 4 + items.size() * ICON_SIZE + (items.size() - 1) * ICON_GAP;
		}
		return width;
	}

	private static void drawRow(GuiGraphicsExtractor graphics, Font font, int x, int y,
			Component label, List<ItemStack> items) {
		graphics.text(font, label, x, y + 4, LABEL_COLOR, true);
		int iconX = x + font.width(label) + 4;
		for (ItemStack stack : items) {
			// 26.1.2：renderItem(stack,x,y) → item(stack,x,y)（3 参重载仍是 seed = 0）。
			graphics.item(stack, iconX, y);
			// 数量角标（与 GUI 格子右下角的那个完全一样；数量为 1 时不画）
			// 26.1.2：renderItemDecorations(font,stack,x,y) → itemDecorations(font,stack,x,y)。
			graphics.itemDecorations(font, stack, iconX, y);
			iconX += ICON_SIZE + ICON_GAP;
		}
	}
}
