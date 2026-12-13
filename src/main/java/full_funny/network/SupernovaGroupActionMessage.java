package full_funny.network;

import java.util.UUID;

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
import full_funny.util.SupernovaWarhammerGroups;

/**
 * 客户端 → 服务端：分组界面的保存 / 删除 / 选择请求。
 *
 * <p>客户端发来的名称 / 颜色一律按不可信输入处理，服务端会重新裁剪长度、
 * 掩掉颜色高位。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SupernovaGroupActionMessage(Action action, UUID groupId, String name, int color)
		implements CustomPacketPayload {

	public enum Action {
		/** 打开界面（手持巨锤按 G 时发，见 {@code SupernovaWarhammerGroupKey}）。 */
		REQUEST,
		/** 新建（groupId 为 0）或更新。 */
		SAVE,
		DELETE,
		SELECT
	}

	public static final Type<SupernovaGroupActionMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_group_action"));

	public static final StreamCodec<FriendlyByteBuf, SupernovaGroupActionMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeByte(msg.action().ordinal());
				buf.writeUUID(msg.groupId());
				buf.writeUtf(msg.name(), 64);
				buf.writeInt(msg.color());
			},
			buf -> {
				Action[] values = Action.values();
				int index = buf.readByte() & 0xFF;
				Action action = index < values.length ? values[index] : Action.REQUEST;
				return new SupernovaGroupActionMessage(action, buf.readUUID(), buf.readUtf(64), buf.readInt());
			});

	public static SupernovaGroupActionMessage request() {
		return new SupernovaGroupActionMessage(Action.REQUEST, new UUID(0L, 0L), "", 0);
	}

	@Override
	public Type<SupernovaGroupActionMessage> type() {
		return TYPE;
	}

	public static void handle(SupernovaGroupActionMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (context.player() instanceof ServerPlayer player) {
				SupernovaWarhammerGroups.handleAction(
						player, message.action(), message.groupId(), message.name(), message.color());
			}
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, SupernovaGroupActionMessage::handle);
	}
}
