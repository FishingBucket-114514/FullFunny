package full_funny.client;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
// 26.1.2：客户端 → 服务端的发包入口挪到了 client.network.ClientPacketDistributor。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import org.jspecify.annotations.Nullable;

import full_funny.FullFunnyMod;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.network.WhirlwindLauncherGuiMessage;

/**
 * <b>玩家弹药驾驶旋风发射器时的客户端输入。</b>
 *
 * <h3>★ 本次重做：不再是「骑乘」</h3>
 * <p>玩家原话：「作为旋风发射器操作时无法打开界面」。旧做法让玩家骑在发射器上，
 * 白拿了原版两条现成能力（每刻同步的 WASD、相机自动挂到载具上），代价是<b>骑乘状态下
 * 打不开发射器自己的界面</b>。现在改成完全脱离乘客关系：
 * <ul>
 *   <li><b>位置</b>：每刻把本地玩家 {@code setPos} 到 {@link WhirlwindLauncherEntity#driverSeat(double)}。
 *       玩家位置本来就是<b>客户端权威</b>（服务端以客户端报的坐标为准），所以这一步不会产生
 *       「被拖拽」的抖动 —— 相机是跟着自己走的；服务端那边只做兜底 {@code setPos}，不发校正包。</li>
 *   <li><b>★ 本单：不能控制移动</b> —— 在 {@link #onMovementInput}（原版填完输入后、
 *       {@code applyInput} / {@code travel} 之前触发）把移动输入整份换成「空输入」：
 *       <b>从源头无效</b>，不会产生移动、也不会触发走路视角摆动
 *       （「跟随方块部分上下浮动」的来源）；玩家位置另由 {@link #pinToSeat} 每刻钉死兜底。</li>
 *   <li><b>★ 本单：不能控制视角</b> —— 在 {@link #onComputeCameraAngles}
 *       （渲染每一帧时触发）把相机角度直接写成<b>面朝发射口面</b>（与该面同一朝向）：
 *       口朝东就看东、口朝上看天。渲染层锁相机，实体朝向不动，画面平稳不抽搐。</li>
 *   <li><b>点击</b>：左键 = 发射自己（★ 只在<b>界面关着</b>时生效，界面里左键留给地图选点 /
 *       槽位）；右键 = <b>打开界面</b>（潜行 + 右键 = 转向）。
 *       同时取消原版这次点击，免得顺手在地上放下手里的方块 / 啃掉食物。</li>
 *   <li><b>背包键</b>：★ 本单 —— 被当成弹药的玩家按 E <b>不再打开物品栏</b>，
 *       而是打开<b>旋风发射器 GUI</b>（见 {@link #onScreenOpening}）。</li>
 * </ul>
 *
 * <p>界面开着的时候玩家照样被钉在机器里（相机不动），关掉界面立刻继续开。
 *
 * <h2>26.1.2 迁移：移动输入从「四个 float/bool 字段」变成一份不可写的 {@code ClientInput}</h2>
 * <p>1.21.1 里 {@code Input}（{@code net.minecraft.client.player.Input}）是
 * {@code forwardImpulse / leftImpulse / jumping / shiftKeyDown} 四个公开字段，事件里直接清零即可。
 * 26.1.2 把它换成了 {@link ClientInput}：真正驱动 {@code LocalPlayer#applyInput} 的是
 * <b>{@code protected Vec2 moveVector}</b>（规范化方向，protected、没有 setter）和
 * {@code keyPresses}（{@link Input} 记录）；事件里已经<b>改不到</b>移动方向了。
 * <p>所以这里改成<b>换输入实例</b>：驾驶期间把 {@code player.input} 换成
 * {@link #NO_MOVE_INPUT}（一个 {@code tick()} 什么都不做、{@code moveVector} 恒为
 * {@code Vec2.ZERO}、{@code keyPresses} 恒为 {@link Input#EMPTY} 的 {@link ClientInput} 子类），
 * 结束驾驶时换回原来那个 {@code KeyboardInput}。语义与 1.21.1 完全一致：
 * 前后 / 左右 / 跳跃 / 潜行 / 疾跑从源头无效，人不走、不跳、不触发走路动画；
 * 右键「打开界面 / 转向」读的是 {@code options.keyShift}（不经过这份输入），不受影响。
 * <p>注意这是 26.1.2 下<b>唯一</b>不做反射、不改别人文件的实现方式：
 * {@code moveVector} 是 protected，本类不在 {@code net.minecraft.client.player} 包里，写不了。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherDriverInput {

	/** 上一刻左键是否按着（把「按住」变成「按下的那一下」）。 */
	private static boolean attackKeyDownLastTick;

	/** 上一刻右键是否按着。 */
	private static boolean useKeyDownLastTick;

	/** 上一次钉人的位置：用来识别「玩家被别的东西挪走了」（发射时的传送 / 服务端校正）。 */
	@Nullable
	private static Vec3 lastPin;

	/** 检测到「被挪走」之后暂停钉人多少刻（误判也能自己恢复）。 */
	private static final int PIN_SUPPRESS_TICKS = 10;

	private static int pinSuppressTicks;

	/**
	 * 驾驶期间替换上去的「空输入」。
	 *
	 * <p>{@code ClientInput} 的默认 {@code tick()} 是空实现、{@code moveVector} 初值就是
	 * {@code Vec2.ZERO}、{@code keyPresses} 初值就是 {@link Input#EMPTY}；这里只把
	 * 「谁也别想往里写」落实：{@code tick()} 保持空、{@code makeJump()} 也压掉
	 * （原版自动跳跃 {@code autoJump} 会调它，那会让 {@code keyPresses.jump()} 变 true）。
	 */
	private static final ClientInput NO_MOVE_INPUT = new ClientInput() {
		@Override
		public void tick() {
			// 不读键盘：keyPresses 恒为 EMPTY、moveVector 恒为 ZERO。
			keyPresses = Input.EMPTY;
		}

		@Override
		public void makeJump() {
			// 自动跳跃也不许在这期间生效。
		}

		@Override
		public Vec2 getMoveVector() {
			return Vec2.ZERO;
		}

		@Override
		public boolean hasForwardImpulse() {
			return false;
		}
	};

	/** 换输入之前的原始输入（原版是 {@code KeyboardInput}），结束驾驶时换回去。 */
	@Nullable
	private static ClientInput savedInput;

	private WhirlwindLauncherDriverInput() {
	}

	/**
	 * 找出「我正在驾驶」的那台发射器（客户端判定：它的 {@code CapturedPlayer} 就是我）。
	 *
	 * <p>不靠 {@code getVehicle()} —— 已经不骑乘了。搜索盒给 8 格：捕获时玩家就在
	 * 5 格内，钉住之后更是重叠，这个范围足够宽也足够便宜（附近通常只有一两台）。
	 * {@code WhirlwindLauncherMountJump} 也用它（驾驶时按空格 = 让机器起跳）。
	 */
	public static WhirlwindLauncherEntity findDrivenLauncher(net.minecraft.world.entity.player.Player player) {
		if (player == null || player.level() == null) {
			return null;
		}
		List<WhirlwindLauncherEntity> found = player.level().getEntitiesOfClass(
				WhirlwindLauncherEntity.class, player.getBoundingBox().inflate(8.0D),
				launcher -> launcher.isPlayerDrivenBy(player));
		return found.isEmpty() ? null : found.get(0);
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.options == null) {
			reset();
			return;
		}
		WhirlwindLauncherEntity driven = findDrivenLauncher(player);
		if (driven == null) {
			restoreInput(player);
			reset();
			return;
		}
		// ★ 每刻钉人：相机从此就挂在机器上（客户端权威，所以看不到「拖回去」的抖动）。
		//   WASD / 空格产生的位移也会被这里的 setPos + 清速度一并抹掉 —— 人走不出去。
		pinToSeat(player, driven);

		boolean attackDown = minecraft.options.keyAttack.isDown();
		boolean useDown = minecraft.options.keyUse.isDown();
		boolean attackPressed = attackDown && !attackKeyDownLastTick;
		boolean usePressed = useDown && !useKeyDownLastTick;
		attackKeyDownLastTick = attackDown;
		useKeyDownLastTick = useDown;

		if (minecraft.screen != null) {
			// 界面开着：点击全交给 GUI 自己处理。
			return;
		}
		if (player.isSpectator()) {
			return;
		}
		if (attackPressed) {
			sendAction(driven, WhirlwindLauncherGuiMessage.Action.DRIVE_FIRE);
		}
		if (usePressed) {
			boolean sneaking = minecraft.options.keyShift.isDown();
			// ★ 本次修复：驾驶时的「取消落点」（潜行 + 右键）只清了服务端，
			//   客户端那份静态锁定还留着 —— 下次打开界面第一刻又把 LOCK_TARGET 发回去，
			//   玩家看到的就是「锁着解不掉」。取消动作发生时这里同步清掉。
			//   ★ 现在锁定按发射器区分：只清 <b>driven 这一台</b>，别的发射器不受影响。
			if (sneaking && driven.hasLandingSelection()) {
				WhirlwindLauncherLandingLock.clear(driven);
			}
			sendAction(driven, sneaking
					? WhirlwindLauncherGuiMessage.Action.DRIVE_ROTATE
					: WhirlwindLauncherGuiMessage.Action.DRIVE_OPEN_GUI);
		}
	}

	/**
	 * <b>★ 本单：把相机锁成「面朝发射口面」。</b>
	 *
	 * <p>玩家原话：「不让玩家控制……视角，且始终面向发射口面（与该面同一朝向）」。
	 * {@code ComputeCameraAngles} 在<b>渲染每一帧</b>时触发，这里直接改写相机角度：
	 * <ul>
	 *   <li>水平面（东/西/南/北）：相机水平看向该方向，pitch = 0；</li>
	 *   <li>朝上：看正上方（pitch = -90）；朝下：看正下方（pitch = +90）。
	 *       垂直朝向不定义水平旋转，yaw 保持玩家当前值不动。</li>
	 * </ul>
	 *
	 * <p>为什么锁相机而不是锁玩家实体：鼠标移动由原版 {@code MouseHandler#turnPlayer}
	 * <b>每帧</b>直接改玩家 yaw，如果我们在客户端 tick（每 50ms）里把 yaw 扳回去，
	 * 画面就「一帧转过去、一帧扳回来」—— 玩家报的「抽搐」。锁相机则实体朝向
	 * 根本不动，渲染出的画面永远朝发射口，平稳且完全锁定。
	 * 发射之后玩家不再是弹药（{@code CapturedPlayer} 清空），本事件不再命中，
	 * 相机自动恢复自由 —— 「发射自己时就是正常发射」不受影响。
	 */
	@SubscribeEvent
	public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		WhirlwindLauncherEntity driven = findDrivenLauncher(player);
		if (driven == null) {
			return;
		}
		Direction face = driven.getFacing();
		if (face.getAxis().isVertical()) {
			event.setPitch(face == Direction.UP ? -90.0F : 90.0F);
		} else {
			event.setYaw(face.toYRot());
			event.setPitch(0.0F);
		}
	}

	/**
	 * <b>★ 本单：作为弹药时移动输入一律无效。</b>
	 *
	 * <p>玩家原话：「不让玩家控制移动」。<b>不能</b>只靠 {@link #pinToSeat} 每刻把人
	 * 拉回驾驶位 —— 那一拉之前原版 {@code travel} 已经按 WASD 移动过一小步，
	 * 行走动画（{@code walkAnimation}）照样在跑，相机的<b>视角摆动（view bobbing）</b>
	 * 会跟着晃 —— 玩家报的「也会跟随方块部分上下浮动」就是它。
	 *
	 * <p>{@code MovementInputUpdateEvent} 在原版 {@code ClientInput#tick} 填完输入之后、
	 * {@code applyInput} / {@code travel} 用这份输入之前触发。26.1.2 的输入改成不可写之后，
	 * 这里做的是「换输入实例」：驾驶期间换成 {@link #NO_MOVE_INPUT}，
	 * 于是前后 / 左右 / 跳跃 / 潜行 / 疾跑全部归零。
	 * 右键「打开界面 / 转向」读的是 {@code options.keyShift}（不经过这份输入），不受影响。
	 */
	@SubscribeEvent
	public static void onMovementInput(MovementInputUpdateEvent event) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		if (player != event.getEntity() || findDrivenLauncher(player) == null) {
			// 不在驾驶：一定要把原始输入换回去（否则玩家会永远走不动）。
			restoreInput(player);
			return;
		}
		disarmInput(player);
	}

	/**
	 * <b>取消驾驶时的原版点击。</b>
	 *
	 * <p>不取消的话，右键会同时走一遍「使用物品」：手里拿着方块就往自己脚下放、
	 * 拿着食物就开始啃。左键同理（会去挖准心指着的方块）。
	 * 我们的两个动作都由 {@link #onClientTick} 的按键边沿自己发，不需要原版那条路。
	 */
	@SubscribeEvent
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isAttack() && !event.isUseItem()) {
			return;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		if (findDrivenLauncher(player) != null) {
			event.setCanceled(true);
			event.setSwingHand(false);
		}
	}

	/**
	 * <b>★ 本单：被当成弹药的玩家按 E 打开的是「旋风发射器 GUI」，不是物品栏。</b>
	 *
	 * <p>玩家原话：「被作为弹药的玩家打开的不再是物品栏，而是旋风发射器的 GUI」。
	 * 做法是拦在「界面即将打开」这一刻：只要新界面是玩家自己的背包
	 * （{@link InventoryScreen}，或菜单恰好是 {@code player.inventoryMenu} 的容器界面），
	 * 就把这次打开<b>取消</b>，改发 {@link WhirlwindLauncherGuiMessage.Action#DRIVE_OPEN_GUI}
	 * 让服务端打开旋风发射器的菜单。
	 *
	 * <p>为什么不在按键层拦截：按键事件不可取消，而且背包界面既可能由客户端本地打开、
	 * 也可能由服务端的「打开容器」包触发 —— 拦在 {@code setScreen} 之前这一处，
	 * 两条路径一次覆盖。
	 */
	@SubscribeEvent
	public static void onScreenOpening(ScreenEvent.Opening event) {
		Screen next = event.getNewScreen();
		if (next == null) {
			return;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		boolean isOwnInventory = next instanceof InventoryScreen
				|| (next instanceof AbstractContainerScreen<?> container && container.getMenu() == player.inventoryMenu);
		if (!isOwnInventory) {
			return;
		}
		WhirlwindLauncherEntity driven = findDrivenLauncher(player);
		if (driven == null) {
			return;
		}
		// 取消这一下：界面不打开，改由服务端开「旋风发射器 GUI」。
		event.setCanceled(true);
		sendAction(driven, WhirlwindLauncherGuiMessage.Action.DRIVE_OPEN_GUI);
	}

	private static void pinToSeat(LocalPlayer player, WhirlwindLauncherEntity launcher) {
		// ★ 发射那一瞬：服务端先把人传送到炮口，再清掉「我是弹药」（两个包同一刻发出，
		//   但被客户端读到可能差一刻）。如果这一刻人已经被挪到 2 格以外，就别再把他拽回壳里 ——
		//   否则会看到「发射出去了又被吸回来」，甚至因为落地判定把这一发直接收尾。
		//   宽限 10 刻：真的出壳了 UUID 下一刻就没了，误判也能自己恢复。
		if (pinSuppressTicks > 0) {
			pinSuppressTicks--;
			return;
		}
		if (lastPin != null && player.position().distanceTo(lastPin) > 2.0D) {
			pinSuppressTicks = PIN_SUPPRESS_TICKS;
			lastPin = player.position();
			return;
		}
		Vec3 seat = launcher.driverSeat(player.getEyeHeight());
		player.setPos(seat.x, seat.y, seat.z);
		player.setDeltaMovement(Vec3.ZERO);
		// 每刻清零：免得掉出世界时攒出一个「从高处摔下来」，出去那一下直接摔死。
		player.resetFallDistance();
		lastPin = player.position();
	}

	/** 驾驶期间：把玩家的输入换成「永远不动」的空输入（原始输入留着，结束时换回去）。 */
	private static void disarmInput(LocalPlayer player) {
		if (player.input != NO_MOVE_INPUT) {
			savedInput = player.input;
			player.input = NO_MOVE_INPUT;
		}
	}

	/** 不再驾驶（或离开世界）：换回玩家自己的 {@code KeyboardInput}。 */
	private static void restoreInput(LocalPlayer player) {
		if (player.input == NO_MOVE_INPUT && savedInput != null) {
			player.input = savedInput;
		}
		savedInput = null;
	}

	private static void sendAction(WhirlwindLauncherEntity launcher, WhirlwindLauncherGuiMessage.Action action) {
		ClientPacketDistributor.sendToServer(
				new WhirlwindLauncherGuiMessage(launcher.getId(), action, -1, BlockPos.ZERO));
	}

	private static void reset() {
		attackKeyDownLastTick = false;
		useKeyDownLastTick = false;
		lastPin = null;
		pinSuppressTicks = 0;
		// 换输入这件事必须在有 player 引用时才能还原，所以这里只丢掉「记得的原始输入」；
		// 真的还原交给 onClientTick / onMovementInput 里带 player 的那两处。
		savedInput = null;
	}
}
