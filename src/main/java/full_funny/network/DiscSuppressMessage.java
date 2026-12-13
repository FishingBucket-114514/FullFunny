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
import full_funny.util.DiscManualTarget;

/**
 * 客户端 → 服务端：<b>潜行右键取消当前攻击目标</b>。
 *
 * <p>用户的规格：目标不管是「我观看」「被攻击」「主动攻击」还是「右键点名」来的，
 * 只要它此刻正被环绕盘锁定并描着外轮廓，潜行右键它就能取消 —— 飞盘不再打它、描边消失。
 * 客户端把右键吞掉后服务端收不到交互事件，所以这里显式把「取消」同步过来。
 *
 * <p>{@code entityId} 是要取消的目标；服务端把它记进该玩家的抑制集合，
 * {@code OrbitingDiscEntity#findTarget} 挑选目标时会跳过被抑制的那只。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscSuppressMessage(int entityId) implements CustomPacketPayload {

	public static final Type<DiscSuppressMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_suppress"));

	public static final StreamCodec<FriendlyByteBuf, DiscSuppressMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.entityId()),
			buf -> new DiscSuppressMessage(buf.readVarInt()));

	@Override
	public Type<DiscSuppressMessage> type() {
		return TYPE;
	}

	public static void handle(DiscSuppressMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (context.player() instanceof ServerPlayer player) {
				DiscManualTarget.applySuppress(player, message.entityId());
			}
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, DiscSuppressMessage::handle);
	}
}
