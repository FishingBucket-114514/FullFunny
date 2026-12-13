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
 * <b>客户端 → 服务端：玩家弹药驾驶旋风发射器时的 WASD。</b>
 *
 * <h3>为什么必须自己传</h3>
 * <p>旧实现让玩家<b>骑</b>在发射器上，白拿原版两条现成能力：客户端每刻发
 * {@code ServerboundPlayerInputPacket}、服务端 {@code ServerPlayer#setPlayerInput}
 * 只有在 {@code isPassenger()} 时才把 {@code xxa/zza} 写进去。
 * 但骑乘状态下打不开发射器自己的界面（玩家要求「作为旋风发射器操作时也要能打开界面」），
 * 所以现在改成「不骑乘 + 每刻把隐身玩家钉在驾驶位」，WASD 就得自己发。
 *
 * <p>包很小（两个 float），客户端每刻发一次 —— 20 包/秒，比原版每刻的位置包还轻。
 * 服务端另有 20 刻的「输入超时」兜底（{@code WhirlwindLauncherEntity#setDriveInput}），
 * 客户端关界面 / 卡住时会自动滑停。
 *
 * <p>校验：客户端一律当不可信输入 —— 必须「我确实是这台机器里的那颗弹药」，
 * 而且人得贴着机器（钉住状态下距离约 0）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record WhirlwindLauncherDriveMessage(int launcherId, float forward, float strafe)
		implements CustomPacketPayload {

	public static final Type<WhirlwindLauncherDriveMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "launcher_drive"));

	public static final StreamCodec<FriendlyByteBuf, WhirlwindLauncherDriveMessage> STREAM_CODEC =
			StreamCodec.of(
					(buf, msg) -> {
						buf.writeVarInt(msg.launcherId());
						buf.writeFloat(msg.forward());
						buf.writeFloat(msg.strafe());
					},
					buf -> new WhirlwindLauncherDriveMessage(
							buf.readVarInt(), buf.readFloat(), buf.readFloat()));

	@Override
	public Type<WhirlwindLauncherDriveMessage> type() {
		return TYPE;
	}

	public static void handle(WhirlwindLauncherDriveMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			if (!(player.level().getEntity(message.launcherId()) instanceof WhirlwindLauncherEntity launcher)) {
				return;
			}
			if (!launcher.isPlayerDrivenBy(player)) {
				return;
			}
			// 人应该就钉在壳体里；给一点余量挡住改包在远处遥控。
			if (player.distanceToSqr(launcher) > 16.0D) {
				return;
			}
			launcher.setDriveInput(message.forward(), message.strafe());
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC,
				WhirlwindLauncherDriveMessage::handle);
	}
}
