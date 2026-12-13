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
 * 客户端 → 服务端：<b>把「跟随飞盘的索敌方式」改成这一种</b>。
 *
 * <p>手势是「手持忠诚飞盘 / 忠诚三叉戟时 {@code `} + 右键」，在
 * {@code DiscSeekModeGestureClient} 里判定；切换后客户端先把本地配置改成新模式
 * （准星 / 描边这些客户端表现立刻跟上），再把<b>目标模式</b>发过来。
 *
 * <p>为什么要发包：索敌是<b>服务端</b>在 {@code OrbitingDiscEntity#findTarget} 里算的，
 * 单人游戏里两端共用同一份 COMMON 配置，但<b>专用服务器</b>上客户端的配置和服务器完全无关 ——
 * 不发包的话手势只会改自己的界面，飞盘该怎么打还怎么打。
 *
 * <p>为什么不发「轮换一次」而是发「改成哪一种」：客户端和服务器可能已经不同步
 * （管理员手改过配置文件 / 别的玩家刚切过），发目标值才能保证两边最终一致。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscSeekModeMessage(int modeOrdinal) implements CustomPacketPayload {

	public static final Type<DiscSeekModeMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_seek_mode"));

	public static final StreamCodec<FriendlyByteBuf, DiscSeekModeMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.modeOrdinal()),
			buf -> new DiscSeekModeMessage(buf.readVarInt()));

	@Override
	public Type<DiscSeekModeMessage> type() {
		return TYPE;
	}

	public static void handle(DiscSeekModeMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer)) {
				return;
			}
			FullFunnyConfig.DiscSeekMode[] all = FullFunnyConfig.DiscSeekMode.values();
			int ordinal = message.modeOrdinal();
			if (ordinal < 0 || ordinal >= all.length) {
				return;
			}
			FullFunnyConfig.setDiscSeekMode(all[ordinal]);
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, DiscSeekModeMessage::handle);
	}
}
