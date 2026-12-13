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
import full_funny.client.DiscTargetClient;

/**
 * 服务端 → 客户端：<b>「你刚点名的那只我（不）认」—— 点名结果的权威回执</b>。
 *
 * <p>为什么需要它：点名 / 取消索敌的手势完全在客户端判定，客户端只能<b>乐观地</b>记下
 * 「我点了这一只」。但服务端有一批客户端算不出来的否决条件（目标泡在水里而身上没有
 * 环绕三叉戟、目标不在环绕体的索敌半径内、目标刚好死掉……），一旦服务端否决而客户端
 * 仍以为自己点中了，玩家再潜行右键同一只就会走进「取消」分支 —— 看起来就是
 * <b>「取消索敌后再也锁不上它」</b>。
 *
 * <p>所以 {@code DiscManualTarget#applyMark} 处理完（无论接受还是拒绝）都把<b>最终状态</b>
 * 回执过来：{@code entityId < 0} = 当前没有点名目标，其它 = 就是这个 id。
 * 客户端收到后直接覆盖本地记录，两端从此不会各说各话。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscMarkAckMessage(int entityId) implements CustomPacketPayload {

	public static final Type<DiscMarkAckMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_mark_ack"));

	public static final StreamCodec<FriendlyByteBuf, DiscMarkAckMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeInt(msg.entityId()),
			buf -> new DiscMarkAckMessage(buf.readInt()));

	@Override
	public Type<DiscMarkAckMessage> type() {
		return TYPE;
	}

	public static void handle(DiscMarkAckMessage message, IPayloadContext context) {
		context.enqueueWork(() -> DiscTargetClient.onServerMarkAck(message.entityId()));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, DiscMarkAckMessage::handle);
	}
}
