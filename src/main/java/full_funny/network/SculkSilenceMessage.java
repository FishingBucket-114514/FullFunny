package full_funny.network;

import java.util.List;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.client.SculkSilenceClient;

/**
 * 服务端 → 客户端：<b>幽匿飞盘命中时的「全场静音 + 一声圆盘命中」</b>。
 *
 * <p>玩家要求：命中生物时「停止所有播放的声音静音，并播放所有玩家都能听到的圆盘命中的声音 0.3，
 * 播放完毕后恢复声音音量」。
 *
 * <p>「所有玩家都能听到」是服务端决定的事（这个包里带命中坐标），
 * 「静音 / 恢复」只能由客户端做（{@code SoundEngine} 在客户端）。所以这里只把
 * <b>「在哪、什么时候」</b>发过去，客户端收到后：
 * <ol>
 *   <li>把本地「静音到第几刻」推到 {@value full_funny.client.SculkSilenceClient#MUTE_TICKS} 刻后；</li>
 *   <li>在这段窗口里只放行那一声圆盘命中音（体积 0.3 格外的玩家也能听见，因为它就是普通世界音效）。</li>
 * </ol>
 *
 * <p>为什么不做成「服务端 stopSound」：{@code stopSound} 只能停<b>指定</b>的声音事件，
 * 停不掉「所有正在播的声音」，而且对音乐 / 环境音无效。拦在客户端的声音引擎前才是真的静音。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SculkSilenceMessage(double x, double y, double z) implements CustomPacketPayload {

	public static final Type<SculkSilenceMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "sculk_silence"));

	public static final StreamCodec<FriendlyByteBuf, SculkSilenceMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeDouble(msg.x());
				buf.writeDouble(msg.y());
				buf.writeDouble(msg.z());
			},
			buf -> new SculkSilenceMessage(buf.readDouble(), buf.readDouble(), buf.readDouble()));

	@Override
	public Type<SculkSilenceMessage> type() {
		return TYPE;
	}

	public static void handle(SculkSilenceMessage message, IPayloadContext context) {
		context.enqueueWork(() -> SculkSilenceClient.onSilence(message.x(), message.y(), message.z()));
	}

	/** 把这个维度里所有玩家都静音一次（命中音由客户端自己放）。 */
	public static void broadcast(ServerLevel level, Vec3 pos) {
		List<ServerPlayer> players = level.getServer().getPlayerList().getPlayers();
		SculkSilenceMessage message = new SculkSilenceMessage(pos.x, pos.y, pos.z);
		for (ServerPlayer player : players) {
			// 只在同一个维度里播：跨维度还静音别人的声音会很突兀
			if (player.level() == level) {
				player.connection.send(message);
			}
		}
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, SculkSilenceMessage::handle);
	}
}
