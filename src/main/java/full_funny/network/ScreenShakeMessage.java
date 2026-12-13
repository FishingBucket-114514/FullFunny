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
import full_funny.client.ScreenShakeClient;

/**
 * 服务端 → 客户端：超新星巨锤重击时让玩家屏幕震动。
 * {@code duration} 的单位是 tick，允许小数（1.33 秒 = 26.6 tick）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record ScreenShakeMessage(float strength, float duration) implements CustomPacketPayload {

	public static final Type<ScreenShakeMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "screen_shake"));

	public static final StreamCodec<FriendlyByteBuf, ScreenShakeMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeFloat(msg.strength());
				buf.writeFloat(msg.duration());
			},
			buf -> new ScreenShakeMessage(buf.readFloat(), buf.readFloat()));

	@Override
	public Type<ScreenShakeMessage> type() {
		return TYPE;
	}

	public static void handle(ScreenShakeMessage message, IPayloadContext context) {
		context.enqueueWork(() -> ScreenShakeClient.trigger(message.strength(), message.duration()));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, ScreenShakeMessage::handle);
	}
}
