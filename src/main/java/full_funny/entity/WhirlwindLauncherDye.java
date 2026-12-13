package full_funny.entity;

import net.minecraft.core.component.DataComponents;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器」的<b>染色与洗色</b>两条交互（本单新增）：
 * <ol>
 *   <li><b>主手染料 + 非潜行 + 右键<b>已绑定</b>的它</b> ⇒ 发光轮廓色 = 该染料的颜色
 *       （{@link DyeColor#getTextureDiffuseColor()} 的 24 位 RGB）；</li>
 *   <li><b>主手刷子 + 非潜行 + 右键<b>已绑定</b>的它</b> ⇒ <b>这一次右键立即</b>把轮廓色
 *       刷回 {@link WhirlwindLauncherEntity#DEFAULT_TEAM_COLOR}
 *       （本单第 5 条：旧实现那套「按住刷满 {@code BRUSH_REQUIRED_TICKS} 刻」的蓄力 /
 *       持续判定 / 脉冲窗口 / {@code brushFinished} 已经整段删除，见
 *       {@link WhirlwindLauncherEntity#brushResetColor(Player)} 的注释）；
 *       <b>★ 本单改动：真的刷回默认色时扣刷子 1 点耐久</b>（与原版刷方块一致，见 {@link #handleBrush}）。</li>
 * </ol>
 *
 * <h2>为什么用事件而不是覆盖 {@code mobInteract}</h2>
 * 与 {@link WhirlwindLauncherBind}（拴绳绑定）同一个理由与同一个事件：
 * {@code PlayerInteractEvent.EntityInteract} 在 {@code Player#interactOn} 的第一句就被 post
 * （{@code Player.java:1058}），两端都会触发；而实体自己的
 * {@code interact} 已经被「潜行 + 右键 = 转向」占满了语义
 * （镐子回收已经改成左键，见 {@code WhirlwindLauncherRetract}）。把染色/刷子放进事件里有三个好处：
 * <ul>
 *   <li><b>不碰既有交互</b>：{@code mobInteract} 一行都不用改（潜行那两条路径原样保留）；</li>
 *   <li><b>与拴绳绑定同构</b>：三条规则（只认主手、潜行一律放行、非目标实体一律放行）
 *       与 {@link WhirlwindLauncherBind} 完全一致，读代码的人只需要理解一套模式；</li>
 *   <li>{@code DyeItem} 自己就有一个 {@code interactLivingEntity}（{@code DyeItem.java:27-39}，
 *       给羊染色用），我们<b>取消</b>这个事件等于在它之前就把这次右键接走，
 *       不会出现「本模组染了一次、原版又染一次」的双重处理。</li>
 * </ul>
 *
 * <h2>接管条件（两条交互共用，逐条对应玩家要求）</h2>
 * <pre>
 *   · 主手（{@code InteractionHand.MAIN_HAND}）—— 副手不接管，避免一次右键被处理两遍
 *   · 非潜行（{@code player.isShiftKeyDown()} 为 false）—— 潜行一律放行，
 *     保住既有的「潜行 + 右键 = 转向」
 *   · 目标是本实体（{@link WhirlwindLauncherEntity}）—— 别的实体/方块完全不管
 *   · 它<b>已绑定</b>（{@code isBound()}，同步字段，两端判据一致）—— 未绑定 ⇒ 完全放行，
 *     什么都不做（玩家明确要求：未绑定时染料右键不许给它染色）
 * </pre>
 *
 * <h2>为什么要 {@code setCanceled(true)} + {@code sidedSuccess}</h2>
 * 与拴绳那条一样：不取消的话原版会继续走 {@code Entity#interact} 与
 * {@code Item#interactLivingEntity}（{@code DyeItem#interactLivingEntity}、刷子的
 * {@code BrushItem#useOn} 都在那后面）。取消时把结果设成
 * {@link InteractionResult#sidedSuccess(boolean)}：
 * <ul>
 *   <li>两端都认为「这次交互成功了」⇒ 手臂摆动、且客户端<b>不</b>再往后尝试
 *       {@code RightClickItem}（不会多打一个 {@code ServerboundUseItemPacket}）；</li>
 *   <li>而它<b>不是</b> {@code InteractionResult.SUCCESS} 那个「通用成功」，
 *       所以两端都不会被当成「物品被使用了」；</li>
 *   <li>对刷子来说这一点还有两个好处：① 玩家<b>没有</b>进入原版的「正在使用物品」状态
 *       （{@code LivingEntity#isUsingItem()}），所以 {@code BrushItem#onUseTick} 根本不会跑
 *       —— 也就不会因为视线命中实体（而不是方块）而立刻 {@code releaseUsingItem()}
 *       （{@code BrushItem.java:57-99}）。② 客户端按住右键时仍会<b>每 4 刻</b>重发一次实体交互，
 *       但本单第 5 条之后这条交互是<b>单次即生效、且幂等</b>的：第一次就把颜色改成默认色，
 *       后续脉冲走到「已经是默认色 ⇒ 什么都不做」（见
 *       {@link WhirlwindLauncherEntity#brushResetColor(Player)}），于是按住不放不会反复发声/喷粒子。</li>
 * </ul>
 *
 * <p><b>★ 本单新增（打开 GUI）带来的一个交叉点</b>：本类<b>只在真的处理了</b>时才取消事件。
 * 「未绑定」（{@code if (!launcher.isBound()) return;}）与「已经是这个颜色」
 * （{@code if (launcher.getGlowColor() == rgb) return;}）这两条是 <b>return、不取消</b>的，
 * 于是那次右键会照常走到 {@link WhirlwindLauncherEntity#interact}。本单在那里给「打开 GUI」
 * 加的判据 {@code WhirlwindLauncherEntity#hasLauncherRightClickEffect} 把<b>染料 / 刷子</b>
 * 一起排除掉了 ⇒ 「没改色」这一档也<b>不会</b>顺手弹出 GUI（玩家要求：用有特殊右键效果的物品
 * 右键时不打开 GUI）。也就是说：这两条「什么都不做就放行」的早退分支<b>不需要</b>改，
 * 判断集中在实体那一侧一处。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherDye {

	private WhirlwindLauncherDye() {
	}

	/** 染料颜色换算成轮廓色（24 位 RGB）：见 {@link #handleDye} 的取值说明。 */
	public static int glowColorOf(DyeColor color) {
		return color.getTextureDiffuseColor() & 0xFFFFFF;
	}

	@SubscribeEvent
	public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
		// 只认主手（与 WhirlwindLauncherBind 同一条规则）
		if (event.getHand() != InteractionHand.MAIN_HAND) {
			return;
		}
		if (!(event.getTarget() instanceof WhirlwindLauncherEntity launcher)) {
			return;
		}
		Player player = event.getEntity();
		ItemStack held = event.getItemStack();
		if (held.isEmpty()) {
			return;
		}
		// 潜行一律放行：潜行 + 右键在这个实体上有既有含义（转向）
		if (player.isShiftKeyDown()) {
			return;
		}
		if (held.getItem() instanceof DyeItem dyeItem) {
			handleDye(event, launcher, player, held, dyeItem);
			return;
		}
		if (held.is(Items.BRUSH)) {
			handleBrush(event, launcher, player);
		}
		// 其它物品：一行都不碰（原版与其它模组照旧）
	}

	/**
	 * 染料：把轮廓色改成该染料的颜色。
	 *
	 * <h3>颜色的取值</h3>
	 * 用 {@link DyeColor#getTextureDiffuseColor()}（{@code DyeColor.java:69-71}，
	 * 就是「染出来的羊毛/陶瓦」那个颜色，构造时由 {@code FastColor.ARGB32.opaque(rgb)} 得到），
	 * 再掩成 24 位 —— 因为轮廓色的读点是
	 * {@code FastColor.ARGB32.red/green/blue(entity.getTeamColor())}，
	 * 高 8 位（alpha）不参与，存 24 位可以让「读回来的值 == 写进去的值」严格相等。
	 * <p>备选是 {@code DyeColor#getTextColor()}（纯色，例如红 = 0xFF0000）；
	 * 这里选「羊毛色」是因为玩家说的「染料的颜色」在游戏里最直接的对照物就是被染色的方块/羊毛。
	 *
	 * <h3>消耗与「已经是这个颜色」</h3>
	 * 与羊染色保持一致（{@code DyeItem#interactLivingEntity} 的行为）：
	 * 颜色<b>已经</b>是该染料的颜色时什么都不做、也不消耗（返回 PASS，让原版那条链自己走完，
	 * 它对我们的实体也是 PASS）；真的改了色才消耗 1 个染料（创造模式
	 * {@code hasInfiniteMaterials()} 不消耗 —— 与本模组的拴绳绑定/放置逻辑同一套规则）。
	 */
	private static void handleDye(PlayerInteractEvent.EntityInteract event, WhirlwindLauncherEntity launcher,
			Player player, ItemStack held, DyeItem dyeItem) {
		if (!launcher.isBound()) {
			// 未绑定：完全不接管（不染色、不消耗、不取消事件）
			return;
		}
		// 26.1.2：DyeItem#getDyeColor() 已移除，染料颜色改从物品数据组件 DYE 读取（同一份数据）
		DyeColor dyeColor = held.get(DataComponents.DYE);
		if (dyeColor == null) {
			// 理论上不会发生（DyeItem 一定带 DYE 组件）；拿不到颜色就按「不改色」处理
			return;
		}
		int rgb = glowColorOf(dyeColor);
		if (launcher.getGlowColor() == rgb) {
			return;
		}
		if (event.getLevel().isClientSide()) {
			// 客户端只回答「这次交互归我」，不改任何状态（改状态会让两端不一致）
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
			return;
		}
		launcher.setGlowColor(rgb);
		event.getLevel().playSound(null, launcher.getX(), launcher.getY(), launcher.getZ(),
				SoundEvents.DYE_USE, SoundSource.PLAYERS, 1.0F, 1.0F);
		if (!player.hasInfiniteMaterials()) {
			held.shrink(1);
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] dye: entity={} dye={} color=#{} team={} (轮廓色只走 getTeamColor 覆盖)",
				launcher.getId(), dyeColor.getName(), String.format("%06X", launcher.getGlowColor()),
				launcher.getTeam() == null ? "(none)" : launcher.getTeam().getName());
		event.setCancellationResult(InteractionResult.SUCCESS);
		event.setCanceled(true);
	}

	/**
	 * <b>★ 本单第 5 条：刷子这一次右键就把颜色刷回默认色</b>（<b>没有任何使用时长要求</b>）。
	 *
	 * <p>服务端只调一次 {@link WhirlwindLauncherEntity#brushResetColor(Player)}；那一方法内部
	 * 「未绑定 / 已经是默认色」两种情况都直接返回 false（不改值、不反馈），
	 * 所以客户端每 4 刻重发一次本事件（按住右键不放）也不会产生任何副作用 —— 幂等。
	 *
	 * <p><b>★ 本单改动：祛色也要扣耐久</b>（玩家要求）。真的改了色（{@code brushResetColor}
	 * 返回 true）才对主手刷子调一次 {@code hurtAndBreak(1, ...)} —— 与原版「刷一下方块掉 1 点
	 * 耐久」一致（{@code BrushItem#onUseTick}）。没改色（未绑定 / 本来就是默认色）⇒ 不扣，
	 * 与染料那条「已经是要染的颜色时不消耗」同一个规则。创造模式
	 * {@code hurtAndBreak} 自己会跳过（{@code hasInfiniteMaterials}）。
	 *
	 * <p>客户端仍然只回答「这次交互归我」（与 {@link #handleDye} 同一条规则）：
	 * 不在客户端改任何状态，避免两端不一致。
	 */
	private static void handleBrush(PlayerInteractEvent.EntityInteract event, WhirlwindLauncherEntity launcher,
			Player player) {
		if (!launcher.isBound()) {
			// 未绑定：完全不接管（它没在发光，也就没有轮廓色可刷）
			return;
		}
		if (event.getLevel().isClientSide()) {
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
			return;
		}
		if (launcher.brushResetColor(player)) {
			// ★ 玩家要求：祛色也要扣耐久（扣的是主手那把刷子；创造模式 hurtAndBreak 自己跳过）
			player.getMainHandItem().hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
		}
		event.setCancellationResult(InteractionResult.SUCCESS);
		event.setCanceled(true);
	}

	/**
	 * 启动期把本单新增的两组结论钉进日志（与 {@link WhirlwindLauncherBind#onServerStarted}
	 * 同一个套路：只打常量之间的关系，不依赖任何实体实例）。
	 */
	@SubscribeEvent
	public static void onServerStarted(net.neoforged.neoforge.event.server.ServerStartedEvent event) {
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] dye/brush self-check: 走路跟随上限={} 格/刻"
						+ "（原版玩家走路 0.98×0.1/0.454=0.21586、疾跑 0.98×0.13/0.454=0.28062）|"
						+ " 染料=任意 DyeItem ⇒ 轮廓色 = DyeColor#getTextureDiffuseColor()&0xFFFFFF |"
						+ " 刷子=Items.BRUSH **单次右键立即** ⇒ 回到默认色 #{}"
						+ "（本单第 5 条：旧的 95 刻蓄力/脉冲窗口/brushFinished 已删除）|"
						+ " 已经是默认色时再刷 = 什么都不做（不改值、不发声、不扣耐久）|"
						+ " 真的刷回默认色 ⇒ 刷子 hurtAndBreak(1)（玩家要求：祛色也要扣耐久）",
				WhirlwindLauncherEntity.WALK_FOLLOW_MAX_SPEED,
				String.format("%06X", WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR));
	}
}
