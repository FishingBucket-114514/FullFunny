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
import full_funny.entity.WhirlwindLauncherEntity;

/**
 * <b>★ 本单第 2 条：客户端 → 服务端「玩家在发射器头顶按了跳跃」。</b>
 *
 * <h3>为什么必须走网络包</h3>
 * 玩家自己的跳跃是<b>客户端权威</b>的：{@code LocalPlayer#aiStep} 调
 * {@code jumpFromGround()}，服务端的 {@code ServerPlayer} <b>不会</b>跟着跳
 * （{@code ServerPlayer#setPlayerInput} 只在 {@code isPassenger()} 时写
 * {@code jumping}，见 1.21.1 源码），所以 {@code LivingJumpEvent} 在服务端
 * 对普通玩家根本不会触发。客户端只能把「按了跳」这件事主动告诉服务端。
 *
 * <p>包里只放实体 id：方向由服务端用 {@code player.getYRot()} / {@code getLookAngle()}
 * 现算（玩家朝向本来就在同步），玩家位置也在服务端，校验所需的全部信息都有。
 * 服务端会重新检查占用者、绑定关系、是否站在头顶、冷却 / 是否已在空中 ——
 * 客户端发来的包一律当作不可信输入。
 *
 * <p>注册方式：直接监听 {@link RegisterPayloadHandlersEvent}（mod 总线），
 * 不复用 MCreator 的 {@code FullFunnyMod.addNetworkMessage} 映射表 ——
 * 那张表由 {@code MenuStateUpdateMessage} 在 {@code FMLCommonSetupEvent} 里填充，
 * 而那个类监听的是 game 事件，{@code @EventBusSubscriber} 会按事件类型自动挂到 <b>game 总线</b>，
 * 时序上并不可靠。这里自己注册，和它互不影响。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record LauncherMountJumpMessage(int launcherId) implements CustomPacketPayload {

	public static final Type<LauncherMountJumpMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "launcher_mount_jump"));

	public static final StreamCodec<FriendlyByteBuf, LauncherMountJumpMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.launcherId()),
			buf -> new LauncherMountJumpMessage(buf.readVarInt()));

	@Override
	public Type<LauncherMountJumpMessage> type() {
		return TYPE;
	}

	/**
	 * 服务端处理：重新校验后让对应发射器起跳。
	 *
	 * <p>{@code enqueueWork} 把逻辑切回主线程（{@code PayloadRegistrar} 默认也会这么做，
	 * 这里显式写出来，免得以后改 registrar 的线程策略时悄悄跑到网络线程上）。
	 */
	public static void handle(LauncherMountJumpMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			if (!(player.level().getEntity(message.launcherId()) instanceof WhirlwindLauncherEntity launcher)) {
				return;
			}
			// 全部校验（绑定 / 站在头顶 / 发射器是否在地面上 / 是否已经在跳）都在
			// startMountJump 里。客户端已经保证「一次按下只发一个包」，所以这里不再限冷却。
			// ★ 本单：玩家作为弹药骑在里面时，这条包表示「驾驶时按跳」。
			if (launcher.isPlayerDrivenBy(player)) {
				launcher.driveJump();
				return;
			}
			launcher.startMountJump(player);
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, LauncherMountJumpMessage::handle);
	}
}
