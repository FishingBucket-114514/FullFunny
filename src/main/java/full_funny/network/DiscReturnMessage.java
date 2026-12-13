package full_funny.network;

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
import full_funny.client.DiscReturnClient;

/**
 * 服务端 → 客户端：<b>飞盘收回</b>。
 *
 * <p>玩家要求收回时"不播放拾取音效，但和拾起掉落物一样有物品形变后恢复的效果"，
 * 并明确<b>取消挥手动作</b>。所以这个包只做一件事：让收到方对放回那一格的物品栈
 * {@code setPopTime(5)}，触发原版 HUD 的拾取形变（见 {@link DiscReturnClient}），
 * 不挥手、不播音效、不自己画。
 *
 * @param handOrdinal 保留字段（兼容旧格式；客户端不再用它挥手）
 * @param slot        放回的背包槽（-1 = 没放回背包）
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscReturnMessage(int handOrdinal, int slot) implements CustomPacketPayload {

	public static final Type<DiscReturnMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_return"));

	public static final StreamCodec<FriendlyByteBuf, DiscReturnMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeVarInt(msg.handOrdinal());
				buf.writeVarInt(msg.slot());
			},
			buf -> new DiscReturnMessage(buf.readVarInt(), buf.readVarInt()));

	@Override
	public Type<DiscReturnMessage> type() {
		return TYPE;
	}

	public static void handle(DiscReturnMessage message, IPayloadContext context) {
		context.enqueueWork(() -> DiscReturnClient.onReturned(message.handOrdinal(), message.slot()));
	}

	public static void send(ServerPlayer player, InteractionHand hand, int slot) {
		player.connection.send(new DiscReturnMessage(hand == InteractionHand.MAIN_HAND ? 0 : 1, slot));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, DiscReturnMessage::handle);
	}
}
