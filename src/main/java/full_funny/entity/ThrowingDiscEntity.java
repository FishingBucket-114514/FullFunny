package full_funny.entity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;
import full_funny.init.FullFunnyModMobEffects;
import full_funny.init.FullFunnyModSounds;
import full_funny.mixin.MobEffectInstanceDurationMixin;
import full_funny.item.ThrowingDiscItem;
import full_funny.util.CreativeOwner;
import full_funny.util.DiscDamageSource;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscFireInteraction;
import full_funny.util.DiscMining;
import full_funny.util.DiscProjectileRules;
import full_funny.util.DiscSmashAdvancements;
import full_funny.util.DiscReach;
import full_funny.util.EnderDiscTraits;
import full_funny.util.HeavyDiscReference;
import full_funny.util.SculkDiscTraits;

/**
 * 「飞盘」实体。
 *
 * <p>机制按 Minecraft Wiki 的 Throwing Disc：
 * <ol>
 *   <li><b>无重力直线飞行</b> —— 没有 {@code applyGravity()}，速度全程恒定；</li>
 *   <li><b>穿透攻击</b> —— 沿途每一个可命中的生物都吃一次伤害 + 击退，飞盘不停；
 *       同一次「去程 / 回程 / 每一段反弹」里每个生物只结算一次（{@link #hitEntityIds}）；</li>
 *   <li><b>击碎饰纹陶罐</b> —— 命中陶罐时直接走原版
 *       {@link net.minecraft.world.level.block.state.BlockState#onProjectileHit}（陶罐自己的
 *       {@code DecoratedPotBlock#onProjectileHit} 会 {@code destroyBlock}），飞盘继续飞；</li>
 *   <li><b>硬表面反弹</b> —— 撞到会挡人的方块时按命中面法线反射，每次反弹速度 ×1.18、
 *       留空时间延长，并在反弹瞬间清空命中表（所以反弹后可以再次打到同一批生物）；
 *       弹射次数由材质上限（{@link #ricochetLimitFor(ItemStack)}）封顶，用完就回手；</li>
 *   <li><b>回旋返回</b> —— 去程飞满 {@link #maxFlightTicks} 刻后转入回程，每刻朝投掷者眼睛
 *       加速飞行；贴到 {@link #RETURN_CATCH_RADIUS} 格内（几乎贴着玩家胸口）才交还物品，
 *       按「主手空 → 主手 / 副手空 → 副手 / 双手都占 → 背包空位 / 背包也满 → 掉在脚下」的优先级回收。</li>
 *   <li><b>磨损</b> —— 投掷时扣 1 点、<b>砸中生物</b>扣 1 点；<b>撞方块反弹不再扣耐久</b>
 *       （玩家要求）。飞行中耐久归零就直接碎在半空，不会再回到手里。</li>
 *   <li><b>盾牌挡下</b> —— 命中「盾面」（对方正在举盾且从正面来）时，普通飞盘
 *       <b>直接变成掉落物</b>掉在地上，既不回手、也不再造成伤害；<b>带忠诚</b>的飞盘
 *       则不掉在地上，立刻转入回程回收（重盘绕过举盾，走不到这条分支）。</li>
 * </ol>
 *
 * <p><b>客户端平滑：</b>飞盘每刻移动 1 格以上，如果让原版「收到位置包→直接 setPos」，
 * 屏幕上就是每刻跳一大段的瞬移。这里挂了一个 {@link InterpolationHandler}（与钓鱼竿浮标同一套），
 * 位置包会变成 3 刻插值目标，客户端每刻只走 1/3，渲染再用 {@code partialTick} 在旧位置与新位置
 * 之间插值，看起来就是连续飞行。
 *
 * <p><b>为什么直接继承 {@link Projectile} 而不是 {@code AbstractArrow}：</b>
 * 箭的整套逻辑（重力、{(@code onHitEntity} 后停下、插在方块上、可拾取、药箭/着火……）
 * 几乎每一条都和「穿透 + 反弹 + 回旋」相反，改起来要覆盖掉一大半；这里只借用
 * {@code Projectile} 的主人记录、{@code shootFromRotation} 与命中过滤。
 *
 * <p><b>客户端只负责画</b>：{@link #tick()} 在客户端直接返回，位置完全由服务端每刻的
 * 位置包驱动（{@code updateInterval(1)}），渲染器只用同步下来的 {@link #getDiscStack()}。
 */
public class ThrowingDiscEntity extends Projectile {

	/** 出手速度（格 / 刻）。Wiki 说飞盘射程不算远，约 1.15 × 20 = 23 格。 */
	public static final float LAUNCH_SPEED = 1.15F;

	/**
	 * 回程基础速度（格 / 刻）—— <b>1 格/刻 = 20 格/秒</b>。
	 *
	 * <p>玩家步行 4.317 格/秒（0.216 格/刻），疾跑 5.612 格/秒（0.281 格/刻）。
	 * 这里 1.65 已经是疾跑的 6 倍，但玩家仍反馈「收回还没我走路快」—— 那不是基础速度的问题，
	 * 是末段收敛算法把速度压到了主人自己的移动速度上（见 {@code currentVelocity()} 里的
	 * {@code closing} 注释）。修完那个 bug 之后这里再上调一档到 2.0（40 格/秒，
	 * 约 7 倍疾跑），收回会明显更"啪"一下贴回来。
	 */
	private static final double RETURN_SPEED = 2.0D;

	/** 回程时按距离额外加速的上限（格 / 刻）。 */
	private static final double RETURN_HOME_BONUS = 0.8D;

	/**
	 * <b>砸中生物后回手</b>的额外提速（格 / 刻）。
	 *
	 * <p>玩家要求「提升击中生物后返回手中的飞行速度」：只加在「真的砸到一只生物」
	 * 这条回手路径上，超时 / 撞地 / 风爆空砸那几条回手不变 —— 免得没事也飞得飞快。
	 * 基础 2.0 + 这 1.2 = 3.2 格/刻（64 格/秒），再叠加动能附魔与距离加成。
	 */
	private static final double RETURN_AFTER_HIT_BONUS = 1.2D;

	/** 反弹后的最高速度（格 / 刻）。 */
	private static final double MAX_SPEED = 2.6D;

	/** 每次反弹的速度倍率。 */
	private static final double RICOCHET_SPEED_FACTOR = 1.18D;

	/**
	 * 每次硬表面反弹额外消耗的寿命刻数（玩家要求：弹墙也算飞行寿命）。
	 *
	 * <p>飞行刻数已经改成「延长」而不是消耗（见 {@link #RICOCHET_EXTRA_TICKS}），
	 * 但总寿命仍要计入 —— 否则在墙角反复弹可以一直存活。
	 */
	private static final int RICOCHET_LIFE_COST = 4;

	/**
	 * 生物弹射后的「追下一只」宽限刻数。
	 *
	 * <p>弹向下一只生物时，前方大概率是空地 —— 而 {@code noObstacleAhead()} 那条
	 * 「前方没有方块就提前回程」的智能回收会当场生效，飞盘刚弹一下就掉头回手，
	 * 看起来就是<b>「不能在生物之间弹射」</b>。这段宽限期内跳过那条判定，
	 * 让飞盘先飞到下一只身上；宽限结束后若仍什么都没撞到才正常回程。
	 */
	private static final int RICOCHET_GRACE_TICKS = 14;

	/** 生物弹射：在命中点周围这么远（格）内找「下一只」接着弹。寻猎每级再加 1 格，见 {@link #entityRicochetRadius()}。 */
	private static final double ENTITY_RICOCHET_RADIUS = 4.0D;

	/**
	 * 生物弹射方向向上抬起的比例，让弹道有一点弧线、不贴着地面刮。
	 *
	 * <p>（「生物之间最多弹几次」不再单独封顶，统一由材质上限
	 * {@link #ricochetLimitFor(ItemStack)} 控制，撞方块与生物弹射共用同一个计数。）
	 */
	private static final double ENTITY_RICOCHET_LIFT = 0.18D;

	/** 命中成立后给目标的最低受击无敌刻数（1 秒，与原版近战 / 环绕盘一致）。 */
	private static final int HIT_INVULNERABLE_TICKS = 20;

	/** 去程默认留空时间（刻）。 */
	private static final int DEFAULT_FLIGHT_TICKS = 22;

	/**
	 * 单次弹射（方块或生物）<b>延长</b>的去程留空时间（刻）。
	 *
	 * <p>玩家要求：「在方块、生物之间弹射会适当延长飞盘的返回时长」。
	 * 每次弹射都把去程预算加长一点，让飞盘有时间在生物之间多弹一手再回手。
	 * 弹射次数由<b>材质上限</b>封顶（{@link #ricochetLimitFor(ItemStack)}：金 8 / 下界合金·重盘 5 /
	 * 钻石·幽匿 4 / 铁 3 / 铜 2），不会无限续命；总寿命也照常扣（{@link #RICOCHET_LIFE_COST}）。
	 */
	private static final int RICOCHET_EXTRA_TICKS = 5;

	/**
	 * <b>去程固定时长（刻）</b>：从出手到开始回程，所有材质都一样。
	 *
	 * <p>玩家要求「未击中目标时往返全程都是同样的时间」，所以去程不再按
	 * 材质射程 / 反弹次数延长。
	 */
	public static final int FLIGHT_PHASE_TICKS = 24;

	/**
	 * <b>回程固定时长（刻）</b>：从转入回程到回到主人身边。
	 *
	 * <p>回程速度由「剩余距离 ÷ 剩余刻数」实时算出，所以不管在多远掉头，
	 * 都会恰好用掉这么多刻 —— 与 {@link #FLIGHT_PHASE_TICKS} 相加即为恒定的往返总时长。
	 */
	public static final int RETURN_PHASE_TICKS = 18;

	/**
	 * 每次弹射（方块或生物）额外延长的<b>回程</b>刻数（玩家要求）。
	 *
	 * <p>回程速度按「剩余距离 ÷ 剩余刻数」反推，所以加长回程 ⇒ 回得稍慢一点，
	 * 弹射越多、回程越从容，不会出现「弹了两下就啪一下贴回手里」的突兀感。
	 */
	private static final int BOUNCE_RETURN_EXTENSION = 2;

	/** 回程时长上限（刻）：弹得再多，回程也不会拖得太久。 */
	private static final int MAX_RETURN_PHASE_TICKS = RETURN_PHASE_TICKS + 20;

	/** 留空时间上限（刻）—— 防止无限反弹把实体永远留在世界里（原来 110 太宽松）。 */
	private static final int MAX_FLIGHT_TICKS = 55;

	/**
	 * 前方「还能不能撞到东西」的探测距离（格）。
	 *
	 * <p>每刻沿着飞行方向打一条射线：这段距离内没有任何方块 ⇒ 说明它正飞向空旷处，
	 * 再飞下去只会绕远路，于是立刻转入回程（智能回收）。
	 */
	private static final double EMPTY_AHEAD_DISTANCE = 6.0D;

	/**
	 * 撞墙反射后「顺手弹向附近生物」允许的最大偏角（28°，预先算好余弦）。
	 *
	 * <p>玩家要求：反射线不必严格和生物在一条线上，在 28° 锥内就朝它修正方向。
	 * 28° 是手感与强度的折中 —— 明显比像素级对齐宽容，又远小于自动索敌，
	 * 不会让飞盘追到身后的怪。
	 */
	private static final double RICOCHET_ASSIST_COS = Math.cos(Math.toRadians(28.0D));

	/**
	 * 「实在找不到目标才回收」——回收判定前主动找生物时的<b>初始扇形张角</b>（度）。
	 *
	 * <p>{@value #SEEK_CONE_BASE_DEGREES}° 即全向（半角 180°），正前 / 两侧 / 正后全都纳入；
	 * 弹力每级的 +{@value #SEEK_CONE_PER_ELASTIC}° 已被 360° 封顶（不再有实际变化），见
	 * {@link #seekConeCos()}。玩家要求把角度直接拉满，不再用 225° 的扇形限制。
	 */
	private static final double SEEK_CONE_BASE_DEGREES = 360.0D;
	private static final double SEEK_CONE_PER_ELASTIC = 22.5D;

	/**
	 * 主动寻向半径的<b>材质阶梯</b>（格）—— 玩家指定：铜 6 / 铁·末影 8 / 钻石 10 /
	 * 下界合金·重盘 12 / 金 16，见 {@link #seekRadiusForMaterial(ItemStack)}。
	 * 寻猎另给 {@code 0.5 + n} 格增幅（n = 寻猎等级），见 {@link #seekHuntingBonus()}。
	 * 弹力不再影响半径，只加反弹次数（见 {@link #maxRicochets()}）。
	 */
	private static final double SEEK_RADIUS_COPPER = 6.0D;
	private static final double SEEK_RADIUS_IRON = 8.0D;
	private static final double SEEK_RADIUS_DIAMOND = 10.0D;
	private static final double SEEK_RADIUS_NETHERITE = 12.0D;
	private static final double SEEK_RADIUS_GOLD = 16.0D;
	/** 寻猎对主动寻向半径的增幅常数：{@code 0.5 + n}（n = 寻猎等级）。 */
	private static final double SEEK_RADIUS_HUNTING_BASE = 0.5D;

	/**
	 * 「拐角来回弹」防抖：弹墙点落在上一次 / 上上次弹点这么近（格）就视为原地打转。
	 * 记录最近两次是为了同时抓住「同点弹 A→A」和「两面墙交替弹 A→B→A」两种卡法 ——
	 * 后者两次弹点可能相距大于此半径，但隔一次会回到原处（靠近 prev）。
	 */
	private static final double CORNER_BOUNCE_RADIUS = 1.5D;
	/** 连续这么多次弹墙都挤在同一小片区域 ⇒ 判定卡住，停止弹射转回收（别白耗次数）。 */
	private static final int CORNER_BOUNCE_LIMIT = 3;

	/** 实体总寿命（刻）。超过就掉在地上，避免「主人掉线 / 传送走了」时永远追不上。 */
	private static final int MAX_LIFE = 240;

	/**
	 * <b>一枚飞盘这一趟能弹射多少次</b>（撞方块 + 生物弹射合计）—— 材质决定，见
	 * {@link #ricochetLimitFor(net.minecraft.world.item.ItemStack)}：
	 * <ul>
	 *   <li>金 8（最弹）、下界合金 / 重盘 5、钻石 / 幽匿 4、铁 3、铜 2；</li>
	 *   <li>其它（/summon 出来的无名飞盘等）按 {@value #DEFAULT_RICOCHETS} 处理。</li>
	 * </ul>
	 *
	 * <p>用尽之后不再改航向，直接转入回程 —— 这也顺带解决了「在墙角无限弹射」的老问题。
	 */
	private static final int DEFAULT_RICOCHETS = 4;

	/**
	 * <b>回程</b>中撞墙多少次（且已经明显超时）就判定「绕不回去了」⇒ 直接收手。
	 *
	 * <p>玩家报的 bug：在犄角旮旯里扔盘，飞盘会一直弹、始终不回手，最后连物品都找不到。
	 * 根因见 {@link #bounce}：回程靠 {@link #pickClearHeading} 绕墙角，可<b>四面全堵</b>时
	 * 它只会返回「往上爬」；一格高的缝里向上也堵，于是每刻撞墙 → 反弹 → 再对准墙 →
	 * 再反弹，位置一直在变（{@link #trackStuck} 的「没动」判据抓不到），
	 * 一直拖到寿命兜底把物品掉在封死的角落（捡不到、5 分钟后刷没）。
	 *
	 * <p>所以给回程再加一条「一直撞墙就认输」：撞够这么多次、而且已经超过正常回程时长，
	 * 直接走 {@link #beginCollect()} 把它吸进手里（这条动画不做碰撞，穿墙也能收）。
	 */
	private static final int MAX_RETURN_BOUNCES = 6;

	/**
	 * <b>回程看门狗</b>：连续这么多刻「离主人的距离没有任何改善」就判定绕不回去，直接收手。
	 *
	 * <p>为什么需要它（存档实体数据实证）：
	 * <pre>
	 *   Returning=1, Ricochets=59, Motion=[174.6, -222.5, 33.0]
	 * </pre>
	 * 飞盘在回程里每刻想走的步长是「剩余距离 ÷ 剩余刻数」—— 当 {@code returnTicks} 已经超过
	 * {@code returnPhaseTicks} 时，剩余刻数被钳到 1，步长直接等于<b>整段距离</b>（这里 285 格）。
	 * 可 {@code clipIncludingBorder} 只能走到第一堵墙，于是「每刻朝反方向撞墙 → 反弹 → 再撞」，
	 * 位置每刻都变、{@link #trackStuck} 的「没动」判据抓不到；而每次反弹都会把
	 * {@code homingDelay} 重置成 7 刻，{@code returnTicks} 又只在没有 delay 时才自增
	 * ⇒ {@code returnTicks > returnPhaseTicks + 10} 永远不成立，{@link #MAX_RETURN_BOUNCES}
	 * 那条「撞够次数就认输」也永远进不去 —— 飞盘就这么卡在墙角反复弹到天荒地老。
	 *
	 * <p>所以换一个<b>不依赖速度、不依赖反弹次数、只看「有没有靠近主人」</b>的判据。
	 */
	private static final int RETURN_STALL_LIMIT = 60;

	/** 上面的快速版：回程撞墙够多次且停滞这么久就直接收（角落里的经典场景，不用等满 60 刻）。 */
	private static final int RETURN_BOUNCE_STALL_TICKS = 20;

	/**
	 * 回程单刻最大步长（格/刻）。
	 *
	 * <p>极远时 {@code chase = 剩余距离 / 剩余刻数} 会算出几百格/刻的荒唐速度（存档里实测 285），
	 * 一步就直接顶到墙上、反弹再顶，等于原地抽搐。钳到一个上限后，远距离回程变成「多飞几刻」，
	 * 而不是「一帧跨半张地图」，反弹几何也正常了。
	 */
	private static final double MAX_HOMING_STEP = 8.0D;

	/**
	 * 实体<b>绝对</b>寿命（刻）：不管处于什么状态（风爆连砸、回程弹墙、捡起动画…），
	 * 超过这个时间一定收手。{@link #MAX_LIFE} 在风爆段是冻结的，所以另开一个真正的墙钟。
	 */
	private static final int MAX_AGE_TICKS = MAX_LIFE * 4;

	/** 重盘式寻路的留空上限（刻）：弹射延长不能无限累加（旧代码只有普通盘有上限）。 */
	private static final int MAX_HEAVY_FLIGHT_TICKS = MAX_LIFE / 2;

	/** 回程撞墙反弹后，暂停归位多少刻（让反弹看得出来，然后继续回家）。 */
	private static final int HOMING_DELAY_TICKS = 7;

	/** 回程转向平滑系数（0 = 完全沿用旧方向，1 = 立刻对准目标）。 */
	private static final double HOMING_TURN_SMOOTHING = 0.45D;

	/**
	 * 回程「近身直取」半径（格）：进入这个距离后不再做转向平滑，直接对准主人胸口飞。
	 *
	 * <p>平滑是为了让远距离掉头别像瞬移，但 4 格内还平滑的话，飞盘会在玩家身侧
	 * 绕一段弧线、从背后贴上去 —— 玩家反馈的「有时会绕到玩家身后」。
	 */
	private static final double HOMING_DIRECT_RADIUS = 4.0D;

	/**
	 * 回程交还前的「捡起」动画时长（刻）。
	 *
	 * <p>玩家要求：回收完毕时要有捡起物品的动画。所以飞到主人身边后不立刻消失，
	 * 而是用这几刻一边缩小一边被吸进胸口，最后一刻才真正放回背包并播放拾取音效。
	 */
	public static final int COLLECT_ANIMATION_TICKS = 6;

	/**
	 * 交还距离（格）——飞盘离主人这么近时才真正"接住"。
	 *
	 * <p>原来是 1.4 格：回程飞到一格半外就凭空消失、直接进背包，看起来像半路被吸走。
	 * 现在收到 0.55 格（差不多贴到主人胸口），所以收回时飞盘是<b>真的飞到玩家身上</b>才消失。
	 *
	 * <p>为了不让它"一步跨过主人"，回程最后一段会把速度按剩余距离收敛
	 * （见 {@code currentVelocity()} 里的 {@code remaining}），所以缩小接取半径不会导致接不住。
	 */
	private static final double RETURN_CATCH_RADIUS = 0.55D;

	/** 贴着主人却一直绕不进去时的兜底计时（刻），见 {@code currentVelocity()}。 */
	private static final int NEAR_OWNER_TIMEOUT = 20;

	/** 距主人 1.5 格以内算"贴着"。 */
	private static final double NEAR_OWNER_RADIUS = 1.5D;

	// ------------------------------------------------------------------
	// 「重盘」式寻路：先朝上爬升，再俯冲砸下去，尽量满足重击条件
	// ------------------------------------------------------------------

	/** 爬升最短刻数。每次出手随机取一个爬升时长，所以「有时候」飞得高、「有时候」低。 */
	private static final int HEAVY_CLIMB_MIN_TICKS = 6;

	/** 爬升最长刻数。 */
	private static final int HEAVY_CLIMB_MAX_TICKS = 14;

	/** 爬升时每刻额外叠的向上速度（格 / 刻）。 */
	private static final double HEAVY_CLIMB_RISE = 0.55D;

	/** 重击门槛，与 {@code MaceItem.SMASH_ATTACK_FALL_THRESHOLD} 一致。 */
	private static final float SMASH_FALL_THRESHOLD = 1.5F;

	/**
	 * 重击相对重锤补平的 1 点伤害。
	 *
	 * <p>飞盘的三段式落差加成已经和原版重锤逐字一致，但同样摔落高度下实战伤害仍低 1 点
	 * （玩家反馈）。这里在重击结算时直接补 +1，让它与超新星巨锤持平。
	 */
	private static final float SMASH_DAMAGE_FLAT_BONUS = 1.0F;

	/** 爬升前向上探测的空间（格）：被天花板挡住就这一趟不朝上飞。 */
	private static final double HEAVY_HEADROOM = 1.5D;

	/**
	 * 重盘自动搜索目标的半径（格）<b>完全由「寻猎」附魔提供</b>，每级 +1 格。
	 *
	 * <p>玩家要求：「删去重盘重击追踪生物范围，现在它是附魔效果」。
	 * 所以没有寻猎时基础搜索半径为 <b>0</b> —— 重盘只追「出手时准星锁定的那只」（见
	 * {@link #lockedTarget}）；想让它顺手索敌，就得附寻猎。
	 *
	 * <p>「粘住」距离按追踪半径的 1.5 倍算，见 {@link #smashKeepDistance()}。
	 */
	private static final double HUNTING_RANGE_PER_LEVEL = 1.0D;

	/**
	 * 普通飞盘「寻猎」转向的平滑系数：每刻把航向朝目标掰这么多（0~1）。
	 *
	 * <p>取 {@value #HUNT_TURN_SMOOTHING} 而不是 1：直取会让飞行轨迹在目标间硬折，
	 * 看起来像瞬移；半格/刻的收敛既能及时咬住目标，又保留飞盘的弧线手感。
	 */
	private static final double HUNT_TURN_SMOOTHING = 0.5D;

	/**
	 * 寻猎转向的提前量（刻）：瞄「目标当前位置 + 速度 × 该值」，而不是它此刻站的地方。
	 *
	 * <p>追踪半径只有每级 1 格，飞盘每刻却能跑 1~2.6 格；只瞄当前位置时，横向移动的
	 * 目标会在飞盘拐过去之前就已经离开，看起来就是「靠近了也咬不住」。提前 {@value #HUNT_LEAD_TICKS}
	 * 刻正好补上这段滞后，静止目标完全不受影响。
	 */
	private static final double HUNT_LEAD_TICKS = 2.0D;

	/**
	 * <b>撞墙后寻猎跟踪窗口</b>的时长（刻）：撞墙那一刻起，允许在更大半径内继续追锁定目标。
	 *
	 * <p>根因：正常飞行的转向半径只有 {@code 0+n} 格（玩家定的「到生物附近才追踪」），
	 * 但飞盘撞墙后会被镜面反射改航向，而这一步的 28° 锥修正<b>不认锁定目标</b> ——
	 * 目标在墙侧后方、偏离反射线超过 28° 时，飞盘就直接弹飞了。
	 * 窗口只在<b>真的撞过墙</b>后开启，正常出手（一次墙都没碰）行为完全不变。
	 * 时长按「飞过一格障碍 + 拐回来」估，取 16 刻；窗口结束自动恢复原口径。
	 */
	private static final int HUNT_BOUNCE_BOOST_TICKS = 16;

	/**
	 * 跟踪窗口内允许的转向半径（格）：命名沿用 {@link #EMPTY_AHEAD_DISTANCE} 的障碍前瞻距离。
	 *
	 * <p>只在撞墙后的窗口内生效，且必须过 {@link #hasClearShot(LivingEntity)} ——
	 * 目标仍被墙挡住时不硬拐（那会贴着同一堵墙反复弹），继续按反射方向飞。
	 */
	private static final double HUNT_BOUNCE_RADIUS = 6.0D;

	/**
	 * 飞行「走廊」的水平半宽（格）。
	 *
	 * <p>旧判定用的是「与出手方向的夹角 &lt; ±49°」，在 20 格半径上这等于允许目标偏离飞行直线
	 * 最多 15 格 —— 屏幕边上、甚至贴着飞盘侧面掠过的怪都会被当成「路径上的目标」，
	 * 于是飞盘会突然掉头去追一只根本不在航路上的生物（玩家反馈的「乱追」）。
	 *
	 * <p>改成真正的走廊：目标<b>水平方向到出手直线的垂直距离</b>必须落在这个半宽内，
	 * 才认为它「在飞盘要走的路上」。目标自身的宽度会额外放宽（见 {@link #withinSmashPath}）。
	 */
	private static final double SMASH_PATH_CORRIDOR = 3.0D;

	/**
	 * 走廊<b>向上</b>的垂直容差（格）：航路上方 {@code 6} 格内的生物才算「顺路」。
	 *
	 * <p>重盘是「飞过去再往下砸」，目标比航路低一截完全正常，所以上下不对称：
	 * 上面只有这么多（比航路高的目标砸不着），下面见 {@link #SMASH_PATH_DIVE_DEPTH}。
	 */
	private static final double SMASH_PATH_VERTICAL = 6.0D;

	/**
	 * 走廊<b>向下</b>的最大检索深度（格，{@link #SMASH_PATH_VERTICAL} 只在「朝下扔」时才会用满）。
	 *
	 * <p>玩家要求「增加重盘向下检索生物下砸的高度范围」：原来上下都是 6 格，
	 * 从悬崖 / 高处飞过时，脚下 7 格以外的怪根本进不了候选，飞盘只能空砸地面。
	 *
	 * <p><b>但它不能无条件放宽</b>（玩家同时要求「不能让玩家意图朝向发射却向下砸怪」）：
	 * 平着往前扔时玩家要的是「沿路砸」，不是「一头扎进脚下 16 格的洞里」。
	 * 所以这个深度按<b>出手俯角</b>线性启用，见 {@link #diveIntentFactor()}：
	 * 平扔 / 上抛时仍是 {@link #SMASH_PATH_VERTICAL}，越往下瞄越接近本值。
	 */
	private static final double SMASH_PATH_DIVE_DEPTH = 16.0D;

	/**
	 * 出手俯角小于这个度数 = 「平扔 / 上抛」，完全不加宽向下检索。
	 *
	 * <p>留一点死区：玩家平视时鼠标常带 -3°~-8° 的自然下压，
	 * 那不是在说「我要往下砸」。
	 */
	private static final double SMASH_DIVE_INTENT_MIN_PITCH = 12.0D;

	/** 出手俯角到这个度数时，向下检索已经吃满 {@link #SMASH_PATH_DIVE_DEPTH}。 */
	private static final double SMASH_DIVE_INTENT_FULL_PITCH = 40.0D;

	/**
	 * 出手<b>仰角</b>到这个度数 = 玩家开始有「把重盘往上抛」的意图（过渡带起点）。
	 *
	 * <p>与 {@link #SMASH_DIVE_INTENT_MIN_PITCH}（下砸俯角闸门）对称：那个判断「低头要砸」，
	 * 这个判断「抬头要抛」。低于此角不上抛 —— 沿出手方向平飞。
	 */
	private static final double LOFT_INTENT_MIN_PITCH = 30.0D;

	/** 出手仰角到这个度数时，上抛强度吃满（爬升刻数按比例给到 100%）。 */
	private static final double LOFT_INTENT_FULL_PITCH = 45.0D;

	/**
	 * 朝下扔时，水平搜索半径额外放宽的格数。
	 *
	 * <p>平扔时水平门限就是寻猎半径（很窄），因为「顺路」是一条线；
	 * 朝下扔时「顺路」变成一根柱子，柱子的横截面应该比一条线宽一点，
	 * 否则玩家低头对着脚下 8 格的怪扔，反而因为水平差了 2 格而搜不到。
	 */
	private static final double SMASH_DIVE_COLUMN_EXTRA = 2.0D;

	/** 出手方向水平分量小于这个值 ⇒ 视为「几乎竖直」（正下 / 正上扔），走柱子判定。 */
	private static final double SMASH_STEEP_FLAT_LIMIT = 0.35D;

	/** 兜底搜索时跳过贴身的生物：出生点就在玩家眼睛前方，最近的「目标」往往是脚边的怪。 */
	private static final double SMASH_SEARCH_MIN_DISTANCE = 2.5D;

	/**
	 * 换目标的门槛：新候选必须比当前目标近到这个比例以内才换（0.7 = 近 30% 以上）。
	 *
	 * <p>没有这一层迟滞时，两只怪并排站在走廊里、距离又差不多，飞盘会每 2 刻在它们之间来回切，
	 * 而每次切换都会重置「爬升 / 俯冲」状态 ⇒ 原地抽搐、哪只都砸不到。
	 */
	private static final double SMASH_TARGET_SWITCH_RATIO = 0.7D;

	/**
	 * 悬停在目标头顶多高（格）。越高砸下去的重击加成越大，太高又会飞太久。
	 */
	private static final double SMASH_HOVER_HEIGHT = 2.4D;

	/** 水平进入这个半径（格）就算「已经到头顶」，开始垂直下砸。 */
	private static final double SMASH_DROP_RADIUS = 1.8D;

	/**
	 * 比目标悬停高度还高这么多格时，进入「高空斜向接近」（格），而不是按普通低空方式靠近。
	 *
	 * <p>玩家反馈「站在高空低头看生物，重盘却直接往脚下砸」：原来一超过这个高度差
	 * 就 {@code diving = true} 全速下坠，而俯冲的水平修正只有 0.45 格/刻、竖直却有
	 * 1.05 格/刻 —— 十几格高空出发时，飞盘还没飞到目标水平位置就已经掉到地面。
	 *
	 * <p>现在这一段只做「水平优先的缓降接近」：绝不继续爬高（尊重玩家的向下意图），
	 * 也绝不立刻全速下砸；等水平压到目标头顶后才垂直俯冲。落差基本完整保留，重击照旧。
	 */
	private static final double SMASH_SLANT_DIVE_ABOVE = 3.0D;

	/**
	 * 高空接近段把「剩余高度差 ÷ 飞到目标所需刻数」按这个比例转成缓降速度。
	 *
	 * <p>上限 {@link #HEAVY_CLIMB_RISE}：下降始终慢于水平飞行，所以视觉上是「飞过去」而不是
	 * 「砸下去」；同时不会把玩家辛苦攒的高空落差在接近段就掉光。
	 */
	private static final double HIGH_APPROACH_DESCENT_SCALE = 0.25D;

	/**
	 * 对着<b>方块</b>扔时，先飞到瞄准点正上方多高、再垂直砸落（格）。
	 *
	 * <p>比 {@link #SMASH_HOVER_HEIGHT} 高一点：砸生物是「从它头顶 +2.4 格」往下砸，
	 * 而砸方块没有生物身高帮忙，抬到 4 格才有「原地升起 → 重重砸下去」的观感，
	 * 落差也够过重击门槛（{@code SMASH_FALL_THRESHOLD = 1.5}）。
	 */
	private static final double AIM_HOVER_HEIGHT = 4.0D;

	/** 位置连续这么多刻没变 ⇒ 判定「卡住」，强制收手（见 {@link #trackStuck()}）。 */
	private static final int STUCK_LIMIT_TICKS = 5;

	/** 慢速僵死窗口（刻）：这么多刻内总共挪不到 {@link #STUCK_SLOW_RADIUS} 格就收手。 */
	private static final int STUCK_SLOW_TICKS = 20;

	/** 慢速僵死半径（格）：20 刻只挪 0.12 格，视觉上就是「卡住不动」。 */
	private static final double STUCK_SLOW_RADIUS = 0.12D;

	/** 俯冲每刻向下的速度（格 / 刻）。 */
	private static final double HEAVY_DIVE_SPEED = 1.05D;

	/** 重盘去程留空时间（刻）：比普通飞盘长，够「接近 → 爬升 → 俯冲」整套动作。 */
	private static final int HEAVY_FLIGHT_TICKS = 48;

	/**
	 * 这枚飞盘实际「能飞到」的距离（格）= 材质射程（{@link DiscReach}）+ 寻猎等级。
	 *
	 * <p>出手锁定、飞行中「目标跑远就解锁」的宽容半径、快捷栏射程指示器<b>共用</b>这一个口径，
	 * 保证「图标是满盘」和「扔出去真能锁住并追上」永远一致。
	 *
	 * <p>材质阶梯由玩家定（见 {@link DiscReach}）：铜 24 &lt; 铁 32 &lt; 钻石 = 幽匿 = 末影 40
	 * &lt; 下界合金 = 重盘 48 &lt; 金 64（最长）。寻猎每级再 +1 格，
	 * 并且是加在<b>被扔出那枚飞盘自己的</b>材质射程上 —— 普通飞盘借重盘的寻猎时也一样。
	 */
	public static double reachRange(ItemStack discStack, int huntingLevel) {
		return DiscReach.withHunting(DiscReach.of(discStack), huntingLevel);
	}

	/**
	 * 这一趟的有效射程（格）：材质射程 + 寻猎等级，就地按飞行中的物品栈算。
	 *
	 * <p>直接从 {@link #getDiscStack()} 读而不是缓存一个字段：飞盘本体可能在中途
	 * 被替换（幽匿计数同步会用 {@code copy()} 重设），缓存反而容易和真实物品脱节；
	 * 这只是一串 {@code ==} 比较，每 tick 一次的开销可以忽略。
	 */
	public double reach() {
		return reachRange(this.getDiscStack(), this.huntingLevel) * this.rangeScale;
	}

	/** 风爆每级把飞盘向上弹多高（格）——「向上弹射 8 × 等级 格」。 */
	private static final double WIND_BURST_RISE_PER_LEVEL = 8.0D;

	/**
	 * 风爆顶点「往下看」的横向半径（格）：柱子里有生物才继续下砸，没有就直接回手。
	 */
	private static final double WIND_PLUNGE_SCAN_RADIUS = 5.0D;

	/**
	 * 风爆顶点「往下看」的深度（格）：8 × 等级最高 24 格，这里留一倍余量。
	 */
	private static final double WIND_PLUNGE_SCAN_DEPTH = 48.0D;

	/**
	 * 抛物线「初速 → 最高点」的数值反推：每刻 {@code v ← v × 0.98 − 0.08}，
	 * 二分出「从地面以这个初速往上抛能到多高」，用来把「想弹 8 × 等级 格」换算成初速。
	 *
	 * <p>只跑 24 次循环，一次风爆触发才调用一次，开销可以忽略；
	 * 比写死一张近似表更不容易和实际积分公式对不上。
	 */
	private static double windLaunchSpeed(double height) {
		double low = 0.0D;
		double high = 4.0D;
		for (int i = 0; i < 24; i++) {
			double mid = (low + high) * 0.5D;
			if (windApexHeight(mid) < height) {
				low = mid;
			} else {
				high = mid;
			}
		}
		return (low + high) * 0.5D;
	}

	/** 给定竖直初速，按「v ← v × 0.98 − 0.08」推到速度归零，返回上升高度。 */
	private static double windApexHeight(double launchSpeed) {
		double v = launchSpeed;
		double height = 0.0D;
		while (v > 0.0D && height < 400.0D) {
			height += v;
			v = v * 0.98D - 0.08D;
		}
		return height;
	}

	/**
	 * 风爆下砸段（风爆带来的额外重击）允许水平追踪的最大距离（格）：
	 * {@code 1 + 寻猎等级 × (风爆等级 × 2)}。
	 *
	 * <p>玩家指定：寻猎和风爆等级越高，下砸段能横向追的范围越大；原来是写死的 3 格。
	 *
	 * <p><b>没有风爆就没有这段追踪</b>：风爆等级 ≤ 0 时返回 0，连常数项 1 都不生效，
	 * 保证「没风爆 → 没额外重击 → 没下砸水平追踪」。另外 {@code huntingLevel <= 0} 时
	 * {@link #windPlungeVelocity()} 已直接原地下砸，常数项也不会让无寻猎盘横移。
	 */
	private double windChaseRange() {
		if (this.windBurstPower <= 0) {
			return 0.0D;
		}
		return 1.0D + this.huntingLevel * (this.windBurstPower * 2.0D);
	}

	/**
	 * 同一枚飞盘一次出手最多触发几次风爆弹射。
	 *
	 * <p>风爆是<b>可连发</b>的：下砸途中每砸中一次生物，只要这一下攒到的落差仍然满足
	 * 原版重击门槛（{@link #SMASH_FALL_THRESHOLD}），就再被顶上去一次。这里留 8 只是
	 * 兜底 —— 防止在「一堆怪叠成柱子」这种极端场景下无限循环，永远不回到玩家手里。
	 */
	private static final int MAX_WIND_BURSTS = 8;

	/**
	 * 「先爬到目标头顶再砸」时，最多穿过目标多少个刻。
	 *
	 * <p>正常情况飞盘几刻就升到头顶了；这条只用来兜底 —— 比如目标顶着天花板、飞盘怎么都
	 * 升不上去，超过这个刻数就老老实实砸上去，别一直穿模。
	 */
	private static final int PASS_THROUGH_MAX_TICKS = 26;

	/** 同步给客户端的「这一枚飞盘是哪一件物品」（决定贴图与耐久条）。 */
	private static final EntityDataAccessor<ItemStack> DATA_DISC_STACK =
			SynchedEntityData.defineId(ThrowingDiscEntity.class, EntityDataSerializers.ITEM_STACK);

	/** 回收动画剩余刻数（同步给客户端，渲染器据此缩小飞盘）。 */
	private static final EntityDataAccessor<Integer> DATA_COLLECT_TICKS =
			SynchedEntityData.defineId(ThrowingDiscEntity.class, EntityDataSerializers.INT);

	/** 掷出时用的是哪只手（副手掷出的要回副手槽）。 */
	private InteractionHand throwHand = InteractionHand.MAIN_HAND;

	/**
	 * <b>掷出时那一格背包槽</b>（玩家回收时就还回这里）。
	 *
	 * <p>{@code -1} = 没有记录（发射器 / 生物 / 指令掷出，或旧存档）。
	 *
	 * <p>★ 为什么需要它：回收原来只看 {@code Inventory#getFreeSlot()}，而那返回的是
	 * <b>索引最小的空槽</b> ⇒ 不管从哪一格扔出去，收回来永远落在第一格
	 * （玩家报的「回收位置逻辑丢失，现在只会回到第一格」）。
	 * 记下出手槽位后就能「从哪格来、回哪格去」，那一格通常正是刚被腾空的原位置。
	 */
	private int sourceSlot = -1;

	/** 已飞行刻数（去程计时）。 */
	private int flightTicks;

	/** 本次去程允许飞行的刻数（反弹会加长）。 */
	private int maxFlightTicks = DEFAULT_FLIGHT_TICKS;

	/** 末影飞盘：是否已经执行过「跳过飞行、一次性结算全程」的处理。 */
	private boolean enderFlightDone;

	/**
	 * 本次飞行是否已经处理过「进入岩浆」（玩家要求，同一趟只结算一次）。
	 *
	 * <p>飞盘在岩浆海上空掠过时每刻都会命中流体，不装这道闸就会每刻扣耐久、
	 * 一两秒内直接磨碎 —— 玩家给的是「进入一次扣 1/2/2 点」而不是「泡在岩浆里持续烧」。
	 */
	private boolean lavaHandled;

	/** 末影飞盘「入水」是否已结算过（同一趟只扣一次耐久、只结束一次路径）。 */
	private boolean waterHandled;

	/**
	 * 原版岩浆对玩家的单次伤害（固定 4 点，难度不改这个数）。
	 * 玩家要求：飞入岩浆扣的耐久 = 这个值。
	 */
	private static final int VANILLA_LAVA_DAMAGE = 4;

	/** 飞盘在水下的速度倍率（玩家要求：水下变慢，手感与箭矢类似）。 */
	private static final double WATER_SPEED_FACTOR = 0.4D;

	/**
	 * 是否已经飞出过主人玩家碰撞箱（外扩 0.25 格，与长矛戳击同口径）。
	 *
	 * <p>出手点本身就在扩后的箱子里，不先「飞出去」再「飞回来」的话，
	 * 刚扔出去的第一刻就会被判成进入碰撞箱、当场收回。
	 */
	private boolean ownerBoxArmed;

	/** 总寿命计时。 */
	private int lifeTicks;

	/** 是否已进入回程。 */
	private boolean returning;

	/**
	 * 主人死亡那一刻记下的固定「返回地点」（眼睛高度附近）。
	 *
	 * <p>玩家要求：飞行途中主人死了，飞盘要先飞回这个点、<b>到站后才转成掉落物</b>，
	 * 而不是当场在半空掉下去。记录成固定点是因为死掉的主人不会再移动。
	 */
	private @Nullable Vec3 ownerDeathReturnPos;

	/**
	 * 发射器发射时的「回程目标」（玩家要求：发射器射出的飞盘最终试图回到发射器里）。
	 *
	 * <p>发射器没有实体主人，回程导航没有可追的目标 —— 用它记下发射器的方块坐标，
	 * 回程直接飞向那个点；到站后优先塞回发射器容器，塞不进去（被拆 / 满了）才掉在原地。
	 */
	private @Nullable BlockPos dispenserReturn;

	/**
	 * 射程倍率：玩家投掷 = 1.0；发射器发射 = 0.25（玩家要求「射程只有原射程 0.25 倍」）。
	 * 同时缩放 {@link #reach()} 与去程留空时间（见 {@code initHeavyMode}）。
	 */
	private double rangeScale = 1.0D;

	/**
	 * <b>旋风发射器</b>发射时的「回程目标」（玩家要求：旋风发射器也能像发射器那样射飞盘）。
	 *
	 * <p>它和发射器一样没有实体主人；区别是它是个<b>实体</b>而不是方块，所以这里记 UUID，
	 * 回程每刻按 id 找它、直接飞向它；到站后优先塞回它的弹药槽，发射器已经不在了才掉在原地。
	 */
	private @Nullable UUID launcherReturn;

	/** 发射器发射时设置回程目标（方块坐标）。 */
	public void setDispenserReturn(BlockPos pos) {
		this.dispenserReturn = pos;
	}

	/** 旋风发射器发射时设置回程目标（实体 UUID）。 */
	public void setLauncherReturn(java.util.UUID launcherId) {
		this.launcherReturn = launcherId;
	}

	/** 设置射程倍率（发射器用 0.25）。 */
	public void setRangeScale(double scale) {
		this.rangeScale = Math.max(0.05D, scale);
	}

	/** 反弹次数（影响击退强度与同步给渲染器的细节）。 */
	private int ricochets;

	/**
	 * 这一枚飞盘这一趟的<b>弹射上限</b>（材质决定），0 = 还没算过。
	 *
	 * <p>第一次用到时按手里的物品算一次就缓存下来：飞盘在飞行途中物品不会换，
	 * 每刻重新比较一遍物品没有意义（{@link #maxRicochets()}）。
	 */
	private int ricochetLimit;

	/**
	 * 这一趟已经在<b>生物之间</b>弹射过几次。
	 *
	 * <p>和 {@link #ricochets} 分开记：{@code ricochets} 是「撞到东西」的总次数
	 * （方块 + 生物，驱动击退强度、材质弹射上限与强制回程），这里只统计生物弹射
	 * （诊断 / 存档用，不再单独封顶 —— 上限统一按材质，见 {@link #maxRicochets()}）。
	 */
	private int entityRicochets;

	/**
	 * 生物弹射后的宽限倒计时（见 {@link #RICOCHET_GRACE_TICKS}）。
	 *
	 * <p>大于 0 时禁用「前方空旷就提前回程」的判定，让飞盘先追到下一只生物。
	 */
	private int ricochetGraceTicks;

	/**
	 * 最近两次<b>弹墙</b>的位置 + 连续在同一小片区域弹墙的次数，用于检测
	 * 「卡在拐角 A→B→A 来回弹、白白耗光弹射次数」（玩家报的 BUG）。
	 * 只由弹墙调用（物理 {@link #bounce}、主动寻向的弹墙分支、末影盘模拟轨迹共用），
	 * 弹生物不计入；
	 * 运行时瞬态，不写存档。
	 */
	private @Nullable Vec3 lastWallBouncePos;
	private @Nullable Vec3 prevWallBouncePos;
	private int cornerBounceStreak;

	/**
	 * 撞墙后的寻猎跟踪窗口倒计时（见 {@link #HUNT_BOUNCE_BOOST_TICKS}）。
	 *
	 * <p>大于 0 的这几刻里：转向半径临时放大到 {@link #HUNT_BOUNCE_RADIUS}（但仍要视线通畅），
	 * 且智能回收为锁定目标让路（见 {@link #hasTargetAhead()}）。
	 * 不写 NBT —— 它是「刚撞墙那一小段」的瞬态，读档后从 0 开始恢复原行为即可。
	 */
	private int huntBounceBoostTicks;

	/**
	 * 本次回程允许飞行的刻数（默认 {@link #RETURN_PHASE_TICKS}）。
	 *
	 * <p>玩家要求「弹射会适当延长返回时长」：每次方块 / 生物弹射都 +
	 * {@link #BOUNCE_RETURN_EXTENSION} 刻，回程会飞得稍慢一点，
	 * 但封顶 {@link #MAX_RETURN_PHASE_TICKS} 刻，避免无限拖长。
	 */
	private int returnPhaseTicks = RETURN_PHASE_TICKS;

	/** 当前速度（格 / 刻）。反弹会提高。 */
	private double speed = LAUNCH_SPEED;

	/**
	 * 本次出手的「动量增加」等级（含借用重盘附魔）。
	 *
	 * <p>玩家指定：提升飞行速度、最大飞行速度和回手速度，并增加碰撞伤害
	 * {@code 0.5 + 0.5n}；速度每级 {@code 0.15 + 0.15n}（格 / 刻）。
	 */
	private int kineticLevel;

	/** 「寻猎」等级（含借用重盘附魔）：重盘追踪范围每级 +1 格。 */
	private int huntingLevel;

	/**
	 * 主动寻向的<b>粘性目标</b>：一旦选中就不轻易换，防止飞盘在两只近处的怪之间反复改目标。
	 * 只在有效期内沿用；失效（死亡 / 出圈 / 视线被挡 / 这一趟打过）后重新挑最近的。
	 * 运行时状态，不写存档（与 lockedTarget 的持久性无关）。
	 */
	private @Nullable LivingEntity seekStickyTarget;

	/**
	 * 「弹力」等级：这一趟的弹射次数上限 = 材质基础值 × (2 × 等级)。
	 *
	 * <p>玩家指定公式 <b>2n</b>：I 级 ×2、II 级 ×4、III 级 ×6、IV 级 ×8
	 * （最高 IV）；n=0 时保底 ×1。基础值见 {@link #ricochetLimitFor(ItemStack)}。
	 */
	private int elasticityLevel;

	/**
	 * 这一趟是否已经<b>真正打中过生物</b>（{@link #applyHit} 造成实际伤害才置真）。
	 *
	 * <p>玩家定的规则：<b>「寻猎」只在重盘第一次击中之后才生效</b>。
	 * 飞行途中（还没碰到任何生物时）寻猎<b>不参与索敌</b> —— 没有锁定目标就老老实实飞向
	 * 准星打到的那个点，不会再被「半径内的顺路怪」拽走；
	 * 只有第一下砸中之后，才按寻猎等级去搜周围、换下一个目标（风爆连砸 / 继续下砸都走这条）。
	 */
	private boolean firstHitDone;

	/** 动量增加带来的速度加成（格 / 刻），仅作诊断保留；实际速度用倍率算。 */
	private double speedBonus;

	/** 动量增加后的出手速度 {@code V0 = (1 + 0.2n) V}；碰撞只改方向、不减速。 */
	private double momentumBaseSpeed = LAUNCH_SPEED;

	/** 这一趟是否已经应用过动量倍率（存档重载时不重复乘）。 */
	private boolean momentumApplied;

	/** 回程基础速度（含动量增加加成）。 */
	private double returnSpeed = RETURN_SPEED;

	/** 已经回程了多少刻（用于按剩余时间反推回程速度）。 */
	private int returnTicks;

	/** 回程「距离越远追越快」的额外上限（含动量增加加成）。 */
	private double returnHomeBonus = RETURN_HOME_BONUS;

	/**
	 * <b>主人上一刻的位置</b>（服务端自己记），用于推算主人的真实移动速度。
	 *
	 * <p>为什么不能直接用 {@code owner.getDeltaMovement()}：服务端玩家的位置是靠客户端发包
	 * 同步的，{@code deltaMovement} 经常是 0 或上一 tick 的残留值。以前回程末段用它算
	 * {@code closing}（主人远离速度），补偿恒等于没加 —— 飞盘按"到主人旧位置的距离"收敛，
	 * 主人一边走间距一边重新拉开，于是永远差那么一点追不上（玩家反复反馈的 bug）。
	 * 这里改成每 tick 用位置差自己算，位置是权威的，速度自然可靠。
	 */
	private net.minecraft.world.phys.Vec3 lastOwnerPos;

	/** 由 {@link #lastOwnerPos} 推算出的主人移动速度（格 / 刻），回程拦截与捡起动画共用。 */
	private net.minecraft.world.phys.Vec3 ownerMotion = net.minecraft.world.phys.Vec3.ZERO;

	/** 反弹后的最高速度（含动量增加加成）。 */
	private double maxSpeed = MAX_SPEED;

	/** 回程撞墙反弹后的归位暂停。 */
	private int homingDelay;

	/**
	 * 本次<b>回程</b>里撞墙反弹了多少次（转入回程时清零）。
	 *
	 * <p>用来识别「回程绕不回去」：撞够 {@link #MAX_RETURN_BOUNCES} 次且已经超时，
	 * 就直接 {@link #beginCollect()} 把飞盘吸回手里，而不是在夹缝里一直弹到寿命耗尽。
	 */
	private int returnBounces;

	/**
	 * 回程中「离主人的最近距离」—— 只有真的靠近过才更新（见 {@link #RETURN_STALL_LIMIT}）。
	 *
	 * <p>用它判断「有没有进展」：撞墙反弹会让位置一直在变（{@link #trackStuck} 抓不到），
	 * 但只要<b>最近距离</b>没有持续变小，就说明这一段回程是白飞的。
	 */
	private double bestReturnDistance = Double.MAX_VALUE;

	/** 回程连续「没有任何进展」的刻数（每次刷新最近距离就清零）。 */
	private int returnStallTicks;

	/** 实体存在了多少刻（不受风爆 / 回程任何状态冻结），用于 {@link #MAX_AGE_TICKS} 兜底。 */
	private int ageTicks;

	/** 回程时连续贴着主人（{@link #NEAR_OWNER_RADIUS} 内）却没被接住的刻数。 */
	private int nearOwnerTicks;

	/**
	 * 同一次出手因为<b>打到生物</b>最多扣这么多点耐久。
	 *
	 * <p>玩家要求「如果攻击了生物则减少 1 耐久（只扣一点，无论打到几次或几次生物）」，
	 * 所以主命中与群伤、以及后续的换目标连砸共享这 1 点额度。
	 * 发射时扣的 1 点、以及撞方块扣的点数各自独立结算。
	 */
	private static final int MAX_WEAR_PER_THROW = 1;

	/** 两枚飞盘真正相撞的线段距离（格）。只用包围盒会误判成一片区域都是「对撞」。 */
	private static final double DISC_COLLIDE_DISTANCE = 0.35D;

	/**
	 * 命中判定：<b>以飞行线段为中轴、这么粗的一根「胶囊」</b>去和生物碰撞箱求交（格）。
	 *
	 * <p>玩家反馈「命中判定过于苛刻，明明擦到了却不掉血」。原来的口径是
	 * {@code 碰撞箱.inflate(0.3).clip(线段)}：只有飞盘的<b>中心点</b>穿过「碰撞箱 + 0.3」才算命中。
	 * 飞盘本体半径 0.25（实体尺寸 0.5 × 0.25），等于要求两者<b>视觉上重叠 0.55 格以上</b>
	 * 才判中 —— 擦着肩膀飞过去、或者从矮个子生物头顶掠过一点点，就整段白飞。
	 *
	 * <p>0.55 = 飞盘半径 0.25 + 0.3 的宽容：只要「盘沿」贴到碰撞箱就算命中，
	 * 与长矛那种「整条长线扫过去，扫到就算」的手感对齐，但仍要求真的擦到（不是隔着空气扣血）。
	 */
	private static final double ENTITY_HIT_MARGIN = 0.55D;

	/** 撞方块时残影沿命中面外移的距离（格）。 */
	private static final double BLOCK_HIT_SURFACE_OFFSET = full_funny.util.DiscAfterimages.BLOCK_SURFACE_OFFSET;
	/** 撞生物时残影沿「飞盘来向」外移的距离（格）。 */
	private static final double ENTITY_HIT_SURFACE_OFFSET = full_funny.util.DiscAfterimages.ENTITY_SURFACE_OFFSET;

	/** 这一次出手已经扣掉的耐久点数。 */
	private int wearThisThrow;

	/** 这一次出手是否已经做过"群伤"（做过就不再重复扫周围）。 */
	private boolean groupHitDone;

	/**
	 * 群伤半径（格）：一次出手顺带打到的同批生物。
	 *
	 * <p><b>3.0 → 1.5</b>（玩家反馈「飞盘砸击生物的时候范围太大了」）。3 格是以命中点为球心、
	 * 上下左右全算的球：并排站着的两只僵尸（间距 0.6 格）能吃到，但斜后方 2.5 格、
	 * 甚至隔着半堵墙的怪也一起掉血，看起来完全不像「被飞盘砸到」。
	 * 收到 1.5 格后只有「真的挤在一起」的怪会被波及。
	 */
	private static final double GROUP_HIT_RADIUS = 1.5D;

	/** 一次群伤最多额外波及多少个生物。 */
	private static final int MAX_GROUP_TARGETS = 3;

	/** 本段飞行里已经打过的生物（实体 id）。 */
	private final Set<Integer> hitEntityIds = new HashSet<>();

	/**
	 * 玩家要求：一枚末影飞盘<b>整段飞行只留一枚残影</b>（在最先撞到的那个点）。
	 *
	 * <p>以前模拟弹道每撞一次方块 / 生物都各补一枚，多次弹射就在墙上排一串残影，
	 * 看着比较乱。这里作为统一入口的一次性闸门：所有残影生成路径
	 * （{@link #spawnDiscAfterimage} 撞方块、{@link #spawnDiscAfterimageAtHitEntity} 撞生物）
	 * 最终都走 {@link #spawnDiscAfterimageAt}，第一枚生成后即拉闸，后面全部跳过。
	 * 跟随（环绕）盘的残影走另一条路径（{@code OrbitingDiscEntity} → {@code DiscAfterimages}），
	 * 不受此闸门影响。
	 */
	private boolean afterimageSpawned;

	/** 位置 / 朝向插值（客户端平滑用，和原版钓鱼竿浮标相同的做法）。 */
	private final InterpolationHandler interpolation = new InterpolationHandler(this);

	// ------------------------------------------------------------------
	// 「重盘」运行时状态（不存档：飞盘是短寿命投掷物，重载后按当前背包重新判定借用）
	// ------------------------------------------------------------------

	/** 是否已初始化过重盘模式（服务端首次 tick 只算一次）。 */
	private boolean heavyInit;

	/** 这一趟走不走「贴近目标 → 爬到头顶 → 俯冲」寻路（<b>只有重盘本体</b>为 true）。 */
	private boolean heavyPathing;

	/** 本趟锁定的砸击目标（服务端缓存，每 2 刻重搜一次）。 */
	private LivingEntity smashTarget;

	/** 目标搜索倒计时。 */
	private int targetSearchTicks;

	/**
	 * 出手方向（单位向量）。
	 *
	 * <p>筛选目标时用它当「航路轴」，<b>而不是当前速度方向</b> —— 俯冲时速度朝下，
	 * 拿它当"前方"会把头顶侧边的目标全过滤掉，飞盘就会在最后一刻丢弃目标。
	 */
	private Vec3 launchDirection = Vec3.ZERO;

	/** 是不是重盘本体：本体不看借用冷却，直接用自己的附魔砸。 */
	private boolean heavySelf;

	/** 本次出手是否已从爬升切到俯冲。 */
	private boolean diving;

	/** 本次出手计划爬升多少刻。 */
	private int climbTargetTicks;

	/** 已经爬升的刻数。 */
	private int climbTicks;

	/** 防卡死：上一刻的位置，与「连续多少刻没动」的计数（见 {@link #trackStuck()}）。 */
	private Vec3 lastStuckPos = Vec3.ZERO;
	private int stuckTicks;

	/**
	 * 慢速僵死的锚点：从这个位置起算，连续 {@link #STUCK_SLOW_TICKS} 刻总共挪不到
	 * {@link #STUCK_SLOW_RADIUS} 格 ⇒ 判定「在墙角反复撞 / 原地打转」，强制收手。
	 *
	 * <p>为什么单靠 {@link #stuckTicks} 不够：撞在方块棱角上时每 tick 仍会被
	 * {@code placeOutside} 挪出去 0.05 格，位置「一直在变」，单 tick 位移检测永远不触发，
	 * 但玩家看到的就是飞盘卡在墙边不动。
	 */
	private Vec3 stuckAnchorPos = Vec3.ZERO;
	private int stuckAnchorTicks;

	/**
	 * 「先穿过目标、爬到头顶」允许持续多少刻。
	 *
	 * <p>默认 {@link #PASS_THROUGH_MAX_TICKS}；出手锁定了远方生物时按距离放宽
	 * （见 {@code initHeavyMode()}），否则飞 40 格要 35 刻，固定 26 刻会让飞盘
	 * 一碰面就刮到目标、直接回程，永远升不到头顶。
	 */
	private int passThroughTicks = PASS_THROUGH_MAX_TICKS;

	/** 本次飞行到达过的最高 Y ——「飞盘自己的摔落距离」的基准，不碰玩家的 fallDistance。 */
	private double apexY;

	/**
	 * 上一刻是否泡在水里 —— 用来识别「刚入水」那一瞬间，只重置一次 apexY。
	 *
	 * <p>原版玩家从空中落水时 {@code fallDistance} 会被清零（{@code LivingEntity#tickMovement}
	 * 的水下分支），所以从高处跳进水里再砸人不会有重击加成。飞盘的「摔落距离」基准是
	 * {@link #apexY}，但以前入水时不清，仍记着入水前的最高点 ⇒ 在水下砸怪时算出的
	 * 落差依旧很大，于是「重盘在水里也能触发重击」。这里按玩家同口径处理。
	 */
	private boolean apexWasInWater;

	/** 本次砸击是否算重击。 */
	private boolean smashActive;

	/** 本次砸击伤害计算用的武器栈（本体 = 自身；借用 = 合并附魔后的临时栈）。 */
	private ItemStack smashWeapon = ItemStack.EMPTY;

	/** 本次砸击的「飞盘自己的摔落距离」。 */
	private float smashFall;

	/**
	 * 本次砸击的<b>原始</b>落差（飞盘最高点 − 命中高度），没有按门槛补底的版本。
	 *
	 * <p>为什么要单独留一份：{@link #smashFall} 在「借用重盘特性」时会用
	 * {@code max(fall, SMASH_FALL_THRESHOLD)} 补底（保证重击加成至少按门槛算），
	 * 于是它永远大于门槛 —— 拿它判风爆的话，贴地平飞蹭一下也会弹起来。
	 * 风爆要的是「这一下真的从高处砸下来」，所以用这份原值判定。
	 */
	private float smashRawFall;

	/**
	 * 玩家出手时准星锁定的生物。
	 *
	 * <p>玩家要求「重盘优先到发射时所看的生物上方再追踪下砸」：出手那一帧由
	 * {@code DiscTargeting#lookedAt} 做一次实体射线，把结果塞进来。之后只要它没死、没跑出
	 * 两倍射程，就<b>一直</b>是首选目标 —— 即使它一开始在「寻猎」半径之外，
	 * 也不会被自动搜索的半径挡住。
	 */
	private LivingEntity lockedTarget;

	/**
	 * 出手时记录「准星打到的方块点」（对着地面 / 墙扔时用来定落点）。
	 *
	 * <p>修的是「朝地上发射重盘时，飞盘先错误地上升、再落到离瞄准点很远的地方」：
	 * 以前路径上找不到生物就退回 {@link #freePathVelocity()} 的「随机爬升 N 刻 → 边飞边俯冲」，
	 * 于是对着脚边扔也会先飞高、再往前滑一大段才落地。
	 *
	 * <p>现在只要这一趟没锁定生物，就改走 {@link #aimPathVelocity()}：
	 * <b>飞到这一点正上方 → 原地升起 → 垂直砸落</b>，落点就是玩家瞄的那一格。
	 *
	 * <p>不参与同步：只在服务端出手那一帧赋值，用于服务端飞行计算，客户端不需要。
	 */
	private Vec3 aimPoint;

	// ------------------------------------------------------------------
	// 「幽匿飞盘」运行时状态（只有本体生效）
	// ------------------------------------------------------------------

	/**
	 * 这一趟是不是幽匿飞盘本体（带幽匿特性）。
	 *
	 * <p>只有扔出幽匿飞盘本体时才为真：黑暗 / 失明 / 禁止索敌 / 静音 / 攻击累计
	 * 全部只作用于本体；满条那一下的<b>音波</b>也只能由本体放出。
	 */
	private boolean sculkPower;

	/**
	 * 这一趟被飞盘<b>托管</b>的经验（击杀时原版该掉的经验球 + 幽匿 15% 额外），还没结算。
	 *
	 * <p>玩家要求：击杀时把这些经验<b>记到飞盘上</b>、地上不再生成经验球；飞盘正常飞回时
	 * 直接给玩家加经验；中途被摧毁（卸载 / 删除 / 碎裂）则在飞盘所在位置把这份经验爆成经验球。
	 */
	private int bonusXp;

	/**
	 * 这一趟是否已经记过 1 点幽匿进度。
	 *
	 * <p>玩家要求「<b>每次发射时最多加 1 点进度</b>」—— 一枚飞盘一次扔出去可能连穿好几只、
	 * 也可能会换目标连砸（寻猎 / 风爆连砸），但<b>一趟只算 1 点</b>。
	 */
	private boolean sculkScoredThisThrow;

	/**
	 * 本趟飞行借给目标的幽匿效果<b>计时起点</b>：目标 UUID →（效果 → 第一次连续施加的游戏刻）。
	 *
	 * <p>玩家要求：飞盘回收时，只收回「本盘借出且还没流逝」的那段时间 —— 也就是按已经过的时间
	 * 扣减效果时长，而不是把效果整个清空；这样飞行途中别的来源加的时间会完整保留。
	 * 连续期间重复命中不重置起点，所以本盘自己续出来的时间也不会被多扣一次。
	 */
	private final Map<UUID, Map<Holder<MobEffect>, Long>> sculkEffectStart = new HashMap<>();

	/** 风爆弹射中：正在沿抛物线往上走（这一阶段不走进攻寻路、也不计回程时间）。 */
	private boolean windRising;

	/**
	 * 风爆弹起后的<b>竖直初速</b>（格 / 刻），随后每刻 {@code v ← v × 0.98 − 0.08}。
	 *
	 * <p>玩家要求「被弹起来再坠下去」：不是自己匀速往上飞，而是一次性给够初速，
	 * 之后靠重力 + 空气阻力自己减速到顶点（速度 ≤ 0 就是到顶），然后转入下砸段。
	 */
	private double windBallisticVy;

	/** 风爆下砸段「脚下还有没有生物」的复查计时（每 4 刻看一次）。 */
	private int windScanTicks;

	/**
	 * 风爆下坠段的当前下坠速度（格 / 刻，正数表示向下）。
	 *
	 * <p>从顶点开始为 0，之后每刻 {@code v ← v × 0.98 + 0.08} 逐刻加速，
	 * 直到与重盘俯冲同速（{@link #HEAVY_DIVE_SPEED}）。这样「上升越来越慢、下坠越来越快」，
	 * 整条轨迹才是玩家要的抛物线，而不是两段匀速直线。
	 */
	private double windFallSpeed;

	/** 本次出手已经弹射过几次（同一枚飞盘最多 {@link #MAX_WIND_BURSTS} 次）。 */
	private int windBursts;

	/** 本次出手携带的风爆附魔等级（0 表示没有风爆），供下砸追踪半径 {@link #windChaseRange()} 使用。 */
	private int windBurstPower;

	/**
	 * 风爆之后的「坠落 + 向下寻路」阶段。
	 *
	 * <p>玩家要求：风爆把飞盘顶上去之后，像被炸飞的抛体一样自己落下来；<b>下坠途中往下找生物</b> ——
	 * 优先追出手时瞄的那只 / 刚才砸中的那只，它们都没了就在脚下柱子里找最近的生物，
	 * 横向 {@link #windChaseRange()} 格内朝它压下去。脚下什么都没有时直接回手，
	 * 不再空砸一下地面。
	 *
	 * <p>下砸途中每砸中一次生物仍然会走一次 {@link #tryWindBurst}：只要这一下的落差
	 * 还满足重击门槛，就再被顶上去 8 × 等级 格、继续往下砸（见 {@link #windBursts}）。
	 * 状态一旦置真就保持到回到玩家手里，用来标记「现在是风爆连砸段」。
	 */
	private boolean windPlunge;

	/**
	 * 上一刻是不是泡在流体里（用于识别「进入流体」的那一瞬间）。
	 *
	 * <p>玩家要求：药水飞盘<b>进入流体</b>时把全部药水效果泼给周围同一片流体内的生物，
	 * 并且飞盘本身丢掉全部药水效果。只在「没泡着 → 泡着」的瞬间触发一次，
	 * 在流体里继续飞不会反复泼。
	 */
	private boolean wasInFluid;

	public ThrowingDiscEntity(EntityType<? extends ThrowingDiscEntity> type, Level level) {
		super(type, level);
		this.setNoGravity(true);
	}

	public ThrowingDiscEntity(EntityType<? extends ThrowingDiscEntity> type, Level level,
			LivingEntity thrower, InteractionHand hand, ItemStack stack) {
		this(type, level);
		this.setOwner(thrower);
		this.throwHand = hand;
		// ★ 记下出手那一格：玩家回收时优先还回这里（见 sourceSlot 注释）。
		//   调用方在这之前已经把这一格 {@code shrink(1)} 过了，所以它通常正好空出来。
		if (thrower instanceof Player player) {
			this.sourceSlot = hand == InteractionHand.OFF_HAND
					? Inventory.SLOT_OFFHAND
					: player.getInventory().getSelectedSlot();
		}
		this.setDiscStack(stack);
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		// 26.1.2：Entity/Projectile 的 defineSynchedData 是<b>抽象</b>方法，不能调 super（编译报错
		// "无法直接访问 Entity 中的抽象方法"）；基类本来也没有要定义的数据，这里只定义自己的。
		builder.define(DATA_DISC_STACK, ItemStack.EMPTY);
		builder.define(DATA_COLLECT_TICKS, 0);
	}

	/** 飞盘物品本体（客户端渲染、服务端回程交还都用这一份）。 */
	public ItemStack getDiscStack() {
		return this.entityData.get(DATA_DISC_STACK);
	}

	public void setDiscStack(ItemStack stack) {
		// 强制标脏：耐久变化时「同一件物品」的 equals 仍然相等，不 forceDirty 客户端收不到新耐久
		this.entityData.set(DATA_DISC_STACK, stack.copy(), true);
	}

	/** 回收动画剩余刻数（0 = 不在播放动画），渲染器据此把飞盘缩小吸进玩家胸口。 */
	public int getCollectTicks() {
		return this.entityData.get(DATA_COLLECT_TICKS);
	}

	private void setCollectTicks(int ticks) {
		this.entityData.set(DATA_COLLECT_TICKS, Math.max(0, ticks));
	}

	/**
	 * 出手时记录「玩家准星看着的那只生物」。
	 *
	 * <p>由 {@code ThrowingDiscItem#use} 在生成实体后立刻调用（服务端 → 自己，不需要同步）。
	 * 之后这份引用就是这一趟的首选砸击目标，见 {@link #updateSmashTarget()}。
	 */
	public void setLockedTarget(LivingEntity target) {
		this.lockedTarget = target;
	}

	/**
	 * 出手时记录「准星打到的方块点」（对着地面 / 墙扔时用来定落点）。
	 *
	 * <p>同样由 {@code ThrowingDiscItem#use} 在生成实体后立刻调用；
	 * {@code null} 表示准星一路没打到方块（对着天空 / 空旷远处扔），
	 * 那种情况仍走「随机爬升 → 俯冲」的重盘式寻路。
	 */
	public void setAimPoint(@Nullable Vec3 point) {
		this.aimPoint = point;
	}

	/**
	 * 客户端位置平滑。原版实体默认返回 {@code null}（位置包直接 {@code setPos}），
	 * 对每刻移动 1 格以上的飞盘来说就是逐刻瞬移；挂上 {@link InterpolationHandler} 后
	 * 位置包只作为插值目标，客户端用 3 刻追过去，渲染再按 {@code partialTick} 插值。
	 */
	@Override
	public InterpolationHandler getInterpolation() {
		return this.interpolation;
	}

	/** 无重力：客户端/服务端都不会给这一枚飞盘施加重力。 */
	@Override
	public boolean isNoGravity() {
		return true;
	}

	/**
	 * 哪些实体可以被飞盘打到。
	 *
	 * <p>父类只排除「和主人同乘一辆车」的实体，<b>不排除主人本人</b> —— 回程时飞盘径直朝主人胸口飞，
	 * 不额外排除的话最后一两格会先给投掷者一记伤害再被接住。所以这里显式剔除 {@link #getOwner()}。
	 * 另外飞盘之间互不伤害。
	 *
	 * <p><b>去程 / 回程都不误伤「主人这边」</b>（玩家要求）：飞盘贴着主人、主人的狼、队友、坐骑飞过去时，
	 * 这些单位不该吃这一下。以前只在回程过滤，结果玩家朝自己驯服的狼扔盘想让它叼，
	 * 去程那一下先把狼打了一顿 —— 狼被打了就躲，接盘也掉血。现在去程一并排除。
	 */
	@Override
	protected boolean canHitEntity(Entity entity) {
		if (!super.canHitEntity(entity)
				|| entity == this.getOwner()
				|| entity instanceof ThrowingDiscEntity) {
			return false;
		}
		// ★ 只有「玩家阵营」（玩家本人 / 玩家的狼狗等驯服生物）才免伤自己人。
		//   ★ 玩家要求：<b>生物的飞盘会造成误伤</b> —— 怪物掷出的飞盘不再豁免同类 / 其它怪物，
		//   一路刮过去就该刮到谁算谁（只排除主人本人，见上面的 {@code entity == getOwner()}）。
		//   这也和「不吸引仇恨」配套：误伤到自己人也不会拉走仇恨（见 damageEntity）。
		// ★ 玩家要求：末影飞盘的「第一次命中」无视防误伤 —— 这一趟还没真正打中过时
		//   （firstHitDone == false）放行"主人这边"的生物（狼 / 队友 / 坐骑等）；
		//   一旦真正命中过一次（firstHitDone == true），后续攻击照常遵循防误伤。
		//   只放行 isFriendlyToOwner 这一档；主人本人 / 弹射物免疫照旧排除（见上 / 见下）。
		boolean enderFirstHit = full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())
				&& !this.firstHitDone;
		if (!enderFirstHit
				&& full_funny.util.PlayerSideOwnership.isPlayerSide(this.getOwner())
				&& this.isFriendlyToOwner(entity)) {
			return false;
		}
		// ★ 风爆上升途中是「被风顶上去」，这一小段不该再吃人 ——
		//   否则刚砸完的目标还在脚下，飞盘一升起来又刮它一刀，伤害直接双倍。
		if (this.windRising) {
			return false;
		}
		// ★ 玩家规则：「所有飞盘不能攻击弹射物免疫的生物」（典型：二阶段凋零）。
		//   飞盘本身是弹射物，对这类目标出手只会白白磨损 / 卡在免疫判定上。
		//   跟随形态在 OrbitingDiscEntity#isValidTarget 里拦，这里拦<b>扔出去</b>的那一枚。
		// ★ 末影飞盘是例外：玩家要求它能打弹射物免疫生物，所以这里不为它拦。
		if (!full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())
				&& entity instanceof LivingEntity livingTarget
				&& this.level() instanceof net.minecraft.server.level.ServerLevel serverLevel
				&& full_funny.util.ProjectileImmunity.isImmune(serverLevel, livingTarget)) {
			return false;
		}
		return true;
	}

	/**
	 * 主人死后，这枚飞盘该不该<b>转成掉落物</b>。
	 *
	 * <p>玩家要求：
	 * <ul>
	 *   <li><b>玩家、狼 / 狗</b>（以及其它有主人的驯服宠物）⇒ 飞回死亡点后掉成物品；</li>
	 *   <li><b>僵尸等普通怪物</b> ⇒ 直接消失（它们没有背包，飞回去只会卡住）。</li>
	 * </ul>
	 */
	private static boolean dropsAsItemOnOwnerDeath(Entity owner) {
		if (owner instanceof Player || owner instanceof Wolf) {
			return true;
		}
		return owner instanceof OwnableEntity ownable && ownable.getOwner() != null;
	}

	/**
	 * 这个实体是不是"主人这一边"的：主人骑着的坐骑、和主人同乘的单位、主人的驯服宠物，
	 * 以及与主人同一个队伍（{@code /team}）的成员。
	 *
	 * <p>去程 / 回程都不误伤「主人这边」：飞盘贴着主人、主人的狼、队友、坐骑飞过去时都不该打。
	 *
	 * <p>★ 防误伤开关只控制「<b>已驯服生物</b>」这一档：开（默认）时豁免原版宠物；
	 * 关掉后飞盘会打到已驯服生物；但主人本人、同乘、队友依旧豁免。
	 */
	private boolean isFriendlyToOwner(Entity entity) {
		return this.isFriendlyToOwner(entity, full_funny.FullFunnyConfig.friendlyFireProtection());
	}

	/** @param spareTamed 是否把「已驯服生物」算作玩家阵营而豁免（命中判定传防误伤开关）。 */
	private boolean isFriendlyToOwner(Entity entity, boolean spareTamed) {
		Entity owner = this.getOwner();
		if (owner == null) {
			return false;
		}
		// ★ 狼 / 狗扔出的盘（owner = 狼，但狼的主人是玩家）：狼自己已经由
		//   {@code entity == getOwner()} 排除，<b>它主人</b>却不在下面任何一条里 ——
		//   弹射绕回来时就会把主人打一顿。这里把「有玩家主人的生物」的那位玩家也认作自己人。
		if (owner instanceof OwnableEntity ownable && ownable.getOwner() == entity) {
			return true;
		}
		if (entity == owner.getVehicle()) {
			// 主人正骑着它
			return true;
		}
		if (entity.isPassengerOfSameVehicle(owner)) {
			// 和主人同乘（船 / 矿车 / 坐骑后座）
			return true;
		}
		if (spareTamed && entity instanceof net.minecraft.world.entity.OwnableEntity ownable && ownable.getOwner() == owner) {
			// 主人的狼 / 猫 / 马 / 鹦鹉等驯服宠物（受防误伤开关控制）
			return true;
		}
		net.minecraft.world.scores.Team ownerTeam = owner.getTeam();
		net.minecraft.world.scores.Team otherTeam = entity.getTeam();
		return ownerTeam != null && otherTeam != null && ownerTeam.isAlliedTo(otherTeam);
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		super.readAdditionalSaveData(input);
		input.read("Item", ItemStack.CODEC).ifPresent(this::setDiscStack);
		this.throwHand = input.getBooleanOr("OffHand", false) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
		// ★ 出手槽位也要存档：区块重载后飞盘仍要回到原来那一格，而不是第一格。
		this.sourceSlot = input.getIntOr("SourceSlot", -1);
		this.returning = input.getBooleanOr("Returning", false);
		this.flightTicks = input.getIntOr("FlightTicks", 0);
		this.maxFlightTicks = input.getIntOr("MaxFlightTicks", DEFAULT_FLIGHT_TICKS);
		this.returnPhaseTicks = input.getIntOr("ReturnPhaseTicks", RETURN_PHASE_TICKS);
		this.ricochets = input.getIntOr("Ricochets", 0);
		this.entityRicochets = input.getIntOr("EntityRicochets", 0);
		this.lifeTicks = input.getIntOr("Life", 0);
		this.speed = input.getDoubleOr("Speed", LAUNCH_SPEED);
		this.momentumBaseSpeed = input.getDoubleOr("MomentumBaseSpeed", LAUNCH_SPEED);
		this.momentumApplied = input.getBooleanOr("MomentumApplied", false);
		this.homingDelay = input.getIntOr("HomingDelay", 0);
		if (input.getBooleanOr("HasDeathReturn", false)) {
			this.ownerDeathReturnPos = new Vec3(input.getDoubleOr("DeathReturnX", 0.0D),
					input.getDoubleOr("DeathReturnY", 0.0D), input.getDoubleOr("DeathReturnZ", 0.0D));
		}
		// ★ 发射器发射的飞盘：回程目标与射程倍率也要存档，区块重载后仍能飞回发射器。
		if (input.getBooleanOr("HasDispenserReturn", false)) {
			this.dispenserReturn = new BlockPos(input.getIntOr("DispenserReturnX", 0),
					input.getIntOr("DispenserReturnY", 0), input.getIntOr("DispenserReturnZ", 0));
		}
		this.rangeScale = input.getDoubleOr("RangeScale", 1.0D);
		// ★ 旋风发射器发射的飞盘：回程目标（发射器实体 UUID）也要存档。
		String launcherId = input.getStringOr("LauncherReturn", "");
		if (!launcherId.isEmpty()) {
			try {
				this.launcherReturn = java.util.UUID.fromString(launcherId);
			} catch (IllegalArgumentException ignored) {
				this.launcherReturn = null;
			}
		}
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		super.addAdditionalSaveData(output);
		// ItemStack.CODEC 不接受空栈（交还/掉落那一帧已经 discard，正常不会存到空栈；
		// 但 /summon 出来、尚未设置物品的飞盘要能安全存档）
		if (!this.getDiscStack().isEmpty()) {
			output.store("Item", ItemStack.CODEC, this.getDiscStack());
		}
		output.putBoolean("OffHand", this.throwHand == InteractionHand.OFF_HAND);
		output.putInt("SourceSlot", this.sourceSlot);
		output.putBoolean("Returning", this.returning);
		output.putInt("FlightTicks", this.flightTicks);
		output.putInt("MaxFlightTicks", this.maxFlightTicks);
		output.putInt("ReturnPhaseTicks", this.returnPhaseTicks);
		output.putInt("Ricochets", this.ricochets);
		output.putInt("EntityRicochets", this.entityRicochets);
		output.putInt("Life", this.lifeTicks);
		output.putDouble("Speed", this.speed);
		output.putDouble("MomentumBaseSpeed", this.momentumBaseSpeed);
		output.putBoolean("MomentumApplied", this.momentumApplied);
		output.putInt("HomingDelay", this.homingDelay);
		output.putBoolean("HasDeathReturn", this.ownerDeathReturnPos != null);
		if (this.ownerDeathReturnPos != null) {
			output.putDouble("DeathReturnX", this.ownerDeathReturnPos.x);
			output.putDouble("DeathReturnY", this.ownerDeathReturnPos.y);
			output.putDouble("DeathReturnZ", this.ownerDeathReturnPos.z);
		}
		output.putBoolean("HasDispenserReturn", this.dispenserReturn != null);
		if (this.dispenserReturn != null) {
			output.putInt("DispenserReturnX", this.dispenserReturn.getX());
			output.putInt("DispenserReturnY", this.dispenserReturn.getY());
			output.putInt("DispenserReturnZ", this.dispenserReturn.getZ());
		}
		output.putDouble("RangeScale", this.rangeScale);
		if (this.launcherReturn != null) {
			output.putString("LauncherReturn", this.launcherReturn.toString());
		}
	}

	// ------------------------------------------------------------------
	// 服务端物理
	// ------------------------------------------------------------------

	/**
	 * <b>药水飞盘碰到流体</b>：只认「从没泡着 → 泡着」的这一刻。
	 *
	 * <p>玩家要求：飞盘进入流体时<b>丢失全部药水效果</b>，但会在那一瞬间把所有效果
	 * <b>全额</b>（时间叠加）给半径 1.5 格内、同一片流体内的所有生物。
	 * 这里只负责判断 / 触发与清除组件，具体的范围结算见
	 * {@link full_funny.potion.PotionDiscEffects#burstOnFluidEntry}。
	 */
	private void tickPotionFluid() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		boolean inFluid = full_funny.potion.PotionDiscEffects
				.fluidIn(serverLevel, this.getBoundingBox()) != null;
		boolean entering = inFluid && !this.wasInFluid;
		this.wasInFluid = inFluid;
		if (!entering) {
			return;
		}
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty()) {
			return;
		}
		full_funny.potion.PotionDiscData data = stack.get(
				full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || data.entries().isEmpty()) {
			return;
		}
		full_funny.potion.PotionDiscEffects.burstOnFluidEntry(serverLevel, this, data);
		// ★ 泼出去之后这枚盘就是普通飞盘了：药水效果全部丢失。
		stack.remove(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
		this.setDiscStack(stack);
	}

	@Override
	public void tick() {
		// 父类：射出事件、checkLeftOwner()、baseTick()（着火 / 水下 / 传送门等通用处理）
		super.tick();

		if (this.level().isClientSide()) {
			// ★ 平滑运动的关键：26.1.2 的 InterpolationHandler 只是"数据 + 工具"，
			//   <b>必须由实体自己每刻调用 interpolate()</b>（原版 Display / FishingHook /
			//   ExperienceOrb 都是这么做的）。只覆写 getInterpolation() 返回它、不调用的话，
			//   位置包仍然直接 setPos，屏幕上就是每刻瞬移一大段 —— 这正是"运动像瞬移"的根因。
			InterpolationHandler interpolation = this.getInterpolation();
			if (interpolation != null) {
				interpolation.interpolate();
			}
			return;
		}

		// ★ 药水飞盘进入流体：把效果全额泼给半径 1.5 格内同一片流体里的生物，然后清空药水。
		this.tickPotionFluid();

		// ★ 主人死亡（玩家要求）：
		//   <ul>
		//     <li><b>玩家 / 狼狗等驯服宠物</b>：不立刻就地掉，而是记下死亡时的位置作为
		//         「返回地点」，切进回程飞回去；到站后由 currentVelocity() 转成掉落物。
		//         去程中也会切回程（beginReturn 会把 diving / windRising 清掉），
		//         所以飞盘不会在主人死后还继续砸怪。</li>
		//     <li><b>僵尸等普通怪物</b>：直接消失。它们没有背包，飞回去除了卡在半空
		//         （或砸在墙里直到寿命兜底）没有任何意义，也不该丢出一枚没人认领的盘。</li>
		//   </ul>
		Entity owner = this.getOwner();
		if (owner != null && !owner.isAlive() && this.ownerDeathReturnPos == null) {
			if (!dropsAsItemOnOwnerDeath(owner)) {
				this.discard();
				return;
			}
			this.ownerDeathReturnPos = owner.position().add(0.0D, owner.getEyeHeight() - 0.3D, 0.0D);
			this.beginReturn(false);
		}
		// ★ 用主人位置差推算真实移动速度（见 lastOwnerPos 注释）——服务端权威，
		//   不依赖不可靠的 getDeltaMovement()。回程与捡起动画都用它预测拦截点。
		this.updateOwnerMotion(owner);

		// ★ 重盘：服务端首次 tick 判定这一趟是否走「爬升 → 俯冲」寻路，并持续记录
		//   飞盘到过的最高点，作为「飞盘自己的摔落距离」的基准（完全不碰玩家 fallDistance）。
		//   ★ 入水 / 泡水时按玩家同口径把这份基准压到当前高度，见方法注释。
		this.initHeavyMode();
		this.updateSmashApexForWater();
		// ★ 末影飞盘：跳过飞行过程 —— 服务端首次 tick 一次性结算整条航线、沿途生成
		//   末影珍珠传送粒子，然后立刻转入回程（玩家「只提供结果、无需等待即可回收」）。
		if (!this.enderFlightDone && !this.returning
				&& full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())) {
			this.enderFlightDone = true;
			this.enderInstantFlight();
			if (this.isRemoved()) {
				return;
			}
		}
		// ★ 风爆：上升段到顶 / 被方块顶住 ⇒ 转下砸；坠落段脚下没生物 ⇒ 直接回手。
		//   这里只切状态，真正的飞行 / 抓取交给下面统一的 currentVelocity()。
		this.updateWindBurstState();

		// ★ 绝对寿命兜底（墙钟，不受风爆冻结 lifeTicks 的影响）：
		//   不管飞盘处在什么状态，超过 MAX_AGE_TICKS 一定收手 —— 玩家侧的盘「吸回手里」，
		//   怪物 / 无主人的盘照旧落地。这是最后一道闸，保证实体绝不会永远留在世界里。
		this.ageTicks++;
		if (this.ageTicks > MAX_AGE_TICKS && this.getCollectTicks() == 0) {
			Entity ageOwner = this.getOwner();
			if (full_funny.util.PlayerSideOwnership.isPlayerSide(ageOwner)) {
				FullFunnyMod.LOGGER.warn(
						"[disc-watchdog] 绝对寿命到顶（{} 刻），直接收回：pos={} returning={} ricochets={}",
						this.ageTicks, this.position(), this.returning, this.ricochets);
				this.beginCollect();
			} else if (this.usesDeviceReturn()) {
				// ★ 装置盘绝不能在半路落地：那会把发射器槽位留空，玩家再按红石就「没盘可发」。
				FullFunnyMod.LOGGER.warn(
						"[disc-watchdog] 装置盘绝对寿命到顶（{} 刻），强制归巢：pos={} returning={}",
						this.ageTicks, this.position(), this.returning);
				this.forceReturnHome();
			} else {
				FullFunnyMod.LOGGER.warn(
						"[disc-watchdog] 绝对寿命到顶（{} 刻），就地落地：pos={} returning={} ricochets={}",
						this.ageTicks, this.position(), this.returning, this.ricochets);
				this.dropDisc();
			}
			return;
		}

		// ★ 回程看门狗：只看「离主人有没有变近」，不看速度、不看反弹次数（见 RETURN_STALL_LIMIT）。
		this.trackReturnProgress();
		if (this.getCollectTicks() > 0) {
			this.tickCollectAnimation();
			return;
		}

		// ★ 寿命上限：普通一趟飞 240 刻（12 秒）足够。
		//
		//   玩家要求：飞盘「正在去打重击」（风爆弹起的上升段 windRising、以及砸下来的
		//   下坠段 windPlunge）时，<b>暂时不消耗寿命</b> —— 连砸可能十几秒，不该半路
		//   因为这条寿命突然掉在地上。只在「真正还在打」的这两段冻结：一旦转入回程
		//   （returning，下砸段没目标就 beginReturn）就恢复计时，靠寿命兜底防止永远追不上。
		//   连砸本身还有 MAX_WIND_BURSTS 与每段 48 刻 flightTicks 两道闸，不会无限循环。
		// ★ 回收动画<b>优先于寿命兜底</b>：正在被吸回手的这几刻绝不能再走 dropDisc。
		//   玩家快速连续扔盘并一直移动时，旧写法先做寿命判定再做动画，动画途中一旦
		//   lifeTicks 越过上限（或本 tick 位移过小被当成卡住），飞盘就直接落地而不是进背包。
		if (this.getCollectTicks() > 0) {
			this.tickCollectAnimation();
			return;
		}

		boolean smashingNow = !this.returning && (this.windRising || this.windPlunge);
		if (!smashingNow) {
			this.lifeTicks++;
			// ★ BUG 修复：在方块之间弹久了，每次弹墙额外扣 4 刻寿命，lifeTicks 先到
			//   MAX_LIFE。旧代码到点就 dropDisc()，玩家看到的是「弹了一阵直接掉地上，
			//   根本没回手」。现在寿命耗尽只表示「去程结束」，立刻强制转回程；
			//   真正的掉落兜底放到回程/捡起动画也超时之后（见下面的 lifeLimit）。
			if (this.lifeTicks > MAX_LIFE && !this.returning && this.getCollectTicks() == 0) {
				this.beginReturn(false);
			}
			// 回程还要飞 returnPhaseTicks 刻、再做 COLLECT_ANIMATION_TICKS 刻捡起动画，
			// 这段必须额外给足，否则刚转回手就被同一个寿命闸掉。
			int lifeLimit = this.returning || this.getCollectTicks() > 0
					? MAX_LIFE + this.returnPhaseTicks + COLLECT_ANIMATION_TICKS + 20
					: MAX_LIFE;
			// 主人死亡后要飞回那个固定点，多给两轮时间；但仍要有兜底，免得被墙卡住变僵死实体。
			if (this.ownerDeathReturnPos != null) {
				lifeLimit = Math.max(lifeLimit, MAX_LIFE * 3);
			}
			if (this.lifeTicks > lifeLimit) {
				// ★ 回程也彻底超时（例如掉进一个四面封死、连「撞墙认输」都还没走到的夹缝）：
				//   玩家侧的盘<b>直接交还</b>，绝不 dropDisc。
				//   玩家反馈「在犄角旮旯扔盘，飞盘一直飞不回、最后疑似消失」——
				//   旧代码在这里把物品 spawn 在飞盘当前的位置，而那个位置往往在方块里 / 封死的
				//   缝里：捡不到，5 分钟后被原版刷掉，就成了「消失了」。
				Entity limitOwner = this.getOwner();
				if (this.returning && full_funny.util.PlayerSideOwnership.isPlayerSide(limitOwner)) {
					// 先贴到主人身上再交还：万一是「背包 + 双手全满」的分支（只能掉在脚下），
					// 掉的也是玩家脚边，而不是那个封死的角落。
					if (limitOwner != null) {
						this.setPos(limitOwner.getX(), limitOwner.getY() + limitOwner.getEyeHeight() * 0.5D,
								limitOwner.getZ());
					}
					this.returnToOwner();
				} else if (this.usesDeviceReturn()) {
					// ★ 同绝对寿命闸：装置盘回程彻底超时也要回装置，不能掉在半路让发射器空槽。
					FullFunnyMod.LOGGER.warn(
							"[disc-watchdog] 装置盘回程寿命到顶（{} 刻），强制归巢：pos={}",
							this.lifeTicks, this.position());
					this.forceReturnHome();
				} else {
					this.dropDisc();
				}
				return;
			}
		}

		// ★ 风爆弹射上升期间不计回程：这几刻是「被风顶上去」的过程，不能半路被收回。
		// ★ 主动寻向（见 tryElasticSeekRicochet）：弹射额度还没用尽时，时长到顶也不直接回手 ——
		//   寻猎可优先弹生物（空中折返攻击怪物是寻猎专属特性）；非寻猎只弹墙、绝不转向攻击生物，
		//   它在空中靠 hasTargetAhead()「边飞边算路径看是否回收」。都找不到才算「实在找不到目标」、回手。
		if (!this.returning && !this.windRising && this.flightTicks >= this.maxFlightTicks
				&& !this.tryElasticSeekRicochet()) {
			this.beginReturn();
		}

		// ★ 智能回收：去程途中，如果朝前 `EMPTY_AHEAD_DISTANCE` 格内已经没有任何方块，
		//   说明它正飞向空旷处 —— 不是玩家想让它"刷距离"的情况，直接转入回程，
		//   不再一口气飞一大圈。已经被反过一次（ricochets > 0）才判，避免刚出手空旷地就回收。
		// 重盘式寻路要留够爬升 + 俯冲的时间，别被「前方空旷」的提前回收掐断；
		// ★ 生物弹射后的宽限期内也要让路（飞向下一只时前方通常就是空地，
		//   否则刚弹一下就掉头回手 —— 玩家报的「不能在生物之间弹射」）。
		// ★ 玩家报的 bug：撞墙反射出去的方向上明明站着一只生物，飞盘却当场掉头回手。
		//   根因是这条判定<b>只认方块</b>（{@code noObstacleAhead} 是纯方块射线），
		//   而反射方向多半没有方块、只有生物 ⇒ 立刻被判成「飞向空旷处」。
		//   现在补两道：①沿当前航向再探一次「路径上有没有能打的生物」（{@link #hasTargetAhead()}）；
		//   ②弹墙本身也给一段宽限（见 {@link #bounce}），让反射出去的那一程真的飞起来。
		if (this.ricochetGraceTicks > 0) {
			this.ricochetGraceTicks--;
		}
		// 撞墙后寻猎跟踪窗口逐刻递减；归零后自动恢复「0+n 格才转向」的原口径。
		// 与 ricochetGraceTicks 同点递减：bounce() 在 tick 末段设置，下一 tick 才开始减。
		if (this.huntBounceBoostTicks > 0) {
			this.huntBounceBoostTicks--;
		}
		// ★ 主动寻向：额度没用尽时，前方空旷不提前收回 ——
		//   寻猎先找生物（专属的空中折返攻击）、非寻猎只弹墙（不转向攻击生物，靠 hasTargetAhead 看路径），
		//   都没有才回收。
		if (!this.returning && !this.heavyPathing && this.ricochets > 0 && this.flightTicks > 4
				&& this.ricochetGraceTicks <= 0 && this.noObstacleAhead() && !this.hasTargetAhead()
				&& !this.tryElasticSeekRicochet()) {
			this.beginReturn();
		}

		Vec3 velocity = this.currentVelocity();
		// ★ 玩家要求：飞盘在水下变慢（手感与箭矢类似）。回程速度同样受影响。
		if (this.isInWater()) {
			velocity = velocity.scale(WATER_SPEED_FACTOR);
		}
		if (this.isRemoved()) {
			// currentVelocity() 可能在进入交还距离时直接交还并移除实体
			return;
		}
		if (this.getCollectTicks() > 0) {
			// 刚进入「捡起」动画：这一帧原地停住，下一 tick 由 tickCollectAnimation 接管
			return;
		}
		if (velocity.lengthSqr() < 1.0E-8D) {
			// 兜底：正常不会发生（生成时就 shoot 过）
			velocity = this.getViewVector(1.0F).scale(this.speed);
		}
		this.setDeltaMovement(velocity);

		Vec3 from = this.position();
		Vec3 to = from.add(velocity);

		// ★ 玩家要求：飞行中进入岩浆按材质结算 —— 铜/铁/金/钻石像掉落物一样烧毁；
		//   下界合金 / 重盘免疫；幽匿 / 末影按难度扣 1/2/2 点耐久，末影另撒传送粒子。
		//   同一趟只结算一次（见 lavaHandled），避免掠过岩浆海时每刻都扣耐久。
		this.handleLavaHit();
		this.handleEnderWaterHit();
		if (this.isRemoved()) {
			return;
		}
		// ★ 玩家要求：飞盘飞回主人玩家碰撞箱（外扩 0.25 格，与长矛戳击同口径）
		//   → 直接转入回收动画，不再继续飞、也不用等回程。
		if (this.tryOwnerBoxCatch(from, to)) {
			return;
		}

		// ★ 飞盘撞飞盘：两枚飞行中的盘一旦贴到一起，直接双双变成地面掉落物。
		//   用「本刻飞行线段」膨胀出的 AABB 做检测，高速对撞也不会擦过去。
		//   飞盘变种生物（Monster 主人）的那一枚掉破损形态，耐久和盾反 / 击杀掉落差不多。
		if (this.collideWithOtherDisc(from, to)) {
			return;
		}

		BlockHitResult blockHit = this.level().clipIncludingBorder(
				new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		Vec3 end = blockHit.getType() == HitResult.Type.MISS ? to : blockHit.getLocation();

		// ★ 玩家要求：沿途挖掉硬度 0 的方块（藤蔓 / 草 / 花 / 火把…），
		//   飞盘不弹射、直接穿过；TNT 例外（保持原版弹射，见方法注释）。
		//   注意顺序：这一步在下面 `blocksMotion()` 弹射判定<b>之前</b>，
		//   而硬度 0 的方块本来就没有碰撞体（clip 用的是 COLLIDER），所以永不触发弹射。
		this.breakBlocksAlong(from, end);

		// 先结算沿途生物（墙体之前的都算命中）
		this.hitEntitiesAlong(from, end);

		if (blockHit.getType() != HitResult.Type.MISS) {
			// ★ 火焰附加：在命中面像打火石一样点火（框架合适就由原版激活传送门），
			//   命中未点燃的篝火则直接复燃。重盘俯冲砸地也走这里，同一套口径。
			if (this.level() instanceof ServerLevel fireLevel) {
				DiscFireInteraction.onBlockHit(fireLevel, blockHit, this.getDiscStack(), this);
			}
			BlockState state = this.level().getBlockState(blockHit.getBlockPos());
			if (state.getBlock() instanceof DecoratedPotBlock) {
				// 饰纹陶罐：原版自己的 onProjectileHit 会 destroyBlock（掉 sherds），飞盘继续飞。
				// ★ 玩家要求：<b>弹射不再消耗耐久</b>（方块 / 陶罐都一样），只有砸到生物才磨损。
				this.applyPotionOnBlockHit(end);
				super.onHitBlock(blockHit);
				this.setPos(to);
			} else if (state.blocksMotion()) {
				// ★ 撞到实心方块 = 弹射：<b>不扣耐久</b>（玩家要求）。
				//   磨损现在只来自「投掷一下 + 砸中生物一下」，弹墙再多也不掉耐久 ——
				//   否则在墙角弹几十下会把整枚盘磨光（存档里实测 Ricochets=59）。
				this.applyPotionOnBlockHit(end);
				// 重盘式寻路的俯冲阶段砸到地面 = 这一下已经砸完了，直接回程；
				// 不再像普通飞盘那样反弹，否则会贴地反复弹、把低耐久飞盘一次磨光。
				// ★ 必须加 !returning：beginReturn() 之后飞盘还贴在落地那一格上，
				//   下一 tick 仍可能撞到同一格方块，只判 diving 的话会把这一整套
				//   音效 + 碎块 + 尘暴再放一遍（重复触发重击的 bug）。
				if (this.diving && !this.returning) {
					// 停到命中面<b>外侧</b>：正好贴在方块边界上时，下一 tick 从原地起飞的射线
					// 会立刻又撞到同一格，导致刚播完的砸地反馈再播一次。
					//
					// ★ 但「外侧 0.1 格」并不总在方块外面：砸在方块<b>棱角</b>上时面可能是侧面，
					//   往外挪 0.1 格正好落进相邻方块里 —— 飞盘会卡进地形，每 tick 原地撞同一格，
					//   看起来就是「下砸被平地卡住不动了」（玩家报的 bug）。
					//   所以逐级往外试，取第一个真正不碰撞的位置；全都碰撞就退回本 tick 的起点
					//   （起点一定在方块外，否则碰撞射线不可能从它出发）。
					this.setPos(this.placeOutside(end, blockHit.getDirection(), from));
					// 砸地也补一套重锤重击反馈（原本只有砸到生物才有）。
					// 这里没有命中点，落差直接用「本次最高点 − 落地高度」，和抽到生物时同一套算法。
					// ★ 和命中生物同口径：水下砸到水底不给重击反馈（玩家入水 fallDistance 清零）。
					if (this.isInWater()) {
						this.apexY = Math.min(this.apexY, end.y);
					}
					float groundFall = (float) Math.max(0.0D, this.apexY - end.y);
					this.smashFall = Math.max(groundFall, SMASH_FALL_THRESHOLD);
					// ★ 重击反馈同样要过门槛（原版重锤：落差 > 1.5 才算重击）。
					//   贴地俯冲 / 低空砸下来那一下落差不足，不该播 MACE_SMASH + 尘暴 + 碎块，
					//   否则「不满足条件也能触发重击」的观感又回来了。
					if (groundFall > SMASH_FALL_THRESHOLD && this.level() instanceof ServerLevel serverLevel) {
						serverLevel.playSound(null, end.x, end.y, end.z,
								groundFall > 5.0F ? SoundEvents.MACE_SMASH_GROUND_HEAVY : SoundEvents.MACE_SMASH_GROUND,
								SoundSource.PLAYERS, 1.0F, 1.0F);
						// 和砸中生物时同一套：DUST_PILLAR 环形尘暴 + 落地碎块。
						serverLevel.levelEvent(2013, blockHit.getBlockPos(), 750);
						this.spawnSmashParticles(serverLevel, end);
					}
					this.beginReturn();
				} else if (this.windRising) {
					// 风爆上升被天花板顶住：就地结束弹射、重新锁定目标往下砸
					this.setPos(end);
					this.endWindRise();
				} else {
					this.bounce(blockHit, velocity, from);
				}
			} else {
				// 草、雪层、火把之类不挡人的东西：直接穿过去
				this.setPos(to);
			}
		} else {
			this.setPos(to);
		}

		// ★ 防卡死兜底：位置连续几刻没变就强制收手（见 trackStuck）
		this.trackStuck();

		this.flightTicks++;
		this.updateRotation();
	}

	/**
	 * <b>末影飞盘入水</b>（玩家要求）：飞行途中一旦进水，
	 * ① 额外扣 1 点耐久；② <b>立刻结束当前模拟路径</b>（转回程），不再按原轨迹继续飞。
	 *
	 * <p>同一趟只结算一次（{@code waterHandled}），否则在水里连飞几刻会每刻扣一次。
	 * 其它飞盘不受这条限制，它们只是<b>变慢</b>（见 {@link #WATER_SPEED_FACTOR}）。
	 */
	private void handleEnderWaterHit() {
		if (this.waterHandled || this.returning || !this.isInWater()) {
			return;
		}
		if (!EnderDiscTraits.isEnderDisc(this.getDiscStack())) {
			return;
		}
		this.waterHandled = true;
		// ① 额外 1 点耐久（创造模式主人照旧豁免，判定在 wearOut 里）。
		if (!this.wearOut()) {
			return;
		}
		// ② 立刻结束这一趟的模拟路径：直接转回程。
		this.beginReturn(false);
	}

	/**
	 * <b>末影飞盘模拟轨迹碰到水 / 雨</b>（玩家要求：与飞行中入水同口径）。
	 *
	 * <p>模拟轨迹的实体本体留在出手点（{@link #enderInstantFlight}），{@code isInWater()}
	 * 只判本体那格，所以这里沿线段每 0.25 格采样一次：脚下有流体、头顶有流体、或这一段
	 * 正被雨淋（{@code isRainingAt(pos.above())}）都算命中。
	 *
	 * <p>命中后与 {@link #handleEnderWaterHit} 完全一致：扣 1 点耐久（创造模式豁免在
	 * {@link #wearOut} 里）+ 撒末影粒子 + 立刻结束这条模拟路径转回程。
	 *
	 * @return {@code true} 表示命中并被移除 / 转回程，调用方应停止继续处理这一条轨迹
	 */
	private boolean enderWetHitAlong(ServerLevel level, Vec3 from, Vec3 to) {
		if (!full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack()) || this.waterHandled) {
			return false;
		}
		Vec3 delta = to.subtract(from);
		double length = delta.length();
		if (length < 1.0E-6D) {
			return false;
		}
		Vec3 dir = delta.scale(1.0D / length);
		int steps = Math.max(1, (int) Math.ceil(length / 0.25D));
		BlockPos last = null;
		for (int i = 0; i <= steps; i++) {
			Vec3 at = from.add(dir.scale(length * i / steps));
			BlockPos pos = BlockPos.containing(at);
			if (pos.equals(last)) {
				continue;
			}
			last = pos;
			boolean wet = !level.getFluidState(pos).isEmpty()
					|| !level.getFluidState(pos.above()).isEmpty()
					|| level.isRainingAt(pos.above());
			if (!wet) {
				continue;
			}
			this.waterHandled = true;
			spawnEnderParticles(level, at);
			if (!this.wearOut()) {
				return true; // 耐久归零碎掉
			}
			this.beginReturn(false);
			return true;
		}
		return false;
	}

	/**
	 * 飞行中进入岩浆的处理（玩家要求，同一趟只结算一次）。
	 *
	 * <ul>
	 *   <li>铜 / 铁 / 金 / 钻石：像掉落物一样烧毁，不返还；</li>
	 *   <li>下界合金 / 重盘：完全免疫；</li>
	 *   <li>幽匿 / 末影：扣 {@value #VANILLA_LAVA_DAMAGE} 点耐久（= 原版岩浆对玩家的伤害），
	 *       末影额外撒传送粒子。</li>
	 * </ul>
	 */
	private void handleLavaHit() {
		if (this.lavaHandled || !this.isInLava()) {
			return;
		}
		this.lavaHandled = true;
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty()) {
			return;
		}
		ServerLevel serverLevel = this.level() instanceof ServerLevel sl ? sl : null;
		if (HeavyDiscReference.isHeavyDisc(stack)
				|| stack.getItem() == FullFunnyModItems.NETHERITE_THROWING_DISC.get()) {
			return;
		}
		boolean ender = EnderDiscTraits.isEnderDisc(stack);
		if (SculkDiscTraits.isSculkDisc(stack) || ender) {
			// ★ 玩家要求：扣多少 = 岩浆对玩家的伤害值（原版固定 4 点）。
			int loss = VANILLA_LAVA_DAMAGE;
			// 粒子与耐久无关：即使创造模式玩家不耗耐久，末影盘照样留下传送痕迹。
			if (ender && serverLevel != null) {
				spawnEnderParticles(serverLevel, this.position());
			}
			for (int i = 0; i < loss; i++) {
				if (!this.wearOut()) {
					return; // 耐久归零，wearOut 已经把实体移除
				}
			}
			return;
		}
		// 普通材质：和掉落物一样烧掉，播碎裂音效 + 一簇烟。
		this.setDiscStack(ItemStack.EMPTY);
		if (serverLevel != null) {
			serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
					SoundEvents.ITEM_BREAK.value(), SoundSource.PLAYERS, 0.8F, 1.0F);
			serverLevel.sendParticles(ParticleTypes.SMOKE,
					this.getX(), this.getY(), this.getZ(), 12, 0.25D, 0.25D, 0.25D, 0.05D);
		}
		this.discard();
	}

	/**
	 * 沿途挖掉<b>硬度 0</b> 的可破坏方块：藤蔓 / 地衣 / 草 / 花 / 火把 等，
	 * 飞盘穿过它们、<b>不弹射</b>；TNT 例外，保持原版弹射。
	 *
	 * <p>这些方块大多<b>没有碰撞箱</b>，{@code ClipContext.Block.COLLIDER} 的方块射线
	 * 根本不会命中它们 —— 飞盘本来就穿过去了，只是不会破坏。所以这里沿本刻飞行线段
	 * 自己采样一遍。
	 *
	 * <p>有碰撞箱、硬度又是 0 的方块（TNT 这类）会在 clip 命中点停下，本方法只扫到命中点为止、
	 * 覆盖不到它 —— 正好保持「TNT 照旧弹射」。
	 *
	 * <h3>掉落物（玩家要求）</h3>
	 * <p>以前是 {@code destroyBlock(pos, false)}：像剑割草一样只碎掉、<b>不掉物品</b>。
	 * 现在按「玩家空手挖掉它」结算掉落物（见 {@link DiscMining#dropAsIfMined}）：
	 * <ul>
	 *   <li>空手挖掉什么就掉什么；</li>
	 *   <li>飞盘带<b>精准采集</b>就掉方块本体（如草方块掉草方块本身）；</li>
	 *   <li>挖掘等级由材质决定（末影 = 铁、幽匿 = 钻石、重盘 = 下界合金）。</li>
	 * </ul>
	 *
	 * <p>★ 破坏方块<b>不触发弹射</b>：本方法只移除方块，弹性反弹由 {@link #bounce} 那边
	 * 处理，而「硬度 0 ⇒ 无碰撞箱 ⇒ clip 不命中」这条天然保证了它不会被当成撞墙。
	 */
	private void breakBlocksAlong(Vec3 from, Vec3 to) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		Vec3 delta = to.subtract(from);
		double length = delta.length();
		if (length < 1.0E-6D) {
			return;
		}
		ItemStack discStack = this.getDiscStack();
		boolean silkTouch = DiscMining.hasSilkTouch(serverLevel.registryAccess(), discStack);
		Vec3 dir = delta.scale(1.0D / length);
		// 0.25 格步长：再薄的方块（藤蔓 / 地衣贴墙只有 1 格厚）也至少被采样到一次。
		int steps = Math.max(1, (int) Math.ceil(length / 0.25D));
		BlockPos last = null;
		for (int i = 0; i <= steps; i++) {
			Vec3 point = from.add(dir.scale(length * i / steps));
			BlockPos pos = BlockPos.containing(point);
			if (pos.equals(last)) {
				continue;
			}
			last = pos;
			BlockState state = serverLevel.getBlockState(pos);
			if (state.isAir() || state.is(Blocks.TNT)) {
				continue;
			}
			// ★ 只有硬度 0 的方块挖得动（藤蔓 / 草 / 花 / 火把…）；-1（不可破坏）自动排除。
			//   冲击 / 动量增加都不改变这个范围 —— 它们只管击退与速度 / 伤害。
			if (!DiscMining.canBreak(serverLevel, pos, state)) {
				continue;
			}
			// ★ 先取方块实体（箱子 / 熔炉这类要带内容物掉落），再结算掉落、最后才移除方块。
			BlockEntity blockEntity = state.hasBlockEntity() ? serverLevel.getBlockEntity(pos) : null;
			DiscMining.dropAsIfMined(serverLevel, pos, state, blockEntity, discStack, silkTouch);
			serverLevel.destroyBlock(pos, false);
		}
	}

	/**
	 * 飞盘飞回主人玩家碰撞箱（外扩 0.25 格，与长矛戳击同口径）→ 立刻回收。
	 *
	 * <p>出手点本身就在扩后的箱子里，所以必须先确认飞出去过（{@link #ownerBoxArmed}），
	 * 才认这一次的「飞回来」；否则刚扔出去就会当场被收回。
	 *
	 * @return true 表示已经开始回收，本 tick 不再继续飞行
	 */
	private boolean tryOwnerBoxCatch(Vec3 from, Vec3 to) {
		Entity owner = this.getOwner();
		if (!(owner instanceof Player player) || !player.isAlive()
				|| this.getCollectTicks() > 0) {
			return false;
		}
		AABB box = player.getBoundingBox().inflate(0.25D);
		boolean inBox = box.contains(this.position()) || box.clip(from, to).isPresent();
		// ★ 回程撞墙反弹后飞盘同样会穿过玩家：这道判定不能只在去程生效，
		//   否则它就穿过去、靠 homingDelay 再飞 7 刻到玩家背后，看起来像「绕后回收」。
		//   flightTicks>=3 是贴脸墙时的备用武装条件（飞盘可能一直没离开过箱子）。
		if (!this.ownerBoxArmed && (!inBox || this.flightTicks >= 3)) {
			this.ownerBoxArmed = true;
			return false;
		}
		if (!inBox || !this.ownerBoxArmed) {
			return false;
		}
		this.beginCollect();
		return true;
	}

	/** 转入回程（统一入口：清命中表 + 播放回旋音效）。 */
	private void beginReturn() {
		this.beginReturn(true);
	}

	/**
	 * @param clearHits 是否清空「本段飞行已命中」表。
	 *                  <ul>
	 *                    <li>{@code true}（超时 / 撞地）：清空，回程路上可以再打一遍；</li>
	 *                    <li>{@code false}（砸中生物立刻回手）：<b>保留</b>，
	 *                        否则飞盘回程会从刚打完的目标身上再刮一次伤害。</li>
	 *                  </ul>
	 */
	private void beginReturn(boolean clearHits) {
		if (this.returning) {
			// ★ 已经在回程：只补一次音效之外什么都别做。
			//   以前这里先把 returnTicks 清零、再 return —— 回程路上每砸中一只新怪
			//   （回程仍会结算伤害）就重置一次倒计时，飞盘永远「刚掉头」，
			//   玩家看到的就是「弹射完一直回不到手里」。倒计时只在真正转入回程时清零。
			return;
		}
		this.returnTicks = 0;
		this.returning = true;
		// 撞墙后的寻猎窗口随回程一起作废（窗口本就只在去程生效）。
		this.huntBounceBoostTicks = 0;
		// 回程撞墙计数：只在真正转入回程时清零（和 returnTicks 同一处）。
		this.returnBounces = 0;
		// 回程进展看门狗：同样只在真正转入回程时归零。
		this.bestReturnDistance = Double.MAX_VALUE;
		this.returnStallTicks = 0;
		// ★ 回程不再算「俯冲」：砸地那一下是先 beginReturn 再往回飞的，
		//   如果 diving 还留着，飞盘贴着地面那一两刻会一次次撞到同一格方块，
		//   每刻重放一次「砸地重击」的音效 + 碎块 + 尘暴（玩家报的重复触发 bug）。
		//   置假之后，回程撞墙交给下面的 bounce()（它自带 homingDelay，弹一下再继续回家）。
		this.diving = false;
		// 回程一定不再弹射：风爆状态留着会让 canHitEntity 一直拒绝命中
		this.windRising = false;
		if (clearHits) {
			this.hitEntityIds.clear();
		}
		this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
				FullFunnyModSounds.DISC_RETURN.get(), SoundSource.PLAYERS, 0.6F, 1.15F);
	}

	/** 沿当前飞行方向 {@link #EMPTY_AHEAD_DISTANCE} 格内是否没有任何实心方块。 */
	private boolean noObstacleAhead() {
		Vec3 heading = this.getDeltaMovement();
		if (heading.lengthSqr() < 1.0E-8D) {
			return false;
		}
		Vec3 here = this.position();
		Vec3 there = here.add(heading.normalize().scale(EMPTY_AHEAD_DISTANCE));
		BlockHitResult hit = this.level().clipIncludingBorder(
				new ClipContext(here, there, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		return hit.getType() == HitResult.Type.MISS;
	}

	/**
	 * 沿当前航向（<b>反射后的新方向</b>）{@link #EMPTY_AHEAD_DISTANCE} 格内还有没有可撞之物 ——
	 * <b>生物或方块都算</b>（玩家要求「方块也要检测」）：前方有生物可打、或有实心方块可弹，
	 * 都当作「前方还有东西可撞」，保持去程、不提前回收。
	 *
	 * <p>玩家报的 bug：撞墙反射出去的航线上明明站着一只生物，飞盘却当场掉头回手。
	 * 因为 {@link #noObstacleAhead()} 是<b>纯方块</b>射线 —— 反射方向没有方块、只有生物时，
	 * 它照样返回 {@code true}，智能回收就把这一趟掐断了。
	 *
	 * <p>这里用与 {@link #hitEntitiesAlong} 完全相同的口径做前瞻：
	 * {@link #canHitEntity}（主人 / 同阵营 / 弹射物免疫 / 风爆上升期都会挡掉）、
	 * {@link #shouldPassThrough}（重盘爬升期直接从锁定目标身上穿过去）、
	 * 以及同样的 {@code 0.3} 格包围盒膨胀 + 线段求交。
	 * 只要这条线段真的会擦到一只生物，就当作「前方还有东西可撞」，不提前回收。
	 *
	 * <p>注意这是<b>每刻</b>判定：飞盘沿反射方向前进时，更远的目标会逐渐进入这 6 格的窗口，
	 * 所以它会在「还能撞到东西」的整段路上保持去程，而不是只多看一刻。
	 * <p>★ 方块走 {@link #noObstacleAhead()} 的 COLLIDER 射线（前方有实心方块即命中）；
	 * 生物走上面的 28° 锥前瞻。两者取「或」，缺一不可地覆盖「飞向墙」与「飞向怪」两种去程。
	 */
	private boolean hasTargetAhead() {
		// ★ 玩家要求：沿途「看路径决定继续飞还是回收」时方块也要算「前方有东西可撞」——
		//   正飞向一面墙的飞盘下一刻本来要撞墙弹射，不能被当成「飞向空旷」提前回收。
		//   （两个调用点：前方空旷回收判定、撞墙后接近飞行上限回收判定。）
		if (!this.noObstacleAhead()) {
			return true;
		}
		if (this.findRicochetAssistTarget(this.getDeltaMovement(), this.position()) != null) {
			return true;
		}
		// ★ 功能 2：撞墙后的跟踪窗口内，锁定目标算「前方有目标」，即使它偏离反射线
		//   超过 28°（28° 锥只认反射线附近的生物，认不出玩家瞄的那只）。这样智能回收
		//   和「接近飞行上限就回手」都不会在刚弹向锁定目标的那一程把它掐断。
		if (this.huntBounceBoostTicks > 0 && !this.returning && !this.firstHitDone) {
			LivingEntity locked = this.lockedTarget;
			if (locked != null && locked.isAlive() && !locked.isRemoved()
					&& this.isValidSmashTarget(locked)
					&& !this.hitEntityIds.contains(locked.getId())
					&& this.position().distanceToSqr(locked.getBoundingBox().getCenter())
							<= this.reach() * this.reach()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 反射航向附近的「可弹射生物」（玩家要求的手感修正，统一给反射前瞻与方向修正用）。
	 *
	 * <p>条件：{@link #EMPTY_AHEAD_DISTANCE} 格内、与航向夹角不超过
	 * {@link #RICOCHET_ASSIST_COS}（28°）、视线通畅、这一趟还没打过；取最近的一只。
	 * 角度上限让「反射线没正对生物」也能弹到，又不至于退化成全场自动索敌。
	 */
	private @Nullable LivingEntity findRicochetAssistTarget(Vec3 heading, Vec3 origin) {
		if (heading.lengthSqr() < 1.0E-8D) {
			return null;
		}
		Vec3 dir = heading.normalize();
		Vec3 to = origin.add(dir.scale(EMPTY_AHEAD_DISTANCE));
		AABB area = new AABB(origin, to).inflate(1.0D);
		LivingEntity best = null;
		double bestDist = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living) || this.shouldPassThrough(living)) {
				continue;
			}
			if (!this.isValidSmashTarget(living) || !this.hasClearShot(living)) {
				continue;
			}
			Vec3 delta = living.getBoundingBox().getCenter().subtract(origin);
			double dist = delta.length();
			if (dist > EMPTY_AHEAD_DISTANCE || dist < 1.0E-4D) {
				continue;
			}
			if (delta.scale(1.0D / dist).dot(dir) < RICOCHET_ASSIST_COS) {
				continue;
			}
			if (dist < bestDist) {
				bestDist = dist;
				best = living;
			}
		}
		return best;
	}

	/**
	 * 用主人<b>这一刻与上一刻的位置差</b>推算其真实移动速度，供回程拦截与捡起动画使用。
	 *
	 * <p>每 tick 调一次。第一 tick（还没有上一刻位置）时速度为 0，之后就是权威的位置差。
	 * 换成位置差是因为服务端玩家 {@code getDeltaMovement()} 不可靠（见 {@link #lastOwnerPos}）。
	 */
	private void updateOwnerMotion(Entity owner) {
		if (owner == null) {
			this.ownerMotion = Vec3.ZERO;
			this.lastOwnerPos = null;
			return;
		}
		Vec3 now = owner.position();
		if (this.lastOwnerPos != null) {
			Vec3 delta = now.subtract(this.lastOwnerPos);
			// 排除传送 / 重生这类瞬间大跳（> 2 格），否则飞盘会朝错误方向猛冲
			this.ownerMotion = delta.lengthSqr() < 4.0D ? delta : Vec3.ZERO;
		}
		this.lastOwnerPos = now;
	}

	/** 当前应使用的速度向量（去程 = 恒定速度；回程 = 朝主人归位）。 */
	private Vec3 currentVelocity() {
		if (!this.returning) {
			// ★ 风爆：先把飞盘往上顶 8 × 等级 格
			if (this.windRising) {
				return this.windRiseVelocity();
			}
			// ★ 风爆之后的下砸：先水平追踪目标，追上头顶再垂直砸下去（全程不索敌其它怪）。
			if (this.windPlunge) {
				return this.windPlungeVelocity();
			}
			// ★ 重盘本体 / 借用重盘的普通飞盘：去程改走「先爬升、再俯冲」的重盘式寻路
			if (this.heavyPathing) {
				return this.heavyPathVelocity();
			}
			// ★ 普通飞盘的「寻猎」：出手速度不变，靠近锁定目标后才平滑转向它。
			//   只改方向、不改速度大小（见 huntFlightVelocity()）；飞行途中绝不重新搜怪。
			//   远距离锁定目标不影响出手航向 —— 玩家朝哪扔就先往哪飞。
			//   普通飞盘一命中就回手，所以转向必须在飞行途中就生效（和重盘「首击后才开」不同）。
			if (this.huntingLevel > 0) {
				Vec3 hunted = this.huntFlightVelocity();
				if (hunted != null) {
					return hunted;
				}
			}
			return this.getDeltaMovement().normalize().scale(this.speed);
		}

		Entity owner = this.getOwner();
		if (owner == null || !owner.isAlive()) {
			// ★ 发射器发射的飞盘：回程目标就是发射器本身（玩家要求「最终试图回到发射器」）。
			//   到站后优先塞回容器，塞不进去才掉在原地（见 absorbIntoDispenser）。
			BlockPos dispenser = this.dispenserReturn;
			if (dispenser != null) {
				Vec3 home = Vec3.atCenterOf(dispenser);
				if (this.position().distanceTo(home) <= RETURN_CATCH_RADIUS + 0.5D) {
					this.absorbIntoDispenser(dispenser);
					return Vec3.ZERO;
				}
				return home.subtract(this.position()).normalize().scale(this.returnSpeed);
			}
			// ★ 旋风发射器发射的飞盘：回程目标是那台发射器<b>实体</b>（玩家要求
			//   「旋风发射器也能像发射器这样发射飞盘」——发射器是方块，它是实体，所以记 UUID）。
			java.util.UUID launcherId = this.launcherReturn;
			if (launcherId != null) {
				WhirlwindLauncherEntity launcher = this.findLauncher(launcherId);
				if (launcher == null || launcher.isRemoved()) {
					// 发射器已经被回收 / 掉进虚空：就地掉落，不能凭空消失。
					this.dropDisc();
					return Vec3.ZERO;
				}
				Vec3 home = launcher.getBoundingBox().getCenter();
				if (this.position().distanceTo(home) <= RETURN_CATCH_RADIUS + 0.8D) {
					this.absorbIntoLauncher(launcher);
					return Vec3.ZERO;
				}
				return home.subtract(this.position()).normalize().scale(this.returnSpeed);
			}
			// ★ 主人死亡：飞回主人临死时记下的「返回地点」，到了才掉成物品。
			Vec3 landing = this.ownerDeathReturnPos;
			if (landing == null) {
				// 没有主人 / 没记下返回点（例如指令掷出）：就地掉落兜底。
				this.dropDisc();
				return Vec3.ZERO;
			}
			Vec3 delta = landing.subtract(this.position());
			double distance = delta.length();
			if (distance <= RETURN_CATCH_RADIUS) {
				this.dropDisc();
				return Vec3.ZERO;
			}
			return delta.normalize().scale(this.returnSpeed);
		}

		Vec3 target = owner.getEyePosition().add(0.0D, -0.3D, 0.0D);
		double distance = this.position().distanceTo(target);
		if (distance <= RETURN_CATCH_RADIUS) {
			// ★ 不再一进入接取半径就凭空消失，而是先播「捡起」动画（见 tickCollectAnimation）。
			this.beginCollect();
			return Vec3.ZERO;
		}

		// ★ 兜底：贴到主人身边却一直"进不去"（主人背靠墙、飞盘被挡在同一格的另一侧，
		//   或者就卡在接取半径外一点点反复修正）——连续 NEAR_OWNER_TIMEOUT 刻都在
		//   NEAR_OWNER_RADIUS 内就直接收手，避免绕着主人转圈。
		if (distance <= NEAR_OWNER_RADIUS) {
			if (++this.nearOwnerTicks > NEAR_OWNER_TIMEOUT) {
				this.beginCollect();
				return Vec3.ZERO;
			}
		} else {
			this.nearOwnerTicks = 0;
		}

		if (this.homingDelay > 0) {
			Vec3 bounced = this.getDeltaMovement();
			Vec3 toward = target.subtract(this.position());
			boolean away = bounced.lengthSqr() > 1.0E-8D && toward.lengthSqr() > 1.0E-8D
					&& bounced.normalize().dot(toward.normalize()) <= 0.0D;
			if (away) {
				// ★ 反弹方向背对主人：不再顺着它飞满 7 刻冲到玩家背后，
				//   立刻结束宽限转入正常归航（玩家报的「飞到后方再飞回来」）。
				this.homingDelay = 0;
			} else {
				this.homingDelay--;
				return bounced.lengthSqr() < 1.0E-8D
						? toward.normalize().scale(this.returnSpeed)
						: bounced.normalize().scale(this.returnSpeed);
			}
		}

		// ★ 寻路优化 1：按"下一步能不能不撞墙"挑方向。
		//   旧实现是每刻直视主人眼睛直线追，贴墙时会出现「一步撞墙→反弹→又对准墙」的抖动，
		//   视觉上就是原地抽搐 / 绕着墙角来回蹭。
		Vec3 desired = target.subtract(this.position());
		Vec3 heading = desired.lengthSqr() < 1.0E-8D ? this.getDeltaMovement() : desired.normalize();
		// ★ 近身（HOMING_DIRECT_RADIUS 内）不做避障改向：这个距离的射线终点就在主人胸口，
		//   很容易蹭到他脚下的方块被判"被挡"，pickClearHeading 就把方向掰到侧上方 ——
		//   飞盘在玩家身边绕圈 / 朝外飞，看起来就是"追不上"。近身直取即可。
		if (distance > HOMING_DIRECT_RADIUS
				&& !this.pathIsClear(heading, Math.min(distance, this.returnSpeed))) {
			heading = this.pickClearHeading(heading);
		}

		// ★ 寻路优化 2：速度带方向平滑（转向有惯性），避免"每刻瞬间掉头"的瞬移感。
		//   ★ 但近身（HOMING_DIRECT_RADIUS 内）必须直取主人胸口：再平滑就会绕出一道弧线，
		//     从侧面 / 背后贴上去 —— 玩家反馈的「有时会绕到玩家身后」。
		Vec3 current = this.getDeltaMovement();
		if (distance > HOMING_DIRECT_RADIUS && current.lengthSqr() > 1.0E-8D) {
			Vec3 smoothed = current.normalize().lerp(heading, HOMING_TURN_SMOOTHING);
			if (smoothed.lengthSqr() > 1.0E-8D) {
				heading = smoothed.normalize();
			}
		}

		// ★ 玩家要求「往返全程时长恒定」：回程速度不再按距离给加成，
		//   而是<b>按剩余时间反推</b> —— 剩余多远就分给剩余刻数，
		//   这样无论在多远掉头，都恰好用 returnPhaseTicks 刻飞回。
		//   returnPhaseTicks 会被弹射按 RICOCHET 次数适当延长（见 extendAfterBounce）。
		// 回程已经走了多少刻（用于按剩余时间反推速度）
		this.returnTicks++;
		int ticksLeft = Math.max(1, this.returnPhaseTicks - this.returnTicks);
		double chase = distance / ticksLeft;
		// 速度下限：极远时也不至于慢到像飘；上限避免一帧飞穿。
		chase = Math.max(chase, this.returnSpeed * 0.5D);
		chase = Math.min(chase, Math.max(this.returnSpeed, distance));
		// ★ 再压一道硬上限：剩余刻数被钳到 1 时 chase 会等于整段距离（实测 285 格/刻），
		//   结果每刻都「一步顶到墙上 → 反弹 → 再顶」，看起来就是卡在墙角抽搐。
		//   钳到 MAX_HOMING_STEP 后，远距离只是「多飞几刻」，几何也正常。
		chase = Math.min(chase, MAX_HOMING_STEP);

		// ★ 最后一段不要冲过头：按「剩余距离 - 接取半径」收敛，飞盘正好停在主人胸前。
		//
		//   ★★ 但<b>不能只按剩余距离减速</b> —— 玩家报的 BUG「到玩家附近时收回还没我走路快」
		//   就是这里造成的：主人一边跑，飞盘每刻只走「剩余距离」那一点点，主人跑掉多少、
		//   间距就重新变成多少，平衡下来飞盘的速度恰好等于主人的移动速度（疾跑 0.28 格/刻），
		//   于是它吊在身后约 0.8 格处怎么都进不了接取半径，最后靠 NEAR_OWNER_TIMEOUT
		//   那 20 刻兜底才被强行收回来 —— 看起来就是「跟着我慢慢飘了一秒」。
		//
		//   修法：把「主人正在远离飞盘的速度」({@code closing}) 加回 allowance。一步走完
		//   {@code remaining + closing} 之后，飞盘正好落在主人**新位置**胸前
		//   {@link #RETURN_CATCH_RADIUS} 处，下一 tick 立刻收手，任何速度的主人都追得上。
		//   ★ 用飞盘自己推算的主人移动速度（位置差，权威）—— 旧的
		//     {@code owner.getDeltaMovement()} 在服务端玩家身上经常是 0，导致 closing 恒为 0、
		//     补偿形同虚设，飞盘永远追不上边走边退的玩家。
		Vec3 ownerMotion = this.ownerMotion;
		double closing = Math.max(0.0D, ownerMotion.dot(heading));
		double remaining = distance - RETURN_CATCH_RADIUS;
		if (remaining < chase) {
			chase = Math.min(chase, remaining + closing + 0.05D);
		}
		return heading.scale(chase);
	}

	/**
	 * 首次服务端 tick 时确定这一趟的「重盘」身份。
	 *
	 * <p><b>只有重盘本体</b>走「贴近目标 → 爬到头顶 → 俯冲」寻路，砸击直接用自身附魔；
	 * <b>借用攻击已移除</b>：其它飞盘即使背包里有重盘，也各走自己的直线 / 反弹轨迹，
	 * 不会借重盘的寻路、重击或附魔。
	 */
	private void initHeavyMode() {
		if (this.heavyInit) {
			return;
		}
		this.heavyInit = true;
		this.apexY = this.getY();
		// 记下出手方向：目标筛选时用它当「航路轴」（俯冲时速度朝下，不能当"前方"用）
		Vec3 initial = this.getDeltaMovement();
		this.launchDirection = initial.lengthSqr() > 1.0E-8D ? initial.normalize() : this.getViewVector(1.0F);
		ItemStack stack = this.getDiscStack();
		if (HeavyDiscReference.isHeavyDisc(stack)) {
			this.heavySelf = true;
			this.enableHeavyPathing();
		} else {
			// ★ 普通飞盘：出手锁定了远方生物时，去程留空也按目标距离放宽。
			//   以前去程固定 FLIGHT_PHASE_TICKS（24 刻 × 1.15 ≈ 27.6 格）就掉头回手，
			//   而指示器 / 出手锁定按材质射程（铁 32 / 钻石 40 / 金 64 格）——
			//   于是目标在 28 格外时出现「指示器满盘、飞盘也锁定了它，却半路回手打不到」
			//   （玩家报的「满盘却打不到固定靶」）。这里补齐普通飞盘的按距离放宽，
			//   与重盘 enableHeavyPathing 同口径。
			//   ★ 只在真的锁定了目标时才放宽；没瞄人（空扔 / 对着地面）时仍走固定
			//     往返时长，玩家「未击中时往返全程恒定」的要求不变。
			if (this.lockedTarget != null && this.lockedTarget.isAlive()
					&& !this.lockedTarget.isRemoved()) {
				double distance = this.position().distanceTo(this.lockedTarget.position());
				int needed = (int) Math.ceil(distance / LAUNCH_SPEED) + 8;
				this.maxFlightTicks = Math.min(Math.max(this.maxFlightTicks, needed), MAX_LIFE / 2);
			}
		}
		// ★ 幽匿飞盘：只有本体生效（借用攻击已移除）。
		this.initSculkMode(stack);
		// ★ 飞盘附魔：动量增加 / 寻猎（只读这一枚飞盘自身的附魔）。
		this.readDiscEnchantments(stack);
		// ★ 材质射程决定去程留空时间：射程只是「能锁多远的怪 / HUD 画不画满盘」，
		//   如果留空时间还是固定的 {@link #DEFAULT_FLIGHT_TICKS}（22 刻 ≈ 25 格），
		//   那金飞盘 64 格的射程就是空话 —— 飞盘会在半路自己掉头回手。
		//   所以按「射程 ÷ 出手初速」给足刻数，再加 4 刻余量（爬升 / 抖动 / 轻微减速）。
		// ★ 玩家要求「往返全程时长恒定」：去程不再按射程放宽，统一 FLIGHT_PHASE_TICKS。
		//   （原来按 reach()/LAUNCH_SPEED 延长，导致金飞盘比铜飞盘飞得久得多。）
		// ★ 发射器发射的飞盘射程只有原来的 rangeScale 倍（玩家要求 0.25），
		//   这里按「射程 ÷ 出手初速」换算成刻数；玩家投掷 rangeScale = 1，行为不变。
		int rangeTicks = this.rangeScale == 1.0D
				? FLIGHT_PHASE_TICKS
				: Math.max(2, (int) Math.ceil(this.reach() / LAUNCH_SPEED));
		// ★ 重盘式寻路要「接近 → 爬升 → 俯冲」<b>三段</b>，{@code enableHeavyPathing()} 专门
		//   给它留了 {@link #HEAVY_FLIGHT_TICKS}（48 刻）。以前这里<b>无条件覆盖</b>，
		//   把 48 冲成 24（玩家投掷）/ 11（发射器 0.25 倍射程）——
		//   于是重盘永远走不完爬升段：飞盘还没升到悬停高度就超时回程，
		//   看起来就是「平飞、不走特殊飞行」。
		//   这正是玩家报的「被发射器发射的重盘没有走特殊飞行方法」的根因之一。
		//   现在重盘取两者较大值，普通飞盘完全不受影响。
		this.maxFlightTicks = this.heavyPathing
				? Math.max(this.maxFlightTicks, rangeTicks)
				: rangeTicks;
		// ★ 对着方块扔（重盘式寻路）：要「飞过去 + 升起来 + 砸下去」，默认 22 / 48 刻可能不够，
		//   按瞄准点距离放宽留空时间，否则飞到一半就超时回程、永远砸不到那个点。
		// ★ 同上：对着方块扔也只给固定去程时长，不再按距离放宽（但不能把重盘的 48 刻压回 24）
		if (this.aimPoint != null && this.heavyPathing) {
			this.maxFlightTicks = Math.max(this.maxFlightTicks, FLIGHT_PHASE_TICKS);
		}
		// 每次出手随机一个爬升时长：有时飞得高、有时低 —— 对应玩家说的「有时候朝上飞」
		this.climbTargetTicks = HEAVY_CLIMB_MIN_TICKS
				+ this.random.nextInt(HEAVY_CLIMB_MAX_TICKS - HEAVY_CLIMB_MIN_TICKS + 1);
	}

	/**
	 * 维护「飞盘自己的摔落距离」基准 {@link #apexY}，并在入水瞬间按玩家同口径重置。
	 *
	 * <p>每刻照常记录飞行最高点；但在「从空气进入水」的那一刻，把基准压回飞盘当前高度，
	 * 等价于玩家入水时 {@code resetFallDistance()}。这样之后在水下砸中生物时，
	 * {@link #prepareSmash} 算出的落差只从入水点起算，而不是入水前攒下的空中高点，
	 * 于是「重盘在水里也能触发重击（猛击）」不再发生。
	 *
	 * <p>只在入水那一下重置一次（{@link #apexWasInWater}），泡在水里继续游动 / 上浮时
	 * 不重复压低基准 —— 和玩家一样，只有「落水的那一下」清零，不是泡着就一直清零。
	 */
	private void updateSmashApexForWater() {
		boolean inWater = this.isInWater();
		if (inWater && !this.apexWasInWater) {
			// 刚落水：把最高点基准压到当前高度，清掉入水前在空中攒下的落差。
			this.apexY = this.getY();
		}
		this.apexWasInWater = inWater;
		if (!inWater) {
			// 正常飞行：照常累积最高点。
			this.apexY = Math.max(this.apexY, this.getY());
		}
	}

	/**
	 * 主动寻向弹射：弹射额度还没用尽、但前方既没方块也没生物时，主动挑一个方向再弹一次，
	 * 而不是直接掉头回手 —— 玩家要求「实在找不到目标了再回收」。
	 *
	 * <p>触发条件是去程的两条「提前收回」判定（飞行时长到顶 / 前方空旷）：
	 * 额度已尽时照旧 {@link #beginReturn()}；还有额度时改走这里。
	 * <p>★ <b>目标选择</b>（玩家新规则）：<b>只有带寻猎（{@code huntingLevel > 0}）才会主动转向攻击生物</b> ——
	 * 寻猎优先找生物（{@link #findSeekTarget}，360° 全向、半径按 {@link #seekRadius()}：材质阶梯 6~16 格
	 * + 寻猎 0.5+n、视线通畅、这一趟没打过、最近优先且有粘性防反复换目标），找不到才弹墙。
	 * <b>非寻猎只弹墙（{@link #findNearestBounceFace}），绝不 seekLivingDir 找生物转向</b>：
	 * 它在空中的行为是「边飞边算路径看是否回收」（{@link #hasTargetAhead()} 沿航向前瞻，
	 * 前方路径上有可撞生物就保持直线继续飞，没有才回收），不是「突然转向攻击生物」。
	 * 这修掉了「非寻猎飞盘半路被侧后方的怪勾走、突然拐弯攻击」的 bug —— 折返攻击是寻猎专属特性。
	 * 没有可弹方向（非寻猎没墙 / 寻猎既没生物也没墙）才算「实在找不到目标」、交回调用方正常回收。
	 *
	 * @return {@code true} 表示已经主动弹了一次（并计了一次额度），调用方<b>不要</b>再收回
	 */
	private boolean tryElasticSeekRicochet() {
		if (this.returning || this.heavyPathing
				|| this.windRising || this.windPlunge) {
			return false;
		}
		// 额度已尽 ⇒ 交回调用方，正常走 beginReturn。
		if (this.ricochets >= this.maxRicochets()) {
			return false;
		}

		Vec3 here = this.position();
		Vec3 heading = this.getDeltaMovement();
		if (heading.lengthSqr() < 1.0E-8D) {
			heading = this.getViewVector(1.0F);
		}
		Vec3 dir = null;

		// ★ 玩家新规则：只有寻猎才主动转向攻击生物；非寻猎只弹墙、绝不找生物转向 ——
		//   寻猎（huntingLevel > 0）：先找生物、找不到再弹墙；
		//   非寻猎：只弹墙，空中靠 hasTargetAhead()「边飞边算路径看是否回收」，不改方向。
		//   「空中检测到怪物折返攻击」是寻猎专属特性，修掉「非寻猎被怪勾走突然拐弯」的 bug。
		boolean hunting = this.huntingLevel > 0;
		boolean wallShot = false; // 本次最终选的是弹墙还是弹生物（弹生物不参与拐角防抖）
		if (hunting) {
			// 寻猎：先找 360° 全向、视线通畅、这一趟没打过的最近生物，找不到再弹墙。
			dir = this.seekLivingDir(here, heading);
			if (dir == null) {
				dir = this.findNearestBounceFace(here, heading);
				wallShot = dir != null;
			}
		} else {
			// ★ 非寻猎：只弹墙，绝不主动转向攻击生物 ——「空中检测到怪物折返攻击」是寻猎专属特性。
			//   空中的回收判定走 hasTargetAhead()：沿当前航向前瞻，路径上有可撞生物就保持直线继续飞，
			//   没有才回收；全程不改方向，不因为侧后方的怪突然拐弯。
			dir = this.findNearestBounceFace(here, heading);
			wallShot = dir != null;
			// 没墙可弹 ⇒ 交回调用方回收，绝不 seekLivingDir 找生物转向。
		}
		if (dir == null) {
			return false; // 周围实在没有可弹目标：正常回收，避免凭空乱弹。
		}
		// ★ 玩家报的 BUG：卡在拐角来回弹白耗弹射次数。弹墙前先记点，若判定原地打转，
		//   直接交回调用方回收（不 ricochets++、不延寿）。
		if (wallShot && this.noteWallBounce(here)) {
			return false;
		}

		// ★ 玩家要求：弹墙 / 弹到另一只生物时，先清掉「这一趟已打过」的所有生物标签，
		//   否则之前打过的生物一直被索敌排除，弹射次数还没用完就找不到目标、白白回收。
		//   清表后这一程命中生物会自然重新打标签（见 hitEntitiesAlong）。
		this.hitEntityIds.clear();
		// 执行一次和撞墙 / 撞生物同口径的弹射：加速、转向、计数、宽限、延长飞行。
		dir = dir.add(0.0D, ENTITY_RICOCHET_LIFT, 0.0D).normalize();
		this.applyRicochetSpeed();
		this.setDeltaMovement(dir.scale(this.speed));
		this.ricochets++;
		this.ricochetGraceTicks = RICOCHET_GRACE_TICKS;
		this.extendAfterBounce();
		this.level().playSound(null, here.x, here.y, here.z,
				FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.5F, 1.5F);
		if (this.level() instanceof ServerLevel serverLevel) {
			Vec3 spark = here.add(dir.scale(0.35D));
			serverLevel.sendParticles(ParticleTypes.CRIT, spark.x, spark.y, spark.z,
					5, 0.15D, 0.15D, 0.15D, 0.12D);
		}
		return true;
	}

	/**
	 * 主动寻向的搜索半径（格）= <b>材质阶梯基础</b> + <b>寻猎增幅</b>（玩家指定口径）。
	 *
	 * <p>基础按飞盘材质：铜 6 / 铁·末影 8 / 钻石 10 / 下界合金·重盘 12 / 金 16；
	 * 寻猎再加 {@code 0.5 + n}（n = 寻猎等级，无寻猎为 0）。
	 * 弹力不再影响此半径，只加反弹次数（{@link #maxRicochets()}）。
	 * 注意这是「主动寻向 / 追击索敌」半径，既不是材质射程（{@link DiscReach}），
	 * 也不是命中后的弹射半径（{@link #entityRicochetRadius()}）。
	 */
	private double seekRadius() {
		return seekRadiusForMaterial(this.getDiscStack()) + this.seekHuntingBonus();
	}

	/**
	 * 主动寻向半径的材质阶梯（格）。铜 6 / 铁·末影 8 / 钻石 10 / 下界合金·重盘 12 / 金 16。
	 * 幽匿没有单列档位，按射程同档归入钻石 10；认不出的盘兜底下界合金 12。
	 */
	private static double seekRadiusForMaterial(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return SEEK_RADIUS_NETHERITE;
		}
		Item item = stack.getItem();
		if (item == FullFunnyModItems.COPPER_THROWING_DISC.get()) {
			return SEEK_RADIUS_COPPER;
		}
		if (item == FullFunnyModItems.IRON_THROWING_DISC.get()
				|| item == FullFunnyModItems.ENDER_THROWING_DISC.get()) {
			return SEEK_RADIUS_IRON;
		}
		if (item == FullFunnyModItems.DIAMOND_THROWING_DISC.get()
				|| item == FullFunnyModItems.SCULK_THROWING_DISC.get()) {
			return SEEK_RADIUS_DIAMOND;
		}
		if (item == FullFunnyModItems.NETHERITE_THROWING_DISC.get()
				|| item == FullFunnyModItems.MACE_THROWING_DISC.get()) {
			return SEEK_RADIUS_NETHERITE;
		}
		if (item == FullFunnyModItems.GOLDEN_THROWING_DISC.get()) {
			return SEEK_RADIUS_GOLD;
		}
		return SEEK_RADIUS_NETHERITE;
	}

	/** 寻猎对主动寻向半径的增幅：{@code 0.5 + n} 格（n = 寻猎等级，无寻猎为 0）。 */
	private double seekHuntingBonus() {
		if (this.huntingLevel <= 0) {
			return 0.0D;
		}
		return SEEK_RADIUS_HUNTING_BASE + this.huntingLevel;
	}

	/**
	 * 主动寻向扇形半角的余弦：初始张角 {@value #SEEK_CONE_BASE_DEGREES}°（半角 180°，余弦 -1 ⇒ 全向都通过），
	 * 弹力每级 +{@value #SEEK_CONE_PER_ELASTIC}° 已被 360° 封顶（无实际变化），返回 {@code cos(张角/2)}。
	 * 半角超过 90° 后余弦为负，意味着连侧后方都能纳入搜索 —— 这正是「不能少」的宽口径。
	 */
	private double seekConeCos() {
		double degrees = Math.min(360.0D,
				SEEK_CONE_BASE_DEGREES + SEEK_CONE_PER_ELASTIC * Math.max(0, this.elasticityLevel));
		return Math.cos(Math.toRadians(degrees * 0.5D));
	}

	/**
	 * 主动寻向要找的生物：在 {@link #seekRadius()} 半径内、与当前航向夹角不超过
	 * {@link #seekConeCos()}（半角 180° = 全向）范围内，挑视线通畅、这一趟没打过的
	 * 最近一只可攻击生物；没有返回 {@code null}。
	 *
	 * <p>★ 目标粘性：上次选中的目标只要还有效就继续沿用，不再每刻改选 —— 玩家要求
	 * 「优先追离自己最近的」同时「防止一直改变目标」（最近优先用于首次选目标）。
	 *
	 * <p>和 {@link #findRicochetAssistTarget}（撞墙反射的 28° 窄锥）不同，这是回收前的
	 * 兜底搜索，锥角已拉满 360° 全向，免得「明明附近有怪却判成找不到目标」。
	 */
	private @Nullable LivingEntity findSeekTarget(Vec3 heading) {
		Vec3 dir = heading.lengthSqr() < 1.0E-8D ? this.getViewVector(1.0F) : heading.normalize();
		double radius = this.seekRadius();
		double coneCos = this.seekConeCos();
		AABB area = this.getBoundingBox().inflate(radius);
		double maxSqr = radius * radius;

		// ★ 目标粘性：上次选中的目标只要还有效就继续追，防止在两只近处的怪之间反复改目标。
		//   （首次选目标仍然最近优先；这里只是把「已经选中的」保持住。）
		LivingEntity sticky = this.seekStickyTarget;
		if (sticky != null && (!sticky.isAlive() || sticky.isRemoved()
				|| !this.isValidSmashTarget(sticky)
				|| this.hitEntityIds.contains(sticky.getId())
				|| this.distanceToSqr(sticky) > maxSqr || !this.hasClearShot(sticky))) {
			sticky = null;
		}
		if (sticky != null) {
			return sticky;
		}

		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living)) {
				continue;
			}
			if (!this.isValidSmashTarget(living)) {
				continue;
			}
			double distance = this.distanceToSqr(living);
			if (distance > maxSqr || distance < 1.0E-6D) {
				continue;
			}
			Vec3 to = living.getBoundingBox().getCenter().subtract(this.position()).normalize();
			if (to.dot(dir) < coneCos) {
				continue;
			}
			if (!this.hasClearShot(living)) {
				continue;
			}
			if (distance < bestDistance) {
				bestDistance = distance;
				best = living;
			}
		}
		this.seekStickyTarget = best;
		return best;
	}

	/**
	 * 主动寻向的「弹生物」候选：取 {@link #findSeekTarget} 选中的目标换算成朝它的单位方向；
	 * 没有目标返回 {@code null}。与 {@link #findNearestBounceFace} 并列，由
	 * {@link #tryElasticSeekRicochet} 按优先级二选一（默认弹墙先 / 寻猎弹生物先）。
	 */
	private @Nullable Vec3 seekLivingDir(Vec3 here, Vec3 heading) {
		LivingEntity living = this.findSeekTarget(heading);
		if (living == null) {
			return null;
		}
		Vec3 aim = living.getBoundingBox().getCenter().subtract(here);
		return aim.lengthSqr() > 1.0E-6D ? aim.normalize() : null;
	}

	/**
	 * 在自身周围若干方向打短线，找出<b>最近的可弹实心方块面</b>，返回朝它的单位方向。
	 * 方向集合：正前、前左/前右偏 30°/60°、左右 90°、以及略微抬头 —— 保证总能挑到一个
	 * 有墙可弹的方向，而不是朝空旷处飞。找不到返回 {@code null}。
	 */
	private @Nullable Vec3 findNearestBounceFace(Vec3 here, Vec3 heading) {
		double step = Math.max(4.0D, EMPTY_AHEAD_DISTANCE);
		double[] yawOffsets = { 0.0D, 30.0D, -30.0D, 60.0D, -60.0D, 90.0D, -90.0D, 150.0D, -150.0D };
		double[] pitches = { 0.0D, 0.18D, -0.18D };
		Vec3 base = heading.normalize();
		Vec3 best = null;
		double bestDist = Double.MAX_VALUE;
		for (double degrees : yawOffsets) {
			double radians = Math.toRadians(degrees);
			double cos = Math.cos(radians);
			double sin = Math.sin(radians);
			Vec3 flat = new Vec3(base.x * cos - base.z * sin, base.y, base.x * sin + base.z * cos);
			for (double pitch : pitches) {
				Vec3 probe = flat.add(0.0D, pitch, 0.0D).normalize();
				Vec3 there = here.add(probe.scale(step));
				BlockHitResult hit = this.level().clipIncludingBorder(
						new ClipContext(here, there, ClipContext.Block.COLLIDER,
								ClipContext.Fluid.NONE, this));
				if (hit.getType() == HitResult.Type.MISS) {
					continue;
				}
				double dist = hit.getLocation().distanceToSqr(here);
				if (dist < bestDist) {
					bestDist = dist;
					best = probe;
				}
			}
		}
		return best;
	}

	/**
	 * 记录一次<b>去程弹墙</b>的位置，并检测是否「卡在拐角来回弹」（玩家报的 BUG：
	 * 飞盘在同一个拐角 A→B→A 反复弹，把弹射次数白白耗光）。
	 *
	 * <p>判据：新弹点靠近<b>上一次</b>或<b>上上次</b>弹点（半径 {@link #CORNER_BOUNCE_RADIUS}）
	 * 就算「原地打转」。同时记住最近两次，是为了覆盖两种卡法：
	 * 同一点反复弹（A→A），以及两面墙交替弹（A→B→A，两次弹点间距可能大于半径，
	 * 但隔一次会回到原处 ⇒ 靠近 prev）。连续 {@link #CORNER_BOUNCE_LIMIT} 次都原地打转即判定卡住。
	 *
	 * <p>只由弹墙调用（物理 {@link #bounce}、主动寻向的弹墙分支、末影盘模拟轨迹共用同一组状态），
	 * 弹生物不算；回程撞墙是导航，也不调用。
	 *
	 * @return {@code true} 表示判定卡住，调用方应停止本次弹射、转入回收且不再消耗弹射次数
	 */
	private boolean noteWallBounce(Vec3 pos) {
		boolean near = false;
		double r2 = CORNER_BOUNCE_RADIUS * CORNER_BOUNCE_RADIUS;
		if (this.lastWallBouncePos != null
				&& this.lastWallBouncePos.distanceToSqr(pos) <= r2) {
			near = true;
		}
		if (!near && this.prevWallBouncePos != null
				&& this.prevWallBouncePos.distanceToSqr(pos) <= r2) {
			near = true;
		}
		this.prevWallBouncePos = this.lastWallBouncePos;
		this.lastWallBouncePos = pos;
		this.cornerBounceStreak = near ? this.cornerBounceStreak + 1 : 1;
		return this.cornerBounceStreak >= CORNER_BOUNCE_LIMIT;
	}

	/**
	 * 读取这一枚飞盘自身的附魔，并把「动量增加」换算成速度倍率。
	 *
	 * <p>V 是未附魔时的飞行速度；出手速度 {@code V0 = (1 + 0.2n) V}。
	 * 碰撞后 {@code V0} 只改变方向、不改变大小（见 {@link #applyRicochetSpeed()}）。
	 * 寻猎现在对所有飞盘生效，重盘仍保留自己的首击后近处追踪口径。
	 */
	private void readDiscEnchantments(ItemStack stack) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		this.kineticLevel = DiscEnchantments.momentumLevel(serverLevel.registryAccess(), stack);
		this.huntingLevel = DiscEnchantments.level(serverLevel.registryAccess(), stack,
				DiscEnchantments.HUNTING);
		this.elasticityLevel = DiscEnchantments.level(serverLevel.registryAccess(), stack,
				DiscEnchantments.ELASTICITY);

		// 动量增加仍然只作用于普通飞盘（重盘不吃）；寻猎不再清零，所有飞盘都能吃。
		if (HeavyDiscReference.isHeavyDisc(stack)) {
			this.kineticLevel = 0;
		}
		if (this.kineticLevel <= 0) {
			return;
		}
		double factor = DiscEnchantments.speedMultiplier(this.kineticLevel);
		this.speedBonus = this.speed * (factor - 1.0D);
		if (!this.momentumApplied) {
			// 新出手的飞盘：此刻 this.speed 还是未附魔的 V；存档重载时 already applied 不重复乘。
			this.momentumBaseSpeed = this.speed * factor;
			this.speed = this.momentumBaseSpeed;
			this.momentumApplied = true;
		}
		this.maxSpeed = Math.max(this.maxSpeed, this.momentumBaseSpeed);
		this.returnSpeed = RETURN_SPEED * factor;
		this.returnHomeBonus = RETURN_HOME_BONUS * factor;
	}

	/**
	 * 碰撞后的速度处理：动量增加只改方向，速度大小恒为出手时的 {@code V0}；
	 * 未附魔的飞盘保留原来的「越弹越快、封顶 maxSpeed」手感。
	 */
	private void applyRicochetSpeed() {
		if (this.kineticLevel > 0 && this.momentumApplied) {
			this.speed = this.momentumBaseSpeed;
		} else {
			this.speed = Math.min(this.speed * RICOCHET_SPEED_FACTOR, this.maxSpeed);
		}
	}

	/**
	 * 初始化「幽匿」特性：只有幽匿飞盘本体生效（借用攻击已移除）。
	 */
	private void initSculkMode(ItemStack stack) {
		this.sculkPower = SculkDiscTraits.isSculkDisc(stack);
	}

	/** 这一趟是不是幽匿飞盘本体（只有本体带幽匿特性）。供击杀结算判定用。 */
	public boolean isSculkPower() {
		return this.sculkPower;
	}

	/** 攻击计数写在哪个物品栈上：本体飞行中的那一份（可能为空，调用方要判空）。 */
	public ItemStack sculkCarrierStack() {
		return this.sculkPower ? this.getDiscStack() : ItemStack.EMPTY;
	}

	/**
	 * 改完计数之后把变化送到客户端。
	 *
	 * <p>{@code entityData.set} 用 {@code equals} 比较 —— 直接塞<b>同一个对象</b>
	 * 会被判成「没变化」而不发包，所以必须塞一份 {@code copy()}。
	 */
	public void syncSculkCarrier() {
		if (!this.sculkPower) {
			return;
		}
		ItemStack stack = this.getDiscStack();
		if (!stack.isEmpty()) {
			this.setDiscStack(stack.copy());
		}
	}

	/**
	 * 飞盘被移除的最后一道关：如果身上还挂着<b>没结算的托管经验</b>，就在原地爆成经验球。
	 *
	 * <p>覆盖所有「中途被摧毁 / 卸载 / 删除」路径（耐久碎裂、超时掉落、区块卸载、强行
	 * {@code discard()} 等）。正常飞回主人手里时 {@link #returnToOwner()} 会先把
	 * {@link #bonusXp} 结算给玩家并清零，所以这里不会重复爆球。
	 */
	@Override
	public void remove(RemovalReason reason) {
		if (this.bonusXp > 0 && this.level() instanceof ServerLevel serverLevel) {
			ExperienceOrb.award(serverLevel, this.position(), this.bonusXp);
			this.bonusXp = 0;
		}
		super.remove(reason);
	}

	/**
	 * 记一笔「托管在飞盘上」的经验（击杀的原版经验 + 幽匿额外）。
	 *
	 * <p>飞盘正常飞回时交给玩家；中途被移除则由 {@link #remove(RemovalReason)} 就地爆球。
	 */
	public void addBonusXp(int amount) {
		if (amount > 0) {
			this.bonusXp = Math.min(this.bonusXp + amount, 10_000);
		}
	}

	/**
	 * 这一趟还能不能再记 1 点幽匿进度（「每次发射最多加 1 点」）。
	 *
	 * @return {@code true} 表示额度还在，<b>并且已经被这里用掉</b>；之后本趟再来都是 {@code false}
	 */
	public boolean consumeSculkScore() {
		if (this.sculkScoredThisThrow) {
			return false;
		}
		this.sculkScoredThisThrow = true;
		return true;
	}

	/**
	 * 直接把这一趟的进度额度标记为已用。
	 *
	 * <p>满条那一下（音波攻击）本来就不该再加进度，否则「8 次 → 音波 → 同一趟又 +1」会让人
	 * 觉得白白亏了一格。
	 */
	public void markSculkScored() {
		this.sculkScoredThisThrow = true;
	}

	/**
	 * 这一下用的伤害源。
	 *
	 * <p>伤害类型仍是 {@code THROWN}（弹射物判定、护甲 / 附魔结算全都不变），只是换成
	 * {@link DiscDamageSource} 以便把死亡消息写成「xx被xx用xx砸扁了」。
	 * 没有主人（发射器 / 命令召出）时就用原版来源 —— 那种情况下也没有「凶手」可写。
	 */
	private DamageSource discDamageSource(@Nullable Entity owner) {
		// ★ 末影飞盘：玩家要求它能伤害末影人等弹射物免疫生物。
		//   原版 EnderMan#hurtServer 只对带 IS_PROJECTILE 的伤害源「传送而不掉血」，
		//   二阶段凋零也只免疫弹射物。末影盘改用非弹射物伤害源，
		//   于是这些目标照常吃伤害；护甲 / 附魔结算仍走原版，死亡消息仍由 DiscDamageSource 改写。
		boolean ender = full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack());
		// ★ 玩家要求（最新）：<b>只有重盘绕过举盾</b>；末影飞盘改回和其他飞盘一样会被盾挡，
		//   被挡下后在模拟轨迹被格挡的位置掉落、主人失去这枚盘（见 reflectOffShield）。
		//   26.1.2 的格挡是组件驱动的，盾牌 bypassedBy 指向 #minecraft:bypasses_shield，
		//   只有挂在该标签里的伤害类型才能绕过。末影盘不再用 ENDER_DISC 类型，
		//   但仍需保留「非弹射物」以打到末影人等弹射物免疫生物 —— 用近战源即可。
		//   这样原版 hurtServer 的格挡也会正常生效。
		DamageSource bypassSource = full_funny.util.DiscDamageTypes.source(
				this.level(), this.getDiscStack(), this, owner);
		DamageSource thrown;
		if (bypassSource != null) {
			thrown = bypassSource;
		} else if (ender) {
			// 末影盘用「近战」源（mobAttack，带凶手、非弹射物、可被盾挡）；无主人退回 generic。
			thrown = owner instanceof net.minecraft.world.entity.LivingEntity livingOwner
					? this.damageSources().mobAttack(livingOwner)
					: this.damageSources().generic();
		} else {
			thrown = this.damageSources().thrown(this, owner);
		}
		if (owner == null) {
			return thrown;
		}
		ItemStack weapon = this.smashActive && !this.smashWeapon.isEmpty()
				? this.smashWeapon
				: this.getDiscStack();
		Component name = weapon.isEmpty()
				? Component.translatable("death.full_funny.disc")
				: weapon.getHoverName();
		return new DiscDamageSource(thrown.typeHolder(), this, owner, name);
	}

	/**
	 * 打开「重盘式寻路」并放宽留空时间（重盘本体 / 借到寻路的普通飞盘共用）。
	 *
	 * <p>重盘要「接近 → 爬升 → 俯冲」，默认 22 刻不够用；锁定了远方生物时还要
	 * 按距离放宽留空时间与「先穿过目标」的时限，否则飞盘会在半路超时回程，
	 * 永远走不到它头顶。
	 */
	private void enableHeavyPathing() {
		this.heavyPathing = true;
		this.maxFlightTicks = Math.max(this.maxFlightTicks, HEAVY_FLIGHT_TICKS);
		// ★ 玩家出手时准星锁着远方生物：按距离放宽留空时间，
		//   不然飞到一半就超时回程，永远到不了它头顶。
		if (this.lockedTarget != null && this.lockedTarget.isAlive() && !this.lockedTarget.isRemoved()) {
			double distance = this.position().distanceTo(this.lockedTarget.position());
			int needed = (int) Math.ceil(distance / LAUNCH_SPEED * 2.0D) + 20;
			this.maxFlightTicks = Math.min(Math.max(this.maxFlightTicks, needed), MAX_LIFE / 2);
			// ★「先穿过目标、升到头顶再砸」的时限也要按距离放宽：
			//   锁 40 格外的怪要飞 35 刻才到，固定 26 刻会让它一碰面就刮一刀回程。
			this.passThroughTicks = (int) Math.min(MAX_LIFE / 2,
					Math.ceil(distance / LAUNCH_SPEED) + 16.0D);
		}
	}

	/**
	 * 「重盘」的去程速度。
	 *
	 * <p><b>核心是「飞到目标头顶自动下砸」</b>（玩家反馈原来固定先爬升再俯冲，对着生物扔也砸不到）：
	 * <ol>
	 *   <li>没锁到目标时，从<b>航路上</b>挑离飞盘最近的生物（{@link #findSmashTarget()}）；</li>
	 *   <li><b>接近</b>：水平朝目标飞，速度随距离收敛（{@code min(speed, dist * 0.6)}），
	 *       所以不会一头冲过头；同时往「目标头顶 + {@link #SMASH_HOVER_HEIGHT}」爬；</li>
	 *   <li><b>悬停</b>：水平进入 {@link #SMASH_DROP_RADIUS} 格后停掉水平速度，原地垂直爬到悬停高度；</li>
	 *   <li><b>俯冲</b>：从头顶垂直砸下去，落差就是「飞盘自己的摔落距离」。</li>
	 * </ol>
	 *
	 * <p>找不到目标（对着空气扔）时：按出手仰角的<b>过渡带</b>（{@link #loftFactor()}，
	 * 30° 起、45° 满）决定「爬一段 → 俯冲」的爬升强度；仰角 &lt; 30° 则沿出手方向平飞、
	 * <b>不上抛</b>。所以仍然是「<b>尽量</b>去满足重击条件」，由玩家自己的瞄准角度连续决定。
	 */
	private Vec3 heavyPathVelocity() {
		// ★ 风爆之后的下砸：不搜目标、不锁准星，只追「出手瞄的那只 / 刚才砸中的那只」。
		if (this.windPlunge) {
			return this.windPlungeVelocity();
		}
		LivingEntity target = this.updateSmashTarget();
		if (target != null) {
			return this.smashPathVelocity(target);
		}
		// ★ 这一趟既没锁定生物、航路上也没有生物，而玩家出手时准星打在方块上（对着地面 / 墙扔）
		//   ⇒ 走「飞到瞄准点正上方 → 原地升起 → 垂直砸落」。
		//   以前这里落到 freePathVelocity 的「随机爬升 → 边飞边俯冲」，
		//   于是朝脚边地面扔也会先飞高、再往前滑一大段才落地（玩家报的「错误的上升 / 落点」）。
		//   注意优先级仍在「航路目标」之后：附近真有怪时还是先追怪（重盘的本职）。
		if (this.aimPoint != null) {
			return this.aimPathVelocity();
		}
		// ★ 玩家要求「不能让玩家意图以更高的摔落高度向下砸怪却继续向上飞」：
		//   低头往深处扔（瞄准点在射程外 / 瞄准点没记上）时，旧的兜底是
		//   {@link #freePathVelocity()} 的「随机爬升 N 刻」—— 飞盘会越飞越高，
		//   玩家想砸的脚下那只永远等不到这一下。
		//   所以朝下扔且没有瞄准点时，沿出手方向重新取一个落点（先撞到的方块 / 射程尽头），
		//   交给同一套 aimPathVelocity：从高处砸下去，而不是继续爬。
		if (this.diveIntentFactor() > 0.0D) {
			Vec3 drop = this.lookDropPoint();
			if (drop != null) {
				return this.aimPathVelocity(drop);
			}
		}
		// ★ 玩家要求：重盘「上抛强度」看出手仰角，30° 起、45° 满的过渡带。
		//   loft == 0（仰角 < 30°）：不上抛，保持出手方向平飞；
		//   0 < loft < 1：按比例爬升（freePathVelocity 按 loft 缩放爬升刻数 / 落差）；
		//   loft == 1（仰角 ≥ 45°）：全力上抛。
		//   （此刻 diveIntent == 0，低头分支已在上面返回，出手 y 分量至多是 <12° 的小负值，
		//   平飞只带这点自然下压，不会额外爬高。）
		double loft = this.loftFactor();
		if (loft <= 0.0D) {
			return this.launchAxis().scale(this.speed);
		}
		return this.freePathVelocity(loft);
	}

	private Vec3 aimPathVelocity() {
		return this.aimPathVelocity(this.aimPoint);
	}

	/**
	 * 沿<b>出手方向</b>重新取一个落点（朝下扔但没有瞄准点时用）。
	 *
	 * <p>为什么不用 {@link #aimPoint}：那个点只在「准星打在方块上」时才记，
	 * 低头对着很深的坑 / 悬崖下扔时射线可能一路没碰到方块（超出射程），
	 * 这时旧代码会退回「随机爬升」—— 飞盘反而越飞越高。
	 *
	 * <p>这里从飞盘当前位置沿出手方向重新打一条射线：
	 * <ul>
	 *   <li>撞到方块 ⇒ 就用这一格当落点（垂直砸下去，落点正对玩家视线）；</li>
	 *   <li>一路没撞到 ⇒ 用射程尽头当落点（至少不会掉头往上爬）。</li>
	 * </ul>
	 * 只在俯角已经超过 {@link #SMASH_DIVE_INTENT_MIN_PITCH} 时被调用，
	 * 平扔 / 上抛永远不会走到这里。
	 */
	private Vec3 lookDropPoint() {
		Vec3 from = this.position();
		Vec3 dir = this.launchAxis();
		double range = Math.max(8.0D, this.reach());
		Vec3 end = from.add(dir.scale(range));
		BlockHitResult hit = this.level().clipIncludingBorder(
				new ClipContext(from, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		return hit.getType() == HitResult.Type.MISS ? end : hit.getLocation();
	}

	/**
	 * 「对着方块扔」的轨迹：<b>飞到瞄准点正上方 → 原地升起 → 垂直砸落</b>。
	 *
	 * <p>修的是两个问题：
	 * <ol>
	 *   <li>以前路径上找不到生物就退回 {@link #freePathVelocity()} 的「随机爬升 N 刻 → 边飞边俯冲」，
	 *       于是朝脚边地面扔也会先飞高、再往前滑一大段才落地 —— 落点完全不对；</li>
	 *   <li>玩家希望的手感是「原地上升再下坠砸落」，所以这里就按砸生物那套三段式来，
	 *       只是把「生物头顶」换成「瞄准点正上方 {@link #AIM_HOVER_HEIGHT} 格」，
	 *       落下时正好砸在玩家瞄的那一格上。</li>
	 * </ol>
	 *
	 * <p>俯冲段 {@code diving} 置真，撞到方块走的是「重击落地反馈 + 直接回程」那一支
	 * （见 tick 里的方块碰撞），不会像普通飞盘那样贴地反弹把耐久磨光。
	 */
	private Vec3 aimPathVelocity(Vec3 point) {
		double dx = point.x - this.getX();
		double dz = point.z - this.getZ();
		double horizontalDistance = Math.sqrt(dx * dx + dz * dz);
		double hoverY = point.y + AIM_HOVER_HEIGHT;
		// 只差最后一点点也算「到位」，直接进入下砸（否则会为了 0.1 格再磨一刻）
		boolean highEnough = this.getY() >= hoverY - 0.2D;

		if (!this.diving) {
			if (horizontalDistance > SMASH_DROP_RADIUS) {
				// 接近：水平朝瞄准点 + 往它正上方爬（离悬停高度越远爬得越急）
				Vec3 direction = new Vec3(dx, 0.0D, dz).normalize();
				double horizontalSpeed = Math.min(this.speed, Math.max(0.35D, horizontalDistance * 0.6D));
				// ★ 头顶被方块挡住时不要再往上顶：原来这里不看 hasHeadroom，天花板下会
				//   每 tick 向上 push → 撞方块 → 反弹 → 再 push，飞盘贴着天花板原地抖，
				//   直到 trackStuck 兜底才收手（玩家看到的「卡住不动」之一）。
				double rise = this.getY() < hoverY && this.hasHeadroom()
						? Math.min(1.2D, Math.max(HEAVY_CLIMB_RISE, (hoverY - this.getY()) * 0.5D))
						: 0.0D;
				return direction.scale(horizontalSpeed).add(0.0D, rise, 0.0D);
			}
			if (!highEnough && this.hasHeadroom()) {
				// 已经在瞄准点正上方：原地垂直升起（玩家要的「原地上升」）
				return new Vec3(0.0D, HEAVY_CLIMB_RISE, 0.0D);
			}
			// 高度够了 / 头顶被天花板挡住 ⇒ 就地砸下去
			this.diving = true;
		}

		// 俯冲：垂直向下，水平只留一点修正（瞄准点不动，所以基本是纯竖直砸落）
		Vec3 correction = Vec3.ZERO;
		if (horizontalDistance > 0.15D) {
			correction = new Vec3(dx, 0.0D, dz).normalize()
					.scale(Math.min(this.speed * 0.3D, 0.45D));
		}
		return correction.add(0.0D, -HEAVY_DIVE_SPEED, 0.0D);
	}

	/**
	 * 每 2 刻重搜一次目标（省性能），并在换目标时重置「接近 / 俯冲」状态，
	 * 避免把上一个目标的俯冲阶段带到新目标身上。
	 *
	 * <p><b>首选是玩家出手时锁定的生物</b>（{@link #lockedTarget}）：只要它还活着、还在一趟能飞到的
	 * 范围内，就一直是目标 —— 于是重盘会「优先到玩家发射时所看的那只生物头顶，再追踪下砸」，
	 * 哪怕它在「寻猎」半径之外。
	 *
	 * <p><b>已经选定的目标不会因为俯冲而丢失</b>：只要它还活着、还没跑出 1.5 倍搜索半径就继续用，
	 * 只有目标死亡 / 消失 / 跑太远才重新找；换目标还要满足「明显更近」的迟滞条件（防抖）。
	 */
	private LivingEntity updateSmashTarget() {
		this.validateLockedTarget();
		if (this.lockedTarget != null) {
			if (this.smashTarget != this.lockedTarget) {
				this.smashTarget = this.lockedTarget;
				this.diving = false;
				this.climbTicks = 0;
			}
			return this.lockedTarget;
		}

		// ★ 玩家规则：「寻猎」只在重盘<b>第一次击中生物之后</b>才启动。
		//   飞行途中（还没打中任何东西）寻猎不参与索敌 —— 没锁定目标就直接返回 null，
		//   由 heavyPathVelocity() 走「飞到瞄准点 / 随机爬升再砸」，
		//   不会再被半径内路过的怪拽走方向。
		if (!this.huntingEngaged()) {
			// ★ 只丢掉「目标」本身，<b>不动</b> diving / climbTicks。
			//
			//   这里原来是无条件 `diving = false; climbTicks = 0;`，而本方法每 tick 都会调用 ——
			//   于是没有目标时 freePathVelocity() 的 climbTicks 永远被清零，
			//   「爬升 N 刻 → 俯冲」的第二段永远开始不了：飞盘一路往上飘（头顶被挡时
			//   就一直往天花板上顶），直到 flightTicks 到点才回手。
			//   这正是玩家报的「下方无目标时会卡住一下再返回」。
			//   现在这两个状态由兜底轨迹自己推进，目标没了也只是「没有东西可追」。
			this.smashTarget = null;
			return null;
		}

		LivingEntity current = this.smashTarget;
		// 当前目标还算不算数：活着、没被移除、这一趟还没打过、没跑出搜索半径。
		// 注意这里<b>不</b>复查「走廊 / 遮挡 / 最小距离」—— 飞盘已经飞到它头顶开始俯冲了，
		// 这时目标在正下方（相对出手方向的前向分量接近 0），再拿走廊去卡会把已经选好的目标踢掉。
		boolean currentValid = this.isValidSmashTarget(current) && this.withinKeepDistance(current);

		if (currentValid && this.targetSearchTicks-- > 0) {
			return current;
		}
		this.targetSearchTicks = 2;

		if (!currentValid) {
			current = null;
		}

		LivingEntity found = this.findSmashTarget();
		if (found == null) {
			// 这一刻没搜到新目标。当前目标只要还有效（活着 / 还在半径内）就<b>继续用</b>：
			// 飞盘俯冲到目标头顶时，目标已经落到出手直线的正下方，「走廊 / 遮挡」这两关
			// 天然不再满足 —— 如果在这里把它清掉，飞盘就会在最后一刻丢掉目标，改走无目标轨迹
			// 一头扎进地里（玩家看到的「明明在头顶了却突然不砸了」）。
			if (current != null) {
				return current;
			}
			this.smashTarget = null;
			return null;
		}
		if (found == current) {
			return current;
		}
		// ★ 防抖：两只怪都在走廊里且距离接近时，只有新目标「明显更近」才换目标。
		//   否则每 2 刻切一次，爬升 / 俯冲状态被反复重置，飞盘会原地发抖。
		if (current != null) {
			double currentDist = this.distanceToSqr(current);
			double ratio = SMASH_TARGET_SWITCH_RATIO * SMASH_TARGET_SWITCH_RATIO;
			if (this.distanceToSqr(found) > currentDist * ratio) {
				return current;
			}
		}
		this.smashTarget = found;
		this.diving = false;
		this.climbTicks = 0;
		return found;
	}

	/**
	 * 已经选中的目标是否还「粘得住」。
	 *
	 * <p>以前是一个 3D 球（{@link #smashKeepDistance()} 为半径）。朝下扔锁定的「深目标」
	 * 天然在飞盘下方十几格，3D 距离必然超出这个球 —— 于是刚锁上就被判「跑远了」丢掉、
	 * 下一 tick 又搜回来，{@code diving / climbTicks} 每两刻被重置一次，
	 * 表现形式正是玩家说的「一直不砸」。所以保持条件改成和检索同一套形状：
	 * <b>水平一个圈 + 竖直一条带</b>，
	 * 向下留出与 {@link #smashDownReach()} 同样的深度。
	 */
	private boolean withinKeepDistance(LivingEntity target) {
		if (target == null) {
			return false;
		}
		double keep = this.smashKeepHorizontal();
		double dx = target.getX() - this.getX();
		double dz = target.getZ() - this.getZ();
		if (dx * dx + dz * dz > keep * keep) {
			return false;
		}
		double dy = target.getBoundingBox().getCenter().y - this.position().y;
		// 向上：飞盘会爬到目标头顶 2.4 格，目标也可能踩高一格
		if (dy > SMASH_PATH_VERTICAL + 4.0D) {
			return false;
		}
		return dy >= -(this.smashDownReach() + 4.0D);
	}

	/**
	 * 「寻猎」是否已经启动：有等级 <b>且</b> 这一趟已经打中过至少一只生物。
	 *
	 * <p>玩家定的规则，分两半：
	 * <ul>
	 *   <li><b>飞行途中不影响索敌</b> —— 没打中之前 {@code firstHitDone == false}，这里恒为 {@code false}，
	 *       {@link #findSmashTarget()} 根本不会被调用。所以<b>没锁到准星目标时，重盘只会砸准星打到的地方</b>；</li>
	 *   <li><b>第一次击中之后才启动</b> —— 之后每级给 1 格搜索半径，
	 *       风爆连砸 / 继续下砸时才会「顺手」换下一个目标。</li>
	 * </ul>
	 */
	private boolean huntingEngaged() {
		return this.huntingLevel > 0 && this.firstHitDone;
	}

	/** 重盘追踪半径：基础 0 格，完全由「寻猎」提供（每级 {@value #HUNTING_RANGE_PER_LEVEL} 格）。 */
	private double smashSearchRadius() {
		return HUNTING_RANGE_PER_LEVEL * this.huntingLevel;
	}

	/** 目标「粘住」距离：追踪半径的 1.5 倍（寻猎同样会把它撑大）。
	 *
	 * <p>目标在搜索半径边界附近来回走动时，用搜索半径当保持条件会变成
	 * 「丢掉 → 下一刻又重新选中 → 再丢掉」，爬升 / 俯冲状态被反复重置。
	 * 保持条件比搜索条件宽一截，就只在真的跑远时才放弃。
	 */
	private double smashKeepDistance() {
		return this.smashSearchRadius() * 1.5D;
	}

	/**
	 * 「粘住」的<b>水平</b>半径：{@link #smashKeepDistance()}，朝下扔时把柱子的加宽也算进去。
	 *
	 * <p>不加上这一截的话，朝下扔时「搜得到（半径 + 2）」却「保不住（1.5 倍半径）」，
	 * 目标会在两刻内被丢一次、再搜回来一次，{@code diving} 状态反复被重置。
	 */
	private double smashKeepHorizontal() {
		return this.smashKeepDistance() + this.diveIntentFactor() * SMASH_DIVE_COLUMN_EXTRA;
	}

	/**
	 * 这个生物能不能当「智能寻路」的目标。
	 *
	 * <p>逐项排除玩家说的「无效目标」：
	 * <ul>
	 *   <li>已死 / 已被移除 / 不可选中 / 旁观者 / 无敌（创造模式玩家之类，砸了也不掉血）；</li>
	 *   <li>主人本人、其他飞盘、以及 {@link #canHitEntity} 挡下的实体；</li>
	 *   <li><b>这一趟已经打过的生物</b> —— 命中表里有的不再追，否则会绕着它一遍遍升空俯冲；</li>
	 *   <li><b>主人这一边</b>（自己的狼 / 猫 / 坐骑 / 同队队友）：寻路不该扑自己人。
	 *       只影响「选目标」，{@link #canHitEntity} 的去程判定不变，回旋镖照样能顺手刮到它们。</li>
	 * </ul>
	 */
	private boolean isValidSmashTarget(LivingEntity living) {
		if (living == null || living == this.getOwner() || living.isRemoved() || !living.isAlive()) {
			return false;
		}
		// 盔甲架是 LivingEntity 但不是生物：撞上照旧能打碎，但不该被当成「要追的目标」
		if (living instanceof ArmorStand) {
			return false;
		}
		if (!living.isPickable() || living.isSpectator() || living.isInvulnerable()) {
			return false;
		}
		if (!this.canHitEntity(living)) {
			return false;
		}
		if (this.hitEntityIds.contains(living.getId())) {
			return false;
		}
		return !this.isFriendlyToOwner(living);
	}

	/** 出手方向的单位向量（飞盘这一趟的「航路轴」）。 */
	private Vec3 launchAxis() {
		Vec3 axis = this.launchDirection;
		if (axis.lengthSqr() < 1.0E-8D) {
			axis = this.getViewVector(1.0F);
		}
		return axis.normalize();
	}

	/**
	 * 「玩家是想往下砸」的程度：{@code 0} = 平扔 / 上抛，{@code 1} = 俯角 ≥ 40°。
	 *
	 * <p>这是「向下检索」的总闸门，也是修两个冲突的关键：
	 * <ul>
	 *   <li><b>平扔不砸脚下</b>：{@code 0} 时向下深度还是 {@link #SMASH_PATH_VERTICAL}（6 格），
	 *       水平门限还是寻猎半径，与改动前完全一致 —— 玩家朝前扔，飞盘不会突然扎进脚下的洞；</li>
	 *   <li><b>朝下扔真的要砸</b>：{@code >0} 时向下深度按比例放大到
	 *       {@link #SMASH_PATH_DIVE_DEPTH}，正下方 / 斜下方的怪都能被搜到，
	 *       于是飞盘是「从高处砸下去」，而不是继续沿平路飞走。</li>
	 * </ul>
	 *
	 * <p>只看<b>出手那一瞬</b>的俯角（{@link #launchDirection} 只在出手时写一次），
	 * 所以飞行途中飞盘自己抬头低头不会让意图反复横跳。
	 */
	private double diveIntentFactor() {
		// 出手方向的 y 分量：向下为负 ⇒ -axis.y 为正 = 俯角
		double pitch = Math.toDegrees(Math.asin(Mth.clamp(-this.launchAxis().y, -1.0D, 1.0D)));
		if (pitch <= SMASH_DIVE_INTENT_MIN_PITCH) {
			return 0.0D;
		}
		return Mth.clamp((pitch - SMASH_DIVE_INTENT_MIN_PITCH)
				/ (SMASH_DIVE_INTENT_FULL_PITCH - SMASH_DIVE_INTENT_MIN_PITCH), 0.0D, 1.0D);
	}

	/**
	 * 玩家的「上抛意图」：<b>0</b> = 不上抛（平飞），<b>1</b> = 全力上抛，中间线性过渡。
	 *
	 * <p>过渡带（30° → 45°）与 {@link #diveIntentFactor()}（下砸 12° → 40°）对称：
	 * <ul>
	 *   <li><b>仰角 &lt; 30°</b>：没有抛高意图 ⇒ 对空扔<b>不上抛</b>，沿出手方向平飞；</li>
	 *   <li><b>30° ≤ 仰角 &lt; 45°</b>：按比例上抛 —— 爬升刻数 / 落差随角度线性增长，
	 *       30° 几乎不爬、接近 45° 快到满；</li>
	 *   <li><b>仰角 ≥ 45°</b>：全力上抛 ⇒ 走满 {@link #freePathVelocity()} 的爬升刻数。</li>
	 * </ul>
	 *
	 * <p>和 {@link #diveIntentFactor()} 一样只看<b>出手那一瞬</b>的仰角 —— 飞行途中
	 * 飞盘被打歪抬头低头，不会让上抛强度反复横跳。
	 */
	private double loftFactor() {
		// 出手方向的 y 分量：向上为正 ⇒ axis.y 直接就是仰角的正弦
		double pitch = Math.toDegrees(Math.asin(Mth.clamp(this.launchAxis().y, -1.0D, 1.0D)));
		return Mth.clamp((pitch - LOFT_INTENT_MIN_PITCH)
				/ (LOFT_INTENT_FULL_PITCH - LOFT_INTENT_MIN_PITCH), 0.0D, 1.0D);
	}

	/** 这一趟允许往航路下方多少格找目标（平扔 6 格，俯角吃满 16 格）。 */
	private double smashDownReach() {
		return SMASH_PATH_VERTICAL
				+ this.diveIntentFactor() * (SMASH_PATH_DIVE_DEPTH - SMASH_PATH_VERTICAL);
	}

	/**
	 * 目标是不是落在「飞盘要走的这条路」上。
	 *
	 * <p>判定拆成三维，比原来那个「夹角」判定稳得多，而且上下不对称：
	 * <ul>
	 *   <li><b>沿航路</b>：目标到飞盘的位移在<b>3D</b> 出手方向上的投影必须落在前方
	 *       （朝下扔时允许略微在背后，见 {@link #diveIntentFactor()}）。用 3D 而不是水平投影，
	 *       是为了修「低头对着脚下的怪扔，却因为水平投影 ≈ 0 被判成『不在前面』而搜不到」；</li>
	 *   <li><b>水平</b>：到出手方向水平射线的垂直距离 ≤ {@link #SMASH_PATH_CORRIDOR}（+ 自身半宽）；</li>
	 *   <li><b>垂直</b>：<b>向上</b>只有 {@link #SMASH_PATH_VERTICAL}（更高的目标砸不着），
	 *       <b>向下</b>是 {@link #smashDownReach()}（朝下扔时能到 16 格）。</li>
	 * </ul>
	 * 不用「点到 3D 直线的垂距」是因为重盘本身要往下砸，目标天然比航路低；
	 * 纯 3D 垂距会把「低处顺路的目标」也判掉，而水平 + 高度带刚好符合「顺路」的直觉，
	 * 又能挡住正下方深洞里那种根本砸不到的点。
	 *
	 * @param axis 出手方向（已归一化）
	 */
	private boolean withinSmashPath(Entity entity, Vec3 axis) {
		Vec3 offset = entity.getBoundingBox().getCenter().subtract(this.position());
		double halfWidth = entity.getBbWidth() * 0.5D;
		double halfHeight = entity.getBbHeight() * 0.5D;
		double radius = SMASH_PATH_CORRIDOR + halfWidth;
		// 朝下扔时，箱子 / 蜘蛛这种宽一点的怪允许略微在飞盘背后
		double behindAllow = radius * this.diveIntentFactor();
		double upReach = SMASH_PATH_VERTICAL + halfHeight;
		double downReach = this.smashDownReach() + halfHeight;

		double flatLength = Math.sqrt(axis.x * axis.x + axis.z * axis.z);
		if (flatLength < SMASH_STEEP_FLAT_LIMIT) {
			// 几乎竖直出手（朝下 / 朝上扔）：水平方向上没有「航向」，按柱子判。
			// ★ 必须单独一支：低头砸脚下时出手方向的水平分量只有 cos(80°)≈0.17，
			//   归一化出来是个噪声方向，拿它算「前后」会把正下方的目标判掉。
			double horizontal = Math.sqrt(offset.x * offset.x + offset.z * offset.z);
			return horizontal <= radius
					&& offset.y <= upReach
					&& offset.y >= -downReach;
		}
		// 3D 投影：平扔时 ≈ 水平投影（与旧行为一致）；
		// 朝下扔时竖直分量也计入，正下方的目标自然「在前面」。
		double along = offset.x * axis.x + offset.y * axis.y + offset.z * axis.z;
		if (along <= -behindAllow) {
			// 在飞盘背后或正侧方：不在「前方航路」上
			return false;
		}
		// 水平单位航向
		double ax = axis.x / flatLength;
		double az = axis.z / flatLength;
		double perpendicular = Math.abs(offset.z * ax - offset.x * az);
		return perpendicular <= radius && offset.y <= upReach && offset.y >= -downReach;
	}


	/**
	 * 飞盘到目标中心的直线有没有被方块挡住 —— 挡住就是「不可达」，不当目标。
	 *
	 * <p>必须做这一步：走廊里完全可能有一堵墙 / 一整块山体，目标在墙后 5 格。
	 * 不检测的话飞盘会一头撞在墙上、反弹，然后再挑下一个目标，看起来就像「在乱撞」。
	 * 用 {@code COLLIDER} 只认真正挡路的方块（草丛、水、火把之类不算）。
	 */
	private boolean hasClearShot(LivingEntity target) {
		Vec3 from = this.position();
		Vec3 to = target.getBoundingBox().getCenter();
		if (from.distanceToSqr(to) < 1.0E-4D) {
			return true;
		}
		BlockHitResult hit = this.level().clipIncludingBorder(
				new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		return hit.getType() == HitResult.Type.MISS;
	}


	/**
	 * 重盘还没升到锁定目标头顶时，从它身上<b>穿过去</b>。
	 *
	 * <p>玩家要求「先到目标上方，再追踪下砸」。可近距离（尤其低头对着脚边的怪）扔出去时，
	 * 飞盘出生点就已经贴着目标了，不穿过去的话第一刻就擦一刀、然后直接回程 ——
	 * 永远走不到「升上去 → 砸下来」那套动作。
	 *
	 * <p>只在「有锁定目标、还没进入俯冲、飞盘还低于目标头顶」时生效，并且
	 * {@link #PASS_THROUGH_MAX_TICKS} 刻后自动放弃，避免升不上去时一直穿模。
	 */
	private boolean shouldPassThrough(Entity entity) {
		if (!this.heavyPathing || this.diving || this.windRising || this.returning) {
			return false;
		}
		LivingEntity target = this.lockedTarget != null ? this.lockedTarget : this.smashTarget;
		if (target == null || entity != target) {
			return false;
		}
		if (this.flightTicks > this.passThroughTicks) {
			return false;
		}
		return this.getY() < target.getY() + target.getBbHeight() + 0.2D;
	}

	/**
	 * 出手时锁定的目标死了 / 跑没影了就解锁。
	 *
	 * <p>给两倍射程的宽容度：目标被击退飞出去一下不会立刻被放弃，但真的跑远了还是要放开，
	 * 免得飞盘拖着一趟追到天边。
	 */
	private void validateLockedTarget() {
		LivingEntity locked = this.lockedTarget;
		if (locked == null) {
			return;
		}
		double keep = this.reach() * 2.0D;
		if (!locked.isAlive() || locked.isRemoved() || this.distanceToSqr(locked) > keep * keep) {
			this.lockedTarget = null;
		}
	}

	/**
	 * 出手方向「寻猎」半径内、<b>航路上</b>离飞盘最近的可砸生物。
	 *
	 * <p>玩家需求：<b>没有面向实体时，从路径上选择距离飞盘最近的生物作为目标</b>。
	 * 半径完全由寻猎附魔提供（每级 1 格）；没有寻猎时半径为 0，这里直接返回 {@code null}，
	 * 重盘就只追准星锁定的目标。
	 *
	 * <p><b>另外还要求「寻猎只在第一次击中之后才启动」</b>（{@link #huntingEngaged()}）：
	 * 飞行途中这个方法根本不会被调用 —— {@link #updateSmashTarget()} 在
	 * {@code firstHitDone == false} 时直接返回 {@code null}。
	 * 所以没有锁定目标时，重盘第一段飞行一定是「飞向准星打到的点」，不会被路过的怪拽走。
	 * 所以筛选分四道关，按代价从低到高执行：
	 * <ol>
	 *   <li><b>有效性</b>：{@link #isValidSmashTarget}（活着 / 可选中 / 没打过 / 不是自己人）；</li>
	 *   <li><b>距离</b>：{@code [min, 寻猎半径]} 格。旧逻辑只靠 AABB 膨胀筛选，
	 *       立方体角落能到更远，等于「过远」的目标也能被选中；
	 *       <b>朝下扔</b>时这一关换成「水平在柱子里 + 竖直在向下带里」（见
	 *       {@link #diveIntentFactor()}），于是脚下十几格的怪才进得来；</li>
	 *   <li><b>路径</b>：{@link #withinSmashPath}（到出手直线的垂直距离 ≤ 走廊半宽）；</li>
	 *   <li><b>可达</b>：{@link #hasClearShot}（到目标的直线没被方块挡住）。</li>
	 * </ol>
	 * 四关全过才比距离，取 3D 距离最近的那只。取舍标准固定为「距离」，
	 * 不再受遍历顺序影响 ⇒ 同样的场景每次选出来的都是同一只，结果稳定。
	 */
	private LivingEntity findSmashTarget() {
		Vec3 axis = this.launchAxis();
		double radius = this.smashSearchRadius();
		if (radius <= 0.0D) {
			return null;
		}
		// ★ 检索箱必须跟着「向下深度」一起长：原来只有 inflate(半径)，寻猎 1~3 级时
		//   箱子上下都只有 1~3 格，脚下 10 格的怪连候选都进不来 —— 深度加了也白加。
		//   现在水平用寻猎半径（朝下扔时放宽 {@link #SMASH_DIVE_COLUMN_EXTRA} 格），
		//   竖直方向：向上仍是 {@link #SMASH_PATH_VERTICAL}，向下是 {@link #smashDownReach()}。
		double dive = this.diveIntentFactor();
		double horizontal = radius + dive * SMASH_DIVE_COLUMN_EXTRA;
		AABB box = this.getBoundingBox();
		AABB area = new AABB(
				box.minX - horizontal, box.minY - this.smashDownReach(), box.minZ - horizontal,
				box.maxX + horizontal, box.maxY + SMASH_PATH_VERTICAL, box.maxZ + horizontal);
		// 贴身保护不能比追踪半径还大，否则寻猎一级 / 二级会被「最小距离」整段吃掉。
		double minDistance = Math.min(SMASH_SEARCH_MIN_DISTANCE, radius * 0.5D);
		double minSqr = minDistance * minDistance;
		double maxSqr = radius * radius;
		double horizontalSqrLimit = horizontal * horizontal;
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living) || !this.isValidSmashTarget(living)) {
				continue;
			}
			double distance = this.distanceToSqr(living);
			// 出手瞬间飞盘就贴在玩家眼前：最近的「目标」往往是脚边 / 身后的怪，贴身的不算。
			if (distance < minSqr) {
				continue;
			}
			// ★ 距离门限分两种口径（玩家要求：向下放宽，但不能干扰「平扔」）：
			//   平扔 / 上抛（dive == 0）—— 沿用原来的 3D 球半径，行为一字不改，
			//       飞盘绝不会因为脚下更深而突然扎下去；
			//   朝下扔（dive > 0）—— 改成「水平在柱子内 + 垂直由 withinSmashPath 的
			//       向下带约束」，否则 3D 半径会把「正下方 10 格」这一整类目标直接算成过远。
			if (dive <= 0.0D) {
				if (distance > maxSqr) {
					continue;
				}
			} else {
				double dx = living.getX() - this.getX();
				double dz = living.getZ() - this.getZ();
				if (dx * dx + dz * dz > horizontalSqrLimit) {
					continue;
				}
			}
			// 先把「不在航路上」的筛掉（纯数学，最便宜），再做射线遮挡检测。
			if (!this.withinSmashPath(living, axis)) {
				continue;
			}
			if (!this.hasClearShot(living)) {
				continue;
			}
			// 距离相同（两只叠在一起）时用实体 id 兜底排序，保证结果可复现。
			if (distance < bestDistance
					|| (distance == bestDistance && best != null && living.getId() < best.getId())) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/**
	 * 「寻猎」飞行转向：只追<b>投掷时锁定的那一只</b>（与 HUD 指示器同一个口径），
	 * 在射程内一路追踪，转向用 lerp 平滑，不会瞬间改方向。
	 *
	 * <p>目标始终是 {@link #lockedTarget} —— 出手时准星看着的那只 / 看着空地时落点 n 格内
	 * 被指示器描边的那只。飞行途中<b>绝不重新搜附近的怪</b>，否则「看着空地也有目标亮起」
	 * 就会变成「飞盘半路被任意路人怪拽走」。
	 *
	 * <p>★ 转向<b>只在靠近锁定目标时启动</b>（{@link #huntActivationRadius()}：基础 0 格
	 * + 每级寻猎 1 格）。出手时锁定的目标可能在玩家背后的另一个方向 —— 那是「指示器亮起」的
	 * 射程，不是「飞盘立刻拐弯」的理由。飞盘先按出手航向直飞，只有目标真的进了这片
	 * 「附近」范围才开始平滑转向；目标不动 / 不在航路上就一路直飞，不会自己拐过去。
	 * 目标跑出 {@link #reach()}（或死了 / 被这一趟打过）才彻底放手。
	 * 进圈判定用包围盒中心，转向瞄准点带 {@value #HUNT_LEAD_TICKS} 刻的速度提前量。
	 * <p>★ 撞墙后的 {@value #HUNT_BOUNCE_BOOST_TICKS} 刻窗口内，半径临时放大到
	 * {@value #HUNT_BOUNCE_RADIUS} 格（仍要 {@link #hasClearShot} 视线通畅），且优先追锁定目标
	 * 而非反射线上的路人怪；没撞墙时这段完全不生效。风爆 / 重盘下砸的水平位置同步走它们自己的分支，不受影响。
	 *
	 * @return 需要拐弯时返回这一刻的速度；否则 {@code null}，调用方维持原航向
	 */
	private @Nullable Vec3 huntFlightVelocity() {
		if (this.firstHitDone || this.returning || this.isRemoved() || this.huntingLevel <= 0) {
			return null;
		}
		LivingEntity target = this.lockedTarget;
		if (target == null || !target.isAlive() || !this.isValidSmashTarget(target)) {
			return null;
		}
		Vec3 center = target.getBoundingBox().getCenter();
		double distanceSqr = this.position().distanceToSqr(center);
		double activation = this.huntActivationRadius();
		// ★ 撞墙后的跟踪窗口：临时把转向半径放大到 6 格，让飞盘撞墙后还能拐回锁定目标。
		//   没撞过墙（huntBounceBoostTicks == 0）时这一句完全不改变 activation —— 正常出手
		//   仍是「到生物附近才转」，玩家定的口径不变。
		boolean boosted = this.huntBounceBoostTicks > 0;
		if (boosted) {
			activation = Math.max(activation, HUNT_BOUNCE_RADIUS);
		}
		if (distanceSqr > activation * activation) {
			return null;
		}
		double reach = this.reach();
		if (distanceSqr > reach * reach) {
			return null;
		}
		// ★ 容错：窗口内若目标仍被墙挡住，绝不朝它硬拐 —— 那会贴着同一堵墙反复弹、
		//   看起来像卡住。保持反射方向继续飞，等绕过墙角视线通了下一刻再追。
		if (boosted && !this.hasClearShot(target)) {
			return null;
		}
		// 距离判定用「现在的位置」，转向瞄准用「预判位置」：进圈之后才拐，拐就拐向
		// 目标马上要到的地方，而不是它这一刻站的地方（静止目标速度为 0，完全等价）。
		Vec3 aimPoint = center.add(target.getDeltaMovement().scale(HUNT_LEAD_TICKS));
		Vec3 desired = aimPoint.subtract(this.position());
		if (desired.lengthSqr() < 1.0E-8D) {
			return null;
		}
		Vec3 heading = desired.normalize();
		Vec3 current = this.getDeltaMovement();
		if (this.flightTicks > 1 && current.lengthSqr() > 1.0E-8D) {
			Vec3 smoothed = current.normalize().lerp(heading, HUNT_TURN_SMOOTHING);
			if (smoothed.lengthSqr() > 1.0E-8D) {
				heading = smoothed.normalize();
			}
		}
		return heading.scale(this.speed);
	}

	/**
	 * 寻猎开始转弯的「附近」半径（格）：基础 0 格 + 每级 {@value #HUNTING_RANGE_PER_LEVEL} 格。
	 *
	 * <p>玩家指定口径，与 {@link #smashSearchRadius()} 完全相同（直接复用，避免两处公式漂移）。
	 * 出手时锁定的目标即使远在射程内，飞盘也先按玩家瞄的方向直飞，进这个圈才拐。
	 */
	private double huntActivationRadius() {
		return this.smashSearchRadius();
	}

	/** 飞行途中「寻猎」能锁上的最近生物：半径与重盘追踪半径完全一致。 */
	private @Nullable LivingEntity findHuntTarget() {
		double radius = this.smashSearchRadius();
		if (radius <= 0.0D) {
			return null;
		}
		AABB area = this.getBoundingBox().inflate(radius);
		// 贴身保护与重盘同一口径：出手瞬间脚边的怪不算「自动找到的目标」。
		double minDistance = Math.min(SMASH_SEARCH_MIN_DISTANCE, radius * 0.5D);
		double minSqr = minDistance * minDistance;
		double maxSqr = radius * radius;
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living) || !this.isValidSmashTarget(living)) {
				continue;
			}
			double distance = this.distanceToSqr(living);
			if (distance < minSqr || distance > maxSqr) {
				continue;
			}
			if (!this.hasClearShot(living)) {
				continue;
			}
			if (distance < bestDistance
					|| (distance == bestDistance && best != null && living.getId() < best.getId())) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/** 锁定目标后的三段式轨迹：接近 → 悬停到头顶 → 垂直俯冲。 */
	private Vec3 smashPathVelocity(LivingEntity target) {
		double dx = target.getX() - this.getX();
		double dz = target.getZ() - this.getZ();
		double horizontalDistance = Math.sqrt(dx * dx + dz * dz);
		double targetTop = target.getY() + target.getBbHeight();
		double hoverY = targetTop + SMASH_HOVER_HEIGHT;
		boolean highEnough = this.getY() >= targetTop + SMASH_HOVER_HEIGHT * 0.6D;

		if (!this.diving) {
			// ★ 玩家反馈「高空向下看生物，用重盘攻击却直接下砸」：
			//   旧逻辑只要高出悬停高度 3 格就进 diving，俯冲的水平修正只有 0.45 格/刻、
			//   竖直却掉 1.05 格/刻 —— 从十几格高空出发时，水平还没飞到目标上方，
			//   飞盘已经砸在玩家脚下了。
			//   现在改成「高空斜向接近」：水平用正常巡航速度（随距离收敛，保证先压到目标头顶），
			//   竖直只允许很小的缓降（上限 HEAVY_CLIMB_RISE），绝不继续爬高 —— 既尊重玩家的
			//   向下意图，也不把攒下的落差提前掉光；水平进入 DROP_RADIUS 后再垂直砸下去。
			double heightAbove = this.getY() - hoverY;
			if (heightAbove > SMASH_SLANT_DIVE_ABOVE
					&& horizontalDistance > SMASH_DROP_RADIUS) {
				Vec3 approach = new Vec3(dx, 0.0D, dz).normalize();
				double approachSpeed = Math.min(this.speed, Math.max(0.35D, horizontalDistance * 0.6D));
				double ticksToTarget = Math.max(1.0D, horizontalDistance / approachSpeed);
				double descent = Mth.clamp(heightAbove / ticksToTarget * HIGH_APPROACH_DESCENT_SCALE,
						0.0D, HEAVY_CLIMB_RISE);
				return approach.scale(approachSpeed).add(0.0D, -descent, 0.0D);
			}
			if (horizontalDistance > SMASH_DROP_RADIUS) {
				// 接近：水平朝目标 + 往悬停高度爬；速度随距离收敛，不会冲过头。
				// ★ 玩家要求「优先到目标上方再追踪下砸」：离悬停高度越远，爬得越急
				//   （最高 1.2 格/刻），所以远处锁定的目标会先被拉高、飞到它头顶正上方，再垂直落下来。
				Vec3 direction = new Vec3(dx, 0.0D, dz).normalize();
				double horizontalSpeed = Math.min(this.speed, Math.max(0.35D, horizontalDistance * 0.6D));
				// ★ 头顶被方块挡住时不要再往上顶：原来这里不看 hasHeadroom，天花板下会
				//   每 tick 向上 push → 撞方块 → 反弹 → 再 push，飞盘贴着天花板原地抖，
				//   直到 trackStuck 兜底才收手（玩家看到的「卡住不动」之一）。
				double rise = this.getY() < hoverY && this.hasHeadroom()
						? Math.min(1.2D, Math.max(HEAVY_CLIMB_RISE, (hoverY - this.getY()) * 0.5D))
						: 0.0D;
				this.climbTicks++;
				return direction.scale(horizontalSpeed).add(0.0D, rise, 0.0D);
			}
			if (!highEnough && this.hasHeadroom()) {
				// 已经在头顶正上方，但还不够高：原地垂直爬到悬停高度。
				return new Vec3(0.0D, HEAVY_CLIMB_RISE, 0.0D);
			}
			// 高度够了，或头顶被天花板挡住（不再硬顶，否则会撞一下、弹回、再撞，原地抽搐）
			// ⇒ 就地从当前高度直接砸下去，仍然是「尽量」满足重击条件。
			this.diving = true;
		}

		// 俯冲：垂直向下，水平只留一点修正量，目标跑动也能追上
		Vec3 correction = Vec3.ZERO;
		if (horizontalDistance > 0.15D) {
			correction = new Vec3(dx, 0.0D, dz).normalize()
					.scale(Math.min(this.speed * 0.3D, 0.45D));
		}
		return correction.add(0.0D, -HEAVY_DIVE_SPEED, 0.0D);
	}

	/**
	 * 找不到目标时、按上抛强度 {@code loft}（{@link #loftFactor()}，0~1）走的兜底轨迹：
	 * 「爬升 N 刻 → 俯冲」。
	 *
	 * <p>这样对着天空把重盘抛出去的时候，它仍然会自己飞高再砸下来；而 30°~45° 之间
	 * 按过渡带缩放爬升刻数 —— 抛得越接近垂直，爬得越高、攒下的落差越大（重击越猛）。
	 * {@code loft == 0} 由调用方改成平飞，不会进到这里。
	 */
	private Vec3 freePathVelocity(double loft) {
		Vec3 flat = this.getDeltaMovement();
		Vec3 horizontal = new Vec3(flat.x, 0.0D, flat.z);
		if (horizontal.lengthSqr() < 1.0E-8D) {
			Vec3 view = this.getViewVector(1.0F);
			horizontal = new Vec3(view.x, 0.0D, view.z);
		}
		if (horizontal.lengthSqr() < 1.0E-8D) {
			horizontal = new Vec3(1.0D, 0.0D, 0.0D);
		}
		horizontal = horizontal.normalize();

		// 过渡带：爬升刻数按 loft 线性缩放（30°≈0 刻，45°=满）。向上速度不变，
		// 所以「爬得久 = 飞得高 = 落差大」，与玩家仰角一一对应。
		int climbTicks = Math.max(1, (int) Math.ceil(this.climbTargetTicks * loft));
		if (!this.diving) {
			if (this.climbTicks < climbTicks && this.hasHeadroom()) {
				this.climbTicks++;
				return horizontal.scale(this.speed * 0.8D).add(0.0D, HEAVY_CLIMB_RISE, 0.0D);
			}
			this.diving = true;
		}
		return horizontal.scale(this.speed).add(0.0D, -HEAVY_DIVE_SPEED, 0.0D);
	}

	/** 爬升前向上探测：{@link #HEAVY_HEADROOM} 格内有没有挡路的实心方块。 */
	private boolean hasHeadroom() {
		Vec3 here = this.position();
		Vec3 above = here.add(0.0D, HEAVY_HEADROOM, 0.0D);
		BlockHitResult hit = this.level().clipIncludingBorder(
				new ClipContext(here, above, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		return hit.getType() == HitResult.Type.MISS;
	}

	// ------------------------------------------------------------------
	// 风爆（Wind Burst）：砸中之后把飞盘顶上去，再笔直砸下来
	// ------------------------------------------------------------------

	/**
	 * 砸中生物后判定要不要触发风爆。
	 *
	 * <p>玩家指定的效果：<b>像被风弹炸起来一样沿抛物线向上抛 8 × 等级 格（纯竖直），到顶后再坠下去，
	 * 下坠途中朝脚下能砸的生物寻路</b>。
	 * 追踪目标只有两只候选：出手时瞄的那只 &gt; 刚才砸中的那只，都没有就在脚下柱子里找最近的生物；
	 * 连脚下也没有 ⇒ 直接回手。
	 *
	 * <p><b>风爆可以连发</b>：下砸途中每砸中一次生物都会再进这里判定一次，
	 * 判定条件就是原版重锤「重击」的条件 —— 这一下攒到的<b>原始落差</b>
	 * （飞盘最高点 − 命中高度）仍然大于 {@link #SMASH_FALL_THRESHOLD}。
	 * 满足就再被顶上去 8 × 等级 格，继续往下砸；落差不够了就不再弹，
	 * 老老实实砸到底、砸空回手。{@link #MAX_WIND_BURSTS} 只做无限循环兜底。
	 *
	 * <p>用 {@link #smashRawFall} 而不是 {@link #smashFall} 判定，是因为后者在「借用重盘」
	 * 时会按门槛补底，拿它判会让贴地平飞蹭一下也弹起来。
	 *
	 * @return {@code true} 表示已经进入弹射状态，调用方<b>不要</b>再转入回程
	 */
	private boolean tryWindBurst(ServerLevel level, LivingEntity target, Vec3 hitPos) {
		// ★ 回程途中不再弹：回程会顺手刮到路上挡道的怪，被那一刀再顶上天就成了「回不了手」。
		if (!this.smashActive || this.returning || this.windBursts >= MAX_WIND_BURSTS) {
			return false;
		}
		// ★ 风爆的触发条件 = 原版重锤重击条件：这一下真的从高处砸下来
		if (this.smashRawFall <= SMASH_FALL_THRESHOLD) {
			return false;
		}
		int power = windBurstLevel(level, this.smashWeapon);
		if (power <= 0) {
			return false;
		}
		// 记下本次风爆等级：下砸段的水平追踪半径按它放大（见 windChaseRange()）。
		this.windBurstPower = power;
		this.windBursts++;
		this.windRising = true;
		this.windPlunge = true;
		this.diving = false;
		this.climbTicks = 0;
		this.flightTicks = 0;
		this.windScanTicks = 0;
		// ★ 玩家要求：不是「自己匀速往上飞」，而是像被风弹炸上去一样 ——
		//   一次性给足够向上初速，之后靠重力 + 空气阻力自己减速到顶点（抛物线）。
		//   初速按「想要的弹起高度」反推，弹起高度仍是 8 × 等级 格。
		this.windBallisticVy = windLaunchSpeed(WIND_BURST_RISE_PER_LEVEL * power);
		this.windFallSpeed = 0.0D;
		// ★ 上升段纯竖直（见 windRiseVelocity），所以这里不做任何横向瞄准。
		//   lockedTarget 是玩家出手时瞄的那只，<b>不能清</b>：到顶之后它就是
		//   「追踪下砸」的首选目标（优先级 瞄的那只 &gt; 刚砸中的那只）；
		//   这里只把「刚砸中的那只」记成 smashTarget，作为瞄的那只死掉之后的备选。
		this.smashTarget = target;
		this.hitEntityIds.remove(target.getId());

		// ★ 起跳特效 = 原版风爆附魔那一发「风弹爆炸」，一颗不多一颗不少。
		//
		//   原版 wind_burst 走的是 ExplodeEffect（POST_ATTACK / ATTACKER）：
		//   在施法者脚下炸一次 radius 3.5 的风弹爆炸，爆炸粒子取
		//   {@code ParticleTypes.GUST_EMITTER_LARGE}（半径 ≥ 2 用 large，否则 small），
		//   音效 {@code SoundEvents.WIND_CHARGE_BURST}。所以这里也只发一颗
		//   GUST_EMITTER_LARGE + 那一声，不再自己撒 GUST / CLOUD 充数 ——
		//   原版是「一团气浪轰开」，撒一堆碎粒子反而不像。
		level.sendParticles(ParticleTypes.GUST_EMITTER_LARGE,
				hitPos.x, hitPos.y, hitPos.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.playSound(null, hitPos.x, hitPos.y, hitPos.z,
				SoundEvents.WIND_CHARGE_BURST.value(), SoundSource.PLAYERS, 1.0F, 1.0F);
		return true;
	}

	/** 这一件武器上的风爆等级（借用重盘时读的是合并附魔后的临时栈）。 */
	private int windBurstLevel(ServerLevel level, ItemStack weapon) {
		if (weapon.isEmpty()) {
			return 0;
		}
		return EnchantmentHelper.getItemEnchantmentLevel(
				level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.WIND_BURST),
				weapon);
	}

	/**
	 * 风爆弹射上升：<b>只有竖直位移</b>，速度每刻自己衰减。
	 *
	 * <p>玩家要求「被弹起来再坠下去」：这里不再按固定速度往上「开飞机」，
	 * 而是一次性给足初速（见 {@link #windBallisticVy}），每刻
	 * {@code v ← v × 0.98 − 0.08} —— 越飞越慢，速度归零就是顶点，随后转入下砸段。
	 * 所以同一次弹射里，飞盘越往上越慢，看起来就是被炸上去的。
	 *
	 * <p>玩家还要求「风爆弹起没有水平位移」：上升段横向一格都不许挪，
	 * 水平追踪放到顶点之后（见 {@link #windPlungeVelocity()}）。
	 *
	 * <p><b>上升段不撒粒子</b>：原版 wind_burst 只有「脚下那一下风弹爆炸」，
	 * 之后是被爆炸掀上去、途中什么都不发。这里同样只保留起跳那一颗
	 * {@code GUST_EMITTER_LARGE}（见 {@link #tryWindBurst}）。
	 */
	private Vec3 windRiseVelocity() {
		double rise = this.windBallisticVy;
		if (rise <= 0.0D) {
			return Vec3.ZERO;
		}
		// 这一 tick 先用当前速度往上走，走完再让速度受重力 + 阻力衰减。
		this.windBallisticVy = rise * 0.98D - 0.08D;
		return new Vec3(0.0D, rise, 0.0D);
	}

	/**
	 * 风爆状态机：上升段到顶（或头顶被方块挡住）就转下砸；坠落段脚下没生物就回手。
	 *
	 * <p>放在 {@code tick()} 里、{@code currentVelocity()} 之前执行，这样状态切换
	 * （尤其是「直接回手」）能安全地交给下面正常的回程分支处理。
	 */
	private void updateWindBurstState() {
		if (this.windRising) {
			// 速度已经归零 = 到顶；头顶有方块 = 弹不起来了，都结束上升。
			if (this.windBallisticVy <= 0.0D || !this.hasHeadroom()) {
				this.endWindRise();
			}
			return;
		}
		if (!this.windPlunge || this.returning) {
			return;
		}
		// 下坠段每 4 刻复查一次：脚下柱子里一只生物都没有 ⇒ 直接回手，不空砸地面。
		if (--this.windScanTicks > 0) {
			return;
		}
		this.windScanTicks = 4;
		if (this.nothingLeftToSmash()) {
			this.beginReturn(false);
		}
	}

	/**
	 * 下坠段是否已经「没什么可砸的了」：脚下柱子里没有生物，而且要追的那只
	 * 也不在可追范围（横向 {@link #windChaseRange()} 格、且确实在下方）。
	 */
	private boolean nothingLeftToSmash() {
		if (this.findPreyBelow() != null) {
			return false;
		}
		LivingEntity chase = this.windChaseTarget();
		return chase == null || !this.withinPlungeColumn(chase);
	}

	/**
	 * 这只生物是不是「在飞盘下方、横向够得着」——风爆下坠只砸这样的目标。
	 *
	 * <p>横向取 {@code max(顶点扫描柱半径, 本次追踪半径)}：和「顶点往下看」的柱子至少一致，
	 * 但追踪半径（{@link #windChaseRange()}）放大到超过它时同步放开 —— 否则飞盘正追着
	 * 6 格外的目标，这里却按 5 格判「没东西可砸」提前回手，新半径等于白改。
	 * 竖直要求它不在飞盘上方（否则那不是「下面地上」）。
	 */
	private boolean withinPlungeColumn(Entity entity) {
		double dx = entity.getX() - this.getX();
		double dz = entity.getZ() - this.getZ();
		double horizontal = Math.max(WIND_PLUNGE_SCAN_RADIUS, this.windChaseRange());
		return dx * dx + dz * dz <= horizontal * horizontal
				&& entity.getY() <= this.getY() + 0.5D;
	}

	/**
	 * 风爆顶点往下看：脚下柱子里离飞盘最近的、可以砸的生物；没有返回 {@code null}。
	 *
	 * <p>柱子范围：横向 {@link #WIND_PLUNGE_SCAN_RADIUS} 格、向下 {@link #WIND_PLUNGE_SCAN_DEPTH} 格。
	 * 只认敌对目标 —— 主人、队友、驯服宠物都不算「还有东西可砸」。
	 */
	private LivingEntity findPreyBelow() {
		AABB below = new AABB(
				this.getX() - WIND_PLUNGE_SCAN_RADIUS,
				this.getY() - WIND_PLUNGE_SCAN_DEPTH,
				this.getZ() - WIND_PLUNGE_SCAN_RADIUS,
				this.getX() + WIND_PLUNGE_SCAN_RADIUS,
				this.getY(),
				this.getZ() + WIND_PLUNGE_SCAN_RADIUS);
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, below, this::isPlungePrey)) {
			if (!(candidate instanceof LivingEntity living)) {
				continue;
			}
			double distance = this.distanceToSqr(living);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/** 风爆下砸段「值得追」的生物：活着、敌对、能被投射物命中。 */
	private boolean isPlungePrey(Entity entity) {
		if (!(entity instanceof LivingEntity living) || living.isRemoved() || !living.isAlive()) {
			return false;
		}
		if (entity == this.getOwner() || this.isFriendlyToOwner(entity)) {
			return false;
		}
		return this.canHitEntity(entity);
	}

	/**
	 * 风爆弹起后的「追踪下砸」：
	 * <ol>
	 *   <li>离目标还远 → 水平追过去，只带很轻的下沉（不再往上爬，高度是刚才那一下弹射给的）；</li>
	 *   <li>已经在它头顶正上方 → 垂直砸下去，水平只留一点修正量，目标跑动也追得上；</li>
	 *   <li>目标全都没了 → 就在原地笔直往下砸（{@link #windChaseTarget()} 返回 {@code null}）。</li>
	 * </ol>
	 *
	 * <p><b>★ 水平对齐是「寻猎」附魔的特权</b>：没有寻猎等级时根本不进入下面的追踪分支，
	 * 弹起后<b>原地垂直下砸</b>、落点就是弹起那一格的正下方（不再因为「出手瞄过谁」而横移对齐）。
	 * 这和描边、普通飞盘追踪同一口径 —— 没寻猎就没有横向追踪。
	 *
	 * <p>追谁有严格优先级（<b>仅寻猎盘</b>）：<b>玩家出手时瞄的那只</b> &gt; <b>刚才砸中的那只</b>。
	 * 所以弹起之后即使顺手砸中了别的怪，只要原来瞄的那只还活着，飞盘照样先扑它。
	 *
	 * <p>寻猎盘的水平追踪<b>只在 {@link #windChaseRange()}（{@code 1 + n×(风爆等级×2)} 格）以内</b>生效：
	 * 目标横向跑出这个半径就不再追，原地竖直砸下去。半径随风爆与寻猎等级放大。
	 */
	private Vec3 windPlungeVelocity() {
		// prepareSmash 只认「diving + 落差」才给重击加成，这一段必须保持俯冲态
		this.diving = true;
		// ★ 下坠也按「重力 + 阻力」加速：从顶点的 0 开始越落越快，直到重盘俯冲速度。
		this.windFallSpeed = Math.min(HEAVY_DIVE_SPEED, this.windFallSpeed * 0.98D + 0.08D);
		double sink = this.windFallSpeed;
		// ★ 玩家要求：取消「风爆重盘没有寻猎也会水平对齐」这条设定。
		//   水平对齐到锁定目标头顶是寻猎附魔的特权 —— 和描边、普通飞盘追踪同一口径：
		//   没有寻猎等级就原地垂直下砸，落点就是弹起那一格的正下方，不横向追任何目标。
		//   有寻猎时下面这段照旧，轨迹与改前逐字节一致。
		if (this.huntingLevel <= 0) {
			return new Vec3(0.0D, -sink, 0.0D);
		}
		LivingEntity target = this.windChaseTarget();
		if (target == null) {
			return new Vec3(0.0D, -sink, 0.0D);
		}
		double dx = target.getX() - this.getX();
		double dz = target.getZ() - this.getZ();
		double flat = Math.sqrt(dx * dx + dz * dz);
		// ★ 超出「1 + n×(风爆等级×2)」格：不追，直接往下砸。
		//   追谁、追多远都是风爆带来的额外重击专属；没有风爆时这个方法根本不会被调用到。
		if (flat > this.windChaseRange()) {
			return new Vec3(0.0D, -sink, 0.0D);
		}
		if (flat > SMASH_DROP_RADIUS) {
			Vec3 direction = new Vec3(dx, 0.0D, dz).normalize();
			double horizontalSpeed = Math.min(this.speed, Math.max(0.35D, flat * 0.6D));
			// 追踪段只允许很轻的下沉：再往上爬就变成「越弹越高、永远不落地」
			return direction.scale(horizontalSpeed).add(0.0D, -Math.min(0.35D, sink), 0.0D);
		}
		Vec3 correction = Vec3.ZERO;
		if (flat > 0.15D) {
			correction = new Vec3(dx, 0.0D, dz).normalize()
					.scale(Math.min(this.speed * 0.3D, 0.45D));
		}
		return correction.add(0.0D, -sink, 0.0D);
	}

	/**
	 * 风爆下砸段要追的那只生物：<b>出手时瞄的那只</b>优先，它没了才追<b>刚才砸中的那只</b>；
	 * 两只都没了返回 {@code null}（= 原地下砸）。
	 */
	private LivingEntity windChaseTarget() {
		if (this.lockedTarget != null && this.lockedTarget.isAlive() && !this.lockedTarget.isRemoved()) {
			return this.lockedTarget;
		}
		if (this.smashTarget != null && this.smashTarget.isAlive() && !this.smashTarget.isRemoved()) {
			return this.smashTarget;
		}
		return null;
	}

	/**
	 * 风爆弹射结束（速度归零 / 头顶被挡）：转入「坠落 + 向下寻路」。
	 *
	 * <p>追谁：先看 {@link #windChaseTarget()}（出手时瞄的那只 &gt; 刚才砸中的那只），
	 * 都没有就在脚下柱子里找最近的生物。三样都没有 ⇒ 玩家要求「下面地上没有生物就回手」，
	 * 直接 {@link #beginReturn(boolean)}，不再空砸一下地面。
	 *
	 * <p>这里<b>不清</b> {@code lockedTarget} —— 它是优先级最高的追踪目标。
	 */
	private void endWindRise() {
		this.windRising = false;
		this.windBallisticVy = 0.0D;
		this.windFallSpeed = 0.0D;
		this.climbTicks = 0;
		this.flightTicks = 0;
		this.maxFlightTicks = Math.max(this.maxFlightTicks, HEAVY_FLIGHT_TICKS);
		this.windScanTicks = 0;

		LivingEntity prey = this.windChaseTarget();
		if (prey == null || !this.withinPlungeColumn(prey)) {
			prey = this.findPreyBelow();
		}
		if (prey == null) {
			// 下面地上什么都没有：不往地上砸，直接回手。
			this.beginReturn(false);
			return;
		}
		this.smashTarget = prey;
		// 直接进入俯冲态：prepareSmash 只认「diving + 落差」这一套，
		// 不置真就砸不出重击加成，也不会崩地。
		this.diving = true;
	}

	/** 从 {@code from} 沿 {@code dir} 走 {@code step} 格会不会撞到实心方块。 */
	private boolean pathIsClear(Vec3 dir, double step) {
		Vec3 here = this.position();
		Vec3 there = here.add(dir.normalize().scale(Math.max(step, 0.6D)));
		BlockHitResult hit = this.level().clipIncludingBorder(
				new ClipContext(here, there, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
		return hit.getType() == HitResult.Type.MISS;
	}

	/**
	 * 直线方向被挡住时挑一个能走的方向：在水平面左右各偏 30°/60°/90° 里找第一条通的，
	 * 再退一步试"抬升"——保证飞盘能绕过墙角/地形回来，而不是一直撞墙。
	 */
	private Vec3 pickClearHeading(Vec3 desired) {
		double step = Math.max(0.8D, this.returnSpeed);
		double[] yawOffsets = { 30.0D, -30.0D, 60.0D, -60.0D, 90.0D, -90.0D };
		for (double degrees : yawOffsets) {
			double radians = Math.toRadians(degrees);
			double cos = Math.cos(radians);
			double sin = Math.sin(radians);
			Vec3 rotated = new Vec3(desired.x * cos - desired.z * sin, desired.y, desired.x * sin + desired.z * cos);
			if (!pathIsClear(rotated, step)) {
				continue;
			}
			// 抬高一点，避免贴地平飞擦到台阶边沿
			return rotated.normalize().add(0.0D, 0.15D, 0.0D).normalize();
		}
		// 四面都堵：先垂直往上爬，等下几刻再水平追
		return new Vec3(0.0D, 1.0D, 0.0D);
	}

	/**
	 * 末影飞盘的「跳过飞行」：服务端首次 tick 一次性结算整条<b>模拟弹射轨迹</b>并立刻转入回收。
	 *
	 * <p>玩家要求：用了四颗末影珍珠，所以「直接跳过飞行这一过程，只提供结果」。
	 * 这里按飞盘真正的物理走一遍：直飞 → 撞方块反射 → 继续飞，直到射程用完或弹射额度用尽。
	 *
	 * <p>★ 玩家最新要求：
	 * <ol>
	 *   <li><b>不出现飞行中的末影飞盘实体</b> —— 实体本身隐身（渲染层另有一道拦截，
	 *       见 {@code ThrowingDiscRenderer}）；</li>
	 *   <li><b>粒子只在「模拟轨迹的速度方向改变」的那一刻生成</b> —— 也就是每个撞墙反射点，
	 *       以及沿途撞到生物的位置；不再沿整条航线铺连续轨迹（那样看起来像真的有东西在飞）。</li>
	 *   <li><b>带寻猎时首段朝锁定目标对准</b>：常规飞盘靠逐帧 huntFlightVelocity 拐向 lockedTarget，
	 *       一次性结算的模拟路径没有逐帧过程，因此这里在首段起步前显式对准标记目标，
	 *       避免「更近的标记目标没被直线穿过、反而命中直线上更远的怪」。撞墙反射后不再主动拐。</li>
	 * </ol>
	 */
	private void enderInstantFlight() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		Vec3 from = this.position();
		Vec3 heading = this.getDeltaMovement();
		if (heading.lengthSqr() < 1.0E-8D) {
			heading = this.getViewVector(1.0F);
		}
		Vec3 dir = heading.normalize();

		// ★ 玩家要求：末影盘也要打中「寻猎标记的生物」。常规飞盘靠 huntFlightVelocity()
		//   在飞行途中拐向 lockedTarget，但末影盘一次性算完整条轨迹、dir 取纯出手方向，
		//   标记目标若不在出手直线上（哪怕更近）就不会被这段穿过，反而命中直线上更远的怪。
		//   这里在<b>首段起步前</b>给一次对准机会：带寻猎 + 标记目标有效 + 在射程内 + 视线通畅
		//   时，把首段方向改朝锁定目标（带 HUNT_LEAD_TICKS 提前量，与常规飞盘同口径）。
		//   撞墙反射之后仍保持镜面反射、不再主动拐 —— 保留末影盘「直线 + 反射」的物理手感，
		//   且避免贴着同一堵墙反复追一个视线已被挡住的目标。
		if (this.huntingLevel > 0 && this.lockedTarget != null
				&& this.isValidSmashTarget(this.lockedTarget) && this.hasClearShot(this.lockedTarget)) {
			Vec3 center = this.lockedTarget.getBoundingBox().getCenter();
			center = center.add(this.lockedTarget.getDeltaMovement().scale(HUNT_LEAD_TICKS));
			double lockDistSqr = from.distanceToSqr(center);
			double lockReach = this.reach();
			if (lockDistSqr <= lockReach * lockReach) {
				Vec3 aim = center.subtract(from);
				if (aim.lengthSqr() > 1.0E-8D) {
					dir = aim.normalize();
				}
			}
		}

		// ★ 玩家要求：飞行中的末影盘实体不出现。这里先把自己标隐身（数据同步给客户端），
		//   渲染器那边再按物品类型直接不画 —— 双保险，连回收动画也看不到实体。
		this.setInvisible(true);

		double remaining = this.reach();
		int ricochetBudget = this.maxRicochets();
		int bounces = 0;
		Vec3 point = from;
		// 每段最多一次「撞墙反射」；上限取弹射额度 +2（射程耗尽那一段不弹），再夹一个硬顶防死循环。
		int maxSegments = Math.min(32, ricochetBudget + 2);

		for (int segment = 0; segment < maxSegments && remaining > 1.0E-3D; segment++) {
			Vec3 target = point.add(dir.scale(remaining));
			BlockHitResult blockHit = serverLevel.clipIncludingBorder(
					new ClipContext(point, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
			Vec3 segmentEnd = blockHit.getType() == HitResult.Type.MISS ? target : blockHit.getLocation();

			// ★ 末影盘的模拟弹射段同样按「碰撞面点火」处理，火焰附加的传送门 / 篝火交互
			//   与真的飞过去完全一致（模拟命中点就是这里）。
			if (blockHit.getType() != HitResult.Type.MISS) {
				DiscFireInteraction.onBlockHit(serverLevel, blockHit, this.getDiscStack(), this);
			}

			// 沿这一段：挖掉这段挖得动的方块，并结算生物命中 —— 与常规飞行同口径。
			// 每段开一次新的「本段命中表」：和 bounce() 里 hitEntityIds.clear() 一个意思，
			// 弹射之后的航段可以把同一只生物再打一次。
			this.breakBlocksAlong(point, segmentEnd);
			// ★ 玩家要求：模拟轨迹碰到水 / 雨时按与「飞行中入水」相同的口径处理
			//   （扣 1 点耐久 + 立刻结束这条模拟路径转回程）。末影盘本体停在出手点，
			//   isInWater() 看不到沿途的水，所以必须在模拟段上自己采样。
			if (this.enderWetHitAlong(serverLevel, point, segmentEnd)) {
				return;
			}
			this.hitEntityIds.clear();
			this.hitEntitiesAlong(point, segmentEnd);
			// ★ 持盾格挡：hitEntitiesAlong 里 reflectOffShield 对普通盘已经把盘在
			//   「模拟命中点」掉成物品、清空 discStack 并 discard 实体（主人失去这枚盘）。
			//   此时必须立刻跳出整条模拟轨迹 —— 否则下面还会继续反射、最后又走
			//   returnToOwner，把一枚已经掉在地上的盘「变回」背包里。
			//   忠诚盘不会被 discard（它会转入回程 / 由本方法末尾直接 returnToOwner），
			//   照常走完模拟段即可。
			if (this.isRemoved()) {
				return;
			}
			this.spawnEnderParticlesAtHitEntities(serverLevel, point, segmentEnd);

			remaining -= segmentEnd.distanceTo(point);
			point = segmentEnd;

			if (blockHit.getType() == HitResult.Type.MISS) {
				// 这一段飞满射程、没碰到东西：没有方向改变，也就不再生成粒子。
				break;
			}

			// ★ 撞到方块 ⇒ 速度方向即将在这里改变 ⇒ 就在这一点爆一簇末影珍珠传送粒子，
			//   并补上「弹射」那一下的<b>音效 + 火花</b>（与真实飞行撞墙的 {@code bounce()} 同一套反馈，
			//   否则模拟路径里的弹射是「哑」的）。
			spawnEnderParticles(serverLevel, point);
			// ★ 每个「模拟碰撞点」留一枚对应状态的飞盘残影（5 刻后消失）。
			this.spawnDiscAfterimage(serverLevel, point, blockHit.getDirection());
			serverLevel.playSound(null, point.x, point.y, point.z,
					FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.6F, 1.4F);
			serverLevel.sendParticles(ParticleTypes.CRIT, point.x, point.y, point.z,
					5, 0.15D, 0.15D, 0.15D, 0.1D);

			if (bounces >= ricochetBudget) {
				// 弹射额度用尽：盘子留在墙上，不再反射（与常规飞行的上限硬闸一致）。
				break;
			}
			// ★ 玩家要求：末影模拟路径也要有常规飞行的「拐角防抖」——
			//   连续几次撞墙都落在同一小片区域 ⇒ 判定卡在拐角 A→B→A 来回弹，
			//   立刻结束这条模拟轨迹（break，不再反射、不再消耗弹射次数），
			//   与物理 bounce()/tryElasticSeekRicochet 的 noteWallBounce 同口径。
			//   末影盘本体留在出手点，break 后走方法末尾的 returnToOwner 瞬时回手。
			if (this.noteWallBounce(point)) {
				break;
			}
			Direction face = blockHit.getDirection();
			Vec3 normal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
			Vec3 reflected = dir.subtract(normal.scale(2.0D * dir.dot(normal)));
			if (reflected.lengthSqr() < 1.0E-6D) {
				reflected = normal;
			}
			// 从命中面外侧一点点继续，避免下一段起点还在方块里（与 bounce() 同一套 placeOutside）。
			point = this.placeOutside(point, face, point);
			dir = reflected.normalize();
			bounces++;
		}

		// ★ 飞盘本体<b>不挪到终点、也不飞回来</b> —— 位置留在出手点。
		//
		// ★ 玩家要求：末影盘回收要「<b>立刻播回收的 HUD 动画</b>」，而不是「短时间变空」。
		//   原来走 beginCollect()：先播 6 刻「缩小吸进胸口」，那 6 刻里玩家手里是空的
		//   （飞盘已经出手、还没放回背包），看着就是「丢出去 → 手空一会儿 → 啪地一下出现」。
		//   现在直接 returnToOwner()：立刻把盘放回背包并发状态包，客户端收到后
		//   setPopTime(5) ⇒ 原版 HUD 自己画那一下拾取形变（和原版捡东西一模一样）。
		//
		// ★ 发射器 / 旋风发射器发射的末影盘没有主人可吸：转回程飞回那台装置
		//   （见 dispenserReturn / launcherReturn）。
		if (this.dispenserReturn != null || this.launcherReturn != null) {
			this.beginReturn(false);
		} else if (this.getOwner() instanceof Player) {
			this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
					FullFunnyModSounds.DISC_RETURN.get(), SoundSource.PLAYERS, 0.6F, 1.15F);
			this.returnToOwner();
		} else if (this.getOwner() instanceof Mob && !full_funny.util.PlayerSideOwnership.isPlayerSide(this.getOwner())) {
			// ★ 玩家要求：生物用末影飞盘也要「和玩家一直按右键一样」连发。
			//   末影盘这一整段本来就是瞬间结算、没有真实飞行，玩家侧直接 returnToOwner 瞬时回手；
			//   生物侧原来走 beginCollect（6 刻缩小动画），那 6 刻主手是空的 ⇒ canThrow 为 false，
			//   于是「扔一枚 → 空手 6 刻 → 再扔」，根本连发不起来。
			//   这里对<b>敌方生物</b>（含飞盘变种射手）改成瞬时回手，下一刻就能再扔；
			//   玩家的狼等玩家阵营生物仍走原来的收集动画，不改变既有手感。
			this.returnToOwner();
		} else {
			this.beginCollect();
		}
	}

	/**
	 * 末影飞盘在模拟的碰撞点处生成一个对应状态的残影（5 刻后消失）。
	 * <p>物品栈直接拷这枚盘 ⇒ 材质 / 附魔光效 / 名字对应；自转相位取当前 tickCount。
	 */
	private void spawnDiscAfterimage(ServerLevel level, Vec3 point, Direction face) {
		double nx = face == null ? 0.0D : face.getStepX() * BLOCK_HIT_SURFACE_OFFSET;
		double ny = face == null ? 0.0D : face.getStepY() * BLOCK_HIT_SURFACE_OFFSET;
		double nz = face == null ? 0.0D : face.getStepZ() * BLOCK_HIT_SURFACE_OFFSET;
		this.spawnDiscAfterimageAt(level, point.add(nx, ny, nz));
	}

	/** 模拟轨迹撞到生物时留残影：沿飞盘来向反推一点，贴在生物朝向飞盘那侧。 */
	private void spawnDiscAfterimageAtHitEntity(LivingEntity target, Vec3 hitPos, Vec3 from) {
		if (!(this.level() instanceof ServerLevel level)) {
			return;
		}
		Vec3 normal = hitPos.subtract(from);
		normal = normal.lengthSqr() < 1.0E-8D ? new Vec3(0.0D, 1.0D, 0.0D) : normal.normalize();
		this.spawnDiscAfterimageAt(level, hitPos.add(normal.scale(-ENTITY_HIT_SURFACE_OFFSET)));
	}

	/** 在指定坐标放一枚短命残影（物品栈 / 自转相位与本体一致）；整枚飞盘只放一次。 */
	private void spawnDiscAfterimageAt(ServerLevel level, Vec3 pos) {
		if (this.afterimageSpawned) {
			return;
		}
		this.afterimageSpawned = true;
		full_funny.util.DiscAfterimages.spawnAt(level, this.getDiscStack(), pos, this.tickCount);
	}

	/**
	 * 这一段航线上被撞到的生物，各自在身体中心补一簇末影珍珠传送粒子。
	 *
	 * <p>玩家要求「轨迹碰到生物的地方生成粒子」：撞生物同样是「轨迹方向改变 / 相撞」的位置，
	 * 所以和撞墙的反射点一起，是仅有的两种生成时机。
	 */
	private void spawnEnderParticlesAtHitEntities(ServerLevel level, Vec3 from, Vec3 to) {
		AABB search = new AABB(from, to).inflate(1.0D);
		for (Entity entity : level.getEntities(this, search,
				e -> e instanceof LivingEntity && this.hitEntityIds.contains(e.getId()))) {
			spawnEnderParticles(level, new Vec3(entity.getX(),
					entity.getY() + entity.getBbHeight() * 0.5D, entity.getZ()));
		}
	}

	/**
	 * 末影人传送那一簇粒子的<b>粒子数</b>（玩家要求「末影飞盘的紫色粒子明显比末影人传送时生成的少」）。
	 *
	 * <p>原版 {@code LivingEntity#randomTeleport} 沿「旧位置 → 新位置」的连线铺 {@code 128} 个
	 * {@link ParticleTypes#PORTAL}，扩散半径是生物包围盒（末影人 0.6 × 2.9，即水平 ±0.6、
	 * 竖直 0~2.9）。这里取同一个数量级，飞盘尺寸小所以扩散略收窄，密度与之相当。
	 */
	private static final int ENDER_PARTICLE_COUNT = 128;

	/** 一簇末影传送粒子的水平扩散半径（末影人 0.6 的一半 = ±0.6，这里按飞盘尺寸收一点）。 */
	private static final double ENDER_PARTICLE_SPREAD = 0.5D;

	/** 一簇末影传送粒子的竖直扩散半径（≈ 末影人高度的一半）。 */
	private static final double ENDER_PARTICLE_SPREAD_Y = 1.0D;

	/**
	 * 在一点撒一簇末影传送粒子（{@link ParticleTypes#PORTAL}）。
	 *
	 * <p>★ 玩家要求：粒子的<b>数量</b>要和末影人传送时一样明显，所以按原版
	 * {@code LivingEntity#randomTeleport} 的 128 个铺开；速度给 0 让它们原地消散
	 * （原版那 128 个也是沿连线均匀撒、速度只为了形成"撕裂"感，飞盘这里不需要拖尾）。
	 */
	private void spawnEnderParticles(ServerLevel level, Vec3 at) {
		level.sendParticles(net.minecraft.core.particles.ParticleTypes.PORTAL,
				at.x, at.y, at.z, ENDER_PARTICLE_COUNT,
				ENDER_PARTICLE_SPREAD, ENDER_PARTICLE_SPREAD_Y, ENDER_PARTICLE_SPREAD, 0.15D);
	}

	/** 沿途穿透攻击：每个生物每段飞行只打一次。 */
	private void hitEntitiesAlong(Vec3 from, Vec3 to) {
		// ★ 风爆上升段一律不结算伤害：飞盘此刻正从刚砸中的那只生物身上往上抬，
		//   和它 / 它同伴的包围盒还会重叠一两刻 —— 不挡的话每次弹射都会白蹭一刀，
		//   连发时伤害就翻倍了。上升本来就是「被风顶上去」的过程，不打人。
		if (this.windRising) {
			return;
		}
		AABB search = new AABB(from, to).inflate(1.0D);
		List<Entity> candidates = this.level().getEntities(this, search, this::canHitEntity);
		for (Entity candidate : candidates) {
			if (!(candidate instanceof LivingEntity living)) {
				continue;
			}
			// ★ 玩家要求：末影飞盘「第一次命中」无视防误伤，之后的攻击遵循防误伤。
			//   canHitEntity 在段首筛选时按 firstHitDone == false 放行了"自己人"；这里按当前状态
			//   再拦一次，保证同一段 / 后续段内也只有真正打中的那一下能无视防误伤。
			//   常规飞盘的"自己人"早被 canHitEntity 排除，这段对它们无影响。
			if (this.firstHitDone
					&& full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())
					&& full_funny.util.PlayerSideOwnership.isPlayerSide(this.getOwner())
					&& this.isFriendlyToOwner(living)) {
				continue;
			}
			// ★ 还没爬到它头顶：从锁定目标身上穿过去（否则近距离对着它扔会直接擦一下，
			//   永远走不到「先升到上方再砸下来」那一步）
			if (this.shouldPassThrough(candidate)) {
				continue;
			}
			if (!this.hitEntityIds.add(candidate.getId())) {
				continue;
			}
			// 已经记进命中表但没真正碰到（包围盒没和这条线段相交）—— 撤回，留给后面的段
			Optional<Vec3> hit = living.getBoundingBox().inflate(ENTITY_HIT_MARGIN).clip(from, to);
			if (hit.isEmpty()) {
				this.hitEntityIds.remove(candidate.getId());
				continue;
			}
			// ★ 末影盘的模拟轨迹撞到生物时也留残影（含被盾挡下的情况）。
			if (EnderDiscTraits.isEnderDisc(this.getDiscStack())) {
				this.spawnDiscAfterimageAtHitEntity(living, hit.get(), from);
			}
			// ★ 盾面判定：目标正在用盾（BLOCKS_ATTACKS 生效）且飞盘是从他"正面"飞来的
			//   ⇒ 飞盘砸在盾面上，不扣耐久、也不结算普通伤害，盾牌完封。
			//   普通盘直接变成掉落物；带忠诚的盘由 reflectOffShield 转入回程回收。
			if (blocksWithShield(living, from)) {
				this.reflectOffShield(living, hit.get());
				return;
			}
			int ricochetsBefore = this.ricochets;
			this.damageEntity(living, hit.get());
			// 砸中生物后已经在 damageEntity 里转入回程 / 风爆弹射 / 生物弹射：这一 tick 不再结算后面的候选。
			// ★ 生物弹射会当场掰弯航向，但这条线段还是旧方向的 —— 继续往下结算会把「旧路径上
			//   顺路的怪」也一起打掉，看起来像一次穿了好几只。弹一次就收手。
			if (this.returning || this.windRising || this.isRemoved()
					|| this.ricochets != ricochetsBefore) {
				return;
			}
		}
	}

	/**
	 * 这个生物是不是用盾牌正面挡住了飞盘。
	 *
	 * <p>26.1.2 的盾牌判定走 {@code LivingEntity#getItemBlockingWith()}：
	 * {@code useItem} 上带 {@code BLOCKS_ATTACKS} 组件、并且已经举了足够久，才返回非 null。
	 * 盾面朝向按原版 {@code applyItemBlocking} 的口径：<b>只看水平方向 + 头部朝向</b>，
	 * 阈值 0.15（约 ±81°）。这样判成「撞盾」时原版那次格挡一定成立。
	 */
	private boolean blocksWithShield(LivingEntity target, Vec3 from) {
		// ★ 玩家要求：重盘与末影飞盘的攻击<b>绕过举盾</b> —— 它们不该被判成「撞盾 ⇒ 掉地上」，
		//   而是正常造成伤害。伤害类型那边也已经挂进 #minecraft:bypasses_shield，
		//   两层都让开，盾牌才不会把这次攻击吃掉（见 DiscDamageTypes）。
		if (full_funny.util.DiscDamageTypes.bypassesShield(this.getDiscStack())) {
			return false;
		}
		ItemStack blocking = target.getItemBlockingWith();
		if (blocking == null || blocking.isEmpty()) {
			return false;
		}
		Vec3 toDisc = new Vec3(from.x - target.getX(), 0.0D, from.z - target.getZ());
		if (toDisc.lengthSqr() < 1.0E-6D) {
			// 正上方 / 正下方：原版按 90° 边界算格挡。
			return true;
		}
		Vec3 headLook = Vec3.directionFromRotation(0.0F, target.getYHeadRot());
		return headLook.dot(toDisc.normalize()) > 0.15D;
	}

	/**
	 * 砸在盾面上：普通飞盘当场变成掉落物；<b>带忠诚的飞盘立刻转入回程回收</b>。
	 *
	 * <p>玩家要求：被盾牌挡下就等于被拍飞在地上，直接掉出来给玩家捡；但忠诚盘本来就会
	 * 回到主人手里，没理由因为挡了一下就丢掉——所以改成回程。重盘绕过举盾
	 * （见 {@link #blocksWithShield}），走不到这里。
	 */
	private void reflectOffShield(LivingEntity target, Vec3 hitPos) {
		this.level().playSound(null, hitPos.x, hitPos.y, hitPos.z,
				SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.9F, 1.1F);
		// ★ 修复「盾挡飞盘不扣盾耐久」：以前这里只播个音效就直接掉盘，完全没走原版的
		//   盾牌磨损。现在按「飞盘本来能造成的伤害」当 blockAmount 调原版扣耐久方法，
		//   和原版箭矢 / 近战打在盾上的结算口径一致。忠诚盘回手也一样要扣盾耐久。
		wearShieldOnBlock(target, Math.max(1.0F, this.getDamage()));

		// ★ 忠诚盘被盾挡下：不掉在地上，立刻转入回收流程。
		//   用 beginReturn(false) 保留命中表 —— 挡盾那只已经记进去了，回程别再刮它一次。
		//   末影盘例外：它的整条模拟轨迹结束后本来就直接 returnToOwner()，不必再叠一次回程音。
		if (this.isLoyalDisc()) {
			if (!EnderDiscTraits.isEnderDisc(this.getDiscStack())) {
				this.beginReturn(false);
			}
			return;
		}

		if (this.level() instanceof ServerLevel serverLevel) {
			// 沿"被弹开"的方向丢出去，但速度必须很小 —— 玩家要求掉在「打盾的地方」
			Vec3 away = this.getDeltaMovement().scale(-1.0D);
			if (away.lengthSqr() < 1.0E-6D) {
				away = new Vec3(0.0D, 1.0D, 0.0D);
			}
			ItemStack stack = this.getDiscStack();
			if (!stack.isEmpty()) {
				// ★ 玩家要求：玩家本人 / 玩家的驯服生物（狼狗等）扔出的飞盘，撞盾掉落时
				//   保留撞盾前的原耐久，不降级损坏；只有怪物扔来的盘仍压成 10%~30% 残破货。
				//   判定只看主人是谁（PlayerSideOwnership.isPlayerSide），与被挡的是玩家还是怪物无关
				//   —— 旧写法要求「目标也是玩家」，玩家扔的盘被举盾怪物挡下时会被误降级。
				Entity owner = this.getOwner();
				ItemStack dropStack = full_funny.util.PlayerSideOwnership.isPlayerSide(owner)
						? stack.copy()
						: MobDiscEquipment.degradeDisc(stack, this.getRandom());
				ItemEntity drop = new ItemEntity(serverLevel, hitPos.x, hitPos.y + 0.05D, hitPos.z, dropStack);
				// ★ 打上原主人 UUID：怪物被缴械后找盘时优先找回「自己掉的这枚老盘」。
				MobDiscEquipment.tagDroppedDisc(drop, owner);
				double speed = Math.max(0.015D, this.speed * 0.04D);
				Vec3 push = away.normalize().scale(speed);
				drop.setDeltaMovement(push.x, 0.02D, push.z);
				// ★ 玩家要求：飞盘变种的盘被盾弹掉后要能捡回去。原版 ItemEntity 怪物不会
				//   自动拾取，捡盘全靠 MobDiscEquipment#tickSeek 的自定义逻辑；而那条逻辑
				//   只在 isSeeking 标记下运行，标记由 20 刻巡检设置，且 isDisarmed 又会因为
				//   附近还有飞行中的盘而误判「没被缴械」。这里在掉盘瞬间直接让原主人进入
				//   找盘状态，确保它一定会走过去把弹掉的盘捡回来。
				drop.setPickUpDelay(0);
				if (owner instanceof net.minecraft.world.entity.Mob mob
						&& MobDiscEquipment.isArcher(mob)) {
					MobDiscEquipment.beginSeek(mob);
				}
				serverLevel.addFreshEntity(drop);
				this.setDiscStack(ItemStack.EMPTY);
			}
		}
		this.discard();
	}

	/**
	 * 这枚飞盘本体是否带原版「忠诚」。直接读物品栈，和投掷 / 环绕的口径一致
	 * （{@code DiscOrbit.loyalty} 用的是同一把钥匙）。
	 */
	private boolean isLoyalDisc() {
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty()) {
			return false;
		}
		var loyalty = this.level().registryAccess()
				.lookupOrThrow(Registries.ENCHANTMENT)
				.getOrThrow(Enchantments.LOYALTY);
		return EnchantmentHelper.getItemEnchantmentLevel(loyalty, stack) > 0;
	}

	/**
	 * 原版 26.1.2 的盾牌磨损入口：{@code BlocksAttacks#hurtBlockingItem}。
	 *
	 * <p>不能走 {@code LivingEntity#applyItemBlocking} —— 那方法要 {@code damageContainers}
	 * 栈顶非空（只在 {@code hurtServer} 内部成立），这里单独调用会直接抛异常。
	 * 直接拿目标正在举着的盾 + 它的 {@code BLOCKS_ATTACKS} 组件扣耐久，第 5 个参数就是
	 * 玩家指定的 {@code blockAmount}（飞盘能造成的伤害值）。
	 */
	private static void wearShieldOnBlock(LivingEntity target, float blockAmount) {
		ItemStack blocking = target.getItemBlockingWith();
		if (blocking == null || blocking.isEmpty()) {
			return;
		}
		BlocksAttacks attacks = blocking.get(DataComponents.BLOCKS_ATTACKS);
		if (attacks == null) {
			return;
		}
		int shieldDamage = Math.max(1, Math.round(blockAmount));
		attacks.hurtBlockingItem(target.level(), blocking, target,
				target.getUsedItemHand(), blockAmount, shieldDamage);
	}

	/**
	 * 怪物掉落的飞盘品质：耐久比原来（只剩 1~3 点）多不少，但仍是明显的残破货。
	 *
	 * <p>★ 玩家要求「捡起<b>别人的</b>飞盘时，掉落时不要改变它」——所以只有
	 * 「生成时就发给它的那枚」（{@code MobDiscEquipment#isBorrowedDisc} 为 false）才降级；
	 * 捡来的盘保持原样，之后只按发射次数自然磨损。
	 * 玩家本人 / 玩家的狼狗掉出来的也保持原样。
	 */
	private ItemStack mobDropQuality(ItemStack stack) {
		Entity owner = this.getOwner();
		if (!(owner instanceof net.minecraft.world.entity.monster.Monster)
				|| (owner instanceof Mob mob && MobDiscEquipment.isBorrowedDisc(mob))
				|| !stack.isDamageableItem()) {
			return stack.copy();
		}
		return MobDiscEquipment.degradeDisc(stack, this.getRandom());
	}

	private void damageEntity(LivingEntity target, Vec3 hitPos) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		// ★ 先定这一下是不是「重击」：重盘本体直接砸；普通飞盘要走一次借用
		//   （借用冷却中就没有重击效果），借用成功则所有重盘进 3 秒冷却。
		//   群伤的额外目标共用这同一份重击判定，不会重复起冷却。
		this.prepareSmash(target, hitPos);
		// ★ 智能群伤：第一次打中生物，就把它周围一圈的其它生物一起结算一次，
		//   然后自动转入回程 —— 一次出手 = 一次群体打击，不再继续飞着一个个戳。
		boolean groupNow = !this.groupHitDone;
		if (groupNow) {
			this.groupHitDone = true;
		}
		boolean hit = this.applyHit(target, hitPos);
		// ★ 玩家要求：普通飞盘命中<b>正在持盾格挡</b>的玩家时，不再造成任何伤害
		//   （包括不让投掷者挨回头伤害），而是直接转成掉落物掉在地上。
		//   正常情况上面的 `blocksWithShield` 已经拦下了；这里兜住「朝向判定和原版
		//   格挡略有出入、`hurtServer` 仍返回 false」的边界情况。
		if (!hit && blocksWithShield(target, this.position())) {
			this.reflectOffShield(target, hitPos);
			return;
		}
		if (this.isRemoved()) {
			return;   // 这一下把飞盘打碎了
		}
		// ★ 药水飞盘：命中生物 ⇒ 按形态挂效果 / 范围作用 / 区域云，并扣 1 点残余量。
		//   放在伤害结算之后：被盾挡下 / 无敌帧吞掉的那一下不消耗药水；
		//   applyHit 成功才到这里（返回 false 时上面没 return，但目标没吃伤害不该耗药水，
		//   所以这里显式判断 hit）。怪物自带的原版箭矢药水效果也在这里一起给。
		if (hit) {
			ItemStack potionDisc = this.getDiscStack();
			full_funny.potion.PotionDiscData potionData = potionDisc.get(
					full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
			// ★ 焦骸的「虚弱 I 残留 ⇒ 虚弱 II」必须在药水结算<b>之前</b>取快照：
			//   这一下可能正好把最后 1 点残留扣光，扣完再读就读不到那条虚弱了。
			boolean weaknessResidue = MobDiscArrowEffects.hasWeaknessResidue(potionDisc);
			if (potionData != null) {
				full_funny.potion.PotionDiscEffects.onEntityHit(
						serverLevel, this, this.getOwner(), target, hitPos, potionData);
			}
			this.applyMobArrowEffect(serverLevel, target, weaknessResidue);
		}
		// ★ 重击的视听反馈按原版重锤来：一次砸击只演一套（音效 + DUST_PILLAR 冲击波 + 落地碎块），
		//   所以在主目标这里播一次；下面群伤波及的其它目标只结算伤害，不重复放。
		if (hit && this.smashActive) {
			this.playSmashFeedback(serverLevel, target, hitPos);
		}
		// ★ 玩家要求：这一下真的砸成了重击 ⇒ 飞盘的「下落高度」从这里重新起算。
		//   否则 apexY 会一直留着那次爬升的最高点，之后一路往下砸时，
		//   底下每一只怪都按最开始的落差吃满重击加成（砸得越深越离谱），
		//   风爆的「落差是否够」也会被这个旧最高点一直骗成「够」。
		if (hit && this.smashActive) {
			this.apexY = this.getY();
		}
		if (groupNow) {
			this.damageNeighboursInLine(target, hitPos);
			if (this.isRemoved()) {
				return;
			}
		}
		// ★ 风爆：砸中之后先被顶上去 8 × 等级 格，然后往下砸 ——
		//   无寻猎时原地垂直落回弹起那一格；有寻猎时才水平对齐到锁定目标头顶再砸
		//   （见 windPlungeVelocity）。这一下不转回程（回程会直接飞回手里，弹射就没意义了）。
		//   下砸途中再砸中生物时还会再进来一次：只要那一刀攒够落差就继续弹（连发）。
		if (hit && this.tryWindBurst(serverLevel, target, hitPos)) {
			return;
		}
		// ★ 风爆之后的下砸阶段：只要还在砸到生物就一路砸下去，**不**回手。
		//   玩家要求「直到没砸到生物才会回手」—— 所以这里既不因为这一刀没造成伤害
		//   （无敌帧 / 免疫）而收手，也不理 flightTicks 有没有到点：
		//   每碰到一只就把「多久没碰到东西」的计时清零，真正结束只有两种：
		//   ①砸到地面（下面 diving 分支 beginReturn）；②连续 48 刻一只都没碰到。
		if (this.windPlunge) {
			this.flightTicks = 0;
			return;
		}
		// ★ 寻猎：第一次击中之后才启动的「自动索敌」。
		//   这一刀已经砸实（firstHitDone 已置真），如果寻猎半径里还有下一只没打过的生物，
		//   就<b>不回手</b>，直接把它当新目标继续「接近 → 升到头顶 → 砸」；
		//   半径里没东西才老老实实收回手里。
		//   没有寻猎 / 还没打中过时 huntingEngaged() 恒为 false，走的仍是下面原来的「命中即回手」。
		//   ★ 只对走重盘寻路的飞盘生效：普通飞盘的寻猎是「飞行途中自动找目标」（见
		//   huntFlightVelocity），命中后必须照旧立刻回手，不能进了这条分支却因为没有重盘
		//   轨迹而直飞到超时才回来。
		if (this.heavyPathing && this.huntingEngaged()) {
			LivingEntity next = this.findSmashTarget();
			if (next != null && next != target) {
				this.smashTarget = next;
				this.diving = false;
				this.climbTicks = 0;
				this.apexY = this.getY();
				this.flightTicks = 0;
				return;
			}
		}
		// ★ 玩家要求：<b>普通飞盘可以在生物之间弹射</b>，弹够了才回手。
		//   以前这里不管三七二十一直接 beginReturn()，所以「在怪堆里弹来弹去」根本不存在。
		//   现在先试着弹向 / 弹开下一只；只有这一趟弹射次数用完、或周围没怪可弹时才回手。
		if (hit && this.tryEntityRicochet(target, hitPos)) {
			return;
		}
		// ★ 玩家要求：<b>任何飞盘砸中生物就立刻返回手中</b>（不再继续往前飞）——
		//   这一条只作为「弹射结束后的收尾」，保留命中表，避免回程从刚打完的目标身上再刮一次伤害。
		//   ★ 这一条回手路径额外提速：命中瞬间手里的战利品要「啪」一下弹回来，
		//     超时 / 撞地那几条回手不加，别把没事的回程也弄得像发射一样。
		//     回程路上还可能再砸到别的怪、二次进到这里，所以只在**第一次**转回手时加。
		if (!this.returning) {
			this.returnSpeed += RETURN_AFTER_HIT_BONUS;
		}
		this.beginReturn(false);
	}

	/**
	 * <b>在生物之间弹射</b>（玩家要求）。
	 *
	 * <p>砸中一只生物后不再立刻回手，而是：
	 * <ol>
	 *   <li>半径 {@link #ENTITY_RICOCHET_RADIUS} 格内找<b>下一只没打过的</b>可攻击生物，
	 *       把航向掰向它 —— 看起来就像飞盘在怪堆里一只只弹过去；</li>
	 *   <li>周围没有下一只时，按「撞在它身上」反射当前速度，再带一点上抬，
	 *       飞出一小段弧线后才进回程 —— 至少能看见一次「弹开」；</li>
	 *   <li>每弹一次都延长去程与回程时长（{@link #extendAfterBounce()}），
	 *       并计入 {@link #ricochets}（驱动击退强度、并在次数用尽后强制回手）。</li>
	 * </ol>
	 *
	 * <p>只对普通轨迹生效：重盘有自己「爬升 → 俯冲 / 寻猎连砸」的寻路，
	 * 风爆有「被顶上去 → 下砸」的阶段，都不在这里改航向，免得两套轨迹打架。
	 *
	 * @return {@code true} = 已经改写航向继续飞，调用方<b>不要</b>转入回程
	 */
	/**
	 * <b>射手怪的原版箭矢药水效果</b>（玩家要求）：流浪者投出的飞盘带缓慢、沼骸带中毒、
	 * 焦骸带虚弱，与原版它们射出的药箭一致（缓慢 600 刻 / 中毒 100 刻 / 虚弱 600 刻）。
	 *
	 * <p>具体口径见 {@link MobDiscArrowEffects}。只认<b>主人本人</b>是这些变种，
	 * 玩家扔的飞盘、狼叼的飞盘都不受影响。
	 */
	private void applyMobArrowEffect(ServerLevel level, LivingEntity target, boolean weaknessResidue) {
		MobDiscArrowEffects.apply(level, this.getOwner(), this.getDiscStack(), target, weaknessResidue);
	}

	/**
	 * 这一枚飞盘这一趟的弹射上限（材质决定，见 {@link #ricochetLimitFor(ItemStack)}）。
	 *
	 * <p>撞方块与生物弹射共用同一个 {@link #ricochets} 计数，所以这里给出的就是
	 * 「这一趟总共还能弹几次」，用尽后 {@link #bounce} / {@link #tryEntityRicochet}
	 * 都会直接放弃改航向、转入回程。
	 */
	private int maxRicochets() {
		if (this.ricochetLimit <= 0) {
			int base = ricochetLimitFor(this.getDiscStack());
			// ★ 弹力：n≥1 时 ×(2n)（玩家指定公式 2n；最高 IV ⇒ 最多 ×8）。
			//   n=0 时保底 ×1，避免无附魔飞盘的弹射次数被清零。
			int level = Math.max(0, this.elasticityLevel);
			this.ricochetLimit = base * Math.max(1, 2 * level);
		}
		return this.ricochetLimit;
	}

	/**
	 * <b>各材质的弹射次数上限</b>（玩家指定）：
	 * <ul>
	 *   <li>金 <b>8</b> ⇒ 又轻又弹，能在怪堆里连弹一串；</li>
	 *   <li>下界合金 / 重盘 <b>5</b>；</li>
	 *   <li>钻石 / 幽匿 / 末影 <b>4</b>；</li>
	 *   <li>铁 <b>3</b>；</li>
	 *   <li>铜 <b>2</b>（最沉，弹两下就回手）；</li>
	 *   <li>其它（{@code /summon} 出来的、没设物品的飞盘）按 {@value #DEFAULT_RICOCHETS}。</li>
	 * </ul>
	 */
	public static int ricochetLimitFor(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return DEFAULT_RICOCHETS;
		}
		Item item = stack.getItem();
		if (item == FullFunnyModItems.GOLDEN_THROWING_DISC.get()) {
			return 8;
		}
		if (item == FullFunnyModItems.COPPER_THROWING_DISC.get()) {
			return 2;
		}
		if (item == FullFunnyModItems.IRON_THROWING_DISC.get()) {
			return 3;
		}
		if (item == FullFunnyModItems.NETHERITE_THROWING_DISC.get()
				|| item == FullFunnyModItems.MACE_THROWING_DISC.get()) {
			return 5;
		}
		if (item == FullFunnyModItems.DIAMOND_THROWING_DISC.get()
				|| item == FullFunnyModItems.SCULK_THROWING_DISC.get()
				|| item == FullFunnyModItems.ENDER_THROWING_DISC.get()) {
			return 4;
		}
		return DEFAULT_RICOCHETS;
	}

	private boolean tryEntityRicochet(LivingEntity justHit, Vec3 hitPos) {
		if (this.returning || this.heavyPathing || this.windRising || this.windPlunge) {
			return false;
		}
		// 这一趟的弹射额度（材质决定，撞方块与生物弹射共用）用尽后不再改航向。
		if (this.ricochets >= this.maxRicochets()) {
			return false;
		}

		LivingEntity next = this.findRicochetTarget(justHit);
		Vec3 direction;
		if (next != null) {
			// 有下一只：直接「弹」向它的身体中心。
			direction = next.getBoundingBox().getCenter().subtract(this.position());
			if (direction.lengthSqr() < 1.0E-6D) {
				return false;
			}
			direction = direction.normalize();
		} else {
			// 周围没怪可弹：像撞在生物身上一样反射出去（法线 = 生物中心 → 飞盘）。
			Vec3 normal = this.position().subtract(justHit.position());
			if (normal.lengthSqr() < 1.0E-6D) {
				normal = this.getDeltaMovement().scale(-1.0D);
			}
			if (normal.lengthSqr() < 1.0E-6D) {
				return false;
			}
			normal = normal.normalize();
			Vec3 incoming = this.getDeltaMovement();
			direction = incoming.subtract(normal.scale(2.0D * incoming.dot(normal)));
			if (direction.lengthSqr() < 1.0E-6D) {
				direction = normal;
			}
			direction = direction.normalize();
		}

		// ★ 玩家要求：弹到另一只生物时，先清掉「这一趟已打过」的所有生物标签，
		//   否则刚打过的生物一直被索敌排除，弹射次数还没用完就找不到目标、白白回收。
		//   清表后这一程命中生物会自然重新打标签（见 hitEntitiesAlong）。
		this.hitEntityIds.clear();
		// 稍微上抬：弹射弧线更好看，也不会贴着地面 / 生物身体继续刮。
		direction = direction.add(0.0D, ENTITY_RICOCHET_LIFT, 0.0D).normalize();
		this.applyRicochetSpeed();
		this.setDeltaMovement(direction.scale(this.speed));
		this.ricochets++;
		this.entityRicochets++;
		// ★ 给「追下一只」留出宽限：这段路上前方通常没有方块，
		//   不压住「前方空旷就回程」的判定的话，飞盘弹一下就被收回去，
		//   玩家看到的仍是「不能在生物之间弹射」。
		this.ricochetGraceTicks = RICOCHET_GRACE_TICKS;
		this.extendAfterBounce();

		this.level().playSound(null, hitPos.x, hitPos.y, hitPos.z,
				FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.55F, 1.45F);
		if (this.level() instanceof ServerLevel serverLevel) {
			Vec3 spark = hitPos.add(direction.scale(0.35D));
			serverLevel.sendParticles(ParticleTypes.CRIT, spark.x, spark.y, spark.z,
					5, 0.15D, 0.15D, 0.15D, 0.12D);
		}
		return true;
	}

	/**
	 * 生物弹射的「下一只」：半径内最近的、这一趟还没打过的可攻击生物。
	 *
	 * <p><b>寻猎</b>（玩家要求）：普通飞盘击中生物后「找下一只弹过去」的搜索半径
	 * = 基础 {@value #ENTITY_RICOCHET_RADIUS} 格 + <b>每级寻猎 +{@value #HUNTING_RANGE_PER_LEVEL} 格</b>，
	 * 见 {@link #entityRicochetRadius()}。
	 *
	 * <p>复用重盘的目标有效性判定（{@link #isValidSmashTarget}）：
	 * 活着 / 不是自己人 / 没被免疫 / 这一趟没打过。
	 * 额外要求视线不被方块挡住（{@link #hasClearShot}），否则会朝墙弹。
	 */
	private @Nullable LivingEntity findRicochetTarget(LivingEntity justHit) {
		double radius = this.entityRicochetRadius();
		AABB area = this.getBoundingBox().inflate(radius);
		double maxSqr = radius * radius;
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living) || living == justHit) {
				continue;
			}
			if (!this.isValidSmashTarget(living)) {
				continue;
			}
			double distance = this.distanceToSqr(living);
			if (distance > maxSqr) {
				continue;
			}
			if (!this.hasClearShot(living)) {
				continue;
			}
			if (distance < bestDistance) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/**
	 * 生物弹射的搜索半径（格）：基础 {@value #ENTITY_RICOCHET_RADIUS} 格，
	 * <b>寻猎每级 +{@value #HUNTING_RANGE_PER_LEVEL} 格</b>（玩家要求）。
	 */
	private double entityRicochetRadius() {
		return ENTITY_RICOCHET_RADIUS + HUNTING_RANGE_PER_LEVEL * this.huntingLevel;
	}

	/**
	 * 一次弹射后的时长延长（玩家要求）。
	 *
	 * <p>去程 + {@link #RICOCHET_EXTRA_TICKS} 刻、回程 + {@link #BOUNCE_RETURN_EXTENSION} 刻。
	 * 去程不设硬上限（弹射次数本身有闸，最多 6 + 5 次），回程封顶
	 * {@link #MAX_RETURN_PHASE_TICKS} 刻，避免回程被拖得太久。
	 */
	private void extendAfterBounce() {
		// 去程：每次弹射延长一点，普通轨迹封顶 MAX_FLIGHT_TICKS；
		// 重盘有自己的长航程预算（可到 MAX_LIFE / 2），但同样必须有上限 ——
		// 旧写法对重盘是无条件 `+=`，在墙角弹 59 次就把留空时间累加到 319 刻，
		// 「飞行超时转回程」这条闸彻底失效（存档里实测 MaxFlightTicks=319）。
		if (this.heavyPathing) {
			this.maxFlightTicks = Math.min(this.maxFlightTicks + RICOCHET_EXTRA_TICKS, MAX_HEAVY_FLIGHT_TICKS);
		} else {
			this.maxFlightTicks = Math.min(this.maxFlightTicks + RICOCHET_EXTRA_TICKS, MAX_FLIGHT_TICKS);
		}
		this.flightTicks = Math.min(this.flightTicks, Math.max(0, this.maxFlightTicks - 1));
		this.returnPhaseTicks = Math.min(this.returnPhaseTicks + BOUNCE_RETURN_EXTENSION,
				MAX_RETURN_PHASE_TICKS);
	}

	/**
	 * 对单个目标结算一次命中：扣 1 点耐久 → 造成伤害 → 击退 → 音效与粒子。
	 *
	 * @return {@code false} 表示飞盘这一下碎了（或目标没吃到伤害），调用方应停止后续结算
	 */
	private boolean applyHit(LivingEntity target, Vec3 hitPos) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return false;
		}
		// ★ 弹射物口径（玩家要求）：飞盘和箭矢一样属于弹射物，碰到「不吃弹射物」的目标时
		//   一律按原版处理，不再走我们自己的伤害管线：
		//   · <b>末影人</b>：原版 {@code EnderMan#hurtServer} 对带 IS_PROJECTILE 的伤害源
		//     不做伤害结算，而是随机传送走（近战 / 玩家攻击照常能伤它，那不走这条链）；
		//   · <b>对弹射物免疫的生物</b>（二阶段凋零等）：完全无视。
		//   两者都<b>不扣耐久、不计命中、不给药水 / 音波 / 仇恨 / 重击反馈</b> ——
		//   以前这里只拦了二阶段凋零，末影人虽然也不掉血（原版传送），但 hurtServer 返回
		//   true 被当成「打实了」，后面的药水残留 / 幽匿音波照样能把它打死。
		// ★ 末影飞盘跳过这条弹射物分流（玩家要求：它能伤末影人 / 弹射物免疫生物）。
		if (!full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())
				&& DiscProjectileRules.blocksDiscDamage(serverLevel, target)) {
			DiscProjectileRules.hurtAsProjectile(serverLevel,
					this.discDamageSource(this.getOwner()), target, this.getDamage());
			return false;
		}
		// 砸到生物扣 1 点耐久，但同一次出手最多扣 MAX_WEAR_PER_THROW 点（方案 C）；
		// 额度用完就不再多扣，飞盘照常继续结算伤害。
		if (this.wearThisThrow < MAX_WEAR_PER_THROW) {
			this.wearThisThrow++;
			if (!this.wearOut()) {
				return false;   // 这一下把飞盘打碎了
			}
		}
		Entity owner = this.getOwner();
		DamageSource source = this.discDamageSource(owner);
		float damage = this.getDamage();
		if (this.smashActive) {
			// ★ 重击：基础飞盘伤害 + 按「飞盘自己的摔落距离」复刻的重锤加成（含借用附魔）
			//   + 补平的 1 点（同样落差下飞盘实战伤害比重锤低 1，见 SMASH_DAMAGE_FLAT_BONUS）
			damage += HeavyDiscOrbitEffects.smashDamageBonus(serverLevel, target, source, this.smashWeapon,
					this.smashFall) + SMASH_DAMAGE_FLAT_BONUS;
		}
		// ★ 无视无敌帧只对「玩家阵营」的飞盘生效（玩家本人 / 玩家的狼狗等驯服生物）。
		//   怪物扔的飞盘照常遵守原版受击无敌 —— 玩家被怪的飞盘连击时该有的 1 秒保护要有。
		//   同一趟飞行每只生物只结算一次（{@link #hitEntityIds}），反弹/回程才清表，
		//   所以玩家飞盘清无敌也不会变成「每刻连续伤害」。
		boolean ignoreInvulnerability = full_funny.util.PlayerSideOwnership.isPlayerSide(owner);
		if (ignoreInvulnerability) {
			target.invulnerableTime = 0;
		}
		// ★ 火焰附加必须在<b>伤害之前</b>点燃：原版火焰附加的「燃烧开始」早于死亡掉落结算，
		//   秒杀动物时应掉熟肉。先 hurt 再点只会掉生肉（燃烧开始得晚了一步）。
		//   若这一下被盾挡 / 免疫没真正打进去，下面把火焰恢复原样，不留下误点的火。
		int fireTicksBeforeHit = target.getRemainingFireTicks();
		full_funny.util.DiscEnchantments.igniteWithFireAspect(serverLevel, target, this.getDiscStack());
		if (!target.hurtServer(serverLevel, source, damage)) {
			target.setRemainingFireTicks(fireTicksBeforeHit);
			// 没造成实际伤害（已死 / 免疫）：不播放命中反馈
			return false;
		}
		// 玩家阵营飞盘：命中后照常置入 1 秒受击无敌，避免同一瞬间被别的来源重复结算。
		// 怪物飞盘：不干预原版受击无敌（上面没清，这里也不强行加）。
		if (ignoreInvulnerability) {
			target.invulnerableTime = Math.max(target.invulnerableTime, HIT_INVULNERABLE_TICKS);
		}
		// ★ 重盘重击 → 原版「天赐良机」：重盘不是 {@code minecraft:mace}，原版触发器
		//   （要求主手 mace + mace_smash 伤害类型）永远不会认，这里按同一条语义补记：
		//   一次重击造成 ≥100 点伤害才算。伤害用减伤前的原始值，与原版 dealt 同口径。
		if (this.smashActive) {
			DiscSmashAdvancements.tryAwardOverOverkill(serverLevel, owner, damage);
		}

		// ★ 「寻猎」的启动开关：这是这一趟第一次真正打中生物 ⇒ 之后才允许自动索敌
		//   （见 huntingEngaged()；飞行途中永远不索敌）。
		this.firstHitDone = true;

		// ★ 仇恨（玩家要求）：只有「借到幽匿攻击特性」的那一下才不吸引仇恨。
		//   其它飞盘（本体普通飞盘 / 只借到重盘的飞盘 / 怪物扔的飞盘）命中后都要把仇恨
		//   拉回投掷者身上：先清掉可能残留的幽匿 3 秒索敌锁，再显式记下「谁打了我」并
		//   让目标立刻锁定投掷者。原版 hurtServer 只在 source.getEntity() 是生物时记
		//   lastHurtByMob，而实际战斗里这一条常常不生效（怪挨了飞盘却原地不动）。
		if (!this.sculkPower && owner != null) {
			if (full_funny.util.PlayerSideOwnership.isPlayerSide(owner)) {
				// 玩家阵营（玩家本人 / 玩家的狼狗等）：把仇恨拉回投掷者。
				SculkDiscEffects.unlockTarget(target);
				if (owner instanceof LivingEntity attacker && target instanceof Mob mob
						&& !mob.isAlliedTo(attacker)) {
					mob.setLastHurtByMob(attacker);
					if (mob.getTarget() == null) {
						mob.setTarget(attacker);
					}
				}
			} else if (target instanceof Mob mob) {
				// ★ 玩家要求：生物的飞盘「会造成误伤，但不会吸引仇恨」。
				//   原版 hurtServer 会把 source.getEntity()（= 飞盘主人）记进 lastHurtByMob，
				//   HurtByTargetGoal 下一 tick 就反咬主人 —— 误伤到自己人后整群怪回头打射手，
				//   显然不对。这里只抹掉这条记录，目标保持原样（该打谁还打谁）。
				mob.setLastHurtByMob(null);
			}
		}

		// ★ 幽匿：黑暗 + 失明 + 取消/禁止索敌 + 静音 + 攻击累计（满条召唤监守者）。
		//   放在伤害结算成功之后 —— 被盾挡下 / 无敌帧没吃伤害的那一下不该攒次数。
		if (this.sculkPower) {
			// ★ 记账要在施加效果<b>之前</b>做：这样才能分辨「还在连续期间」和「效果已过期后重新命中」。
			long now = serverLevel.getGameTime();
			this.noteSculkEffect(now, target, MobEffects.DARKNESS);
			this.noteSculkEffect(now, target, MobEffects.BLINDNESS);
			this.noteSculkEffect(now, target, FullFunnyModMobEffects.ENCLOSURE);
			SculkDiscEffects.onSculkHit(serverLevel, this, target, hitPos);
		}

		// 击退方向 = 飞行方向（水平分量）；越弹越猛，重击再额外加一档，但封顶。
		// ★ 26.1.2 的 {@code LivingEntity#knockback} 会把速度「减去」传入的水平比值，
		//   所以这里必须传飞行方向的反向；传正向会把目标推到飞盘来的方向（玩家反馈的反向 bug）。
		//   参照原版 {@code Projectile#calculateHorizontalHurtKnockbackDirection} 的调用方：
		//   {@code xd = -direction.x()}。
		Vec3 movement = this.getDeltaMovement();
		double horizontal = Math.hypot(movement.x, movement.z);
		if (horizontal > 1.0E-4D) {
			// ★ 冲击（Punch）/ 击退（Knockback）：两者<b>不再互斥</b>，可以同时存在，
			//   每级都按原版 +1 击退强度（两个附魔的加成相加），直接加在基础击退之上，
			//   不被基础 1.6 的封顶吃掉（否则附了也看不出来）。
			int knockbackBonus = DiscEnchantments.flyingKnockbackBonus(
					serverLevel.registryAccess(), this.getDiscStack());
			double power = Math.min(0.45D + 0.12D * this.ricochets + (this.smashActive ? 0.6D : 0.0D), 1.6D)
					+ knockbackBonus;
			// ★ 玩家要求：生物扔出的末影飞盘击退力度为原来的 0.15 倍
			//   （连发很密集，不削弱会把玩家一直顶飞）。只削「敌方生物」扔的末影盘，
			//   玩家本人 / 玩家的狼等玩家阵营、以及其它材质的盘都不受影响。
			if (full_funny.util.EnderDiscTraits.isEnderDisc(this.getDiscStack())
					&& owner instanceof Mob && !full_funny.util.PlayerSideOwnership.isPlayerSide(owner)) {
				power *= 0.15D;
			}
			target.knockback(power, -movement.x / horizontal, -movement.z / horizontal);
		}

		// 重击的视听反馈（重锤音效 + DUST_PILLAR 冲击波 + 落地碎块）由调用方在主目标处
		// 统一播一次（见 playSmashFeedback）；这里只给普通飞盘补命中音 + 火花。
		if (!this.smashActive) {
			serverLevel.playSound(null, hitPos.x, hitPos.y, hitPos.z,
					FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.7F, 1.15F);
			serverLevel.sendParticles(ParticleTypes.CRIT, hitPos.x, hitPos.y, hitPos.z,
					6, 0.2D, 0.2D, 0.2D, 0.15D);
		}
		return true;
	}

	/**
	 * 重击的视听反馈 —— 与 {@code MaceItem#hurtEnemy} / {@code MaceItem#knockback} 完全一致。
	 *
	 * <p>原版重锤砸中生物时做三件事，这里逐一照搬：
	 * <ol>
	 *   <li><b>音效</b>：目标站在地上 → {@code MACE_SMASH_GROUND}（落差 &gt; 5 用 HEAVY），
	 *       目标悬空 → {@code MACE_SMASH_AIR}；</li>
	 *   <li><b>冲击波</b>：{@code levelEvent(2013, 目标脚下方块, 750)} —— 客户端由
	 *       {@code ParticleUtils#spawnSmashAttackParticles} 生成整整一圈
	 *       {@code DUST_PILLAR} 尘土（中心 750/3 颗 + 半径 3.5 的环 750/1.5 颗），
	 *       这就是原版重锤那团标志性的「环形尘暴」；</li>
	 *   <li><b>落地碎块</b>：{@code ServerPlayer#checkFallDamage} 的
	 *       {@code spawnExtraParticlesOnFall}，只在目标贴地时补。</li>
	 * </ol>
	 *
	 * <p>原版这三样一次砸击只演一遍，所以调用点放在 {@code damageEntity} 的主目标处，
	 * 而不是 {@code applyHit} 里 —— 否则群伤波及 5 个目标就会叠 5 套。
	 */
	private void playSmashFeedback(ServerLevel level, LivingEntity target, Vec3 hitPos) {
		level.playSound(null, hitPos.x, hitPos.y, hitPos.z,
				target.onGround()
						? (this.smashFall > 5.0F
								? SoundEvents.MACE_SMASH_GROUND_HEAVY
								: SoundEvents.MACE_SMASH_GROUND)
						: SoundEvents.MACE_SMASH_AIR,
				SoundSource.PLAYERS, 1.0F, 1.0F);
		// 原版 MaceItem#knockback 里的那一行：让客户端生成 DUST_PILLAR 冲击波。
		level.levelEvent(2013, target.getOnPos(), 750);
		if (target.onGround()) {
			this.spawnSmashParticles(level, hitPos);
		}
	}

	/**
	 * 重锤重击的「落地碎块」粒子 —— 1:1 复刻原版 {@code spawnExtraParticlesOnFall}（在
	 * {@code ServerPlayer#checkFallDamage} 里）：
	 * <pre>
	 * Vec3 at = blockPos.getCenter().add(0, 0.5, 0);            // 方块顶面正中心
	 * int count = (int) clamp(50 × fallDistance, 0, 200);
	 * new BlockParticleOption(ParticleTypes.BLOCK, 脚下方块)
	 * sendParticles(at, count, 0.3, 0.3, 0.3, 0.15)
	 * </pre>
	 * 位置落在<b>方块顶面中心</b>（撒在生物身体里看不出崩裂感）；
	 * 数量按飞盘这一下自己的落差 {@link #smashFall} 换算，和原版同一个公式、同一组上下限。
	 */
	private void spawnSmashParticles(ServerLevel level, Vec3 hitPos) {
		BlockPos ground = smashParticleBlock(level, hitPos);
		if (ground == null) {
			// 脚下 8 格内全是空气：没有方块可崩，不硬造白闪 / 烟充数。
			return;
		}
		float fall = Math.max(this.smashFall, SMASH_FALL_THRESHOLD);
		int count = (int) Mth.clamp(50.0D * fall, 0.0D, 200.0D);
		BlockState state = level.getBlockState(ground);
		BlockParticleOption shards = new BlockParticleOption(ParticleTypes.BLOCK, state);
		Vec3 at = ground.getCenter().add(0.0D, 0.5D, 0.0D);
		level.sendParticles(shards, at.x, at.y, at.z, count, 0.3D, 0.3D, 0.3D, 0.15D);
	}

	/**
	 * 命中点下方最近的「会挡人的方块」——原版落地粒子取的就是脚下方块。
	 * 往下一共找 8 格（生物站得高、悬空砸下来都够用）；全是空气返回 {@code null}。
	 */
	private static BlockPos smashParticleBlock(ServerLevel level, Vec3 pos) {
		BlockPos base = BlockPos.containing(pos.x, pos.y - 0.05D, pos.z);
		for (int dy = 0; dy <= 8; dy++) {
			BlockPos at = base.below(dy);
			BlockState state = level.getBlockState(at);
			if (!state.isAir() && state.blocksMotion()) {
				return at;
			}
		}
		return null;
	}

	/**
	 * 破甲（Breach）同原版：原版是在 {@code CombatRules#getDamageAfterAbsorb} 里拿
	 * {@code DamageSource#getWeaponItem()}（即直接伤害实体的 {@code getWeaponItem()}）
	 * 去算「护甲有效率」，破甲附魔的效果就是给它 -15% / 级。
	 *
	 * <p>飞盘的伤害源是 {@code damageSources().thrown(飞盘, 投掷者)}，直接实体是这枚飞盘，
	 * 而 {@code Projectile} 默认返回空栈 —— 所以这里把「这一下用的武器」交出去：
	 * 重击时是{@code 自身 / 借来的合并附魔栈}，普通命中就是飞盘本体。
	 * 这样破甲、以及其它按武器栈生效的附魔，都会按原版规则自动结算。
	 */
	@Override
	public ItemStack getWeaponItem() {
		if (this.smashActive && !this.smashWeapon.isEmpty()) {
			return this.smashWeapon;
		}
		return this.getDiscStack();
	}

	/**
	 * 群伤：砸中主目标时，把<b>紧贴着命中点</b>的其它生物一起结算一次。
	 *
	 * <p>半径 {@link #GROUP_HIT_RADIUS}（1.5 格）、最多 {@link #MAX_GROUP_TARGETS} 个目标，
	 * 每个目标只结算一次（{@link #hitEntityIds}），不会和主命中重复。
	 *
	 * <p>★ 还要查一次遮挡：以前只看距离，隔着一堵墙 / 一层地板的怪也会跟着掉血 ——
	 * 玩家眼里就是「飞盘砸一下，旁边一圈全都莫名其妙挨了」。现在从命中点往目标中心
	 * 做一条 {@code COLLIDER} 射线，被方块挡住的直接跳过。
	 */
	private void damageNeighboursInLine(LivingEntity primary, Vec3 hitPos) {
		AABB area = new AABB(hitPos, hitPos).inflate(GROUP_HIT_RADIUS);
		int count = 0;
		for (Entity candidate : this.level().getEntities(this, area, this::canHitEntity)) {
			if (!(candidate instanceof LivingEntity living) || living == primary) {
				continue;
			}
			// 还没爬到它头顶的锁定目标同样不吃群伤（否则会被记进命中表，等会儿砸不到它）
			if (this.shouldPassThrough(candidate)) {
				continue;
			}
			// 命中点到目标中心被方块挡住 ⇒ 不是「砸到它旁边」，是隔着墙
			if (this.level().clip(new ClipContext(hitPos, living.getBoundingBox().getCenter(),
					ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this)).getType() != HitResult.Type.MISS) {
				continue;
			}
			if (!this.hitEntityIds.add(candidate.getId())) {
				continue;
			}
			// 盾面挡住的照样只挡他自己，不额外弹开（这里直接跳过）
			if (blocksWithShield(living, this.position())) {
				continue;
			}
			this.applyHit(living, living.position());
			if (++count >= MAX_GROUP_TARGETS) {
				break;
			}
		}
	}

	/**
	 * 命中伤害：材质基础伤害 × 动量增伤倍率 {@code 1 + 0.2n}（5 级 ×2）。
	 *
	 * <p>原「每级 +1（5 级 ×6）」过强，2026-12-13 改为与速度、物理冲量比一致的
	 * 0.2n，见 {@link DiscEnchantments#MOMENTUM_DAMAGE_PER_LEVEL} 与
	 * {@link DiscEnchantments#momentumDamageMultiplier}。
	 */
	private float getDamage() {
		ItemStack stack = this.getDiscStack();
		float base = stack.getItem() instanceof ThrowingDiscItem disc ? disc.getAttackDamage() : 5.0F;
		return (float) (base * DiscEnchantments.momentumDamageMultiplier(this.kineticLevel));
	}

	/**
	 * 判定这一下砸击是不是「重击」，并准备好伤害计算用的武器栈。
	 *
	 * <p><b>借用攻击已移除</b>：只有<b>重盘本体</b>砸下来才算重击 —— 必须已经进入俯冲、
	 * 并且飞盘自己攒出的落差 &gt; {@link #SMASH_FALL_THRESHOLD}，直接用自身附魔。
	 * 其它飞盘各走自己的普通轨迹 {@link #getDamage()}，不再借重盘的重击 / 附魔；
	 * 因此这里也不再有借用冷却。
	 *
	 * <p>平飞蹭到（落差接近 0）不算重击。临时武器栈只用于这一次的附魔增伤计算，
	 * <b>不写回飞盘本体</b>。
	 */
	private void prepareSmash(LivingEntity target, Vec3 hitPos) {
		this.smashActive = false;
		this.smashWeapon = ItemStack.EMPTY;
		this.smashFall = 0.0F;
		this.smashRawFall = 0.0F;
		if (!this.heavySelf) {
			return;
		}
		// 「飞盘的摔落距离」= 本次飞行最高点 − 命中目标<b>脚底</b>，与玩家 fallDistance 同口径。
		//
		// ★ 原版重锤的 fallDistance 是「玩家落到脚下地面」的距离；飞盘若用命中点 hitPos.y，
		//   从上往下砸时命中点落在生物身体上（铁傀儡高约 2.9 格，命中点几乎就在头顶），
		//   而飞盘只悬停在头顶上方 2.4 格 ⇒ 落差被算成约 2.4 格而非 5 格，三段式 + 密度附魔
		//   的加成一起缩水（玩家实测：同高度、都附致密 IV，重锤 3 下铁傀儡、重盘要 5 下）。
		//   改用目标脚底 y 后落差补回整整一个身高，与重锤持平。
		//   hitPos 仍用于视听反馈 / 粒子定位，这里只换「落差终点」。
		double landingY = target != null ? target.getY() : hitPos.y;
		// ★ 水中不触发重击：和玩家入水 fallDistance 清零同口径。命中这一下若飞盘泡在水里，
		//   把摔落高度基准压到目标脚底 —— 落差归零，水下砸怪只有普通伤害，不会触发
		//   MACE_SMASH 音效 / 三段式加成 / 风爆。出水后的砸击不受影响（基准照常累积）。
		if (this.isInWater()) {
			this.apexY = Math.min(this.apexY, landingY);
		}
		float fall = (float) Math.max(0.0D, this.apexY - landingY);
		// 原始落差另存一份：风爆要用它判断「这一下值不值得再弹一次」（见 tryWindBurst）
		this.smashRawFall = fall;
		if (!this.diving || fall <= SMASH_FALL_THRESHOLD) {
			return;
		}
		this.smashWeapon = this.getDiscStack();
		this.smashFall = fall;
		this.smashActive = true;
	}

	/**
	 * 逐字复刻 {@code MaceItem#getAttackDamageBonus} 的三段式加成，
	 * 但把原版读的 {@code attacker.fallDistance} 换成<b>飞盘自己的摔落距离</b> {@code fall}：
	 * <pre>
	 *   fall <= 3 : 4 * fall
	 *   fall <= 8 : 12 + 2 * (fall - 3)
	 *   fall >  8 : 22 + fall - 8
	 * </pre>
	 * 再叠上密度等附魔：原版是
	 * {@code modifyFallBasedDamage(level, weapon, victim, source, 0) * fallDistance}。
	 */
	/** 硬表面反弹：按命中面反射，并让飞盘更快、留空更久。 */
	private void bounce(BlockHitResult hit, Vec3 velocity, Vec3 from) {
		Direction face = hit.getDirection();
		// ★ 弹射额度已用尽：不再反射、也不再计数。
		//   旧写法只在末尾 `else if` 里判一次上限并 beginReturn，但飞盘此刻还贴在
		//   犄角旮旯的同一格方块上，下一 tick 又撞同一格 → bounce 再 ++，Ricochets
		//   会被顶穿上限（玩家报的「角落弹射次数超过上限」）。
		//   这里直接贴到面外侧、转回程，让回程导航把盘带出来。
		if (!this.returning && this.ricochets >= this.maxRicochets()) {
			this.setPos(this.placeOutside(hit.getLocation(), face, from));
			this.beginReturn(false);
			return;
		}
		// ★ 玩家报的 BUG：卡在拐角来回弹白耗弹射次数。连续几次弹墙都落在同一小片区域
		//   ⇒ 判定原地打转，贴到面外侧转回程，不再反射、不再 ricochets++。
		if (!this.returning && this.noteWallBounce(hit.getLocation())) {
			this.setPos(this.placeOutside(hit.getLocation(), face, from));
			this.beginReturn(false);
			return;
		}
		Vec3 normal = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
		Vec3 reflected = velocity.subtract(normal.scale(2.0D * velocity.dot(normal)));
		if (reflected.lengthSqr() < 1.0E-6D) {
			reflected = normal;
		}

		this.applyRicochetSpeed();
		this.setDeltaMovement(reflected.normalize().scale(this.speed));

		// ★ 撞墙后寻猎接管（功能 1+3）：去程、有寻猎、锁定目标还活着且这一趟没打过它，
		//   就开启跟踪窗口，并优先把方向修正向锁定目标（带 2 刻预判），而不是弹向
		//   28° 锥里那只恰好在反射线上的路人怪 —— 玩家瞄的那只才是要打的。
		//   只在去程生效：回程撞墙是绕障导航，不能被生物/锁定目标勾走。
		boolean huntAssisted = false;
		if (!this.returning && this.huntingLevel > 0 && !this.firstHitDone) {
			LivingEntity locked = this.lockedTarget;
			if (locked != null && locked.isAlive() && !locked.isRemoved()
					&& this.isValidSmashTarget(locked)
					&& !this.hitEntityIds.contains(locked.getId())) {
				this.huntBounceBoostTicks = HUNT_BOUNCE_BOOST_TICKS;
				// 视线通畅才硬拐；被墙挡住就保持镜面反射方向，窗口内继续用放大的半径找机会。
				if (this.hasClearShot(locked)) {
					Vec3 aim = locked.getBoundingBox().getCenter()
							.add(locked.getDeltaMovement().scale(HUNT_LEAD_TICKS))
							.subtract(this.position());
					if (aim.lengthSqr() > 1.0E-6D) {
						this.setDeltaMovement(aim.normalize().scale(this.speed));
						huntAssisted = true;
					}
				}
			}
		}

		// 从命中面外侧一点点继续飞，避免下一帧又撞到同一格。
		//
		// ★ 原来固定沿法线挪 0.06 格 —— 撞在方块棱角 / 窄缝里时这个点仍在方块内部，
		//   下一 tick 的射线从方块内部出发会立刻命中同一格，飞盘就「原地震动、不动地方」
		//   （玩家报的「寻路卡住不动」）。改走 placeOutside：逐级外试到真正不碰撞的位置，
		//   全试不出来就退回本 tick 的起点（起点一定在方块外）。
		this.setPos(this.placeOutside(hit.getLocation(), face, from));

		// ★ 玩家要求：反射角允许一点手感偏差 —— 生物不必和镜面反射线在一条线上，
		//   只要在 28° 锥内、视线通畅，就朝它修正方向弹过去。
		//   回程照旧直奔主人，不做这个修正（否则撞墙会被生物勾走）。
		if (!this.returning) {
			LivingEntity assist = this.findRicochetAssistTarget(this.getDeltaMovement(), this.position());
			if (assist != null) {
				Vec3 aim = assist.getBoundingBox().getCenter().subtract(this.position());
				if (aim.lengthSqr() > 1.0E-6D) {
					this.setDeltaMovement(aim.normalize().scale(this.speed));
				}
			}
		}

		// ★ 回程撞墙不计入弹射次数：回程绕障是导航手段，不是「攻击弹射」。
		//   旧写法无条件 ++，回程在角落反复撞墙时 Ricochets 会一路涨过上限。
		if (!this.returning) {
			this.ricochets++;
		}
		this.hitEntityIds.clear();
		// ★ 弹墙后也给反射出去的那一程留一点时间：智能回收是<b>纯方块</b>判定，
		//   反射方向往往没有方块、只有生物，不宽限的话下一 tick 就当场掉头回手
		//   （玩家报的「反射路径能打到生物却选择返回」）。宽限期内照常结算沿途生物，
		//   真要是什么都没撞到，宽限结束后智能回收/飞行上限照旧把盘收回。
		if (!this.returning) {
			this.ricochetGraceTicks = Math.max(this.ricochetGraceTicks, RICOCHET_GRACE_TICKS);
		}
		// ★ 玩家要求：弹墙也要计入飞行寿命，同时「弹射会适当延长返回时长」。
		//   去程 / 回程都延长（见 extendAfterBounce），寿命照常多扣
		//   {@link #RICOCHET_LIFE_COST} 刻 —— 否则在墙角反复弹可以一直飞、永远不进回程。
		this.extendAfterBounce();
		// ★ 寿命惩罚只算去程的乱弹：转入回程之后已经有独立的回程期限（见 tick 里的
		//   lifeLimit），再每弹一下 +4 会让「弹墙很久才回家」的盘在回家路上掉地上。
		if (!this.returning) {
			this.lifeTicks += RICOCHET_LIFE_COST;
		}
		if (this.returning) {
			this.homingDelay = HOMING_DELAY_TICKS;
			// ★ 回程一直撞墙 ⇒ 认输，直接收手（见 MAX_RETURN_BOUNCES 的注释）。
			//   判据换成 {@link #returnStallTicks}（离主人多久没变近了），不再用
			//   「returnTicks 超过回程时长」—— 因为每次反弹都会重置 homingDelay，
			//   而 returnTicks 只在没有 delay 的刻才自增，那条时间判据在「每刻都撞墙」
			//   的死角里永远不成立（存档实证：Returning=1 / Ricochets=59 卡死）。
			this.returnBounces++;
			if (this.returnBounces >= MAX_RETURN_BOUNCES
					&& this.returnStallTicks >= RETURN_BOUNCE_STALL_TICKS) {
				if (this.usesDeviceReturn()) {
					// ★ 装置盘：绝不能进 beginCollect（owner==null ⇒ 当场 dropDisc，
					//   飞盘在墙角凭空消失、物品掉在原地 = 玩家报的「往回飞直接消失」）。
					//   清掉计数让它继续往发射器飞；真的回不去由绝对寿命看门狗兜底
					//   （那一步会打 warn 并正常落地成物品，不会静默吞盘）。
					FullFunnyMod.LOGGER.debug(
							"[disc-watchdog] 装置盘回程撞墙 {} 次，继续尝试飞回：pos={}",
							this.returnBounces, this.position());
					this.returnBounces = 0;
					this.returnStallTicks = 0;
				} else {
					FullFunnyMod.LOGGER.warn(
							"[disc-watchdog] 回程撞墙 {} 次且 {} 刻没靠近，直接吸回手里：pos={} ricochets={}",
							this.returnBounces, this.returnStallTicks, this.position(), this.ricochets);
					this.beginCollect();
				}
			}
		} else if (this.ricochets >= this.maxRicochets()
				|| (this.flightTicks >= this.maxFlightTicks - 8 && !this.hasTargetAhead())) {
			// 修复「被弹飞后一直飞不回手」：反弹次数够多（明显被卡住）或已经接近飞行上限，
			// 立刻切回程。走统一入口，确保 diving / 风爆状态被清干净、回程能正常导航。
			// ★ 「接近飞行上限」这一条要排除「反射后有可打的生物」：否则撞墙那一刻
			//   只要已经飞了十几刻，就会无条件掉头，反射出去的那一程连一 tick 都没飞过
			//   （玩家报的「反射路径能打到生物却选择返回」）。真没东西可打时行为不变。
			this.beginReturn(false);
		}

		this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
				FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.6F, 1.4F);
		if (this.level() instanceof ServerLevel serverLevel) {
			Vec3 at = hit.getLocation();
			serverLevel.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z, 5, 0.15D, 0.15D, 0.15D, 0.1D);
		}
	}

	// ------------------------------------------------------------------
	// 落地 / 防卡死
	// ------------------------------------------------------------------

	/**
	 * 把一个「砸在方块上」的落点放到方块外侧、且<b>不与任何方块碰撞</b>的位置。
	 *
	 * <p>先按命中面法线一级一级往外试（0.05 ~ 0.8 格），第一个不碰撞的就用；
	 * 一个都不行（砸在两面墙的死角里）就退回本 tick 的起点 —— 起点一定在方块外，
	 * 否则碰撞射线不可能从那里出发，也就不会把飞盘永久卡进地形里。
	 */
	private Vec3 placeOutside(Vec3 hitPos, Direction face, Vec3 fallback) {
		double nx = face.getStepX();
		double ny = face.getStepY();
		double nz = face.getStepZ();
		for (double offset = 0.05D; offset <= 0.8D; offset += 0.05D) {
			Vec3 candidate = hitPos.add(nx * offset, ny * offset, nz * offset);
			if (this.freeAt(candidate)) {
				return candidate;
			}
		}
		return fallback;
	}

	/** 把飞盘挪到 {@code pos} 时会不会和方块 / 世界边界碰撞。 */
	private boolean freeAt(Vec3 pos) {
		AABB box = this.getBoundingBox().move(pos.subtract(this.position()));
		return this.level().noCollision(this, box);
	}

	/**
	 * 防卡死兜底：位置连续 {@link #STUCK_LIMIT_TICKS} 刻没有变化 ⇒ 强制收手。
	 *
	 * <p>玩家报过「下砸有时候会被平地卡住」：飞盘砸在方块棱角上时，落点可能落进相邻方块，
	 * 于是碰撞射线每 tick 都从同一格出发、立刻返回同一个 {@code end}，飞盘原地不动、也不回手。
	 * {@link #placeOutside} 已经在源头避免这种情况，这里再兜一层：
	 * <b>去程卡住就转回程；回程卡住就直接播「捡起」动画把它收回手里</b>，
	 * 保证任何情况下飞盘都不会留在世界里不动。
	 */
	private void trackStuck() {
		Vec3 now = this.position();
		// ① 极快判定：单 tick 几乎没动（< 0.02 格）连续 5 刻。
		if (now.distanceToSqr(this.lastStuckPos) < 4.0E-4D) {
			if (++this.stuckTicks >= STUCK_LIMIT_TICKS) {
				this.stuckTicks = 0;
				this.resolveStuck();
			}
		} else {
			this.stuckTicks = 0;
		}
		this.lastStuckPos = now;

		// ② 慢速判定：20 刻内总共挪不到 0.12 格。撞在方块棱角 / 窄缝时每 tick 都会被
		//    placeOutside 挪 0.05 格，位置「一直在变」但视觉上根本没走 —— ① 抓不到这种。
		if (now.distanceToSqr(this.stuckAnchorPos) < STUCK_SLOW_RADIUS * STUCK_SLOW_RADIUS) {
			if (++this.stuckAnchorTicks >= STUCK_SLOW_TICKS) {
				this.stuckAnchorTicks = 0;
				this.stuckAnchorPos = now;
				this.resolveStuck();
			}
		} else {
			this.stuckAnchorTicks = 0;
			this.stuckAnchorPos = now;
		}
	}

	/**
	 * 回程要飞向的那个点：主人在就取它胸口，主人死了就取临死记下的返回点。
	 */
	private @Nullable Vec3 returnGoal() {
		Entity owner = this.getOwner();
		if (owner != null && owner.isAlive()) {
			return owner.getEyePosition().add(0.0D, -0.3D, 0.0D);
		}
		return this.ownerDeathReturnPos;
	}

	/**
	 * <b>回程看门狗</b>：只看「离主人的最近距离有没有持续变小」。
	 *
	 * <p>为什么不能用 {@link #trackStuck}：那个判据看的是「位置有没有变」，而卡在墙角的飞盘
	 * <b>每刻都在被反弹挪动</b>（0.05 ~ 好几格），位置一直在变、也会因为大幅抖动而躲过
	 * 「20 刻内挪不到 0.12 格」那条慢速判定 —— 明明一步都没靠近主人，却永远不会被判成卡住。
	 *
	 * <p>这里改成看「进度」：{@link #bestReturnDistance} 记录这一趟回程里离主人最近的时刻，
	 * 距离只有比它再近 0.25 格才算有进展；连续 {@link #RETURN_STALL_LIMIT} 刻都没刷新，
	 * 就认定绕不回去，直接 {@link #beginCollect()}（那条动画是纯 {@code setPos}，穿墙也能收）。
	 */
	private void trackReturnProgress() {
		if (!this.returning) {
			this.returnStallTicks = 0;
			this.bestReturnDistance = Double.MAX_VALUE;
			return;
		}
		Vec3 goal = this.returnGoal();
		if (goal == null) {
			return;
		}
		double distance = this.position().distanceTo(goal);
		// 已经贴到接取半径附近：交给正常接取，别在这里抢。
		if (distance <= RETURN_CATCH_RADIUS + 0.5D) {
			this.bestReturnDistance = Math.min(this.bestReturnDistance, distance);
			this.returnStallTicks = 0;
			return;
		}
		if (distance < this.bestReturnDistance - 0.25D) {
			this.bestReturnDistance = distance;
			this.returnStallTicks = 0;
			return;
		}
		if (++this.returnStallTicks < RETURN_STALL_LIMIT) {
			return;
		}
		FullFunnyMod.LOGGER.warn(
				"[disc-watchdog] 回程 {} 刻没有进展，直接收手：pos={} dist={} homingDelay={} ricochets={} life={}",
				this.returnStallTicks, this.position(), String.format(java.util.Locale.ROOT, "%.2f", distance),
				this.homingDelay, this.ricochets, this.lifeTicks);
		this.returnStallTicks = 0;
		Entity owner = this.getOwner();
		if (owner != null && owner.isAlive()) {
			// 玩家 / 驯服宠物 ⇒ 纯 setPos 的捡起动画把它吸回手里（不做碰撞，穿墙也能收）。
			this.beginCollect();
		} else if (this.usesDeviceReturn()) {
			// ★ 发射器 / 旋风发射器打出的盘没有主人：旧代码在这里和「主人死了」一样
			//   就地落地，盘掉在半路捡不到，发射器槽位一直空 —— 玩家下一次红石触发
			//   就看到「发射器有时失效、无法发射飞盘」。强制归巢，让装置很快能再用。
			this.forceReturnHome();
		} else {
			// 主人已经死了 / 不存在：没有「回手」这件事，按原有语义就地落地。
			this.dropDisc();
		}
	}

	/**
	 * 这一枚是不是「装置发射」的盘（普通发射器 / 旋风发射器）。
	 *
	 * <p>★ 关键：它们<b>没有主人</b>，回程目标是那台装置本身。所以「吸进玩家胸口」那套
	 * 捡起动画对它们完全没有意义 —— {@link #tickCollectAnimation()} 一进来看到
	 * {@code owner == null} 就会 {@link #dropDisc()}，飞盘在半路<b>凭空消失</b>、
	 * 物品掉在很远的地方，玩家看到的就是「往回飞的时候直接消失，没有飞回去」。
	 *
	 * <p>因此凡是准备进入 {@code beginCollect()} 的地方都必须先问这里：
	 * 装置盘一律保持回程飞行，直到飞回装置被 {@code absorbIntoDispenser} /
	 * {@code absorbIntoLauncher} 收下。
	 */
	private boolean usesDeviceReturn() {
		return this.dispenserReturn != null || this.launcherReturn != null;
	}

	/**
	 * 判定「卡住」之后的处理：去程 → 转回程；回程 → 直接播捡起动画收回；
	 * 已经在捡起动画里（说明连收回都走不动）→ 就地掉成物品，绝不让飞盘留在世界里不动。
	 */
	private void resolveStuck() {
		if (this.getCollectTicks() > 0) {
			// ★ 装置盘不该处在捡起动画里（没有胸口可吸）。万一进来了，取消动画、恢复回程，
			//   绝不能走 returnToOwner（那会把物品丢在半路）。
			if (this.usesDeviceReturn()) {
				this.setCollectTicks(0);
				this.returning = true;
				this.returnTicks = 0;
				this.returnStallTicks = 0;
				this.returnBounces = 0;
				return;
			}
			// 已经在捡起动画里：哪怕被判成卡住，也要把物品交还，绝不在这一刻落地。
			this.returnToOwner();
			return;
		}
		if (this.returning) {
			// ★ 装置发射的盘没有「吸回胸口」这回事：进 beginCollect 会当场 dropDisc
			//   （见 usesDeviceReturn 注释）。这里清掉卡住计数、继续飞回发射器。
			if (this.usesDeviceReturn()) {
				this.returnStallTicks = 0;
				this.returnBounces = 0;
				return;
			}
			this.beginCollect();
		} else {
			this.beginReturn();
		}
	}

	// ------------------------------------------------------------------
	// 交还 / 掉落
	// ------------------------------------------------------------------

	/**
	 * 开始「捡起」动画：飞盘已经飞到主人身边，不立刻消失，而是用
	 * {@link #COLLECT_ANIMATION_TICKS} 刻缩小着被吸进胸口，最后一刻才真正放回背包。
	 */
	private void beginCollect() {
		if (this.getCollectTicks() > 0 || this.isRemoved()) {
			return;
		}
		this.nearOwnerTicks = 0;
		this.setDeltaMovement(Vec3.ZERO);
		this.setCollectTicks(COLLECT_ANIMATION_TICKS);
	}

	/**
	 * 每刻推进一格「捡起」动画。
	 *
	 * <p>用<b>按剩余距离的比例</b>收敛（而不是固定速度），主人边走边收也不会扑空；
	 * 客户端通过 {@link #getCollectTicks()} 拿到同一份剩余刻数，渲染器据此把飞盘缩小。
	 */
	private void tickCollectAnimation() {
		Entity owner = this.getOwner();
		if (owner == null || !owner.isAlive()) {
			this.setCollectTicks(0);
			// ★ 装置发射的盘没有主人：这里<b>不能</b> dropDisc（那正是「往回飞半路凭空消失」），
			//   恢复回程飞行，让它继续飞回发射器 / 旋风发射器。
			if (this.usesDeviceReturn()) {
				this.returning = true;
				this.returnTicks = 0;
				this.returnStallTicks = 0;
				this.returnBounces = 0;
				return;
			}
			this.dropDisc();
			return;
		}

		int left = this.getCollectTicks();
		// ★ 瞄准主人「下一刻」的位置：动画这 6 刻里玩家还在走，只追当前位置会一直落后半步。
		//   ownerMotion 是 tick 开头用位置差算出的真实速度（服务端 getDeltaMovement 不可靠）。
		Vec3 target = owner.getEyePosition().add(0.0D, -0.35D, 0.0D).add(this.ownerMotion);
		Vec3 delta = target.subtract(this.position());
		double distance = delta.length();
		if (distance > 1.0E-4D) {
			// 0.55 → 1.0 的比例：开头保留「被吸进胸口」的观感，最后一刻<b>完全贴合</b>
			// 主人的预测位置。旧版最后一刻只走 55% 剩余距离，玩家一边跑一边收时
			// 飞盘始终落后半步，看起来就像「追不上、掉在地上」。
			double fraction = 0.55D + 0.45D * (1.0D - (double) left / COLLECT_ANIMATION_TICKS);
			Vec3 step = delta.scale(fraction);
			this.setPos(this.getX() + step.x, this.getY() + step.y, this.getZ() + step.z);
			this.setDeltaMovement(step);
		} else {
			this.setDeltaMovement(Vec3.ZERO);
		}

		left--;
		this.setCollectTicks(left);
		if (left <= 0) {
			this.returnToOwner();
		}
	}

	/**
	 * 登记一枚幽匿效果的本盘计时起点：效果还在连续期间就保留原起点，过期后重新命中才重置。
	 */
	private void noteSculkEffect(long now, LivingEntity target, Holder<MobEffect> effect) {
		Map<Holder<MobEffect>, Long> perTarget = this.sculkEffectStart.computeIfAbsent(
				target.getUUID(), id -> new HashMap<>());
		boolean continuous = target.getEffect(effect) != null && perTarget.containsKey(effect);
		if (!continuous) {
			perTarget.put(effect, now);
		}
	}

	/**
	 * 回收结算：按<b>已经过去的时间</b>扣掉本盘借出去的效果时长。
	 *
	 * <p>效果自然结束时会从 {@code now - 起点} 扣到 0 ⇒ 回收那一刻正好到期；
	 * 但飞行途中别的来源（别的飞盘 / 药水 / 指令）往同一个效果里补的时间不会被动到，
	 * 因为扣的是「当前剩余 − 已经过的时间」，不是把效果整个清掉。
	 */
	private void reclaimSculkEffects(ServerLevel level) {
		if (this.sculkEffectStart.isEmpty()) {
			return;
		}
		long now = level.getGameTime();
		for (Map.Entry<UUID, Map<Holder<MobEffect>, Long>> byTarget : this.sculkEffectStart.entrySet()) {
			Entity entity = level.getEntity(byTarget.getKey());
			if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
				continue;
			}
			for (Map.Entry<Holder<MobEffect>, Long> byEffect : byTarget.getValue().entrySet()) {
				Holder<MobEffect> holder = byEffect.getKey();
				MobEffectInstance inst = living.getEffect(holder);
				if (inst == null || inst.isInfiniteDuration()) {
					continue;
				}
				int elapsed = (int) Math.max(0L, Math.min(now - byEffect.getValue(), inst.getDuration()));
				if (elapsed <= 0) {
					continue;
				}
				int left = inst.getDuration() - elapsed;
				if (left <= 0) {
					living.removeEffect(holder);
				} else {
					// 直接改私有 duration（@Accessor）+ forceAddEffect 触发差值发包；
					// 不能用 addEffect —— 原版的 update() 会取较长值，把减法抵消掉。
					((MobEffectInstanceDurationMixin) (Object) inst).fullfunny$setDuration(left);
					living.forceAddEffect(inst, null);
				}
				// 客户端那条「幽闭兜底窗口」也同步扣掉同样的时间，否则服务端效果到期了画面还黑着。
				if (living instanceof ServerPlayer player && holder.is(FullFunnyModMobEffects.ENCLOSURE)) {
					full_funny.network.SculkBlindMessage.send(player, -elapsed);
				}
			}
		}
		this.sculkEffectStart.clear();
	}

	/**
	 * {@code slot} 这一格能不能把飞盘放回去。
	 *
	 * <p>「能放」= 槽位合法、且那一格<b>空着</b>或<b>已经是同一件物品</b>（可以叠上去）。
	 * 第二条很重要：玩家手里本来还有一枚同款飞盘时，出手那格并没有空，
	 * 但收回来叠回去才是正确的手感（而不是跳到别的空格）。
	 */
	private boolean canReturnTo(Inventory inventory, int slot, ItemStack stack) {
		if (slot < 0 || slot >= inventory.getContainerSize()) {
			return false;
		}
		ItemStack existing = inventory.getItem(slot);
		if (existing.isEmpty()) {
			return true;
		}
		// 同一件物品且没满 ⇒ 可以叠加
		return ItemStack.isSameItemSameComponents(existing, stack)
				&& existing.getCount() + stack.getCount() <= existing.getMaxStackSize();
	}

	/**
	 * 主手那件物品会不会挡住「飞盘进副手」。
	 *
	 * <p>口径（玩家要求）：<b>主手物品没有使用动画</b>才把飞盘放进副手。
	 * 正在「举着用」的东西（吃 / 喝 / 举盾 / 矛蓄力 …）有使用动画，
	 * 这时飞盘改走背包，免得回收动作和一次正在进行的右键使用互相打断。
	 *
	 * <p><b>矛除外</b>：矛的蓄力动画不阻止副手放飞盘 ——
	 * 玩家要求「拿矛蓄力时，另一只手的飞盘可以同时使用」（见 {@code SpearOffhandUse}）。
	 */
	private static boolean allowsOffhandWhileMain(ItemStack mainHand) {
		if (mainHand.isEmpty() || mainHand.is(ItemTags.SPEARS)) {
			return true;
		}
		return mainHand.getItem().getUseAnimation(mainHand) == ItemUseAnimation.NONE;
	}

	/**
	 * 背包落点：优先还回出手那一格（还空着 / 还能叠上去），否则最早的空位。
	 *
	 * <p>只在「双手都占着」或「主手正在用、不能进副手」时才走到这里 ——
	 * 玩家新的顺序里背包是<b>排在两只手之后</b>的兜底。
	 *
	 * @return 没有可放的槽位 ⇒ {@code -1}（调用方会掉在脚下）
	 */
	private int backpackSlot(Inventory inventory, ItemStack stack) {
		if (this.sourceSlot >= 0 && this.sourceSlot < Inventory.INVENTORY_SIZE
				&& this.canReturnTo(inventory, this.sourceSlot, stack)) {
			return this.sourceSlot;
		}
		return inventory.getFreeSlot();
	}

	/**
	 * 回到主人手里。
	 *
	 * <p>玩家的回收优先级（玩家最新口径：<b>只看两 hands 的状态</b>）：
	 * <ol>
	 *   <li><b>主手空</b> ⇒ 进主手；</li>
	 *   <li><b>主手、副手都满</b> ⇒ 进背包（优先还回出手那一格，其次最早的空位）；</li>
	 *   <li><b>主手满、副手空</b> ⇒ 进副手，前提是主手那件物品<b>没有使用动画</b>
	 *       （吃 / 喝 / 举盾 / 蓄力这类「举着用」的东西），<b>矛除外</b> ——
	 *       矛在蓄力时也允许副手放飞盘，两者可以同时使用（见 {@code SpearOffhandUse}）；</li>
	 *   <li>主手有使用动画且不是矛 ⇒ 退到背包；</li>
	 *   <li>背包也满 ⇒ 掉在脚下，不吞物品。</li>
	 * </ol>
	 *
	 * <p>生物主人（{@link MobDiscEquipment} 给敌对生物发的飞盘）：主手空着就接回手里，
	 * 这样它缓过来还能再扔一次；手被别的东西占了就掉在原地。
	 * 非玩家且非生物的主人（例如被指令 / 发射器掷出）：直接掉在原地。
	 */
	private void returnToOwner() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		// ★ 幽匿效果：回收时按已经过的时间扣减（只扣本盘借出的那段），其它来源加的时间保留。
		this.reclaimSculkEffects(serverLevel);

		ItemStack stack = this.getDiscStack().copy();
		this.setDiscStack(ItemStack.EMPTY);
		Entity owner = this.getOwner();

		if (owner instanceof Player player) {
			int returnedSlot = -1;
			if (!stack.isEmpty()) {
				Inventory inventory = player.getInventory();
				int mainSlot = inventory.getSelectedSlot();
				ItemStack mainHand = inventory.getItem(mainSlot);
				boolean mainEmpty = mainHand.isEmpty();
				boolean offEmpty = inventory.getItem(Inventory.SLOT_OFFHAND).isEmpty();

				// ★ 回收顺序（玩家最新口径：只看手，不再「从哪格来、回哪格去」）：
				//   1. 主手空 ⇒ 主手；
				//   2. 双手都满 ⇒ 背包；
				//   3. 主手满、副手空 ⇒ 副手，但主手物品不能有「使用动画」（吃 / 喝 / 举盾 / 蓄力），
				//      矛除外 —— 矛蓄力时副手还能放飞盘，两件可以同时用；
				//   4. 主手有使用动画且不是矛 ⇒ 退到背包；
				//   5. 背包也满 ⇒ 掉在脚下（不吞物品）。
				int targetSlot;
				if (mainEmpty) {
					targetSlot = mainSlot;
				} else if (!offEmpty) {
					targetSlot = this.backpackSlot(inventory, stack);
				} else if (allowsOffhandWhileMain(mainHand)) {
					targetSlot = Inventory.SLOT_OFFHAND;
				} else {
					targetSlot = this.backpackSlot(inventory, stack);
				}

				if (targetSlot >= 0) {
					inventory.setItem(targetSlot, stack);
					returnedSlot = targetSlot;
					if (player instanceof ServerPlayer serverPlayer) {
						serverPlayer.connection.send(inventory.createInventoryUpdatePacket(targetSlot));
					}
				} else {
					// 物品栏满 + 双手都被占 ⇒ 没地方放，直接掉在地上（不吞物品）。
					this.spawnAtLocation(serverLevel, stack);
				}
			}
			// ★ 幽匿：把这一趟托管的经验（击杀时记下的原版经验 + 15% 额外）在接住飞盘时结算。
			//   玩家要求删掉原来那圈绿色 HAPPY_VILLAGER 粒子，只留经验结算本身。
			//   飞盘中途被摧毁时走的是 remove()，那份经验会在原地爆成经验球，不会到这里。
			if (this.bonusXp > 0) {
				player.giveExperiencePoints(this.bonusXp);
				this.bonusXp = 0;
			}
			// ★ 玩家要求：<b>末影飞盘</b>回收到手上时播一次末影人传送音效
			//   （音量 2、音高 1，在玩家身上播）。这是「瞬移回来」的听觉反馈，
			//   和普通飞盘「不放拾取音效」的口径并列互不影响。
			if (returnedSlot >= 0 && EnderDiscTraits.isEnderDisc(stack)) {
				serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
						SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 2.0F, 1.0F);
			}
			// ★ 玩家要求：收回时<b>不放拾取音效、不挥手</b>，只让背包里那一格的物品
			//   做一次和原版拾起掉落物一模一样的形变（setPopTime → 原版 HUD 画）。
			//   只发状态包，客户端自行处理（见 DiscReturnClient）。
			if (player instanceof ServerPlayer serverPlayer) {
				full_funny.network.DiscReturnMessage.send(serverPlayer, this.throwHand, returnedSlot);
			}
			this.discard();
			return;
		}

		if (owner instanceof Mob mob) {
			// ★ 生物主人（带飞盘的敌对生物）：主手空着就接回手里，让它能再扔一次
			if (!stack.isEmpty()) {
				if (mob.getMainHandItem().isEmpty()) {
					mob.setItemSlot(EquipmentSlot.MAINHAND, stack);
					// ★ 玩家要求：狼接住自己扔出去的盘后<b>立刻再扔</b>（原来要等 12~29 刻冷却）。
					if (mob instanceof net.minecraft.world.entity.animal.wolf.Wolf wolf) {
						WolfThrowDiscGoal.onDiscCaught(wolf);
					}
				} else {
					net.minecraft.world.entity.item.ItemEntity drop = this.spawnAtLocation(serverLevel, stack);
					if (drop != null) {
						MobDiscEquipment.tagDroppedDisc(drop, mob);
					}
				}
			}
			serverLevel.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
					SoundEvents.ITEM_PICKUP, SoundSource.HOSTILE, 0.5F, 1.3F);
			this.discard();
			return;
		}

		if (!stack.isEmpty()) {
			this.spawnAtLocation(serverLevel, stack);
		}
		this.discard();
	}

	/**
	 * 药水飞盘撞到方块：只扣残余量，喷溅 / 滞留形额外范围作用 / 生成区域云。
	 *
	 * <p>放在 {@link #wearOut()} 之后 —— 这一下把飞盘打碎了就不再触发药水。
	 */
	private void applyPotionOnBlockHit(Vec3 hitPos) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty()) {
			return;
		}
		full_funny.potion.PotionDiscData data = stack.get(
				full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null) {
			return;
		}
		full_funny.potion.PotionDiscEffects.onBlockHit(
				serverLevel, this, this.getOwner(), hitPos, data);
	}

	/**
	 * 扣 1 点耐久。耐久归零时飞盘碎在半空（不返还物品）。
	 *
	 * @return {@code false} 表示这次已经碎了，调用方应当停止后续处理
	 */
	private boolean wearOut() {
		// ★ 玩家要求：创造模式玩家本人 / 主人是创造模式玩家的狗，使用飞盘时不消耗任何耐久。
		//   这里覆盖「投掷后砸生物、砸方块、反弹、盾反前的磨损」等全部飞行期消耗；
		//   创造玩家出手时 ThrowingDiscItem#use 已另外跳过首次磨损。
		if (CreativeOwner.hasInfiniteMaterials(this.getOwner())) {
			return true;
		}
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty() || !stack.isDamageableItem()) {
			return true;
		}
		int next = stack.getDamageValue() + 1;
		if (next >= stack.getMaxDamage()) {
			this.setDiscStack(ItemStack.EMPTY);
			if (this.level() instanceof ServerLevel serverLevel) {
				serverLevel.playSound(null, this.getX(), this.getY(), this.getZ(),
						SoundEvents.ITEM_BREAK.value(), SoundSource.PLAYERS, 0.8F, 1.0F);
				serverLevel.sendParticles(ParticleTypes.CRIT,
						this.getX(), this.getY(), this.getZ(), 12, 0.25D, 0.25D, 0.25D, 0.2D);
			}
			this.discard();
			return false;
		}
		stack.setDamageValue(next);
		this.setDiscStack(stack);
		return true;
	}

	/**
	 * 发射器发射的飞盘回到发射器：优先塞回它的容器槽位；发射器被拆 / 塞满时掉在原地。
	 *
	 * <p>玩家要求「最终试图回到发射器中」——「试图」体现在这里：只找空槽，
	 * 容器不存在或没有空位就不强塞，走 {@link #dropDisc()} 正常落地。
	 */
	private void absorbIntoDispenser(BlockPos pos) {
		this.absorbIntoDispenser(pos, false);
	}

	/**
	 * 装置盘超时 / 卡死时的「强制归巢」：能塞回原装置就塞回；
	 * 装置被拆或槽位全满时，把物品掉在<b>装置旁边</b>，而不是半路的墙缝里。
	 *
	 * <p>玩家反馈「创造 / 生存下红石触发发射器有时失效、盘飞出去后就不发射了」——
	 * 旧代码在这两条寿命兜底上和无主盘一样直接 {@link #dropDisc()}，盘掉在半路捡不回来，
	 * 发射器槽位一直空着，下一次触发当然没有东西可发。
	 */
	private void forceReturnHome() {
		BlockPos dispenser = this.dispenserReturn;
		if (dispenser != null) {
			this.absorbIntoDispenser(dispenser, true);
			return;
		}
		java.util.UUID launcherId = this.launcherReturn;
		if (launcherId != null) {
			WhirlwindLauncherEntity launcher = this.findLauncher(launcherId);
			if (launcher != null && !launcher.isRemoved() && !this.getDiscStack().isEmpty()
					&& launcher.tryAcceptAmmo(this.getDiscStack())) {
				this.setDiscStack(ItemStack.EMPTY);
				this.discard();
				return;
			}
		}
		// 装置已经没了 / 塞不进去：掉在出发点旁边，至少玩家能捡回来重新装填。
		Vec3 home = dispenser != null
				? Vec3.atCenterOf(dispenser).add(0.0D, 0.5D, 0.0D)
				: this.position();
		this.setPos(home);
		this.dropDisc();
	}

	private void absorbIntoDispenser(BlockPos pos, boolean dropBesideOnFailure) {
		ItemStack stack = this.getDiscStack();
		if (this.level() instanceof ServerLevel serverLevel
				&& !stack.isEmpty()
				&& serverLevel.getBlockEntity(pos) instanceof Container container) {
			for (int i = 0; i < container.getContainerSize(); i++) {
				if (!container.getItem(i).isEmpty()) {
					continue;
				}
				container.setItem(i, stack.copy());
				container.setChanged();
				this.setDiscStack(ItemStack.EMPTY);
				this.discard();
				return;
			}
		}
		if (dropBesideOnFailure) {
			this.setPos(Vec3.atCenterOf(pos).add(0.0D, 0.5D, 0.0D));
		}
		this.dropDisc();
	}

	/**
	 * 按 id 找发射这枚飞盘的那台旋风发射器；不在同一个世界 / 已卸载 ⇒ {@code null}。
	 */
	private @Nullable WhirlwindLauncherEntity findLauncher(UUID id) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return null;
		}
		Entity entity = serverLevel.getEntity(id);
		return entity instanceof WhirlwindLauncherEntity launcher && !launcher.isRemoved()
				? launcher
				: null;
	}

	/**
	 * 旋风发射器发射的飞盘飞回来了：优先塞回它的<b>弹药槽</b>；槽里已经有别的东西 /
	 * 发射器已经被回收 ⇒ 走 {@link #dropDisc()} 正常落地（「最终试图回到发射器中」的那份「试图」）。
	 */
	private void absorbIntoLauncher(WhirlwindLauncherEntity launcher) {
		ItemStack stack = this.getDiscStack();
		if (stack.isEmpty() || !launcher.tryAcceptAmmo(stack)) {
			this.dropDisc();
			return;
		}
		this.setDiscStack(ItemStack.EMPTY);
		this.discard();
	}

	/** 超时 / 主人失效：把飞盘丢在地上（不复制、不吞物品）。 */
	private void dropDisc() {
		// ★ 怪物主人的盘不落地：那只是它的一件装备，死亡掉落走原版主手槽
		//   （8.5% 概率 + 原版破损公式）。否则「怪物死时盘正在飞 / 正在接」还会额外
		//   白送一枚满耐久的盘，和玩家反复反馈的「击杀 100% 掉完整飞盘」完全一致。
		Entity owner = this.getOwner();
		if (owner instanceof Mob && !dropsAsItemOnOwnerDeath(owner)) {
			this.setDiscStack(ItemStack.EMPTY);
			this.discard();
			return;
		}
		if (this.level() instanceof ServerLevel serverLevel) {
			ItemStack stack = this.getDiscStack();
			if (!stack.isEmpty()) {
				this.spawnAtLocation(serverLevel, stack);
				this.setDiscStack(ItemStack.EMPTY);
			}
		}
		this.discard();
	}

	/**
	 * ★ 飞盘撞飞盘：用本刻「飞行线段」膨胀出的 AABB 找另一枚飞行中的盘，
	 * 贴到一起就<b>双方同时</b>变成地面掉落物。
	 *
	 * <p>双方都会各自检测到对方，所以这里只处理自己这一枚：写回掉落物 → discard。
	 * 不会互相吞物品（这是两个独立实体各自掉自己的 stack）。
	 *
	 * @return {@code true} = 本刻撞上并已掉落，调用方应立刻结束 tick
	 */
	private boolean collideWithOtherDisc(Vec3 from, Vec3 to) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return false;
		}
		// ★ 修复「朝飞盘变种怪扔盘，自己的盘直接变掉落物」：
		//   旧代码只用「本刻飞行线段膨胀 0.5 格」的 AABB 找别的盘，两个包围盒只要重叠就
		//   双双掉落 —— 玩家盘和怪物盘在半空迎面飞、或者仅仅从同一片区域经过都会误判成
		//   对撞，于是玩家永远打不到那只怪（而且几枚残留盘堆一起还会把 tick 搞崩）。
		//   玩家阵营 vs 怪物阵营的盘直接从对撞里排除：这一枚是去打生物的，不该被它扔出的
		//   盘「吃掉」。只有同一边的盘（两枚玩家盘 / 两枚怪物盘）才算真对撞。
		boolean mineIsPlayer = full_funny.util.PlayerSideOwnership.isPlayerSide(this.getOwner());
		// AABB 只做粗筛，真命中下面按两条飞行线段的最近距离精算。
		AABB swept = new AABB(
				Math.min(from.x, to.x) - 0.5D, Math.min(from.y, to.y) - 0.5D, Math.min(from.z, to.z) - 0.5D,
				Math.max(from.x, to.x) + 0.5D, Math.max(from.y, to.y) + 0.5D, Math.max(from.z, to.z) + 0.5D);
		for (ThrowingDiscEntity other : serverLevel.getEntitiesOfClass(ThrowingDiscEntity.class, swept,
				e -> e != this && !e.isRemoved() && !e.isSpectator())) {
			// ★ 玩家报的 bug：「快速移动、连续扔飞盘时，回来的那一枚偶尔捡不起来、掉在地上」。
			//   根因就是这条对撞判定把自己扔出去的两枚盘也算成了「对撞」——
			//   回收的那枚往回飞、新扔的那枚往前飞，两条线段一交叉 ⇒ 双双变成掉落物，
			//   还带着 10 刻拾取延迟；玩家正在疾跑 / 鞘翅飞行，一眨眼就把它们甩在身后。
			//   同一个主人的盘不该互相抵消，直接跳过。
			if (other.getOwner() == this.getOwner()) {
				continue;
			}
			boolean otherIsPlayer = full_funny.util.PlayerSideOwnership.isPlayerSide(other.getOwner());
			if (mineIsPlayer != otherIsPlayer) {
				continue;
			}
			Vec3 otherVelocity = other.getDeltaMovement();
			Vec3 otherFrom = other.position().subtract(otherVelocity);
			Vec3 otherTo = other.position();
			if (segmentDistanceSqr(from, to, otherFrom, otherTo) > DISC_COLLIDE_DISTANCE * DISC_COLLIDE_DISTANCE) {
				continue;
			}
			// 掉落自己这一枚；对方会在它自己的 tick 里同样检测并掉落。
			this.dropDiscOnDiscCollision(serverLevel);
			return true;
		}
		return false;
	}

	/** 两条线段（各自这一刻的飞行段）之间的最短距离平方。 */
	private static double segmentDistanceSqr(Vec3 a1, Vec3 a2, Vec3 b1, Vec3 b2) {
		Vec3 u = a2.subtract(a1);
		Vec3 v = b2.subtract(b1);
		Vec3 w = a1.subtract(b1);
		double aa = u.dot(u);
		double bb = u.dot(v);
		double cc = v.dot(v);
		double dd = u.dot(w);
		double ee = v.dot(w);
		double denom = aa * cc - bb * bb;
		double s;
		double t;
		if (denom > 1.0E-8D) {
			s = Mth.clamp((bb * ee - cc * dd) / denom, 0.0D, 1.0D);
		} else {
			s = 0.0D;
		}
		t = (bb * s + ee) / Math.max(cc, 1.0E-8D);
		if (t < 0.0D) {
			t = 0.0D;
			s = Mth.clamp(-dd / Math.max(aa, 1.0E-8D), 0.0D, 1.0D);
		} else if (t > 1.0D) {
			t = 1.0D;
			s = Mth.clamp((bb - dd) / Math.max(aa, 1.0E-8D), 0.0D, 1.0D);
		}
		return a1.add(u.scale(s)).distanceToSqr(b1.add(v.scale(t)));
	}

	/**
	 * 飞盘对撞后的掉落：怪物（飞盘变种生物）那一枚掉<b>破损形态</b>，
	 * 耐久压到和击杀时掉落差不多（1~3 点）；玩家 / 狼的盘保持原样耐久。
	 */
	private void dropDiscOnDiscCollision(ServerLevel serverLevel) {
		ItemStack stack = this.getDiscStack();
		if (!stack.isEmpty()) {
			Entity owner = this.getOwner();
			ItemStack dropStack = this.mobDropQuality(stack);
			ItemEntity drop = new ItemEntity(serverLevel, this.getX(), this.getY() + 0.05D, this.getZ(), dropStack);
			// 打上原主人 UUID：怪物被缴械后仍能按「老飞盘」把这一枚认回去
			MobDiscEquipment.tagDroppedDisc(drop, owner);
			drop.setDeltaMovement(Vec3.ZERO);
			drop.setDefaultPickUpDelay();
			serverLevel.addFreshEntity(drop);
			this.setDiscStack(ItemStack.EMPTY);
		}
		this.discard();
	}
}
