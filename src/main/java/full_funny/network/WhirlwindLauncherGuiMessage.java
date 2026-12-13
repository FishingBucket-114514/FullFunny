package full_funny.network;

import net.minecraft.core.BlockPos;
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
 * 客户端 → 服务端：旋风发射器 GUI 里的按钮 / 地图点击。
 *
 * <p>按钮本身是纯客户端的（贴图上的铁轨、弓、末影珍珠），但真正改朝向、捕获生物、记录落点
 * 必须在服务端做。这里把五种动作压进一条包；客户端发来的东西一律当作不可信输入，
 * 服务端会重新校验「实体还在不在、玩家离得够不够近、朝上才允许切视角」。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record WhirlwindLauncherGuiMessage(int launcherId, Action action, int entityId, BlockPos pos)
		implements CustomPacketPayload {

	public enum Action {
		/** 铁轨按钮：轮换朝向（东→西→南→北→上→下→东）。 */
		ROTATE,
		/** 地图上点到圆内生物且弹药槽为空：把它收为生物弹药。 */
		CAPTURE_ENTITY,
		/** 地图选定落点。 */
		SELECT_POINT,
		/** ★ 本单：同步「落点锁定」到服务端（entityId = 锁定的生物，-1 = 解除）。
		 *  高抛弹道要在发射之后每刻微调速度追目标，发射器必须记住锁的是谁。 */
		LOCK_TARGET,
		/** ★ 本单：玩家作为弹药（钉在发射位里）时按左键 = 发射自己。
		 *  ★ 本次：这条动作现在<b>主要在发射器 GUI 里</b>触发（GUI 内左键 = 发送自己），
		 *  界面关着时的左键也仍然走它。校验是「我确实是里面的那颗弹药」。 */
		DRIVE_FIRE,
		/** ★ 本单：玩家作为弹药时按右键 = 让发射器转向。
		 *  ★ 本次重做：右键默认改成打开界面，这条只剩「潜行 + 右键」这一个入口。 */
		DRIVE_ROTATE,
		/**
		 * ★ 本次修复：<b>取消落点选择 = 落点清空 + 解除生物锁定</b>。
		 *
		 * <p>以前 GUI 左上角的屏障按钮发的是 {@link #ROTATE}，靠服务端
		 * {@code rotateFacing()} 里那句「有落点就取消」来分支处理；但它只清了服务端，
		 * 客户端那份静态锁定没清、界面重开后又把 {@code LOCK_TARGET} 发回来，
		 * 于是「锁定了生物就取消不掉」。现在取消走这条独立动作，语义明确、不怕和转向混淆。
		 */
		CLEAR_LANDING,
		/**
		 * ★ 本次新增：<b>驾驶时右键 = 打开发射器界面</b>。
		 *
		 * <p>以前玩家当弹药时是「骑」在机器里，界面打不开（右键被做成了转向）；
		 * 现在不再是乘客，界面可以正常打开 —— 关掉界面就继续开，位置不受影响。
		 * 这条动作同样<b>不要求开着界面</b>（此刻界面正是关着的）。
		 */
		DRIVE_OPEN_GUI
	}

	public static final Type<WhirlwindLauncherGuiMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "launcher_gui"));

	public static final StreamCodec<FriendlyByteBuf, WhirlwindLauncherGuiMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> {
				buf.writeVarInt(msg.launcherId());
				buf.writeByte(msg.action().ordinal());
				buf.writeVarInt(msg.entityId());
				buf.writeBlockPos(msg.pos());
			},
			buf -> new WhirlwindLauncherGuiMessage(
					buf.readVarInt(),
					readAction(buf.readByte()),
					buf.readVarInt(),
					buf.readBlockPos()));

	/** 客户端发来的序号一律当不可信输入：越界就当成无害的 {@link Action#SELECT_POINT}。 */
	private static Action readAction(byte ordinal) {
		Action[] values = Action.values();
		int index = ordinal & 0xFF;
		return index < values.length ? values[index] : Action.SELECT_POINT;
	}

	@Override
	public Type<WhirlwindLauncherGuiMessage> type() {
		return TYPE;
	}

	public static void handle(WhirlwindLauncherGuiMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			if (!(player.level().getEntity(message.launcherId()) instanceof WhirlwindLauncherEntity launcher)) {
				return;
			}
			// 与菜单的 stillValid 同一档：8 格内才允许操作。
			if (!launcher.isAlive() || player.distanceToSqr(launcher) > 64.0D) {
				return;
			}
			// ★ 本单：驾驶输入（左键发射自己 / 右键转向）。这两条不要求开着界面 ——
			//   玩家作为弹药时人就在壳里，界面是关着的；判据改成「我确实是这台里的那颗弹药」。
			if (message.action() == Action.DRIVE_FIRE || message.action() == Action.DRIVE_ROTATE
					|| message.action() == Action.DRIVE_OPEN_GUI) {
				if (!launcher.isPlayerDrivenBy(player)) {
					return;
				}
				if (message.action() == Action.DRIVE_ROTATE) {
					launcher.rotateFacing();
				} else if (message.action() == Action.DRIVE_OPEN_GUI) {
					// 驾驶时右键 / 按背包键：打开界面（改弹药 / 落点 / 转向都在里面）。
					launcher.openLauncherGui(player);
				} else {
					// 26.1.2：ServerPlayer#serverLevel() 已删除，ServerPlayer#level() 直接返回 ServerLevel。
					launcher.fireNow(player.level(), player);
				}
				return;
			}
			// 只接受「玩家此刻确实开着这个发射器的界面」发来的操作。
			// 这既能挡住改包在远处盲发，也避免旧界面的残留点击落在一个已经换过的界面上。
			if (!(player.containerMenu instanceof full_funny.world.inventory.WhirlwindLauncherMenu menu)
					|| menu.getLauncher() != launcher) {
				return;
			}
			switch (message.action()) {
				case ROTATE -> {
					launcher.rotateFacing();
					// 新朝向决定新 GUI（水平 / 朝下 / 朝上地图），所以重建菜单。
					launcher.openLauncherGui(player);
				}
				case CAPTURE_ENTITY -> {
					if (launcher.getFacing() == net.minecraft.core.Direction.UP) {
						// ★ 本单：把「点击者」一路传进去 —— 玩家要求「同时可以将自己作为弹药」，
						//   而服务端必须能分辨「点的是自己」还是「想收别人」（后者一律拒绝）。
						launcher.captureEntity(player, message.entityId());
					}
				}
				case SELECT_POINT -> {
					if (launcher.getFacing() == net.minecraft.core.Direction.UP) {
						launcher.setLandingPos(message.pos());
					}
				}
				case LOCK_TARGET -> {
					if (launcher.getFacing() == net.minecraft.core.Direction.UP) {
						launcher.setLandingLockTarget(message.entityId());
					}
				}
				case CLEAR_LANDING -> {
					// 取消是「减法」，任何朝向都允许（转向到一半时也能取消，不会有副作用）。
					launcher.clearLandingSelection();
				}
			}
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, WhirlwindLauncherGuiMessage::handle);
	}
}
