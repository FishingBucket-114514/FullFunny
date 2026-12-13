package full_funny.client;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.entity.OrbitingDiscEntity;
import full_funny.item.ThrowingDiscItem;
import full_funny.network.DiscMarkMessage;
import full_funny.network.DiscSuppressMessage;
import full_funny.util.DiscOrbit;

/**
 * <b>「我右键」索敌方式在客户端的全部逻辑。</b>
 *
 * <p>玩家给的完整规格：
 * <ol>
 *   <li><b>看向生物</b>：如果这一只<b>可以被标记</b>（在跟随物的索敌范围内），<b>准星变色</b>；</li>
 *   <li>此时<b>潜行 + 右键</b>它：<b>挥动右手</b>、标记它、给它描外轮廓；</li>
 *   <li>潜行右键<b>另一只</b>：描边和目标一起转移（旧的一只立刻恢复原样）；</li>
 *   <li>再次潜行右键<b>手动标记的目标</b>：取消标记；</li>
 *   <li><b>取消之后再潜行右键同一只</b>：<b>恢复索敌</b>（重新点名 + 服务端解除抑制）——
 *       取消必须可逆，否则玩家会撞上「取消索敌后无法再次索敌」；</li>
 *   <li><b>飞盘 / 三叉戟自己锁定的目标</b>（我观看、被攻击、主动攻击得来的描边）：
 *       潜行右键是<b>把它锁定成点名目标</b>，<b>不会</b>再像以前那样一下把索敌取消掉；</li>
 *   <li>这一次右键的<b>其它效果全部取消</b>（不打开村民界面、不喂食、不收回 / 不投掷飞盘）。</li>
 * </ol>
 *
 * <p>★ 以上只适用于<b>「我右键 / 对我索敌」</b>模式。<b>「我观看」</b>模式只认准星：
 * 视线一移开就已经丢失目标，所以既不接管潜行右键（不做点名 / 取消），
 * 也不做「主动攻击 / 被攻击」索敌（见 {@code OrbitingDiscEntity#findTarget}）。
 *
 * <p>实现上分成两个事件，各管一件事：
 * <ul>
 *   <li>{@link InputEvent.MouseButton.Pre}：物理按下右键的那<b>一下</b>（只会来一次）——
 *       判定手势、切换标记、{@code player.swing(MAIN_HAND)} 挥手。
 *       不放在 tick 里判上升沿：键位状态在 tick 之间才更新，容易出现「按了没反应」；</li>
 *   <li>{@link InputEvent.InteractionKeyMappingTriggered}：{@code Minecraft#startUseItem} 最前端
 *       （实体交互与 {@code useItem} 之前）—— 把这次右键<b>取消</b>掉，原版直接 return，
 *       同时 {@code setSwingHand(false)}（手已经由上面那个事件挥过了，别挥两次）。</li>
 * </ul>
 *
 * <p><b>「在跟随物的范围内」</b>：客户端每刻缓存附近的环绕盘，按
 * {@link DiscOrbit#seekRadius} 取其中最大的一圈（与服务端 {@code DiscOrbit#maxSeekRadius} 同一口径），
 * 目标超出这个半径就不算可标记 —— 准星不会亮，潜行右键也不会吞掉原版交互。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class DiscTargetClient {

	/** 准星 sprite 的路径前缀（原版 {@code Gui.CROSSHAIR_SPRITE} = {@code hud/crosshair}）。 */
	private static final String CROSSHAIR_PATH_PREFIX = "hud/crosshair";

	/** 被点名的实体 id；{@code -1} = 没有。 */
	private static int markedId = -1;

	/**
	 * 服务端同步过来的「飞盘此刻真正锁定的攻击目标」id；{@code -1} = 没有。
	 *
	 * <p>它可能来自四种情况中的任意一种：我观看、被攻击、主动攻击、右键点名。
	 * 描外轮廓以它为准（和飞盘真正要打的那只一致）。
	 *
	 * <p>★ 潜行右键它的含义按模式和「有没有手动点过名」区分：
	 * <ul>
	 *   <li><b>我观看</b>模式：不接管右键（移开视线即取消，不需要手势）；</li>
	 *   <li><b>我右键</b>模式：还没手动点名的自动目标 ⇒ <b>锁定它</b>；
	 *       已经手动点名 ⇒ <b>取消</b>；</li>
	 *   <li><b>对我索敌</b>模式：右键当前锁定目标 ⇒ <b>取消</b>（没有点名概念）。</li>
	 * </ul>
	 * 旧写法只要「指着描边目标」就一律取消，玩家反馈「盘刚锁住怪，右键标记一下反而把索敌取消了」。
	 */
	private static int attackTargetId = -1;

	/**
	 * 附近的环绕飞盘 / 三叉戟（每刻刷新一次）。
	 *
	 * <p>用来算「跟随物的索敌范围」（还要求 {@link #canMark} 每帧调用）。
	 * 不在渲染线程里扫实体：准星每帧都要问，扫一次实体列表太重。
	 */
	private static List<OrbitingDiscEntity> nearbyDiscs = List.of();

	/**
	 * 这个 tick 里<b>视线正对着的、可标记的生物</b> id；{@code -1} = 没有。
	 *
	 * <p>为什么不用原版的 {@code mc.hitResult}：那是<b>原版交互距离</b>（约 3 格）的拾取结果，
	 * 而飞盘 / 三叉戟的索敌范围是 7.5~40 格。玩家「看着 20 格外的僵尸」时 {@code hitResult}
	 * 是 {@code MISS}，准星永远不会亮、也标不上 —— 这正是玩家说的「看向生物却没反应」。
	 * 所以这里自己投一条<b>长度 = 跟随物索敌半径</b>的射线，再对生物 AABB 做裁剪。
	 *
	 * <p>每 tick 算一次（20Hz），准星每帧读缓存；鼠标点击时再实时算一次。
	 */
	private static int lookedAtId = -1;

	/**
	 * 刚被潜行右键<b>取消</b>的目标 id（{@code -1} = 没有）。
	 *
	 * <p>存在的意义 = <b>让取消可逆</b>（玩家反馈「取消索敌后无法再次索敌」）：
	 * 取消之后 {@link #markedId} 与 {@link #attackTargetId} 都变成 -1，若不再记一份，
	 * 再潜行右键同一只就没有任何入口能把它捡回来（「对我索敌」模式尤其如此）。
	 * 现在只要准星还是它，这次右键就是<b>恢复索敌</b>：重新点名 + 服务端解除抑制，
	 * 飞盘立刻回来打它。
	 */
	private static int suppressedId = -1;

	private DiscTargetClient() {
	}

	/** 每刻刷新附近的环绕体 + 视线正对着的可标记生物。 */
	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			nearbyDiscs = List.of();
			lookedAtId = -1;
			return;
		}
		nearbyDiscs = mc.level.getEntitiesOfClass(OrbitingDiscEntity.class,
				player.getBoundingBox().inflate(32.0D));
		LivingEntity looked = pickLookedAt(player);
		lookedAtId = looked == null ? -1 : looked.getId();
		// ★ 标记<b>不再 10 秒自动过期</b>（玩家要求）：改成「目标走出跟随物的索敌范围 ⇒
		//   描边消失、飞盘也丢掉这个目标」。每刻检查一次，超范围就清掉本地标记并同步服务端。
		expireMarkIfOutOfRange(player, mc.level);
		// 取消后记下的那一只：死了 / 跑出范围 ⇒ 忘掉（服务端 pruneSuppressed 同一条规则）。
		expireSuppressedIfOutOfRange(player, mc.level);
		// 服务端同步的攻击目标：死了 / 换世界 / 盘全收回就清掉本地描边缓存。
		if (attackTargetId >= 0) {
			Entity entity = mc.level.getEntity(attackTargetId);
			if (nearbyDiscs.isEmpty() || entity == null || !entity.isAlive() || entity.isRemoved()) {
				attackTargetId = -1;
			}
		}
	}

	/** 服务端告诉我们飞盘锁定了谁（{@code entityId < 0} = 没有目标）。 */
	public static void onServerAttackTarget(int entityId) {
		attackTargetId = entityId;
	}

	/**
	 * 服务端回执：<b>它到底认没认这次点名</b>（{@code -1} = 没有点名目标）。
	 *
	 * <p>客户端的手势只能乐观地记一笔，服务端却有一批算不出来的否决条件
	 * （目标泡水而身上没有环绕三叉戟、超出索敌半径、刚好死掉……）。没有这条回执时，
	 * 「客户端以为点中了、服务端其实拒了」会让下一次右键走进取消分支 ——
	 * 玩家看到的就是<b>「取消索敌后再也锁不上它」</b>。这里直接以服务端为准覆盖。
	 */
	public static void onServerMarkAck(int entityId) {
		markedId = entityId;
	}

	/**
	 * 当前要描外轮廓的攻击目标（服务端同步的那只）。
	 *
	 * <p>「我观看 / 被攻击 / 主动攻击 / 右键点名」四种来源都由服务端在锁定时同步过来，
	 * 这里只做本地有效性校验；只有一只，换目标时旧的描边下一 tick 自动消失。
	 */
	public static @Nullable Entity attackTarget() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || attackTargetId < 0) {
			return null;
		}
		Entity entity = level.getEntity(attackTargetId);
		if (entity == null || !entity.isAlive() || entity.isRemoved()) {
			attackTargetId = -1;
			return null;
		}
		return entity;
	}

	/**
	 * 目标走出跟随物的索敌范围（或者死了 / 不存在了）⇒ 标记作废。
	 *
	 * <p>服务端 {@code DiscManualTarget#resolve} 用的是同一条规则（超范围直接清掉标记），
	 * 两边一致 ⇒ 描边消失的同时飞盘也会立刻回去重新索敌。
	 */
	private static void expireMarkIfOutOfRange(Player player, ClientLevel level) {
		if (markedId < 0) {
			return;
		}
		Entity entity = level.getEntity(markedId);
		if (entity == null || !entity.isAlive() || entity.isRemoved()) {
			clearMark();
			return;
		}
		double radius = maxSeekRadius(player);
		if (radius <= 0.0D || entity.distanceToSqr(player) > radius * radius) {
			clearMark();
		}
	}

	/** 清掉本地标记，并告诉服务端「取消点名」。 */
	private static void clearMark() {
		if (markedId < 0) {
			return;
		}
		markedId = -1;
		ClientPacketDistributor.sendToServer(new DiscMarkMessage(-1));
	}

	/**
	 * 被取消（抑制）的那只走出索敌范围 / 死亡 ⇒ 本地也忘掉它。
	 *
	 * <p>与服务端同一条规则：它死了或跑远了，服务端的抑制条目会被
	 * {@code DiscManualTarget#pruneSuppressed} 清掉，这里同步清掉，
	 * 免得下次对着「另一只恰好同 id 的生物」误判成「恢复索敌」。
	 */
	private static void expireSuppressedIfOutOfRange(Player player, ClientLevel level) {
		if (suppressedId < 0) {
			return;
		}
		Entity entity = level.getEntity(suppressedId);
		if (entity == null || !entity.isAlive() || entity.isRemoved()) {
			suppressedId = -1;
			return;
		}
		double radius = maxSeekRadius(player);
		if (radius <= 0.0D || entity.distanceToSqr(player) > radius * radius) {
			suppressedId = -1;
		}
	}

	/**
	 * <b>潜行右键生物的那一下：切换标记 + 挥动右手。</b>
	 *
	 * <p>用物理按键事件而不是「使用键的 tick 上升沿」：后者依赖 {@code ClientTickEvent.Pre}
	 * 与 {@code handleKeybinds} 的先后、以及 {@code keyUse.isDown()} 的刷新时机，
	 * 实测会出现「按下去有动画、但标记没切」的情况（玩家反馈「现在又无法右键了」）。
	 * 鼠标按下回调是<b>一次物理动作只来一次</b>，最可靠。
	 */
	@SubscribeEvent
	public static void onMouseButton(InputEvent.MouseButton.Pre event) {
		if (event.getAction() != GLFW.GLFW_PRESS || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.screen != null) {
			return;
		}
		// ★ Shift+Ctrl 是跟随形态手势；Tab+Shift+右键是药水配置界面（见 PotionDiscManagerKey），
		//   两者都不能让「潜行右键点名」抢走。
		if (OrbitGestureClient.ctrlDown() || PotionDiscManagerKey.tabDown()) {
			return;
		}
		// 手势：潜行 + 右键（不潜行时右键照旧：交易、喂食、给马上鞍……）。
		if (!player.isShiftKeyDown()) {
			return;
		}
		LivingEntity living = rightClickTarget(player);
		if (living == null || !shouldHandleRightClick(living)) {
			return;
		}
		handleRightClick(living);
		// 玩家要求「挥动右手」：直接摆手，不依赖原版的 swingSource 判定。
		player.swing(InteractionHand.MAIN_HAND);
	}

	/**
	 * <b>把这次右键的其它事情全部取消。</b>
	 *
	 * <p>本事件在 {@code Minecraft#startUseItem} 最前面（NeoForge 的 {@code onClickInput}），
	 * 取消后原版直接 {@code return}：实体交互（村民交易 / 上鞍 / 喂食）、
	 * {@code useItem}（投掷 / 收回 / 切换环绕形态）都不会发生。
	 */
	@SubscribeEvent
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isUseItem()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.screen != null) {
			return;
		}
		// ★ Shift+Ctrl 归跟随形态；Tab+Shift 归药水配置界面，都不当作「潜行右键点名」。
		if (OrbitGestureClient.ctrlDown() || PotionDiscManagerKey.tabDown()) {
			return;
		}
		if (!player.isShiftKeyDown()) {
			return;
		}
		LivingEntity living = rightClickTarget(player);
		if (living == null || !shouldHandleRightClick(living)) {
			return;
		}
		// 手已经在 MouseButton.Pre 里挥过，这里不要再挥一次（按住不放时每 4 刻会重复进来）。
		event.setSwingHand(false);
		event.setCanceled(true);
	}

	/**
	 * 潜行右键这次要处理的生物（两种索敌模式都算）。
	 *
	 * <p>必须是视线正对着、可标记的生物；没有环绕盘 / 超出索敌半径 / 友军等都不处理，
	 * 右键照旧做原版的事。
	 */
	private static @Nullable LivingEntity rightClickTarget(LocalPlayer player) {
		LivingEntity living = pickLookedAt(player);
		return living != null && canMark(player, living) ? living : null;
	}

	/**
	 * 这次潜行右键我们要不要接管（要不要吞掉原版交互）。
	 *
	 * <ul>
	 *   <li><b>LOOK（我观看）</b>：<b>不接管</b> —— 只认准星，移开视线就已经丢失目标，
	 *       不需要「取消索敌」，也不做点名；右键照旧（原版交互 / 投掷）；</li>
	 *   <li>CLICK / TARGET_ME 指着<b>当前被描边的攻击目标</b>或<b>已手动点名的目标</b>
	 *       ⇒ 接管：CLICK 下没点过名的把它锁定，点过名的取消；TARGET_ME 下取消；</li>
	 *   <li>指着<b>刚被取消</b>的那一只 ⇒ 接管，这次是<b>恢复索敌</b>（重新点名）；</li>
	 *   <li>CLICK / TARGET_ME 模式指着别的生物 ⇒ 接管，去点名它；</li>
	 *   <li>LOOK 以外没有「不接管」的情况。</li>
	 * </ul>
	 */
	private static boolean shouldHandleRightClick(LivingEntity living) {
		FullFunnyConfig.DiscSeekMode mode = FullFunnyConfig.discSeekMode();
		// ★ 玩家要求：我观看模式不做「取消索敌」—— 不看那只时就已经取消索敌了。
		if (mode == FullFunnyConfig.DiscSeekMode.LOOK) {
			return false;
		}
		int id = living.getId();
		if (id == attackTargetId || id == markedId || id == suppressedId) {
			return true;
		}
		// ★ 「对我索敌」也要能<b>重新锁定</b>（玩家反馈「取消索敌后无法再次索敌」）：
		//   以前这个模式只认「正在锁定的那只」，取消之后 markedId / attackTargetId 全是 -1，
		//   再右键它就没入口了。现在两种模式都能点名，区别只剩「对我索敌」多一条自动来源。
		return mode == FullFunnyConfig.DiscSeekMode.CLICK
				|| mode == FullFunnyConfig.DiscSeekMode.TARGET_ME;
	}

	/**
	 * 潜行右键的处理（LOOK 模式不会走到这里 —— 上面直接不接管）。
	 *
	 * <p>★ CLICK：只有「已经手动点名过的目标」再次右键才是<b>取消</b>；
	 * 其余情况一律是<b>点名 / 刷新</b>，包括<b>飞盘自己锁定的目标</b>。
	 * （以前把「ID == 攻击目标」也算进取消分支，于是玩家看到飞盘锁住一只怪、
	 * 想右键把它定成目标时，反而把索敌取消了。）
	 *
	 * <p>★ TARGET_ME：没有「点名」这个概念，右键当前锁定目标就是<b>取消</b>
	 * （抑制后飞盘不再打它，直到它死亡 / 走出范围）。
	 */
	private static void handleRightClick(LivingEntity living) {
		int id = living.getId();
		FullFunnyConfig.DiscSeekMode mode = FullFunnyConfig.discSeekMode();
		// ★ 指着「刚被取消」的那一只 ⇒ 这次是<b>恢复索敌</b>，不是再次取消。
		//   否则取消之后就永远回不来了（玩家反馈「取消索敌后无法再次索敌」）。
		boolean restoring = id == suppressedId;
		boolean cancel = !restoring
				&& (id == markedId
						|| (mode == FullFunnyConfig.DiscSeekMode.TARGET_ME && id == attackTargetId));
		if (cancel) {
			// 取消：清本地描边 + 告诉服务端取消并抑制它。
			attackTargetId = -1;
			markedId = -1;
			suppressedId = id;
			ClientPacketDistributor.sendToServer(new DiscMarkMessage(-1));
			ClientPacketDistributor.sendToServer(new DiscSuppressMessage(id));
		} else {
			// 点名 / 刷新 / 恢复（含飞盘自动锁定的目标、CLICK 模式下的新目标）。
			// 服务端 applyMark 会精确解除这一只的抑制，所以「恢复」只需要重新点名。
			markedId = id;
			suppressedId = -1;
			ClientPacketDistributor.sendToServer(new DiscMarkMessage(markedId));
		}
	}

	/**
	 * <b>左键点「已经标着的那一只」= 取消标记</b>（玩家要求）。
	 *
	 * <p>左键的两条分流（见 {@code OrbitGestureClient}）：
	 * 点<b>别的</b>生物走 {@link #markFromLeftClick} 点名，点<b>当前正标着的那一只</b>
	 * 才是这里的取消 —— 这样「误点一下就多一个标记」能原地撤销，不必再去潜行右键。
	 *
	 * <p>「已经标着」认两个来源，与描边实际画的那只一致：
	 * <ul>
	 *   <li>{@link #markedId} —— 自己点名的；</li>
	 *   <li>{@link #attackTargetId} —— 服务端同步过来的「飞盘此刻真正在打的那只」
	 *       （我观看 / 被攻击 / 主动攻击都会产生它）。</li>
	 * </ul>
	 *
	 * <p>取消后记进 {@link #suppressedId} 并发抑制包：服务端 {@code DiscManualTarget}
	 * 按同一口径抑制这一只，否则飞盘下一刻又把它锁回来，
	 * 玩家看到的就是「取消了没用」（潜行右键取消那条路同样这么做）。
	 *
	 * @return {@code true} = 这次左键被当成「取消标记」处理掉了（调用方不要再回收）
	 */
	public static boolean cancelMarkFromLeftClick(@Nullable LivingEntity living) {
		if (living == null) {
			return false;
		}
		int id = living.getId();
		if (id != markedId && id != attackTargetId) {
			return false;
		}
		attackTargetId = -1;
		markedId = -1;
		suppressedId = id;
		ClientPacketDistributor.sendToServer(new DiscMarkMessage(-1));
		ClientPacketDistributor.sendToServer(new DiscSuppressMessage(id));
		return true;
	}

	/**
	 * <b>左键点普通（未标记）生物 = 把它指定成攻击目标</b>（玩家要求）。
	 *
	 * <p>与 {@link #cancelMarkFromLeftClick} 配成一对，由 {@code OrbitGestureClient} 按
	 * 「点的是不是当前标着的那一只」分流：
	 * <ul>
	 *   <li>点<b>已经标着</b>的那只 ⇒ {@link #cancelMarkFromLeftClick} 取消标记；</li>
	 *   <li>点<b>别的</b>生物 ⇒ 这里点名，跟随物立刻扑向它。</li>
	 * </ul>
	 *
	 * <p>判定沿用潜行右键那一套（{@link #canMark}）：索敌范围外、友军、自己的宠物、
	 * 盔甲架都不算。返回 {@code false} 时攻击仍被取消
	 * （玩家既有规则：跟随状态的物品不能攻击生物）。
	 *
	 * <p>★ {@code LOOK}（我观看）模式只认准星：左键不建立点名
	 * （否则切回「我右键」时会多出一个陈旧的标记目标），但仍返回 {@code true}
	 * 表示「这一下已被接管、不要回收」。
	 *
	 * @return 这一次点击是否已被「点名」这条路接管
	 */
	public static boolean markFromLeftClick(@Nullable LivingEntity living) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || living == null) {
			return false;
		}
		if (!canMark(player, living)) {
			return false;
		}
		if (FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.LOOK) {
			return true;
		}
		markedId = living.getId();
		// 左键点它 = 明确要打它 ⇒ 之前「取消」的抑制作废（服务端 applyMark 会精确解除）。
		suppressedId = -1;
		ClientPacketDistributor.sendToServer(new DiscMarkMessage(markedId));
		return true;
	}

	/**
	 * 这一只能不能被标记（客户端预判，规则与服务端 {@code DiscManualTarget#canMark} 一致）。
	 *
	 * <ol>
	 *   <li>必须是活着的、不是自己的生物（排除自己的宠物 / 盟友 / 盔甲架）；</li>
	 *   <li><b>必须在跟随物的索敌范围内</b> —— 没有任何环绕体、或目标超出
	 *       {@link DiscOrbit#seekRadius}，都不算可标记（这是玩家这次特别强调的一条）；</li>
	 *   <li>没拿盘时放过「右键即交互」的目标：交易 / 给予不该被当成点名。</li>
	 * </ol>
	 */
	private static boolean canMark(Player player, LivingEntity living) {
		if (living == player || !living.isAlive() || living.isRemoved()) {
			return false;
		}
		if (living instanceof ArmorStand) {
			return false;
		}
		// ★ 村民（交易）和 Allay 永远不能当飞盘攻击目标，手上拿什么盘都不行。
		//   旧写法把这条排除放在 holdingDisc 之后 —— 只要手里有飞盘就 return true，
		//   于是右键村民被本类当成「点名目标」吞掉 InputEvent，交易界面完全打不开。
		if (living instanceof AbstractVillager || living instanceof Allay) {
			return false;
		}
		if (living instanceof OwnableEntity ownable && ownable.getOwner() == player) {
			return false;
		}
		if (living.isAlliedTo(player)) {
			return false;
		}
		// ★ 与服务端同一条水下规则（修「点了没反应」的两端不一致）：
		//   水下目标必须要有跟随三叉戟才允许点名 —— 飞盘不下水，标了也没人能打。
		//   客户端漏判这一条时，本地会乐观地记下「已点名」，而服务端静默拒绝，
		//   之后再右键同一只就会一直走「取消」分支，看起来就是「锁不上」。
		if (DiscOrbit.isUnderwaterTarget(living) && !DiscOrbit.hasOrbitingTrident(player)) {
			return false;
		}
		double radius = maxSeekRadius(player);
		if (radius <= 0.0D || living.distanceToSqr(player) > radius * radius) {
			return false;
		}
		boolean inHand = holdingDisc(player);
		if (inHand) {
			return true;
		}
		return !(living instanceof AbstractVillager) && !(living instanceof Allay);
	}

	/**
	 * 跟随物的<b>最大索敌半径</b>（客户端版 {@code DiscOrbit#maxSeekRadius}）。
	 *
	 * <p>取「所有环绕体里最长的那一圈」：一圈里可能同时挂着飞盘（7.5+3.5n）和三叉戟（16+8n），
	 * 玩家右键只该有一个统一口径，免得「对着远处的怪点了半天没反应，
	 * 因为先问的那枚是短射程飞盘」。
	 *
	 * @return 没有环绕体（或忠诚不足）时返回 {@code 0}
	 */
	private static double maxSeekRadius(Player player) {
		double best = 0.0D;
		for (OrbitingDiscEntity disc : nearbyDiscs) {
			int loyalty = disc.getLoyalty();
			if (loyalty <= 0) {
				continue;
			}
			best = Math.max(best, DiscOrbit.seekRadius(disc.getStack(), loyalty, player.isInWater()));
		}
		return best;
	}

	/**
	 * <b>准星此刻指着的目标能不能被潜行右键标记</b>（准星变色的唯一依据）。
	 *
	 * <p>玩家规格第一条：「看向生物，如果可以标记（在跟随物的范围内），准星变色」。
	 * 所以这里逐帧看「视线正对着谁」+ 看范围，任何一项不满足都立刻恢复原色。
	 * <b>不</b>要求潜行：准星亮是在告诉玩家「这一只能标」，潜行右键才是动作。
	 */
	private static boolean crosshairTargetMarkable() {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null) {
			return false;
		}
		// 两种索敌模式下，潜行右键都能对可标记的生物生效（点名 / 取消），准星都提示。
		LivingEntity living = lookedAtEntity();
		return living != null && canMark(player, living);
	}

	/** 缓存里的「视线正对着的生物」（还活着）。 */
	private static @Nullable LivingEntity lookedAtEntity() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || lookedAtId < 0) {
			return null;
		}
		Entity entity = level.getEntity(lookedAtId);
		return entity instanceof LivingEntity living && living.isAlive() && !living.isRemoved() ? living : null;
	}

	/**
	 * <b>沿视线投一条「跟随物索敌半径那么长」的射线</b>，返回最近的、与射线相交的生物。
	 *
	 * <p>不用 {@code mc.hitResult}：那个受原版交互距离（约 3 格）限制，玩家看着 20 格外的
	 * 僵尸时它是 {@code MISS}，准星不亮也标不上。这里：
	 * <ol>
	 *   <li>射线终点 = 眼睛 + 视线 × {@link #maxSeekRadius}（飞盘 7.5+3.5n / 三叉戟 16+8n）；</li>
	 *   <li>先对方块做 {@code clip}：被墙 / 地面挡住就截断，不会「透墙标记」；</li>
	 *   <li>对范围内每个生物做 AABB 裁剪（略微膨胀，照顾细长模型），取离眼睛最近的交点。</li>
	 * </ol>
	 */
	private static @Nullable LivingEntity pickLookedAt(LocalPlayer player) {
		double radius = maxSeekRadius(player);
		if (radius <= 0.0D) {
			return null;
		}
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(radius));
		BlockHitResult blockHit = player.level().clip(new ClipContext(eye, end,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		if (blockHit.getType() != HitResult.Type.MISS) {
			end = blockHit.getLocation();
		}
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		AABB area = player.getBoundingBox().inflate(radius);
		for (LivingEntity candidate : player.level().getEntitiesOfClass(LivingEntity.class, area)) {
			if (candidate == player || !candidate.isAlive() || candidate.isRemoved()) {
				continue;
			}
			Optional<Vec3> hit = candidate.getBoundingBox().inflate(0.25D).clip(eye, end);
			if (hit.isEmpty()) {
				continue;
			}
			double distance = eye.distanceToSqr(hit.get());
			if (distance < bestDistance) {
				bestDistance = distance;
				best = candidate;
			}
		}
		return best;
	}

	/**
	 * 当前被点名的生物（还活着、没被取消）。
	 *
	 * <p><b>不会自己过期</b>：标记只在三种情况下消失 —— 再次潜行右键取消、目标死亡、
	 * 目标走出跟随物的索敌范围（见 {@link #expireMarkIfOutOfRange}，每刻检查）。
	 *
	 * @return 没有 / 已经不在这个世界 ⇒ {@code null}
	 */
	public static @Nullable Entity marked() {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null || markedId < 0) {
			return null;
		}
		Entity entity = level.getEntity(markedId);
		if (entity == null || !entity.isAlive() || entity.isRemoved()) {
			markedId = -1;
			return null;
		}
		return entity;
	}

	public static boolean hasMark() {
		return marked() != null;
	}

	/**
	 * 准星要染的颜色。
	 *
	 * @param sprite 这次要画的 sprite
	 * @return {@code 0} = 不染（照常画白色准星）；否则是带 alpha 的 ARGB 颜色
	 */
	public static int crosshairTint(Identifier sprite) {
		// 用路径前缀而不是全等：准星 sprite 在不同版本里可能带后缀（crosshair / crosshair_*），
		// 而攻击指示器那几张贴图都在 hud/attack_indicator* 下，不会被误染。
		if (!sprite.getPath().startsWith(CROSSHAIR_PATH_PREFIX)) {
			return 0;
		}
		return crosshairTargetMarkable() ? OrbitTrailClient.ORBIT_OUTLINE_COLOR : 0;
	}

	/** 换世界 / 下线：旧 id 在别的世界里可能指到另一只怪，直接作废。 */
	@SubscribeEvent
	public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
		markedId = -1;
		attackTargetId = -1;
		suppressedId = -1;
	}

	@SubscribeEvent
	public static void onClone(ClientPlayerNetworkEvent.Clone event) {
		markedId = -1;
		attackTargetId = -1;
		suppressedId = -1;
	}

	/** 和服务端同一条规则：必须手里拿着飞盘 / 三叉戟。 */
	private static boolean holdingDisc(Player player) {
		return isDisc(player.getMainHandItem()) || isDisc(player.getOffhandItem());
	}

	private static boolean isDisc(ItemStack stack) {
		return !stack.isEmpty() && (stack.getItem() instanceof ThrowingDiscItem || stack.getItem() == Items.TRIDENT);
	}
}
