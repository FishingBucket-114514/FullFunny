package full_funny.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.util.SupernovaWarhammerMarks;

/**
 * 客户端 → 服务端：<b>给指定实体切换标组</b>（「标组键位」那条路）。
 *
 * <h2>为什么需要这个包</h2>
 * 标组数据是服务端权威的（存在实体的持久数据里），而键位只有客户端知道按了没有。
 * 潜行右击那条路不用包 —— 原版本来就会把「右键生物」发到服务端，服务端直接调
 * {@code Item#interactLivingEntity}。键位没有对应的原版交互，所以自己发一个。
 *
 * <h2>为什么只发实体 id</h2>
 * 客户端能提供的只有「准星指着谁」，其余（分组、颜色、是否切换成功）一律由服务端算。
 * <b>实体 id 是不可信输入</b>，因此服务端统一走
 * {@link SupernovaWarhammerMarks#toggleFor} 校验：目标必须是活着、同世界的生物，
 * 距离不超过 {@code MAX_KEY_MARK_DISTANCE}，而且玩家手里真的拿着超新星巨锤。
 *
 * <p>回程不需要包：{@code toggleFor} 内部已经用 {@link SupernovaMarkMessage} 给本人同步了
 * 「这只生物现在归不归你」，客户端据此画 / 不画轮廓。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SupernovaMarkTargetMessage(int entityId) implements CustomPacketPayload {

	public static final Type<SupernovaMarkTargetMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_mark_target"));

	public static final StreamCodec<FriendlyByteBuf, SupernovaMarkTargetMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.entityId()),
			buf -> new SupernovaMarkTargetMessage(buf.readVarInt()));

	@Override
	public Type<SupernovaMarkTargetMessage> type() {
		return TYPE;
	}

	public static void handle(SupernovaMarkTargetMessage message, IPayloadContext context) {
		// 网络线程不能碰世界数据，必须回到服务端主线程。
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			Entity target = player.level().getEntity(message.entityId());
			if (target == null) {
				return;
			}
			// 这里<b>不</b>再挥手：客户端已经调过 player.swing()，LocalPlayer 会自己发
			// ServerboundSwingPacket，服务端再 swing 一次会让别人看到挥两下。
			SupernovaWarhammerMarks.toggleFor(player, target);
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, SupernovaMarkTargetMessage::handle);
	}
}
