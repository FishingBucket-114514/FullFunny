package full_funny.network;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.client.SupernovaGroupClientData;
import full_funny.client.gui.SupernovaGroupScreen;
import full_funny.util.SupernovaGroup;

/**
 * 服务端 → 客户端：玩家自己的超新星巨锤分组列表 + 当前选中分组。
 *
 * <p>{@code open = true} 表示这次是「手持巨锤按 G 打开界面」；{@code false} 只是
 * 保存 / 删除 / 选择后的列表刷新。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SupernovaGroupsMessage(List<SupernovaGroup> groups, @Nullable UUID active, boolean open)
		implements CustomPacketPayload {

	public static final Type<SupernovaGroupsMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_groups"));

	public static final StreamCodec<FriendlyByteBuf, SupernovaGroupsMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeVarInt(msg.groups().size());
				for (SupernovaGroup group : msg.groups()) {
					buf.writeUUID(group.id());
					buf.writeUtf(group.name(), 64);
					buf.writeInt(group.color());
				}
				buf.writeBoolean(msg.active() != null);
				if (msg.active() != null) {
					buf.writeUUID(msg.active());
				}
				buf.writeBoolean(msg.open());
			},
			buf -> {
				int count = buf.readVarInt();
				List<SupernovaGroup> groups = new ArrayList<>(count);
				for (int i = 0; i < count; i++) {
					groups.add(new SupernovaGroup(buf.readUUID(), buf.readUtf(64), buf.readInt()));
				}
				UUID active = buf.readBoolean() ? buf.readUUID() : null;
				return new SupernovaGroupsMessage(List.copyOf(groups), active, buf.readBoolean());
			});

	@Override
	public Type<SupernovaGroupsMessage> type() {
		return TYPE;
	}

	public static void handle(SupernovaGroupsMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			SupernovaGroupClientData.set(message.groups(), message.active());
			Minecraft mc = Minecraft.getInstance();
			if (message.open()) {
				mc.setScreen(new SupernovaGroupScreen());
			} else if (mc.screen instanceof SupernovaGroupScreen screen) {
				screen.refreshFromData();
			}
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToClient(TYPE, STREAM_CODEC, SupernovaGroupsMessage::handle);
	}
}
