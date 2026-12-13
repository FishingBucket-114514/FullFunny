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
 * 客户端 → 服务端：<b>把「我点名的那只生物」同步过去</b>。
 *
 * <p>为什么需要这个包：点名手势改成「潜行 + 右键」之后，客户端会在
 * {@code InputEvent.InteractionKeyMappingTriggered} 里把这次右键<b>整段吞掉</b>
 * （否则会顺带打开村民界面、给马上鞍、把环绕中的飞盘收回来……）。
 * 交互被吞掉，服务端就再也收不到 {@code PlayerInteractEvent} —— 于是服务端那份
 * 标记必须由客户端显式告知。
 *
 * <p>载荷是<b>标记的最终状态</b>而不是「切换一下」：{@code -1} = 取消标记，
 * 其它 = 点名这一只。两端按同一个结果对齐，不会因为丢包 / 重连出现
 * 「客户端亮着描边、服务端却不打」的错位。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscMarkMessage(int entityId) implements CustomPacketPayload {

	public static final Type<DiscMarkMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_mark"));

	public static final StreamCodec<FriendlyByteBuf, DiscMarkMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeInt(msg.entityId()),
			buf -> new DiscMarkMessage(buf.readInt()));

	@Override
	public Type<DiscMarkMessage> type() {
		return TYPE;
	}

	public static void handle(DiscMarkMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			DiscManualTarget.markManualTargetJustNow(player.getUUID(),
						player.level().getGameTime());
			DiscManualTarget.applyMark(player, message.entityId());
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, DiscMarkMessage::handle);
	}
}
