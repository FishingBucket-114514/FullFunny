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
 * 服务端 → 客户端：<b>告诉主人「环绕盘此刻锁定的攻击目标」是哪一只</b>。
 *
 * <p>为什么需要同步：描边要跟服务端 {@code OrbitingDiscEntity#findTarget} 的真实结果一致。
 * 目标可能来自「我观看」「正在攻击主人」「主人刚打过它」「右键点名」中的任意一条，
 * 其中「谁在攻击主人 / 主人打过谁」这些字段客户端并不同步 —— 让服务端在选中目标时
 * 直接把实体 id 发过来，描边就永远和飞盘真正要打的那只一致，也省掉客户端重算优先级。
 *
 * <p>{@code entityId < 0} 表示「现在没有目标」（收回 / 目标死亡 / 取消），客户端据此清描边。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record DiscAttackTargetMessage(int entityId) implements CustomPacketPayload {

	public static final Type<DiscAttackTargetMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_attack_target"));

	public static final StreamCodec<FriendlyByteBuf, DiscAttackTargetMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.entityId()),
			buf -> new DiscAttackTargetMessage(buf.readVarInt()));

	@Override
	public Type<DiscAttackTargetMessage> type() {
		return TYPE;
	}

	public static void handle(DiscAttackTargetMessage message, IPayloadContext context) {
		context.enqueueWork(() -> DiscTargetClient.onServerAttackTarget(message.entityId()));
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, DiscAttackTargetMessage::handle);
	}
}
