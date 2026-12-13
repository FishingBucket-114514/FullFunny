package full_funny.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.client.SupernovaWarhammerClientGlow;

/**
 * 服务端 → 客户端：告诉某个玩家「这只生物是不是你标组的」，以及它所属分组的轮廓颜色。
 *
 * <p>{@code color} 是 RGB（{@code 0xRRGGBB}）；未标组时无意义，写 0。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SupernovaMarkMessage(int entityId, boolean marked, int color,
		String groupName, String ownerName) implements CustomPacketPayload {

	public static final Type<SupernovaMarkMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_mark"));

	public static final StreamCodec<FriendlyByteBuf, SupernovaMarkMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeVarInt(msg.entityId());
				buf.writeBoolean(msg.marked());
				buf.writeInt(msg.color());
				buf.writeUtf(msg.groupName(), 64);
				buf.writeUtf(msg.ownerName(), 64);
			},
			buf -> new SupernovaMarkMessage(buf.readVarInt(), buf.readBoolean(), buf.readInt(),
					buf.readUtf(64), buf.readUtf(64)));

	@Override
	public Type<SupernovaMarkMessage> type() {
		return TYPE;
	}

	public static void handle(SupernovaMarkMessage message, IPayloadContext context) {
		context.enqueueWork(() ->
				SupernovaWarhammerClientGlow.setMarked(message.entityId(), message.marked(),
						message.color(), message.groupName(), message.ownerName()));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, SupernovaMarkMessage::handle);
	}
}
