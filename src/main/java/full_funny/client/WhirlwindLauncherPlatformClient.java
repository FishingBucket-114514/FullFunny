package full_funny.client;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import full_funny.FullFunnyMod;
import full_funny.compat.ReplayModCompat;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.entity.WhirlwindLauncherPlatform;

/**
 * 「旋风发射器单向平台」的客户端半边（只在物理客户端加载）。
 *
 * <p>本地玩家的位置是<b>客户端权威</b>的：服务端在 {@code ServerTickEvent.Post} 里把人
 * 放回顶面，但客户端下一帧的移动包会覆盖回去（橡皮筋）。所以客户端也要在
 * {@link ClientTickEvent.Post}（= 本地玩家自己的 tick 跑完之后、渲染之前）做同一件事：
 * 找到脚边 3 格内的发射器，调 {@link WhirlwindLauncherPlatform#clamp}。
 *
 * <p>只处理<b>本地玩家</b>：别的玩家 / 生物由服务端权威同步，客户端替它们 {@code setPos}
 * 会和位置包打架（与 {@code carryStandingEntities} 的约定一致）。
 *
 * <h3>Replay 回放是唯一的例外</h3>
 * 回放里 {@code mc.player} 是 ReplayMod 的摄像机实体，被录制的玩家是一个普通的
 * {@code RemotePlayer}。位置包驱动的远程实体固定走原版 3 步插值，而本模组的发射器是
 * {@code updateInterval(1)} + 1 步插值 ⇒ 画面上「发射器先动、玩家被拽着走」。所以
 * 回放期间改为围绕<b>所有录制玩家</b>找发射器，只调
 * {@link WhirlwindLauncherEntity#carryStandingEntitiesAfterClientTick()}
 * （它内部按同步的触发者 id 把那名玩家粘回顶面），不跑实时玩家专用的平台钳制。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherPlatformClient {

	/** 搜索发射器的范围（格）。拖载时玩家水平速度 1.25 格/刻，必须留足余量。 */
	private static final double SEARCH_RANGE = 32.0D;

	private WhirlwindLauncherPlatformClient() {
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		if (ReplayModCompat.isPlaybackActive()) {
			onReplayTick();
			return;
		}
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null || player.isSpectator()) {
			return;
		}
		// ★ 本次修复：玩家自己是「某台发射器的弹药」时，整段跳过。
		//   这时他的位置由 {@link WhirlwindLauncherDriverInput#pinToSeat} 独占（钉在驾驶位里），
		//   平台再插手就会被顶到机器顶面上（相机偏高 2 格、看不到炮口）。
		//   判据放在循环外：即使附近还有别的发射器，也不该把人往它们的顶面上吸。
		if (WhirlwindLauncherDriverInput.findDrivenLauncher(player) != null) {
			return;
		}
		// ★ 搜索范围不能只有 3 格：拖载时玩家水平速度 1.25 格/刻，
		//   发射器只要晚一帧就会被甩出 3 格，然后客户端再也找不到它、不再跟随。
		//   用 32 格把正在拖载的发射器始终找回来。
		AABB search = player.getBoundingBox().inflate(SEARCH_RANGE);
		for (WhirlwindLauncherEntity launcher : player.level()
				.getEntitiesOfClass(WhirlwindLauncherEntity.class, search)) {
			// ★ 先在「所有实体 tick 之后」把本地玩家搬到顶面：
			//   如果放在发射器自己的 tick 里，发射器先 tick 时玩家的 yo 会被随后的
			//   setOldPosAndRot 覆盖，渲染插值丢失 ⇒ 摄像机每刻整块跳一格（抽搐）。
			launcher.carryStandingEntitiesAfterClientTick();
			// 再跑单向平台钳制（站立 / 下落接住）。
			WhirlwindLauncherPlatform.clamp(launcher, player);
		}
	}

	/**
	 * 回放专用的一刻：围绕每个被录制的玩家找发射器（摄像机可能离他们很远），
	 * 去重后只跑「把录制触发者粘回顶面」这一件事。
	 */
	private static void onReplayTick() {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer camera = minecraft.player;
		if (camera == null || camera.level() == null) {
			return;
		}
		Set<WhirlwindLauncherEntity> launchers = new HashSet<>();
		for (Player recorded : camera.level().players()) {
			// 回放里的 LocalPlayer 是摄像机本身，不是被录制的角色。
			if (recorded.isLocalPlayer() || recorded.isRemoved() || recorded.isSpectator()) {
				continue;
			}
			AABB search = recorded.getBoundingBox().inflate(SEARCH_RANGE);
			launchers.addAll(camera.level().getEntitiesOfClass(WhirlwindLauncherEntity.class, search));
		}
		for (WhirlwindLauncherEntity launcher : launchers) {
			launcher.carryStandingEntitiesAfterClientTick();
		}
	}
}
