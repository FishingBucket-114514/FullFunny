package full_funny.network;

import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.client.PotionDiscClientData;
import full_funny.client.gui.PotionDiscManagerScreen;
import full_funny.potion.PotionDiscData;

/**
 * 服务端 → 客户端：药水飞盘界面要显示的数据 + 打开 / 刷新界面。
 *
 * <p>{@code open=true} 表示这次是「Tab + Shift + 右键」打开界面；{@code false} 只是删除后的刷新。
 * {@code offhand} 记录玩家当时用哪只手拿着飞盘，删除请求要带回同一只手。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record PotionDiscDataMessage(PotionDiscData data, boolean offhand, boolean open)
		implements CustomPacketPayload {

	public static final Type<PotionDiscDataMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "potion_disc_data"));

	public static final StreamCodec<RegistryFriendlyByteBuf, PotionDiscDataMessage> STREAM_CODEC =
			StreamCodec.composite(
					PotionDiscData.STREAM_CODEC, PotionDiscDataMessage::data,
					net.minecraft.network.codec.ByteBufCodecs.BOOL, PotionDiscDataMessage::offhand,
					net.minecraft.network.codec.ByteBufCodecs.BOOL, PotionDiscDataMessage::open,
					PotionDiscDataMessage::new);

	@Override
	public Type<PotionDiscDataMessage> type() {
		return TYPE;
	}

	public static void handle(PotionDiscDataMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			PotionDiscClientData.set(message.data(), message.offhand());
			Minecraft mc = Minecraft.getInstance();
			if (message.open()) {
				mc.setScreen(new PotionDiscManagerScreen());
			} else if (mc.screen instanceof PotionDiscManagerScreen screen) {
				screen.refreshFromData();
			}
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, PotionDiscDataMessage::handle);
	}
}
