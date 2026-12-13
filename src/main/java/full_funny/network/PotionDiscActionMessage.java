package full_funny.network;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.potion.PotionDiscData;
import full_funny.util.PotionDiscManager;

/**
 * 客户端 → 服务端：药水飞盘管理界面的请求 / 删除 / 关闭。
 *
 * <p>{@code invSlots} 是玩家在界面里点选的背包格子下标：删除药水时只把这些格子里的
 * 箭矢 / 玻璃瓶转成药水箭 / 瓶装药水。留空表示没选 ⇒ 退回旧的「自动扫描全部背包」行为。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record PotionDiscActionMessage(Action action, boolean offhand, List<Integer> indices, int doses,
		List<Integer> invSlots) implements CustomPacketPayload {

	public enum Action {
		/** 打开界面（手持药水飞盘按 Tab + Shift + 右键）。 */
		REQUEST,
		/** 删除选中的条目（整条或按剂量）。 */
		DELETE,
		/**
		 * 单独删除某一条里的一个子效果。
		 * <p>复用字段：{@code indices[0]} = 条目下标，{@code doses} = 该条内子效果下标。
		 */
		DELETE_CHILD,
		/**
		 * 把当前飞盘的药水条目转移到另一个飞盘上。
		 * <p>复用字段：{@code doses} = 目标飞盘在背包里的格子下标。
		 */
		TRANSFER
	}

	public static final Type<PotionDiscActionMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "potion_disc_action"));

	public static final StreamCodec<FriendlyByteBuf, PotionDiscActionMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeByte(msg.action().ordinal());
				buf.writeBoolean(msg.offhand());
				buf.writeVarInt(msg.indices().size());
				for (int index : msg.indices()) {
					buf.writeVarInt(index);
				}
				buf.writeVarInt(msg.doses());
				buf.writeVarInt(msg.invSlots().size());
				for (int slot : msg.invSlots()) {
					buf.writeVarInt(slot);
				}
			},
			buf -> {
				Action[] values = Action.values();
				int ordinal = buf.readByte() & 0xFF;
				Action action = ordinal < values.length ? values[ordinal] : Action.REQUEST;
				boolean offhand = buf.readBoolean();
				int count = buf.readVarInt();
				List<Integer> indices = new ArrayList<>(count);
				for (int i = 0; i < count; i++) {
					indices.add(buf.readVarInt());
				}
				int doses = buf.readVarInt();
				int slotCount = buf.readVarInt();
				List<Integer> invSlots = new ArrayList<>(slotCount);
				for (int i = 0; i < slotCount; i++) {
					invSlots.add(buf.readVarInt());
				}
				return new PotionDiscActionMessage(action, offhand, List.copyOf(indices), doses, List.copyOf(invSlots));
			});

	public static PotionDiscActionMessage request(boolean offhand) {
		return new PotionDiscActionMessage(Action.REQUEST, offhand, List.of(), 0, List.of());
	}

	public static PotionDiscActionMessage delete(boolean offhand, List<Integer> indices, int doses) {
		return new PotionDiscActionMessage(Action.DELETE, offhand, List.copyOf(indices), doses, List.of());
	}

	/** 带背包格子选择的删除请求。 */
	public static PotionDiscActionMessage delete(boolean offhand, List<Integer> indices, int doses,
			List<Integer> invSlots) {
		return new PotionDiscActionMessage(Action.DELETE, offhand, List.copyOf(indices), doses, List.copyOf(invSlots));
	}

	/** 单独删除一条里的一个子效果：entryIndex 是条目下标，childIndex 是该条内子效果下标。 */
	public static PotionDiscActionMessage deleteChild(boolean offhand, int entryIndex, int childIndex,
			List<Integer> invSlots) {
		return new PotionDiscActionMessage(Action.DELETE_CHILD, offhand, List.of(entryIndex), childIndex,
				List.copyOf(invSlots));
	}

	/** 把当前飞盘的药水转移到 targetSlot（背包格子）里的另一个飞盘。 */
	public static PotionDiscActionMessage transfer(boolean offhand, int targetSlot) {
		return new PotionDiscActionMessage(Action.TRANSFER, offhand, List.of(), targetSlot, List.of());
	}

	@Override
	public Type<PotionDiscActionMessage> type() {
		return TYPE;
	}

	public static void handle(PotionDiscActionMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			InteractionHand hand = message.offhand() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;

			if (message.action() == Action.DELETE) {
				PotionDiscManager.delete(player, hand, message.indices(), message.doses(), message.invSlots());
			} else if (message.action() == Action.DELETE_CHILD) {
				int entryIndex = message.indices().isEmpty() ? -1 : message.indices().get(0);
				PotionDiscManager.deleteChild(player, hand, entryIndex, message.doses(), message.invSlots());
			} else if (message.action() == Action.TRANSFER) {
				PotionDiscManager.transfer(player, hand, message.doses());
			}

			// 背包里的箭 / 瓶等已被转换或扣除，立即同步整个容器给客户端，
			// 避免管理界面仍显示旧物品 / 旧数量（玻璃瓶看着像没扣）。
			player.getInventory().setChanged();
			player.inventoryMenu.broadcastChanges();

			// 回包：带当前飞盘数据（删完后的），并指示打开 / 刷新界面。
			PotionDiscData data = player.getItemInHand(hand).get(FullFunnyModDataComponents.POTION_DISC.get());
			if (data == null) {
				data = new PotionDiscData(List.of());
			}
			net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
					new PotionDiscDataMessage(data, message.offhand(), message.action() == Action.REQUEST));
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, PotionDiscActionMessage::handle);
	}
}