package full_funny.world.inventory;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import full_funny.entity.WhirlwindLauncherEntity;

/**
 * 「旋风发射器 GUI」的容器。
 *
 * <p>界面拆成三种形态（见 {@link Mode}）：
 * <ul>
 *   <li>{@link Mode#HORIZONTAL}：东/西/南/北，背景 {@code FountGUI.png}；</li>
 *   <li>{@link Mode#DOWN}：朝下，背景 {@code ButtomGUI.png}，槽位与水平完全一致；</li>
 *   <li>{@link Mode#UP_MAP}：朝上，背景 {@code TopGUI1.png}，弹药槽 + 2 个改装槽 + 地图。</li>
 * </ul>
 * （★ 本单：原第四种「朝上 + 自由视角」的 {@code UP_VIEW} 已随自由视角功能整体删除。）
 *
 * <p>槽位顺序固定为：<b>0/1 = 改装物，2 = 弹药</b>，
 * 之后才是玩家背包。这样「改装物」在各套布局里永远是同一对下标，屏幕和快速移动都不需要猜。
 */
public class WhirlwindLauncherMenu extends AbstractContainerMenu {

	/** 界面形态。 */
	public enum Mode {
		HORIZONTAL,
		DOWN,
		UP_MAP;

		public boolean isUp() {
			return this == UP_MAP;
		}

		public static Mode of(Direction facing) {
			if (facing == Direction.UP) {
				return UP_MAP;
			}
			if (facing == Direction.DOWN) {
				return DOWN;
			}
			return HORIZONTAL;
		}
	}

	/** 第一格改装物的 {@code slots} 下标。 */
	public static final int EXTRA_SLOT_START = 0;

	/** 改装物格数。 */
	public static final int EXTRA_COUNT = 2;

	/** 弹药槽的 {@code slots} 下标。 */
	public static final int AMMO_SLOT = EXTRA_SLOT_START + EXTRA_COUNT;

	/** 玩家背包第一格的下标（3×9 的第 0 格 = 原版背包槽位 9）。 */
	public static final int PLAYER_INV_START = AMMO_SLOT + 1;

	public static final int PLAYER_INV_ROWS = 3;
	public static final int PLAYER_INV_COLUMNS = 9;
	public static final int SLOT_STEP = 18;

	/** 水平/朝下 GUI：240 × 166（玩家给的 FountGUI / ButtomGUI）。 */
	public static final int GUI_WIDTH_HORIZONTAL = 240;
	/** 朝上 GUI：226 × 166（★ 本单：玩家重画的新贴图，右侧按钮列已删除）。 */
	public static final int GUI_WIDTH_UP = 226;
	public static final int GUI_HEIGHT = 166;

	/** 弹药槽容器（实体上的那个；客户端找不到实体时是本地占位）。 */
	private final Container ammo;

	/** 本菜单对应的发射器实体（客户端找不到时可能是 null）。 */
	@Nullable
	private final WhirlwindLauncherEntity launcher;

	/** 当前界面形态。 */
	private final Mode mode;

	/** 客户端构造：从网络附加数据里读回实体 id / 朝向。 */
	public WhirlwindLauncherMenu(int containerId, Inventory inventory, RegistryFriendlyByteBuf extraData) {
		this(containerId, inventory, resolve(inventory, extraData.readVarInt()),
				readMode(extraData.readByte()));
	}

	/** 服务端构造：实体就在手上。 */
	public WhirlwindLauncherMenu(int containerId, Inventory inventory,
			@Nullable WhirlwindLauncherEntity launcher) {
		this(containerId, inventory, launcher,
				launcher != null ? Mode.of(launcher.getFacing()) : Mode.HORIZONTAL);
	}

	/** 两端最终都走这一个构造。 */
	public WhirlwindLauncherMenu(int containerId, Inventory inventory,
			@Nullable WhirlwindLauncherEntity launcher, Mode mode) {
		super(WhirlwindLauncherMenus.menuType(), containerId);
		this.launcher = launcher;
		this.mode = mode;
		this.ammo = launcher != null ? launcher.getAmmoContainer() : new SimpleContainer(WhirlwindLauncherEntity.CONTAINER_SIZE);

		boolean up = mode.isUp();
		// ★ 本单重新校准：玩家重画的 226×166 朝上贴图整体左移了 2px
		//   （槽位内芯实测 (5,30)/(5,53)/(51,32)/(33,84)/(33,142)，水平 240 贴图不变）。
		int extraX = up ? 5 : 12;
		int extraY0 = up ? 30 : 30;
		int extraY1 = up ? 53 : 53;
		// ① 改装物：0/1 号槽，左右两套 GUI 里都位于左侧边栏。
		this.addSlot(new Slot(this.ammo, WhirlwindLauncherEntity.EXTRA_INDEX_START,
				extraX, extraY0));
		this.addSlot(new Slot(this.ammo, WhirlwindLauncherEntity.EXTRA_INDEX_START + 1,
				extraX, extraY1));

		// ② 弹药槽。
		int ammoX = up ? 51 : 112;
		int ammoY = up ? 32 : 36;
		this.addSlot(new AmmoSlot(this.ammo, WhirlwindLauncherEntity.AMMO_INDEX, ammoX, ammoY));

		// ③ 玩家背包 3×9 + 快捷栏。
		int invX = up ? 33 : 40;
		int invY = 84;
		int hotbarY = 142;
		for (int row = 0; row < PLAYER_INV_ROWS; row++) {
			for (int column = 0; column < PLAYER_INV_COLUMNS; column++) {
				this.addSlot(new Slot(inventory, column + row * PLAYER_INV_COLUMNS + 9,
						invX + column * SLOT_STEP, invY + row * SLOT_STEP));
			}
		}
		for (int column = 0; column < PLAYER_INV_COLUMNS; column++) {
			this.addSlot(new Slot(inventory, column, invX + column * SLOT_STEP, hotbarY));
		}
	}

	private static Mode readMode(byte facingOrdinal) {
		return Mode.of(Direction.from3DDataValue(facingOrdinal));
	}

	private static WhirlwindLauncherEntity resolve(Inventory inventory, int entityId) {
		return inventory.player.level().getEntity(entityId) instanceof WhirlwindLauncherEntity launcher ? launcher : null;
	}

	/** 本菜单的界面形态。 */
	public Mode getMode() {
		return this.mode;
	}

	/** 兼容旧调用：是不是朝下。 */
	public boolean isDownFacing() {
		return this.mode == Mode.DOWN;
	}

	/** 是不是朝上（地图选位）。 */
	public boolean isUpFacing() {
		return this.mode.isUp();
	}

	/** 是不是朝上地图形态。 */
	public boolean isMapMode() {
		return this.mode == Mode.UP_MAP;
	}

	/** 本形态的贴图宽度。 */
	public int getGuiWidth() {
		return this.mode.isUp() ? GUI_WIDTH_UP : GUI_WIDTH_HORIZONTAL;
	}

	/** 本形态的贴图高度。 */
	public int getGuiHeight() {
		return GUI_HEIGHT;
	}

	/** 本菜单对应的发射器实体（客户端没解析到时为 {@code null}）。 */
	@Nullable
	public WhirlwindLauncherEntity getLauncher() {
		return this.launcher;
	}

	/** 弹药槽的容器。 */
	public Container getAmmoContainer() {
		return this.ammo;
	}

	/** 这个 {@code slots} 下标是不是改装槽。 */
	public static boolean isExtraSlot(int index) {
		return index >= EXTRA_SLOT_START && index < EXTRA_SLOT_START + EXTRA_COUNT;
	}

	/** 这个 {@code slots} 下标是不是弹药槽。 */
	public boolean isAmmoSlot(int index) {
		return index == AMMO_SLOT;
	}

	@Override
	public boolean stillValid(Player player) {
		if (this.launcher == null) {
			return true;
		}
		return this.launcher.isAlive() && player.distanceToSqr(this.launcher) <= 64.0D;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int index) {
		ItemStack result = ItemStack.EMPTY;
		if (index < 0 || index >= this.slots.size()) {
			return result;
		}
		Slot slot = this.slots.get(index);
		if (slot == null || !slot.hasItem()) {
			return result;
		}
		ItemStack stack = slot.getItem();
		result = stack.copy();
		if (isExtraSlot(index) || index == AMMO_SLOT) {
			// 发射器上的槽 ⇒ 整组搬回玩家背包。
			if (!this.moveItemStackTo(stack, PLAYER_INV_START, this.slots.size(), true)) {
				return ItemStack.EMPTY;
			}
		} else {
			// 玩家背包 ⇒ 先试弹药槽，再试两个改装槽。
			if (!this.moveItemStackTo(stack, AMMO_SLOT, AMMO_SLOT + 1, false)
					&& !this.moveItemStackTo(stack, EXTRA_SLOT_START, EXTRA_SLOT_START + EXTRA_COUNT, false)) {
				return ItemStack.EMPTY;
			}
		}
		if (stack.isEmpty()) {
			slot.setByPlayer(ItemStack.EMPTY);
		} else {
			slot.setChanged();
		}
		return result;
	}

	/**
	 * 弹药槽：如果发射器里已经「装」了一个被地图捕获的玩家 / 生物，就不能再放物品。
	 *
	 * <p>捕获生物作为弹药这件事不占用真正的 {@link ItemStack}（实体 NBT 存在发射器上），
	 * 所以这里用 {@code mayPlace} 把两种弹药形式隔开，避免「生物 + 物品」同时存在。
	 */
	private final class AmmoSlot extends Slot {
		AmmoSlot(Container container, int index, int x, int y) {
			super(container, index, x, y);
		}

		@Override
		public boolean mayPlace(ItemStack stack) {
			return WhirlwindLauncherMenu.this.launcher == null
					|| (!WhirlwindLauncherMenu.this.launcher.hasCapturedEntity()
							&& !WhirlwindLauncherMenu.this.launcher.hasCapturedPlayer());
		}
	}
}
