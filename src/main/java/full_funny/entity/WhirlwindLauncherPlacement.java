package full_funny.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/**
 * 「旋风发射器」实体的放置：<b>手持该物品、只在右击方块「顶面」时生成实体，永远不生成方块</b>。
 *
 * <h2>当前行为（玩家要求）</h2>
 * <table border="1">
 *   <caption>手持「旋风发射器」时的右击结果（★ = 本单第 2 条新增）</caption>
 *   <tr><th>操作</th><th>结果</th></tr>
 *   <tr><td>右击<b>本身可覆盖的方块</b>的顶面（草 / 蕨 / 枯灌木 / 雪层 / 水 / 岩浆 / 火 /
 *       无碰撞贴附物如火把）</td>
 *       <td>★ <b>摧毁该方块</b>（不掉落）+ 原版那种<b>方块破坏粒子</b> +
 *       实体<b>生成在该方块那一格</b> + 网格对齐检查 + 生成反馈（风弹爆炸音
 *       {@code entity.wind_charge.wind_burst}，音高 1、声量 2；<b>不再发粒子</b>）</td></tr>
 *   <tr><td>右击<b>普通方块</b>（石头等）的<b>顶面</b>，且上方那一格可替换</td>
 *       <td>生成实体（位置 = 被点方块的<b>上面那一格</b>，与改动前一致）+ 同一份生成反馈
 *       （风弹爆炸音，音高 1、声量 2；不再发粒子）</td></tr>
 *   <tr><td>右击方块<b>侧面 / 底面</b></td><td><b>什么都不做</b>，但事件被取消（绝不摆方块）</td></tr>
 *   <tr><td>右击<b>空气</b>（准星没指到方块）</td><td><b>什么都不做</b>（本类不接管这条路径）</td></tr>
 *   <tr><td><b>潜行</b> + 右击（方块/实体/空气）</td><td>本类一律放行，行为与改动前完全一致</td></tr>
 * </table>
 *
 * <p><b>「可覆盖」的判据</b>（本单核实过，逐条见 {@link #isCoverable} /
 * {@link #COVERABLE_INCLUDES_NO_COLLISION_ATTACHMENTS}）：
 * {@code BlockState#canBeReplaced()}（原版语义 = 方块属性里的 {@code replaceable} flag）
 * 为主，附加「无碰撞形状的贴附物」为补充（火把就属于后者 —— 它的 {@code canBeReplaced()}
 * 其实是 <b>false</b>，玩家举例时把这一点记错了，证据写在那个常量的注释里）。
 *
 * <p><b>★ 本单新增：物品上的状态会被恢复。</b>两条生成路径都在 {@code createAt} 之后调
 * {@link WhirlwindLauncherEntity#readStateFromItem}：手里那个物品如果带着
 * {@code full_funny:launcher} 状态（回收时写进去的朝向 / 轮廓色 / <b>绑定关系</b>），
 * 新生成的实体就照它恢复 —— 带着绑定状态放下 ⇒ 一放下来就是绑好的。
 * 普通 {@code /give} 出来的物品没有这个数据，行为与改动前完全一致（朝向按放置者、默认色、未绑定）。
 *
 * <p><b>掉落</b>：摧毁时<b>不掉落物品</b>（{@link #DESTROYED_BLOCK_DROPS} = false），
 * 理由是「替换」而不是「挖掘」，并且防止「右键雪层刷雪球」这类复制。
 *
 * <h2>为什么不用覆盖 Item 的 useOn</h2>
 * 发射器物品是 MCreator 生成文件 {@code FullFunnyModItems} 里注册的<b>普通 {@code Item}</b>
 * （方块时代它是 {@code BlockItem}，方块已经彻底删除，现在只剩实体 + 这个物品）；
 * 往物品身上挂行为要么改 MCreator 管理的代码、要么再塞一个子类，
 * 都会在下次「重新生成代码」时被冲掉。这里改用事件，完全不碰生成文件。
 *
 * <h2>为什么每个分支都必须取消（{@code cancelWithResult}）</h2>
 * 手里拿的是普通物品，所以「不取消就会把方块摆下去」这个理由已经不存在了；
 * 但仍然必须取消，因为玩家规格是「点侧面 / 底面<b>什么都不做</b>」：
 * 不取消的话，原版会继续走 {@code BlockState#useItemOn} 与 {@code Item#useOn}，
 * 于是拿着发射器点箱子 / 拉杆 / 门 / 床时会顺手把它们打开 —— 那不是「什么都不做」。
 * NeoForge 事件 {@link UseItemOnBlockEvent} 在 1.21.1 里由三处 post：
 * {@code ItemStack.onItemUseFirst}（{@code ITEM_BEFORE_BLOCK}）、
 * {@code BlockBehaviour.BlockStateBase.useItemOn}（{@code BLOCK}）、
 * {@code ItemStack.useOn}（{@code ITEM_AFTER_BLOCK}）。
 * 我们在 {@code ITEM_BEFORE_BLOCK} 就 {@linkplain UseItemOnBlockEvent#cancelWithResult 取消并给出结果}，
 * 于是服务端 {@code ServerPlayerGameMode#useItemOn} 里那句
 * {@code if (result != InteractionResult.PASS) return result;} 直接返回，
 * 后面 {@code blockstate.useItemOn(...)} 和 {@code useOn(...)} 都不会执行；
 * 客户端 {@code MultiPlayerGameMode#performUseItemOn} 里有同样的一句早退，两边行为对称。
 * 用 {@link InteractionResult#SUCCESS}（不是 {@code PASS_TO_DEFAULT_BLOCK_INTERACTION}）的原因见
 * {@link UseItemOnBlockEvent#cancelWithResult} 的文档：只有 SUCCESS / CONSUME / CONSUME_PARTIAL / FAIL
 * 会「阻止后续类型的交互尝试」——返回 PASS 等于放行。
 * 因此代码里<b>不存在</b>「手里拿着发射器、点到了方块、却没取消」的分支。
 *
 * <h2>生成位置</h2>
 * <b>两条路，都不做高度偏移</b>：
 * <ol>
 *   <li><b>★ 本单第 2 条</b>：被点方块本身可覆盖 ⇒ 先把这一格<b>清空</b>，实体生成在
 *       {@code (x+0.5, y, z+0.5)}（<b>就是这个方块自己的坐标</b>，见
 *       {@link #spawnByReplacingBlock}）；</li>
 *   <li>否则：生成在被点方块<b>上面那一格</b>的中心，即 {@code (x+0.5, y+1, z+0.5)}
 *       （{@code clickedPos.above()}）。这一格不可替换时（例如被点的方块上面是实心方块）
 *       退而求其次，在玩家<b>脚前方 1 格</b>找可替换的位置；
 *       连那里也不行 → 本次右键只取消交互、不生成实体。</li>
 * </ol>
 * 生成之后两条路都会调 {@code WhirlwindLauncherEntity#ensureGridAligned()} 做一次
 * 「是否对齐网格」的检查（{@code x = blockX+0.5}、{@code z = blockZ+0.5}、
 * {@code y = 该格地面高度}），没对齐就走现有的 {@code startAlign}/{@code tickAlign} 收敛。
 *
 * <p><b>「生成坐标」与「模型显示高度」是两件事</b>（玩家这次特别问到的）：
 * <ol>
 *   <li><b>生成坐标</b>：{@code WhirlwindLauncherEntity.createAt} 里的
 *       {@code setPos(x + 0.5, y + 1, z + 0.5)} —— 实体原点落在<b>被点方块的顶面</b>中心。
 *       本文件只负责把 {@code (x, y+1, z)} 这一格算出来，不做任何高度偏移。</li>
 *   <li><b>模型显示高度</b>：模型自己在实体局部空间里的竖直偏移，由渲染器负责。
 *       模型最低点在 MC 模型空间 y = 24 像素处（{@code wind_bottom} 底面），
 *       翻正后是 −1.5，所以 {@code WhirlwindLauncherRenderer#MODEL_LIFT_Y} 把整团沿世界 +Y 抬 1.5 格，
 *       让旋风柱底面正好贴在方块顶面上（y = 0 ~ 1.3125，本体 0.875 ~ 1.625）。
 *       换句话说：实体原点在方块顶面，模型的“脚”也在方块顶面 —— 不抬的话整团会陷进下面那块方块。</li>
 * </ol>
 *
 * <h2>不抢别人的交互</h2>
 * <ul>
 *   <li>潜行（{@code isSecondaryUseActive()}）时一律放行 —— 潜行 + 右击实体的「转向」
 *       手感要原样保留（见 {@link WhirlwindLauncherEntity#interact}）。</li>
 *   <li>只认主手、只认手里拿着「旋风发射器」；手里是别的物品时不进入本逻辑。</li>
 * </ul>
 *
 * @see #onUseItemOnBlock(UseItemOnBlockEvent)
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherPlacement {

	/** 被点方块的上方那一格被占住时，实体改落在玩家脚前方的距离（格）。 */
	private static final double AIR_FALLBACK_FORWARD = 1.0D;

	/**
	 * <b>「可覆盖方块」的补充判据开关</b>：{@code canBeReplaced()} 为 false、
	 * 但「没有碰撞形状」的贴附物（火把 / 铁轨 / 藤蔓 / 红石 / 告示牌 …）要不要也算「可覆盖」。
	 *
	 * <h3>为什么需要这个开关（本单核实到的一处玩家举例与实际不符）</h3>
	 * 玩家举例是「草、雪层、水、<b>火把</b>之类 {@code BlockState#canBeReplaced()}」。
	 * 本单逐条核对 1.21.1 的 {@code Blocks} 注册（证据见交付说明），结论是：
	 * <pre>
	 *   air / cave_air / void_air   → Properties.of().replaceable()        ✔ canBeReplaced() = true
	 *   short_grass / fern / dead_bush → .replaceable()                    ✔
	 *   snow（雪层）                 → .replaceable()                       ✔
	 *   water / lava                 → .replaceable()                       ✔
	 *   fire                         → .replaceable()                       ✔
	 *   torch                        → 只有 noCollission()，<b>没有</b> replaceable()  ✘ canBeReplaced() = false
	 *   stone                        → 没有 replaceable()                   ✘
	 * </pre>
	 * 也就是说「{@code canBeReplaced()}」的原版语义是
	 * {@code BlockBehaviour.BlockStateBase#canBeReplaced() → this.replaceable}（属性里那个 flag），
	 * <b>它不含火把</b> —— 火把只是「无碰撞」，不是「可替换」。
	 *
	 * <h3>取舍（本单的选择：true，但只放宽到「无碰撞且不是流体」）</h3>
	 * <ul>
	 *   <li><b>true</b> 的理由：玩家点名了火把，而「右键草/火把 ⇒ 那个位置变成旋风」这个体验
	 *       是一致的；只认 {@code canBeReplaced()} 会让「点火把的顶面」变成
	 *       「旋风生成在火把上面那一格」（火把还在，观感很怪）。</li>
	 *   <li><b>只放宽到「无碰撞」</b>的理由：有碰撞的方块（箱子/告示牌底座/机器）一律不动 ——
	 *       摧毁它们会让玩家凭空损失东西，那不是「可覆盖」。</li>
	 *   <li><b>已知代价</b>：告示牌、藤蔓、铁轨这类「无碰撞贴附物」也会被一起算进来。
	 *       不想要这个副作用时把本常量改成 {@code false} 即可（一行），行为立刻退回
	 *       「只认 {@code canBeReplaced()}」。</li>
	 * </ul>
	 */
	private static final boolean COVERABLE_INCLUDES_NO_COLLISION_ATTACHMENTS = true;

	/**
	 * 摧毁「可覆盖方块」时<b>掉不掉落物品</b>。本单选 <b>false（不掉）</b>，理由有三条：
	 * <ol>
	 *   <li><b>语义</b>：玩家是「把这一格换成旋风」，不是「挖掉它」；掉东西会变成
	 *       「拿发射器右键雪层 ⇒ 白捡雪球」的资源复制（右键不消耗方块、实体还能回收）；</li>
	 *   <li><b>与 {@code canBeReplaced()} 的原版语义一致</b>：原版放置类操作替换
	 *       {@code replaceable} 方块时也不会掉它的掉落物（例如放水冲掉草）；</li>
	 *   <li><b>玩家没要求掉落</b>，而「不掉」是可逆的（改这一个常量），「掉」则会引出
	 *       刷物品的漏洞。</li>
	 * </ol>
	 */
	private static final boolean DESTROYED_BLOCK_DROPS = false;

	/**
	 * 摧毁方块时<b>额外</b>由服务端显式发多少个方块破坏粒子（{@code ParticleTypes.BLOCK} +
	 * 被摧毁方块的 {@code BlockState}）。
	 *
	 * <h3>为什么「额外」：原版那一路已经有一份了</h3>
	 * {@code Level#destroyBlock(pos, false)} 内部会发 {@code levelEvent(2001, pos, Block.getId(state))}
	 * （{@code Level.java} 的 {@code destroyBlock} → {@code this.levelEvent(2001, ...)}），
	 * 客户端收到之后走 {@code ClientLevel#levelEvent} → {@code addDestroyBlockEffect}，
	 * 用<b>同一个</b> {@code ParticleTypes.BLOCK} + 该方块状态铺出原版那种 4×4×4 的碎屑，
	 * 并播放原版破坏音效。所以「像原版破坏那样」这件事本身已经成立。
	 * <p>这里再显式 {@code sendParticles} 一份（20 个、速度 0.05）有两个目的：
	 * <ol>
	 *   <li><b>可量</b>：服务端日志/自检能直接证明「确实发了方块破坏粒子」，
	 *       而不是依赖客户端是否收到那一个 levelEvent（那条路在专用服务端 + 假玩家场景里看不见）；</li>
	 *   <li><b>兜底</b>：万一将来 {@code destroyBlock} 的实现换了，粒子不会凭空空掉。</li>
	 * </ol>
	 * 20 个是原版 {@code addDestroyBlockEffect} 那一份（约 64 个）的三分之一，叠加后观感仍然是
	 * 「一坨碎屑」，不会变成烟雾弹。想完全交给原版时把它改成 0 即可。
	 */
	private static final int DESTROY_PARTICLE_COUNT = 20;

	/** 摧毁方块粒子的扩散半径（格）与初速（格/刻）；跟原版破坏碎屑同一个量级。 */
	private static final double DESTROY_PARTICLE_SPREAD = 0.25D;
	private static final double DESTROY_PARTICLE_SPEED = 0.05D;

	// ★ 玩家后续要求「去掉放置旋风发射器时生成的粒子」：
	//   这里原来还有 SPAWN_GUST_PARTICLE_COUNT / SPAWN_GUST_SPREAD 两个常量
	//   （1 个 ParticleTypes.GUST_EMITTER_LARGE、扩散 0），本单已删除 —— 生成时<b>不再发任何粒子</b>，
	//   只保留下面这一声音效。想恢复就在 {@link #playSpawnFeedback} 里加回一句 sendParticles。

	/** 【生成反馈】音效：风弹爆炸音（{@code entity.wind_charge.wind_burst}），音高 1、声量 2。 */
	private static final float SPAWN_SOUND_VOLUME = 2.0F;
	private static final float SPAWN_SOUND_PITCH = 1.0F;

	private WhirlwindLauncherPlacement() {
	}

	// ------------------------------------------------------------------
	// 入口 1：右击到方块
	//
	// 规则（玩家要求）：只有点「顶面」（Direction.UP）才生成实体；
	// 点侧面 / 底面一律「什么都不做」，并且必须把这次交互取消掉，
	// 否则原版会接着走 BLOCK / ITEM_AFTER_BLOCK 阶段，把「旋风发射器」方块摆下去。
	// ------------------------------------------------------------------

	@SubscribeEvent
	public static void onUseItemOnBlock(UseItemOnBlockEvent event) {
		// 只处理「原版方块交互之前」这一个阶段：在这里取消能一次性挡掉 BLOCK 与 ITEM_AFTER_BLOCK 两个阶段
		if (event.getUsePhase() != UseItemOnBlockEvent.UsePhase.ITEM_BEFORE_BLOCK) {
			return;
		}
		// 只处理主手
		if (event.getHand() != InteractionHand.MAIN_HAND) {
			return;
		}

		ItemStack held = event.getItemStack();
		if (held.isEmpty() || !held.is(FullFunnyModItems.WHIRLWIND_LAUNCHER.get())) {
			return;
		}

		Player player = event.getPlayer();
		if (player == null) {
			return;
		}

		// 潜行时不接管：留给别的交互（也让「潜行右键转向」不容易被误触发放置）
		if (event.getUseOnContext().isSecondaryUseActive()) {
			return;
		}

		Level level = event.getLevel();
		BlockPos clicked = event.getPos();

		// 面判定：只有顶面 UP 才允许生成。
		// 侧面 / 底面（含 getFace() 为 null 的异常情况）走到这里
		// 什么都不生成，但照样 cancelWithResult(SUCCESS)。
		// ★ 这一句取消是关键：不取消的话，原版会在后面几个阶段把方块摆出来（回归 bug）。
		if (event.getFace() != Direction.UP) {
			// 26.1.2：ItemInteractionResult 已并入 InteractionResult（SUCCESS 语义不变）
			event.cancelWithResult(InteractionResult.SUCCESS);
			return;
		}

		// ★★ 本单第 2 条：<b>被点方块本身就是「可覆盖的」</b>（草 / 蕨 / 枯灌木 / 雪层 / 水 /
		//   岩浆 / 火 / 空气，以及「无碰撞的贴附物」如火把、铁轨、藤蔓 —— 判据见 isCoverable）
		//   ⇒ 摧毁它、发原版那种方块破坏粒子、实体<b>直接生成在这一格的坐标上</b>。
		//   这一步放在常规分支之前：玩家要的正是「在草上右键 ⇒ 草没了、旋风出现在草那一格」，
		//   而不是像改动前那样「草还在、旋风飞到草上面那一格」。
		if (isCoverable(level, clicked)) {
			if (spawnByReplacingBlock(level, player, held, clicked)) {
				// 26.1.2：ItemInteractionResult 已并入 InteractionResult（SUCCESS 语义不变）
				event.cancelWithResult(InteractionResult.SUCCESS);
				return;
			}
			// 摧毁/生成失败（该格已被另一只发射器占住、或 addFreshEntity 被别处取消）：
			// 落到下面的常规分支再试一次 —— 绝不能「方块已经没了、东西也没生成」。
		}

		// 常规分支（原有行为，逐字保留）：生成位置 = 被点击方块上面那一格
		// （实体原点落在它的底面中心，也就是被点方块的顶面上；模型显示高度由渲染器的
		//  MODEL_LIFT_Y 负责，见类注释「生成坐标与模型显示高度是两件事」）
		BlockPos preferred = clicked.above();
		BlockPos spawnPos = resolveSpawnPos(level, player, preferred);

		if (spawnPos != null) {
			spawnLauncher(level, player, held, spawnPos);
		}

		// 不论有没有真的生成（目标格被占住时 resolveSpawnPos 返回 null，
		// spawnLauncher 也可能因非服务端 / 不可替换而返回 false），都要取消掉原版交互，
		// 保证「右键永远不摆方块」这个不变量在任何分支上都成立。
		event.cancelWithResult(InteractionResult.SUCCESS);
	}

	// ------------------------------------------------------------------
	// 入口 2：右击空气 —— 按玩家新要求「什么都不做」，因此整条逻辑已停用
	// ------------------------------------------------------------------

	/*
	 * 上一版这里有一个 PlayerInteractEvent.RightClickItem 处理器，把「对准空气右击」
	 * 也接管成生成实体（沿视线做方块射线检测，命中/未命中各有一个落点）。
	 * 新要求是「右击空气什么都不做」，所以那个处理器整个删掉了。
	 *
	 * 现在「手持旋风发射器 + 右击空气」完全没人接管，原版走的是
	 * Item#use → 对普通 Item 返回 PASS，什么也不会发生（方块已经删除了，更不会摆方块）。
	 * 「潜行 + 右击实体 = 转向」走的是 Entity#interact，与本类无关，保持原样；
	 * 「镐子类物品左键（攻击）= 回收」走的是 AttackEntityEvent
	 * （见 {@code WhirlwindLauncherRetract}），同样与本类无关。
	 *
	 * 如果以后想把「右击空气也生成」恢复回来，需要做两件事（就是上一版的内容）：
	 *   1. 重新加回 PlayerInteractEvent.RightClickItem 上的 @SubscribeEvent 处理器：
	 *      取 player.blockInteractionRange() 做一次 Level#clip(ClipContext.Block.OUTLINE)，
	 *      命中面相邻格 → 落点；未命中 → 玩家脚前 1 格；再交给 resolveSpawnPos + spawnLauncher。
	 *   2. 把下面被注释掉的 AIR_SPAWN_ENABLED 常量改回 true（保留它是为了让这个开关一眼可见）。
	 */
	// private static final boolean AIR_SPAWN_ENABLED = false;

	// ------------------------------------------------------------------
	// 位置
	// ------------------------------------------------------------------

	/**
	 * 决定实体最终生成在哪一格：
	 * <ol>
	 *   <li>{@code preferred}（= 被点顶面方块的上方那一格）可替换 → 就用它；</li>
	 *   <li>否则（上方被实心方块占了，例如点的是自己人脚下的地板而上面站着方块）→
	 *       在玩家脚前方 {@value #AIR_FALLBACK_FORWARD} 格找；</li>
	 *   <li>连那里都不可替换 → 返回 {@code null}，本次右键不生成实体（调用方仍然会取消原版交互，
	 *       宁可什么都不发生，也不要卡在方块里、更不能把方块摆下去）。</li>
	 * </ol>
	 *
	 * <p>「可替换」用 {@code BlockState#canBeReplaced()}（空气、草、雪层、水等）。
	 * 不额外放宽到「没有碰撞形状」是有意的：流体/火把之类也不该被实体塞进去。
	 */
	private static BlockPos resolveSpawnPos(Level level, Player player, BlockPos preferred) {
		if (isFree(level, preferred)) {
			return preferred;
		}
		BlockPos ahead = player.blockPosition().relative(player.getDirection(), (int) AIR_FALLBACK_FORWARD);
		if (isFree(level, ahead)) {
			return ahead;
		}
		return null;
	}

	/** 该位置在边界内、且方块允许被替换。 */
	private static boolean isFree(Level level, BlockPos pos) {
		if (pos == null || !level.isInWorldBounds(pos)) {
			return false;
		}
		BlockState state = level.getBlockState(pos);
		return state.canBeReplaced();
	}

	/**
	 * 该格是不是「可覆盖方块」—— 也就是本单第 2 条里「点它就把自己换成旋风」的那一类。
	 *
	 * <h3>判据（逐条有源码依据，见 {@link #COVERABLE_INCLUDES_NO_COLLISION_ATTACHMENTS}）</h3>
	 * <pre>
	 *   ① state.canBeReplaced()
	 *      = BlockBehaviour.BlockStateBase#canBeReplaced() → this.replaceable（Properties.replaceable()）
	 *      ⇒ 空气 / 洞窟空气 / 虚空空气、草(short_grass) / 蕨 / 枯灌木、雪层、水、岩浆、火 …
	 *   ② 只有开了 COVERABLE_INCLUDES_NO_COLLISION_ATTACHMENTS 才继续看：
	 *      !state.isAir() && state.getCollisionShape(level, pos).isEmpty()
	 *        && state.getFluidState().isEmpty()
	 *      ⇒ 火把 / 铁轨 / 藤蔓 / 红石线 / 告示牌 …（玩家点名的「火把」落在这一条）
	 * </pre>
	 *
	 * <p>用「碰撞形状为空」而不是「{@code state.isAir()}」当放宽判据，是因为玩家真正在意的是
	 * 「这一格挡不挡路」；而排除流体（{@code getFluidState().isEmpty()}）是因为水/岩浆
	 * 已经由 ① 覆盖，重复判断没有意义、还会把「含水方块」也算进来。
	 */
	private static boolean isCoverable(Level level, BlockPos pos) {
		if (pos == null || !level.isInWorldBounds(pos)) {
			return false;
		}
		BlockState state = level.getBlockState(pos);
		if (state.canBeReplaced()) {
			return true;
		}
		if (!COVERABLE_INCLUDES_NO_COLLISION_ATTACHMENTS) {
			return false;
		}
		return !state.isAir()
				&& state.getCollisionShape(level, pos).isEmpty()
				&& state.getFluidState().isEmpty();
	}

	// ------------------------------------------------------------------
	// 生成 + 消耗
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本单第 2 条：在被点方块<b>自己那一格</b>上生成（先摧毁它 + 发破坏粒子）。</b>
	 *
	 * <p>执行顺序（每一步都为「不能破坏一半」服务）：
	 * <ol>
	 *   <li>服务端、世界边界、{@link #isCoverable} 三道前置检查；</li>
	 *   <li><b>占位区预检</b>（{@link #isOccupiedByLauncher}）：该格的 1.0×1.375 盒子若与场上任一
	 *       发射器相交 ⇒ <b>直接返回 false，方块一个字节都不动</b>（玩家要求「生成成功才扣物品」，
	 *       而这里更靠前一步：连方块都不该被白白摧毁）；</li>
	 *   <li>记下 {@code BlockState}，{@code level.destroyBlock(pos, DESTROYED_BLOCK_DROPS)}
	 *       —— 它就是「摧毁」：移除方块、发原版 2001 破坏事件（客户端那一份原版碎屑 + 破坏音效）、
	 *       按需掉落；</li>
	 *   <li>再显式 {@code sendParticles(BlockParticleOption(ParticleTypes.BLOCK, state), ...)}
	 *       一小份（见 {@link #DESTROY_PARTICLE_COUNT}），让服务端这一侧也有可量的粒子凭据；</li>
	 *   <li>在<b>这一格的网格坐标</b> {@code (x+0.5, y, z+0.5)} 生成实体（{@code createAt}
	 *       本来就是这么摆的）；</li>
	 *   <li>{@code addFreshEntity} 失败时<b>把方块放回去</b>（{@code setBlockAndUpdate}）并返回
	 *       false —— 否则会出现「方块没了、旋风也没生成」；</li>
	 *   <li>{@link WhirlwindLauncherEntity#ensureGridAligned()}：检查是否已经对齐网格
	 *       （{@code x = blockX+0.5}、{@code z = blockZ+0.5}、{@code y = 该格地面高度}），
	 *       没对齐就走<b>现有的</b> {@code startAlign}/{@code tickAlign} 移步收敛（不写第二套）。</li>
	 * </ol>
	 *
	 * @return 是否真的「摧毁 + 生成」成功（false 时方块必须还在原位）
	 */
	private static boolean spawnByReplacingBlock(Level level, Player player, ItemStack held, BlockPos pos) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return false;
		}
		if (pos == null || !level.isInWorldBounds(pos) || !isCoverable(level, pos)) {
			return false;
		}
		// ★ 先查占位，再动方块：顺序反过来的话，占位时会「方块被摧毁、东西没生成」。
		if (isOccupiedByLauncher(serverLevel, pos)) {
			return false;
		}
		BlockState destroyed = level.getBlockState(pos);
		// ★ 「摧毁」= 原版 Level#destroyBlock（内部 removeBlock + levelEvent(2001) 破坏粒子/音效）
		level.destroyBlock(pos, DESTROYED_BLOCK_DROPS);
		// ★ 服务端这一份显式方块破坏粒子（见 DESTROY_PARTICLE_COUNT：
		//   原版 2001 那一份已经是「BLOCK + 该方块状态」，这里再补一小份，保证可量、可兜底）
		if (DESTROY_PARTICLE_COUNT > 0) {
			serverLevel.sendParticles(
					new net.minecraft.core.particles.BlockParticleOption(
							net.minecraft.core.particles.ParticleTypes.BLOCK, destroyed),
					pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
					DESTROY_PARTICLE_COUNT,
					DESTROY_PARTICLE_SPREAD, DESTROY_PARTICLE_SPREAD, DESTROY_PARTICLE_SPREAD,
					DESTROY_PARTICLE_SPEED);
		}
		// 一行 INFO：把「摧毁了什么、掉不掉落、发了几个粒子、生成在哪一格」记下来。
		// 它同时是自检与玩家排查的凭据（「在草上右键到底发生了什么」）。
		full_funny.FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] place-by-replace: destroyed={} at=({}, {}, {}) drops={} "
						+ "particles={} (BlockParticleOption/BLOCK) spawn=({}, {}, {}) coverable={}",
				destroyed, pos.getX(), pos.getY(), pos.getZ(), DESTROYED_BLOCK_DROPS,
				DESTROY_PARTICLE_COUNT,
				String.format("%.4f", pos.getX() + 0.5D), pos.getY(),
				String.format("%.4f", pos.getZ() + 0.5D),
				destroyed.canBeReplaced() ? "canBeReplaced" : "no-collision-attachment");

		WhirlwindLauncherEntity launcher = WhirlwindLauncherEntity.createAt(
				serverLevel, pos.getX(), pos.getY(), pos.getZ(), WhirlwindLauncherEntity.DEFAULT_FACING);
		// ★ 玩家要求：物品带走的状态（朝向 / 轮廓色 / 绑定关系）在这里原样恢复
		//   （只在「手里那个物品带着数据」时有动作，普通 /give 出来的物品没有数据 ⇒ 什么都不做）
		WhirlwindLauncherEntity.readStateFromItem(launcher, held);
		// ★ 本轮新增：带绑定属性放置 ⇒ 旧的那台立刻解绑（见 unbindPreviousOwner）
		unbindPreviousOwner(launcher);
		if (!serverLevel.addFreshEntity(launcher)) {
			// ★ 回滚：方块已经没了，必须放回去（这是「摧毁 + 生成」这个原子操作的最后一层保护）
			level.setBlockAndUpdate(pos, destroyed);
			return false;
		}
		// ★ 网格对齐检查（复用现有 startAlign/tickAlign：只有真的没对齐时才会进入对齐状态）
		launcher.ensureGridAligned();
		// 生成反馈：风弹爆炸音（音高 1、声量 2；粒子已按玩家要求去掉）。两条生成路径共用这一份。
		playSpawnFeedback(serverLevel, pos);
		if (!player.hasInfiniteMaterials()) {
			held.shrink(1);
		}
		return true;
	}

	/**
	 * <b>★ 本轮新增：带绑定属性放置时，把该主人名下「旧的那台」立刻解绑。</b>
	 *
	 * <p>玩家原话：「<i>保存绑定属性放置时，旧的绑定旋风发射器会直接解绑</i>」。
	 *
	 * <p>为什么放在 {@code addFreshEntity} <b>之前</b>：此刻新实体还不在世界里，
	 * {@link WhirlwindLauncherBind#unbindBoundTo} 的「排除自己」只需要按引用比较，
	 * 不会出现「刚加进去就把自己解绑了」的竞争。
	 *
	 * <p>为什么两条生成路径都要调：玩家手里的物品不管落在「可覆盖方块那一格」还是
	 * 「被点方块的上面那一格」，绑定规则必须是同一条（两条路共用同一个入口）。
	 *
	 * <p>物品没带绑定（{@code /give} 出来的普通发射器）时 {@code getOwnerUUID() == null}，
	 * 这里直接返回，一次世界扫描都不做。
	 */
	public static void unbindPreviousOwner(WhirlwindLauncherEntity fresh) {
		java.util.UUID ownerId = fresh.getOwnerUUID();
		if (ownerId == null) {
			return;
		}
		WhirlwindLauncherBind.unbindBoundTo(ownerId, fresh, "放置了带绑定属性的新发射器");
	}

	/**
	 * 该格的 1.0 × 1.375 碰撞箱是否与场上已有的发射器相交（占位保护）。
	 *
	 * <p>抽成一个方法是为了让「摧毁 + 生成」那条路与常规放置那条路<b>共用同一份</b>判据
	 * （改动前这段是内联在 {@link #spawnLauncher} 里的，第 2 条要求「不写第二套」）。
	 */
	private static boolean isOccupiedByLauncher(ServerLevel serverLevel, BlockPos pos) {
		net.minecraft.world.phys.AABB spawnBox = new net.minecraft.world.phys.AABB(
				pos.getX(), pos.getY(), pos.getZ(),
				pos.getX() + 1.0D, pos.getY() + 1.375D, pos.getZ() + 1.0D);
		return !serverLevel.getEntitiesOfClass(WhirlwindLauncherEntity.class, spawnBox).isEmpty();
	}

	/**
	 * 【生成反馈】实体<b>成功生成</b>时，在原地播一次风弹爆炸音
	 * （{@code SoundEvents.WIND_CHARGE_BURST} = {@code entity.wind_charge.wind_burst}，
	 * 音高 {@value #SPAWN_SOUND_PITCH}、声量 {@value #SPAWN_SOUND_VOLUME}）。
	 *
	 * <p><b>★ 本单改动：粒子没了。</b>玩家后来要求「去掉放置旋风发射器时生成的粒子」——
	 * 原来这里还发 1 个 {@code ParticleTypes.GUST_EMITTER_LARGE}（扩散 0，落在方格正中），
	 * 现已删除。要恢复就在本方法里加回那句 {@code serverLevel.sendParticles(...)}。
	 *
	 * <p><b>只在服务端调用</b>（{@link #spawnByReplacingBlock} / {@link #spawnLauncher} 的
	 * {@code instanceof ServerLevel} 分支里）：由 {@code Level#playSound} 按距离广播给附近玩家，
	 * 两端各播一次的问题不会出现。
	 *
	 * <p><b>两条生成路径共用这一份</b>：不管玩家点的是「可覆盖方块」（走摧毁+生成）还是普通方块的顶面
	 * （走常规放置），生成反馈完全一致 —— 免得以后改一处、漏一处。
	 *
	 * <p>音源取方格<b>正中心</b>（{@code +0.5}）：实体原点在方格底面中心，声源抬到格子中间才和
	 * 实体身位对齐。
	 */
	private static void playSpawnFeedback(ServerLevel serverLevel, BlockPos pos) {
		serverLevel.playSound(null,
				pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
				SoundEvents.WIND_CHARGE_BURST, SoundSource.BLOCKS,
				SPAWN_SOUND_VOLUME, SPAWN_SOUND_PITCH);
	}

	/**
	 * 真正把实体放进世界、播音效、按需消耗物品。
	 *
	 * <p>初始朝向沿用 {@link WhirlwindLauncherEntity#createAt(Level, int, int, int, Direction)}：
	 * 默认朝向 = 上（Direction.UP）：喷嘴默认朝上。
	 *
	 * @return 是否真的生成了（false = 没生成。注意调用方<b>仍然</b>会取消原版交互，
	 *         因为「右键不摆方块」比「这次一定要生成成功」更重要）
	 */
	private static boolean spawnLauncher(Level level, Player player, ItemStack held, BlockPos spawnPos) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return false;
		}
		if (!level.isInWorldBounds(spawnPos) || !level.getBlockState(spawnPos).canBeReplaced()) {
			return false;
		}

		// ★ 占位区预检（玩家要求「生成成功才扣」）：目标格的 1x2 碰撞箱若与场上任一发射器相交，
		//   直接返回 false —— 既不生成实体、也不扣物品、也不播声音。
		if (isOccupiedByLauncher(serverLevel, spawnPos)) {
			return false;
		}
		WhirlwindLauncherEntity launcher = WhirlwindLauncherEntity.createAt(
				serverLevel, spawnPos.getX(), spawnPos.getY(), spawnPos.getZ(), WhirlwindLauncherEntity.DEFAULT_FACING);
		// ★ 玩家要求：物品带走的状态（朝向 / 轮廓色 / 绑定关系）在这里原样恢复
		//   （只在「手里那个物品带着数据」时有动作，普通 /give 出来的物品没有数据 ⇒ 什么都不做）
		WhirlwindLauncherEntity.readStateFromItem(launcher, held);
		// ★ 本轮新增：带绑定属性放置 ⇒ 旧的那台立刻解绑（见 unbindPreviousOwner）
		unbindPreviousOwner(launcher);
		// ★ 只有真正加进世界才继续：addFreshEntity 返回 false（被 EntityJoinLevelEvent 取消）时
		//   不播声音、不扣物品。
		if (!serverLevel.addFreshEntity(launcher)) {
			return false;
		}
		// ★ 本单第 2 条：常规放置这条路也要过一遍「是否对齐网格」的检查（两处共用一个入口）
		launcher.ensureGridAligned();

		// 生成反馈：风弹爆炸音（音高 1、声量 2；粒子已按玩家要求去掉）。两条生成路径共用这一份。
		playSpawnFeedback(serverLevel, spawnPos);

		// 创造模式不消耗物品
		if (!player.hasInfiniteMaterials()) {
			held.shrink(1);
		}
		return true;
	}

	// ------------------------------------------------------------------
	// 说明：方块已经删除，这里没有「双保险」了
	// ------------------------------------------------------------------

	/*
	 * 方块时代这里还提过一次「双保险」：即使事件被取消，别人也可能通过自动放置 / 结构生成把
	 * full_funny:whirlwind_launcher 方块摆下来，所以当时把 WhirlwindLauncherBlock#getStateForPlacement
	 * 改成永远返回 null。
	 *
	 * 现在那个方块<b>已经彻底删除</b>（方块类 / 方块实体 / 方块模型 / blockstate / 掉落表 /
	 * mineable 标签项全没了，注册也移除了），所以这一条防线连同方块一起消失了 ——
	 * 世界里根本不存在这个方块，也就不可能被摆下来。发射器的唯一形态就是本类生成的实体。
	 *
	 * 本类不监听 BLOCK / ITEM_AFTER_BLOCK 阶段：既然 ITEM_BEFORE_BLOCK 已经取消，
	 * 那两个阶段在右键路径上根本不会到达；在那里再取消一遍只会让代码更难读，
	 * 而且在 ITEM_AFTER_BLOCK 阶段取消后，调用方拿到的 InteractionResult
	 * 会变成 ItemStack.useOn 的返回值，语义和这里的「本次右键已处理完」并不相同。
	 *
	 * 另外本类只在主手、且手里拿的是「旋风发射器」时才介入：
	 * 手里是别的物品、副手、空手右键都完全不受影响。
	 */
}
