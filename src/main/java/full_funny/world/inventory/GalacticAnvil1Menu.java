package full_funny.world.inventory;

import net.neoforged.neoforge.transfer.item.PlayerInventoryWrapper;
import net.neoforged.neoforge.transfer.item.VanillaContainerWrapper;
import net.neoforged.neoforge.transfer.item.ResourceHandlerSlot;
import net.neoforged.neoforge.transfer.item.ItemStacksResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.ItemUtil;
import net.neoforged.neoforge.transfer.access.ItemAccess;
import net.neoforged.neoforge.transfer.transaction.Transaction;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.IndexModifier;
import net.neoforged.neoforge.capabilities.Capabilities;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.InteractionHand;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.BlockPos;

import java.util.function.Supplier;
import java.util.Map;
import java.util.HashMap;
import java.util.Collections;

import full_funny.init.FullFunnyModMenus;

public class GalacticAnvil1Menu extends AbstractContainerMenu implements FullFunnyModMenus.MenuAccessor {
	public final Map<String, Object> menuState = new HashMap<>() {
		@Override
		public Object put(String key, Object value) {
			if (!this.containsKey(key) && this.size() >= 3)
				return null;
			return super.put(key, value);
		}
	};
	public final Level world;
	public final Player entity;
	public int x, y, z;
	private ContainerLevelAccess access = ContainerLevelAccess.NULL;
	// 26.1.2：IItemHandler / ItemStackHandler / SlotItemHandler 这一套已被 transfer API 取代，
	// 统一用 ResourceHandler<ItemResource>（ItemStackHandler → ItemStacksResourceHandler，槽位 → ResourceHandlerSlot）。
	private ResourceHandler<ItemResource> internal;
	private final Map<Integer, Slot> customSlots = new HashMap<>();
	private boolean bound = false;
	private Supplier<Boolean> boundItemMatcher = null;
	private Entity boundEntity = null;
	private BlockEntity boundBlockEntity = null;

	public GalacticAnvil1Menu(int id, Inventory inv, FriendlyByteBuf extraData) {
		super(FullFunnyModMenus.GALACTIC_ANVIL.get(), id);
		this.entity = inv.player;
		this.world = inv.player.level();
		this.internal = new ItemStacksResourceHandler(1);
		BlockPos pos = null;
		if (extraData != null) {
			pos = extraData.readBlockPos();
			this.x = pos.getX();
			this.y = pos.getY();
			this.z = pos.getZ();
			access = ContainerLevelAccess.create(world, pos);
			// 这一段原来在 null 判断之外，extraData 为 null 时必然 NPE
			if (extraData.readableBytes() == 1) { // bound to item
				byte hand = extraData.readByte();
				ItemStack itemstack = hand == 0 ? this.entity.getMainHandItem() : this.entity.getOffhandItem();
				this.boundItemMatcher = () -> itemstack == (hand == 0 ? this.entity.getMainHandItem() : this.entity.getOffhandItem());
				// 26.1.2：物品能力不再用「无名上下文」，而是 ItemAccess（代表玩家这只手里的这叠物品）。
				// 语义与 1.21.1 的 itemstack.getCapability(Capabilities.ItemHandler.ITEM) 一致。
				ItemAccess itemAccess = ItemAccess.forPlayerInteraction(this.entity,
						hand == 0 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND);
				ResourceHandler<ItemResource> cap = itemAccess.getCapability(Capabilities.Item.ITEM);
				if (cap != null) {
					this.internal = cap;
					this.bound = true;
				}
			} else if (extraData.readableBytes() > 1) { // bound to entity
				extraData.readByte(); // drop padding
				boundEntity = world.getEntity(extraData.readVarInt());
				if (boundEntity != null) {
					// Capabilities.ItemHandler.ENTITY → Capabilities.Item.ENTITY（上下文是 @Nullable Void，用单参重载）。
					ResourceHandler<ItemResource> cap = boundEntity.getCapability(Capabilities.Item.ENTITY);
					if (cap != null) {
						this.internal = cap;
						this.bound = true;
					}
				}
			} else { // might be bound to block
				boundBlockEntity = this.world.getBlockEntity(pos);
				if (boundBlockEntity instanceof BaseContainerBlockEntity baseContainerBlockEntity) {
					// InvWrapper（把 Container 包成 IItemHandler）→ VanillaContainerWrapper.of
					this.internal = VanillaContainerWrapper.of(baseContainerBlockEntity);
					this.bound = true;
				}
			}
		}
		this.customSlots.put(0, this.addSlot(new ResourceHandlerSlot(internal, slotModifier(internal), 0, 89, 45) {
			private final int slot = 0;
			private int x = GalacticAnvil1Menu.this.x;
			private int y = GalacticAnvil1Menu.this.y;
		}));
		for (int si = 0; si < 3; ++si)
			for (int sj = 0; sj < 9; ++sj)
				this.addSlot(new Slot(inv, sj + (si + 1) * 9, 10 + 8 + sj * 18, 10 + 84 + si * 18));
		for (int si = 0; si < 9; ++si)
			this.addSlot(new Slot(inv, si, 10 + 8 + si * 18, 10 + 142));
	}

	/**
	 * 26.1.2 的 ResourceHandler 没有 setStackInSlot —— 写一格 = 「先 extract 掉旧的，再 insert 新的」，
	 * 两步放在同一个 Transaction 里提交。ResourceHandlerSlot 要的就是这个 {@link IndexModifier}。
	 * （任何绑定形态 —— 自带 ItemStacksResourceHandler / 物品能力 / 实体能力 / 方块容器 —— 都适用。）
	 */
	private static IndexModifier<ItemResource> slotModifier(ResourceHandler<ItemResource> handler) {
		return (index, resource, amount) -> {
			try (Transaction tx = Transaction.open(null)) {
				ItemResource current = handler.getResource(index);
				if (!current.isEmpty()) {
					handler.extract(index, current, handler.getAmountAsInt(index), tx);
				}
				if (!resource.isEmpty() && amount > 0) {
					handler.insert(index, resource, amount, tx);
				}
				tx.commit();
			}
		};
	}

	@Override
	public boolean stillValid(Player player) {
		if (this.bound) {
			if (this.boundItemMatcher != null)
				return this.boundItemMatcher.get();
			else if (this.boundBlockEntity != null)
				return AbstractContainerMenu.stillValid(this.access, player, this.boundBlockEntity.getBlockState().getBlock());
			else if (this.boundEntity != null)
				return this.boundEntity.isAlive();
		}
		return true;
	}

	@Override
	public ItemStack quickMoveStack(Player playerIn, int index) {
		ItemStack itemstack = ItemStack.EMPTY;
		Slot slot = (Slot) this.slots.get(index);
		if (slot != null && slot.hasItem()) {
			ItemStack itemstack1 = slot.getItem();
			itemstack = itemstack1.copy();
			if (index < 1) {
				if (!this.moveItemStackTo(itemstack1, 1, this.slots.size(), true))
					return ItemStack.EMPTY;
				slot.onQuickCraft(itemstack1, itemstack);
			} else if (!this.moveItemStackTo(itemstack1, 0, 1, false)) {
				if (index < 1 + 27) {
					if (!this.moveItemStackTo(itemstack1, 1 + 27, this.slots.size(), true))
						return ItemStack.EMPTY;
				} else {
					if (!this.moveItemStackTo(itemstack1, 1, 1 + 27, false))
						return ItemStack.EMPTY;
				}
				return ItemStack.EMPTY;
			}
			if (itemstack1.isEmpty()) {
				slot.setByPlayer(ItemStack.EMPTY);
			} else {
				slot.setChanged();
			}
			if (itemstack1.getCount() == itemstack.getCount()) {
				return ItemStack.EMPTY;
			}
			slot.onTake(playerIn, itemstack1);
		}
		return itemstack;
	}

	@Override
	protected boolean moveItemStackTo(ItemStack p_38904_, int p_38905_, int p_38906_, boolean p_38907_) {
		boolean flag = false;
		int i = p_38905_;
		if (p_38907_) {
			i = p_38906_ - 1;
		}
		if (p_38904_.isStackable()) {
			while (!p_38904_.isEmpty() && (p_38907_ ? i >= p_38905_ : i < p_38906_)) {
				Slot slot = this.slots.get(i);
				ItemStack itemstack = slot.getItem();
				if (slot.mayPlace(itemstack) && !itemstack.isEmpty() && ItemStack.isSameItemSameComponents(p_38904_, itemstack)) {
					int j = itemstack.getCount() + p_38904_.getCount();
					int k = slot.getMaxStackSize(itemstack);
					if (j <= k) {
						p_38904_.setCount(0);
						itemstack.setCount(j);
						slot.set(itemstack);
						flag = true;
					} else if (itemstack.getCount() < k) {
						p_38904_.shrink(k - itemstack.getCount());
						itemstack.setCount(k);
						slot.set(itemstack);
						flag = true;
					}
				}
				if (p_38907_) {
					i--;
				} else {
					i++;
				}
			}
		}
		if (!p_38904_.isEmpty()) {
			if (p_38907_) {
				i = p_38906_ - 1;
			} else {
				i = p_38905_;
			}
			while (p_38907_ ? i >= p_38905_ : i < p_38906_) {
				Slot slot1 = this.slots.get(i);
				ItemStack itemstack1 = slot1.getItem();
				if (itemstack1.isEmpty() && slot1.mayPlace(p_38904_)) {
					int l = slot1.getMaxStackSize(p_38904_);
					slot1.setByPlayer(p_38904_.split(Math.min(p_38904_.getCount(), l)));
					slot1.setChanged();
					flag = true;
					break;
				}
				if (p_38907_) {
					i--;
				} else {
					i++;
				}
			}
		}
		return flag;
	}

	@Override
	public void removed(Player playerIn) {
		super.removed(playerIn);
		if (!bound && playerIn instanceof ServerPlayer serverPlayer) {
			// 26.1.2：读格 → ItemUtil.getStack；清格 → slotModifier（extract + transaction 提交）。
			// （原来靠 IItemHandlerModifiable#setStackInSlot，现在没有对应方法。）
			if (!serverPlayer.isAlive() || serverPlayer.hasDisconnected()) {
				for (int j = 0; j < internal.size(); ++j) {
					if (j == 0)
						continue;
					playerIn.drop(ItemUtil.getStack(internal, j), false);
					slotModifier(internal).set(j, ItemResource.EMPTY, 0);
				}
			} else {
				// 1.21.1 这里是 playerIn.getInventory().placeItemBackInInventory(stack)，
				// 26.1.2 的等价物是 PlayerInventoryWrapper#placeItemBackInInventory(ItemResource, int, TransactionContext)。
				PlayerInventoryWrapper inventoryWrapper = PlayerInventoryWrapper.of(playerIn.getInventory());
				for (int i = 0; i < internal.size(); ++i) {
					if (i == 0)
						continue;
					ItemResource resource = internal.getResource(i);
					if (!resource.isEmpty()) {
						try (Transaction tx = Transaction.open(null)) {
							inventoryWrapper.placeItemBackInInventory(resource, internal.getAmountAsInt(i), tx);
							tx.commit();
						}
					}
					slotModifier(internal).set(i, ItemResource.EMPTY, 0);
				}
			}
		}
	}

	@Override
	public Map<Integer, Slot> getSlots() {
		return Collections.unmodifiableMap(customSlots);
	}

	@Override
	public Map<String, Object> getMenuState() {
		return menuState;
	}
}
