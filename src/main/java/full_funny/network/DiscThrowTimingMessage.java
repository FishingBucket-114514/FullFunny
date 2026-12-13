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

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;

/**
 * 客户端 → 服务端：<b>把「主手矛 + 副手飞盘时的掷出时机」改成这一种</b>。
 *
 * <p>手势是「主手拿矛、副手拿飞盘时 {@code `} + 右键」，在
 * {@code DiscSeekModeGestureClient} 里判定；切换后客户端先改本地配置
 * （下次提示立刻跟上），再把<b>目标时机</b>发过来。
 *
 * <p>为什么要发包：掷出判定在服务端（{@code SpearOffhandUse}）上做，
 * 专用服务器有自己独立的一份 COMMON 配置；不发包的话手势只会改自己的提示。
 *
 * <p>为什么不发「轮换一次」而是发「改成哪一种」：客户端和服务器可能已经不同步
 * （管理员手改过配置文件 / 别的玩家刚切过），发目标值才能保证两边最终一致。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscThrowTimingMessage(int timingOrdinal) implements CustomPacketPayload {

	public static final Type<DiscThrowTimingMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_throw_timing"));

	public static final StreamCodec<FriendlyByteBuf, DiscThrowTimingMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.timingOrdinal()),
			buf -> new DiscThrowTimingMessage(buf.readVarInt()));

	@Override
	public Type<DiscThrowTimingMessage> type() {
		return TYPE;
	}

	public static void handle(DiscThrowTimingMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer)) {
				return;
			}
			FullFunnyConfig.DiscThrowTiming[] all = FullFunnyConfig.DiscThrowTiming.values();
			int ordinal = message.timingOrdinal();
			if (ordinal < 0 || ordinal >= all.length) {
				return;
			}
			FullFunnyConfig.setDiscThrowTiming(all[ordinal]);
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, DiscThrowTimingMessage::handle);
	}
}
