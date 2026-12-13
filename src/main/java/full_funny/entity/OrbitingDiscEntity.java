package full_funny.entity;

import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import full_funny.FullFunnyConfig;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.init.FullFunnyModSounds;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscFireInteraction;
import full_funny.util.DiscManualTarget;
import full_funny.util.DiscSmashAdvancements;
import full_funny.util.DiscTargeting;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscProjectileRules;
import full_funny.util.OwnerRecentAttack;
import full_funny.util.OwnerThreatTracker;
import full_funny.util.ProjectileImmunity;
import full_funny.util.HeavyDiscReference;
import full_funny.util.SculkDiscTraits;

/**
 * <b>环绕跟随中的飞盘 / 三叉戟</b>。
 *
 * <p>物品本体一直留在玩家背包里（{@code full_funny:orbit_deployed} 组件记录部署 id），
 * 这个实体只是它的「手」：负责环绕飞行、索敌、攻击、耐久结算与渲染。
 *
 * <p>与 {@link ThrowingDiscEntity} 的区别：
 * <ul>
 *   <li>没有飞行 / 反弹 / 回程，位置每刻直接按「主人身边的角度」重算；</li>
 *   <li>寿命与物品绑定：背包里的部署组件消失（收回 / 丢弃）就立刻消失；</li>
 *   <li>攻击优先级（玩家指定）：攻击主人的生物 &gt; 主人主动攻击的生物 &gt; 主人面向的生物 &gt; 自动搜索；</li>
 *   <li><b>不再主动找普通怪杀</b>：自动搜索只对烈焰人 / 凋零骷髅 / 凋零 / 幻翼 / 末影龙生效，
 *       其它怪必须先「打主人 / 被主人打 / 被主人指定」才会被攻击；</li>
 *   <li><b>第 3 优先级怎么「指定」</b>由配置「主动索敌方式」决定：{@code 我观看}（准星指向）
 *       或 {@code 我右键}（右键点过的生物，见 {@link DiscManualTarget}）；</li>
 *   <li>自动搜索<b>跳过隐身生物</b>；玩家攻击隐身生物后锁定 {@code 1.5+0.5n} 秒，
 *       隐身生物攻击主人则一直锁定到它换目标。</li>
 * </ul>
 */
public class OrbitingDiscEntity extends Entity {

	private static final EntityDataAccessor<ItemStack> DATA_STACK =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.ITEM_STACK);
	private static final EntityDataAccessor<String> DATA_ORBIT_ID =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.STRING);
	private static final EntityDataAccessor<Integer> DATA_LOYALTY =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Integer> DATA_RECALL =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.INT);
	/**
	 * <b>当前冲刺目标的实体 id</b>（-1 = 没有）。
	 *
	 * <p>★ 必须同步：渲染在客户端跑，而 {@code lungeTarget} / {@code lungeTicks}
	 * 是服务端字段。不同步的话客户端永远拿不到「正在冲刺谁」，
	 * 模型就会一直保持待命姿态（玩家反馈的「攻击时还是平移」）。
	 */
	private static final EntityDataAccessor<Integer> DATA_LUNGE_TARGET =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.INT);

	/**
	 * <b>冲刺序号</b>：每开始一次冲刺 +1。
	 *
	 * <p>★ 同步它让客户端能区分「是不是新的一次攻击」。
	 *   没有这个信号时，渲染侧的平滑角度缓存会停在上一只目标的位置，
	 *   下一次攻击看起来就像「没转向」。
	 */
	private static final EntityDataAccessor<Integer> DATA_LUNGE_SEQ =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.INT);

	/**
	 * <b>接触面法线</b>（-1 = 未计算）。
	 *
	 * <p>玩家要求：三叉戟的朝向必须<b>垂直于被戳中的碰撞箱判定面</b>。
	 * 长方体只有 6 个面，法线即 ±X / ±Y / ±Z，编码如下：
	 * <ul>
	 *   <li>{@code 0 = +X}，{@code 1 = -X}</li>
	 *   <li>{@code 2 = +Y}，{@code 3 = -Y}</li>
	 *   <li>{@code 4 = +Z}，{@code 5 = -Z}</li>
	 *   <li>{@code -1 = 未定}（回退到「指向目标」的旧行为）</li>
	 * </ul>
	 */
	private static final EntityDataAccessor<Byte> DATA_CONTACT_FACE =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.BYTE);

	/**
	 * <b>朝向保持剩余刻数</b>。
	 *
	 * <p>玩家要求：跟随三叉戟<b>命中后先停 0.33 秒再转向</b>。
	 * 命中成功那一刻置为 {@link #AIM_HOLD_AFTER_HIT_TICKS}，每刻递减；
	 * 渲染侧在它 > 0 期间冻结朝向，不做任何缓动。
	 */
	private static final EntityDataAccessor<Integer> DATA_AIM_HOLD =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.INT);

	/** 命中后保持朝向的刻数：0.33 秒 = 6.6 刻，向上取整为 7。 */
	private static final int AIM_HOLD_AFTER_HIT_TICKS = 7;

	/**
	 * <b>叉尖应指的方向</b>（单位向量，服务端每刻同步）。
	 *
	 * <p>★ 为什么必须同步而不能用客户端的 {@code x - xOld} 猜速度：环绕体是服务端用
	 * {@code setPos} 直接挪位置、再靠实体插值同步的，客户端的位置差在插值 / 回位 /
	 * 蓄力原地转弯时会<b>反向或滞后</b> —— 这就是玩家截图里「杆子飞行方向与叉头相反」
	 * （反向量）的根因。改成服务端把真实飞行方向直接发过来，渲染只做平滑跟随，
	 * 于是「移动方向 = 速度方向 = 叉头朝向」三者严格一致。
	 */
	// 用三个 FLOAT 同步方向（VECTOR3F 在 26.1.2 编译 classpath 里不可见，FLOAT 一定可用）。
	private static final EntityDataAccessor<Float> DATA_HEADING_X =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.FLOAT);
	private static final EntityDataAccessor<Float> DATA_HEADING_Y =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.FLOAT);
	private static final EntityDataAccessor<Float> DATA_HEADING_Z =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.FLOAT);

	/**
	 * <b>是否处于「正常环绕跟随」</b>（1=是，0=冲刺/回位/收回中）。
	 *
	 * <p>客户端渲染补偿只在这一态生效：跟随盘的实体位置每 2 刻才同步一次，
	 * 插值会落后主人约 1 刻。只在渲染坐标上补这一刻，不改服务端命中位置、
	 * 也不动三叉戟的攻击动画。
	 */
	private static final EntityDataAccessor<Byte> DATA_FOLLOW_IDLE =
			SynchedEntityData.defineId(OrbitingDiscEntity.class, EntityDataSerializers.BYTE);

	/** 环绕体之间的角度分配序号（同一主人的第几枚）。 */
	private int orbitIndex;

	/**
	 * 三叉戟的自主攻击间隔（刻）：20 = <b>1 秒</b>。
	 *
	 * <p>玩家要求：玩家的忠诚三叉戟自主攻击间隔 1 秒 —— 对应原版三叉戟
	 * 攻击速度 1.0（每秒 1 次）。飞盘另见 {@link #DISC_ATTACK_INTERVAL}。
	 */
	private static final int TRIDENT_ATTACK_INTERVAL = 20;

	/** 飞盘的自主攻击间隔（刻）：30 = <b>1.5 秒</b>（玩家指定）。 */
	private static final int DISC_ATTACK_INTERVAL = 30;

	/** 动量增加后飞盘的攻击间隔下限（刻）：10 = 0.5 秒。 */
	private static final int DISC_MIN_ATTACK_INTERVAL = 10;

	/** 动量增加后三叉戟的攻击间隔下限（刻）：8 = 0.4 秒。 */
	private static final int TRIDENT_MIN_ATTACK_INTERVAL = 8;

	/**
	 * 本枚环绕体的<b>基础</b>攻击间隔（刻），构造时按物品 / 主人确定。
	 *
	 * <p>出手时再由 {@link #currentAttackInterval(LivingEntity, ItemStack)} 动态应用穿刺缩短
	 * （「下一次自主攻击间隔减少 15%+5%n」）。
	 */
	private int attackIntervalTicks = DISC_ATTACK_INTERVAL;

	/**
	 * 精英溺尸三叉戟的按难度基础伤害（5 / 6 / 7）；{@code 0} = 走
	 * {@link DiscOrbit#baseDamage(ItemStack)} 默认（玩家的忠诚三叉戟仍为 8）。
	 */
	private float eliteBaseDamage = 0.0F;

	/** 收回动画的超时上限（刻）；正常情况飞到手边就消失，用不到这么多。 */
	public static final int RECALL_TICKS = 40;

	/**
	 * 玩家跑多远就放弃索敌目标、回环绕槽位跟随玩家（格）。
	 *
	 * <p>玩家指定：阈值<b>等于这枚环绕体自己的索敌半径</b>（{@link DiscOrbit#seekRadius}），
	 * 也就是「向我索敌」模式下能锁定目标的最远距离 —— 飞盘 7.5+3.5n，三叉戟 16+8n，
	 * 水中 ×1.5（忠诚 II 三叉戟 = 32 格，水中 48 格）。盘子一旦离主人超过这个圈，
	 * 就说明主人已经把它落在身后太远，忠诚回位优先于粘滞目标。
	 *
	 * <p>动态读取（不写成常量）：忠诚 / 水状态 / 背包里那一份的附魔变化都会即时反映；
	 * 并且和 {@link #tryAttack}、{@link #currentOutlineTarget} 的索敌盒完全同口径 ——
	 * 「能打到的最远目标」和「离主人多远算跑丢」用的是同一个数。
	 */
	private double followReleaseRadius(LivingEntity owner, ItemStack live) {
		return DiscOrbit.seekRadius(live, this.getLoyalty(), owner.isInWater());
	}

	/** 传送回位后停索敌的刻数（0.5 秒）：够状态机归零，短到看不出「呆住」。 */
	private static final int SEEK_SUSPEND_TICKS = 10;

	/**
	 * 索敌恢复时刻（绝对 tickCount）。当前 tick 小于它时不索敌、不描边。
	 *
	 * <p>★ 用「到期时刻」而不是布尔开关，是为了根治「传送后永久无法索敌」：
	 * 时间一到自动恢复，不依赖任何外部事件。持续超距导致反复传送时，
	 * 也只在冷却<b>已经结束</b>后才重新计时，所以恢复时刻绝不会无限后推。
	 */
	private int seekResumeTick = -1;

	/**
	 * 超距回位：放弃当前目标、暂停索敌，然后<b>直接传送</b>到主人身边的环绕槽位。
	 *
	 * <p>顺序很关键：先结束冲刺 / 清回位 / 清目标，再设冷却，最后才挪位置。
	 * 这样下一 tick 的 {@code tickOrbitMotion} 走的是「正常环绕」分支，
	 * 不会把刚传回来的盘子又拉进冲刺。
	 */
	private void teleportHome(LivingEntity owner) {
		if (this.lungeTicks > 0) {
			this.endLunge(); // 清 lungeTarget + 相位 + rise/riptide
		}
		this.returnTicks = 0; // 不要「飞回来」的中间态，直接就在槽位上
		this.clearLockedTarget(); // 清 sticky/强制目标，并立刻给客户端撤描边
		// 只在冷却未激活时重新计时 —— 保证恢复时刻不会因反复传送被无限推后。
		if (this.seekResumeTick <= this.tickCount) {
			this.seekResumeTick = this.tickCount + SEEK_SUSPEND_TICKS;
		}
		Vec3 home = this.desiredOrbitPosition();
		this.setDeltaMovement(Vec3.ZERO);
		this.setPos(home.x, home.y, home.z);
	}

	/** 当前是否处于「传送回位后的短暂停索敌」窗口。 */
	private boolean seekSuspended() {
		return this.seekResumeTick > this.tickCount;
	}

	/** 撞到盾牌后被弹开的外推动画时长（刻）。 */
	private static final int BOUNCE_TICKS = 10;

	/** 冲刺速度（格/刻）：飞向目标时的滑翔速度。 */
	private static final double LUNGE_SPEED = 0.95D;

	/** 回位速度（格/刻）：打完回环绕轨道的速度，比冲刺慢一点，看得出「回手」。 */
	private static final double RETURN_SPEED = 0.55D;

	/**
	 * 正常环绕的跟随速度（格/刻）。
	 *
	 * <p>盘的目标是「玩家当前位置 + 轨道偏移」，每刻最多朝它走 {@code speed} 格。
	 * 想让盘<b>紧紧贴着玩家</b>（玩家走多快就跟多快），这个上限必须明显大于玩家的移动速度：
	 * 走路 ≈0.22、冲刺 ≈0.28、鞘翅/激流可达 1~2 格/刻。取 8 格/刻 ⇒ 只要盘离目标 <8 格，
	 * {@link #stepToward} 会直接把它放到目标点（精确跟随，不再有「走路般」的滞后）；
	 * 只有被瞬移/超距甩开很远时才会分几刻追回。玩家静止时行为完全不变。
	 */
	private static final double ORBIT_SPEED = 8.0D;

	/** 冲刺最长持续（刻）：追不上就放弃、回位，免得一直吊在怪屁股后面。 */
	private static final int LUNGE_TIMEOUT = 90;

	/** 冲刺命中的判定距离（格，从实体中心算）。 */
	private static final double LUNGE_HIT_DISTANCE = 1.35D;

	// ---- 重盘寻路：框架与「玩家扔出去的重盘」一致（见 ThrowingDiscEntity 的同名常量）----

	/**
	 * 悬停在目标<b>头顶</b>多高（格）。
	 *
	 * <p>玩家反馈「上升高度过小、砸下去没有重量」：跟随形态没有抛物线的初速，全靠这一段
	 * 爬升攒落差，所以比扔出去的那枚（{@code SMASH_HOVER_HEIGHT = 2.4}）抬得更高 ——
	 * 从目标头顶 +5 格起砸，落差才够触发重型粉碎音效与满量碎块。
	 */
	private static final double SMASH_HOVER_HEIGHT = 5.0D;

	/** 水平进到这个半径内、且已经到头顶高度 ⇒ 开始垂直下砸：{@code SMASH_DROP_RADIUS}。 */
	private static final double SMASH_DROP_RADIUS = 1.8D;

	/** 爬升阶段每刻最多往上几格：比扔出去的那枚（0.55）快一点，升得干脆。 */
	private static final double HEAVY_CLIMB_RISE = 0.7D;

	/** 下砸速度（格/刻）：{@code HEAVY_DIVE_SPEED}。 */
	private static final double HEAVY_DIVE_SPEED = 1.05D;

	/**
	 * 重击落差门槛（格）：和扔出去的那枚重盘同一条线
	 * （{@code ThrowingDiscEntity.SMASH_FALL_THRESHOLD}）。
	 *
	 * <p>低于它说明头顶被方块挡住、爬升被截断，这一下最多算「擦到」，
	 * 不该吃满三段式 + 致密的摔落加成。
	 */
	private static final float SMASH_FALL_THRESHOLD = 1.5F;

	/**
	 * 命中后给目标的最短受击无敌（刻）：20 = 1 秒，和原版近战一致。
	 *
	 * <p>见 {@link #attack}：投掷物伤害源在环绕体上没有自动写无敌时间，
	 * 必须显式补上，否则飞盘能连着把同一只怪打穿。
	 */
	/**
	 * 环绕体命中后给目标设置的受击无敌刻数。
	 *
	 * <p>★ 必须小于 {@link #ATTACK_INTERVAL}（10 刻），否则<b>自己下一轮攻击会被自己的无敌帧吃掉</b>：
	 * 玩家反馈「3 枚幽匿飞盘打 16 血史莱姆要四轮」，根因就是这里写 20 刻，
	 * 而攻击间隔只有 10 刻 —— 每两轮只有一轮真正结算伤害。
	 *
	 * <p>取 8 刻：既保证「同一瞬间多枚不会无限叠伤」，又不会吞掉自己的下一轮出手。
	 */
	/**
	 * 水中攻击频次倍率：水中出手更慢（间隔 × 该值）。
	 * <p>与水中环绕角速度减半一致，飞盘 / 三叉戟在水中都表现为「更弱」。
	 */
	private static final double WATER_ATTACK_FREQUENCY = 1.5D;

	private static final int HIT_INVULNERABLE_TICKS = 0;

	// ---- 风爆：与扔出去的重盘同一套「砸中 → 被掀上去 → 再砸」----

	/**
	 * 风爆每级把盘子再掀高多少格（与 {@code ThrowingDiscEntity.WIND_BURST_RISE_PER_LEVEL} 一致）。
	 *
	 * <p>原版风爆是「给攻击者一个风弹冲量」；飞盘没有「自己跳」的概念，
	 * 所以两形态统一成「重盘被气浪重新顶到高处、再砸一记」。
	 */
	private static final double WIND_BURST_RISE_PER_LEVEL = 8.0D;

	/** 同一趟最多连砸几次（与投掷盘同值，只做无限循环兜底）。 */
	private static final int MAX_WIND_BURSTS = 8;

	/**
	 * 风爆段的爬升速度（格/刻）。
	 *
	 * <p>普通重击是「慢慢升到头顶 +5 格」，而有风爆的那一段是被气浪<b>掀</b>上去的 ——
	 * 用 0.7 的电梯速度升 8~24 格会让连砸变成看盘子爬墙，所以单独给 1.4。
	 */
	private static final double WIND_BURST_CLIMB_RISE = 1.4D;

	/** 上升阶段最长持续刻数（躲在山洞里也不会卡住）。 */
	private static final int RISE_TIMEOUT = 70;

	/** 爬升前向上探测多远有没有天花板（格）：抬到 5 格后必须防止穿进石头里。 */
	private static final double RISE_HEADROOM = 1.5D;

	/** 冲刺阶段：0 = 直冲（普通飞盘），1 = 上升（重盘），2 = 下砸（重盘）。 */
	private static final int PHASE_DIRECT = 0;
	private static final int PHASE_RISE = 1;
	private static final int PHASE_SLAM = 2;
	/** 三叉戟专属：3 = 后移蓄力，4 = 突刺，5 = 激流长冲刺。 */
	private static final int PHASE_TRIDENT_WINDUP = 3;
	private static final int PHASE_TRIDENT_DASH = 4;
	private static final int PHASE_TRIDENT_RIPTIDE = 5;

	// ---- 三叉戟：专属「后移蓄力 → 突刺」寻路（与重盘的升腾下砸完全分开）----

	/** 三叉戟突刺速度（格/刻）：明显快于飞盘的 {@link #LUNGE_SPEED}，又快又直。 */
	private static final double TRIDENT_DASH_SPEED = 2.1D;

	/** 三叉戟突刺的命中距离（格）：比飞盘略大，杆长、扎得利落。 */
	private static final double TRIDENT_HIT_DISTANCE = 1.6D;

	/** 三叉戟突刺时限（刻）：扎空后早点收手。 */
	private static final int TRIDENT_DASH_TIMEOUT = 30;

	/** 后移蓄力持续刻数：面向目标、往后退这么久再突刺。 */
	private static final int TRIDENT_WINDUP_TICKS = 7;

	/** 后移蓄力速度（格/刻）：比突刺慢，做出「拉开距离再扎」的节奏。 */
	private static final double TRIDENT_WINDUP_SPEED = 1.1D;

	/** 激流长冲刺的基础距离（格）：有激流时突刺变成这么远的直线冲刺。 */
	private static final double RIPTIDE_DASH_BASE = 12.0D;

	/** 激流每级额外冲刺距离（格）。 */
	private static final double RIPTIDE_DASH_PER_LEVEL = 6.0D;

	/** 回位动画时长（刻）。 */
	private static final int RETURN_TICKS = 8;

	/** 自主命中（没有「指令攻击」）时的伤害倍率。 */
	private static final float AUTONOMOUS_DAMAGE_RATIO = 0.6F;

	private int attackCooldown = 5;

	/** 上一次发给客户端的描边目标 id（-1 = 无）；用于避免每刻重复发包。 */
	private int lastSyncedOutlineId = -1;

	/** 上次描边目标同步的 tick：用于周期性重发，防止客户端单方面清掉后服务端不再补发。 */
	private int lastOutlineSyncTick = -1;

	/** 累积的小数耐久消耗（忠诚 III+ 每次只扣 0.5）。 */
	private float pendingWear;

	/** 引雷冷却（刻）。 */
	private int channelCooldown;

	/** 玩家攻击隐身生物造成的强制锁定剩余刻数。 */
	private int forcedTicks;

	/** 被强制锁定的目标。 */
	private @Nullable LivingEntity forcedTarget;

	/**
	 * <b>粘滞目标</b>：一旦选中就一直保留，直到玩家主动取消 / 目标死亡 / 玩家主动切换到另一只。
	 *
	 * <p>不再因为视线移开、目标超范围、进水、隐身等条件「主动丢失」——那些旧规则会让
	 * 描边和攻击目标每刻跳变。但玩家的<b>明确意图</b>仍可切换：看另一只 / 点名另一只 /
	 * <b>亲手打了另一只</b>（见 {@link #findTarget}）。
	 * 此字段独立于 {@link #forcedTarget}（那是隐身临时锁定）。
	 */
	private @Nullable LivingEntity stickyTarget;

	/** 触发强制锁定的那一只隐身生物（同一只不会每刻刷新锁定时间）。 */
	private @Nullable UUID forcedSourceId;

	private @Nullable UUID ownerUUID;

	private int recallTicks;

	/** 撞到盾牌后的「弹射」剩余刻数 / 外推方向（只影响环绕轨迹，不影响索敌）。 */
	private int bounceTicks;

	private Vec3 bounceVec = Vec3.ZERO;

	/** 正在冲刺过去的生物（非空 = 盘子已经离轨、正飞向它）。 */
	private @Nullable LivingEntity lungeTarget;

	/** 本次冲刺已经飞了几刻（超时兜底）。 */
	private int lungeTicks;

	/** 冲刺阶段（重盘先上升再下砸，见 {@code PHASE_*}）。 */
	private int lungePhase = PHASE_DIRECT;

	/** 上升阶段已用刻数。 */
	private int riseTicks;

	/**
	 * 本次冲刺到达过的<b>最高 Y</b> —— 「摔落高度」的基准。
	 *
	 * <p>玩家反馈「判定时的摔落高度太小」：以前命中时传的是写死的
	 * {@code SMASH_HOVER_HEIGHT + 1}，跟实际飞到多高无关；现在按真实顶点算，
	 * 砸得越高、粉碎判定就越重（音效换 HEAVY、碎块按落差给满）。
	 */
	private double lungeApexY;

	/**
	 * 风爆本轮已经连砸几次（每次砸中后重新爬升算一次）。
	 *
	 * <p>玩家反馈「跟随状态下风爆附魔不触发」：以前 {@code attack} 只做了
	 * {@code doPostAttackEffects}（火焰附加 / 击退那一类），风爆不是「后置效果」，
	 * 它需要在重击成立时给飞盘一次重新爬升，这里补上与投掷盘同一套循环。
	 */
	private int windBursts;

	/**
	 * 风爆把悬停高度额外抬高多少格（每次触发叠加 {@code 8 × 等级}）。
	 *
	 * <p>只在<b>这一趟冲刺</b>里生效，{@code beginLunge} 时清零。
	 */
	private double smashHoverBonus;

	/** 命中后回位的剩余刻数（&gt;0 = 回位中）。 */
	private int returnTicks;

	/** 三叉戟激流长冲刺：还差多少格冲完（&gt;0 = 正在激流冲刺）。 */
	private double riptideRemaining;

	/** 三叉戟激流长冲刺：锁定的冲刺方向（后移蓄力结束时朝向目标的方向）。 */
	private Vec3 riptideDirection = Vec3.ZERO;

	private final InterpolationHandler interpolation = new InterpolationHandler(this);

	public OrbitingDiscEntity(EntityType<? extends OrbitingDiscEntity> type, Level level) {
		super(type, level);
		this.setNoGravity(true);
		this.noPhysics = true;
	}

	public OrbitingDiscEntity(EntityType<? extends OrbitingDiscEntity> type, ServerLevel level,
			LivingEntity owner, ItemStack stack, String orbitId, int loyalty) {
		this(type, level);
		this.ownerUUID = owner.getUUID();
		this.setStack(stack);
		this.setOrbitId(orbitId);
		this.setLoyalty(loyalty);
		this.orbitIndex = (int) level.getEntitiesOfClass(OrbitingDiscEntity.class,
				owner.getBoundingBox().inflate(96.0D), entity -> entity.isOwnedBy(owner)).size();
		// ★ 攻击间隔：三叉戟 1s、飞盘 1.5s；忠诚三叉戟精英溺尸按难度 10/7.5/5s + 伤害 5/6/7。
		this.attackIntervalTicks = this.isTrident() ? TRIDENT_ATTACK_INTERVAL : DISC_ATTACK_INTERVAL;
		if (this.isTrident() && owner.getPersistentData()
				.getBoolean(full_funny.item.VariantSpawnEggItem.ELITE_TAG).orElse(false)) {
			this.attackIntervalTicks = eliteTridentInterval(level);
			this.eliteBaseDamage = eliteTridentDamage(level);
		}
	}

	/** 精英溺尸的环绕三叉戟攻击间隔（刻）：简单 200 / 普通 150 / 困难 100（=10/7.5/5 秒）。 */
	private static int eliteTridentInterval(ServerLevel level) {
		return switch (level.getDifficulty()) {
			case EASY -> 200;
			case NORMAL -> 150;
			case HARD -> 100;
			default -> 150; // PEACEFUL： Follow Normal
		};
	}

	/** 精英溺尸的环绕三叉戟基础伤害：简单 5 / 普通 6 / 困难 7 点。 */
	private static float eliteTridentDamage(ServerLevel level) {
		return switch (level.getDifficulty()) {
			case EASY -> 5.0F;
			case NORMAL -> 6.0F;
			case HARD -> 7.0F;
			default -> 6.0F; // PEACEFUL： Follow Normal
		};
	}

	/**
	 * <b>本次出手后使用的攻击间隔</b>（刻）：基础间隔按穿刺附魔缩短。
	 *
	 * <p>玩家要求：穿刺使三叉戟「下一次自主攻击间隔减少 15%+5%n」（n = 穿刺等级，
	 * 穿刺 I=20%、II=25%、III=30%、IV=35%、V=40%）。飞盘没有穿刺，原样返回基础间隔。
	 * <p>★ 动量增加再按固定刻数缩短（保留原有攻击频率加成，玩家指定）：
	 * <ul>
	 *   <li>飞盘：每级 −0.1 秒 = −2 刻，间隔不低于 0.5 秒 = 10 刻；</li>
	 *   <li>三叉戟：每级 −0.12 秒 = −2.4 刻，间隔不低于 0.4 秒 = 8 刻；</li>
	 * </ul>
	 * 两者都在穿刺百分比之后结算，最后统一取各自下限。
	 * 附魔从<b>背包真身</b>读（见 {@link #enchantCarrier}），避免渲染副本不同步。
	 *
	 * <p>★ 玩家要求：<b>水中攻击频次 ÷1.5</b>（间隔 ×1.5），飞盘 / 三叉戟通用。
	 * 与环绕角速度减半配套，水下整体减速减攻速。
	 * 穿刺 / 动量增加照常先算，最后再乘频率，并且仍受各自最短间隔限制。
	 */
	private int currentAttackInterval(LivingEntity owner, ItemStack live) {
		ItemStack carrier = this.enchantCarrier(owner, live);
		int kinetic = DiscEnchantments.momentumLevel(this.level().registryAccess(), carrier);
		if (!this.isTrident()) {
			double interval = this.attackIntervalTicks - kinetic * 2.0D;
			if (owner.isInWater() || this.isInWater()) {
				interval *= WATER_ATTACK_FREQUENCY;
			}
			return Math.max(DISC_MIN_ATTACK_INTERVAL, (int) Math.round(interval));
		}

		int base = this.attackIntervalTicks;
		int impaling = DiscOrbit.level(this.level().registryAccess(), carrier, DiscOrbit.IMPALING);
		if (impaling > 0) {
			double reduce = 0.15D + 0.05D * impaling;
			base = Math.max(1, (int) Math.round(base * (1.0D - reduce)));
		}
		double interval = base - kinetic * 2.4D;
		// ★ 水中：攻击频次 ÷1.5 ⇒ 间隔 ×1.5（不再限于溺尸）。
		if (owner.isInWater() || this.isInWater()) {
			interval *= WATER_ATTACK_FREQUENCY;
		}
		return Math.max(TRIDENT_MIN_ATTACK_INTERVAL, (int) Math.round(interval));
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		builder.define(DATA_STACK, ItemStack.EMPTY);
		builder.define(DATA_ORBIT_ID, "");
		builder.define(DATA_LOYALTY, 0);
		builder.define(DATA_RECALL, 0);
		builder.define(DATA_LUNGE_TARGET, -1);
		builder.define(DATA_LUNGE_SEQ, 0);
		builder.define(DATA_CONTACT_FACE, (byte) -1);
		builder.define(DATA_AIM_HOLD, 0);
		builder.define(DATA_HEADING_X, 0.0F);
		builder.define(DATA_HEADING_Y, 1.0F);
		builder.define(DATA_HEADING_Z, 0.0F);
		builder.define(DATA_FOLLOW_IDLE, (byte) 0);
	}

	/** 客户端读：此刻是否处在正常环绕跟随（冲刺 / 回位 / 收回时为 false）。 */
	public boolean isIdleOrbiting() {
		return this.entityData.get(DATA_FOLLOW_IDLE) != 0;
	}

	/** 服务端写：正常环绕跟随态开关（只在状态切换时产生同步包）。 */
	private void setIdleOrbiting(boolean idle) {
		byte value = idle ? (byte) 1 : (byte) 0;
		if (this.entityData.get(DATA_FOLLOW_IDLE) != value) {
			this.entityData.set(DATA_FOLLOW_IDLE, value);
		}
	}

	/** 客户端读：叉尖应指的单位方向（x）。 */
	public float getHeadingX() {
		return this.entityData.get(DATA_HEADING_X);
	}

	/** 客户端读：叉尖应指的单位方向（y）。 */
	public float getHeadingY() {
		return this.entityData.get(DATA_HEADING_Y);
	}

	/** 客户端读：叉尖应指的单位方向（z）。 */
	public float getHeadingZ() {
		return this.entityData.get(DATA_HEADING_Z);
	}

	/** 服务端写：叉尖应指的单位方向。 */
	public void setHeading(net.minecraft.world.phys.Vec3 dir) {
		if (dir.lengthSqr() > 1.0E-8D) {
			Vec3 n = dir.normalize();
			this.entityData.set(DATA_HEADING_X, (float) n.x);
			this.entityData.set(DATA_HEADING_Y, (float) n.y);
			this.entityData.set(DATA_HEADING_Z, (float) n.z);
		}
	}

	public ItemStack getStack() {
		return this.entityData.get(DATA_STACK);
	}

	/** 这一枚环绕体是不是三叉戟（三叉戟走专属高速直刺寻路，重盘走升腾下砸）。 */
	public boolean isTrident() {
		return this.getStack().getItem() == net.minecraft.world.item.Items.TRIDENT;
	}

	public void setStack(ItemStack stack) {
		this.entityData.set(DATA_STACK, stack.copy(), true);
	}

	public String getOrbitId() {
		return this.entityData.get(DATA_ORBIT_ID);
	}

	private void setOrbitId(String id) {
		this.entityData.set(DATA_ORBIT_ID, id == null ? "" : id);
	}

	public int getLoyalty() {
		return this.entityData.get(DATA_LOYALTY);
	}

	private void setLoyalty(int level) {
		this.entityData.set(DATA_LOYALTY, Math.max(0, level));
	}

	public int getRecallTicks() {
		return this.entityData.get(DATA_RECALL);
	}

	private void setRecallTicks(int ticks) {
		this.entityData.set(DATA_RECALL, Math.max(0, ticks));
	}

	public boolean isOwnedBy(Entity entity) {
		return entity != null && entity.getUUID().equals(this.ownerUUID);
	}

	public @Nullable Player getOwner() {
		if (this.ownerUUID == null || !(this.level() instanceof ServerLevel serverLevel)) {
			return null;
		}
		return serverLevel.getServer().getPlayerList().getPlayer(this.ownerUUID);
	}

	/**
	 * 环绕体的主人 —— 玩家或<b>叼着忠诚飞盘的狼</b>都算。
	 *
	 * <p>玩家放在前面（同一套环绕体两种宿主共用），玩家列表查不到时再按 UUID
	 * 去当前维度找生物。客户端拿不到实体也无所谓：渲染只读同步数据。
	 */
	public @Nullable LivingEntity ownerEntity() {
		if (this.ownerUUID == null || !(this.level() instanceof ServerLevel serverLevel)) {
			return null;
		}
		Player player = serverLevel.getServer().getPlayerList().getPlayer(this.ownerUUID);
		if (player != null) {
			return player;
		}
		Entity found = serverLevel.getEntity(this.ownerUUID);
		return found instanceof LivingEntity living ? living : null;
	}

	/** 收回：先播一个小动画，再消失。物品本体已经在背包里，不需要交还。 */
	public void beginRecall() {
		if (this.recallTicks <= 0) {
			this.recallTicks = RECALL_TICKS;
			this.setRecallTicks(RECALL_TICKS);
			this.setIdleOrbiting(false);
		}
	}

	/** 出生时算一次理想位置（服务端）。 */
	public Vec3 desiredOrbitPosition() {
		LivingEntity owner = this.ownerEntity();
		if (owner == null) {
			return this.position();
		}
		return DiscOrbit.orbitPosition(owner, this.orbitIndex, this.orbitIndex + 1,
				(int) DiscOrbit.orbitClock(owner, owner.isInWater()), this.getLoyalty());
	}

	@Override
	public void tick() {
		super.tick();

		if (this.level().isClientSide()) {
			InterpolationHandler handler = this.getInterpolation();
			if (handler != null) {
				handler.interpolate();
			}
			if (this.getRecallTicks() > 0) {
				this.setRecallTicks(this.getRecallTicks() - 1);
			}
			return;
		}

		if (this.recallTicks > 0) {
			// ★ 收回动作 = 和「攻击后回位」完全一样的飞行：盘子从当前位置飞回主人手边，到了就消失。
			//   不再原地缩小 / 瞬移（玩家要求「收回动作和正常攻击回收一样」）。
			LivingEntity owner = this.ownerEntity();
			boolean arrived = false;
			if (owner != null) {
				Vec3 home = owner.position().add(0.0D, 1.0D, 0.0D);
				Vec3 next = stepToward(this.position(), home, RETURN_SPEED);
				this.setDeltaMovement(next.subtract(this.position()));
				this.setPos(next.x, next.y, next.z);
				arrived = next.distanceToSqr(home) < 0.25D;
			}
			this.recallTicks--;
			this.setRecallTicks(this.recallTicks);
			if (arrived || this.recallTicks <= 0) {
				this.discard();
			}
			return;
		}

		LivingEntity owner = this.ownerEntity();
		if (owner == null || !owner.isAlive()) {
			this.discard();
			return;
		}

		// ★ 玩家要求：主人隐身 / 旁观者时，它跟随的环绕物品也隐身（只影响渲染，不影响攻击逻辑）。
		this.setInvisible(owner.isInvisible() || owner.isSpectator());

		// 背包 / 嘴里 的部署组件没了（收回 / 丢弃 / 被拿走）⇒ 立即消失。
		ItemStack live = DiscOrbit.findStack(owner, this.getOrbitId());
		if (live.isEmpty()) {
			this.discard();
			return;
		}
		// 主人换了维度：这一枚留在原地没有意义，转回「未部署」让他重新放。
		if (owner.level() != this.level()) {
			if (owner instanceof ServerPlayer serverOwner) {
				DiscOrbit.recall(serverOwner, live);
			}
			this.discard();
			return;
		}
		// ★ 玩家跑远 ⇒ 放弃索敌、直接传送回身边环绕（玩家明确要求「传送」，不是慢慢飞回）。
		//   阈值 = 这枚盘自己的当前索敌半径：超过它就说明主人已经把它落在索敌圈之外，
		//   忠诚回位优先于粘滞目标。传送后停半秒索敌，让状态机归零，到期自动恢复。
		double releaseRadius = this.followReleaseRadius(owner, live);
		if (this.distanceToSqr(owner) > releaseRadius * releaseRadius) {
			this.teleportHome(owner);
		}
		// 每 5 刻把耐久 / 附魔同步到渲染副本（耐久条、Jade、外层发光都靠它）。
		if (this.tickCount % 5 == 0) {
			ItemStack copy = live.copy();
			copy.setCount(1);
			if (!DiscOrbit.isDeployed(copy)) {
				copy.set(FullFunnyModDataComponents.ORBIT_DEPLOYED.get(), this.getOrbitId());
			}
			this.setStack(copy);
		}

		// ★ 玩家要求 ①：<b>末影盘在水里无法保持跟随</b> —— 主人（或盘子自己）进水时，
		//   立刻把跟随状态取消（物品收回背包、环绕体消失）。
		if (full_funny.util.EnderDiscTraits.isEnderDisc(live)
				&& (owner.isInWater() || this.isInWater())
				&& owner instanceof net.minecraft.server.level.ServerPlayer serverOwner
				&& full_funny.util.DiscOrbit.recall(serverOwner, live)) {
			return;
		}
		this.tickOrbitMotion(owner, live);
		// ★ 水中环绕已减速：角速度减半由 DiscOrbit.orbitClock 的「半刻累计」实现，
		//   攻击间隔加长由 currentAttackInterval 的 ×1.5 实现；这里不再单独改实际位移。

		// ★ 火焰附加：跟随飞盘飞过篝火时让它复燃（与飞行飞盘同一套判定）。
		//   放在移动之后，用这一刻真正到达的格子；附魔按多重来源取最高等级，
		//   避免渲染副本 / 背包真身 / 手持那一份不一致导致整条特效失效。
		if (this.level() instanceof ServerLevel fireLevel) {
			DiscFireInteraction.onOrbitTick(fireLevel, this.blockPosition(),
					this.fireAspectCarrier(owner, live));
		}

		if (this.attackCooldown > 0) {
			this.attackCooldown--;
		}
		if (this.channelCooldown > 0) {
			this.channelCooldown--;
		}
		if (this.forcedTicks > 0) {
			this.forcedTicks--;
			if (this.forcedTicks <= 0) {
				this.forcedTarget = null;
				this.forcedSourceId = null;
			}
		}
		// ★ 命中后的朝向保持计时（玩家要求：过 0.33 秒后再转向）。
		int hold = this.entityData.get(DATA_AIM_HOLD);
		if (hold > 0) {
			this.entityData.set(DATA_AIM_HOLD, hold - 1);
		}
		this.updateForcedTarget(owner);

		// 被潜行右键取消的目标：死亡 / 走出索敌范围后自动解除抑制（下次又能打它）；
		// 玩家亲手打了它也算「要打它」，立即恢复索敌（修「取消索敌后无法再次索敌」）。
		if (owner instanceof ServerPlayer serverOwner && this.tickCount % 10 == 0) {
			DiscManualTarget.pruneSuppressed(serverOwner);
			DiscManualTarget.releaseIfAttacked(serverOwner);
		}

		// ★ 描边每刻同步（和攻击冷却解耦）：切换目标时描边要立刻消失 / 转移，
		//   不能让玩家等到「10 刻冷却 + 这次冲刺飞完」才看到变化。
		this.syncOutlineTarget(owner, live);

		// 正在冲刺 / 回位时不另起一次索敌：一次攻击 = 一次「飞出去 → 打中 → 飞回来」。
		if (this.attackCooldown <= 0 && !this.isBusy()) {
			this.attackCooldown = this.currentAttackInterval(owner, live);
			this.tryAttack(owner, live);
		}
	}

	/**
	 * 把「当前该描边的那只生物」同步给主人客户端。
	 *
	 * <p>只在与上一次发出去的 id 不同时才发包，避免每刻刷网络流量。
	 * 这是描边<b>唯一</b>的实时来源；{@code tryAttack} 里那次同步只是让出手瞬间立刻生效。
	 */
	private void syncOutlineTarget(LivingEntity owner, ItemStack live) {
		if (!(owner instanceof ServerPlayer serverOwner)) {
			return;
		}
		int wanted = -1;
		LivingEntity current = this.currentOutlineTarget(owner, live);
		if (current != null && current.isAlive() && !current.isRemoved()) {
			wanted = current.getId();
		}
		// ★ 周期性重发（每 40 刻）：客户端会在换维度 / 附近盘列表短暂清空时把
		//   attackTargetId 清成 -1，而服务端这边目标没变就不发新包 —— 描边从此再也不出现。
		//   目标变化时立刻发；没变化也每 2 秒补一发，让客户端总能自己恢复。
		if (wanted == this.lastSyncedOutlineId
				&& this.tickCount - this.lastOutlineSyncTick < 40) {
			return;
		}
		this.lastSyncedOutlineId = wanted;
		this.lastOutlineSyncTick = this.tickCount;
		net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(serverOwner,
				new full_funny.network.DiscAttackTargetMessage(wanted));
	}

	/**
	 * <b>清空这一枚盘记住的所有目标</b>（玩家要求：切换旁观者模式后自动取消所有目标）。
	 *
	 * <p>「锁定的目标」在这枚盘里其实有三份：
	 * <ol>
	 *   <li>{@link #stickyTarget} —— 粘滞目标，攻击和描边共用，是主要的那一份；</li>
	 *   <li>{@link #forcedTarget} —— 隐身 / 威胁触发的临时锁定（带 {@link #forcedTicks} 计时）；</li>
	 *   <li>{@link #lungeTarget} —— 正在冲刺的那只（冲刺状态机有自己的相位，不在这里硬清，
	 *       否则会把 {@code lungeTicks} 和相位错开；已出手的那一次会自然飞完）。</li>
	 * </ol>
	 *
	 * <p>描边必须<b>立刻</b>撤：直接给主人客户端补一条 {@code -1}，
	 * 不依赖下一次 {@link #syncOutlineTarget}（那边「目标没变就不发包」，
	 * 而我们刚把目标清成了 null）。玩家跑远触发的忠诚回位也走这里；
	 * 那一路会先 {@link #endLunge()} 把正在冲刺的目标也清掉。
	 */
	public void clearLockedTarget() {
		this.stickyTarget = null;
		this.forcedTarget = null;
		this.forcedSourceId = null;
		this.forcedTicks = 0;
		if (this.lastSyncedOutlineId == -1) {
			return;
		}
		this.lastSyncedOutlineId = -1;
		this.lastOutlineSyncTick = this.tickCount;
		if (this.getOwner() instanceof ServerPlayer serverOwner) {
			net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(serverOwner,
					new full_funny.network.DiscAttackTargetMessage(-1));
		}
	}

	/**
	 * 当前应该描边的目标。
	 *
	 * <p>冲刺中 ⇒ 描冲刺的那只（正在戳谁就描谁）；
	 * 否则 ⇒ 用 findTarget 实时算一遍，这样「准星移开 / 目标死亡 / 被取消」都会立刻反映到描边上。
	 */
	private @Nullable LivingEntity currentOutlineTarget(LivingEntity owner, ItemStack live) {
		if (this.seekSuspended()) {
			return null;
		}
		if (this.lungeTicks > 0 && this.lungeTarget != null) {
			return this.lungeTarget;
		}
		if (!(this.level() instanceof ServerLevel level)) {
			return null;
		}
		double radius = DiscOrbit.seekRadius(live, this.getLoyalty(), owner.isInWater());
		AABB box = owner.getBoundingBox().inflate(radius);
		// ★ 描边走宽松的 lockTarget：即使目标处在「指示器判空但准星还指着它」的边界，
		//   轮廓也照常亮；攻击判定在 tryAttack 里另用严格的 hittableTarget，两边互不牵连。
		return this.findTarget(level, owner, box, radius, false);
	}


	/** 是否正在冲刺或回位（这两种状态下不开始新的攻击）。 */
	private boolean isBusy() {
		return this.lungeTicks > 0 || this.returnTicks > 0;
	}

	// ------------------------------------------------------------------
	// 渲染用：把「正在戳谁、往哪个方向戳」交给渲染器，让模型真的转过去
	// ------------------------------------------------------------------

	/** 当前冲刺的目标；没在冲刺时为 {@code null}。 */
	/** 客户端读：冲刺序号（每次攻击递增）。 */
	public int getLungeSequence() {
		return this.entityData.get(DATA_LUNGE_SEQ);
	}

	public @Nullable LivingEntity getLungeTarget() {
		int id = this.entityData.get(DATA_LUNGE_TARGET);
		if (id < 0) {
			return null;
		}
		Entity found = this.level().getEntity(id);
		return found instanceof LivingEntity living ? living : null;
	}

	/** 是否处于三叉戟的冲刺阶段（抬头 / 突刺 / 激流），渲染时据此加大朝目标的角度。 */
	public boolean isTridentDashing() {
		return this.lungeTicks > 0
				&& (this.lungePhase == PHASE_TRIDENT_WINDUP
						|| this.lungePhase == PHASE_TRIDENT_DASH
						|| this.lungePhase == PHASE_TRIDENT_RIPTIDE);
	}

	/**
	 * 是否处于三叉戟的<b>后移蓄力</b>阶段。
	 *
	 * <p>★ 这一阶段的速度方向是<b>背离目标</b>的（蓄力时往后退）。渲染如果照旧「叉尖顺着速度」，
	 * 就会变成<b>杆子尾部朝向生物</b>撞过去 —— 玩家反馈的方向错误正是这个。
	 * 渲染器据此改成「叉尖指向目标」，与最初规格「面向生物先后移再突刺」一致。
	 */
	public boolean isTridentWindup() {
		return this.lungeTicks > 0 && this.lungePhase == PHASE_TRIDENT_WINDUP;
	}

	/** 结束这次冲刺，进入回位。 */
	private void endLunge() {
		this.lungeTarget = null;
		this.lungeTicks = 0;
		// 冲刺结束就丢掉朝向目标。
		// 唯一的「不转向」来源是 DATA_AIM_HOLD 的固定 0.33 秒停顿
		// （玩家明确：无论目标死活都一样，且停顿结束后不再保持朝向）。
		this.entityData.set(DATA_LUNGE_TARGET, -1);
		this.lungePhase = PHASE_DIRECT;
		this.riseTicks = 0;
		this.riptideRemaining = 0.0D;
		this.returnTicks = RETURN_TICKS;
	}

	/** 头顶 {@link #RISE_HEADROOM} 格内有没有挡路的实心方块（没有 = 还能往上爬）。 */
	private boolean hasRiseHeadroom() {
		Vec3 here = this.position();
		Vec3 above = here.add(0.0D, RISE_HEADROOM, 0.0D);
		return this.level().clipIncludingBorder(new ClipContext(here, above,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this)).getType() == HitResult.Type.MISS;
	}

	/** 朝目标点按最大步长前进（避免每刻瞬移）。 */
	private static Vec3 stepToward(Vec3 from, Vec3 to, double maxStep) {
		Vec3 delta = to.subtract(from);
		double length = delta.length();
		if (length <= maxStep || length < 1.0E-6D) {
			return to;
		}
		return from.add(delta.scale(maxStep / length));
	}

	/**
	 * 让实体自身的 xRot / yRot 指向 {@code to}（用于渲染成「投掷三叉戟」的姿态）。
	 *
	 * <p>原版 {@code ThrownTridentRenderer} 直接读 {@code entity.getXRot()/getYRot()}，
	 * 所以只要把这两个角度设对，渲染出来就和扔出去的三叉戟一模一样。
	 */
	/**
	 * 计算「从飞盘指向目标」进入目标碰撞箱时穿过的那个判定面的外法线。
	 *
	 * @return 该面的法线单位向量；无法判定时返回 {@code null}
	 */
	private net.minecraft.world.phys.Vec3 computeContactNormal(LivingEntity target) {
		net.minecraft.world.phys.AABB box = target.getBoundingBox();
		Vec3 p = this.position();
		double dx = box.getCenter().x - p.x;
		double dy = box.getCenter().y - p.y;
		double dz = box.getCenter().z - p.z;

		// 已在箱内（贴脸）：按最大分量挑最接近的面
		if (box.contains(p)) {
			double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
			if (ax >= ay && ax >= az) {
				return new Vec3(Math.signum(dx) == 0 ? 1.0D : Math.signum(dx), 0.0D, 0.0D);
			}
			if (ay >= az) {
				return new Vec3(0.0D, Math.signum(dy) == 0 ? 1.0D : Math.signum(dy), 0.0D);
			}
			return new Vec3(0.0D, 0.0D, Math.signum(dz) == 0 ? 1.0D : Math.signum(dz));
		}

		// 分别求三个轴上的进入比例 t，取最大者（最后穿过的面）
		double bestT = Double.NEGATIVE_INFINITY;
		Vec3 bestNormal = null;

		// X 轴
		if (dx != 0.0D) {
			double faceX = dx > 0 ? box.minX : box.maxX;
			double t = (faceX - p.x) / dx;
			if (t > bestT) {
				bestT = t;
				bestNormal = new Vec3(dx > 0 ? -1.0D : 1.0D, 0.0D, 0.0D);
			}
		}
		// Y 轴
		if (dy != 0.0D) {
			double faceY = dy > 0 ? box.minY : box.maxY;
			double t = (faceY - p.y) / dy;
			if (t > bestT) {
				bestT = t;
				bestNormal = new Vec3(0.0D, dy > 0 ? -1.0D : 1.0D, 0.0D);
			}
		}
		// Z 轴
		if (dz != 0.0D) {
			double faceZ = dz > 0 ? box.minZ : box.maxZ;
			double t = (faceZ - p.z) / dz;
			if (t > bestT) {
				bestT = t;
				bestNormal = new Vec3(0.0D, 0.0D, dz > 0 ? -1.0D : 1.0D);
			}
		}
		return bestNormal;
	}

	/**
	 * 把法线编码成 {@link #DATA_CONTACT_FACE} 的 byte。
	 *
	 * @return 0..5 对应 ±X/±Y/±Z；无法编码返回 -1
	 */
	private static byte encodeNormal(@Nullable Vec3 n) {
		if (n == null) {
			return (byte) -1;
		}
		if (Math.abs(n.x) > 0.5D) {
			return (byte) (n.x > 0 ? 0 : 1);
		}
		if (Math.abs(n.y) > 0.5D) {
			return (byte) (n.y > 0 ? 2 : 3);
		}
		if (Math.abs(n.z) > 0.5D) {
			return (byte) (n.z > 0 ? 4 : 5);
		}
		return (byte) -1;
	}

	/** 客户端读：朝向保持剩余刻数（> 0 时冻结朝向）。 */
	public int getAimHoldTicks() {
		return this.entityData.get(DATA_AIM_HOLD);
	}

	/** 客户端读：接触面编码（-1 = 未定）。 */
	public byte getContactFace() {
		return this.entityData.get(DATA_CONTACT_FACE);
	}

	private void faceToward(Vec3 to) {
		Vec3 from = this.position();
		Vec3 delta = to.subtract(from);
		double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
		if (horizontal < 1.0E-6D && Math.abs(delta.y) < 1.0E-6D) {
			return;
		}
		// Minecraft 的 yRot：0 = 朝 +Z，90 = 朝 -X
		float yaw = (float) (Math.toDegrees(Math.atan2(-delta.x, delta.z)));
		// xRot：正值 = 朝下
		float pitch = (float) Math.toDegrees(Math.atan2(-delta.y, Math.max(horizontal, 1.0E-6D)));
		this.setYRot(yaw);
		this.setXRot(pitch);
	}

	private void tickOrbitMotion(LivingEntity owner, ItemStack stack) {
		// ★ 角度槽位每刻按「现存环绕体」重新排：靠 id 排序取自己的序号，
		//   这样中途收回 / 打碎一枚之后，剩下的会重新均分一圈，不会两枚叠在一起。
		java.util.List<OrbitingDiscEntity> peers = this.level().getEntitiesOfClass(OrbitingDiscEntity.class,
				owner.getBoundingBox().inflate(96.0D), entity -> entity.isOwnedBy(owner));
		peers.sort(java.util.Comparator.comparingInt(Entity::getId));
		int index = Math.max(0, peers.indexOf(this));
		int count = Math.max(1, peers.size());
		// ★ 用全体环绕体共用的相位钟（而不是 this.tickCount）：复制出来的多枚出生时刻不同，
		//   各用各的 tickCount 会让相位错开、不排成一圈。水中翻倍已由 orbitClock 内部累计实现。
		int motionTick = (int) DiscOrbit.orbitClock(owner, owner.isInWater());
		Vec3 orbitTarget = DiscOrbit.orbitPosition(owner, index, count, motionTick, this.getLoyalty());
		// 盾牌弹射：沿被弹开的方向外推一段，随后线性收回。
		if (this.bounceTicks > 0) {
			double fade = this.bounceTicks / (double) BOUNCE_TICKS;
			orbitTarget = orbitTarget.add(this.bounceVec.scale(fade));
			this.bounceTicks--;
		}

		Vec3 from = this.position();
		Vec3 aim;
		double speed;
		// 客户端渲染补偿只在该 tick 走「正常环绕」分支时开启；冲刺 / 回位 / 收回
		// 都保留原动画，不被「贴住玩家」的补偿拉扯。
		boolean followingIdle = false;

		if (this.returnTicks > 0) {
			// ---- 回位：命中后滑回自己的环绕槽位 ----
			this.returnTicks--;
			aim = orbitTarget;
			speed = RETURN_SPEED;
		} else if (this.lungeTicks > 0) {
			// ---- 冲刺：盘子整枚飞向生物，接触了才算打中 ----
			LivingEntity target = this.lungeTarget;
			if (target == null || !target.isAlive() || target.isRemoved()) {
				this.endLunge();
				aim = orbitTarget;
				speed = RETURN_SPEED;
			} else {
				Vec3 focus = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);

				if (this.isTrident()) {
					// ★★ 玩家要求：三叉戟的【移动方向 = 速度矢量方向 = 模型叉头朝向】始终同步。
					//   所以实体朝向只由「这一刻实际要飞的方向」决定 —— 蓄力时转向目标，
					//   冲刺 / 激流时沿锁定的直行方向。剪影管线也用实体 xRot/yRot 画模型，
					//   这样本体、描边、叉头三者朝向完全一致。
					Vec3 heading = this.lungePhase == PHASE_TRIDENT_WINDUP
							? focus.subtract(from) : this.riptideDirection;
					if (heading.lengthSqr() > 1.0E-6D) {
						this.faceToward(from.add(heading));
					}
					// ★ 接触面法线：叉子必须垂直于被戳中的判定面（玩家要求）。
					this.entityData.set(DATA_CONTACT_FACE, encodeNormal(this.computeContactNormal(target)));
					// ================= 三叉戟专属寻路：原地转向蓄力 → 直线突刺 →（激流）长冲刺 =================
					if (this.lungePhase == PHASE_TRIDENT_WINDUP) {
						// ① 原地转向蓄力：只把叉头/身体对准目标，<b>不后移</b>。
						//    ★ 原来的「后移蓄力」让速度朝后、叉头朝前，方向永远对不上，
						//      也是「杆尾撞生物」的根源。改成原地转向后：蓄力期速度≈0、
						//      叉头朝目标；蓄满即沿这个朝向直线冲出去。
						if (++this.riseTicks >= TRIDENT_WINDUP_TICKS) {
							Vec3 dash = focus.subtract(from);
							this.riptideDirection = dash.lengthSqr() > 1.0E-6D
									? dash.normalize() : new Vec3(0.0D, -1.0D, 0.0D);
							this.lungePhase = PHASE_TRIDENT_DASH;
							this.riseTicks = 0;
							aim = from.add(this.riptideDirection.scale(TRIDENT_DASH_SPEED));
							speed = TRIDENT_DASH_SPEED;
						} else {
							// 原地蓄力：位置不动（速度 0），只转向；渲染侧按 windup 目标方向摆叉头。
							aim = from;
							speed = 0.0D;
						}
					} else if (this.lungePhase == PHASE_TRIDENT_RIPTIDE) {
						// ③ 激流长冲刺：沿锁定方向一直冲，直到距离耗尽（不是命中即回）。
						double step = Math.min(TRIDENT_DASH_SPEED, this.riptideRemaining);
						this.riptideRemaining -= step;
						aim = from.add(this.riptideDirection.scale(step));
						speed = TRIDENT_DASH_SPEED;
						if (this.riptideRemaining <= 0.0D) {
							this.endLunge();
						}
					} else {
						// ② 高速突刺：<b>直线</b>扎向目标，接触了才算命中。
						if (from.distanceTo(focus) <= TRIDENT_HIT_DISTANCE) {
							boolean keepLunge = false;
							if (this.level() instanceof ServerLevel serverLevel) {
								keepLunge = this.attack(serverLevel, owner, stack, target);
							}
							if (keepLunge && this.lungePhase == PHASE_TRIDENT_RIPTIDE) {
								// 激流命中：attack 里已经装填好方向与距离，继续长冲刺。
								aim = from.add(this.riptideDirection.scale(TRIDENT_DASH_SPEED));
								speed = TRIDENT_DASH_SPEED;
							} else {
								this.endLunge();
								aim = orbitTarget;
								speed = RETURN_SPEED;
							}
						} else if (++this.lungeTicks > TRIDENT_DASH_TIMEOUT) {
							this.endLunge();
							aim = orbitTarget;
							speed = RETURN_SPEED;
						} else {
							// ★ 沿蓄力结束时锁定的叉头方向直行 —— 不逐刻 aim=focus 追踪，
							//   追踪会拐弯，让「速度方向 / 叉头朝向 / 实体朝向」三者脱节。
							aim = from.add(this.riptideDirection.scale(TRIDENT_DASH_SPEED));
							speed = TRIDENT_DASH_SPEED;
						}
					}
				} else {
					// ================= 重盘（升腾下砸）/ 普通飞盘（直冲）原有寻路 =================
					boolean rising = false;
					Vec3 riseAim = Vec3.ZERO;
					// ★ 只在 PHASE_RISE 里判断，<b>不再</b>附带「离得远」的条件：
					//   以前贴脸的目标会因为 from 已经在命中距离内而直接跳过整段上升，
					//   于是「上升高度过小、砸下来没有落差」——就是玩家说的老问题。
					if (this.lungePhase == PHASE_RISE) {
						double hoverY = target.getY() + target.getBbHeight() + SMASH_HOVER_HEIGHT
								+ this.smashHoverBonus;
						double horizontal = Math.hypot(from.x - target.getX(), from.z - target.getZ());
						boolean overhead = horizontal <= SMASH_DROP_RADIUS && from.y >= hoverY - 0.4D;
						// 头顶被方块挡住（山洞 / 屋内）：不再硬顶，就从现在的高度砸下去 ——
						// 否则盘子会直接穿进天花板里再冒出来。
						boolean blocked = !this.hasRiseHeadroom();
						if (overhead || blocked || ++this.riseTicks > RISE_TIMEOUT) {
							this.lungePhase = PHASE_SLAM;
						} else {
							// 水平优先：目标点水平落在目标正上方，竖直只允许「爬」上去。
							// 风爆段爬得更快：被气浪掀上去不该像电梯一样慢悠悠升 8 格。
							double climbStep = this.windBursts > 0 ? WIND_BURST_CLIMB_RISE : HEAVY_CLIMB_RISE;
							double climb = Mth.clamp(hoverY - from.y, -climbStep, climbStep);
							riseAim = new Vec3(target.getX(), from.y + climb, target.getZ());
							rising = true;
						}
					}

					if (rising) {
						aim = riseAim;
						speed = LUNGE_SPEED;
						this.lungeTicks++;
					} else if (from.distanceTo(focus) <= LUNGE_HIT_DISTANCE) {
						// 这一刻才算命中（伤害 / 附魔 / 耐久都在 attack 里结算）
						boolean keepLunge = false;
						if (this.level() instanceof ServerLevel serverLevel) {
							keepLunge = this.attack(serverLevel, owner, stack, target);
						}
						if (keepLunge) {
							// 风爆把盘子掀上去了：留在冲刺状态，下一 tick 从头开始爬升。
							aim = focus;
							speed = LUNGE_SPEED;
						} else {
							this.endLunge();
							aim = orbitTarget;
							speed = RETURN_SPEED;
						}
					} else if (++this.lungeTicks > LUNGE_TIMEOUT) {
						this.endLunge();
						aim = orbitTarget;
						speed = RETURN_SPEED;
					} else {
						aim = focus;
						// 下砸阶段用俯冲速度（和扔出去的重盘一致），砸下来才有重量感
						speed = this.lungePhase == PHASE_SLAM ? HEAVY_DIVE_SPEED : LUNGE_SPEED;
					}
				}
			}
		} else {
			// ---- 正常环绕 ----
			aim = orbitTarget;
			speed = ORBIT_SPEED;
			followingIdle = true;
		}

		Vec3 next = stepToward(from, aim, speed);
		this.setDeltaMovement(next.subtract(from));
		this.setPos(next.x, next.y, next.z);
		this.setIdleOrbiting(followingIdle && !this.isTrident());
		if (this.lungeTicks > 0) {
			// 记录这一趟冲刺的顶点：命中时据此结算「摔落高度」
			this.lungeApexY = Math.max(this.lungeApexY, next.y);
		}
		Vec3 delta = next.subtract(from);
		// ★★ 三叉戟：把「叉尖应指的方向」作为权威同步给客户端（根治「杆子飞行方向
		//    与叉头相反」的反向量 bug —— 客户端用 x-xOld 猜速度在插值 / 回位时会反向）。
		//    · 冲刺 / 蓄力 / 回位中：用本刻<b>真实位移</b>方向；原地蓄力位移≈0 时用锁定方向；
		//    · 待命环绕：保持竖起（玩家另定的待命姿态），不用轨道切线。
		if (this.isTrident()) {
			if (this.lungeTicks > 0 || this.returnTicks > 0) {
				Vec3 heading = delta.lengthSqr() > 1.0E-8D ? delta : this.riptideDirection;
				if (heading.lengthSqr() <= 1.0E-8D && this.lungeTarget != null) {
					heading = this.lungeTarget.position().add(0.0D, this.lungeTarget.getBbHeight() * 0.5D, 0.0D)
							.subtract(from);
				}
				if (heading.lengthSqr() > 1.0E-8D) {
					this.setHeading(heading);
				}
			} else {
				this.setHeading(new Vec3(0.0D, 1.0D, 0.0D));
			}
		}
		// 三叉戟冲刺时朝向已由上面的 faceToward(heading) 按飞行方向设好 ——
		// 这里若再按 delta 覆写一遍（且公式不同），会让实体朝向与实际叉头方向错开。
		boolean tridentLunging = this.isTrident() && this.lungeTicks > 0;
		if (!tridentLunging && delta.lengthSqr() > 1.0E-6D) {
			float yaw = (float) (Math.atan2(delta.z, delta.x) * (180.0D / Math.PI)) - 90.0F;
			this.setYRot(yaw);
			this.setYHeadRot(yaw);
		}
	}

	/**
	 * 玩家攻击隐身生物 ⇒ 锁定 {@code 1.5 + 0.5n} 秒。
	 *
	 * <p>（原先还有一条「隐身生物攻击主人 ⇒ 一直锁定」，
	 * 已随「敌意驱动索敌」一起删除，见 {@code findTarget} 的分支 1。）
	 */
	private void updateForcedTarget(LivingEntity owner) {
		// ★ 与 findTarget 同一个闸门起点：本方法每 tick 可能先于 findTarget 跑，
		//   不在这里固定的话第一 tick 会绕过「部署前的攻击不算」这条规则。
		this.noteSeekStart(owner);
		// ★ LOOK（我观看）模式不做「主动攻击」索敌：连隐身目标的强制锁定也不建立，
		//   否则视线移开之后飞盘还会继续追那只隐身怪（玩家要求：不看即取消）。
		if (FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.LOOK) {
			return;
		}
		if (owner instanceof ServerPlayer serverPlayer) {
			// ★ 带时效：只有「刚刚」打过的隐身怪才建立强制锁定，
			//   否则很久以前打过一次会让飞盘永久追着那只隐身怪（见 OwnerRecentAttack）。
			LivingEntity last = OwnerRecentAttack.attackedAfter(serverPlayer, this.seekStartOwnerTick);
			if (last != null && last.isAlive() && last.isInvisible()
					&& !last.getUUID().equals(this.forcedSourceId)
					&& last.distanceToSqr(owner) <= 64.0D * 64.0D) {
				// 只在「换了一只新的隐身目标」时重新计时：同一只不会每刻把锁定时间刷满。
				this.forcedSourceId = last.getUUID();
				this.forcedTarget = last;
				this.forcedTicks = 20 * (int) (1.5D + 0.5D * this.getLoyalty());
			}
		}
	}

	// ------------------------------------------------------------------
	// 索敌与攻击
	// ------------------------------------------------------------------

	/**
	 * 选定目标后<b>起飞冲刺</b>，而不是隔着空气直接扣血。
	 *
	 * <p>玩家要求「攻击生物是圆盘飞向生物」：这里的 tryAttack 只负责「选中谁」，
	 * 真正把盘子朝目标推过去是 {@link #tickOrbitMotion} 的冲刺相位，
	 * 接触（{@link #LUNGE_HIT_DISTANCE} 格内）才调用 {@link #attack} 结算伤害。
	 */
	private void tryAttack(LivingEntity owner, ItemStack stack) {
		if (!(this.level() instanceof ServerLevel level)) {
			return;
		}
		// ★ 玩家要求：主人切旁观者模式 ⇒ 取消所有目标、不再出手。
		//   索敌那几条链里只有「准星 / 点名」看过 isSpectator，TARGET_ME、威胁表这些
		//   仍可能捞到人；在唯一出手口上再挡一道，观察状态绝不会隔空打人。
		if (owner.isSpectator()) {
			this.clearLockedTarget();
			return;
		}
		if (this.isBusy()) {
			return;
		}
		double radius = DiscOrbit.seekRadius(stack, this.getLoyalty(), owner.isInWater());
		AABB box = owner.getBoundingBox().inflate(radius);
		// ★ 攻击判定必须与 HUD 指示器同口径（空盘不越距打）；描边另走宽松判定。
		LivingEntity target = this.findTarget(level, owner, box, radius, true);
		if (target == null) {
			return;
		}
		// ★ 出手瞬间立刻同步一次描边（不等下一帧的 syncOutlineTarget），
		//   不管目标来自「我观看」「被攻击」「主动攻击」还是「右键点名」。
		if (owner instanceof ServerPlayer serverOwner) {
			this.lastSyncedOutlineId = target.getId();
			this.lastOutlineSyncTick = this.tickCount;
			net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(serverOwner,
					new full_funny.network.DiscAttackTargetMessage(target.getId()));
		}
		// ★★ 玩家要求：末影飞盘（跟随形态）<b>不飞向生物</b> —— 直接在目标所在位置
		//   爆开末影珍珠的传送粒子，伤害当场结算；盘子本体留在环绕轨道上。
		//   所以这里<b>不</b>进冲刺状态（不设 lungeTarget / lungeTicks / 相位），
		//   冷却到点下一轮再「隔空」打一下即可。
		if (full_funny.util.EnderDiscTraits.isEnderDisc(stack)) {
			this.enderTeleportStrike(level, owner, stack, target);
			return;
		}
		this.lungeTarget = target;
		this.lungeTicks = 1;
		// ★ 同步给客户端（渲染要用）
		this.entityData.set(DATA_LUNGE_TARGET, target.getId());
		// ★ 序号 +1：告诉客户端「这是新的一次攻击」，让它重新朝目标转
		this.entityData.set(DATA_LUNGE_SEQ, this.entityData.get(DATA_LUNGE_SEQ) + 1);
		this.returnTicks = 0;
		this.riseTicks = 0;
		this.lungeApexY = this.getY();
		this.windBursts = 0;
		this.smashHoverBonus = 0.0D;
		this.riptideRemaining = 0.0D;
		this.riptideDirection = Vec3.ZERO;
		// ★ 三套寻路完全分开：
		//   三叉戟 = 后移蓄力 → 突刺（→ 激流长冲刺）；重盘 = 升到头顶再砸；普通飞盘 = 直冲。
		if (this.isTrident()) {
			this.lungePhase = PHASE_TRIDENT_WINDUP;
		} else {
			boolean heavy = HeavyDiscReference.isHeavyDisc(stack);
			this.lungePhase = heavy ? PHASE_RISE : PHASE_DIRECT;
		}
	}

	/**
	 * <b>末影飞盘的跟随攻击：不冲刺，粒子传送 + 当场结算。</b>
	 *
	 * <p>玩家要求：「末影飞盘不再飞往生物，而是在其位置生成末影珍珠传送时的粒子，
	 * 然后直接出伤害」。这与它「扔出去时跳过飞行、只提供结果」的设定同源，
	 * 所以跟随形态也照搬同一套观感：
	 * <ol>
	 *   <li>盘子当前位置炸一簇传送粒子 —— 「这枚盘闪走了」；</li>
	 *   <li>沿盘子到<b>模拟撞击点</b>的直线铺一串稀疏粒子 —— 看得出是谁打谁；</li>
	 *   <li>在<b>模拟撞击点</b>撒浓粒子 —— 这个点与正常跟随盘冲到目标
	 *       {@value #LUNGE_HIT_DISTANCE} 格内才判定命中的位置一致，而不是目标包围盒中心；</li>
	 *   <li>直接调 {@link #attack} 结算伤害 / 附魔 / 特效 / 耐久。</li>
	 * </ol>
	 *
	 * <p>因为全程没有位移，{@code lungePhase} / {@code lungeApexY} 都不参与 ——
	 * 末影盘不是重盘，本来也吃不到下砸加成，不会有副作用。
	 */
	private void enderTeleportStrike(ServerLevel level, LivingEntity owner, ItemStack stack, LivingEntity target) {
		Vec3 from = this.position();
		Vec3 focus = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
		// ★ 模拟撞击点：正常跟随盘是「飞盘位置距目标中心 ≤ LUNGE_HIT_DISTANCE 才算命中」，
		//   命中时粒子应当出现在飞盘那一侧的表面，而不是目标包围盒中心。末影盘不真的飞，
		//   所以沿 from→focus 推进到离中心恰好 LUNGE_HIT_DISTANCE 的位置，模拟同一次撞击。
		Vec3 delta = focus.subtract(from);
		double span = delta.length();
		Vec3 impact = span <= LUNGE_HIT_DISTANCE
				? from
				: from.add(delta.scale((span - LUNGE_HIT_DISTANCE) / span));
		// ① 出手点：盘子「原地消失」
		spawnPortalBurst(level, from, 10, 0.22D);
		// ② 传送轨迹：每 0.75 格一小簇（稀疏，不糊屏）；终点是撞击点而非目标中心
		if (span > LUNGE_HIT_DISTANCE + 1.0E-3D) {
			for (double walked = 0.75D; walked <= span - LUNGE_HIT_DISTANCE; walked += 0.75D) {
				Vec3 at = from.add(delta.scale(walked / span));
				spawnPortalBurst(level, at, 2, 0.10D);
			}
		}
		// ③ 撞击点：浓一簇 + 沿目标身高但横向锁在撞击点，像从飞盘那一侧被传送撞上
		spawnPortalBurst(level, impact, 18, 0.38D);
		double height = Math.max(0.5D, target.getBbHeight());
		for (double dy = 0.25D; dy < height; dy += 0.45D) {
			spawnPortalBurst(level, new Vec3(impact.x, impact.y + dy, impact.z), 6, 0.24D);
		}
		// ④ 伤害当场结算（没有冲刺，所以不需要 endLunge / 回位）
		this.attack(level, owner, stack, target);
	}

	/** 在一点撒一簇末影珍珠传送粒子（{@link ParticleTypes#PORTAL}）。 */
	private static void spawnPortalBurst(ServerLevel level, Vec3 at, int count, double spread) {
		level.sendParticles(ParticleTypes.PORTAL, at.x, at.y, at.z, count, spread, spread, spread, 0.2D);
	}

	/**
	 * 目标粘滞包装：优先沿用已锁定的目标；只有玩家取消 / 死亡 / 主动切换才更换。
	 *
	 * <p>真正的优先级计算全在 {@link #findTargetFresh}，这里只负责「记住」与「保留」。
	 * 攻击与描边都走这个包装，所以两者看到的目标始终一致。
	 *
	 * <p><b>主动切换</b>共三种（都是玩家的明确意图，不受被动丢失规则约束）：
	 * LOOK 看另一只、非 LOOK 点名另一只、非 LOOK <b>亲手打了另一只</b>（第三种见方法内）。
	 * 视线移开 / 进水 / 隐身 / 目标超出索敌半径这类被动条件照旧不丢目标；
	 * <b>唯一例外</b>是盘子离主人超过它自己的索敌半径（见 tick 里的超距传送回位）。
	 */
	private @Nullable LivingEntity findTarget(ServerLevel level, LivingEntity owner, AABB box, double radius,
			boolean strictLook) {
		// ★ 传送回位后的短暂停索敌：攻击(tryAttack) 与描边(currentOutlineTarget) 都走这里，
		//   一处拦截即可同时停掉两路，到期自动恢复（见 seekResumeTick）。
		if (this.seekSuspended()) {
			return null;
		}
		java.util.function.Predicate<LivingEntity> suppressed = candidate ->
				owner instanceof ServerPlayer sp && DiscManualTarget.isSuppressed(sp, candidate);

		LivingEntity sticky = this.stickyTarget;
		if (sticky != null && (!sticky.isAlive() || sticky.isRemoved() || suppressed.test(sticky))) {
			// 仅有的两种被动解除：目标没了 / 玩家主动取消那只。
			this.stickyTarget = null;
			sticky = null;
		}
		if (sticky != null && owner instanceof ServerPlayer serverOwner) {
			// 第三种解除：玩家明确切换到另一只（LOOK 看另一只 / 非 LOOK 点名另一只）。
			// 切换判定用宽松准星，玩家「看着谁」就是想切谁，不受攻击严格距离影响。
			boolean lookMode = FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.LOOK;
			LivingEntity explicit = lookMode
					? DiscTargeting.lockTarget(serverOwner, radius)
					: DiscManualTarget.resolve(serverOwner);
			if (lookMode && explicit == null) {
				// ★ 玩家要求：LOOK（我观看）模式下视线移开、不再看任何生物 ⇒ 取消锁定。
				//   非 LOOK 模式仍保持粘滞（点名目标不会因为「没看着」而丢）。
				this.stickyTarget = null;
				sticky = null;
			} else if (explicit != null && explicit != sticky && this.isValidTarget(explicit, owner)
					&& !suppressed.test(explicit)) {
				this.stickyTarget = sticky = explicit;
			}
			// ★ 第四种解除：玩家亲手打了另一只（仅 CLICK / TARGET_ME，LOOK 只认准星）。
			//   玩家报的 bug：打 A 锁定后、趁 A 没死打 B，目标却不转移。根因是「主人主动
			//   攻击」的判定只在 findTargetFresh 分支 2，而粘滞目标还活着时上面会直接
			//   return sticky，那个分支永远轮不到。这里把「刚打了另一只」补成一条主动
			//   切换：它和「点名另一只」同属玩家的明确意图，不该被粘滞挡住；视线移开 /
			//   进水 / 隐身这类被动条件则照旧不丢。带时效 + 部署闸门（见 OwnerRecentAttack），
			//   优先口径与 findTargetFresh 一致（主动攻击 > 点名 > 威胁）。
			if (sticky != null && !lookMode) {
				LivingEntity attacked = OwnerRecentAttack.attackedAfter(serverOwner, this.seekStartOwnerTick);
				if (attacked != null && attacked != sticky && this.isValidTarget(attacked, owner)
						&& attacked.distanceToSqr(owner) <= radius * radius && !suppressed.test(attacked)
						&& (!attacked.isInvisible() || this.forcedTarget == attacked)) {
					this.stickyTarget = sticky = attacked;
				}
			}
		}
		if (sticky != null) {
			return sticky;
		}
		// ★ 新部署的盘直接继承玩家<b>已有</b>的手动标记（玩家报的 bug：
		//   先标一只、再放第二枚忠诚盘，第二枚不认这个标记，必须重新标一次才打）。
		//   这里只认「玩家点过名」这一条，不继承别的盘的自动索敌结果，避免捡到部署前的旧战绩。
		if (owner instanceof ServerPlayer markedOwner) {
			LivingEntity marked = DiscManualTarget.resolve(markedOwner);
			if (marked != null && this.isValidTarget(marked, owner) && !suppressed.test(marked)) {
				this.stickyTarget = sticky = marked;
				return sticky;
			}
		}

		LivingEntity found = this.findTargetFresh(level, owner, box, radius, strictLook);
		this.stickyTarget = found;
		return found;
	}

	/**
	 * @param strictLook LOOK 模式是否用与 HUD 指示器同口径的严格判定（攻击=true，描边=false）
	 */
	private @Nullable LivingEntity findTargetFresh(ServerLevel level, LivingEntity owner, AABB box, double radius,
			boolean strictLook) {
		// ★ 记下「这枚盘从这一刻开始参与索敌」：部署<b>之前</b>主人打过的怪一律不算
		//   「主动攻击」（玩家要求：砍完怪立刻放盘，盘不该冲向那只旧怪，也不许用等待规避）。
		this.noteSeekStart(owner);
		// ★ 被玩家潜行右键「取消」的目标：所有优先级分支一律跳过（用户要求四种来源都可取消）。
		final @Nullable ServerPlayer serverOwner = owner instanceof ServerPlayer sp ? sp : null;
		java.util.function.Predicate<LivingEntity> suppressed = candidate ->
				serverOwner != null && DiscManualTarget.isSuppressed(serverOwner, candidate);

		// ★ 玩家要求：LOOK（我观看）模式<b>只认准星</b>。
		//   不做「主人主动攻击的生物 / 伤害过主人的生物」这两条索敌 —— 视线一移开就已经
		//   丢失目标，再靠挨打 / 打人把目标捡回来反而会把玩家的视线指令顶掉。
		//   取消索敌同理不需要（见 DiscTargetClient：LOOK 模式不接管潜行右键）。
		final boolean lookMode = FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.LOOK;

		// ★ 玩家要求：「目标到水里自动丢失目标」。
		//   一旦进水就清掉强制锁定与玩家点名，让下面所有分支都拿不到它 ——
		//   否则会留在「强制锁定」里继续追，玩家点了取消也甩不掉。
		//   三叉戟是水下武器，它可以继续打水下的目标，所以只在<b>非三叉戟</b>时清。
		//   注意不要动玩家点名的全局记录 —— 那会影响三叉戟；这里只让飞盘自己放弃。
		if (!this.isTrident()) {
			if (this.forcedTarget != null && DiscOrbit.isUnderwaterTarget(this.forcedTarget)) {
				this.forcedTarget = null;
				this.forcedTicks = 0;
			}
		}

		// 0. 强制锁定（隐身规则）：目标还活着、没走出范围就一直是第一优先。
		//    LOOK 模式不启用：它属于「主人主动攻击」这条来源，而 LOOK 只认准星。
		if (!lookMode && this.forcedTarget != null && this.forcedTarget.isAlive()
				&& this.forcedTarget.distanceToSqr(owner) <= radius * radius
				&& !suppressed.test(this.forcedTarget)) {
			return this.forcedTarget;
		}

		// 0.5 <b>生物主人自己的攻击目标</b>（叼着忠诚飞盘的狼）：
		//     狼盯上谁，环绕的盘子就打谁 —— 这是「跟随狼」的攻击来源。
		if (owner instanceof Mob mob && mob.getTarget() instanceof LivingEntity mobTarget
				&& this.isValidTarget(mobTarget, owner)
				&& mobTarget.distanceToSqr(owner) <= radius * radius
				&& !suppressed.test(mobTarget)) {
			return mobTarget;
		}

		// 0.7 <b>玩家手动点名 / 重新点名</b>的对象（右键、左键）。
		//     ★ 只有在 TARGET_ME 里需要提前：那个模式下面还有一条「谁在打我」的自动判定，
		//       会把玩家刚点名的那只顶掉；玩家明确的指令必须优先于自动判定。
		//       CLICK 模式仍然按原优先级放在第 3 档（玩家主动打的怪优先）。
		if (!lookMode && owner instanceof ServerPlayer pointedOwner
				&& FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.TARGET_ME) {
			LivingEntity pointed = DiscManualTarget.resolve(pointedOwner);
			if (pointed != null && this.isValidTarget(pointed, owner) && !suppressed.test(pointed)) {
				return pointed;
			}
		}

		// 1. 「对我索敌」（可配置，默认关）：攻击正以主人为攻击目标的生物。
		//    玩家要求新增这一项作为索敌方式之一；只有配置选了 TARGET_ME 才启用。
		//    其余模式仍保持「不读任何生物的仇恨 / 攻击目标」的旧规则。
		if (owner instanceof ServerPlayer seeker
				&& FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.TARGET_ME) {
			LivingEntity hostile = DiscTargeting.targetingOwner(seeker, radius);
			if (hostile != null && this.isValidTarget(hostile, owner) && !suppressed.test(hostile)) {
				return hostile;
			}
		}

		// 2. 主人主动攻击的生物（最近一次被主人打过的；隐身也可以，属于「主动攻击」）。
		//    ★ LOOK 模式不做这条（玩家要求：不看它就等于取消索敌）。
		//    ★ 必须带时效：原版 lastHurtMob 是永久的，玩家很久以前拿剑砍过的怪会让
		//      刚放出来的第一枚跟随盘直接冲向它（玩家报的 bug）。见 OwnerRecentAttack。
		LivingEntity lastAttacked = !lookMode
				? OwnerRecentAttack.attackedAfter(owner, this.seekStartOwnerTick)
				: null;
		if (lastAttacked != null && this.isValidTarget(lastAttacked, owner)
				&& lastAttacked.distanceToSqr(owner) <= radius * radius && !suppressed.test(lastAttacked)) {
			if (!lastAttacked.isInvisible() || this.forcedTarget == lastAttacked) {
				return lastAttacked;
			}
		}

		// 2.5 <b>伤害过主人的生物</b>（玩家要求：像已驯服的狼一样保护主人）。
		//     只记「真的让主人掉血」的那些（{@code LivingDamageEvent.Post}），
		//     所以被盾牌挡住、被无敌帧吞掉都不算。
		//
		//     ★ 优先级<b>低于</b>分支 2（主人主动攻击的生物）：
		//       玩家亲手打的目标永远优先，别因为旁边还有只怪打了他就改打怪。
		//     ★ 同样只在 CLICK / TARGET_ME 生效：LOOK 模式只认准星。
		LivingEntity threat = !lookMode && owner instanceof ServerPlayer threatOwner
				? OwnerThreatTracker.resolveCurrentThreat(level, threatOwner, radius)
				: null;
		if (threat != null && this.isValidTarget(threat, owner) && !suppressed.test(threat)) {
			return threat;
		}

		// 3. 主人指定的生物 —— 具体认「看」还是认「点」，由配置「主动索敌方式」决定：
		//    LOOK  = 准星指向的生物（复用飞盘的准星判定，保证「看着谁就打谁」）；
		//    CLICK = 主人右键点过的生物（DiscManualTarget；主动点名，隐身也照打）；
		//    TARGET_ME 同样认点名（手动点名优先于上面那条「谁在打我」，见分支 0.7）——
		//    否则玩家在「对我索敌」下取消过某只之后，再也没有任何办法重新锁定它。
		if (owner instanceof ServerPlayer serverPlayer) {
			FullFunnyConfig.DiscSeekMode mode = FullFunnyConfig.discSeekMode();
			if (mode == FullFunnyConfig.DiscSeekMode.CLICK
					|| mode == FullFunnyConfig.DiscSeekMode.TARGET_ME) {
				LivingEntity clicked = DiscManualTarget.resolve(serverPlayer);
				if (clicked != null && this.isValidTarget(clicked, owner) && !suppressed.test(clicked)) {
					return clicked;
				}
			} else if (mode == FullFunnyConfig.DiscSeekMode.LOOK) {
				// ★ 攻击(true) 与 HUD 指示器同口径（空盘不越距打）；描边(false) 仍用宽松
				//   lockTarget，否则刚修的严格口径会让同步目标变 null、描边整条消失。
				LivingEntity looked = strictLook
						? DiscTargeting.hittableTarget(serverPlayer, radius)
						: DiscTargeting.lockTarget(serverPlayer, radius);
				if (looked != null && this.isValidTarget(looked, owner) && !looked.isInvisible()
						&& !suppressed.test(looked)) {
					return looked;
				}
			}
			// TARGET_ME 的自动来源在上面分支 1，手动点名在上面分支 0.7；
			// 这里再兜一层是因为「刚点名、那一只还没进入索敌半径」等边界情况，
			// 让下一轮攻击也能认出它。
		}

		// 4. <b>不自主索敌</b>（玩家要求）：飞盘绝不自己找怪打。
		//    上面各条必须有一条命中（强制锁定 / 主人主动攻击 / 伤害过主人 /
		//    主人用「我观看」或「右键点名」指定）才会出手；否则这一轮没有目标，盘子在轨待命。
		return null;
	}


	/**
	 * 跟随形态的<b>武器附魔伤害加成</b>。
	 *
	 * <p>玩家反馈「跟随的飞盘 / 三叉戟似乎不吃附魔增伤」：旧实现只手算了穿刺与锐利，
	 * 其它数据驱动的伤害附魔（亡灵杀手、节肢杀手、穿刺的原版条件、其它模组注册的
	 * {@code minecraft:damage} 效果）全都漏掉，而且手算的穿刺还给了原版没有的
	 * 「非水生每级 +0.5」。这里改为直接走原版
	 * {@link EnchantmentHelper#modifyDamage(ServerLevel, ItemStack, Entity, DamageSource, float)}，
	 * 与投掷三叉戟 / 玩家近战同一套口径。
	 *
	 * <p>动量增加是自定义附魔，JSON 里没有伤害组件，仍按飞盘投掷时同一口径手算
	 * （按动量比缩放 {@code D = D0 × (1 + 0.2n)}）。
	 *
	 * @return 加成后的伤害
	 */
	private float applyWeaponEnchantments(ServerLevel level, ItemStack stack, LivingEntity target, float damage,
			LivingEntity owner, DamageSource source) {
		if (stack == null || stack.isEmpty()) {
			return damage;
		}
		ItemStack real = enchantCarrier(owner, stack);
		if (real.isEmpty()) {
			real = stack;
		}
		// ★ 第三参数必须是「目标」——原版 stabAttack / ThrownTrident 都是这么传的，
		//   附着在附魔 JSON 上的 target 条件（亡灵 / 节肢 / 水生）才判得对。
		damage = EnchantmentHelper.modifyDamage(level, real, target, source, damage);

		int kinetic = full_funny.util.DiscEnchantments.momentumLevel(level.registryAccess(), real);
		if (kinetic > 0) {
			damage *= full_funny.util.DiscEnchantments.momentumDamageMultiplier(kinetic);
		}
		return damage;
	}

	private boolean isValidTarget(LivingEntity target, LivingEntity owner) {
		if (target == owner || !target.isAlive() || target.isRemoved() || target.isSpectator()
				|| target instanceof ArmorStand) {
			return false;
		}
		if (target instanceof OwnableEntity ownable && ownable.getOwner() == owner) {
			return false;
		}
		if (target.isAlliedTo(owner)) {
			return false;
		}
		// ★ 玩家规则：「跟随的飞盘不能攻击水下目标」。
		//   飞盘是旋转的薄片，没有水下推进手段；三叉戟才是水下武器，所以只拦飞盘。
		//   用本环绕体自己的物品判定，而不是「玩家身上有没有三叉戟」——
		//   两者都在场时，飞盘仍应避开水下目标、三叉戟照常下水。
		if (!this.isTrident() && DiscOrbit.isUnderwaterTarget(target)) {
			return false;
		}
		// ★ 玩家规则：「所有飞盘不能攻击弹射物免疫的生物」（典型：二阶段凋零）。
		//   飞盘本身是弹射物，对这类目标出手只会白白挨打 / 卡在免疫判定上。
		//   ★ 例外：末影飞盘专门能伤这类目标（玩家给它的设定），所以不拦。
		if (!full_funny.util.EnderDiscTraits.isEnderDisc(this.getStack())
				&& this.level() instanceof ServerLevel serverLevel
				&& ProjectileImmunity.isImmune(serverLevel, target)) {
			return false;
		}
		return true;
	}

	/**
	 * 跟随物品命中时的伤害源 —— 死亡播报按各物品原本的版本（玩家要求）：
	 * <ul>
	 *   <li><b>三叉戟</b>：原版 {@code damageSources().trident}（{@code death.attack.trident}
	 *       「被刺穿」），和扔出去的那枚三叉戟一致；</li>
	 *   <li><b>飞盘</b>：{@link DiscDamageSource}（{@code death.attack.full_funny.disc_flatten}
	 *       「被砸扁了」），和扔出去的飞盘一致。</li>
	 * </ul>
	 * 两种伤害类型都是弹射物口径，护甲 / 附魔 / 弹射物判定不变，只换死亡消息那一行字。
	 */
	private DamageSource attackDamageSource(ServerLevel level, LivingEntity owner, ItemStack stack) {
		if (this.isTrident()) {
			return level.damageSources().trident(this, owner);
		}
		// ★ 末影飞盘：与「扔出去」的那一枚<b>同口径</b> —— 用近战（非弹射物）伤害源。
		//   原版 EnderMan#hurtServer 见到带 IS_PROJECTILE 的伤害源只传送、不掉血；
		//   二阶段凋零也只免疫弹射物。换成 mobAttack 后这些目标照常吃伤害，
		//   死亡消息仍由 DiscDamageSource 改写为「被砸扁了」。
		// ★ 玩家要求：<b>重盘与末影飞盘的攻击绕过举盾</b>。换用挂进
		//   #minecraft:bypasses_shield 的专属伤害类型（原版 thrown / mob_attack 都不在该标签里）。
		//   与投掷形态同口径，见 DiscDamageTypes 的长注释。
		DamageSource bypass = full_funny.util.DiscDamageTypes.source(level, stack, this, owner);
		DamageSource base = bypass != null
				? bypass
				: (full_funny.util.EnderDiscTraits.isEnderDisc(stack)
						? level.damageSources().mobAttack(owner)
						: level.damageSources().thrown(this, owner));
		Component name = stack.isEmpty()
				? Component.translatable("death.full_funny.disc")
				: stack.getHoverName();
		return new full_funny.util.DiscDamageSource(base.typeHolder(), this, owner, name);
	}

	/**
	 * 结算这一次命中（伤害 / 附魔 / 特效 / 耐久）。
	 *
	 * @return {@code true} = <b>风爆把盘子又掀上去了</b>，调用方不要结束冲刺，
	 *         下一 tick 会从 {@code PHASE_RISE} 重新爬升再砸；{@code false} = 正常收尾
	 */
	private boolean attack(ServerLevel level, LivingEntity owner, ItemStack stack, LivingEntity target) {
		int loyalty = this.getLoyalty();

		// 已删除自主索敌：findTarget 只返回「强制锁定 / 生物攻击主人 / 主人主动攻击 /
		// 主人指定」这几类有指向性的目标，所以这里判出来恒为 directed。
		// 保留判定与 0.25n 兜底只是为了防御性（万一将来又加回某种无指向目标）。
		boolean directed = this.isDirectedTarget(owner, target,
				DiscOrbit.seekRadius(stack, loyalty, owner.isInWater()));
		// ★★ 修复「跟随重盘偶发只打 4 点」的另一条路径：
		//   目标是靠 stickyTarget 粘滞保留下来的（玩家锁定后走远 / TARGET_ME 模式暂时没看着 /
		//   准星被方块或其它实体擦过）时，isDirectedTarget 会重新算准星并返回 false。
		//   重盘因此跳过 smashDamageBonus，只剩 6 × 0.6 × 忠诚倍率：
		//   忠诚 III 正好 3.6 → 4 点。粘滞目标仍然是玩家/主人指定要打的那只，
		//   对重盘按「指令攻击」结算，不能因为准星临时丢失就掉成普通伤害。
		if (!directed && HeavyDiscReference.isHeavyDisc(stack) && this.stickyTarget == target) {
			directed = true;
		}
		// ★ 精英溺尸的忠诚三叉戟按难度用 5/6/7 点（玩家的忠诚三叉戟仍是原版 8 点）。
		float base = this.eliteBaseDamage > 0.0F ? this.eliteBaseDamage : DiscOrbit.baseDamage(stack);
		// ★ 非「指令攻击」也不能几乎无伤：按基础伤害的比例给保底。
		//   原来是 0.25 × 忠诚等级（0.25~0.75 点），玩家反馈「跟随物伤害远低于碰撞伤害」。
		float damage = directed ? base : base * AUTONOMOUS_DAMAGE_RATIO;
		if (owner.isInWater()) {
			damage *= 2.0F;
		}

		// 重盘：所有攻击都带重锤特性，伤害 / 附魔效果倍率 I 0.5、II 0.75、III+ 1。
		// 重盘：每一次攻击都是重击，<b>不进冷却</b>（冷却只作用于「玩家近战借重锤」那条路）
		boolean heavy = HeavyDiscReference.isHeavyDisc(stack);
		// ★ 重击落差 = 这一趟飞到的顶点 − 目标<b>脚底</b>（和扔出去的重盘同口径）。
		//   ★★ 修复偶发「跟随重盘只打 4 点」：目标突然升高 / 低天花板挡住爬升时，
		//   lungeApexY 可能低于目标脚底，rawFall 变负数；原来 Math.max(0, rawFall) 会把它
		//   压成 0 ⇒ smash=false ⇒ 只剩基础伤害 × 忠诚折扣（忠诚 II 正好约 4.2）。
		//   跟随重盘进入 PHASE_SLAM 本身就代表它按设计爬到目标头顶再砸，因此这里给一个
		//   SMASH_HOVER_HEIGHT 下限，负落差不会再吞掉重锤三段式 + 致密加成。
		float rawFall = (float) (this.lungeApexY - target.getY());
		float smashFall = heavy && this.lungePhase == PHASE_SLAM
				? Math.max(rawFall, (float) SMASH_HOVER_HEIGHT)
				: Math.max(rawFall, 0.0F);
		// ★ 重锤特性有前提：是重盘 + 真的处在<b>下砸相位</b> + 落差过门槛。
		//   以前只判「是不是重盘」，于是贴脸命中、山洞里没爬完就命中的那一下
		//   也会吃三段式加成、播粉碎音效 —— 玩家反馈的「不满足条件也能触发」。
		boolean smash = heavy
				&& this.lungePhase == PHASE_SLAM
				&& smashFall > SMASH_FALL_THRESHOLD;
		float smashMultiplier = 1.0F;
		// 风爆：砸中之后要不要把盘子再掀上去（见 tryWindBurst）。
		boolean keepLunge = false;
		// ★ 死亡播报按「原物品的相关版本」：
		//   · 三叉戟 → 原版 trident 伤害源（「%1$s被%2$s刺穿了」），与扔出去的三叉戟一致；
		//   · 飞盘   → DiscDamageSource（「被砸扁了」），与扔出去的飞盘一致。
		//   不再让两种忠诚物品共用 thrown（「被砸死」）。
		DamageSource source = this.attackDamageSource(level, owner, stack);

		// ★ 附魔伤害加成（玩家反馈「跟随三叉戟不能触发其他附魔」）。
		//   以前只调了 doPostAttackEffectsWithItemSource —— 那个只处理「后置效果」
		//   （点燃 / 击退 / 音效），<b>不加伤害</b>。穿刺、锐利这些属于伤害加成，
		//   必须显式结算，否则附魔了也白附。
		damage = this.applyWeaponEnchantments(level, stack, target, damage, owner, source);
		if (smash) {
			smashMultiplier = loyalty <= 1 ? 0.5F : loyalty == 2 ? 0.75F : 1.0F;
			// ★★ 这一行是「致密 V 的重盘在跟随状态几乎没有伤害」的根因修复。
			//   以前 smash 分支只做了 damage *= 忠诚倍率，<b>完全没算</b>重锤那套
			//   「三段式 + 致密每格加成」的摔落伤害：致密 V 从 7 格砸下来本该多出
			//   20 点左右，结果只吃到 3 点基础伤害（玩家看到的就是「重击几乎无伤害」）。
			//   扔出去的那枚重盘一直按 fall 加成（ThrowingDiscEntity#smashDamageBonus），
			//   这里复用同一套公式，两种形态的同一枚重盘才打出同一个数。
			//   只给「指令攻击」（点名 / 打主人的怪 / 主人刚打的怪 / 强制锁定）：
			//   这几种才是玩家真正想打的目标，三段式加成只在这里结算。
			if (directed) {
				damage += HeavyDiscOrbitEffects.smashDamageBonus(level, target, source, stack, smashFall);
			}
			damage *= smashMultiplier;
		}

		// ★ 玩家要求：<b>忠诚跟随物品的伤害再乘一次跟随系数</b> ——
		//   最终伤害 × (0.1 + 0.3n)，n = 忠诚等级（I 0.4 / II 0.7 / III 1.0）。
		//   ★ 玩家最新要求：这个折扣<b>只作用于玩家本人和玩家驯服的生物</b>（玩家阵营）。
		//   怪物手里的环绕武器（精英溺尸的忠诚三叉戟等）不再打折，按完整伤害结算 ——
		//   原本普通难度精英溺尸 6 × 0.4 = 2.4 点（1 颗心），现在打满 6 点（3 颗心）。
		//   放在附魔、重击加成、重击倍率<b>之后</b>：乘的是这一下真正要打出去的最终伤害，
		//   所以后面盾牌按格挡伤害磨损盾耐久，用的也是这个数。
		if (full_funny.util.PlayerSideOwnership.isPlayerSide(owner)) {
			damage *= 0.1F + 0.3F * loyalty;
		}

		// ★ 弹射物口径（玩家要求）：飞盘和箭矢一样属于弹射物，碰到「不吃弹射物」的目标时
		//   按原版处理，不再走自己的伤害管线 ——
		//   · 末影人：原版 EnderMan#hurtServer 对 IS_PROJECTILE 伤害源直接传送走、不掉血
		//     （近战 / 玩家攻击照常能伤它，那不走这条链）；
		//   · 对弹射物免疫的生物（二阶段凋零等）：完全无视。
		//   两者都在这里<b>提前收尾</b>：不结算药水残留、不给幽匿效果、不计命中。
		//   以前只在目标筛选里挡了免疫生物，末影人则因为 hurtServer 返回 true（传送成功）
		//   被当成「打实了」，后面的药水 / 音波照样能把它打死。
		// ★ 末影飞盘（玩家要求「能够伤害末影人」）：这条「弹射物分流」对它不生效 ——
		//   伤害源在上面已经换成非弹射物的近战源，末影人不会再被传送跑掉。
		if (!full_funny.util.EnderDiscTraits.isEnderDisc(stack)
				&& DiscProjectileRules.blocksDiscDamage(level, target)) {
			DiscProjectileRules.hurtAsProjectile(level, source, target, damage);
			return false;
		}

		// ★ 玩家要求：忠诚跟随飞盘的<b>盾面命中</b>按一次「真正的盾牌格挡」结算 ——
		//   不再由我们直接弹开就完事，而是走一遍原版 {@code hurtServer}：
		//   {@code LivingShieldBlockEvent} 成立、盾牌按格挡伤害掉耐久、格挡音效 / 粒子
		//   由 {@code BlocksAttacks#onBlocked} 播放，目标不掉血；作为代价，
		//   这一枚飞盘<b>额外扣 1 点耐久</b>（固定 1 点，不乘忠诚倍率）。
		//   放在伤害算完之后：盾牌要按这一下真实伤害量决定磨损多少。
		if (isShieldBlocking(target, stack)) {
			return this.settleShieldBlock(level, owner, target, source, damage);
		}

		// ★ 风爆连砸段（这一趟已经被气浪掀上去过至少一次）：两次下砸之间通常不到 1 秒，
		//   上一次留下的受击无敌会把这一砸直接吃掉。这里只对「连砸段」清无敌，
		//   普通命中仍然照常进入无敌帧（玩家要求）。
		// ★ 无视无敌帧只对「玩家阵营」的环绕体生效（玩家本人 / 玩家的狼狗等驯服生物）。
		//   怪物的环绕飞盘照常遵守原版受击无敌，不能无视玩家的无敌帧。
		//   玩家阵营清无敌后，3 枚飞盘同一瞬间打上去才会全额结算（否则后 2 枚被吞）。
		boolean ignoreInvulnerability = full_funny.util.PlayerSideOwnership.isPlayerSide(owner);
		if (ignoreInvulnerability) {
			target.invulnerableTime = 0;
		}

		// ★ 火焰附加先点燃、后伤害：和投掷飞盘同口径，秒杀时掉落的是熟肉。
		//   伤害没真正打进去（盾挡 / 免疫）就恢复原来的燃烧时间，不误点目标。
		//   ★ 附魔载体必须从多份栈里取最高等级（见 fireAspectCarrier），
		//     否则跟随盘命中时的「目标着火」和「篝火 / 传送门」会一起失效。
		ItemStack fireStack = this.fireAspectCarrier(owner, stack);
		int fireTicksBeforeHit = target.getRemainingFireTicks();
		DiscEnchantments.igniteWithFireAspect(level, target, fireStack);
		boolean damaged = target.hurtServer(level, source, damage);
		if (!damaged) {
			target.setRemainingFireTicks(fireTicksBeforeHit);
		} else {
			// ★ 火焰附加在飞盘上的特殊效果：跟随盘命中生物时，按「在目标脚下点火」
			//   结算篝火复燃 / 下界传送门（与飞行盘撞方块同一套判定，不留下火方块）。
			DiscFireInteraction.onEntityHit(level, target, fireStack);
			// ★ 跟随（环绕）飞盘打中生物时也留和扔出去的末影盘一模一样的残影。
			//   三叉戟不画（平面 sprite 拿三叉戟贴图会变成「扁三叉戟」）。
			if (!DiscOrbit.isTrident(stack)) {
				full_funny.util.DiscAfterimages.spawnAtEntityHit(level, stack, target,
						this.position(), this.tickCount);
			}
		}
		// ★ 药水飞盘（玩家要求）：跟随（环绕）飞盘打中生物时也要给一次药水 ——
		//   · 喷溅 / 滞留形：在命中处<b>原地释放</b>（范围喷溅 / 区域云），与伤害是否成立无关；
		//   · 饮用形：<b>只有这一下真的造成了伤害</b>才给目标挂效果。
		//   生效的条目各扣 1 点残留量（创造模式主人不扣）。
		// ★ 焦骸的「虚弱 I 残留 ⇒ 虚弱 II」要在药水结算前取快照，否则最后 1 点残留
		//   被这一下扣光后，读到的药水条目里已经没有虚弱了。
		boolean weaknessResidue = MobDiscArrowEffects.hasWeaknessResidue(stack);
		full_funny.potion.PotionDiscEffects.onOrbitHit(level, owner, stack, target, damaged);
		if (!damaged) {
			return false;
		}
		// ★ 射手怪原版药箭效果（流浪者缓慢 / 沼骸中毒 / 焦骸虚弱）：环绕形态同样生效。
		MobDiscArrowEffects.apply(level, owner, stack, target, weaknessResidue);
		// ★ 玩家反馈「跟随形态的飞盘造成的伤害不会使生物进入无敌帧」：
		//   26.1.2 的受击无敌时间不再由 {@code hurtServer} 内部写死，而是取
		//   NeoForge {@code DamageContainer#getPostAttackInvulnerabilityTicks()}；
		//   投掷物这条伤害源（{@code thrown}）在环绕体上实测没有把目标置成无敌，
		//   于是环绕盘 / 玩家近战 / 第二枚盘可以在同一瞬间接连打进来。
		//   这里与普通近战对齐：命中成立后显式保证至少 1 秒（20 刻）受击无敌。
		//   只抬不降，不覆盖其它来源给出的更长无敌。
		//   只对玩家阵营写；怪物环绕体保留原版受击无敌，不在这里干预。
		if (ignoreInvulnerability) {
			target.invulnerableTime = HIT_INVULNERABLE_TICKS;
		}

		// ★ 环绕重盘砸出的重击 → 原版「天赐良机」（一次重击 ≥100 点伤害）。
		//   重盘不是 minecraft:mace，原版触发器认不出来，这里直接记原版 criterion；
		//   只有玩家阵营的环绕体才发进度（怪物手里的重盘静默跳过）。
		if (smash) {
			DiscSmashAdvancements.tryAwardOverOverkill(level, owner, damage);
		}

		// ★ 玩家要求：命中后 0.33 秒内不转向（先保持扎住的姿态）。
		if (this.isTrident()) {
			this.entityData.set(DATA_AIM_HOLD, AIM_HOLD_AFTER_HIT_TICKS);
		}

		// push = 从环绕体指向目标（希望目标被推走的方向）；26.1.2 的 knockback
		// 会减去传入比值，所以传反向，否则会把目标吸向飞盘（方向反了）。
		Vec3 push = target.position().subtract(this.position());
		double horizontal = Math.hypot(push.x, push.z);
		// ★ 冲击 / 击退（互斥，每级 +1，与原版同幅）：跟随形态也要吃得到，
		//   否则「飞盘飞行时击退变强、回到手上跟随时又变回去」。
		double knock = (smash ? 0.7D : 0.3D) * smashMultiplier
				+ DiscEnchantments.meleeKnockbackBonus(level.registryAccess(), stack);
		if (horizontal > 1.0E-4D) {
			target.knockback(knock, -push.x / horizontal, -push.z / horizontal);
		}

		if (smash) {
			// 重盘：附魔取这一枚重盘自身的附魔。
			EnchantmentHelper.doPostAttackEffectsWithItemSource(level, target, source, stack);
			// ★ 玩家反馈「重击没特效 / 和扔出去的不一样」：改用与扔出去的重盘完全同一套粉碎反馈
			//   （MACE_SMASH_GROUND / HEAVY / AIR + levelEvent 2013 环形尘暴 + 落地碎块）。
			//   落差按「升到头顶再砸下来」的高度估算，忠诚 III+ 按重型算。
			// 摔落高度 = 这一趟真正飞到的顶点 − 目标脚底（不再是写死的常数）：
			// 升得越高，音效越重（>5 格切 HEAVY）、落地碎块越多。
			HeavyDiscOrbitEffects.playSmashEffect(level, target, smashFall);

			// ★ 风爆：和扔出去的那枚重盘同一套「砸中 → 被气浪重新掀上去 → 再砸」。
			//   以前跟随形态只调了 {@code doPostAttackEffects}（火焰附加 / 击退那一类后置效果），
			//   而风爆根本不是后置效果 —— 它要在重击成立的瞬间给飞盘一次重新爬升，
			//   所以玩家看到的就是「附魔在跟随状态完全不触发」。
			//   只给指令攻击（自主索敌已删除，这里恒为 directed）。
			if (directed && smashFall > SMASH_FALL_THRESHOLD) {
				keepLunge = this.tryWindBurst(level, stack, target);
			}
		} else if (full_funny.util.EnderDiscTraits.isEnderDisc(stack)) {
			// ★ 末影盘：命中反馈用末影珍珠传送粒子（与「隔空传送打击」的观感统一），
			//   音效仍是飞盘的击中音。
			level.playSound(null, target.getX(), target.getY(), target.getZ(),
					FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.7F, 1.15F);
			spawnPortalBurst(level, new Vec3(target.getX(), target.getY(0.5D), target.getZ()), 12, 0.3D);
		} else {
			// 普通命中：和扔出去的飞盘同一套（飞盘击中音 + 6 颗火花）
			level.playSound(null, target.getX(), target.getY(), target.getZ(),
					FullFunnyModSounds.DISC_HIT.get(), SoundSource.PLAYERS, 0.7F, 1.15F);
			level.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY(0.5D), target.getZ(),
					6, 0.2D, 0.2D, 0.2D, 0.15D);
		}

		// ★ 幽匿飞盘（跟随形态）：走和「扔出去」完全同一套特殊效果 ——
		//   黑暗 + 失明、清仇恨并静默 3 秒、静音广播、幽匿粒子、攻击累计 +1。
		//   以前这里只调了 suppressAggro（消仇恨），其余效果全都不触发，
		//   所以玩家反馈「跟随的幽匿盘击杀和攻击都不能触发特殊效果」。
		if (SculkDiscTraits.isSculkDisc(stack)) {
			Vec3 hitAt = new Vec3(target.getX(), target.getY() + target.getBbHeight() * 0.5D, target.getZ());
			// 载体 = 物品栏里那枚（本类持有的 stack 是渲染/结算副本，累计要写回真身）
			ItemStack carrier = this.getOrbitId().isEmpty()
					? ItemStack.EMPTY
					: DiscOrbit.findStack(owner, this.getOrbitId());
			SculkDiscEffects.onSculkHit(level, target, owner, hitAt, carrier, true, () -> {
				if (owner instanceof ServerPlayer serverOwner) {
					int slot = DiscOrbit.findSlot(serverOwner, this.getOrbitId());
					SculkDiscTraits.syncSlot(serverOwner, slot);
				}
			});
		}

		// 引雷：<b>必须雷雨天且露天</b>（见 tryChanneling）；CD = 引雷值 × 忠诚值 秒。
		this.tryChanneling(level, owner, stack, target);

		// 激流：三叉戟在水/雨天命中后进入「长距离冲刺」（返回 true ⇒ 调用方不要结束冲刺）；
		// 普通飞盘仍是原来的「推目标」效果。
		if (this.tryRiptide(level, owner, stack, target)) {
			keepLunge = true;
		}

		// 耐久：只有「指令攻击」才扣；忠诚 I 2 倍 / II 1 倍 / III+ 0.5 倍（满 1 再扣）。
		// ★ 玩家要求：生物（非玩家）自带的忠诚物品<b>不消耗耐久</b>；例外是
		//   「主人给已被驯服的狼的飞盘」——那种照旧磨损。判定：有玩家主人的驯服生物要扣，
		//   其它生物主人（僵尸 / 骷髅这类自然生成的怪）不扣。
		//   · 玩家本人                → 扣；
		//   · 被玩家驯服的狼 / 宠物    → 扣（这是「除外」项）；
		//   · 其它生物（自然生成的怪） → 不扣。
		boolean wearForThisOwner = owner instanceof Player
				|| owner instanceof OwnableEntity ownable && ownable.getOwner() instanceof Player;
		if (directed && wearForThisOwner) {
			double multiplier = loyalty <= 1 ? 2.0D : loyalty == 2 ? 1.0D : 0.5D;
			this.pendingWear += (float) multiplier;
			if (this.pendingWear >= 1.0F) {
				int points = (int) this.pendingWear;
				this.pendingWear -= points;
				// 玩家：写回背包；生物主人（叼着忠诚盘的狼）：写回主手槽 —— 口径一致。
				boolean broke = owner instanceof ServerPlayer serverOwner
						? DiscOrbit.wear(serverOwner, this.getOrbitId(), points)
						: DiscOrbit.wearMob(owner, this.getOrbitId(), points);
				if (broke) {
					this.discard();
				}
			}
		}
		return keepLunge;
	}

	/**
	 * 风爆：把重盘重新顶到高空，下一段继续砸。
	 *
	 * <p>与 {@code ThrowingDiscEntity#tryWindBurst} 同一个思路（那里是飞盘自己抛物线弹起），
	 * 只是跟随形态没有抛物线物理，直接把这趟的「悬停高度」抬高 {@code 8 × 等级} 格，
	 * 由原有的爬升 → 下砸状态机接下去。
	 *
	 * <p>触发条件与原版重锤「重击」完全一致：这一下确实是从高处砸下来的
	 * （{@code smashFall > SMASH_FALL_THRESHOLD}），调用方已经判过。
	 *
	 * @return {@code true} = 已进入下一段爬升，调用方不要结束冲刺
	 */
	private boolean tryWindBurst(ServerLevel level, ItemStack stack, LivingEntity target) {
		if (this.windBursts >= MAX_WIND_BURSTS) {
			return false;
		}
		// 头顶顶着方块（山洞 / 屋里）就别弹了：弹上去只会穿进石头里。
		if (!this.hasRiseHeadroom()) {
			return false;
		}
		int power = windBurstLevel(level, stack);
		if (power <= 0) {
			return false;
		}
		this.windBursts++;
		// 每段都是「目标头顶 +5 + 8×等级」的固定高度，<b>不累加</b> ——
		// 与投掷盘的抛物线弹起同义（那里每次也是 8×等级 的弹起高度，不是越弹越高）。
		this.smashHoverBonus = WIND_BURST_RISE_PER_LEVEL * power;
		// 重新爬升：相位、计时、顶点全部重置，否则会撞上 LUNGE_TIMEOUT 提前收手。
		this.lungePhase = PHASE_RISE;
		this.riseTicks = 0;
		this.lungeTicks = 0;
		this.lungeApexY = this.getY();
		// 起跳特效 = 原版风爆那一发风弹爆炸（一颗 GUST_EMITTER_LARGE + 那一声），与投掷盘一致。
		level.sendParticles(ParticleTypes.GUST_EMITTER_LARGE,
				target.getX(), target.getY(0.5D), target.getZ(), 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.playSound(null, target.getX(), target.getY(), target.getZ(),
				SoundEvents.WIND_CHARGE_BURST.value(), SoundSource.PLAYERS, 1.0F, 1.0F);
		return true;
	}

	/** 这一枚盘上的风爆等级（0 = 没有附魔）。 */
	private int windBurstLevel(ServerLevel level, ItemStack weapon) {
		if (weapon.isEmpty()) {
			return 0;
		}
		return EnchantmentHelper.getItemEnchantmentLevel(
				level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.WIND_BURST),
				weapon);
	}

	private boolean isDirectedTarget(LivingEntity owner, LivingEntity target, double radius) {
		// ★ LOOK 模式只认准星：隐身强制锁定与「主人主动攻击」都不算指令目标。
		boolean lookMode = FullFunnyConfig.discSeekMode() == FullFunnyConfig.DiscSeekMode.LOOK;
		if (!lookMode && this.forcedTarget == target) {
			return true;
		}
		// 【已删除】「生物正在攻击主人 ⇒ 算指令目标」。
		//   玩家要求删掉这条自主索敌；对应的 findTarget 分支也已移除。
		// ★ 带时效：只有「刚刚」打过的那只才算指令目标（吃满伤害与重击加成），
		//   否则很久以前打过一次会让飞盘对自主锁定的怪也按「玩家指定」结算，
		//   伤害倍率与耐久消耗都算错（见 OwnerRecentAttack）。
		if (!lookMode && OwnerRecentAttack.justAttacked(owner, target)) {
			return true;
		}
		// 生物主人（狼）自己锁定的目标：算「指令攻击」，吃满伤害与重击加成。
		if (owner instanceof Mob mob && mob.getTarget() == target) {
			return true;
		}
		// 第 3 优先级「主人指定的生物」：命中那一刻复算一次（准星 / 右键点名），
		// 避免把「看着打 / 点着打」的怪也算成自主攻击（那样只有 0.25n 伤害、还不掉耐久）。
		if (owner instanceof ServerPlayer serverPlayer) {
			FullFunnyConfig.DiscSeekMode mode = FullFunnyConfig.discSeekMode();
			if (mode == FullFunnyConfig.DiscSeekMode.CLICK) {
				return DiscManualTarget.resolve(serverPlayer) == target;
			}
			if (mode == FullFunnyConfig.DiscSeekMode.TARGET_ME) {
				// 手动点名（含「取消后再点名恢复」）同样算指令攻击。
				if (DiscManualTarget.resolve(serverPlayer) == target) {
					return true;
				}
				return DiscTargeting.targetingOwner(serverPlayer, radius) == target;
			}
			return DiscTargeting.lockTarget(serverPlayer, radius) == target;
		}
		return false;
	}

	/**
	 * 读取附魔时该用的物品栈：<b>背包里的真身</b>优先。
	 *
	 * <p>本类持有的 {@code stack} 是部署那一刻 {@code copy()} 出的渲染副本，
	 * 与背包真身可能不同步（玩家后来附魔 / 改名 / 重载存档），
	 * 直接用它读附魔会得到 0 级 —— 表现就是「附了引雷却永远不触发」。
	 *
	 * @param owner 环绕体的主人（用于查背包）
	 * @param stack 本类持有的渲染副本
	 * @return 真身；查不到时退回 {@code stack}
	 */
	private ItemStack enchantCarrier(LivingEntity owner, ItemStack stack) {
		if (owner == null || this.getOrbitId().isEmpty()) {
			return stack;
		}
		ItemStack real = DiscOrbit.findStack(owner, this.getOrbitId());
		if (!real.isEmpty()) {
			return real;
		}
		// 背包里查不到（例如被放进别的容器 / 正在手上）：
		// 如果主人主手拿的正是同一枚，也认它。
		if (owner.getMainHandItem().getItem() == stack.getItem()) {
			return owner.getMainHandItem();
		}
		return stack;
	}

	/**
	 * 火焰附加专用的附魔载体：从「本刻实时栈 / 渲染副本 / 背包真身 / 主手 / 副手」
	 * 里挑火焰附加等级最高的那一份。
	 *
	 * <p>跟随盘的这几份栈可能不同步（渲染副本每 5 刻才刷新、部署 id 丢失、
	 * 玩家把另一枚同款盘拿在手上），只看其中一份就会让「目标着火 + 篝火复燃 +
	 * 传送门」整条火焰附加链一起失效。取最高等级既修 BUG，也不会重复叠加效果。
	 */
	private ItemStack fireAspectCarrier(LivingEntity owner, ItemStack stack) {
		ItemStack best = stack == null ? ItemStack.EMPTY : stack;
		int bestLevel = DiscEnchantments.fireAspectLevel(this.level().registryAccess(), best);
		ItemStack[] candidates = {
				this.getStack(),
				enchantCarrier(owner, stack),
				owner == null ? ItemStack.EMPTY : owner.getMainHandItem(),
				owner == null ? ItemStack.EMPTY : owner.getOffhandItem()
		};
		for (ItemStack candidate : candidates) {
			if (candidate == null || candidate.isEmpty()) {
				continue;
			}
			int lv = DiscEnchantments.fireAspectLevel(this.level().registryAccess(), candidate);
			if (lv > bestLevel) {
				best = candidate;
				bestLevel = lv;
			}
		}
		return best;
	}

	private void tryChanneling(ServerLevel level, LivingEntity owner, ItemStack stack, LivingEntity target) {
		// ★ 从背包真身读附魔（渲染副本可能不同步，见 enchantCarrier）
		int channeling = DiscOrbit.level(level.registryAccess(), enchantCarrier(owner, stack),
				DiscOrbit.CHANNELING);
		if (channeling <= 0) {
			return;
		}
		// ★ 引雷触发条件（玩家最新要求）：<b>必须是雷雨天，且该位置能淋到雨</b>。
		//
		//   历史：早先完全去掉了天气判定，结果「晴天也会劈雷」，这是玩家反馈要修的 BUG；
		//   后来改成「普通下雨即可」；现在进一步收紧为<b>雷雨</b>——
		//   普通降雨不再触发，只有 {@code isThundering()} 的雷暴才会劈雷。
		//   {@link net.minecraft.world.level.Level#isRainingAt(BlockPos)} 继续负责
		//   「该位置上方是否有遮挡」，两者同时满足才触发。
		net.minecraft.core.BlockPos strikePos = net.minecraft.core.BlockPos.containing(
				target.getX(), target.getY() + 0.05D, target.getZ());
		if (!level.isThundering() || !level.isRainingAt(strikePos)) {
			return;
		}

		// ---------- ① 原地劈雷（原版标准写法） ----------
		// 用 EntityType#spawn(ServerLevel, BlockPos, reason)：内部会完成
		// 位置设置、加入世界、以及必要的同步，比手写 create + addFreshEntity 更稳。
		var lightning = net.minecraft.world.entity.EntityType.LIGHTNING_BOLT.spawn(
				level, strikePos, net.minecraft.world.entity.EntitySpawnReason.TRIGGERED);
		if (lightning == null) {
			return;
		}
		if (owner instanceof ServerPlayer serverOwner) {
			lightning.setCause(serverOwner);
		}

		// ---------- ② 电火花粒子（加强电弧可见性） ----------
		// 原版闪电只存活 3 刻、且渲染依赖客户端同步；
		// 额外打一层 electric_spark，自带拖尾，保证一定能看到电光。
		level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
				strikePos.getX() + 0.5D, strikePos.getY() + 0.5D, strikePos.getZ() + 0.5D,
				60, 0.35D, 0.9D, 0.35D, 0.12D);

		// ---------- ③ 雷声 ----------
		level.playSound(null, strikePos.getX() + 0.5D, strikePos.getY() + 0.5D, strikePos.getZ() + 0.5D,
				net.minecraft.sounds.SoundEvents.LIGHTNING_BOLT_THUNDER,
				net.minecraft.sounds.SoundSource.WEATHER, 10000.0F,
				0.8F + level.getRandom().nextFloat() * 0.2F);

		// ---------- ④ 对被命中的那一只单独结算雷击伤害 ----------
		// ★ 与主攻击同口径：无视无敌帧只对玩家阵营生效，怪物三叉戟的雷击遵守原版。
		//   玩家阵营清零后雷击才不会被主攻击留下的无敌吞掉（「劈了但没掉血」）。
		boolean ignoreInvulnerability = full_funny.util.PlayerSideOwnership.isPlayerSide(owner);
		if (ignoreInvulnerability) {
			target.invulnerableTime = 0;
		}
		if (target.hurtServer(level, level.damageSources().lightningBolt(), 5.0F)) {
			// 与主攻击同口径：玩家阵营成功才写无敌，失败（免疫 / 已死）不干预；
			// 怪物三叉戟不碰无敌帧。
			if (ignoreInvulnerability) {
				target.invulnerableTime = HIT_INVULNERABLE_TICKS;
			}
		}
	}

	// ------------------------------------------------------------------
	// 盾牌 / 激流
	// ------------------------------------------------------------------

	/**
	 * 本环绕体<b>开始参与索敌</b>时主人的 {@code tickCount}（第一次用到索敌就固定下来）。
	 *
	 * <p>{@code -1} = 还没开始。用它给「主人主动攻击的生物」这条索敌加闸门：
	 * 只有<b>这枚盘在场之后</b>发生的攻击才算数，部署之前的战绩一概不继承
	 * （见 {@link OwnerRecentAttack#attackedAfter}）。
	 */
	private int seekStartOwnerTick = -1;

	private void noteSeekStart(LivingEntity owner) {
		if (this.seekStartOwnerTick < 0 && owner != null) {
			this.seekStartOwnerTick = owner.tickCount;
		}
	}

	/**
	 * 目标是不是「举着盾、而且盾朝着这枚飞盘」：只有这种格挡才算撞到盾牌。
	 *
	 * <p>26.1.2 的格挡已经是组件驱动（{@code DataComponents.BLOCKS_ATTACKS}），
	 * 不再只有 {@code ShieldItem} 能挡：这里直接用 {@link LivingEntity#getItemBlockingWith()}，
	 * 它同时替我们判好「举盾时间是否够长（block_delay）」。盾面朝向按原版
	 * {@code applyItemBlocking} 的口径 —— <b>只看水平方向 + 头部朝向</b>，
	 * 阈值取 0.15（约 ±81°），比原版盾牌的 90° 更严一点，
	 * 保证判成「撞盾」时原版那次格挡一定成立、不会反而把伤害漏进去。
	 *
	 * @param stack 这一次攻击用的<b>实时</b>物品栈（来自 {@code DiscOrbit#findStack}）。
	 *              必须用它判断「要不要绕过举盾」，而不是同步模板 {@link #getStack()} ——
	 *              模板在某些时刻可能是空的，那会让重盘 / 末影盘偶尔又被盾挡住。
	 */
	private boolean isShieldBlocking(LivingEntity target, ItemStack stack) {
		// ★ 玩家要求：重盘与末影飞盘的攻击<b>绕过举盾</b>。环绕形态与投掷形态必须同口径，
		//   否则同一枚盘扔出去能穿盾、挂身上却被盾挡住。伤害类型那边同样已挂进
		//   #minecraft:bypasses_shield（见 DiscDamageTypes）。
		if (full_funny.util.DiscDamageTypes.bypassesShield(stack)) {
			return false;
		}
		ItemStack blocking = target.getItemBlockingWith();
		if (blocking == null || blocking.isEmpty()) {
			return false;
		}
		// 只看水平：原版盾牌格挡角是水平 ±90°，用 3D 夹角会在「正上方 / 正下方」
		// 判出原版不认的盾面（竖直向量夹角很小、水平却背对着）。
		Vec3 toDisc = new Vec3(this.getX() - target.getX(), 0.0D, this.getZ() - target.getZ());
		if (toDisc.lengthSqr() < 1.0E-6D) {
			// 正上方：原版按 90° 边界算格挡。
			return true;
		}
		Vec3 headLook = Vec3.directionFromRotation(0.0F, target.getYHeadRot());
		return headLook.dot(toDisc.normalize()) > 0.15D;
	}

	/**
	 * 飞盘砸在盾面上的一次结算。
	 *
	 * <p>玩家要求：
	 * <ul>
	 *   <li><b>盾牌格挡返回成功</b> —— 不是我们自己把盘子推开就算完，而要让原版那次
	 *       盾牌格挡真正成立：{@code LivingShieldBlockEvent} 照常触发、盾牌按这一下的
	 *       格挡伤害消耗耐久、格挡音效与粒子由 {@code BlocksAttacks#onBlocked} 播放，
	 *       目标本身不掉血；</li>
	 *   <li><b>额外扣除飞盘 1 点耐久</b> —— 固定 1 点，不乘忠诚倍率；
	 *       创造玩家 / 创造玩家的狗照旧豁免（{@link DiscOrbit#wear} / {@link DiscOrbit#wearMob}
	 *       内部统一判定）。</li>
	 * </ul>
	 *
	 * <p>三叉戟保持旧口径：只弹开、不磨损（三叉戟本来就不掉耐久）。
	 *
	 * @return 恒为 {@code false}：不是风爆连砸，本次冲刺到此收尾
	 */
	private boolean settleShieldBlock(ServerLevel level, LivingEntity owner, LivingEntity target,
			DamageSource source, float damage) {
		if (this.isTrident()) {
			this.bounceOff(target);
			level.playSound(null, target.getX(), target.getY(), target.getZ(),
					SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.9F, 1.0F);
			return false;
		}

		// ---------- ① 原版盾牌结算（格挡成功 ⇒ 这次伤害被归零） ----------
		// 原地调 hurtServer 而不是自己磨盾：这样 LivingShieldBlockEvent、盾牌耐久、
		// 格挡音效 / 粒子 / 受击动作全部走原版，护盾类模组也能正常接管。
		target.hurtServer(level, source, damage);

		// ---------- ② 盘子被盾面拍开，回到环绕轨道 ----------
		this.bounceOff(target);

		// ---------- ③ 额外 1 点耐久（玩家明确的「撞盾代价」） ----------
		// 与普通攻击的扣耐久入口同一套口径：只有「玩家 / 玩家的宠物」才扣；
		// 创造模式由 DiscOrbit 内部豁免；扣碎了就一并收回环绕体。
		boolean wearForThisOwner = owner instanceof Player
				|| owner instanceof OwnableEntity ownable && ownable.getOwner() instanceof Player;
		if (wearForThisOwner) {
			boolean broke = owner instanceof ServerPlayer serverOwner
					? DiscOrbit.wear(serverOwner, this.getOrbitId(), 1)
					: DiscOrbit.wearMob(owner, this.getOrbitId(), 1);
			if (broke) {
				this.discard();
			}
		}
		return false;
	}

	/** 撞到盾牌：沿「盾 → 飞盘」方向外推一段，然后再慢慢回到环绕轨道（不动索敌）。 */
	private void bounceOff(LivingEntity target) {
		Vec3 away = this.position().subtract(target.position());
		if (away.lengthSqr() < 1.0E-6D) {
			away = this.position().subtract(target.getEyePosition());
		}
		if (away.lengthSqr() < 1.0E-6D) {
			away = new Vec3(0.0D, 1.0D, 0.0D);
		}
		this.bounceVec = away.normalize().scale(1.4D);
		this.bounceTicks = BOUNCE_TICKS;
	}

	/**
	 * <b>激流</b>：在水 / 雨天命中时触发（没有附魔或条件不满足则什么都不做）。
	 *
	 * <ul>
	 *   <li><b>三叉戟</b>：进入「长距离冲刺」—— 沿突刺方向再冲 {@code 12 + 6n} 格，
	 *       像原版激流那样把人带着飞出去，返回 {@code true} 让调用方保留冲刺状态；</li>
	 *   <li><b>普通飞盘</b>：保持原来的「把目标推出去」效果，返回 {@code false}。</li>
	 * </ul>
	 *
	 * @return 是否进入三叉戟激流长冲刺（true ⇒ 本次命中不结束冲刺）
	 */
	private boolean tryRiptide(ServerLevel level, LivingEntity owner, ItemStack stack, LivingEntity target) {
		int riptide = DiscOrbit.level(level.registryAccess(), enchantCarrier(owner, stack), DiscOrbit.RIPTIDE);
		if (riptide <= 0) {
			return false;
		}
		if (!owner.isInWater() && !level.isRainingAt(target.blockPosition())) {
			return false;
		}
		Vec3 dir = this.getDeltaMovement();
		if (dir.lengthSqr() < 1.0E-6D) {
			dir = target.position().subtract(owner.position());
		}
		if (dir.lengthSqr() < 1.0E-6D) {
			return false;
		}
		dir = dir.normalize();

		if (this.isTrident()) {
			// 激起长冲刺：锁定当前突刺方向，装填剩余距离，切到激流相位。
			this.riptideDirection = dir;
			this.riptideRemaining = RIPTIDE_DASH_BASE + RIPTIDE_DASH_PER_LEVEL * riptide;
			this.lungePhase = PHASE_TRIDENT_RIPTIDE;
			level.playSound(null, target.getX(), target.getY(), target.getZ(),
					FullFunnyModSounds.DISC_RIPTIDE.get(), SoundSource.PLAYERS, 0.9F, 1.0F);
			level.sendParticles(ParticleTypes.SPLASH, target.getX(), target.getY(0.5D), target.getZ(),
					12, 0.3D, 0.2D, 0.3D, 0.15D);
			return true;
		}

		// 普通飞盘：原样把目标推出去。
		double strength = 1.1D + 0.35D * riptide;
		target.push(dir.x * strength, 0.22D, dir.z * strength);
		target.hurtMarked = true;
		level.playSound(null, target.getX(), target.getY(), target.getZ(),
				FullFunnyModSounds.DISC_RIPTIDE.get(), SoundSource.PLAYERS, 0.7F, 1.0F);
		level.sendParticles(ParticleTypes.SPLASH, target.getX(), target.getY(0.5D), target.getZ(),
				12, 0.3D, 0.2D, 0.3D, 0.15D);
		return false;
	}

	/**
	 * <b>不参与准星拾取</b>（{@code false}）—— 环绕中的飞盘 / 三叉戟对右键（与左键）“透明”。
	 *
	 * <p>★ 玩家要求：「熔炉和玩家之间隔着一枚跟随飞盘时，右击飞盘也要能和熔炉交互」。
	 *
	 * <p>原版 {@code Minecraft#pick} 的实体拾取用的是
	 * {@code ProjectileUtil#getEntityHitResult(..., e -> e.isPickable(), ...)}，这里返回 {@code true}
	 * 时准星会被这枚环绕体挡住：{@code hitResult} 变成 {@code EntityHitResult}（环绕体），
	 * 而 {@code Minecraft#startUseItem} 对 {@code ENTITY} 分支只会走
	 * {@code interactAt / interact}，<b>根本不会再去试方块</b> —— 于是熔炉、箱子、
	 * 工作台、拉杆全都点不开，看起来就像“飞盘把手挡住了”。
	 *
	 * <p>改成 {@code false} 之后，实体拾取会直接跳过它，准星穿过去落到后面的方块 / 生物上：
	 * <ul>
	 *   <li><b>方块交互</b>恢复正常（这正是玩家反馈的问题）；</li>
	 *   <li><b>生物</b>也能正常交互 / 标记 —— 环绕体原来会挡住「潜行右键点名」与
	 *       「超新星巨锤标组」用的 {@code mc.hitResult}；</li>
	 *   <li>左键也不会再点到它。不亏：环绕体本来就
	 *       {@link #hurtServer} 恒返回 {@code false}（打不动、也不掉血）。</li>
	 * </ul>
	 *
	 * <p>顺带影响 {@code Entity#canBeHitByProjectile()}（= {@code isAlive() && isPickable()}）：
	 * 箭矢 / 弹射物会从环绕体中间穿过去，不会莫名被一枚贴着自己转的盘子挡下来。
	 */
	@Override
	public boolean isPickable() {
		return false;
	}

	/**
	 * 环绕体不是可击杀实体：外部伤害一律无效（耐久只由它自己攻击时扣）。
	 */
	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
		return false;
	}

	@Override
	public boolean isNoGravity() {
		return true;
	}

	@Override
	public InterpolationHandler getInterpolation() {
		return this.interpolation;
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		input.read("Item", ItemStack.CODEC).ifPresent(this::setStack);
		this.setOrbitId(input.getStringOr("OrbitId", ""));
		this.setLoyalty(input.getIntOr("Loyalty", 0));
		this.orbitIndex = input.getIntOr("OrbitIndex", 0);
		this.attackIntervalTicks = input.getIntOr("AttackInterval", DISC_ATTACK_INTERVAL);
		this.eliteBaseDamage = input.getFloatOr("EliteBaseDamage", 0.0F);
		if (input.getStringOr("Owner", "").length() > 0) {
			try {
				this.ownerUUID = UUID.fromString(input.getStringOr("Owner", ""));
			} catch (IllegalArgumentException ignored) {
				this.ownerUUID = null;
			}
		}
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		if (!this.getStack().isEmpty()) {
			output.store("Item", ItemStack.CODEC, this.getStack());
		}
		output.putString("OrbitId", this.getOrbitId());
		output.putInt("Loyalty", this.getLoyalty());
		output.putInt("OrbitIndex", this.orbitIndex);
		output.putInt("AttackInterval", this.attackIntervalTicks);
		output.putFloat("EliteBaseDamage", this.eliteBaseDamage);
		if (this.ownerUUID != null) {
			output.putString("Owner", this.ownerUUID.toString());
		}
	}
}
