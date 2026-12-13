package full_funny.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.client.SculkBlindnessClient;

/**
 * 服务端 → 客户端：<b>被幽匿飞盘的失明命中</b>。
 *
 * <p>原版 {@code BLINDNESS} 只会把视野压成 5 格并逐渐加黑，玩家要求的是
 * 「画面变黑白 + 能见半径只有 0.75 格」。这是<b>纯客户端渲染</b>的事，所以这里只把
 * 持续时间发过去，客户端自己按游戏刻维护窗口。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SculkBlindMessage(int ticks) implements CustomPacketPayload {

	public static final Type<SculkBlindMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "sculk_blind"));

	public static final StreamCodec<FriendlyByteBuf, SculkBlindMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.ticks()),
			buf -> new SculkBlindMessage(buf.readVarInt()));

	@Override
	public Type<SculkBlindMessage> type() {
		return TYPE;
	}

	public static void handle(SculkBlindMessage message, IPayloadContext context) {
		context.enqueueWork(() -> SculkBlindnessClient.onBlind(message.ticks()));
	}

	/**
	 * 只发给被命中的那个玩家 —— 别的玩家不该跟着瞎。
	 *
	 * <p>{@code ticks > 0} = 延长窗口；<b>负数 = 回收结算时扣掉本盘借出的时间</b>
	 * （见 {@code ThrowingDiscEntity#reclaimSculkEffects}）。
	 */
	public static void send(ServerPlayer player, int ticks) {
		player.connection.send(new SculkBlindMessage(ticks));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, SculkBlindMessage::handle);
	}
}
