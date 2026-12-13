package full_funny.network;

import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;

import net.minecraft.resources.Identifier;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.client.Minecraft;

import full_funny.init.FullFunnyModScreens;
import full_funny.init.FullFunnyModMenus;

import full_funny.FullFunnyMod;

@EventBusSubscriber
public record MenuStateUpdateMessage(int elementType, String name, Object elementState) implements CustomPacketPayload {
	public static final Type<MenuStateUpdateMessage> TYPE = new Type<>(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "guistate_update"));
	public static final StreamCodec<RegistryFriendlyByteBuf, MenuStateUpdateMessage> STREAM_CODEC = StreamCodec.of(MenuStateUpdateMessage::write, MenuStateUpdateMessage::read);

	public static void write(FriendlyByteBuf buffer, MenuStateUpdateMessage message) {
		buffer.writeInt(message.elementType);
		buffer.writeUtf(message.name);
		if (message.elementType == 0) {
			buffer.writeUtf((String) message.elementState);
		} else if (message.elementType == 1) {
			buffer.writeBoolean((boolean) message.elementState);
		} else if (message.elementType == 2 && message.elementState instanceof Number n) {
			buffer.writeDouble(n.doubleValue());
		}
	}

	public static MenuStateUpdateMessage read(FriendlyByteBuf buffer) {
		int elementType = buffer.readInt();
		String name = buffer.readUtf();
		Object elementState = null;
		if (elementType == 0) {
			elementState = buffer.readUtf();
		} else if (elementType == 1) {
			elementState = buffer.readBoolean();
		} else if (elementType == 2) {
			elementState = buffer.readDouble();
		}
		return new MenuStateUpdateMessage(elementType, name, elementState);
	}

	@Override
	public Type<MenuStateUpdateMessage> type() {
		return TYPE;
	}

	public static void handleMenuState(final MenuStateUpdateMessage message, final IPayloadContext context) {
		if (message.name.length() > 256 || message.elementState instanceof String string && string.length() > 8192)
			return;
		context.enqueueWork(() -> {
			if (context.player().containerMenu instanceof FullFunnyModMenus.MenuAccessor menu) {
				menu.getMenuState().put(message.elementType + ":" + message.name, message.elementState);
				if (context.flow() == PacketFlow.CLIENTBOUND && Minecraft.getInstance().screen instanceof FullFunnyModScreens.ScreenAccessor accessor) {
					accessor.updateMenuState(message.elementType, message.name, message.elementState);
				}
			}
		}).exceptionally(e -> {
			context.connection().disconnect(Component.literal(e.getMessage()));
			return null;
		});
	}

	/**
	 * 26.1.2：直接在 mod 总线的 {@link RegisterPayloadHandlersEvent} 里注册，**不再**经过
	 * MCreator 旧版那套「FMLCommonSetupEvent 先往 MESSAGES 表里塞、再由 FullFunnyMod 统一遍历」
	 * 的间接路径 —— 那条路依赖两个事件的先后顺序，1.21.1 恰好能跑，新版的时序会让
	 * clientbound 包缺客户端处理器，启动时抛
	 * {@code IllegalStateException: Some clientbound payloads are missing client-side handlers}。
	 *
	 * <p>本包双向都会用（服务端 {@code sendToPlayer} 同步菜单状态、客户端 {@code sendToServer} 写入），
	 * 所以用 {@code playBidirectional} 把同一个处理器同时挂到两个方向——
	 * 只给一个 handler 的写法在 26.1.2 会得到「clientbound 但没有客户端处理器」的注册结果。
	 */
	@SubscribeEvent
	public static void registerMessage(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playBidirectional(MenuStateUpdateMessage.TYPE, MenuStateUpdateMessage.STREAM_CODEC,
				MenuStateUpdateMessage::handleMenuState, MenuStateUpdateMessage::handleMenuState);
	}
}