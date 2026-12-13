package full_funny.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.core.dispenser.OptionalDispenseItemBehavior;
import net.minecraft.core.dispenser.ProjectileDispenseBehavior;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
// 26.1.2：弹射物类按类型拆到子包里（arrow / hurtingprojectile / throwableitemprojectile）
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.SpectralArrow;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ProjectileItem;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
// 26.1.2：实体存档读写改成 ValueOutput / ValueInput，TagValueOutput / TagValueInput
// 就是「以 CompoundTag 为底」的那一套实现（与 WhirlwindLauncherExtras 里的用法一致）
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import org.joml.Vector3f;

// 26.1.2：@Nullable 注解从 javax.annotation 换成 org.jspecify.annotations
import org.jspecify.annotations.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModEntities;
import full_funny.procedures.IceSubBlockRules;

/**
 * 「旋风发射器」的<b>开火</b>：把弹药槽里的那一个物品变成弹射物、按玩家定的弹道射出去，
 * 并在飞行期间给它拖尾。
 *
 * <h2>玩家定的规则（原话）</h2>
 * <blockquote>
 *   「不同于其他发射器，它只能发射一种物品（= 只有 1 格弹药槽）；
 *    同时由它发射的任何实体都是以 0 开始加速、无视重力、加速度为 {@code 0.4 * 原本初速度}、
 *    最大速度不超过那个初速度的 3 倍。」
 * </blockquote>
 * 其中「原本初速度」= 原版发射器的出膛速度（{@code 1.1} 格/刻）的 <b>1.6 倍</b>
 * （★ 本轮由 1.5 提到 1.6：玩家要求「略微增加射出实体的初速度，只要能够射出去就行」）。
 *
 * <h2>★ 本单：取消「逐渐加速」，只保留「无视重力」</h2>
 * 玩家原话：「要不取消逐渐加速的机制 只保留无视重力」。
 * 于是弹射物<b>出膛就是巡航速度、整段飞行保持不变</b>：
 * <pre>
 *   v = 1.1 × 1.6 = 1.76 格/刻   ← 出膛那一刻就是它，之后每刻原样重写
 *   重力 = 关（每刻重申 noGravity，防别的逻辑改回去）
 * </pre>
 * 每刻把 {@code deltaMovement} 重写成「方向 × v」还有两个附带好处：
 * 抹掉了原版箭的 {@code 0.99/刻} 空气阻力（否则飞 100 格会掉到 36% 速度），
 * 也不会再出现「越飞越快、最后被方块/区块边界卡住而凭空消失」。
 * 上一版的 {@code ACCELERATION} / {@code MAX_SPEED} 两个常量已经删掉。
 *
 * <h2>★ 本轮新增：朝下（{@link Direction#DOWN}）这一档完全不同</h2>
 * 朝下时「出膛点在地面以下、正下方就是发射器自己的身位」，所以不能照搬水平那一套：
 * <ul>
 *   <li><b>风弹</b> ⇒ 不生成 {@code WindCharge} 实体，直接在发射器脚底「炸开」
 *       （{@code GUST_EMITTER_SMALL} + {@code GUST_EMITTER_LARGE} + {@code WIND_CHARGE_BURST}）
 *       并让发射器自己五格大跳（见 {@link WhirlwindLauncherEntity#windChargeLaunch}）。
 *       玩家要的是「风弹会击飞它，而不是用于修复旋风的不透明度」——
 *       不生成风弹实体就同时避开了 {@code WhirlwindLauncherWindRefill} 的补风判定；</li>
 *   <li><b>冰块</b> ⇒ 仍生成本模组的 {@link IceEntity}（玩家在设计里把它定为弹射物），
 *       出生点由 {@link #downwardProjectileSpawn} 找空位；它和其它方向一样吃本类的
 *       匀速推进与改装附魔；</li>
 *   <li><b>TNT</b> ⇒ 生成<b>已点燃</b>的 {@link PrimedTnt}，出生点由
 *       {@link #downwardTntSpawn} 找空位；之后交给原版 TNT 的重力与引信，
 *       不再掉成物品；</li>
 *   <li><b>其它物品</b> ⇒ 生成 {@link ItemEntity}（不是弹射物），出生点由
 *       {@link #downwardEjectPosition} 找空位、初速用原版「蹦出来」那一档，
 *       不套本类的匀速推进（否则会被钉进地里）。</li>
 * </ul>
 * 两档的细节与「为什么」都写在 {@link #fire} 的注释里。
 *
 * <h2>★ 本轮新增：水桶 / 岩浆桶先飞出去，命中方块再倒</h2>
 * 玩家原话：「任意水桶——物品实体击中方块——生成水 释放生物；岩浆桶——释放岩浆」。
 * 所以水桶（含鱼桶 / 美西螈桶 / 蝌蚪桶）和岩浆桶不再在出膛口立刻执行原版倒液体行为，
 * 而是作为 {@link ItemEntity} 带本类的匀速推进飞出去；{@link #onEntityTick} 每刻用
 * {@code xo/yo/zo → 当前坐标} 的线段找方块碰撞，命中那一刻才调用原版
 * {@link BucketItem#emptyContents} / {@link BucketItem#checkExtraContent}。
 * 这样鱼桶里的生物数据、命中面方向和「先看到桶飞过去、再出现水」的观感都保住了。
 *
 * <h2>为什么用「实体上的标记 + 每刻事件」而不是自定义实体类</h2>
 * 发射出来的东西必须是<b>原版实体</b>（玩家要求「按原版发射器规则转换」：箭→{@code Arrow}、
 * 雪球→{@code Snowball}、药水→{@code ThrownPotion}…），所以不可能继承出一个「带加速器的箭」。
 * 于是「匀速推进器」挂在实体自己身上：
 * <ul>
 *   <li>发射时往实体的 <b>Tags</b> 里加一个 {@link #LAUNCHED_TAG}（原版的 {@code Tags} 列表，
 *       零成本可查、随存档往返），细节（方向 / 速度 / 已飞刻数 / 有没有拖尾）写在
 *       {@code getPersistentData()} 的 {@link #LAUNCH_DATA} 子标签里；</li>
 *   <li>每刻在 {@link EntityTickEvent.Post} 里，凡是带着那个 tag 的实体就把速度推到下一档。
 *       <b>只用 tag 做初筛</b>：{@code Entity#entityTags()}（1.21.1 里叫 {@code getTags()}）
 *       返回的是实体本来就有的那个 {@code Set}
 *       （不分配、不建标签），所以「每刻扫全世界的实体」这件事不会给普通实体留下任何痕迹
 *       （{@code getPersistentData()} 是懒分配的，没被标记过的实体永远不会被分配）。</li>
 * </ul>
 *
 * <h2>什么时候结束推进</h2>
 * <ul>
 *   <li><b>撞到东西 / 停住</b>：判据见 {@code onEntityTick}（两套：{@code Entity#move} 置的碰撞旗标，
 *       外加「这一轮 tick 里它到底动没动」—— <b>箭必须靠后一条</b>，因为
 *       {@code AbstractArrow#tick} 的位移走 {@code setPos}，从不调用 {@code move()}，
 *       插进墙里时那两个旗标永远是 false）。这时交回原版物理（恢复重力、清掉速度），
 *       箭就正常「插在墙上」、物品正常掉在地上；</li>
 *   <li><b>没了</b>：被捡走 / 被移除时顺手把标记摘掉。</li>
 * </ul>
 * <b>★ 本轮去掉了「飞太久就停」这一条</b>：上一版有 {@code BOOST_MAX_TICKS = 200}（10 秒），
 * 到点就恢复重力 —— 玩家看到的就是「箭飞出去一阵子，然后掉到地上、过一阵子消失」。
 * 玩家要的是「无视重力」，所以加速只由<b>撞击</b>结束：飞多久都行，没撞到东西就不会掉下来。
 *
 * <h2>拖尾（玩家要求：只给本发射器射出的箭、白色 dust 粒子、向上漂浮）</h2>
 * 只有 {@link Arrow} / {@link SpectralArrow} 会拖尾（「所有类型的箭矢」= 普通箭 / 药水箭 /
 * 光灵箭都算，但三叉戟不算 —— 它不是箭）。做法是每刻沿「本刻走过的那一段」撒一串
 * <b>白色</b>的 {@link net.minecraft.core.particles.ParticleTypes#DUST} 粒子
 * （{@code dust_color}，颜色 {@link #TRAIL_COLOR} = 纯白），并让每一颗都带着
 * <b>向上的初速度</b>（{@link #TRAIL_RISE}）慢慢飘上去。取消加速之后每一刻的段长都是
 * 恒定的一格多一点，所以拖尾是一条<b>密度均匀</b>的白线（不再有「起步稀疏、飞起来变密」）。
 *
 * <h3>★ 为什么是「一颗一个包」而不是一次喷一串</h3>
 * {@code sendParticles(type, x, y, z, count, dx, dy, dz, speed)} 的 {@code speed}
 * 在客户端被当成<b>高斯散布</b>的尺度（速度三轴各自 {@code random.nextGaussian() * speed}，
 * 均值恒为 0，见 {@code ClientPacketListener#handleParticleEvent} 的 {@code count > 0} 分支），
 * 也就是说<b>「向上」这件事根本传不过去</b>。但同一个方法在 {@code count == 0} 时走的是另一条路：
 * 客户端只生成<b>一个</b>粒子、速度就是 {@code (speed·dx, speed·dy, speed·dz)}
 * —— 完全由服务端指定。所以「向上漂浮」只能靠 {@code count = 0} 一颗一颗地发，
 * 每颗的初速度都朝着上（横向再给一点随机，免得像一根竖线）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherFiring {

	/**
	 * 原版 {@link DispenseItemBehavior} 在生成「回退物品」/ 生物时，经常会先生成在
	 * 假发射器的输出点（离发射器很近）。这段时间允许实体与发射器碰撞箱相交，
	 * 否则 {@link WhirlwindLauncherZone} 会把原版效果本应生成的实体直接取消掉。
	 *
	 * <p>只在调用原版行为的极短窗口里为 true；无限套娃用深度计数，异常时也能正确恢复。
	 */
	private static final ThreadLocal<Integer> VANILLA_DISPENSE_SPAWN_DEPTH = ThreadLocal.withInitial(() -> 0);

	private WhirlwindLauncherFiring() {
	}

	// ------------------------------------------------------------------
	// 弹道数值
	// ------------------------------------------------------------------

	/** 原版发射器的出膛速度（{@code ProjectileDispenseBehavior} 的 {@code DispenseConfig} 默认 {@code power = 1.1}）。 */
	public static final double VANILLA_DISPENSER_POWER = 1.1D;

	/** 玩家要求：初速度取原版的 1.5 倍。<b>★ 本轮改成 1.6 倍</b>（玩家：「略微增加…只要能够射出去就行」）。 */
	public static final double BASE_SPEED_MULTIPLIER = 1.6D;

	/**
	 * <b>巡航速度</b> v = 1.76 格/刻（= 原版发射器 1.1 × 1.6）。
	 *
	 * <p><b>★ 本单：取消「逐渐加速」</b>（玩家：「要不取消逐渐加速的机制 只保留无视重力」）。
	 * 出膛那一刻就是它，之后每刻由 {@link #onEntityTick} 原样重写成「方向 × v」：
	 * 既不会被原版箭的 {@code 0.99/刻} 阻力拖慢，也不会再加速到上一版的 3×v（5.28）——
	 * 那个速度下弹射物容易在区块边界 / 方块碰撞上被卡住而「凭空消失」。
	 *
	 * <p>上一个版本的 {@code ACCELERATION}（0.4 × v）与 {@code MAX_SPEED}（3 × v）已删除；
	 * 以后要调快慢只改 {@link #BASE_SPEED_MULTIPLIER} 这一个数。
	 */
	public static final double BASE_SPEED = VANILLA_DISPENSER_POWER * BASE_SPEED_MULTIPLIER;

	// ★ 「最多推进 200 刻」那条上限在上一轮就删掉了：玩家要的是「无视重力」，
	//   上限一到就恢复重力 ⇒ 箭会掉到地上（正是玩家报过的 bug）。
	//   现在推进只由「撞到东西 / 停住」结束，见 onEntityTick。

	/**
	 * 出膛点在实体碰撞箱<b>外面</b>留出的净空（格）。
	 *
	 * <p><b>这个值不是随便取的</b>：掉落物 / 弹射物必须生成在发射器碰撞箱<b>之外</b>，
	 * 否则会被 {@link WhirlwindLauncherZone#onEntityJoin} 的占位区保护当成「在发射器身位里生成实体」
	 * 直接取消（那条保护是玩家要求的，回收掉落物也踩过同一个坑；{@code fire} 里还有一层兜底：
	 * 真的被取消就把弹药原样还回槽里）。
	 *
	 * <p>取值 = <b>最宽的弹射物半径 + 余量</b>：箭（{@code AbstractArrow}）的碰撞箱是
	 * 0.5 × 0.5 ⇒ 半径 0.25；再加 0.25 的余量 ⇒ 0.5。因为出膛点是「从碰撞箱面往外量这个净空」
	 * （见 {@link #muzzlePosition}），所以这个数对<b>所有</b>弹射物都安全，
	 * 而对齐到格中心时水平距离正好是 {@code 0.5 + 0.5 = 1.0} 格。
	 *
	 * <p><b>★ 本单：0.35 → 0.5（玩家：「让发射的实体位置距离旋风发射器再远 0.15 格，
	 * 不然发射会浮空后消失」）。</b> 0.35 时箭的碰撞箱虽然已经在方块碰撞箱外，
	 * 但只差 0.1 格就贴上发射器自己的碰撞箱（1.0 × 1.375 × 1.0）——
	 * 只要弹射物在这一刻有任何一点向内的速度 / 实体被挤回一点，就会立刻被
	 * {@code noPhysics=false} 的发射器判定成「卡在实体里」而停住（看起来就是浮空不动然后消失）。
	 * 多留 0.15 格之后，出膛点离方块面 0.5 格，箭的碰撞箱整圈都还有 0.25 格余量。
	 */
	public static final double MUZZLE_CLEARANCE = 0.5D;

	/**
	 * 水平朝向时出膛点的<b>基础高度</b>（相对实体脚底，格）。
	 *
	 * <p>玩家要求：出膛点 y = <b>实体 y + 1 + 本体上下浮动的值</b>（见 {@link #muzzlePosition}）。
	 * 所以这里取 1.0，再叠加 {@link WhirlwindLauncherEntity#bobOffset()} ——
	 * 本体（{@code block}）每刻在 ±{@link WhirlwindLauncherEntity#BOB_AMPLITUDE} 内轻微上下浮，
	 * 出膛点跟着一起浮，弹射物才会从「画面里喷嘴所在的高度」出去，而不是从半空固定的某点出去。
	 *
	 * <p>纯观感值，不影响弹道（方向由 {@code facing} 决定，与出膛点无关）。
	 */
	public static final double MUZZLE_Y = 1.0D;

	/** 拖尾密度：每飞过 1 格撒几个粒子（每颗 = 1 个包，见类注释的「一颗一个包」）。 */
	public static final double TRAIL_PARTICLES_PER_BLOCK = 1.0D;

	/** 拖尾单刻粒子数上限（5.28 格/刻 ⇒ 每刻最多这么多颗，也就是最多这么多包）。 */
	public static final int TRAIL_MAX_PARTICLES = 6;

	/** 拖尾粒子的颜色：纯白（玩家要求「白色 dust_color 粒子」）。 */
	public static final Vector3f TRAIL_COLOR = new Vector3f(1.0F, 1.0F, 1.0F);

	/**
	 * {@link #TRAIL_COLOR} 的 ARGB 形式（26.1.2 的 {@code DustParticleOptions} 要 int 颜色）。
	 *
	 * <p>不直接改 {@link #TRAIL_COLOR} 的类型：它是 {@code public} 常量，
	 * 保持 {@code Vector3f} 可以让对外 API 与 1.21.1 那份完全一致。
	 * 数值上也没有偏差：1.21.1 的 {@code DustParticleOptions} 直接吃 {@code Vector3f}
	 * （浮点通道），26.1.2 改成 8 位 ARGB（{@code ARGB#as8BitChannel} = floor(通道 × 255)）；
	 * 本常量是<b>纯白</b> (1, 1, 1) ⇒ 255 ⇒ 1.0，两种表示完全相等。
	 */
	private static int trailColorArgb() {
		return ARGB.colorFromFloat(1.0F, TRAIL_COLOR.x, TRAIL_COLOR.y, TRAIL_COLOR.z);
	}

	/**
	 * 拖尾粒子的大小（dust 自带的 {@code scale}）。
	 *
	 * <p>它同时决定<b>寿命</b>：{@code DustParticleBase} 里
	 * {@code lifetime = max(8/(random·0.8+0.2) · scale, 1)}，也就是 {@code scale = 1} 时
	 * 活 8~40 刻。箭最快 5.28 格/刻，40 刻的尾迹会长达 ~200 格，太长了；
	 * 取 0.6 ⇒ 活 5~24 刻（满速时尾迹约 25~120 格），观感正好，粒子本身也不至于糊成一块。
	 */
	public static final float TRAIL_SCALE = 0.6F;

	/**
	 * 粒子束单颗的直径（格）：全尺寸那一头。
	 *
	 * <p>原版 dust 的 {@code scale} 由它换算（{@link #DUST_QUAD_UNIT}），
	 * 默认 0.16 格 ≈ {@code scale 2.1}。注意 {@code DustParticleBase} 里
	 * {@code lifetime = 8/(random·0.8+0.2) · scale} —— 粒径越大活得越久，
	 * 所以这个值也别调太大，否则粉尘会在空中挂好几秒（整根柱子糊住）。
	 */
	private static final double BEAM_FULL_SIZE = 0.16D;

	/** 粒子束末端的最小粒径比例：末端渐隐只剩这么大。 */
	private static final double BEAM_TIP_RATIO = 0.30D;

	/**
	 * 粒子束末端渐隐段的长度（格）：这一段里粒径线性收小到 {@link #BEAM_TIP_RATIO}。
	 *
	 * <p>★ 本轮：玩家要求「删除关于粒子束的配置项」—— 它从配置项退回成代码常数（2 格），
	 * 玩家不再能改，但渐隐的观感保持不变。
	 */
	private static final double BEAM_FADE_BLOCKS = 2.0D;

	/** 原版 dust 的「scale → 实际大小」换算：{@code quadSize = 0.1 × 0.75 × scale}。 */
	private static final double DUST_QUAD_UNIT = 0.075D;

	/**
	 * 每颗拖尾粒子「向上漂浮」的初速度 —— <b>注意单位</b>。
	 *
	 * <p>{@code sendParticles} 的 {@code speed} 只是<b>倍率</b>，真正写进包里的速度是
	 * {@code speed · 偏移}（这里 {@code speed = 1}，偏移就是本常量）；而客户端
	 * {@code DustParticleBase} 会把它<b>再乘 0.1</b>，之后每刻被 {@code friction = 0.96} 衰减。
	 * 于是：本刻真实上升速度 = {@code 0.1 · TRAIL_RISE} = 0.04 格/刻，
	 * 整条寿命里总共飘起 {@code 0.04 / (1 - 0.96) = 1.0} 格 —— 正是「慢慢浮上去」的观感。
	 */
	public static final double TRAIL_RISE = 0.4D;

	/** 拖尾粒子的横向随机初速度（同样要乘 0.1，见 {@link #TRAIL_RISE}）：让上升不是一根竖线。 */
	public static final double TRAIL_DRIFT = 0.25D;

	/** 拖尾粒子的位置抖动（格）：只让「一条线」有一点点粗，不散成一团。 */
	public static final double TRAIL_SPREAD = 0.06D;

	/**
	 * 朝上打击的弹药拖尾密度：每飞过 1 格撒几团 {@code CLOUD}。
	 *
	 * <p>比白色 dust 拖尾（{@link #TRAIL_PARTICLES_PER_BLOCK}）稍密一点：CLOUD 本身散、寿命短，
	 * 密度低了拖尾会断成一截一截，看不出「弹药在拖着一条雾」。
	 */
	private static final double CLOUD_TRAIL_PER_BLOCK = 1.2D;
	/**
	 * 竖直检索 / 下落每刻最多喷几颗拖尾。
	 *
	 * <p>★ 本轮：检索速度提到 {@link #SCAN_SPEED}（67 格/刻），原来的 32 颗只够铺 27 格，
	 * 剩下的会断成一串点；按 {@link #CLOUD_TRAIL_PER_BLOCK}（1.2 颗/格）67 格需要 81 颗，
	 * 上限取 96。下落段（约 23 格/刻）也走同一套密度 ⇒ 两段的拖尾看起来是同一种「雾带」，
	 * 而不是下落时凭空冒出一根粒子柱。
	 */
	private static final int SCAN_TRAIL_MAX_PARTICLES = 96;

	// ------------------------------------------------------------------
	// 打火石（改装槽里放打火石时，弹药出膛带火）
	// ------------------------------------------------------------------

	/**
	 * 打火石点燃时间：<b>8 秒</b>。
	 *
	 * <p>这个数与玩家用打火石右击生物完全一致（{@code FlintAndSteelItem#interactLivingEntity}
	 * 里的 {@code entity.igniteForSeconds(8.0F)}）。弹射物 / 物品实体也用同一个值，
	 * 于是「出膛那一刻被点燃」在客户端能看到火苗，生物则和玩家亲手点的一样。
	 */
	public static final int FLINT_FIRE_TICKS = 8 * 20;

	/**
	 * 被改装槽打火石点燃的 {@link ItemEntity} 身上的标记。
	 *
	 * <p>物品实体原本会被火烧掉（{@code ItemEntity#tick} 在着火时每刻掉血），
	 * 玩家要求「发射子弹会被点燃但不会烧毁物品」—— 所以这一类物品在火灭之前
	 * {@code setInvulnerable(true)}，由 {@link #onEntityTick} 在火灭后恢复。
	 */
	private static final String FLINT_FIREPROOF_TAG = "full_funny:flint_fireproof";

	/**
	 * <b>★ 临时诊断开关</b>：为 {@code true} 时，每次推进的前 {@link #LAUNCH_TRACE_TICKS} 刻
	 * 会把「速度 / 坐标 / noGravity / onGround」打一行 INFO。
	 *
	 * <p>为什么需要它：玩家报「发射的实体还是受重力（飞一半掉下去）」，而无头自检里
	 * 箭的 {@code y} 是<b>恒定</b>的 —— 两边说法对不上时，只有玩家那一侧的真实日志能判定
	 * 到底是「真的在掉」还是「被某条判据提前结束了推进」。定位完把这里改回 {@code false} 即可
	 * （每发只多 {@value #LAUNCH_TRACE_TICKS} 行 INFO，不会刷屏）。
	 */
	public static final boolean LAUNCH_TRACE = false;

	/** 诊断窗口：只打前这么多刻（40 刻 ≈ 2 秒，足够看出有没有下坠 / 撞到东西）。 */
	public static final int LAUNCH_TRACE_TICKS = 40;

	// ------------------------------------------------------------------
	// 实体上的标记（见类注释）
	// ------------------------------------------------------------------

	/**
	 * 被本发射器射出去、正在被匀速推进的实体身上带的原版 {@code Tags} 字符串。
	 *
	 * <p><b>★ 本轮改成 {@code public}</b>：{@link WhirlwindLauncherWindRefill} 必须靠它把
	 * 「发射器自己射出去的风弹」和「玩家扔过来的风弹」分开 —— 否则自己射出的风弹会在
	 * 出膛那一刻被补风逻辑扫到（出膛点离碰撞箱 0.5 格，扫掠盒再放宽 0.3 格，正好压回来
	 * 0.05 格），当场被 {@code discard()} 并把不透明度回满。玩家报的「朝下射风弹会自动回满
	 * 所有不透明度」就是这条（日志里 {@code fire: ... payload=wind_charge} 之后 4ms 就出现
	 * {@code refill by wind charge}）。
	 */
	public static final String LAUNCHED_TAG = "full_funny:launched";

	/** {@code entity} 是不是「被某台旋风发射器射出去 / 正在被它推进」的那个实体。 */
	public static boolean isLaunchedByLauncher(Entity entity) {
		return entity.entityTags().contains(LAUNCHED_TAG);
	}

	/** 这一发是不是「改装槽里放了超新星巨锤」射出去的。 */
	public static boolean isSupernovaHammerShot(@Nullable Entity entity) {
		return entity != null && entity.entityTags().contains(SUPERNOVA_HAMMER_TAG);
	}

	/** 这一发携带的界限模糊等级；没有就是 0。 */
	public static int supernovaBlurryLevel(@Nullable Entity entity) {
		return entity == null ? 0 : entity.getPersistentData().getIntOr(SUPERNOVA_BLURRY_KEY, 0);
	}

	/**
	 * <b>★ 第 13 轮：发射器自己射出的风弹「不要补风」的显式标记。</b>
	 *
	 * <p>玩家原话：「自己射的风弹不补风，设置为在发射逻辑中直接设置」。
	 * 这个 tag 在 {@link #fire} 里、风弹生成之后立刻打上；{@link WhirlwindLauncherWindRefill}
	 * 扫掠前看到它就跳过。它比通用的 {@link #LAUNCHED_TAG} 更明确地表达「这是自己的风弹」，
	 * 将来若别的实体也带 {@code LAUNCHED_TAG}，补风逻辑仍然只认这一条。
	 */
	public static final String NO_WIND_REFILL_TAG = "full_funny:no_wind_refill";

	/** 改装槽里有超新星巨锤时，打在弹射物上的标记；击杀时据此走巨锤的复制体清理逻辑。 */
	public static final String SUPERNOVA_HAMMER_TAG = "full_funny:supernova_hammer_shot";

	/** 超新星巨锤上的界限模糊等级（0 = 没有），供击杀逻辑读取。 */
	public static final String SUPERNOVA_BLURRY_KEY = "SupernovaHammerBlurry";

	/** 发射器射出的末影珍珠：命中传送 / 128 格未命中返还。 */
	public static final String ENDER_PEARL_AMMO_TAG = "full_funny:ender_pearl_ammo";
	private static final String ENDER_PEARL_LAUNCHER_ID = "EnderPearlLauncherId";
	private static final String ENDER_PEARL_START_X = "EnderPearlStartX";
	private static final String ENDER_PEARL_START_Y = "EnderPearlStartY";
	private static final String ENDER_PEARL_START_Z = "EnderPearlStartZ";
	private static final String ENDER_PEARL_RETURNABLE = "EnderPearlReturnable";
	public static final double ENDER_PEARL_MAX_DISTANCE = 128.0D;
	private static final double ENDER_PEARL_MAX_DISTANCE_SQR =
			ENDER_PEARL_MAX_DISTANCE * ENDER_PEARL_MAX_DISTANCE;

	/** 回响碎片弹药：命中方块 / 被玩家拾取时，沿「发射位置 → 触发位置」补一道音爆。 */
	public static final String ECHO_AMMO_TAG = "full_funny:echo_ammo";
	/** 音爆的起点与发射者存在独立子标签里（{@link #LAUNCH_DATA} 会在 {@link #endBoost} 里被清掉）。 */
	private static final String ECHO_DATA = "full_funny:echo_launch";
	private static final String ECHO_FROM_X = "FromX";
	private static final String ECHO_FROM_Y = "FromY";
	private static final String ECHO_FROM_Z = "FromZ";
	/** 绑定者的 UUID 字符串；空串 = 没有绑定者，音效落在发射器身上。 */
	private static final String ECHO_SHOOTER = "Shooter";
	/** 音爆线的最大长度（格）：再远就只画前这么长，避免一个包塞几百颗粒子。 */
	private static final double ECHO_BEAM_MAX_LENGTH = 64.0D;

	/** 细节状态（方向 / 速度 / 刻数 / 拖尾）在 {@code getPersistentData()} 里的键。 */
	public static final String LAUNCH_DATA = "full_funny:launch";

	private static final String KEY_DX = "Dx";
	private static final String KEY_DY = "Dy";
	private static final String KEY_DZ = "Dz";
	private static final String KEY_SPEED = "Speed";
	private static final String KEY_TICKS = "Ticks";
	private static final String KEY_TRAIL = "Trail";
	/** 拖尾用 CLOUD 雾（朝上挖穿流程的弹药，与风柱同一套粒子），而不是默认的白色 dust。 */
	private static final String KEY_CLOUD_TRAIL = "CloudTrail";
	/** 可选：推进多少刻后自动收尾（没写这个键 = 永不自动收尾，现有弹射物都走这条）。 */
	public static final String KEY_MAX_TICKS = "MaxTicks";
	/**
	 * 「落地后把箭矢摆成头朝下」的一次性待办标记。
	 *
	 * <p>为什么要跑到下一轮的 {@code Post} 才落笔：{@link #endBoost} 是在
	 * {@code EntityTickEvent.Pre} 里调的，而原版 {@code AbstractArrow#tick} 紧接着
	 * 会用 {@code lerpRotation} 再算一遍朝向，Pre 里设的值会被它改掉。
	 * 只有在实体自己 tick 完之后（{@code Post}）写，才是最终朝向。
	 */
	private static final String KEY_LANDED_POSE = "LandedPose";

	/**
	 * 方块弹药「已经由本类放回世界」的一次性标记（见 {@link #settleFallingBlock}）。
	 *
	 * <p>为什么需要它：{@link #endBoost} 在一条弹道上<b>可能被调用多次</b>
	 * （Pre 里的状态机一次、Post 里的收尾一次），而「放方块」不是幂等操作 ——
	 * 第二次会往上一格再放一块。标记写在实体自己的 {@code persistentData} 里，
	 * 实体被 {@code discard()} 之后这份数据仍然能读能写，正好用来去重。
	 */
	private static final String KEY_BLOCK_SETTLED = "BlockSettled";

	/**
	 * 「这个 {@link FallingBlockEntity} 是发射器打出去的方块弹药」的标记（见 {@link #createFallingBlock}）。
	 *
	 * <p>为什么不能只靠 {@link #LAUNCHED_TAG}：朝下发射的方块<b>不走</b>本类的恒速推进
	 * （出膛点在地里，只能给它一点「蹦出来」的小初速，之后交给原版自由落体），
	 * 因此没有那个 tag。但它同样要「砸到生物有伤害」，所以另打一个只表示
	 * 「这是我们的弹药」的标记。
	 */
	private static final String KEY_BLOCK_AMMO = "BlockAmmo";

	/**
	 * 方块弹药「已经命中过生物」的一次性标记。
	 *
	 * <p>只用来<b>去重伤害 / 反弹</b>（一发只砸一次生物、只反弹一次）。
	 * ★ 本单起它与「能不能破坏方块」再无关系 —— 方块弹药已经<b>不破坏任何方块</b>。
	 */
	private static final String KEY_BLOCK_AMMO_HIT = "BlockAmmoHitEntity";

	/**
	 * 方块弹药<b>命中生物</b>的判定范围：以弹体为中心 <b>1.4 × 1.4 × 1.4</b> 的立方体
	 * （玩家最初给的数），即半边长 {@code 0.7}。
	 *
	 * <p>飞行时还会把「本刻起点 → 本刻终点」一并包进来（见 {@link #blockAmmoSweepBox}），
	 * 所以一 tick 走 2~3 格也不会漏掉中间穿过的那只生物。
	 */
	private static final double BLOCK_AMMO_HIT_RANGE = 0.7D;

	/**
	 * 硬度为负（基岩 −1 一类）的方块当弹药时的伤害。
	 *
	 * <p>玩家规则：「−1 硬度可以破坏任何方块」—— 也就是说 −1 在<b>弹药侧</b>代表
	 * 「无限硬度」（原版里 −1 是「不可破坏」，那是<b>方块侧</b>的含义，两边正好反过来）。
	 * 无限硬度没有数值可写，伤害就取一个「碰到就没」的大数。
	 */
	private static final float BLOCK_AMMO_INFINITE_DAMAGE = 100.0F;
	/**
	 * 箭矢「箭头朝下」的 {@code xRot}。
	 *
	 * <p>箭矢的模型沿 +X，渲染时绕 Z 轴转 {@code xRot}：{@code -90} 就是把箭尖转到 −Y。
	 * 原版 {@code AbstractArrow#tick} 对坠落的箭算出来的也正是这个值
	 * （{@code atan2(vy, 水平速度)}，vy &lt; 0 ⇒ −90）。
	 */
	private static final float LANDED_ARROW_XROT = -90.0F;

	/** 朝上 / 朝下检索的竖直上限（玩家给的 340）。 */
	public static final int UPWARD_SCAN_MAX_Y = 340;

	/** 被发射的生物「免疫下一次伤害」的持久标记（一次伤害后清除）。 */
	public static final String NEXT_DAMAGE_IMMUNITY_KEY = "full_funny:next_damage_immune";

	/**
	 * <b>★ 本单：玩家把自己发射出去之后，「免疫下一次摔伤」的持久标记。</b>
	 *
	 * <p>玩家原话：「发射自己后免疫下一次摔伤，下落高度大于 0 且不是被攻击」。
	 * 语义拆成三条：
	 * <ol>
	 *   <li>发射那一刻在<b>被发射的玩家身上</b>写这个标记（{@link #fireCapturedPlayer}）；</li>
	 *   <li>{@code LivingFallEvent} 里读到它 ⇒ <b>取消这一次摔落伤害</b>并清掉标记
	 *       （下落高度 ≤ 0 时本来就没有伤害，标记照样消费掉）；</li>
	 *   <li>途中<b>被攻击</b>（任何非摔落来源的伤害）⇒ 直接清掉标记，
	 *       这一发落地就按正常规则结算摔伤 —— 见 {@code WhirlwindLauncherTopRide}。</li>
	 * </ol>
	 */
	public static final String LAUNCH_FALL_IMMUNITY_KEY = "full_funny:launch_fall_immune";

	// ------------------------------------------------------------------
	// 开火
	// ------------------------------------------------------------------

	/**
	 * 从 {@code launcher} 的弹药槽里取 <b>1 个</b>物品射出去。
	 *
	 * <p><b>弹药只在真的射出去之后才扣</b>：先 {@code split(1)} 拿在手上，等实体真的加进世界
	 * （{@code addFreshEntity} 返回 true）才算成功；被占位区保护 / 别的事件取消掉的话把那个物品
	 * 原样塞回槽里 —— 弹药绝不会因为「射失败」而消失。
	 *
	 * <p>槽空的时候什么都不射，但仍然播原版发射器那声「空响」（{@code levelEvent 1001}），
	 * 与 {@code DispenserBlock#dispenseFrom} 对空槽的处理完全一致（发光 + 后坐那一套动画
	 * 由实体自己播，与槽里有没有东西无关 —— 那是「收到红石信号」的反馈）。
	 *
	 * <h3>★ 本轮新增：朝下（{@link Direction#DOWN}）这一档</h3>
	 * 玩家原话：「它只能发射风弹，其他任何物品发射都是物品，且它发射的风弹会击飞它
	 * 而不是用于修复旋风的不透明度」。所以朝下时：
	 * <ul>
	 *   <li><b>风弹</b> ⇒ 不生成弹射物，直接在发射器脚底「炸开」并把它自己顶上去
	 *       （见 {@link WhirlwindLauncherEntity#windChargeLaunch}）。<b>为什么不生成
	 *       {@code WindCharge} 实体</b>：朝下时出膛点（{@code minY − 0.5}）在站立时
	 *       <b>位于地面方块内部</b>，真正生成的风弹会被 {@code WhirlwindLauncherWindRefill}
	 *       在第一次 tick 当成「补风」删掉（那正是玩家不要的「用于修复旋风的不透明度」），
	 *       或者埋在方块里炸开（粒子看不见）。所以这一档把「炸开」直接做在脚底，
	 *       粒子 / 音效与 {@code WindCharge#explode} 同一套；</li>
	 *   <li><b>TNT</b> ⇒ 生成<b>已点燃</b>的 {@link PrimedTnt}（不是掉落物），出生点由
	 *       {@link #downwardTntSpawn} 挑一个「不在方块里、也不在发射器身位里」的位置；
	 *       之后交给原版 TNT 的重力与引信；</li>
	 *   <li><b>其它任何物品</b> ⇒ 与「东西被发射出来」的直觉一致：生成 {@link ItemEntity}
	 *       （不是弹射物），而且<b>不套</b>本类那条「匀速 + 无重力」的推进 —— 朝下的出膛点
	 *       在地面里，套上向下的 1.76 格/刻会把物品钉进地里。物品改用原版发射器那种
	 *       「蹦出来」的小初速，出生点也由 {@link #downwardEjectPosition} 挑一个
	 *       「不在方块里、也不在发射器身位里」的位置（身位里的实体生成会被占位区保护取消）。</li>
	 * </ul>
	 *
	 * @return 真的射出去了（= 扣了 1 个弹药）
	 */
	public static boolean fire(ServerLevel level, WhirlwindLauncherEntity launcher) {
		return fire(level, launcher, null);
	}

	/**
	 * 和 {@link #fire(ServerLevel, WhirlwindLauncherEntity)} 同一条路，只是多带一个
	 * <b>「触发这次发射的玩家」</b>（左键那一路）。
	 *
	 * @param trigger 触发发射的玩家；{@code null} = 红石 / 定时等没有玩家的入口。
	 *                朝下射风弹时「要不要水平位移、朝哪个方向」都按<b>这个玩家</b>算
	 *                （见 {@link WhirlwindLauncherEntity#windChargeLaunch(ServerLevel, Player)}）：
	 *                以前认的是「主人」，可现在发射器<b>不需要绑定</b>，触发它的可能是别人，
	 *                按主人算就会出现「A 站在上面左键，发射器却朝着 B 的视线飞」。
	 */
	public static boolean fire(ServerLevel level, WhirlwindLauncherEntity launcher, @Nullable Player trigger) {
		Direction facing = launcher.getFacing();
		if (!WhirlwindLauncherEntity.isFiringFacing(facing)) {
			// 这里保留最后一道闸：将来若新增「不能发射」的朝向，红石 / 左键 / 右键
			// 任何入口都会在同一处被挡住（当前六个朝向都允许发射，见 isFiringFacing）。
			return false;
		}
		// ★ 本单：每次开火先读一次「改装物」快照（弓弩 / 无限 / 耐久 / 多重射击…都从这里来）。
		WhirlwindLauncherExtras.Snapshot extras = WhirlwindLauncherExtras.read(launcher);
		Container ammo = launcher.getAmmoContainer();
		// ★ 本次修复：捕获生物按朝向分两条路——
		//   · 朝上：保留原来的「落点检索 / 落点上方生成」流程；
		//   · 东南西北 + 朝下：像弹射物一样从出膛口沿朝向飞出去，不再送到落点；
		//     撞墙 / 落地后 onEntityTick 的 endBoost 会把重力还给它。
		//   两种情况都不再因为转向 / 非朝上发射而把生物放回原地。
		if (launcher.hasCapturedPlayer()) {
			// ★ 本单：弹药 = 玩家本人。玩家不能「存 NBT 再生成」，所以走专门的一路：
			//   把他从壳里放出来、摆到炮口、当弹体推出去。
			boolean fired = fireCapturedPlayer(level, launcher, facing, extras, trigger);
			if (fired) {
				WhirlwindLauncherExtras.wear(level, launcher, extras);
			}
			return fired;
		}
		if (launcher.hasCapturedEntity()) {
			boolean fired = facing == Direction.UP
					? fireUpwardCaptured(level, launcher, extras, trigger)
					: fireCapturedAmmo(level, launcher, facing, extras, trigger);
			if (fired) {
				WhirlwindLauncherExtras.wear(level, launcher, extras);
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] fire: launcher={} facing={} payload=captured_entity 改装物={} 无限={}",
						launcher.getId(), facing, extras.describe(), extras.infinite());
			}
			return fired;
		}
		ItemStack inSlot = ammo.getItem(WhirlwindLauncherEntity.AMMO_INDEX);
		if (inSlot.isEmpty()) {
			// 与原版一致：空槽只播「发射失败」的咔哒声，不发射任何东西。
			level.levelEvent(1001, BlockPos.containing(launcher.getX(), launcher.getY(), launcher.getZ()), 0);
			return false;
		}
		Vec3 muzzle = muzzlePosition(launcher, facing);
		// 先扣 1 个（原版 ProjectileDispenseBehavior 也是 item.shrink(1)），失败时再还回去。
		// ★ 改装槽里有「无限」时**不扣**：射出去的是它的副本
		//   （玩家：「无限附魔会让GUI内所有物品不会消耗」）。
		boolean projectileAmmo = isProjectileAmmo(inSlot);
		// ★ 玩家第 22 轮裁定：改装槽的「无限」只对弹射物弹药（含冰块 / 三叉戟 / 风弹）生效；
		//   方块、普通物品、刷怪蛋、TNT、桶这些仍然照常消耗。
		boolean infinite = extras.infinite() && projectileAmmo;
		// 方块弹药强度里的「数量」要用扣之前的整摞数量（玩家给的公式）。
		int ammoCount = inSlot.getCount();
		ItemStack payload = infinite ? inSlot.copyWithCount(1) : inSlot.split(1);
		if (!infinite) {
			ammo.setChanged();
		}

		// ---- ★ 冰块：SubBlock 从改装槽里取（见 findIceSubBlock）----
		// 朝下也照样取填装物：冰块在所有方向都是弹射物（玩家明确要求「冰块可以作为弹药」）。
		IceSubBlock iceSubBlock = payload.is(Items.ICE) ? findIceSubBlock(launcher) : null;
		// ---- ★ 先走原版发射器行为；只有没有原版行为 / 原版行为判定“没有效果”时，
		//      才交回本模组的弹射物 / 物品路径。TNT、冰块以及原版注册为“发射弹射物”的物品
		//      仍保留专用路径（速度、出生点、TNT 引信与 SubBlock 都由本类控制，效果本身与原版一致）。
		//
		// ★ 本轮新增的例外：水桶 / 岩浆桶。玩家要求「任意水桶——物品实体击中方块——生成水
		//   释放生物；岩浆桶——释放岩浆」，所以它们不能像其它原版行为那样在出膛口立刻倒出
		//   液体，而是先作为 ItemEntity 飞出去，命中方块的那一刻再调用原版桶的
		//   emptyContents / checkExtraContent。具体见 fireFluidBucket 与 onEntityTick。
		boolean fired;
		if (payload.getItem() instanceof full_funny.item.ThrowingDiscItem) {
			// ★ 玩家要求：旋风发射器也能像发射器那样发射飞盘。
			//   六个朝向都是直接沿朝向射出（不再走「朝上挖竖井」那套），
			//   弹道 / 射程倍率与发射器完全一致（见 DiscDispenseBehavior#launch）。
			fired = fireThrowingDisc(level, launcher, payload, facing, muzzle);
		} else if (facing == Direction.UP) {
			// ★ 本轮新增：朝上不是「简单地把物品射上天」，而是整套「挖穿两条竖井、
			//   在落点上方生成弹药」的流程。原版发射器行为 / 流体桶 / 弹射物分支都不走。
			fired = fireUpward(level, launcher, extras, payload, ammoCount, muzzle, trigger, infinite, iceSubBlock);
		} else if (isFluidBucket(payload)) {
			fired = fireFluidBucket(level, launcher, extras, payload, facing, muzzle, infinite, trigger);
		} else if (tryVanillaDispenseEffect(level, launcher, payload, facing, muzzle, infinite, extras)) {
			fired = true;
		} else if (facing == Direction.DOWN) {
			// 朝下：风弹自举 / 冰块是弹射物 / TNT 是已点燃实体 / 其它物品按物品掉出
			fired = fireDownward(level, launcher, extras, payload, muzzle, trigger, infinite, iceSubBlock);
		} else {
			fired = fireProjectiles(level, launcher, extras, payload, facing, muzzle, infinite, trigger, iceSubBlock);
		}
		if (fired) {
			// ★ 冰块真的射出去了才扣填装物；「无限」时一切 GUI 物品都不消耗。
			//   多发（多重射击）也只扣 1 个，和玩家手扔冰块的规则一致。
			if (iceSubBlock != null && !infinite) {
				consumeIceSubBlock(launcher, iceSubBlock);
			}
			// ★ 本单：真的射出去了才磨损 GUI 里的物品（改装槽带「无限」时 wear 内部直接返回）。
			WhirlwindLauncherExtras.wear(level, launcher, extras);
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] fire: launcher={} facing={} payload={} muzzle=({}, {}, {}) 改装物={} 无限={} 冰弹填装物={}",
					launcher.getId(), facing, payload.getItem(), fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z),
					extras.describe(), infinite,
					iceSubBlock != null ? iceSubBlock.stack().getItem() : "-");
		}
		return fired;
	}

	/**
	 * <b>飞盘弹药</b>：和发射器完全同一套（{@link DiscDispenseBehavior#launch}），
	 * 只有回程目标不同 —— 这里记这台发射器的 UUID，飞完会飞回来、优先塞回弹药槽。
	 *
	 * <p>玩家要求「旋风发射器也能像发射器这样发射飞盘」：射程同样是原射程的 0.25 倍、
	 * 同样是直接生成一枚 {@link ThrowingDiscEntity}（末影盘则连飞行都省掉）。
	 */
	private static boolean fireThrowingDisc(ServerLevel level, WhirlwindLauncherEntity launcher,
			ItemStack payload, Direction facing, Vec3 muzzle) {
		Vec3 dir = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ());
		ThrowingDiscEntity disc = DiscDispenseBehavior.launch(level, payload, muzzle, dir);
		// ★ launch 可能在「出手即碎（耐久耗尽）」时返回 null —— 那也算打出去了（弹是消耗掉的），
		//   只是没有实体回程。这里不能 NPE，也不能把弹药当成没发射。
		if (disc != null) {
			disc.setLauncherReturn(launcher.getUUID());
		}
		return true;
	}

	/**
	 * 先用<b>原版发射器行为</b>处理这次弹药；没有原版效果时返回 {@code false}，
	 * 让 {@link #fire} 继续走本模组原来的弹射物 / 物品发射路径。
	 *
	 * <p>规则（玩家原话：「发射的使用物品先看看原版效果 然后用原版效果 没有效果发射物品」）：
	 * <ol>
	 *   <li>{@link DispenserBlock#DISPENSER_REGISTRY} 里<b>有专用行为</b>的物品（水桶、打火石、骨粉、
	 *       船、盔甲架、刷怪蛋、蜂蜜块…）⇒ 用一个临时 {@link BlockSource} 执行原版行为。
	 *       效果发生的位置就是当前朝向的出膛口外侧一格（朝上时会再往上让一格）；</li>
	 *   <li>行为<b>成功</b>（返回的堆叠变了 / 空掉，或是 {@link OptionalDispenseItemBehavior}
	 *       标记成功）⇒ 本次发射已处理，剩余物（空桶、玻璃瓶、受损的工具）放回弹药容器；</li>
	 *   <li>行为<b>没有效果</b>（例如打火石点不着、骨粉催不了）⇒ 返回 {@code false}，
	 *       由调用方按「发射物品」处理；</li>
	 *   <li>注册表里<b>没有专用行为</b>（{@code get} 落到默认的
	 *       {@link DefaultDispenseItemBehavior}）⇒ 返回 {@code false}。默认行为只会把物品
	 *       实体丢在目标格，这不是「原版效果」，而是「没有效果 ⇒ 发射物品」里那个「没有效果」。</li>
	 * </ol>
	 *
	 * <p>TNT、冰块、水桶 / 岩浆桶，以及原版注册了 {@link ProjectileDispenseBehavior}
	 * 的弹射物物品故意不在这里走原版行为：它们的效果分别是「已点燃 TNT / 冰弹 /
	 * 命中方块后倒出液体 / 弹射物」，但出生点、速度、引信、SubBlock 或命中时机
	 * 必须由本类控制；如果直接跑原版行为会把它们生成在发射器碰撞箱里、
	 * 在出膛口立刻倒出液体，或丢掉这些规则。注意<b>不是所有 {@link ProjectileItem}
	 * 都有原版发射器行为</b>（例如三叉戟），那种物品仍然走下面的「发射物品」路径。
	 *
	 * <p>临时 {@link DispenserBlockEntity} 不在世界里，只用来满足 {@link BlockSource} 的参数；
	 * {@link DispenseOnlyDispenserBlockEntity#insertItem} 永远拒绝插入，让原版行为在库存放不下时
	 * 正常走「生成掉落物」的兜底路径，而不是把回退物品塞进一个看不见的假库存。
	 *
	 * @return {@code true} = 原版行为已经处理（效果成功或原版回退物品已生成）；
	 *         {@code false} = 没有原版行为 / 原版行为没有效果，调用方继续发射物品
	 */
	private static boolean tryVanillaDispenseEffect(ServerLevel level, WhirlwindLauncherEntity launcher,
			ItemStack payload, Direction facing, Vec3 muzzle, boolean infinite,
			WhirlwindLauncherExtras.Snapshot extras) {
		Item item = payload.getItem();
		if (item == Items.TNT || item == Items.ICE || item == Items.ENDER_PEARL || isFluidBucket(payload)) {
			return false;
		}
		DispenseItemBehavior behavior = DispenserBlock.DISPENSER_REGISTRY.get(item);
		if (behavior == null || behavior == DispenseItemBehavior.NOOP) {
			return false;
		}
		// ★ 关键：原版注册表的<b>默认值</b>就是 DefaultDispenseItemBehavior —— 它对任何
		//   没有专用行为的物品只做一件事：「把物品实体丢到目标格」。这不是玩家说的
		//   「原版效果」，而是「没有效果 ⇒ 发射物品」里那个「没有效果」。
		//   不跳过它，石头 / 泥土 / 普通物品就永远不会走本模组的弹射物路径，只会被丢在
		//   发射器前面（玩家看到的就是「物品没飞出去，掉了」）。
		//   只跳过<b>精确的默认类</b>：船、盔甲架、骨粉、打火石这些专用行为都是它的子类，
		//   仍然按原版效果执行。
		if (behavior.getClass() == DefaultDispenseItemBehavior.class) {
			return false;
		}
		// 原版把“会变成弹射物”的物品注册成 ProjectileDispenseBehavior。
		// 这类物品不走这里的原版行为（否则出生点/速度会被原版覆盖），
		// 而是交给下面的自定义弹射物路径；效果仍然是原版的“发射弹射物”。
		if (behavior instanceof ProjectileDispenseBehavior) {
			return false;
		}

		// 原版行为的“目标格” = source.relative(facing)。先按出膛点求目标格；
		// 朝上时发射器高 1.375，目标格要从出膛点所在格的上一格算起，而不是从脚底算起。
		BlockPos muzzleBlock = BlockPos.containing(muzzle.x, muzzle.y, muzzle.z);
		BlockPos targetPos = facing == Direction.UP ? muzzleBlock.above() : muzzleBlock;
		// 发射器可能在两格之间（跟随玩家时尤其常见）。出膛点虽然已经在碰撞箱外，
		// 但目标整格仍可能和发射器碰撞箱相交；此时行为会在该格放方块 / 生成实体，
		// 被 WhirlwindLauncherZone 取消。沿朝向再让出若干格，直到整格离开身位。
		for (int i = 0; i < 4 && new AABB(targetPos).intersects(launcher.getBoundingBox()); i++) {
			targetPos = targetPos.relative(facing);
		}
		BlockPos sourcePos = targetPos.relative(facing.getOpposite());
		BlockState sourceState = Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, facing);
		DispenserBlockEntity dispenser = new DispenseOnlyDispenserBlockEntity(sourcePos, sourceState);
		dispenser.setLevel(level);
		BlockSource source = new BlockSource(level, sourcePos, sourceState, dispenser);

		// 传入副本：无论原版行为怎么 shrink / 改耐久，都不会碰真正的弹药槽。
		ItemStack before = payload.copyWithCount(1);
		ItemStack work = before.copy();
		ItemStack after = work;
		boolean optionalSuccess = false;
		// ★ 打火石：原版「刷怪蛋」行为会生成一只生物；这里先记下目标附近已有的生物 id，
		//   行为成功后再把「新出现的生物」按玩家用打火石右击的效果点燃。
		AABB spawnScanBox = new AABB(targetPos).inflate(6.0D);
		Set<Integer> livingBefore = extras.flintAndSteel() ? livingIds(level, spawnScanBox) : Set.of();
		try {
			pushVanillaDispenseSpawnBypass();
			after = behavior.dispense(source, work);
			if (behavior instanceof OptionalDispenseItemBehavior optional) {
				optionalSuccess = optional.isSuccess();
			}
		} catch (RuntimeException exception) {
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] vanilla dispense failed: item={} facing={} source={} target={}",
					item, facing, sourcePos, targetPos, exception);
			return false;
		} finally {
			popVanillaDispenseSpawnBypass();
		}
		if (after == null) {
			after = ItemStack.EMPTY;
		}

		// 原版行为可能是“成功但工具只掉耐久”（返回同一物品），也可能是
		// “失败且没生成任何东西”（返回原堆叠）——两者必须区分。
		boolean changed = !ItemStack.matches(before, after);
		if (!changed && !optionalSuccess) {
			FullFunnyMod.LOGGER.debug(
					"[whirlwind_launcher] vanilla dispense had no effect: item={} facing={} source={} target={}",
					item, facing, sourcePos, targetPos);
			return false;
		}

		// 原版发射器会把行为返回的剩余物放回自己的 9 格库存；
		// 这里放回弹药容器，并优先放回弹药槽。无限附魔不返还，否则会凭空多出物品。
		if (!infinite && !after.isEmpty()) {
			restoreDispenseRemainder(launcher, after);
		}
		// ★ 打火石：刷怪蛋 / 其它会生成生物的原版行为 —— 把这次新生成的生物点燃。
		if (extras.flintAndSteel()) {
			igniteNewLiving(level, spawnScanBox, livingBefore, extras);
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] vanilla dispense: launcher={} item={} facing={} source={} target={} optionalSuccess={} remainder={}",
				launcher.getId(), item, facing, sourcePos, targetPos, optionalSuccess,
				after.isEmpty() ? "-" : after.getItem());
		return true;
	}

	/** 把原版发射器行为的剩余物放回弹药容器；弹药槽为空时优先放回弹药槽。 */
	private static void restoreDispenseRemainder(WhirlwindLauncherEntity launcher, ItemStack remainder) {
		Container container = launcher.getAmmoContainer();
		ItemStack current = container.getItem(WhirlwindLauncherEntity.AMMO_INDEX);
		if (current.isEmpty()) {
			container.setItem(WhirlwindLauncherEntity.AMMO_INDEX, remainder.copy());
			container.setChanged();
			return;
		}
		if (ItemStack.isSameItemSameComponents(current, remainder)
				&& current.getCount() + remainder.getCount() <= current.getMaxStackSize()) {
			current.grow(remainder.getCount());
			container.setChanged();
			return;
		}
		launcher.restoreAmmo(remainder.copy());
	}

	/** 目标附近现有生物的 id 集合（只用于「原版行为生成了哪些新生物」的前后对比）。 */
	private static Set<Integer> livingIds(ServerLevel level, AABB box) {
		Set<Integer> ids = new HashSet<>();
		for (Entity entity : level.getEntities((Entity) null, box)) {
			if (entity instanceof LivingEntity) {
				ids.add(entity.getId());
			}
		}
		return ids;
	}

	/**
	 * 把原版行为这次<b>新生成</b>的生物点燃（模拟玩家用打火石右击它）。
	 *
	 * <p>刷怪蛋的发射器行为不是我们写的，无法在生成时拿到那只生物；所以用「行为前后
	 * 目标附近生物 id 的差集」定位。范围 6 格足够覆盖刷怪蛋 / 船 / 盔甲架等原版生成点。
	 */
	private static void igniteNewLiving(ServerLevel level, AABB box, Set<Integer> before,
			WhirlwindLauncherExtras.Snapshot extras) {
		for (Entity entity : level.getEntities((Entity) null, box)) {
			if (entity instanceof LivingEntity && !before.contains(entity.getId())) {
				applyFlintAndSteel(entity, extras);
			}
		}
	}

	/**
	 * 改装槽里任意一格有打火石 ⇒ 这次发射的弹药出膛带火。
	 *
	 * <p>玩家原话：「在改装物有打火石的情况下 弹药会被点燃 生物则在发射后模拟玩家打火石
	 * 右击生物的效果 发射子弹会被点燃但不会烧毁物品」。具体分三档：
	 * <ul>
	 *   <li><b>生物</b>（捕获生物 / 刷怪蛋生成的生物）⇒ {@code igniteForSeconds(8)}，
	 *       与 {@code FlintAndSteelItem#interactLivingEntity} 完全一致，并播放打火石音效；</li>
	 *   <li><b>物品实体</b>（普通物品 / 水桶 / 岩浆桶）⇒ 点燃 8 秒，同时加
	 *       {@link #FLINT_FIREPROOF_TAG} + {@code setInvulnerable(true)}，避免原版
	 *       {@code ItemEntity#tick} 把它烧掉；火灭后由 {@link #onEntityTick} 恢复；</li>
	 *   <li><b>弹射物</b>（箭 / 雪球 / 冰弹 / 药水…）⇒ 只写 {@code remainingFireTicks}，
	 *       箭会因此在命中时点燃目标（原版火矢那一条），物品不会被烧。</li>
	 * </ul>
	 *
	 * <p>TNT 例外：它本来就是「已点燃」的 {@link PrimedTnt}，不需要再点。
	 */
	private static void applyFlintAndSteel(Entity entity, WhirlwindLauncherExtras.Snapshot extras) {
		if (!extras.flintAndSteel() || entity instanceof PrimedTnt) {
			return;
		}
		if (entity instanceof LivingEntity living) {
			living.igniteForSeconds(8.0F);
			// 与玩家右击生物同一个音效 / 音高（FlintAndSteelItem#interactLivingEntity）。
			living.level().playSound(null, living.getX(), living.getY(), living.getZ(),
					SoundEvents.FLINTANDSTEEL_USE, SoundSource.PLAYERS, 1.0F,
					(living.level().getRandom().nextFloat() - living.level().getRandom().nextFloat()) * 0.2F + 1.0F);
			return;
		}
		if (entity instanceof ItemEntity itemEntity) {
			itemEntity.setRemainingFireTicks(FLINT_FIRE_TICKS);
			// 物品实体着火会每刻掉血（ItemEntity#tick）；玩家要求「不会烧毁物品」。
			// 用 invulnerable 挡住火焰伤害；火灭后 onEntityTick 会恢复。
			itemEntity.setInvulnerable(true);
			itemEntity.addTag(FLINT_FIREPROOF_TAG);
			return;
		}
		entity.setRemainingFireTicks(FLINT_FIRE_TICKS);
	}

	private static void pushVanillaDispenseSpawnBypass() {
		VANILLA_DISPENSE_SPAWN_DEPTH.set(VANILLA_DISPENSE_SPAWN_DEPTH.get() + 1);
	}

	private static void popVanillaDispenseSpawnBypass() {
		int depth = VANILLA_DISPENSE_SPAWN_DEPTH.get() - 1;
		if (depth <= 0) {
			VANILLA_DISPENSE_SPAWN_DEPTH.remove();
		} else {
			VANILLA_DISPENSE_SPAWN_DEPTH.set(depth);
		}
	}

	/** 原版发射器行为生成实体期间，允许它与发射器碰撞箱重叠（见字段注释）。 */
	static boolean isVanillaDispenseSpawnBypassActive() {
		return VANILLA_DISPENSE_SPAWN_DEPTH.get() > 0;
	}

	/**
	 * 原版是否真的会把这个物品<b>变成弹射物</b>。
	 *
	 * <p>不能只看 {@link ProjectileItem}：三叉戟也实现 {@code ProjectileItem}，但原版发射器
	 * <b>没有</b>注册它的 {@code DispenseItemBehavior}，所以原版只会把三叉戟当普通物品喷出来。
	 * 玩家要求「先看看原版效果……没有效果发射物品」，这里必须与注册表一致。
	 */
	private static boolean hasProjectileDispenseBehavior(Item item) {
		return item instanceof ProjectileItem
				&& DispenserBlock.DISPENSER_REGISTRY.get(item) instanceof ProjectileDispenseBehavior;
	}

	/** 本发射器应该按「弹射物」处理的弹药：原版会发射的 ProjectileItem，加上玩家指定的冰块。 */
	private static boolean isProjectilePayload(ItemStack payload) {
		return payload.is(Items.ICE) || payload.is(Items.ENDER_PEARL)
				|| hasProjectileDispenseBehavior(payload.getItem());
	}

	/**
	 * 改装槽「无限」只对<b>弹射物弹药</b>生效（玩家第 22 轮裁定）。
	 *
	 * <p>包括：原版发射器会发射的弹射物（箭 / 雪球 / 鸡蛋 / 药水 / 经验瓶 / 火焰弹 / 风弹…）、
	 * 冰块、三叉戟。方块、普通物品、刷怪蛋、TNT、桶不算 —— 它们照常从弹药槽扣 1 个。
	 */
	private static boolean isProjectileAmmo(ItemStack stack) {
		// ★ 飞盘也算弹射物弹药（玩家要求「旋风发射器也能像发射器那样发射飞盘」）：
		//   改装槽带「无限」时射出去的是副本、不从弹药槽扣。
		return isProjectilePayload(stack) || stack.is(Items.TRIDENT) || stack.is(Items.WIND_CHARGE)
				|| stack.getItem() instanceof full_funny.item.ThrowingDiscItem;
	}

	/**
	 * 水桶 / 岩浆桶（含鳕鱼桶、鲑鱼桶、河豚桶、热带鱼桶、美西螈桶、蝌蚪桶等
	 * {@link net.minecraft.world.item.MobBucketItem}）。
	 *
	 * <p>只看 {@link BucketItem#content} 的流体标签，因此模组注册的「水桶 / 岩浆桶」也会
	 * 自动走同一条「飞出去、命中方块再倒」的路径。空桶（{@code content = EMPTY}）、
	 * 细雪桶（{@code SolidBucketItem}，不是 {@link BucketItem}）不在这里处理：
	 * 它们仍然先走原版发射器行为。
	 */
	private static boolean isFluidBucket(ItemStack stack) {
		return stack.getItem() instanceof BucketItem bucket
				&& (bucket.content.is(FluidTags.WATER) || bucket.content.is(FluidTags.LAVA));
	}

	/**
	 * 发射<b>水桶 / 岩浆桶</b>：不再在出膛口立刻执行原版倒水 / 倒岩浆，而是把桶本身
	 * 作为 {@link ItemEntity} 以本模组的巡航速度射出去；命中方块时由
	 * {@link #onEntityTick} 调用 {@link BucketItem#emptyContents} 与
	 * {@link BucketItem#checkExtraContent}。
	 *
	 * <p>为什么是物品实体而不是 {@link Projectile}：玩家原话是「物品实体击中方块——
	 * 生成水、释放生物」。桶在飞行中仍然显示为桶的物品模型，命中后才生效；
	 * 鱼桶里的 {@code BUCKET_ENTITY_DATA} 也原样留在物品栈里，释放时不会丢失。
	 *
	 * <p>朝下这一档复用 {@link #downwardEjectPosition}：真正的出膛点在贴地时位于地面里，
	 * 必须先找身侧 / 下方的空位；之后方向仍然是竖直向下，下一 tick 撞到地面就倒出液体。
	 *
	 * @return 是否成功生成物品实体（失败时按「无限」规则退回弹药）
	 */
	private static boolean fireFluidBucket(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, Direction facing, Vec3 muzzle,
			boolean infinite, @Nullable Player trigger) {
		Vec3 direction = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ()).normalize();
		double speed = extras.speed(BASE_SPEED);
		Vec3 spawn = facing == Direction.DOWN ? downwardEjectPosition(launcher, muzzle) : muzzle;
		ItemEntity bucketEntity = new ItemEntity(level, spawn.x, spawn.y, spawn.z, payload.copyWithCount(1));
		// 飞行途中不能被玩家 / 漏斗半路捡走，否则「命中方块」永远不会发生。
		// 如果推进因为其它判据结束，endBoost 会把拾取延迟恢复成正常的 10 刻。
		bucketEntity.setNeverPickUp();
		bucketEntity.setNoGravity(true);
		bucketEntity.setDeltaMovement(direction.scale(speed));
		markLaunched(launcher, bucketEntity, direction, speed, false, extras);
		if (!level.addFreshEntity(bucketEntity)) {
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire: {} bucket addFreshEntity 被取消，弹药已退回（launcher={}）",
					payload.getItem(), launcher.getId());
			return false;
		}
		level.levelEvent(1002, BlockPos.containing(spawn.x, spawn.y, spawn.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire: launcher={} payload={} bucket projectile item at=({}, {}, {})"
						+ " facing={} speed={} trigger={}",
				launcher.getId(), payload.getItem(), fmt(spawn.x), fmt(spawn.y), fmt(spawn.z),
				facing, speed, trigger != null ? trigger.getName().getString() : "-");
		return true;
	}

	/**
	 * 临时假发射器：只给原版 {@link DispenseItemBehavior} 用作 {@link BlockSource} 的容器。
	 * 不在世界里；{@link #insertItem} 永远返回原堆叠，逼迫原版行为走“库存放不下 → 生成掉落物”的兜底。
	 */
	private static final class DispenseOnlyDispenserBlockEntity extends DispenserBlockEntity {
		private DispenseOnlyDispenserBlockEntity(BlockPos pos, BlockState state) {
			super(pos, state);
		}

		@Override
		public ItemStack insertItem(ItemStack stack) {
			return stack;
		}
	}

	/**
	 * <b>水平四向 + 朝上的出膛</b>：把弹药变成弹射物（多重射击时是多发）打出去，并把「改装物」
	 * 给的初速度 / 附魔效果全写到弹射物上。
	 *
	 * <ul>
	 *   <li><b>初速度</b>：改装槽里有弓 / 弩就用弓弩自己的原版数值（弓 {@code 3.0}、弩 {@code 3.15}，
	 *       见 {@link WhirlwindLauncherExtras#BOW_SPEED}），没有就是本模组原来的 {@link #BASE_SPEED}；</li>
	 *   <li><b>多重射击</b>：一次 3 发、两发之间 {@code ±10°}（原版数值），绕竖直轴转 ——
	 *       朝上时就成了一束锥形；弹药只扣 1 个（与原版弩一致）；
	 *       <b>只对「会变成弹射物」的弹药生效</b>：冰块（{@link IceEntity}）和原版注册为
	 *       {@link ProjectileDispenseBehavior} 的物品算弹射物；三叉戟这种“实现了
	 *       {@link ProjectileItem} 但原版发射器没有行为”的物品、以及其它普通物品走掉落物那一档，
	 *       多发会凭空多出物品，所以那里永远只出 1 个；</li>
	 *   <li><b>附魔</b>：伤害 / 点燃 / 穿透由 {@link WhirlwindLauncherExtras.Snapshot#applyTo} 写；
	 *       击退 / 特攻 / 引雷要看打到谁，写在发射数据里、由
	 *       {@link #onProjectileImpact} 在命中那一刻结算。</li>
	 * </ul>
	 *
	 * @return 有没有真的射出去至少一发
	 */
	private static boolean fireProjectiles(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, Direction facing, Vec3 muzzle,
			boolean infinite, @Nullable Player trigger, @Nullable IceSubBlock iceSubBlock) {
		// ★ 冰块不是 ProjectileItem，但这里要按「弹射物」处理：多重射击对它同样生效。
		//   三叉戟这类“实现 ProjectileItem 但原版发射器没有注册行为”的物品不算弹射物：
		//   原版只会把它当物品喷出来，所以也不吃多重射击。
		boolean projectilePayload = isProjectilePayload(payload);
		// 末影珍珠一次只发 1 个：多发时 128 格未命中会按每发还一份，凭空复制。
		int count = projectilePayload && !payload.is(Items.ENDER_PEARL) ? extras.projectileCount() : 1;
		double speed = extras.speed(BASE_SPEED);
		Vec3 launchDirection = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ()).normalize();
		int spawned = 0;
		for (int i = 0; i < count; i++) {
			// 多重射击：第 i 发相对正中间那一发偏「(i − 中间) × 散布角」，绕竖直轴转。
			double offset = count == 1 ? 0.0D : (i - (count - 1) * 0.5D) * extras.spreadDegrees();
			Vec3 direction = offset == 0.0D
					? launchDirection
					: WhirlwindLauncherExtras.rotateAroundY(launchDirection, offset);
			Entity projectile = createProjectile(level, launcher, payload.copy(), facing, muzzle, trigger);
			// ★ 第 13 轮：自己射出的风弹在**发射逻辑这里**就打上「不补风」标记
			//   （玩家要求「设置为在发射逻辑中直接设置」）。WindCharge 才会走到这里；
			//   朝下那一档不生成风弹实体，由 windChargeLaunch 直接炸开。
			if (projectile instanceof WindCharge) {
				projectile.addTag(NO_WIND_REFILL_TAG);
			}
			projectile.setNoGravity(true);
			// ★ 本单：出膛即为巡航速度（不再「从 0 加速」）。
			//   createProjectile 里原版 shoot(...) 给的那一下只为定「头朝哪边」，这里统一覆盖。
			projectile.setDeltaMovement(direction.scale(speed));
			// ★ 本单：弓弩带来的伤害 / 点燃 / 穿透写在弹射物上（只有箭吃得到，见 applyTo）。
			extras.applyTo(projectile, level);
			// ★ 冰块有自己的伤害公式（IceHitProcedure：硬度 × 速度 + 力量倍率），
			//   所以 applyTo 写进去的「箭基础伤害」要清掉，否则 super.onHitEntity 会再打一次。
			if (projectile instanceof IceEntity ice) {
				configureLauncherIce(ice, launcher, trigger, extras, iceSubBlock);
			}
			markLaunched(launcher, projectile, direction, speed, isTrailedArrow(projectile), extras);
			if (!level.addFreshEntity(projectile)) {
				// 这一发被占位区保护 / 别的事件取消了：先记一行，最后按「一发都没成」统一还弹药
				// （每发都还一次的话，多重射击会凭空还出好几份）。
				FullFunnyMod.LOGGER.warn(
						"[whirlwind_launcher] fire: addFreshEntity 被取消（launcher={}，第 {} 发）",
						launcher.getId(), i + 1);
				continue;
			}
			if (projectile instanceof PrimedTnt) {
				// TNT 已经不是「掉出去的物品」，而是一颗已点燃的实体；补上原版点燃时的嘶声。
				level.playSound(null, projectile.getX(), projectile.getY(), projectile.getZ(),
						SoundEvents.TNT_PRIMED, SoundSource.BLOCKS, 1.0F, 1.0F);
			}
			spawned++;
		}
		if (spawned == 0) {
			// 一发都没成：把弹药原样还回槽里，绝不吞掉。
			// 「无限」时本来就没扣，所以也不还（否则就是凭空多出来）。
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			return false;
		}
		// 与原版发射器一致的那一声（1002 = dispense）。
		level.levelEvent(1002, BlockPos.containing(muzzle.x, muzzle.y, muzzle.z), 0);
		return true;
	}

	/**
	 * <b>朝上发射的分流入口</b>：刷怪蛋当「生物弹药」，其它交给
	 * {@link #fireUpwardShot} 走「竖直检索」五阶段流程。
	 *
	 * <p>破坏力（检索时能不能砸开这一格）由 {@link UpwardAmmo#strength} 统一给出：
	 * 方块 = 硬度、物品 / 弹射物 = 伤害、生物 = 血量 × 0.25。
	 *
	 * @return 是否真的射出去了（未成功时调用方会把弹药还回槽里）
	 */
	private static boolean fireUpward(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, int ammoCount, Vec3 muzzle,
			@Nullable Player trigger, boolean infinite, @Nullable IceSubBlock iceSubBlock) {
		// 刷怪蛋在朝上这一档要当「生物弹药」：生成对应的生物探针，走生物的强度 / 碰撞箱 /
		// 免疫下一次伤害，而不是把蛋当普通物品喷出去（玩家实测用的就是狐狸刷怪蛋）。
		if (payload.getItem() instanceof SpawnEggItem spawnEgg) {
			EntityType<?> type = spawnEgg.getType(payload);
			// 26.1.2：{@code EntityType#create} 少了「只要一个 Level」的那个重载，必须给
			// EntitySpawnReason。这里只是造一只<b>不入世的探针</b>（拿碰撞箱 / 血量 / 存 NBT），
			// 该参数在本重载里只参与 isEnabled 判定、不传给工厂，取发射器档最贴近语义。
			Entity probe = type.create(level, EntitySpawnReason.DISPENSER);
			if (probe instanceof LivingEntity living) {
				living.setPos(launcher.getX(), launcher.getY() + 1.0D, launcher.getZ());
				// 26.1.2：{@code Entity#saveWithoutId} 的入参从 CompoundTag 变成 ValueOutput，
				// 用 TagValueOutput 把同一份实体数据写进复合标签（键名 / 结构不变，
				// 与 WhirlwindLauncherExtras / WhirlwindLauncherEntity 的写法一致）。
				TagValueOutput output = TagValueOutput.createWithContext(
						ProblemReporter.DISCARDING, level.registryAccess());
				living.saveWithoutId(output);
				CompoundTag tag = output.buildResult();
				tag.putString("id", EntityType.getKey(type).toString());
				boolean ok = fireUpwardShot(level, launcher, extras,
						new UpwardAmmo(ItemStack.EMPTY, 1, tag, living), muzzle, trigger, infinite, iceSubBlock);
				if (!ok && !infinite) {
					launcher.restoreAmmo(payload);
				}
				return ok;
			}
		}
		boolean ok = fireUpwardShot(level, launcher, extras,
				new UpwardAmmo(payload, Math.max(1, ammoCount), null, null), muzzle, trigger, infinite, iceSubBlock);
		if (!ok && !infinite) {
			launcher.restoreAmmo(payload);
		}
		return ok;
	}

	/**
	 * 把捕获的生物当作<b>方向性弹药</b>，朝东南西北 / 下方从当前出膛口发射。
	 *
	 * <p>这几个方向不再走朝上的「检索落点、在落点上方生成」流程，而是像弹射物一样
	 * 沿当前朝向飞出去；飞行期间无重力，<b>撞墙 / 落地后</b>由 {@link #onEntityTick}
	 * 的 {@code endBoost} 把重力还给它。朝上仍走
	 * {@link #fireUpwardCaptured} 的落点流程。
	 */
	private static boolean fireCapturedAmmo(ServerLevel level, WhirlwindLauncherEntity launcher,
			Direction facing, WhirlwindLauncherExtras.Snapshot extras, @Nullable Player trigger) {
		CompoundTag tag = launcher.getCapturedEntity();
		Entity probe = createCapturedEntity(tag, level);
		if (!(probe instanceof LivingEntity living) || !living.isAlive()) {
			FullFunnyMod.LOGGER.warn("[whirlwind_launcher] fire: 捕获生物无法生成，保留在弹药槽 launcher={}",
					launcher.getId());
			return false;
		}
		Vec3 muzzle = muzzlePosition(launcher, facing);
		Vec3 spawn = capturedAmmoSpawn(launcher, facing, muzzle, living);
		Vec3 direction = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ()).normalize();
		double speed = extras.speed(BASE_SPEED);
		living.snapTo(spawn.x, spawn.y, spawn.z,
				capturedYaw(facing, living.getYRot()), capturedPitch(facing, living.getXRot()));
		living.setNoGravity(true);
		living.setDeltaMovement(direction.scale(speed));
		// ★ 本单（玩家要求「发射生物也加上一样的拖尾效果」）：以前这里传的是 {@code false}，
		//   于是只有「朝上」的生物弹药有拖尾，朝东南西北 / 下方打出去的生物是<b>一点雾都不带</b>的。
		//   现在统一给 true，并且和朝上那一路一样走<b>雾柱（beam_fade）</b>而不是粉尘 ——
		//   ① 与发射器自己的粒子柱是同一套粒子，观感统一；
		//   ② 生物体积大，雾柱沿着它的身体中心线铺，看得出「一只生物被喷出去」。
		markLaunched(launcher, living, direction, speed, true, extras);
		{
			CompoundTag boost = living.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
			boost.putBoolean(KEY_CLOUD_TRAIL, true);
			living.getPersistentData().put(LAUNCH_DATA, boost);
		}
		// 不写 MaxTicks：这是一颗「弹射物」，只由撞墙 / 落地 / 停住来结束推进；
		// endBoost 对非 Projectile 的生物会把重力恢复（见 endBoost 的 keepFloating）。
		living.getPersistentData().putBoolean(NEXT_DAMAGE_IMMUNITY_KEY, true);
		if (!level.addFreshEntity(living)) {
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire: 捕获生物生成被取消 launcher={} type={} pos=({}, {}, {})",
					launcher.getId(), living.getType().toShortString(),
					fmt(spawn.x), fmt(spawn.y), fmt(spawn.z));
			return false;
		}
		launcher.setCapturedEntity(null);
		level.levelEvent(1002, BlockPos.containing(muzzle.x, muzzle.y, muzzle.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire captured: launcher={} facing={} type={} pos=({}, {}, {}) speed={}",
				launcher.getId(), facing, living.getType().toShortString(),
				fmt(spawn.x), fmt(spawn.y), fmt(spawn.z), fmt(speed));
		return true;
	}

	/**
	 * <b>★ 本单：把「弹药 = 玩家本人」打出去（玩家原话：「玩家本体当弹体」）。</b>
	 *
	 * <p>和生物弹药的区别只有一处：玩家<b>不能被 {@code discard()}</b>，
	 * 所以顺序必须是「先放人（下坐骑 / 恢复可见 / 清 UUID）→ 再摆到炮口 → 再当弹体推出去」。
	 *
	 * <p>弹道沿用朝上发射那套<b>直线追踪</b>（{@code LOB_*}）：朝上时目标是落点 /
	 * 锁定的生物，其它朝向是「沿朝向 1.5 秒的行程」；命中 / 落地时由 {@link #endBoost} 收尾、
	 * 恢复重力与可见性。
	 *
	 * <p><b>为什么每刻还要给玩家发 {@code ClientboundSetEntityMotionPacket}</b>：
	 * 玩家的位置是<b>客户端权威</b>的，服务端 {@code setDeltaMovement} 不会自动让本人动起来
	 * （只有 {@code hurtMarked} 才会随实体追踪包发出去）。见 {@link #syncPlayerProjectile}。
	 */
	private static boolean fireCapturedPlayer(ServerLevel level, WhirlwindLauncherEntity launcher,
			Direction facing, WhirlwindLauncherExtras.Snapshot extras, @Nullable Player trigger) {
		ServerPlayer player = launcher.getCapturedPlayer();
		if (player == null || !player.isAlive()) {
			launcher.releaseCapturedPlayer(null);
			return false;
		}
		Vec3 muzzle = muzzlePosition(launcher, facing);
		Vec3 spawn = capturedAmmoSpawn(launcher, facing, muzzle, player);
		BlockPos landing = launcher.getLandingPos().orElse(launcher.blockPosition());
		LivingEntity locked = facing == Direction.UP ? resolveLandingLock(level, launcher) : null;
		BlockPos landingCell = locked != null ? locked.blockPosition() : landing;
		double landingTop = resolveLandingBottom(level, landingCell) + 1.0D;
		// ★ 本单：与 {@code fireUpwardShot} 同一套瞄准规则 —— 锁定的生物悬空
		//   （幻翼 / 恶魂 / 蜜蜂…）时瞄身体中心，否则会瞄到它脚下几十格的地面。
		Vec3 lockAim = locked != null ? lockedAimPoint(level, locked) : null;
		if (lockAim != null) {
			landingTop = lockAim.y;
		}
		// ★ 本单：与正常发射（fireUpwardShot）对齐 —— 既没选落点、也没锁生物时，
		//   落点就是发射器自己这一格、顶面取机器碰撞箱顶（发射自己 = 落回机器顶上）。
		boolean defaultLanding = facing == Direction.UP
				&& launcher.getLandingPos().isEmpty() && locked == null;
		if (defaultLanding) {
			landingCell = launcher.blockPosition();
			landingTop = launcher.getBoundingBox().maxY;
		}
		// 其它朝向：瞄准「沿朝向一小段行程」之外的那个点 —— 与箭 / 生物弹药同一条直线。
		Vec3 directTarget = spawn.add(new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ())
				.scale(SCAN_SPEED * 2.0D));
		double baseSpeed = extras.speed(BASE_SPEED);

		// 「面向发射口」：飞行期间一直回头看着炮口（玩家要求：不能转向、不能移动）。
		Vec3 lookAt = new Vec3(launcher.getX(),
				launcher.getY() + launcher.getBbHeight() * 0.5D, launcher.getZ());
		Vec3 look = lookAt.subtract(spawn);
		float yaw = look.lengthSqr() < 1.0E-6D
				? capturedYaw(facing, player.getYRot())
				: (float) (Mth.atan2(look.z, look.x) * 180.0D / Math.PI) - 90.0F;
		float pitch = look.lengthSqr() < 1.0E-6D
				? capturedPitch(facing, player.getXRot())
				: (float) (-(Mth.atan2(look.y, Math.hypot(look.x, look.z)) * 180.0D / Math.PI));

		// 1) 先放人（清 UUID、下坐骑、恢复可见）——必须在传送之前，否则 clientbound 位置包
		//    会和「乘客位置每刻被 positionRider 覆盖」打架。
		launcher.releaseCapturedPlayer(null);
		player.stopRiding();
		// ★ 本单：放人那一步会把人恢复可见，但「飞出去的这一段」玩家仍然是弹药 ——
		//   立刻重新隐身，整段弹道都看不见人（落地时由 endBoost 恢复）。
		player.setInvisible(true);
		// 2) 摆到炮口
		// 26.1.2：{@code ServerPlayer#teleportTo(ServerLevel, x, y, z, yRot, xRot)} 这个
		// NeoForge 便利重载没了，改成原版 8 参重载：相对位移空集（全部绝对）+
		// resetCamera = true。后者与 1.21.1 那个便利重载的行为一致 —— 它开头就
		// {@code setCamera(this)}（把镜头还给本人），传 false 反而会丢掉这一步。
		player.teleportTo(level, spawn.x, spawn.y, spawn.z, Set.of(), yaw, pitch, true);
		player.fallDistance = 0.0F;
		// 3) 当弹体推出去
		// ★ 本单：trail 由 false 改成 true —— 玩家也是「弹药」，上升段同样要有那根粒子束
		//   （以前只有物品 / 生物弹药有，发射自己时整段上升一颗粒子都没有，像被凭空吸走了）。
		//   仍然走雾柱（beam_fade），水平平移段照旧不撒（travelPhase 会把本刻位移清零）。
		markLaunched(launcher, player, new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ())
				.normalize(), baseSpeed, true, extras);
		CompoundTag boost = player.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		boost.putBoolean(KEY_CLOUD_TRAIL, true);
		boost.putInt(LOB_PHASE, PHASE_RISE);
		// ★ 本单：与正常发射对齐 —— 默认落点档（没落点没锁定）上升也走落点那一列的格中心，
		//   免得上升一列、下降另一列，两条竖井错开半格；有落点/锁定时走炮口的 XZ。
		double planeX = defaultLanding ? landingCell.getX() + 0.5D : spawn.x;
		double planeZ = defaultLanding ? landingCell.getZ() + 0.5D : spawn.z;
		boost.putDouble(LOB_PLANE_X, planeX);
		boost.putDouble(LOB_PLANE_Z, planeZ);
		// 锁定时落点就是 {@link #lockedAimPoint} 给的那一点（悬空生物 = 身体中心）。
		double aimX = lockAim != null ? lockAim.x : landingCell.getX() + 0.5D;
		double aimZ = lockAim != null ? lockAim.z : landingCell.getZ() + 0.5D;
		boost.putDouble(LOB_LANDING_X, aimX);
		boost.putDouble(LOB_LANDING_Z, aimZ);
		boost.putDouble(LOB_LANDING_TOP, landingTop);
		boost.putDouble(LOB_TARGET_X, aimX);
		boost.putDouble(LOB_TARGET_Y, landingTop);
		boost.putDouble(LOB_TARGET_Z, aimZ);
		if (facing != Direction.UP) {
			boost.putBoolean(LOB_HOMING, false);
			// 非朝上：直线档（不检索，直接飞到该点后恢复物理）。
			boost.putDouble(LOB_DIRECT + "X", directTarget.x);
			boost.putDouble(LOB_DIRECT + "Y", directTarget.y);
			boost.putDouble(LOB_DIRECT + "Z", directTarget.z);
		} else if (locked != null) {
			// ★ 本单（玩家：「锁定生物时改为以前的定点打击」）：<b>与物品 / 生物弹药同一档 —
			//   脚本抛物线</b>（{@link #planBallistic}），每刻由状态机摆到「起点 → 目标」的
			//   插值点上，末刻精确落在锁定生物身上。
			//   真·物理抛射追飞行生物只能追个大概，定点打击是「一定到」。
			boost.putBoolean(LOB_HOMING, false);
			boost.putString(LOB_LOCK_UUID, locked.getUUID().toString());
			planBallistic(level, spawn, aimX, aimZ, landingTop, boost);
			player.setNoGravity(true);
			player.setDeltaMovement(Vec3.ZERO);
		} else {
			// ★ 本单：落点固定 ⇒ 真·物理抛物线（受重力，沿抛物线被抛过去）。
			boost.putBoolean(LOB_HOMING, false);
			Vec3 launchVel = launchBallisticReal(level, spawn, aimX, aimZ, landingTop, boost);
			player.setNoGravity(false);
			player.setDeltaMovement(launchVel);
		}
		boost.putDouble(LOB_BASE_SPEED, baseSpeed);
		boost.putInt(LOB_DEADLINE, LOB_MAX_TICKS);
		boost.putInt(LOB_LAUNCHER_ID, launcher.getId());
		boost.putFloat(LOB_YAW, yaw);
		boost.putFloat(LOB_PITCH, pitch);
		boost.putInt(KEY_MAX_TICKS, LOB_MAX_TICKS);
		player.getPersistentData().put(LAUNCH_DATA, boost);
		// ★ 本单：发射自己 ⇒ 免疫<b>下一次</b>摔伤（下落高度 > 0、且途中没被攻击）。
		//   标记在 LivingFallEvent 里消费，见 LAUNCH_FALL_IMMUNITY_KEY 的注释。
		player.getPersistentData().putBoolean(LAUNCH_FALL_IMMUNITY_KEY, true);
		// ★ 本单：抛物线档（PHASE_BALLISTIC_REAL）必须保留刚算好的抛射速度，
		//   不能再清零 —— 清零就等于「原地不动」。其余脚本档仍按原样清零（由状态机推进）。
		if (boost.getIntOr(LOB_PHASE, 0) != PHASE_BALLISTIC_REAL) {
			player.setDeltaMovement(Vec3.ZERO);
		}
		syncPlayerProjectile(player);

		level.levelEvent(1002, BlockPos.containing(muzzle.x, muzzle.y, muzzle.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire captured player: launcher={} facing={} player={}"
						+ " spawn=({}, {}, {}) landing=({}, {}, {}) locked={} trigger={}",
				// 26.1.2：GameProfile 的访问器改成 record 风格（getName() → name()）
				launcher.getId(), facing, player.getGameProfile().name(),
				fmt(spawn.x), fmt(spawn.y), fmt(spawn.z),
				landingCell.getX(), landingCell.getY(), landingCell.getZ(), locked != null,
				trigger != null ? trigger.getName().getString() : "-");
		return true;
	}

	/**
	 * <b>玩家弹体：把服务端算好的速度推给本人客户端。</b>
	 *
	 * <p>玩家位置是客户端权威的（{@code ServerGamePacketListenerImpl#handleMovePlayer} 以客户端
	 * 报的坐标为准），服务端改 {@code deltaMovement} 不会让本人动起来。这里显式发一个
	 * {@code ClientboundSetEntityMotionPacket}，客户端的 {@code LocalPlayer} 会
	 * {@code lerpMotion} 接住这份速度，再由它自己的物理把位置推进去。
	 */
	private static void syncPlayerProjectile(Entity entity) {
		if (entity instanceof ServerPlayer player) {
			player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), player.getDeltaMovement()));
		}
	}

	/** 捕获生物的出膛点：朝下沿用避让地面的搜索，其它方向从炮口向外找空位。 */	private static Vec3 capturedAmmoSpawn(WhirlwindLauncherEntity launcher, Direction facing, Vec3 muzzle,
			LivingEntity entity) {
		if (facing == Direction.DOWN) {
			return downwardProjectileSpawn(launcher, muzzle, entity);
		}
		if (isFreeProjectileSpawn(launcher, entity, muzzle)) {
			return muzzle;
		}
		Vec3 step = new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ());
		for (double distance = 0.5D; distance <= 3.0D; distance += 0.5D) {
			Vec3 candidate = muzzle.add(step.scale(distance));
			if (isFreeProjectileSpawn(launcher, entity, candidate)) {
				return candidate;
			}
		}
		AABB box = launcher.getBoundingBox();
		return new Vec3(box.getCenter().x, box.maxY + entity.getBbHeight() * 0.5D + 0.1D, box.getCenter().z);
	}

	/** 按发射朝向给生物一个能看出发射方向的身体/头部朝向。 */
	private static float capturedYaw(Direction facing, float fallback) {
		return switch (facing) {
			case SOUTH -> 0.0F;
			case WEST -> 90.0F;
			case NORTH -> 180.0F;
			case EAST -> -90.0F;
			default -> fallback;
		};
	}

	private static float capturedPitch(Direction facing, float fallback) {
		return facing == Direction.UP ? -90.0F : facing == Direction.DOWN ? 90.0F : fallback;
	}

	/**
	 * 朝上发射的「捕获生物」版本：仍按 GUI 落点检索 / 在落点上方生成。
	 * 东南西北和朝下则走 {@link #fireCapturedAmmo} 的弹射物逻辑。
	 */
	private static boolean fireUpwardCaptured(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, @Nullable Player trigger) {
		CompoundTag tag = launcher.getCapturedEntity();
		Entity probe = createCapturedEntity(tag, level);
		if (!(probe instanceof LivingEntity living) || !living.isAlive()) {
			FullFunnyMod.LOGGER.warn("[whirlwind_launcher] fire up: 捕获生物无法生成，保留在弹药槽");
			return false;
		}
		Vec3 muzzle = muzzlePosition(launcher, Direction.UP);
		boolean ok = fireUpwardShot(level, launcher, extras,
				new UpwardAmmo(ItemStack.EMPTY, 1, tag, living), muzzle, trigger, false, null);
		if (ok) {
			launcher.setCapturedEntity(null);
		}
		return ok;
	}

	/**
	 * 朝上发射的共用主体（物品 / 方块 / 刷怪蛋生物 / 捕获生物都走这里）。
	 *
	 * <p><b>★ 本轮：整套流程按玩家重新设计 —— 「竖直检索」五阶段状态机</b>
	 * （见 {@link #steerLobShot}）：
	 * <ol>
	 *   <li>锁定落点：发射这一刻把落点（格中心 + 顶面 Y）快照下来，写进 {@link #LAUNCH_DATA}；</li>
	 *   <li>从炮口<b>竖直向上</b>检索，每格问「能不能砸开」——
	 *       砸不动就<u>插到那一格下面</u>收尾，否则一路升到<b>本发的弧顶</b>；</li>
	 *   <li>在弧顶高度上水平挪到落点 XZ，停一小段（{@link #TOP_HOLD_TICKS} 刻）；</li>
	 *   <li>在落点正上方向下检索；全清 ⇒ 从弧顶匀加速下落，落地结算弹射物效果；</li>
	 *   <li>破坏力：方块 = 硬度、物品 / 弹射物 = 伤害、生物 = 血量 × 0.25
	 *       （见 {@code UpwardAmmo#strength}）。</li>
	 * </ol>
	 *
	 * <p>★ 本轮：弧顶不再是写死的 y=342，而是由 {@link #planArc} 按
	 * 「炮口 → 落点」的水平 / 垂直距离算出来，整发流程硬上限
	 * {@link #ARC_MAX_TICKS} 刻（2.5 秒）；轨迹用弹射物拖尾演示，没有粒子柱。
	 *
	 * @param iceSubBlock 冰块作为弹药时的填装物；其它弹药为 {@code null}
	 */
	private static boolean fireUpwardShot(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, UpwardAmmo ammo, Vec3 muzzle,
			@Nullable Player trigger, boolean infinite, @Nullable IceSubBlock iceSubBlock) {
		BlockPos landing = launcher.getLandingPos().orElse(launcher.blockPosition());
		// 落点可能是「自由视角里站在半空中的那一格」；往下归一到最近的实心方块（最多 4 格），
		// 目标点取那格的顶面中心 —— 弹药要落在「地上」，不是落在半空。
		LivingEntity locked = resolveLandingLock(level, launcher);
		// ★ 本轮：锁定生物只在<b>发射这一刻</b>取一次快照（它站在哪一格就砸哪一格）。
		//   检索速度是 67 格/刻，追着生物改落点没有意义，反而会让竖井歪掉。
		BlockPos landingCell = locked != null ? locked.blockPosition() : landing;
		double landingX = landingCell.getX() + 0.5D;
		double landingZ = landingCell.getZ() + 0.5D;
		double landingTop = resolveLandingBottom(level, landingCell) + 1.0D;
		// ★ 本单：锁定就按 {@link #lockedAimPoint} 取瞄准点 —— 悬空的生物（幻翼 / 恶魂 /
		//   蜜蜂…）瞄身体中心，不再瞄它脚下几十格的地面（那是玩家说的「打不到」）。
		if (locked != null) {
			Vec3 lockAim = lockedAimPoint(level, locked);
			landingX = lockAim.x;
			landingZ = lockAim.z;
			landingTop = lockAim.y;
		}
		// ★ 本轮：既没选落点、也没锁生物 ⇒ 落点就是「发射器自己所在的这一格」。
		//   顶面取<b>发射器碰撞箱的顶</b>（而不是脚底 floor(y)）：向下检索扫到机器头顶就停，
		//   脚下方块与机器自身一格都不动；弹药最后落在<b>机器顶上</b>。
		//   落到顶上的方块实体会被发射器弹开（见 WhirlwindLauncherEntity#bounceFallingBlocks）。
		boolean defaultLanding = launcher.getLandingPos().isEmpty() && locked == null;
		if (defaultLanding) {
			landingCell = launcher.blockPosition();
			landingX = landingCell.getX() + 0.5D;
			landingZ = landingCell.getZ() + 0.5D;
			landingTop = launcher.getBoundingBox().maxY;
		}

		double speed = extras.speed(BASE_SPEED);
		// ★ 本单：破坏力已取消（检索遇方块即停），这里只算「打到生物时的伤害值」。
		double damage = ammo.damage(level, extras, speed, launcher.blockPosition());

		// 「面向发射口」的朝向：弹药一直回头看着炮口（玩家要求：不能转向、不能移动）。
		Vec3 lookFrom = muzzle;
		Vec3 lookAt = new Vec3(launcher.getX(),
				launcher.getY() + launcher.getBbHeight() * 0.5D, launcher.getZ());
		Vec3 look = lookAt.subtract(lookFrom);
		float yaw = look.lengthSqr() < 1.0E-6D
				? 0.0F
				: (float) (Mth.atan2(look.z, look.x) * 180.0D / Math.PI) - 90.0F;
		float pitch = look.lengthSqr() < 1.0E-6D
				? 0.0F
				: (float) (-(Mth.atan2(look.y, Math.hypot(look.x, look.z)) * 180.0D / Math.PI));

		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire up (scan): launcher={} ammo={} count={} damage={}"
						+ " muzzle=({}, {}, {}) landing=({}, {}, {}) top={} locked={} lockType={} arc={}",
				launcher.getId(), ammo.describe(), ammo.count(), fmt(damage),
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z),
				landingCell.getX(), landingCell.getY(), landingCell.getZ(), fmt(landingTop),
				locked != null, locked == null ? "-" : locked.getType().toShortString(),
				locked != null ? "定点打击(脚本抛物线)" : "真物理抛射");

		Entity real = spawnUpwardAmmo(level, launcher, extras, ammo, muzzle, new Vec3(0.0D, 1.0D, 0.0D),
				speed, true, trigger, iceSubBlock);
		if (real == null) {
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire up (scan): 弹药生成失败，已还回弹药槽 launcher={}",
					launcher.getId());
			restoreUpwardAmmo(launcher, ammo);
			return false;
		}
		// 弹道参数写进 LAUNCH_DATA。
		CompoundTag boost = real.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		// ★ 本单：<b>不再预写 PHASE_RISE</b>。以前这里先写 RISE、下面再由
		//   {@link #launchBallisticReal} 改成 {@link #PHASE_BALLISTIC_REAL} —— 只要中途
		//   有一条路径漏改，弹药就会掉回「竖井状态机」：setPos 竖直上升、再瞬移到落点，
		//   也就是玩家反复看到的「向上飞后传送到落点」。现在阶段只由发射逻辑那一条路径写死。
		// 竖直检索的平面 = 炮口的 XZ；落点 = 归一后的格中心 + 顶面 Y。
		// 默认档（没落点没锁定）例外：上升也走「自己这一格的格中心」，
		// 免得上升一列、下降另一列，两条竖井错开半格。
		double planeX = defaultLanding ? landingX : muzzle.x;
		double planeZ = defaultLanding ? landingZ : muzzle.z;
		boost.putDouble(LOB_PLANE_X, planeX);
		boost.putDouble(LOB_PLANE_Z, planeZ);
		boost.putDouble(LOB_LANDING_X, landingX);
		boost.putDouble(LOB_LANDING_Z, landingZ);
		boost.putDouble(LOB_LANDING_TOP, landingTop);
		boost.putDouble(LOB_TARGET_X, landingX);
		boost.putDouble(LOB_TARGET_Y, landingTop);
		boost.putDouble(LOB_TARGET_Z, landingZ);
		boost.putDouble(LOB_BASE_SPEED, speed);
		// ★ 本单一句话：**三种弹药（物品 / 生物 / 玩家）全部走真·物理抛物线。**
		//   给一个朝落点（或锁定生物当前位置）的初速度、放开重力，位移交给原版物理；
		//   之后每刻由 {@link #realBallisticPre} 按「剩余抛物线段」重申一次速度
		//   （生物压住 aiStep、玩家补发 motion 包、物品/箭抵消各自阻力与重力常数差异），
		//   拖尾由 {@link #realBallisticPost} 沿「本刻真实位移」铺 —— 粒子永远贴着弹体。
		//   <b>绝不在落点 setPos 瞬移。</b>
		boost.putBoolean(LOB_HOMING, false);
		double aimX = landingX;
		double aimZ = landingZ;
		double aimY = landingTop;
		// ★ 本单（玩家：「锁定生物时改为以前的定点打击」）：
		//   <b>锁定档走脚本抛物线</b>（{@link #planBallistic} / {@link #PHASE_BALLISTIC}），
		//   不再走真·物理抛射。
		//
		//   区别是「谁负责到位」：真物理抛射只给初速度，之后靠重力 + 每刻重申速度去追，
		//   而飞行生物（幻翼 / 恶魂）横竖都在动、总刻数又是发射那一刻定死的 —— 追得上
		//   「大概」，追不上「一定」。脚本抛物线每刻 {@code setPos} 摆到
		//   「起点→目标」的插值点上，末刻精确落在它身上，这就是玩家要的定点打击。
		//   固定落点（没锁定）那一档保持真物理抛射不变。
		if (locked != null) {
			// 落点每刻由 {@link #refreshBallisticTarget} 刷新到它此刻的位置
			// （悬空的生物瞄身体中心，见 {@link #lockedAimPoint}）。
			// aimX/aimY/aimZ 就是上面按 lockedAimPoint 算出来的那一组，这里不重算。
			boost.putString(LOB_LOCK_UUID, locked.getUUID().toString());
			planBallistic(level, muzzle, aimX, aimZ, aimY, boost);
			real.setNoGravity(true);
			real.setDeltaMovement(Vec3.ZERO);
		} else {
			Vec3 launchVel = launchBallisticReal(level, muzzle, aimX, aimZ, aimY, boost);
			real.setNoGravity(false);
			real.setDeltaMovement(launchVel);
		}
		// 生物弹药：临时关掉 AI —— 否则它的 aiStep 每刻重写速度，抛射根本带不动它。
		muteBallisticAi(real, boost);
		boost.putInt(LOB_DEADLINE, LOB_MAX_TICKS);
		boost.putInt(LOB_LAUNCHER_ID, launcher.getId());
		boost.putFloat(LOB_YAW, yaw);
		boost.putFloat(LOB_PITCH, pitch);
		// 保险丝：检索卡死时最多活 60 秒。
		boost.putInt(KEY_MAX_TICKS, LOB_MAX_TICKS);
		real.getPersistentData().put(LAUNCH_DATA, boost);

		level.levelEvent(1002, BlockPos.containing(muzzle.x, muzzle.y, muzzle.z), 0);
		return true;
	}

	// ------------------------------------------------------------------
	// ★ 本轮：朝上发射的「竖直检索」状态机
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本轮：整发时长硬上限 2.5 秒（{@value #ARC_MAX_TICKS} 刻）</b>
	 * （玩家原话「最多 2.5 秒内完成整个流程」）。
	 *
	 * <p>时间轴拆开是：上升 {@code RISE} 刻 + 平移 {@code TRAVEL} 刻 +
	 * 顶点等待 {@link #TOP_HOLD_TICKS} 刻 + 下扫 {@code DESCEND} 刻 + 下落 {@code FALL} 刻。
	 * 这五段不再是写死的常数，而是在<b>发射那一刻</b>由 {@link #planArc} 按
	 * 「炮口 → 落点」的水平 / 垂直距离算出来；加起来超过本上限就按比例压
	 * （见 {@link #fitArcBudget}），于是再远的落点也不会拖过 2.5 秒。
	 */
	private static final int ARC_MAX_TICKS = 50;

	/**
	 * <b>逻辑一（固定落点）· 向上检索高度</b>：从<b>发射点</b>往上扫这么多格
	 * （玩家原话「向上向下检索为 发射点至发射点上方 34 格」）。
	 *
	 * <p>这一段是「竖向检索 + 弹体上升」的行程：沿途碰到方块就插在它下面，
	 * 全空就升到 {@code 发射点 y + 34} 再转入平移。
	 */
	private static final double RISE_SCAN_HEIGHT = 34.0D;

	/**
	 * <b>逻辑一（固定落点）· 向下检索高度</b>：从<b>落点顶面</b>往上算这么多格，
	 * 也就是「落点 → 落点上方 34 格」这一列（玩家原话）。
	 *
	 * <p>弹体从这一列的顶端一路俯冲检索到落点顶面，碰到方块就落在它顶面上。
	 * 两个 34 格是<b>各自独立</b>的：发射点和落点不等高时，平移段会顺带爬升 / 下降
	 * 到落点那一列的顶端（见 {@link #travelPhase}）。
	 */
	private static final double DESCEND_SCAN_HEIGHT = 34.0D;

	/**
	 * <b>逻辑二（锁定生物）· 抛物线总时长上限</b>：30 刻 = 1.5 秒
	 * （玩家原话「自动调整不同距离到达落点所需时间，最多不得超过 1.5 秒」）。
	 */
	private static final int BALLISTIC_MAX_TICKS = 30;

	/**
	 * ★ 本单：真·物理抛射的<b>飞行刻数上限</b>（40 刻 = 2 秒）。
	 *
	 * <p>为什么不沿用 {@link #BALLISTIC_MAX_TICKS}（30 刻 / 1.5 秒）：那个上限是给
	 * <b>脚本抛物线</b>定的（{@code setPos} 瞬移，弧高靠 {@code arch} 硬抬）。真物理抛射
	 * 的弧高完全由竖直初速度决定，而同一个落点在 30 刻内能给出的最高弧顶只有约 5 格 ——
	 * 隔着 4 格高的山坡就打不过去了（弹体撞在半山腰就炸）。放宽到 40 刻，弧顶能到 9 格左右，
	 * 常见地形都够用；再远再高的落点，玩家本来也不该指望一发抛过去。
	 */
	private static final int BALLISTIC_REAL_MAX_TICKS = 40;

	/** 逻辑二：飞行的最短刻数（近距离也要看得出是一段抛物线，不能瞬移）。 */
	private static final int BALLISTIC_MIN_TICKS = 8;

	/**
	 * ★ 本单：<b>水平初速</b>（格 / 刻）。
	 *
	 * <p><b>现在只有旧的「脚本抛物线」一档（{@link #planBallistic}）还在用它</b>：
	 * 那一档靠 {@code setPos} 逐刻摆位，需要按距离估刻数。真·物理抛射
	 * （{@link #PHASE_BALLISTIC_REAL}）已经不看它了 —— 那边由
	 * {@link #ballisticArch} / {@link #ballisticRiseTicks} / {@link #ballisticFallTicks}
	 * 分别定拱高、上升刻数、下落刻数。
	 */
	private static final double BALLISTIC_H_SPEED = 2.0D;

	/**
	 * ★ 本单：真·物理抛射用的重力加速度（格 / 刻²）—— 原版箭 / 抛射物同一套数值。
	 *
	 * <p>反解初速度、以及 {@link #arcClears} 预判「这条弧线会不会撞地」都用它，
	 * 两处必须是同一个数，否则预算的弧线和实际飞的弧线会对不上。
	 */
	private static final double BALLISTIC_GRAVITY = 0.05D;

	/**
	 * ★ 本单：<b>弧顶至少高过「炮口 / 落点」多少格</b>（拱高下限）。
	 *
	 * <p>玩家要的是「先上升一段、到顶点、再下落」。近处若不加这个下限，
	 * 抛物线几乎是条直线，看上去就像「直接推过去」。见 {@link #ballisticArch}。
	 */
	private static final double BALLISTIC_MIN_LOFT = 2.0D;

	/**
	 * ★ 本单：<b>拱高上限</b>（格）。
	 *
	 * <p>拱高现在由「出膛角」反解（见 {@link #ballisticArch}）：远距离自然会高，
	 * 这里只兜一个绝对上限，免得 80 格外把弹体抛到云上、全程都在爬坡。
	 */
	private static final double BALLISTIC_MAX_ARCH = 12.0D;

	/**
	 * ★ 本单：<b>出膛竖直速度上限</b>（格 / 刻）。
	 *
	 * <p>落点比炮口高很多时（例如 20 格内要爬 24 格），顶点会被抬得很高，
	 * {@code vy0 = 2·上升高度/split} 会一路飙到 6 格/刻（120 格/秒）—— 那不叫抛射，
	 * 叫发射。超过这个值就把上升段加长（{@link #ballisticRiseTicks}），
	 * 让爬升慢下来，顶点仍落在同一高度。
	 */
	private static final double BALLISTIC_MAX_RISE_SPEED = 2.5D;

	/**
	 * ★ 本单：<b>拱高 / 水平距离</b>的比例。
	 *
	 * <p>顶点离地高度只看水平距离：{@code arch = 0.22 × 水平距离}（夹 2 ~ 12 格）。
	 * 近距离拱 2 格、40 格拱 8.8 格、80 格封顶 12 格 —— 与落差<b>无关</b>。
	 */
	private static final double BALLISTIC_ARCH_RATIO = 0.22D;

	/**
	 * ★ 本单：<b>上升段的重力</b>（格 / 刻²）—— 决定「爬升有多脆」。
	 *
	 * <p>上升刻数由它反解：{@code split = √(2·拱高 / G_UP)}，起手竖直速度
	 * {@code vy0 = 2·拱高/split}。0.14 的效果是「2 格拱高用 5 刻爬完、起手 0.8 格/刻」：
	 * 一出手就有速度、到顶点迅速归零，是一条<b>看得见曲率</b>的弧。
	 *
	 * <p>★ 之前顶点被钉死在 {@code T/2}，20 格落差把 T 拉到 22 刻，于是 2 格拱高要摊在
	 * 11 刻里 —— 每刻只升 0.18 格、加速度 0.03，整段上升几乎是一条匀速斜线，
	 * 玩家看到的就是「弹药没有走抛物线，而是被平移上去了」。
	 */
	private static final double BALLISTIC_GRAVITY_UP = 0.14D;

	/**
	 * ★ 本单：<b>下落段的重力</b>（格 / 刻²）。
	 *
	 * <p>下落刻数由它和落差反解：{@code h↓ = (1 + √(1 + 8·落差/G_DOWN)) / 2}，
	 * 末速 {@code ≈ √(2·落差·G_DOWN)}。0.18 让 22 格落差落 16 刻、末速 2.8 格/刻 ——
	 * 比原版自由落体（0.05）快，但不至于「一格一格的瞬移」。
	 */
	private static final double BALLISTIC_GRAVITY_DOWN = 0.18D;

	/** 弧线撞地形时，顶点一次抬高多少格（见 {@link #arcClears} 的调用处）。 */
	private static final double BALLISTIC_APEX_STEP = 2.0D;

	/** 顶点最多抬到 {@code max(炮口, 落点) + 这个值}，再高就是地形根本过不去了。 */
	private static final double BALLISTIC_MAX_APEX = 36.0D;

	/**
	 * ★ 本单：<b>偏离弧线多少格以内才允许「回正」整段偏差</b>。
	 *
	 * <p>速度只做「沿弧线走一步」，剩下的误差靠每刻掺一点回去（见
	 * {@link #ballisticStepVelocity}）。偏差超过这个距离就说明弹体被外力打断过
	 * （撞墙 / 被击退 / 生成点和炮口差半格），此时若仍全额回正，等于一帧把它摆回弧线上
	 * —— 那正是玩家说的「上移、瞬移」。
	 */
	private static final double BALLISTIC_TRACK_SNAP = 2.5D;

	/**
	 * ★ 本单：<b>每刻最多掺多少格偏差进速度</b>（格 / 刻）。
	 *
	 * <p>回正必须限幅：原版阻力会让弹体慢慢落后于弧线（箭 1%/刻、生物更多），
	 * 每刻给它 0.5 格/刻的余量足够追回来，又不会出现「一帧跳一格」的观感。
	 */
	private static final double BALLISTIC_TRACK_CORRECTION = 0.5D;

	/**
	 * 平移段必须高过「路径地形最高点」这么多格。
	 *
	 * <p>以前顶点固定在 y=342，平移段在云层之上，横着飞不会撞山；现在弧顶降到几十格，
	 * 必须沿「炮口 → 落点」这条水平线采样地表高度（含树冠 / 屋顶），
	 * 把弧顶抬到天际线之上 —— 否则弹体会从山坡里穿过去（还会被
	 * {@code isInWall()} 总闸判成「命中方块」当场收尾）。
	 */
	private static final double ARC_CLEARANCE = 3.0D;

	/** 上升段每刻推进几格（观感速度，不再是检索速度）。 */
	private static final double ARC_RISE_SPEED = 6.0D;

	/** 平移段每刻推进几格。 */
	private static final double ARC_TRAVEL_SPEED = 12.0D;

	/** 下扫段每刻扫几格：只扫落点那一列，通常 1~3 刻就扫完。 */
	/** 俯冲刻数分配基准：落差除以它得到俯冲刻数。调小 ⇒ 俯冲更久、加速更缓（更像抛物落体）。 */
	private static final double ARC_DIVE_DIVISOR = 14.0D;

	/**
	 * <b>弧顶硬上限</b>（沿用旧的检索顶点 y=342）：再远的落点也不会把弧顶抬过这里。
	 * 同时它也是「数据缺失时的兜底顶点」。
	 */
	private static final int SCAN_TOP_Y = 342;

	/**
	 * <b>★ 东蜂快递式：顶点不再停顿</b>（{@code 0} 刻）。
	 *
	 * <p>以前弹体到弧顶要悬停 2 刻（0.1 秒）再等隐形游标下扫，观感是「顿一下」；
	 * 现在平移到位立刻转入俯冲（见 {@link #travelPhase} → {@link #descendPhase}），
	 * 整条轨迹是「升空 → 平飞 → 俯冲砸落」一条连续的导弹弹道。
	 * 常量与 {@link #holdPhase} 保留只是为了旧存档兼容：读档读到一个停在
	 * {@link #PHASE_HOLD} 的弹体时，下一刻就立刻转入俯冲。
	 */
	private static final int TOP_HOLD_TICKS = 0;

	/**
	 * 下落段<b>兜底</b>刻数（旧存档 / 数据缺失时用；正常每一发都由
	 * {@code LobFallTicks} 单独给出）。
	 *
	 * <p>下落仍是<b>按距离自适应匀加速</b>：进入下落时用「起点到落点的距离 d」
	 * 反解加速度 {@code a = 2d / (t(t+1))}，于是<b>不管落点多深都恰好 t 刻落地</b>
	 * —— 总时长因此是确定的，同时速度曲线仍是平滑加速（不是恒定「电梯速」）。
	 */
	private static final int FALL_TICKS = 12;

	/** 下落距离小于这个值就直接判定落地（零距离时反解出来的加速度是 0，会永远掉不完）。 */
	private static final double FALL_MIN_DISTANCE = 0.5D;

	/**
	 * 非朝上玩家弹体（直线档）的推进速度（格 / 刻）—— 与弧线弹道无关，
	 * 只是「沿朝向直飞」那一档的步长，沿用旧的检索速度。
	 */
	private static final double SCAN_SPEED = 402.0D / 6;

	/** 朝上发射的七个阶段。 */
	private static final int PHASE_RISE = 0;
	private static final int PHASE_TRAVEL = 1;
	private static final int PHASE_HOLD = 2;
	private static final int PHASE_DESCEND = 3;
	private static final int PHASE_FALL = 4;
	/** ★ 本单：<b>玩家弹体</b>到弧顶后的真·自由落体（见 {@link #freeFallPhase}）。 */
	private static final int PHASE_FREEFALL = 5;
	/**
	 * ★ 本轮：<b>逻辑二（锁定生物）的抛物线</b>。
	 *
	 * <p>发射那一刻按「炮口 → 落点」的距离算好总刻数（≤ {@link #BALLISTIC_MAX_TICKS} = 1.5 秒），
	 * 之后每刻按 {@code u = 已飞刻数 / 总刻数} 在「起点 → 落点」的直线上插值，
	 * 再叠加一条 {@code 4u(1-u)} 的拱高 ⇒ 标准抛物线。见 {@link #ballisticPhase}。
	 */
	private static final int PHASE_BALLISTIC = 6;
	/**
	 * ★ 本轮：<b>定点打击的真·物理抛射</b>。
	 *
	 * <p>与 {@link #PHASE_BALLISTIC}（脚本式 {@code setPos} 抛物线、无重力瞬移）不同，
	 * 这一档给弹射物一个朝落点的初速度、放开重力，让原版物理把它沿抛物线带过去
	 * —— 弹射物<b>真正受重力影响</b>，飞到落点 / 命中即结算（见 {@link #realBallisticPost}）。
	 */
	private static final int PHASE_BALLISTIC_REAL = 7;

	/**
	 * 自由落体的重力加速度（格 / 刻²）—— <b>原版同一套数值</b>：
	 * 玩家 / 实体的 {@code deltaMovement.y} 每刻 {@code (v - 0.08) × 0.98}。
	 */
	private static final double FREEFALL_GRAVITY = 0.08D;

	/** 自由落体的空气阻力（每刻乘这个系数）：终速 ≈ 3.92 格 / 刻，与玩家自己掉下来一致。 */
	private static final double FREEFALL_DRAG = 0.98D;

	/** 阶段 / 检索平面 / 落点 / 等待计数 / 下落速度 —— 全部随 {@link #LAUNCH_DATA} 走。 */
	private static final String LOB_PHASE = "LobPhase";
	private static final String LOB_PLANE_X = "LobPlaneX";
	private static final String LOB_PLANE_Z = "LobPlaneZ";
	private static final String LOB_LANDING_X = "LobLandingX";
	private static final String LOB_LANDING_Z = "LobLandingZ";
	/** 落点那一格的<b>顶面</b> Y（下落阶段的终点）。 */
	private static final String LOB_LANDING_TOP = "LobLandingTop";
	/**
	 * 下降检索的<b>游标</b> Y（格）。
	 *
	 * <p>★ 本轮改动的关键：下降检索不再拖着弹体一起往下走 —— 弹体<b>悬停在顶点
	 * y={@link #SCAN_TOP_Y}</b>，只让这个游标以 {@link #SCAN_SPEED} 往下扫。
	 * 扫完之后弹体才从顶点开始自由落体，于是「上去多高、就从多高掉下来」。
	 */
	private static final String LOB_SCAN_Y = "LobScanY";
	private static final String LOB_HOLD = "LobHold";
	/**
	 * ★ 本轮：这一发的<b>弧顶 Y</b>（由 {@link #planArc} 按落点距离算好）。
	 *
	 * <p>以前是写死的 {@link #SCAN_TOP_Y}（y=342），于是「打一米外的一只羊」也要把
	 * 两百多格竖井走完，观感就是「发射之后要等半天才落地」。现在弧顶跟着距离走，
	 * 点的越近、弧越低、整发越快（上限仍是 {@link #ARC_MAX_TICKS} 刻 = 2.5 秒）。
	 */
	private static final String LOB_APEX_Y = "LobApexY";
	/** 上升 / 平移 / 下扫三段各自的每刻步长（格/刻），同样由 {@link #planArc} 按距离摊出来。 */
	private static final String LOB_RISE_SPEED = "LobRiseSpeed";
	private static final String LOB_TRAVEL_SPEED = "LobTravelSpeed";
	private static final String LOB_DESCEND_SPEED = "LobDescendSpeed";
	/**
	 * ★ 本单：俯冲段的<b>当前速度 / 加速度</b>（格/刻、格/刻²）—— 抛物落体。
	 *
	 * <p>发射时反解 {@code a = 2·落差 / (t(t+1))}（见 {@link #planArc}），此后每刻
	 * {@code v += a}，于是俯冲是一条平滑的加速曲线：离弧顶越远掉得越快，
	 * 总刻数仍恰好是预算里的 {@code descendTicks}（整发 ≤ 2.5 秒）。
	 * 两个键都缺失（旧存档）时退回 {@link #LOB_DESCEND_SPEED} 的匀速俯冲。
	 */
	private static final String LOB_DIVE_SPEED = "LobDiveSpeed";
	private static final String LOB_DIVE_ACCEL = "LobDiveAccel";
	/**
	 * ★ 本单：<b>玩家弹体自由落体</b>的当前下落速度（格 / 刻，正数 = 向下）。
	 *
	 * <p>玩家到弧顶后不再走 {@link #LOB_DIVE_ACCEL} 那条「发射时反解的匀加速」，
	 * 而是每刻 {@code v ← (v + 0.08) × 0.98}（见 {@link #freeFallPhase}）——
	 * 也就是玩家自己从高处掉下来时的那条曲线：越掉越快、终速约 3.92 格 / 刻。
	 */
	private static final String LOB_FREEFALL_SPEED = "LobFreeFallSpeed";
	/** 这一发下落段占用的刻数（见 {@link #ARC_FALL_TICKS_PER_ROOT}）。 */
	private static final String LOB_FALL_TICKS = "LobFallTicks";
	/** 下落段的当前速度（格/刻）与反解出来的加速度（格/刻²），见 {@link #FALL_TICKS}。 */
	private static final String LOB_FALL_SPEED = "LobFallSpeed";
	private static final String LOB_FALL_ACCEL = "LobFallAccel";
	/** 下落段剩余刻数（兜底：加速度算歪了也一定在 FALL_TICKS 刻内落地）。 */
	private static final String LOB_FALL_LEFT = "LobFallLeft";
	/** 这一发的「伤害值」/「破坏力」，发射那一刻算好随弹带过去。 */
	private static final String LOB_TARGET_X = "LobTargetX";
	private static final String LOB_TARGET_Y = "LobTargetY";
	private static final String LOB_TARGET_Z = "LobTargetZ";
	/**
	 * <b>逻辑一</b>：下落检索那一列的<b>顶端 Y</b>（= 落点顶面 + {@link #DESCEND_SCAN_HEIGHT}）。
	 *
	 * <p>平移段把它当成终点高度：从「发射点上方 34 格」横着挪到「落点上方 34 格」，
	 * 两个高度不同时平移段会顺带爬升 / 下降。旧存档没有这个键 ⇒ 沿用平移前的高度。
	 */
	private static final String LOB_DESCEND_TOP = "LobDescendTop";
	/**
	 * <b>逻辑二（锁定生物）的抛物线</b>：起点、拱高、总刻数、已飞刻数。
	 *
	 * <p>轨迹 = 「起点 → 落点」的直线插值 + {@code arch · 4u(1-u)} 的拱高，
	 * 其中 {@code u = 已飞刻数 / 总刻数}。总刻数由距离自适应算出，
	 * 但<b>绝不超过 {@link #BALLISTIC_MAX_TICKS}</b>（1.5 秒）。
	 */
	private static final String LOB_ORIGIN_X = "LobOriginX";
	private static final String LOB_ORIGIN_Y = "LobOriginY";
	private static final String LOB_ORIGIN_Z = "LobOriginZ";
	private static final String LOB_ARCH = "LobArch";
	private static final String LOB_BALLISTIC_TICKS = "LobBallisticTicks";
	private static final String LOB_BALLISTIC_TICK = "LobBallisticTick";
	/** 真·物理抛射：飞行总刻数（按距离自适应、上限 {@link #BALLISTIC_REAL_MAX_TICKS}）。 */
	private static final String LOB_REAL_TOTAL = "LobRealTotal";
	/**
	 * ★ 本单：真·物理抛射的<b>上升刻数</b>（{@code split}）。
	 *
	 * <p>顶点就落在这一刻，水平位移也正好走到一半（见
	 * {@link #horizontalProgress}）。它与总刻数 {@link #LOB_REAL_TOTAL} 相互独立 ——
	 * 以前两者被绑成 {@code total/2}，落差一大总刻数被拉长，上升段就被摊平成了匀速斜线。
	 */
	private static final String LOB_REAL_SPLIT = "LobRealSplit";
	/** 真·物理抛射：已飞刻数。 */
	private static final String LOB_REAL_TICKS = "LobRealTicks";
	/**
	 * ★ 本单：真·物理抛射的<b>弧顶高度</b>（Y）。
	 *
	 * <p>玩家要求「先上升到最高点、到最高点时正好飞了一半路程、然后下落」——
	 * 于是整条弹道被钉成一条 {@code A < 0} 的二次函数：起点 → 顶点 → 落点，
	 * 顶点<b>正好在 {@code T/2} 刻</b>（水平位移也正好一半）。这个顶点高度在发射那一刻
	 * 算好之后就不动了（锁定生物时落点每刻微调，顶点保持不动，弧线才不会抖），
	 * 见 {@link #ballisticYAt}。
	 */
	private static final String LOB_REAL_APEX = "LobRealApex";
	/** 真·物理抛射：本刻起点（原版物理移动前记录，用于线段扫掠判命中）。 */
	private static final String LOB_PREV_X = "LobPrevX";
	private static final String LOB_PREV_Y = "LobPrevY";
	private static final String LOB_PREV_Z = "LobPrevZ";
	/** 真·物理抛射：发射那一刻算好的初速度（格 / 刻）。 */
	private static final String LOB_REAL_VX = "LobRealVx";
	private static final String LOB_REAL_VY = "LobRealVy";
	private static final String LOB_REAL_VZ = "LobRealVz";
	private static final String LOB_HOMING = "LobHoming";
	private static final String LOB_LOCK_UUID = "LobLockUuid";
	/**
	 * ★ 本单：这次发射把生物弹药的 AI 临时关掉了（见 {@link #muteBallisticAi}）。
	 *
	 * <p>只恢复「我们自己关掉的那些」：本来就被命名牌 / 命令 {@code NoAI} 的保持原样。
	 */
	private static final String LOB_AI_MUTED = "LobAiMuted";
	private static final String LOB_LAUNCHER_ID = "LobLauncherId";
	/** 出膛速度（格/刻）：检索阶段不用它推进，只拿来算弹射物的伤害（速度 × 基础伤害）。 */
	private static final String LOB_BASE_SPEED = "LobBaseSpeed";
	/** 保险丝（刻）：检索卡死时的兜底，别让弹体永远停在半空。 */
	private static final String LOB_DEADLINE = "LobDeadline";
	private static final int LOB_MAX_TICKS = 1200;
	/** 「面向发射口」的朝向（玩家要求：弹药状态不能转向，一直看着炮口）。 */
	private static final String LOB_YAW = "LobYaw";
	private static final String LOB_PITCH = "LobPitch";
	/**
	 * 非朝上玩家弹体用的「直线档」前缀：{@code LobDirectX/Y/Z}。
	 * 存在这三个键 ⇒ 不走竖直检索，直接飞向该点（见 {@link #steerDirectShot}）。
	 */
	private static final String LOB_DIRECT = "LobDirect";

	/** 这颗弹药是否走直线追踪弹道（朝上发射时写了目标点 = 是）。 */
	private static boolean isLobShot(CompoundTag boost) {
		return boost.contains(LOB_TARGET_X);
	}

	/** 发射器服务端记忆的锁定生物（没锁 / 死了 / 没加载 = {@code null}，弹道退回固定落点）。 */
	@Nullable
	private static LivingEntity resolveLandingLock(ServerLevel level, WhirlwindLauncherEntity launcher) {
		UUID uuid = launcher.getLandingLockUuid();
		if (uuid == null) {
			return null;
		}
		return level.getEntity(uuid) instanceof LivingEntity living && living.isAlive() ? living : null;
	}

	// ------------------------------------------------------------------
	// ★ 两套发射逻辑：固定落点的「竖井检索弧线」/ 锁定生物的「抛物线」
	// ------------------------------------------------------------------

	/**
	 * <b>逻辑一（落点固定）</b>：发射那一刻把整条「上升检索 → 平移 → 俯冲检索」算好，
	 * 每段步长与刻数全部写进 {@link #LAUNCH_DATA}。
	 *
	 * <h3>两条竖井（玩家本轮的定义）</h3>
	 * <pre>
	 *   向上检索：发射点 y        → 发射点 y + 34   （{@link #RISE_SCAN_HEIGHT}）
	 *   向下检索：落点顶面 y + 34 → 落点顶面 y      （{@link #DESCEND_SCAN_HEIGHT}）
	 * </pre>
	 * 两段<b>各自独立</b>：发射点与落点不等高时，「落点那条竖井的顶端」和「发射点上方 34 格」
	 * 并不在同一个高度，平移段会把这段高差一起飞掉（见 {@link #travelPhase}）。
	 * 唯一会突破 34 的情况是路径中间有更高的地形 —— 那时把两条竖井一起抬到
	 * 「路径最高点 + {@link #ARC_CLEARANCE}」，否则弹体会从山坡里穿过去。
	 *
	 * <h3>时长</h3>
	 * 各段刻数由距离摊出来（速度见 {@link #ARC_RISE_SPEED} 等），
	 * 最后交给 {@link #fitArcBudget} 压进配置项 {@code hit_delay}（默认 50 刻 = 2.5 秒）。
	 *
	 * @param muzzle     炮口（弧线起点）
	 * @param landingX   落点格中心 X
	 * @param landingZ   落点格中心 Z
	 * @param landingTop 落点顶面 Y（下落终点）
	 */
	private static void planArc(ServerLevel level, Vec3 muzzle, double landingX, double landingZ,
			double landingTop, CompoundTag boost) {
		double horizontal = Math.hypot(landingX - muzzle.x, landingZ - muzzle.z);
		// 路径地形最高点 + 间隙：平移段横着飞过去时不能穿山（只在真的挡路时才抬得比 34 高）。
		double clearance = pathTop(level, muzzle, landingX, landingZ) + ARC_CLEARANCE;
		// ★ 本轮（玩家原话）：<b>向上检索 = 发射点 → 发射点上方 34 格</b>，
		//   <b>向下检索 = 落点 → 落点上方 34 格</b>。两段各自独立：
		//   发射点和落点不等高时，上升停在「发射点 + 34」，俯冲从「落点 + 34」开始，
		//   中间由平移段把这段高差顺带飞掉（见 travelPhase）。
		double riseTop = Math.min(SCAN_TOP_Y, Math.max(muzzle.y + RISE_SCAN_HEIGHT, clearance));
		double descendTop = Math.min(SCAN_TOP_Y, Math.max(landingTop + DESCEND_SCAN_HEIGHT, clearance));

		double riseHeight = Math.max(0.0D, riseTop - muzzle.y);
		double dropHeight = Math.max(0.0D, descendTop - landingTop);

		int riseTicks = Mth.clamp(Mth.ceil(riseHeight / ARC_RISE_SPEED), 3, 16);
		int travelTicks = Mth.clamp(Mth.ceil(horizontal / ARC_TRAVEL_SPEED), 1, 14);
		// 俯冲 = 抛物落体（匀加速）：落差 ÷ 俯冲分母得刻数。
		// ★ 本轮下限放到 6 刻：34 格落差只分 3 刻会像「啪」一下砸下来，
		//   给 6 刻才有「从高处越掉越快」的抛物线观感（整发仍远在预算之内）。
		int descendTicks = Mth.clamp(Mth.ceil(dropHeight / ARC_DIVE_DIVISOR), 6, 14);
		// 下落段并入俯冲 —— 弹体跟着检索游标一路砸到落点顶面，落地即结算（见 descendPhase）。
		int[] parts = fitArcBudget(new int[] { riseTicks, travelTicks, descendTicks });
		riseTicks = parts[0];
		travelTicks = parts[1];
		descendTicks = parts[2];

		boost.putDouble(LOB_APEX_Y, riseTop);
		boost.putDouble(LOB_DESCEND_TOP, descendTop);
		boost.putDouble(LOB_RISE_SPEED, riseHeight / riseTicks);
		boost.putDouble(LOB_TRAVEL_SPEED,
				Math.max(0.05D, horizontal / travelTicks));
		boost.putDouble(LOB_DESCEND_SPEED, dropHeight / descendTicks);
		// ★ 本单：俯冲 = 匀加速（抛物落体）。Σ(a·n) = a·t(t+1)/2 = dropHeight
		//   ⇒ a = 2·dropHeight / (t(t+1))，落多深都恰好 t 刻到底，
		//   速度从 0 平滑加起来，观感就是「从高处越掉越快」。
		//   旧键 LobDescendSpeed 保留作旧存档的匀速兜底。
		boost.putDouble(LOB_DIVE_ACCEL,
				2.0D * dropHeight / ((double) descendTicks * (descendTicks + 1)));
		boost.putDouble(LOB_DIVE_SPEED, 0.0D);
		FullFunnyMod.LOGGER.debug(
				"[whirlwind_launcher] plan arc: muzzle=({}, {}, {}) landing=({}, {}) riseTop={}"
						+ " descendTop={} h={} ticks={}+{}+{}={}",
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), fmt(landingX), fmt(landingTop),
				fmt(riseTop), fmt(descendTop), fmt(horizontal), riseTicks, travelTicks,
				descendTicks, riseTicks + travelTicks + descendTicks);
	}

	/**
	 * <b>逻辑二（落点固定）</b>：把弹药沿一条<b>真正的抛物线</b>抛到落点。
	 *
	 * <h3>轨迹</h3>
	 * 起点 = 炮口，终点 = 落点顶面中心。每刻按 {@code u = 已飞刻数 / 总刻数} 插值：
	 * <pre>
	 *   x, z = 起点 → 落点 的直线插值
	 *   y    = 起点 → 落点 的直线插值 + arch · 4u(1-u)      ← 这就是抛物线的「拱」
	 * </pre>
	 * {@code 4u(1-u)} 在 u=0 / u=1 处为 0、在 u=0.5 处为 1，所以起点、终点都严格落在两端，
	 * 中间拱起 {@code arch} 格：起手向上、过半后向下加速，是一条标准抛物线。
	 *
	 * <h3>时长（玩家原话「自动调整不同距离到达落点所需时间，最多不得超过 1.5 秒」）</h3>
	 * <pre>
	 *   总刻数 = ceil(6 + 水平距离 × 0.35 + 爬升 × 0.25 + 落差 × 0.1)
	 *          夹在 [{@link #BALLISTIC_MIN_TICKS}, {@link #BALLISTIC_MAX_TICKS}] 之间
	 * </pre>
	 * 也就是「越远越久」，但硬上限 {@link #BALLISTIC_MAX_TICKS} = 30 刻 = <b>1.5 秒</b>。
	 *
	 * @param muzzle     炮口（抛物线起点）
	 * @param landingX   落点格中心 X
	 * @param landingZ   落点格中心 Z
	 * @param landingTop 落点顶面 Y
	 */
	private static void planBallistic(ServerLevel level, Vec3 muzzle, double landingX, double landingZ,
			double landingTop, CompoundTag boost) {
		double horizontal = Math.hypot(landingX - muzzle.x, landingZ - muzzle.z);
		double drop = Math.max(0.0D, muzzle.y - landingTop);
		double climb = Math.max(0.0D, landingTop - muzzle.y);

		int ticks = Mth.clamp(
				Mth.ceil(6.0D + horizontal * 0.35D + climb * 0.25D + drop * 0.1D),
				BALLISTIC_MIN_TICKS, BALLISTIC_MAX_TICKS);

		// 拱高：距离越远拱得越高（4 ~ 20 格）；同时保证高过路径地形，
		// 否则抛物线会从山坡里穿过去（真撞上方块也会立刻生效，但那样就打不到目标了）。
		double base = Math.max(muzzle.y, landingTop);
		double arch = Mth.clamp(4.0D + horizontal * 0.25D, 4.0D, 20.0D);
		arch = Math.max(arch, pathTop(level, muzzle, landingX, landingZ) + ARC_CLEARANCE - base);
		arch = Mth.clamp(arch, 1.0D, Math.max(1.0D, SCAN_TOP_Y - base));

		boost.putInt(LOB_PHASE, PHASE_BALLISTIC);
		boost.putDouble(LOB_ORIGIN_X, muzzle.x);
		boost.putDouble(LOB_ORIGIN_Y, muzzle.y);
		boost.putDouble(LOB_ORIGIN_Z, muzzle.z);
		boost.putDouble(LOB_ARCH, arch);
		boost.putInt(LOB_BALLISTIC_TICKS, ticks);
		boost.putInt(LOB_BALLISTIC_TICK, 0);
		// 仅用于日志 / 旧读档兜底：这一发的最高点。
		boost.putDouble(LOB_APEX_Y, base + arch);
		FullFunnyMod.LOGGER.debug(
				"[whirlwind_launcher] plan ballistic: muzzle=({}, {}, {}) landing=({}, {})"
						+ " h={} arch={} ticks={} (max {})",
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), fmt(landingX), fmt(landingTop),
				fmt(horizontal), fmt(arch), ticks, BALLISTIC_MAX_TICKS);
	}

	/**
	 * ★ 本轮：<b>固定落点（没锁定）的「真·物理抛射」</b>（{@link #PHASE_BALLISTIC_REAL}）。
	 *
	 * <p>★ 本单：<b>锁定生物不再走这一档</b> —— 玩家要求「锁定生物时改为以前的定点打击」，
	 * 那一档是脚本抛物线 {@link #planBallistic} / {@link #PHASE_BALLISTIC}（每刻 {@code setPos}
	 * 摆到插值点、末刻精确落在目标身上）。真物理抛射只留给「选了地面落点」的情况。
	 *
	 * <p>弹道形状由玩家定死：<b>先上升、到最高点时正好飞了一半路程、然后下落</b> ——
	 * 也就是一条 {@code A < 0} 的二次函数。
	 *
	 * <p><b>★ 本单（玩家：「并没有跟着抛物线运动，而是上移」）的关键改动</b>：
	 * <b>顶点只管「水平走了一半」，不再强求「时间也正好一半」</b>。
	 * 以前 {@code h↑ = h↓ = T/2}，而 T 又被落差拉长（20 格落差 ⇒ T=22），于是只有 2 格的
	 * 拱高要摊在 11 刻里 —— 每刻升 0.18 格、加速度 0.03，上升段几乎是一条匀速斜线，
	 * 看上去就是「弹体被平移上去了」，一点抛物线曲率都没有。
	 *
	 * <p>现在上升段与下落段<b>各按自己的重力反解刻数</b>：
	 * <pre>
	 *   拱高  arch = clamp(0.22 · 水平距离, 2, 12)
	 *   上升  split = √(2·arch / g↑)              g↑ = {@value #BALLISTIC_GRAVITY_UP}
	 *   下落  h↓    = (1 + √(1 + 8·落差/g↓)) / 2   g↓ = {@value #BALLISTIC_GRAVITY_DOWN}
	 *   总长  T     = split + h↓
	 * </pre>
	 * 水平位移按「上升段走一半、下落段走一半」插值（见 {@link #ballisticPointAt}），
	 * 所以<b>顶点那一刻水平进度正好 50%</b>，玩家要求的那一条仍然成立；
	 * 而上升段因为刻数短、重力值固定，起手就有速度、到顶点迅速归零 —— 曲率是看得见的。
	 *
	 * <p>竖直位移的解析解见 {@link #ballisticYAt}：
	 * <pre>
	 *   t ≤ split：y = y0 + g↑·(t·(split−1) − t(t−1)/2)
	 *   t &gt; split：y = apex − g↓·(m(m−1)/2)      m = t − split
	 * </pre>
	 * 两条约束把 {@code g↑ / g↓} 反解出来：<b>顶点在 split 刻</b>、<b>末刻正好落在落点顶面</b>。
	 *
	 * <p>顶点高度不拍死：先按水平距离给拱高，沿途撞地形再由 {@link #arcClears}
	 * 逐步抬高顶点（抬高顶点不会改落点）。
	 *
	 * @return 算好的初速度（调用方据此 {@code setDeltaMovement} 并 {@code setNoGravity(false)}）
	 */
	private static Vec3 launchBallisticReal(ServerLevel level, Vec3 muzzle, double landingX, double landingZ,
			double landingTop, CompoundTag boost) {
		double horizontal = Math.hypot(landingX - muzzle.x, landingZ - muzzle.z);
		// ★ 本单：顶点必须高过「炮口 / 落点」里较高的那个 —— 这样前半程一定在升、
		//   后半程一定在降，玩家看到的就是「抛出去」而不是「往下一扔」。
		double base = Math.max(muzzle.y, landingTop);
		double arch = ballisticArch(horizontal);
		double apex = base + arch;
		int split = ballisticRiseTicks(arch, apex - muzzle.y);
		int total = ballisticTotalTicks(split, apex - landingTop);
		double ceiling = base + BALLISTIC_MAX_APEX;
		// 沿途有山 / 房顶 ⇒ 抬高顶点（不是加长上升段）：顶点越高弧线越拱，
		// 落点仍由后半段重力反解保证，一点不差。
		for (int guard = 0; guard < 64; guard++) {
			if (arcClears(level, muzzle, landingX, landingZ, landingTop, apex, split, total)
					|| apex >= ceiling) {
				break;
			}
			apex = Math.min(ceiling, apex + BALLISTIC_APEX_STEP);
			split = ballisticRiseTicks(apex - base, apex - muzzle.y);
			total = ballisticTotalTicks(split, apex - landingTop);
		}
		Vec3 v = ballisticPointAt(muzzle, landingX, landingTop, landingZ, apex, split, total, 1)
				.subtract(muzzle)
				// 实体自己那一刻还会被原版重力拉一下，先补回来，出膛第一帧就贴着弧线。
				.add(0.0D, BALLISTIC_GRAVITY, 0.0D);
		boost.putInt(LOB_PHASE, PHASE_BALLISTIC_REAL);
		boost.putDouble(LOB_ORIGIN_X, muzzle.x);
		boost.putDouble(LOB_ORIGIN_Y, muzzle.y);
		boost.putDouble(LOB_ORIGIN_Z, muzzle.z);
		boost.putDouble(LOB_LANDING_X, landingX);
		boost.putDouble(LOB_LANDING_Z, landingZ);
		boost.putDouble(LOB_LANDING_TOP, landingTop);
		boost.putDouble(LOB_REAL_APEX, apex);
		boost.putInt(LOB_REAL_SPLIT, split);
		boost.putInt(LOB_REAL_TOTAL, total);
		boost.putInt(LOB_REAL_TICKS, 0);
		boost.putDouble(LOB_REAL_VX, v.x);
		boost.putDouble(LOB_REAL_VY, v.y);
		boost.putDouble(LOB_REAL_VZ, v.z);
		// 每发一条（INFO）：玩家再反馈「还在乱飞」时，这一行直接给出 T、顶点、初速度与落点。
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] launch ballistic-real: muzzle=({}, {}, {}) landing=({}, {})"
						+ " h={} split={} T={} apex={} v=({}, {}, {})",
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), fmt(landingX), fmt(landingTop),
				fmt(horizontal), split, total, fmt(apex), fmt(v.x), fmt(v.y), fmt(v.z));
		return v;
	}

	/**
	 * <b>弧顶高度（拱高）</b>：只看水平距离，<b>与落差无关</b>。
	 *
	 * <p>近处至少 {@value #BALLISTIC_MIN_LOFT} 格（否则看不出「先上升」），
	 * 远处按 {@value #BALLISTIC_ARCH_RATIO} × 水平距离长，封顶 {@link #BALLISTIC_MAX_ARCH}。
	 *
	 * <p>以前这里写过 {@code 1.5 + 0.12·水平 + 0.25·落差}：落差那一项会把「近距大落差」
	 * 顶成 5 格拱高，叠加被落差拉长的 T，出膛角直接飙到 65° ——「竖直往上飞」就是它。
	 * 现在拱高只管高度，爬升快慢由 {@link #BALLISTIC_GRAVITY_UP} 决定，两者互不牵连。
	 */
	private static double ballisticArch(double horizontal) {
		return Mth.clamp(horizontal * BALLISTIC_ARCH_RATIO, BALLISTIC_MIN_LOFT, BALLISTIC_MAX_ARCH);
	}

	/**
	 * <b>上升段要几刻？</b> —— {@code split = √(2·拱高 / g↑)}。
	 *
	 * <p>g↑ 固定（{@link #BALLISTIC_GRAVITY_UP}），所以「拱高越大爬得越久」这件事是
	 * 二次关系：拱高 2 格 ⇒ 6 刻，拱高 8.8 格 ⇒ 12 刻。起手竖直速度
	 * {@code vy0 = 2·拱高/split}（2 格 ⇒ 0.67 格/刻），到顶点正好归零。
	 */
	private static int ballisticRiseTicks(double arch, double rise) {
		double byGravity = Math.sqrt(2.0D * Math.max(0.5D, arch) / BALLISTIC_GRAVITY_UP);
		double bySpeed = 2.0D * Math.max(0.0D, rise) / BALLISTIC_MAX_RISE_SPEED;
		return Mth.clamp(Mth.ceil(Math.max(byGravity, bySpeed)), 2, BALLISTIC_REAL_MAX_TICKS / 2);
	}

	/**
	 * <b>下落段要几刻？</b> —— 反解离散积分 {@code 落差 = g↓·h(h−1)/2}：
	 * {@code h = (1 + √(1 + 8·落差/g↓)) / 2}。
	 *
	 * <p>这一步是「弹体被重力带走」的真实刻画：落差越大落得越久，末速
	 * {@code ≈ √(2·落差·g↓)} 也越大 —— 而不是像以前那样为了把末速压到 4 格/刻，
	 * 反手把总刻数拉长、顺带把上升段摊成一条直线。
	 */
	private static int ballisticFallTicks(double drop) {
		double d = Math.max(0.05D, drop);
		double ticks = (1.0D + Math.sqrt(1.0D + 8.0D * d / BALLISTIC_GRAVITY_DOWN)) / 2.0D;
		return Mth.clamp(Mth.ceil(ticks), 2, BALLISTIC_REAL_MAX_TICKS);
	}

	/** 总刻数 = 上升刻数 + 下落刻数（下落段至少 2 刻，整体不超过 {@link #BALLISTIC_REAL_MAX_TICKS}）。 */
	private static int ballisticTotalTicks(int split, double drop) {
		int total = Math.max(split, 1) + Math.max(2, ballisticFallTicks(drop));
		return Math.min(BALLISTIC_REAL_MAX_TICKS, total);
	}

	/**
	 * 这条抛物线（{@code from} → {@code (tx, ty, tz)}，顶点 {@code apex}，
	 * 上升 {@code split} 刻、共 {@code ticks} 刻）沿途会不会撞地？
	 *
	 * <p>逐刻按 {@link #ballisticPointAt} 取点，和该列地表比较（{@code getHeight} 返回的是
	 * 最高阻挡方块<b>上面那一格</b>，所以实际要 {@code y >= height + 0.25} 才算不撞）。
	 * 前两刻跳过：那时弹体还贴在炮口 / 发射器自己那一格里。
	 */
	private static boolean arcClears(ServerLevel level, Vec3 from, double tx, double tz, double ty,
			double apex, int split, int ticks) {
		// 末刻一定正好落在落点顶面，最后两刻跳过 —— 否则「终点本身」永远比地表低半格，
		// 任何一发都会被判成「会撞地」，弧线被无脑抬到最高。
		for (int i = 2; i < ticks - 1; i++) {
			Vec3 p = ballisticPointAt(from, tx, ty, tz, apex, split, ticks, i);
			// 还在炮口那一列：手上的方块（发射器本体）不算障碍。
			if (Math.abs(p.x - from.x) < 1.5D && Math.abs(p.z - from.z) < 1.5D) {
				continue;
			}
			int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(p.x), Mth.floor(p.z));
			if (p.y < surface + 0.25D) {
				return false;
			}
		}
		return true;
	}

	/**
	 * ★ 本单：<b>生物弹药 —— 临时关掉 AI，让它像箭 / 掉落物一样被物理抛出去。</b>
	 *
	 * <p>为什么必须关：{@code Mob#tick} 里的 {@code aiStep()} 每刻都会按寻路目标重写
	 * {@code deltaMovement}，我们写进去的抛射速度下一刻就被它自己的 AI 覆盖 ——
	 * 表现就是「生物不肯飞，原地走两步然后掉下去」。关掉 AI 后只剩原版物理（重力 + 碰撞），
	 * 于是它和箭一样沿抛物线被抛出去。
	 *
	 * <p>只对 {@link Mob} 有效（{@code setNoAi} 只存在于 Mob）。关过的实体在
	 * {@link #endBoost} 里按 {@link #LOB_AI_MUTED} 标记恢复 ——
	 * 只恢复「我们自己关掉的那些」，本来就被命名牌 / 命令 {@code NoAI} 的保持原样。
	 */
	private static void muteBallisticAi(Entity entity, CompoundTag boost) {
		if (entity instanceof Mob mob && !mob.isNoAi()) {
			mob.setNoAi(true);
			boost.putBoolean(LOB_AI_MUTED, true);
		}
	}

	/**
	 * 整条抛物线的<b>解析解位置</b>：{@code tick} 刻时弹体该在哪。
	 *
	 * <p>形状定义（玩家要求：<b>先升 → 顶点正好在路程一半 → 后降</b>，即 {@code A < 0} 的二次函数）：
	 * <pre>
	 *   上升段 t ≤ split：y = y0 + g↑·(t·(split−1) − t(t−1)/2)
	 *   下降段 t &gt; split：y = apex − g↓·(m(m−1)/2)      // m = t − split
	 * </pre>
	 * 两条边界条件把两个重力反解出来：
	 * <ul>
	 *   <li>{@code y(split) = apex} ⇒ {@code g↑ = 2(apex − y0) / (split(split−1))}，
	 *       且该刻竖直速度为 0（{@code y(split) − y(split−1) = g↑(split−1)/…} 恰为 0 项）；</li>
	 *   <li>{@code y(T) = ty} ⇒ {@code g↓ = 2(apex − ty) / (h↓(h↓−1))}。</li>
	 * </ul>
	 *
	 * <p><b>★ 关键</b>：水平位移是<b>按段</b>插值的 —— 上升段走 {@code H/2}、下降段走
	 * {@code H/2}（见 {@link #horizontalProgress}），所以「顶点那一刻水平进度正好 50%」
	 * 与「上升/下降各占多少时间」是<b>两件独立的事</b>。
	 * 以前把两者绑在一起（{@code split = T/2}），落差一大 T 就被拉长，上升段被摊平成
	 * 一条匀速斜线 —— 玩家说的「没有走抛物线，而是上移」就是那个。
	 */
	private static Vec3 ballisticPointAt(Vec3 origin, double tx, double ty, double tz, double apex,
			int split, int total, int tick) {
		int t = Mth.clamp(tick, 0, Math.max(1, total));
		double u = horizontalProgress(t, split, total);
		return new Vec3(Mth.lerp(u, origin.x, tx), ballisticYAt(origin.y, ty, apex, split, total, t),
				Mth.lerp(u, origin.z, tz));
	}

	/**
	 * 水平进度（0~1）：<b>上升段走到 0.5、下降段从 0.5 走到 1</b>。
	 *
	 * <p>于是顶点（{@code t = split}）那一刻，弹体的水平位移正好是全程的一半 ——
	 * 这是玩家明确要求的那一条，且与两段的<b>时间</b>长短无关。
	 * 落差大时下降段刻数更多，水平速度会慢一点（弹体是「砸下去」而不是「平着飘过去」），
	 * 这正是真实抛射落到低处时的观感。
	 */
	private static double horizontalProgress(int tick, int split, int total) {
		int s = Mth.clamp(split, 1, Math.max(1, total - 1));
		int t = Mth.clamp(tick, 0, Math.max(1, total));
		if (t <= s) {
			return 0.5D * t / s;
		}
		return 0.5D + 0.5D * (t - s) / (double) Math.max(1, total - s);
	}

	/** {@link #ballisticPointAt} 的竖直分量（离散积分，与「每刻设一次速度」逐刻累加等价）。 */
	private static double ballisticYAt(double y0, double ty, double apex, int split, int total, int tick) {
		int s = Mth.clamp(split, 2, Math.max(2, total - 1));
		int t = Mth.clamp(tick, 0, Math.max(1, total));
		if (t <= s) {
			double g = ballisticGravityUp(y0, apex, split);
			return y0 + g * (t * (double) (s - 1) - t * (double) (t - 1) * 0.5D);
		}
		double g = ballisticGravityDown(ty, apex, total, split);
		int m = t - s;
		return apex - g * (m * (double) (m - 1) * 0.5D);
	}

	/** 上升段重力：让 {@code y(split)} 正好等于顶点（该刻竖直速度归零）。 */
	private static double ballisticGravityUp(double y0, double apex, int split) {
		int s = Math.max(2, split);
		double loft = Math.max(0.05D, apex - y0);
		return 2.0D * loft / (s * (double) (s - 1));
	}

	/** 下降段重力：让 {@code y(T)} 正好落在落点顶面（{@code h↓ = T − split} 刻走完 {@code apex − ty}）。 */
	private static double ballisticGravityDown(double ty, double apex, int total, int split) {
		int m = Math.max(2, total - Math.max(1, split));
		double drop = Math.max(0.05D, apex - ty);
		return 2.0D * drop / (m * (double) (m - 1));
	}

	/**
	 * 本刻应该给弹体什么速度 —— <b>就是这条抛物线的初速度在这一刻的值</b>。
	 *
	 * <p>算法只有两步，<b>绝不</b>用「目标点 − 当前位置」一步补完（那等于把弹体
	 * 直接摆到弧线上，玩家看到的就是「上移 / 瞬移」）：
	 * <ol>
	 *   <li><b>沿弧线走一步</b>：{@code v = 弧线(t+1) − 弧线(t)}，再补上实体自己那一刻
	 *       会被原版扣掉的重力。这就是「速度」，位移仍是物理 {@code move()} 一格一格走出来的；</li>
	 *   <li><b>小幅回正</b>：只有当前位置离弧线还很近（{@link #BALLISTIC_TRACK_SNAP} 格内）时，
	 *       才把这点偏差按比例掺进速度里，并且<b>每刻最多掺
	 *       {@value #BALLISTIC_TRACK_CORRECTION} 格/刻</b>。偏差大（被打断、撞了方块、
	 *       生成点和炮口差了半格…）就只轻推 15%，让物理自己飞完，绝不一帧拉回去。</li>
	 * </ol>
	 */
	private static Vec3 ballisticStepVelocity(Entity entity, Vec3 origin, double tx, double ty, double tz,
			double apex, int split, int total, int elapsed) {
		int t = Mth.clamp(elapsed, 0, Math.max(0, total));
		int n = Math.min(total, t + 1);
		Vec3 here = ballisticPointAt(origin, tx, ty, tz, apex, split, total, t);
		Vec3 next = ballisticPointAt(origin, tx, ty, tz, apex, split, total, n);
		// ① 沿弧线走一步 = 初速度在这条抛物线上的自然延续。
		double vx = next.x - here.x;
		double vy = next.y - here.y + entityGravity(entity);
		double vz = next.z - here.z;
		// ② 偏差回正：按比例掺一点，且限幅 —— 这是「修正」，不是「摆位」。
		//    玩家<b>完全不修</b>：服务端读到的坐标是客户端上一刻报上来的（有延迟），
		//    拿它算偏差会把「延迟」当成「偏离」，于是每刻多推 0.5 格、整段偏出好几格。
		//    玩家的位置由客户端物理按我们推过去的速度推进，只要速度对，轨迹就对。
		if (!(entity instanceof ServerPlayer)) {
			double ex = here.x - entity.getX();
			double ey = here.y - entity.getY();
			double ez = here.z - entity.getZ();
			double err = Math.sqrt(ex * ex + ey * ey + ez * ez);
			if (err > 1.0E-4D) {
				// 偏差已经很大：多半是生成点差半格 / 被方块卡了一下 / 目标瞬移，
				// 这时候一律全额回正就是一帧瞬移，改成只给一点点推力。
				double gain = err > BALLISTIC_TRACK_SNAP ? 0.15D : 1.0D;
				double cx = ex * gain;
				double cy = ey * gain;
				double cz = ez * gain;
				double len = Math.sqrt(cx * cx + cy * cy + cz * cz);
				if (len > BALLISTIC_TRACK_CORRECTION) {
					double f = BALLISTIC_TRACK_CORRECTION / len;
					cx *= f;
					cy *= f;
					cz *= f;
				}
				vx += cx;
				vy += cy;
				vz += cz;
			}
		}
		double horizontal = Math.hypot(vx, vz);
		if (horizontal > 4.0D) {
			double k = 4.0D / horizontal;
			vx *= k;
			vz *= k;
		}
		return new Vec3(vx, Mth.clamp(vy, -6.0D, 6.0D), vz);
	}

	/** 各类弹体在原版 {@code tick} 里自己会施加的重力（格 / 刻²），用来提前补掉这一下。 */
	private static double entityGravity(Entity entity) {
		if (entity instanceof LivingEntity) {
			return 0.08D;
		}
		if (entity instanceof ItemEntity) {
			return 0.04D;
		}
		return BALLISTIC_GRAVITY;
	}

	/**
	 * 沿「炮口 → 落点」的水平线采样地表高度，返回路径上的最高点。
	 *
	 * <p>用 {@link Heightmap.Types#MOTION_BLOCKING}（树叶 / 屋顶 / 水都算），
	 * 平移段只要高过它就能横着飞过去 —— 弧顶降到几十格之后，
	 * 这一步是「不穿山」的唯一保证。
	 */
	private static double pathTop(Level level, Vec3 muzzle, double landingX, double landingZ) {
		double span = Math.hypot(landingX - muzzle.x, landingZ - muzzle.z);
		int samples = Mth.clamp((int) Math.ceil(span), 2, 48);
		double top = Double.NEGATIVE_INFINITY;
		for (int i = 0; i <= samples; i++) {
			double t = (double) i / samples;
			int x = Mth.floor(Mth.lerp(t, muzzle.x, landingX));
			int z = Mth.floor(Mth.lerp(t, muzzle.z, landingZ));
			top = Math.max(top, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
		}
		return top;
	}

	/**
	 * 把三段刻数压进 {@link #ARC_MAX_TICKS}。
	 *
	 * <p>每轮挑<b>最长的那一段</b>减 1 刻，直到总长合规 —— 效果是「等比例压缩」：
	 * 远距离落点不会因为整体超预算就把俯冲段砍成 1 刻（那样会「啪」一下砸地），
	 * 而是三段一起变快。
	 *
	 * @return 压好的 {@code [上升, 平移, 俯冲]}（每段至少 1 刻）
	 */
	private static int[] fitArcBudget(int[] parts) {
		int total = parts[0] + parts[1] + parts[2];
		// 命中延迟（hit_delay，默认 50 刻 = 2.5 秒）就是总时长上限。
		int budget = FullFunnyConfig.launcherHitDelayTicks();
		while (total > budget) {
			int longest = 0;
			for (int i = 1; i < parts.length; i++) {
				if (parts[i] > parts[longest]) {
					longest = i;
				}
			}
			if (parts[longest] <= 1) {
				break;
			}
			parts[longest]--;
			total--;
		}
		return parts;
	}

	/** 这一发的弧顶 Y（旧存档没有这个键 ⇒ 退回老的 {@link #SCAN_TOP_Y}）。 */
	private static double apexOf(CompoundTag boost) {
		return boost.contains(LOB_APEX_Y) ? boost.getDoubleOr(LOB_APEX_Y, 0.0D) : SCAN_TOP_Y;
	}

	/** 某一段的每刻步长（格/刻）；键缺失或为 0 时退回 {@code fallback}。 */
	private static double speedOf(CompoundTag boost, String key, double fallback) {
		double speed = boost.getDoubleOr(key, 0.0D);
		return speed > 1.0E-4D ? speed : fallback;
	}


	/**
	 * <b>朝上发射的弹道状态机（★ 东蜂快递式：升空 → 平飞 → 俯冲砸落）</b>。
	 *
	 * <h3>阶段</h3>
	 * <ol>
	 *   <li><b>{@link #PHASE_RISE} 上升检索</b>：从炮口<b>竖直向上</b>扫，
	 *       每格都问一句「这颗弹药能不能砸开它」。能 ⇒ 砸掉继续升；不能 ⇒
	 *       <b>停在那一格的下面</b>（玩家原话「发射到能够插到那个方块下面」），
	 *       整发到此结束。一路清到<b>本发弧顶</b>（{@link #LOB_APEX_Y}）⇒ 进入下一阶段。</li>
	 *   <li><b>{@link #PHASE_TRAVEL} 平移到落点上方</b>：在弧顶上水平挪到落点的 XZ。
	 *       ★ 到位后<b>不再停顿</b>，直接转入俯冲。</li>
	 *   <li><b>{@link #PHASE_DESCEND} 俯冲</b>：弹体本体跟着检索游标一起往下砸落点那一列
	 *       （东蜂快递导弹式俯冲，见 {@link #descendPhase}）；砸不动 ⇒ 当场落在那格顶面上，
	 *       全空 ⇒ 砸在落点顶面上，落地即结算弹射物效果。</li>
	 *   <li><b>{@link #PHASE_FREEFALL} 自由落体</b>：<b>只有玩家弹体</b>走这一档 ——
	 *       到弧顶后松手，每刻 {@code v ← (v + 0.08) × 0.98}（原版重力），
	 *       从高处越掉越快（终速 ≈ 3.92 格/刻），落地同样即时结算（见 {@link #freeFallPhase}）。</li>
	 *   <li><b>{@link #PHASE_FALL} / {@link #PHASE_HOLD}</b>：仅旧存档兼容
	 *       （读档读到停在旧阶段的弹体时照旧走完），新弹体不再进入。</li>
	 * </ol>
	 *
	 * <h3>为什么是自己 {@code setPos} 而不是写速度</h3>
	 * 每刻最多推进几十格，而{@code move()} 每刻只做一次碰撞裁剪 ——
	 * 交给原版物理，弹体会在第一格方块上撞停（而且原版箭撞到方块还会 {@code inGround} 冻住）。
	 * 这里每刻直接算出新坐标，<b>先把这一段的方块处理掉、再把人放过去</b>。
	 *
	 * <p>玩家弹体的位置是客户端权威的（服务端 {@code setPos} 会被下一包拽回去），
	 * 所以 {@link #placeLobEntity} 对它走 {@code teleportTo}；朝向也一并锁死成
	 * 「面向发射口」（玩家要求：弹药状态不能转向、不能移动）。
	 */
	private static void steerLobShot(ServerLevel level, Entity entity, CompoundTag boost, int ticks) {
		// 直线那一档（非朝上的玩家弹体 / 旧存档）：目标点直飞，到了就收尾。
		if (boost.contains(LOB_DIRECT)) {
			steerDirectShot(level, entity, boost, ticks);
			return;
		}
		switch (boost.getIntOr(LOB_PHASE, 0)) {
			case PHASE_RISE -> risePhase(level, entity, boost);
			case PHASE_TRAVEL -> travelPhase(level, entity, boost);
			case PHASE_HOLD -> holdPhase(entity, boost);
			case PHASE_DESCEND -> descendPhase(level, entity, boost);
			case PHASE_FREEFALL -> freeFallPhase(level, entity, boost);
			case PHASE_FALL -> fallPhase(level, entity, boost);
			case PHASE_BALLISTIC -> ballisticPhase(level, entity, boost);
			case PHASE_BALLISTIC_REAL -> realBallisticPre(entity, boost);
			default -> {
				// 旧存档 / 数据被改坏：当成「已经在落点上方」直接下落。
				// 加速度给 0 ⇒ fallPhase 会退化成「剩余距离 / 剩余刻数」的匀速插值，照样落地。
				boost.putInt(LOB_PHASE, PHASE_FALL);
				boost.putDouble(LOB_FALL_SPEED, 0.0D);
				boost.putDouble(LOB_FALL_ACCEL, 0.0D);
				boost.putInt(LOB_FALL_LEFT, FALL_TICKS);
			}
		}
	}

	/**
	 * ① 上升检索：竖直向上扫，<b>撞到方块就停在它下面</b>，整发到此结束；
	 * 一路扫到顶（{@link #SCAN_TOP_Y}）没有任何方块才转平移。
	 *
	 * <p>★ 本单：破坏力设计已整体取消 —— 检索不再判断「这一格能不能砸开」，
	 * 只要碰到方块（空气 / 流体以外）就视为<b>无法击破</b>，弹体插在它下面。
	 */
	private static void risePhase(ServerLevel level, Entity entity, CompoundTag boost) {
		double planeX = boost.getDoubleOr(LOB_PLANE_X, 0.0D);
		double planeZ = boost.getDoubleOr(LOB_PLANE_Z, 0.0D);
		double apex = apexOf(boost);
		double riseSpeed = speedOf(boost, LOB_RISE_SPEED, ARC_RISE_SPEED);
		double y = entity.getY();
		double nextY = Math.min(apex, y + riseSpeed);
		// 从「弹体当前所在的这一格」开始：炮口可能正贴着方块，漏掉它就会穿进去。
		int from = Mth.floor(y);
		int to = Mth.floor(nextY);
		for (int by = from; by <= to; by++) {
			BlockPos pos = BlockPos.containing(planeX, by, planeZ);
			if (!isScanBlock(level, pos)) {
				continue;
			}
			// 撞到方块 ⇒ 「插到那个方块下面」：贴着它的底面停住，整发到此为止。
			// 这一步也要先做实体扫掠：箭插进去之前撞到生物，就算命中。
			if (!moveLobEntity(level, entity, boost, planeX, by - 0.5D, planeZ)) {
				return;
			}
			// ★ 本单：箭是「从下往上扎进方块底面」的。上一轮只摆姿势 + 恢复重力，
			//   结果箭直接掉回地面 —— 玩家要的是「插在方块上」。
			//   正确做法：摆成竖直头朝上（与落地的「头朝下」相反，见 LANDED_ARROW_XROT），
			//   再给它一点向上的速度，让原版 {@code AbstractArrow#tick} 自己沿速度 clip
			//   到头顶这格方块、走 {@code onHitBlock} 把 {@code inGround} 置上 ——
			//   朝向（按速度算=头朝上）、嵌入深度（原版会往回缩一点贴住面）、
			//   以及「光灵箭未插稳时每刻撒粒子」的自动停止，全部由原版逻辑保证。
			//   速度 0.6 > 到方块底面的最大距离 0.5：本刻就能撞上。
			//   endBoost 同时把重力还回来：万一这格方块不是实体碰撞箱（罕见），
			//   箭顶多再飞半格就掉头落回 —— 不会悬空、也不会冒粒子。
			if (entity instanceof AbstractArrow blockedArrow) {
				blockedArrow.setXRot(-LANDED_ARROW_XROT);
				blockedArrow.xRotO = -LANDED_ARROW_XROT;
				blockedArrow.setDeltaMovement(0.0D, 0.6D, 0.0D);
			} else {
				// ★ 本轮：非箭弹体（TNT / 药水 / 珍珠…）首次碰到方块 ⇒ 当场生效
				//   （TNT 引信清零，本刻就炸），不再「贴着方块再闪 4 秒」。
				triggerProjectileContact(entity, new Vec3(0.0D, 1.0D, 0.0D));
			}
			endBoost(entity, "rise-blocked");
			return;
		}
		if (!moveLobEntity(level, entity, boost, planeX, nextY, planeZ)) {
			return;
		}
		if (nextY >= apex) {
			boost.putInt(LOB_PHASE, PHASE_TRAVEL);
		}
	}

	/**
	 * ② 平移：把弹体从「发射点上方 34 格」挪到「落点上方 34 格」（这一段不检索，纯位移）。
	 *
	 * <p>★ 本轮：两个 34 格是<b>各自独立</b>的（见 {@link #planArc}），所以发射点和落点不等高时
	 * 平移段不是纯水平 —— 终点高度是 {@link #LOB_DESCEND_TOP}，整段是一条
	 * 「横着挪 + 顺带爬升 / 下降」的斜线。等高时它退化回原来的水平平移。
	 */
	private static void travelPhase(ServerLevel level, Entity entity, CompoundTag boost) {
		double targetX = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double targetZ = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double speed = speedOf(boost, LOB_TRAVEL_SPEED, ARC_TRAVEL_SPEED);
		double y = entity.getY();
		double targetY = boost.contains(LOB_DESCEND_TOP) ? boost.getDoubleOr(LOB_DESCEND_TOP, 0.0D) : y;
		double dx = targetX - entity.getX();
		double dz = targetZ - entity.getZ();
		double dy = targetY - y;
		double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
		// ★ 本单：平移段不撒拖尾 —— 玩家要求「删除弹药水平运动的拖尾粒子」。
		//   placeLobEntity 会把 KEY_SPEED 写成「本刻位移」，而 Post 的拖尾按它铺雾；
		//   每次位移后清零，Post 看到 travelled = 0 就不会再沿水平弹道撒粒子。
		boost.putDouble(KEY_SPEED, 0.0D);
		if (dist <= speed) {
			if (hitBlockAlong(level, entity, boost, entity.position(),
					new Vec3(targetX, targetY, targetZ))) {
				return;
			}
			if (!moveLobEntity(level, entity, boost, targetX, targetY, targetZ)) {
				return;
			}
			// ★ 到顶点不停留，立刻进入下降段（检索游标 = 落点竖井的顶端）。
			boost.putDouble(KEY_SPEED, 0.0D);
			boost.putDouble(LOB_SCAN_Y, targetY);
			if (entity instanceof ServerPlayer) {
				// ★ 本单（玩家原话「玩家达到最高处后做自由落体运动」）：
				//   玩家弹体到弧顶后不再走反解出来的脚本俯冲，改为<b>真·自由落体</b> ——
				//   每刻 (v + 0.08) × 0.98，和玩家自己从高空掉下来是同一条曲线。
				//   同时把头低下去（pitch = +90 = 朝下），飞行中看着自己砸向落点。
				boost.putInt(LOB_PHASE, PHASE_FREEFALL);
				boost.putDouble(LOB_FREEFALL_SPEED, 0.0D);
				boost.putFloat(LOB_PITCH, 90.0F);
				entity.setXRot(90.0F);
			} else {
				boost.putInt(LOB_PHASE, PHASE_DESCEND);
			}
			return;
		}
		double step = speed / dist;
		Vec3 next = new Vec3(entity.getX() + dx * step, y + dy * step, entity.getZ() + dz * step);
		if (hitBlockAlong(level, entity, boost, entity.position(), next)) {
			return;
		}
		moveLobEntity(level, entity, boost, next.x, next.y, next.z);
		// 同上：平移的每一步都不留拖尾（placeLobEntity 刚写入的 KEY_SPEED 清零）。
		boost.putDouble(KEY_SPEED, 0.0D);
	}

	/** ③ 等待（旧存档兼容）：新弹体到顶点不停留（见 {@link #TOP_HOLD_TICKS}）。 */
	private static void holdPhase(Entity entity, CompoundTag boost) {
		// 弹体悬停不动 ⇒ 本刻速度清零：否则 Post 的拖尾会拿「平移最后一步的位移」
		// 沿旧方向在原地再撒一条几十格的雾（与 descendPhase 悬停时同一处坑）。
		boost.putDouble(KEY_SPEED, 0.0D);
		int left = boost.getIntOr(LOB_HOLD, 0) - 1;
		if (left <= 0) {
			boost.putInt(LOB_HOLD, 0);
			// 游标从「弹体此刻的高度」起步（= 本发弧顶）：下降检索只动游标，不动弹体。
			boost.putDouble(LOB_SCAN_Y, entity.getY());
			boost.putInt(LOB_PHASE, PHASE_DESCEND);
		} else {
			boost.putInt(LOB_HOLD, left);
		}
	}

	/**
	 * ④ 俯冲（东蜂快递式）：<b>弹体本体跟着检索游标一起往下砸</b>。
	 *
	 * <p>★ 本轮重做：以前弹体悬停在弧顶、只让隐形游标往下扫，扫完再从弧顶自由落体 ——
	 * 观感是「顿在半空一下、再掉下来」。现在改成导弹俯冲：弹体每刻以<b>匀加速</b>下移
	 * （抛物落体，见 {@link #planArc} 的反解与 {@link #LOB_DIVE_ACCEL}）、沿途照旧检索
	 * 落点那一列，撞到砸不动的方块就<b>当场落在那一格顶面上</b>并结算弹射物效果；
	 * 一路扫到落点顶面则正好砸在落点上。整段下降与上升共用同一套「检索 + 拖尾」，
	 * 观感就是一条连续的弹道：升空 → 平飞 → 从高处越掉越快地砸下去。
	 *
	 * <p>弹体的每刻位移走 {@link #moveLobEntity}（带线段实体扫掠 —— 俯冲的箭
	 * 路过生物也会当场命中），所以 {@code KEY_SPEED} 由 {@link #placeLobEntity}
	 * 写回「本刻真实位移」；粒子柱由 {@link #emitScanTrail} 沿「本刻扫过的那一段」铺，
	 * 且与弹体拖尾统一取<b>弹体中心线</b>高度（见那里的高度对齐说明）。
	 */
	private static void descendPhase(ServerLevel level, Entity entity, CompoundTag boost) {
		// ★ 本单兜底：玩家弹体万一走到这一档（旧存档 / 数据被改坏），也一律改走自由落体 ——
		//   玩家弹药不许再走「发射时反解刻数」的脚本俯冲。
		if (entity instanceof ServerPlayer) {
			boost.putInt(LOB_PHASE, PHASE_FREEFALL);
			boost.putDouble(LOB_FREEFALL_SPEED,
					Math.max(0.0D, boost.getDoubleOr(LOB_DIVE_SPEED, 0.0D)));
			boost.putDouble(LOB_SCAN_Y, entity.getY());
			freeFallPhase(level, entity, boost);
			return;
		}
		double planeX = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double planeZ = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double top = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		double from = boost.getDoubleOr(LOB_SCAN_Y, 0.0D);
		// ★ 本单：抛物落体 —— 速度每刻累加 LobDiveAccel，从弧顶「越掉越快」；
		//   旧存档没有这两个键 ⇒ 退回 LobDescendSpeed 的匀速俯冲。
		double diveAccel = boost.getDoubleOr(LOB_DIVE_ACCEL, 0.0D);
		double speed;
		if (diveAccel > 1.0E-4D) {
			speed = boost.getDoubleOr(LOB_DIVE_SPEED, 0.0D) + diveAccel;
			boost.putDouble(LOB_DIVE_SPEED, speed);
		} else {
			speed = speedOf(boost, LOB_DESCEND_SPEED, ARC_DIVE_DIVISOR);
		}
		double next = Math.max(top, from - speed);
		// 兜底：线段实体扫掠命中时 moveLobEntity 返回 false（弹体已收尾），直接退出。
		boost.putDouble(KEY_SPEED, 0.0D);
		// 从「弹体当前所在的这一格」开始：上一刻可能只扫到那格的一半。
		int fromY = Mth.floor(from);
		int toY = Mth.floor(next);
		for (int by = fromY; by >= toY; by--) {
			BlockPos pos = BlockPos.containing(planeX, by, planeZ);
			if (!isScanBlock(level, pos)) {
				continue;
			}
			// 砸不动 ⇒ 俯冲终结在这一格的<b>顶面</b>：粒子柱只铺到顶面，
			// 弹体落到顶面那一刻就地结算弹射物效果（与 fallPhase 落地同一套结算）。
			double stopY = by + 1.0D;
			emitScanTrail(level, planeX, planeZ, from, stopY, entity);
			if (!moveLobEntity(level, entity, boost, planeX, stopY, planeZ)) {
				return;
			}
			boost.putDouble(LOB_LANDING_TOP, stopY);
			settleLandingImpact(level, entity);
			endBoost(entity, "landed");
			return;
		}
		emitScanTrail(level, planeX, planeZ, from, next, entity);
		if (!moveLobEntity(level, entity, boost, planeX, next, planeZ)) {
			return;
		}
		// placeLobEntity 会把 KEY_SPEED 写成「本刻位移」；Post 的拖尾由 emitScanTrail
		// 负责了，这里清零防止它再沿弹道多撒一遍（双重密度）。
		boost.putDouble(KEY_SPEED, 0.0D);
		boost.putDouble(LOB_SCAN_Y, next);
		if (next <= top) {
			// 落点那一列全空：弹体已经跟着游标砸到落点顶面，就地结算。
			settleLandingImpact(level, entity);
			endBoost(entity, "landed");
		}
	}

	/**
	 * ④' <b>玩家弹体的真·自由落体</b>（★ 本单：玩家原话「玩家达到最高处后做自由落体运动」）。
	 *
	 * <p>与 {@link #descendPhase} 的差别只有一处，但观感完全不同：
	 * 物品 / 生物的俯冲是发射那一刻<b>反解</b>出来的匀加速（{@code a = 2d/(t(t+1))}，
	 * 严格 t 刻落地）；玩家这里用<b>世界自己的重力</b>：
	 * <pre>
	 *   v ← (v + 0.08) × 0.98          （每刻，正是 {@code deltaMovement.y} 的原版公式）
	 *   y ← y − v
	 * </pre>
	 * 也就是「从弧顶松手」：初速 0，掉得越久越快，终速约 3.92 格 / 刻 ——
	 * 和玩家自己从同样高度跳下来是<b>同一条曲线、同样的落地时间</b>。
	 *
	 * <p>落点那一列照旧每刻用 {@link #isScanBlock} 检索（自由落体一 tick 最多四格，
	 * 必须逐格扫，否则会直接穿过薄方块）：撞到砸不动的方块就停在它顶面，
	 * 全空则砸在 {@link #LOB_LANDING_TOP} —— 两种都是落地即
	 * {@link #settleLandingImpact} + {@link #endBoost}。
	 *
	 * <p>粒子柱由 {@link #emitScanTrail} 沿「本刻掉过的那一段」铺，所以看到的是一道
	 * 跟着人一起往下"长"的雾柱，而不是一颗静止的柱子。
	 */
	private static void freeFallPhase(ServerLevel level, Entity entity, CompoundTag boost) {
		double planeX = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double planeZ = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double top = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		double from = entity.getY();
		// 原版重力 + 阻力：初速 0 起步，越掉越快（终速 ≈ 3.92 格/刻）。
		double speed = (boost.getDoubleOr(LOB_FREEFALL_SPEED, 0.0D) + FREEFALL_GRAVITY) * FREEFALL_DRAG;
		double next = Math.max(top, from - speed);
		// 这段位移由本状态机接管，拖尾自己铺 —— 清掉 KEY_SPEED 免得 Post 再沿弹道撒一遍。
		boost.putDouble(KEY_SPEED, 0.0D);
		int fromY = Mth.floor(from);
		int toY = Mth.floor(next);
		for (int by = fromY; by >= toY; by--) {
			BlockPos pos = BlockPos.containing(planeX, by, planeZ);
			if (!isScanBlock(level, pos)) {
				continue;
			}
			// 砸不动 ⇒ 落在这格顶面（与 descendPhase 同一套收尾）。
			double stopY = by + 1.0D;
			emitScanTrail(level, planeX, planeZ, from, stopY, entity);
			if (!moveLobEntity(level, entity, boost, planeX, stopY, planeZ)) {
				return;
			}
			boost.putDouble(LOB_LANDING_TOP, stopY);
			settleLandingImpact(level, entity);
			endBoost(entity, "landed");
			return;
		}
		emitScanTrail(level, planeX, planeZ, from, next, entity);
		if (!moveLobEntity(level, entity, boost, planeX, next, planeZ)) {
			return;
		}
		boost.putDouble(KEY_SPEED, 0.0D);
		boost.putDouble(LOB_SCAN_Y, next);
		boost.putDouble(LOB_FREEFALL_SPEED, speed);
		if (entity instanceof ServerPlayer player) {
			// 玩家的位置是客户端权威的：位置包（teleportTo）之外再补一个「正在以 v 下坠」的
			// 运动包，客户端预测才不会把每一刻的瞬移当成拉回，观感是一条连续的下坠。
			player.setDeltaMovement(0.0D, -speed, 0.0D);
		}
		if (next <= top) {
			// 落点那一列全空：已经掉到落点顶面，就地结算。
			settleLandingImpact(level, entity);
			endBoost(entity, "landed");
		}
	}

	/**
	 * <b>逻辑二（锁定生物）· 抛物线飞行</b>（{@link #PHASE_BALLISTIC}）。
	 *
	 * <p>发射那一刻 {@link #planBallistic} 已经把「起点 / 拱高 / 总刻数」算好，这里每刻：
	 * <ol>
	 *   <li>刷新落点 —— 锁定的生物还活着就跟着它走（死了 / 卸载了就停在最后那次的位置上），
	 *       于是「锁定 ⇒ 一定砸在它身上」；</li>
	 *   <li>按 {@code u = 已飞刻数 / 总刻数} 插值：XZ 走直线、Y 走直线 + {@code arch · 4u(1-u)}
	 *       的拱 ⇒ 一条标准抛物线；</li>
	 *   <li>路上撞到生物 / 方块 ⇒ <b>当场生效并收尾</b>（{@link #hitEntityAlong} /
	 *       {@link #hitBlockAlong}）；</li>
	 *   <li>{@code u = 1} ⇒ 到落点，结算弹射物自己的效果（TNT 瞬爆 / 药水破瓶 / 珍珠传送）。</li>
	 * </ol>
	 *
	 * <p>总刻数由距离自适应，但硬上限 {@link #BALLISTIC_MAX_TICKS} = <b>1.5 秒</b>
	 * ——玩家原话「最多不得超过 1.5 秒」。
	 */
	private static void ballisticPhase(ServerLevel level, Entity entity, CompoundTag boost) {
		int total = Math.max(1, boost.getIntOr(LOB_BALLISTIC_TICKS, 0));
		int step = boost.getIntOr(LOB_BALLISTIC_TICK, 0) + 1;
		refreshBallisticTarget(level, boost);
		double ox = boost.getDoubleOr(LOB_ORIGIN_X, 0.0D);
		double oy = boost.getDoubleOr(LOB_ORIGIN_Y, 0.0D);
		double oz = boost.getDoubleOr(LOB_ORIGIN_Z, 0.0D);
		double tx = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double ty = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		double tz = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double arch = boost.getDoubleOr(LOB_ARCH, 0.0D);
		double u = Math.min(1.0D, (double) step / total);
		double x = Mth.lerp(u, ox, tx);
		double z = Mth.lerp(u, oz, tz);
		double y = Mth.lerp(u, oy, ty) + arch * 4.0D * u * (1.0D - u);
		if (u >= 1.0D) {
			// 到落点：摆到落点顶面，结算弹射物自己的效果（与其它阶段的「落地」同一套）。
			Vec3 beforeEnd = entity.position();
			if (!moveLobEntity(level, entity, boost, tx, ty, tz)) {
				return;
			}
			// ★ 本单：拖尾沿「本刻真实走过的那一段」铺（见 emitSegmentTrail 注释）。
			emitSegmentTrail(level, entity, beforeEnd, entity.position(), boost);
			settleLandingImpact(level, entity);
			endBoost(entity, "landed");
			return;
		}
		// 撞方块 = 首次接触：当场生效（TNT 立刻爆炸）并收尾。
		if (hitBlockAlong(level, entity, boost, entity.position(), new Vec3(x, y, z))) {
			return;
		}
		// ★ 本单：先记下位移前的位置，位移后沿「本刻真实线段」铺拖尾 ——
		//   这样粒子永远贴着弹体的实际轨迹走（以前通用拖尾用上一刻存的方向，抛物线转弯
		//   时粒子就越来越偏离弹体，玩家看到的就是「粒子和弹射物各走各的」）。
		Vec3 before = entity.position();
		if (!moveLobEntity(level, entity, boost, x, y, z)) {
			// 撞到生物：{@link #hitEntityAlong} 已经就地生效并收尾。
			return;
		}
		emitSegmentTrail(level, entity, before, entity.position(), boost);
		boost.putInt(LOB_BALLISTIC_TICK, step);
	}

	/**
	 * ★ 本单：<b>沿「弹体本刻真实走过的那一段」铺拖尾</b>（[from, to]）。
	 *
	 * <p>为什么要单独一个方法：脚本抛物线每刻 {@code setPos} 把弹体摆到新的抛物线点，
	 * 而通用拖尾（{@code onEntityTick} 里那条）用的是<b>上一刻存下来的方向 / 速度</b>，
	 * {@code ballisticPhase} 又从不刷新那个方向 —— 于是弧线一转弯，粒子就顺着老方向直走、
	 * 越偏越远，玩家看到的就是「抛物线粒子和弹射物各走各的」。
	 * 这里改为「无脑按本刻实际位移画」，粒子就永远贴着弹体走，与轨迹完全重合。
	 *
	 * <p>调用时弹体<b>已经</b>在 {@code to} 位置：{@link #emitTrail} / {@link #emitCloudTrail}
	 * 都是「从实体当前位置往回退 back 格」画点，所以把 {@code direction} 传成本段方向、
	 * {@code travelled} 传成本段长度，取到的点正好落在 {@code [from, to]} 上。
	 */
	private static void emitSegmentTrail(ServerLevel level, Entity entity, Vec3 from, Vec3 to, CompoundTag boost) {
		if (!boost.getBooleanOr(KEY_TRAIL, false)) {
			return;
		}
		Vec3 seg = to.subtract(from);
		double travelled = seg.length();
		if (travelled <= 1.0E-6D) {
			return;
		}
		Vec3 dir = seg.scale(1.0D / travelled);
		if (boost.getBooleanOr(KEY_CLOUD_TRAIL, false)) {
			emitCloudTrail(level, entity, dir, travelled, SCAN_TRAIL_MAX_PARTICLES);
		} else {
			emitTrail(level, entity, dir, travelled);
		}
	}

	/**
	 * ★ 本轮：定点打击·真物理抛射的「每刻起点」记录（{@link EntityTickEvent.Pre} 调用，
	 * 跑在原版物理移动之前）。
	 *
	 * <p>记下弹射物这一刻移动前的坐标，{@link #realBallisticPost} 拿它和移动后的坐标做线段扫掠，
	 * 判定这一刻有没有撞到生物 / 方块。同时把本刻的初速度写回
	 * {@link #KEY_SPEED} / {@link #KEY_DX}… 供拖尾沿用原机制。
	 */
	private static void realBallisticPre(Entity entity, CompoundTag boost) {
		ServerLevel level = (ServerLevel) entity.level();
		// 锁定生物 ⇒ 每刻把落点刷新到它「此刻」站的格子（死了 / 卸载了就停在最后一次的位置）。
		refreshBallisticTarget(level, boost);
		// ★ 本单：三种弹药（物品 / 生物 / 玩家）统一 —— 每刻沿<b>同一条</b>抛物线走一步。
		//   · 起点 / 顶点 / 上升刻数 / 总刻数都是发射那一刻定下的（LOB_ORIGIN_* /
		//     LOB_REAL_APEX / LOB_REAL_SPLIT / LOB_REAL_TOTAL），这里只按「已飞刻数 + 1」
		//     取弧线上该到的那一点，所以顶点永远在 split 刻（水平刚好一半）、落点永远精确；
		//   · 物品 / 箭 / TNT：原版重力与阻力被这一步一并补掉；
		//   · 生物弹药：它自己的 aiStep 每刻重写 deltaMovement，必须在这里压回去；
		//   · 玩家    ：位置客户端权威，服务端速度只能靠 motion 包推给本人（击退同一条路径）。
		//   重申 ≠ 瞬移：位置仍由物理 move() 一格一格走出来。
		int total = Math.max(2, boost.getIntOr(LOB_REAL_TOTAL, 0));
		int split = boost.getIntOr(LOB_REAL_SPLIT, 0);
		int elapsed = boost.getIntOr(LOB_REAL_TICKS, 0);
		// 已经飞满预算：不再往前顶，直接由 {@link #realBallisticPost} 这一轮收尾。
		if (elapsed >= total) {
			return;
		}
		// ★ 首刻把弧线锚点钉在弹体<b>真实的生成位置</b>上。
		//   弹体是 {@code addFreshEntity} 出来的，位置常常和炮口中心差半格到一格；
		//   不重钉的话，第一刻的速度里会带上一整段「把差距补回来」的位移，
		//   看上去就是「弹射物先往上跳一下」。重钉只改数学起点，不动实体。
		if (elapsed == 0) {
			boost.putDouble(LOB_ORIGIN_X, entity.getX());
			boost.putDouble(LOB_ORIGIN_Y, entity.getY());
			boost.putDouble(LOB_ORIGIN_Z, entity.getZ());
		}
		double tx = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double ty = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		double tz = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double apex = boost.getDoubleOr(LOB_REAL_APEX, 0.0D);
		Vec3 origin = new Vec3(boost.getDoubleOr(LOB_ORIGIN_X, 0.0D), boost.getDoubleOr(LOB_ORIGIN_Y, 0.0D),
				boost.getDoubleOr(LOB_ORIGIN_Z, 0.0D));
		Vec3 v = ballisticStepVelocity(entity, origin, tx, ty, tz, apex, split, total, elapsed);
		entity.setNoGravity(false);
		entity.setDeltaMovement(v);
		// ★★ 本单最关键的一行：<b>每刻把 needsSync 立起来</b>。
		//
		//   {@code ServerEntity#sendChanges} 里发包的<b>整个</b>代码块（位置包 + motion 包）
		//   都套在 {@code if (tickCount % updateInterval == 0 || needsSync || 数据脏)}
		//   这一层里。箭 / 光灵箭 / 掉落物的 updateInterval 都是 <b>20 刻</b>，
		//   而 {@code setDeltaMovement} <b>不会</b>把 needsSync 置真（原版只有 {@code Entity#push} 会）。
		//
		//   于是客户端每 20 刻才收到一次位置 —— 中间它一直用「出膛初速度 + 自己的重力」
		//   自行模拟：竖直 0.72 格/刻配客户端 0.05 重力，能自己飞到 5 格高；
		//   而 {@code AbstractArrow#lerpTo} 又是<b>直接 setPos</b>（硬跳、没有插值）。
		//   两者叠加，玩家看到的就是「先向上飞，然后传送到落点」——
		//   不是弧线算错，是客户端压根没收到中途的坐标。这一行让 tracker 每刻发一次包，
		//   客户端每刻都对得上服务端的真实位置与速度，弹体才会「一格一格被抛过去」。
		entity.needsSync = true;
		// ★ 本单：<b>箭矢的朝向 = 当前速度方向</b>（每刻重算）。
		//
		//   以前箭的朝向只在发射那一刻写一次（{@code LOB_YAW/LOB_PITCH} = 回头看着炮口），
		//   那是更早一轮「弹药不能转向、一直面向发射口」的要求。结果是：箭头整段飞行
		//   都斜指着一个固定方向，上升段还朝上、下落段仍朝上 —— 和真实弧线对不上。
		//
		//   {@code ArrowRenderer} 画的是 {@code lerp(partialTick, xRotO, xRot)}，
		//   而 {@code Entity#baseTick()} 会在实体 tick 开头把 {@code xRotO/yRotO}
		//   刷成当前值；这里在 {@code EntityTickEvent.Pre}（实体 tick 之前）改，
		//   紧接着的 baseTick 就会同步旧值，不会出现「渲染还停在旧角度」的滞后。
		//   朝向每刻都变，所以 {@link #realBallisticPre} 里设 {@code needsSync}
		//   也保证了转动每刻都被 PosRot 包带给客户端。
		//
		//   只对箭（含光灵箭）做：玩家弹体的朝向是客户端权威的（服务端改不动本人视角），
		//   生物弹药是「人肉炮弹」，保留原来的「面向发射口」。
		if (entity instanceof AbstractArrow) {
			double flat = Math.hypot(v.x, v.z);
			if (flat > 1.0E-5D || Math.abs(v.y) > 1.0E-5D) {
				// 注意：箭的朝向<b>不是</b>「实体通用约定」（{@code Entity#lookAt} 那套
				// yaw = atan2(z, x) − 90）。箭的模型朝 +X，{@code ArrowRenderer}
				// 渲染时还会再绕 Y 转 {@code yaw − 90°}，所以必须用原版
				// {@code AbstractArrow#tick} 里那两条公式：
				//   yaw   = atan2(dx, dz)
				//   pitch = atan2(dy, 水平速度)      ← 正值 = 抬头，−90 = 箭头扎向地面
				// 用通用公式会让箭头整体偏 90°，变成「横着飞」。
				entity.setYRot((float) (Mth.atan2(v.x, v.z) * 180.0D / Math.PI));
				entity.setXRot((float) (Mth.atan2(v.y, flat) * 180.0D / Math.PI));
			}
		}
		if (entity instanceof ServerPlayer player) {
			// 玩家：把这一速度推给本人客户端，由客户端物理把它带出去。
			syncPlayerProjectile(player);
		}
		boost.putDouble(LOB_PREV_X, entity.getX());
		boost.putDouble(LOB_PREV_Y, entity.getY());
		boost.putDouble(LOB_PREV_Z, entity.getZ());
		boost.putDouble(LOB_REAL_VX, v.x);
		boost.putDouble(LOB_REAL_VY, v.y);
		boost.putDouble(LOB_REAL_VZ, v.z);
		double speed = v.length();
		if (speed > 1.0E-6D) {
			Vec3 dir = v.scale(1.0D / speed);
			boost.putDouble(KEY_DX, dir.x);
			boost.putDouble(KEY_DY, dir.y);
			boost.putDouble(KEY_DZ, dir.z);
			boost.putDouble(KEY_SPEED, speed);
		}
	}

	/**
	 * ★ 本轮：定点打击·真物理抛射的每刻收尾（{@link EntityTickEvent.Post} 调用，
	 * 跑在原版物理移动之后）。
	 *
	 * <p>弹射物的位移完全由原版重力接管（{@code setNoGravity(false)} +
	 * 初速度），这里只负责三件事：
	 * <ol>
	 *   <li>沿这一刻真实走过的线段铺 dust 拖尾（与脚本弹道同一套粒子）；</li>
	 *   <li>首次接触即生效 —— 箭靠原版 {@code onHit} 自己结算、插进方块（{@code inGround}）
	 *       即落地；TNT / 掉落物没有「命中即生效」的原版路径，这里用线段扫掠补上
	 *       （撞到生物 / 方块当场触发效果并收尾）；</li>
	 *   <li>飞满 {@code T} 刻 / 已抵达落点那列 ⇒ 结算弹射物自己的效果（TNT 瞬爆 /
	 *       药水破瓶 / 珍珠传送）。</li>
	 * </ol>
	 */
	private static void realBallisticPost(ServerLevel level, Entity entity, CompoundTag boost) {
		Vec3 to = entity.position();
		// 上一刻的位置由 {@link #realBallisticPre} 写入。没写 / 明显不合理（读到默认的
		// (0,0,0)、或者一 tick 位移超过 8 格）时<b>跳过这一截拖尾</b>：
		// 否则会从世界原点笔直拉一条假粒子束到弹体身上 —— 那正是玩家截图里
		// 「错误地出现了一条向上的直线粒子」。
		Vec3 from = to;
		if (boost.contains(LOB_PREV_X)) {
			Vec3 prev = new Vec3(boost.getDoubleOr(LOB_PREV_X, 0.0D), boost.getDoubleOr(LOB_PREV_Y, 0.0D),
					boost.getDoubleOr(LOB_PREV_Z, 0.0D));
			if (prev.distanceToSqr(to) <= 64.0D) {
				from = prev;
			}
		}
		// 本刻真实走过的那段铺拖尾 —— 与脚本抛物线走同一个 emitSegmentTrail（尊重云柱/粉尘类型，
		// 且「从实体当前位置往回退 back 格」取点，落点正好是 [from, to]，永远贴着弹体）。
		emitSegmentTrail(level, entity, from, to, boost);
		// 立刻把「本刻位置」记成下一刻的起点：即使 Pre 这一轮没跑到，下一截拖尾也不会断。
		boost.putDouble(LOB_PREV_X, to.x);
		boost.putDouble(LOB_PREV_Y, to.y);
		boost.putDouble(LOB_PREV_Z, to.z);
		int elapsed = boost.getIntOr(LOB_REAL_TICKS, 0) + 1;
		boost.putInt(LOB_REAL_TICKS, elapsed);
		// ★ 本次排查用：每 3 刻打一行真实坐标 + 速度。玩家再反馈「还是竖直往上飞」时，
		//   这几行直接给出「横向到底有没有在动」—— 一眼能分清是弧线画错了，
		//   还是弹体压根没被水平速度带走（被原版物理挡住 / 被别的模组改速度）。
		if (elapsed % 3 == 0) {
			Vec3 dv = entity.getDeltaMovement();
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] ballistic tick={}/{} (split={}) pos=({}, {}, {}) v=({}, {}, {})",
					elapsed, boost.getIntOr(LOB_REAL_TOTAL, 0), boost.getIntOr(LOB_REAL_SPLIT, 0),
					fmt(to.x), fmt(to.y), fmt(to.z), fmt(dv.x), fmt(dv.y), fmt(dv.z));
		}
		if (entity.isRemoved()) {
			endBoost(entity, "removed");
			return;
		}
		// ★ 兜底：万一 {@link #realBallisticPre} 这一轮没跑到（事件被取消、别的模组改了
		//   tick 顺序、实体是在 {@code addFreshEntity} 之后第一刻就被 tick 的），
		//   弹体就只会按「出膛那一刻」的速度飞 —— 表现正是玩家说的
		//   「往上飞一段然后停住 / 在半路掉下去」。这里再把下一刻的速度校准一次，
		//   保证整段都落在同一条抛物线上（Pre 已经写过时，两次算的是同一个值，无副作用）。
		int totalTicks = Math.max(2, boost.getIntOr(LOB_REAL_TOTAL, 0));
		int splitTicks = boost.getIntOr(LOB_REAL_SPLIT, 0);
		if (elapsed < totalTicks) {
			Vec3 origin = new Vec3(boost.getDoubleOr(LOB_ORIGIN_X, 0.0D), boost.getDoubleOr(LOB_ORIGIN_Y, 0.0D),
					boost.getDoubleOr(LOB_ORIGIN_Z, 0.0D));
			Vec3 want = ballisticStepVelocity(entity, origin, boost.getDoubleOr(LOB_LANDING_X, 0.0D),
					boost.getDoubleOr(LOB_LANDING_TOP, 0.0D), boost.getDoubleOr(LOB_LANDING_Z, 0.0D),
					boost.getDoubleOr(LOB_REAL_APEX, 0.0D), splitTicks, totalTicks, elapsed);
			entity.setNoGravity(false);
			entity.setDeltaMovement(want);
		}
		// 箭：靠原版 onHitBlock / onHitEntity 自己结算；落地（onGround）或「原地不动了」
		// （箭插进方块后原版每秒把速度清零、位置不再变）即收尾。
		if (entity instanceof AbstractArrow arrow) {
			boolean stuckArrow = elapsed >= 2 && to.distanceToSqr(from) < 1.0E-6D;
			if (arrow.onGround() || stuckArrow) {
				settleLandingImpact(level, entity);
				endBoost(entity, "landed");
				return;
			}
		} else if (entity instanceof ServerPlayer player) {
			// ★ 本单：玩家弹药也走真物理抛物线 —— 位置由客户端物理推进，服务端每刻推速度。
			//   飞行期间不攒摔落距离（否则落地再吃一次摔落伤害），落地即收尾。
			player.fallDistance = 0.0F;
			if (player.isDeadOrDying() || !player.isAlive()) {
				endBoost(entity, "player-gone");
				return;
			}
			// 「卡住」= 连着几刻几乎没挪动（撞墙 / 被方块夹住）：客户端物理推不动了，
			// 再重申速度只会贴着墙抖，直接收尾交回正常玩家控制。
			// 阈值取 0.01 格：弧顶那一两刻竖直速度正好是 0，别把它误判成「卡住」。
			boolean stuck = elapsed >= 4 && to.distanceToSqr(from) < 1.0E-4D;
			if (stuck || (elapsed >= 2 && (player.onGround() || player.isInWall()))) {
				settleLandingImpact(level, entity);
				endBoost(entity, "landed");
				return;
			}
		} else if (entity instanceof LivingEntity living) {
			// ★ 本单：生物弹药（AI 已被临时关掉，见 muteBallisticAi）—— 靠原版物理被抛出去，
			//   落地 / 卡墙 / 卡住即收尾，收尾时把 AI 还回去。
			boolean stuck = elapsed >= 4 && to.distanceToSqr(from) < 1.0E-4D;
			if (stuck || (elapsed >= 2 && (living.onGround() || living.isInWall()))) {
				settleLandingImpact(level, entity);
				endBoost(entity, "landed");
				return;
			}
		} else if (entity instanceof PrimedTnt || entity instanceof ItemEntity) {
			// TNT / 掉落物没有「命中即生效」的原版路径，必须自己扫线段。
			if (hitEntityAlong(level, entity, from, to)) {
				return;
			}
			if (hitBlockAlong(level, entity, boost, from, to)) {
				return;
			}
		}
		// 结算弹射物自己的效果（TNT 瞬爆 / 药水破瓶 / 珍珠传送）：
		//   · 定点打击 ⇒ 飞满 T 刻或抵达落点那列即结算；
		//   · 锁定生物（追踪抛射）⇒ 打到生物 / 撞上地形 / 弧线飞完 / 安全超时，四条都结算。
		boolean homing = !boost.getStringOr(LOB_LOCK_UUID, "").isEmpty();
		if (homing) {
			// ★ 本单：<b>锁定生物也要「即时触发」</b>。
			//
			//   以前这条分支只有 {@code elapsed >= 300} 一个出口 —— 弹体打到地形 / 生物身上停住
			//   之后什么都不做，TNT 就那样杵在那儿等自己的 80 刻引信（4 秒）才炸，
			//   玩家看到的就是「锁定打过去，弹射物的效果没触发」。
			//   （运行日志里那一发：TNT 第 33 刻停在 (-21.51, 78.00)，一直站到 80 刻才 removed。）
			//
			//   现在与定点打击对齐，任一条件成立就当场结算：
			//     ① 弧线飞完（elapsed ≥ T）—— 落点就是锁定生物脚下那一格；
			//     ② 已经贴到锁定的生物身上（碰撞箱相交）；
			//     ③ 停住了（连着几刻位移 ≈ 0：被地形 / 生物挡住，原版物理已经把它停下来）。
			boolean arcDone = elapsed >= totalTicks;
			boolean stopped = elapsed >= 4 && to.distanceToSqr(from) < 1.0E-4D;
			boolean touching = isTouchingLockedTarget(level, entity, boost);
			if (arcDone || stopped || touching || elapsed >= 300) {
				settleLandingImpact(level, entity);
				endBoost(entity, arcDone || stopped || touching ? "landed" : "timeout");
			}
		} else {
			double tx = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
			double tz = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
			double ty = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
			double total = boost.getIntOr(LOB_REAL_TOTAL, 0);
			double split = Math.max(1, boost.getIntOr(LOB_REAL_SPLIT, 0));
			double horiz = Math.hypot(entity.getX() - tx, entity.getZ() - tz);
			// 到点判定：<b>飞满预算刻数就是精确落在落点顶面</b> —— 每刻都沿着同一条
			// 抛物线走（见 ballisticStepVelocity），末刻 y == ty、XZ == 落点中心
			// （见 ballisticPointAt）。副判定要求「过了顶点（elapsed ≥ split）」才算，
			// 否则近距离 / 落点比炮口高时，刚出膛那一两刻就会被判成「已到点」。
			boolean arrived = elapsed >= total
					|| (elapsed >= split && horiz < 1.0D && entity.getY() <= ty + 1.0D);
			if (arrived || elapsed >= total + 6.0D) {
				settleLandingImpact(level, entity);
				endBoost(entity, "landed");
			}
		}
	}

	/**
	 * <b>锁定生物时「该瞄哪儿」</b>（玩家报「锁定幻翼等飞行生物时旋风发射器打不到」）。
	 *
	 * <p>以前所有锁定都瞄「它脚下那一格实心方块的顶面」（{@link #resolveLandingBottom}）。
	 * 这对走路的羊 / 僵尸没问题 —— 弹体砸到它脚边就算命中。但<b>幻翼 / 恶魂 / 蝙蝠 / 蜜蜂</b>
	 * 这类悬空的生物，脚下几十格才有地面：那一发会被瞄到地面的高度，弹体从它身子底下
	 * 二十多格的地方飞过去，等于「打不到」。
	 *
	 * <p>现在的规则（两种情况都保留原来的手感）：
	 * <ul>
	 *   <li><b>站在方块上</b>（脚下 1 格内能踩到碰撞箱）⇒ 仍然瞄<b>脚下那块方块的顶面</b>，
	 *       和以前一模一样；</li>
	 *   <li><b>悬空</b>（幻翼 / 飞行中的恶魂 / 水里游的…）⇒ 瞄<b>它身体中心</b>
	 *       （碰撞箱中点），弹体顺着抛物线直接砸在它身上。</li>
	 * </ul>
	 *
	 * <p>XZ 用它的<b>精确</b>坐标（不再是所在格中心）：飞行生物每刻都在动，
	 * 落点要跟着它走（见 {@link #refreshBallisticTarget}）。
	 */
	private static Vec3 lockedAimPoint(Level level, LivingEntity target) {
		AABB box = target.getBoundingBox();
		// 脚底再往下 0.05 格落在哪一格 —— 那一格有碰撞箱就说明它是「踩着东西」的。
		BlockPos below = BlockPos.containing(target.getX(), box.minY - 0.05D, target.getZ());
		boolean supported = false;
		if (level.isLoaded(below)) {
			supported = !level.getBlockState(below).getCollisionShape(level, below).isEmpty();
		}
		double y = supported
				? below.getY() + 1.0D                       // 站着：瞄脚下那块的顶面
				: box.minY + box.getYsize() * 0.5D;          // 悬空：瞄身体中心
		return new Vec3(target.getX(), y, target.getZ());
	}

	/**
	 * 刷新抛物线落点：锁定的生物还活着 ⇒ 落点改成它<b>此刻</b>所在的位置。
	 *
	 * <p>生物每刻最多走 0.2 格，30 刻也就几格，所以不会把抛物线扯变形；
	 * 但「打一只跑动的羊却砸在它原来站的地方」就再也不会发生了。
	 *
	 * <p>落点坐标由 {@link #lockedAimPoint} 给：<b>悬空的生物瞄身体中心</b>，
	 * 不再瞄它脚下几十格的地面。另外飞行生物可能一边飞一边往上爬，
	 * 顶点一旦被它超过，后半段就「没得降」、弹体会在它下方悬停 ——
	 * 所以顶点也跟着抬（只抬不降，避免把已经飞出去的那段弧线压塌）。
	 */
	private static void refreshBallisticTarget(ServerLevel level, CompoundTag boost) {
		String raw = boost.getStringOr(LOB_LOCK_UUID, "");
		if (raw.isEmpty()) {
			return;
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(raw);
		} catch (IllegalArgumentException invalid) {
			boost.remove(LOB_LOCK_UUID);
			return;
		}
		if (!(level.getEntity(uuid) instanceof LivingEntity living) || !living.isAlive()) {
			// 死了 / 卸载了：停在最后那次的落点上，抛物线照旧飞完。
			return;
		}
		// ★ 本单：悬空的生物（幻翼 / 飞行中的恶魂 / 蜜蜂…）瞄<b>身体中心</b>，
		//   站着不动的仍然瞄脚下那块方块的顶面 —— 规则见 {@link #lockedAimPoint}。
		Vec3 aim = lockedAimPoint(level, living);
		// ★ 修复「锁定发射时弹体一抖一抖（卡顿）」：<b>只有目标真的挪了才刷新落点</b>。
		//   瞄准点每刻都有微小抖动 —— 生物原地摆动 ±0.05 格；一旦它跳一下 / 迈下台阶，
		//   「脚下顶面 ↔ 身体中心」两种取法之间会整段翻转 0.5~0.9 格。
		//   落点是抛物线插值的<b>终点</b>（{@code lerp(u, origin, landing)}），
		//   终点每刻抖一下 ⇒ 弹体在每个 u 上的位置都跟着抖一下 ⇒ 整条弧线一顿一顿。
		//   0.15 格的阈值：小于它的抖动直接滤掉；追移动目标（每刻 ≥0.2 格）照常实时刷新。
		double oldX = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double oldY = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		double oldZ = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		if (Math.abs(aim.x - oldX) > 0.15D || Math.abs(aim.y - oldY) > 0.15D
				|| Math.abs(aim.z - oldZ) > 0.15D) {
			boost.putDouble(LOB_LANDING_X, aim.x);
			boost.putDouble(LOB_LANDING_Z, aim.z);
			boost.putDouble(LOB_LANDING_TOP, aim.y);
		}
		// 顶点的兜底（只对真·物理抛射有意义：脚本抛物线的拱高是发射那一刻定死的
		// {@code LOB_ARCH}，目标爬高只会让插值终点跟着抬，不需要改顶点）：
		// 目标飞到顶点上方去了（幻翼一边盘旋一边爬升），后半段就没有「落差」可降，
		// 弹体会在它下面悬着转、最后超时落地。这里把顶点抬到「目标再高 2 格」——
		// 只抬不降：抬上去的弧线已经飞过一半，压回来会让弹体往回扎。
		if (boost.getIntOr(LOB_PHASE, 0) == PHASE_BALLISTIC_REAL) {
			double originY = boost.getDoubleOr(LOB_ORIGIN_Y, 0.0D);
			double apex = boost.getDoubleOr(LOB_REAL_APEX, 0.0D);
			double needed = Math.max(aim.y, originY) + BALLISTIC_MIN_LOFT;
			if (needed > apex) {
				boost.putDouble(LOB_REAL_APEX, needed);
			}
		}
	}

	/**
	 * 这一发锁定的生物（还活着且在加载区块内），没有锁定 / 已经死了就返回 {@code null}。
	 *
	 * <p>只在锁定追踪的收尾判定里用（见 {@link #realBallisticPost}）：
	 * 需要知道「弹体是不是已经贴到它身上了」。
	 */
	@Nullable
	private static LivingEntity lockedTarget(ServerLevel level, CompoundTag boost) {
		String raw = boost.getStringOr(LOB_LOCK_UUID, "");
		if (raw.isEmpty()) {
			return null;
		}
		UUID uuid;
		try {
			uuid = UUID.fromString(raw);
		} catch (IllegalArgumentException invalid) {
			return null;
		}
		return level.getEntity(uuid) instanceof LivingEntity living && living.isAlive() ? living : null;
	}

	/**
	 * 弹体是否<b>已经贴到锁定生物身上</b>（碰撞箱相交，各留 0.35 格余量）。
	 *
	 * <p>为什么需要：锁定射击的落点是生物脚下那一格，弹体走的是抛物线；贴到生物身体时
	 * 原版物理不一定会替我们判命中（TNT / 掉落物 / 生物弹药都没有原版命中逻辑），
	 * 于是「打中了却没触发效果」。这里给收尾判定补一条几何判据。
	 */
	private static boolean isTouchingLockedTarget(ServerLevel level, Entity entity, CompoundTag boost) {
		LivingEntity target = lockedTarget(level, boost);
		if (target == null || target == entity) {
			return false;
		}
		return entity.getBoundingBox().inflate(0.35D).intersects(target.getBoundingBox());
	}

	/**
	 * 线段扫掠：这一段路上有没有方块？<b>撞上就当场生效并收尾</b>。
	 *
	 * <p>玩家的要求是「子弹首次碰到方块就立刻生效」（TNT 立刻爆炸）。而状态机是每刻
	 * {@code setPos} 过去的，原版的 {@code move()} 碰撞根本不参与，所以这里自己
	 * {@code level.clip} 一次，把「撞墙」这一件事补上。
	 *
	 * <p>出膛那一刻（{@code KEY_TICKS <= 0}）不判：弹药可能还贴着炮口或发射器自己的
	 * 碰撞箱。终点往回缩 0.01 格：正好停在方块顶面 / 侧面（下落段天天发生）不算「撞上」。
	 *
	 * @return {@code true} = 已经撞上方块并收尾，调用方必须立刻返回
	 */
	private static boolean hitBlockAlong(ServerLevel level, Entity entity, CompoundTag boost, Vec3 from,
			Vec3 to) {
		// ★ 本单：真·物理抛射（PHASE_BALLISTIC_REAL）不递增 KEY_TICKS，它用的是
		//   LOB_REAL_TICKS。两条路径都要「出膛首刻不判」（弹药可能还贴着炮口或发射器自己的
		//   碰撞箱），否则 TNT / 掉落物一离膛就判成撞方块、原地爆炸。
		int warmup = boost.getIntOr(KEY_TICKS, 0);
		if (warmup <= 0) {
			warmup = boost.getIntOr(LOB_REAL_TICKS, 0);
		}
		// ★ 本单：前两刻整段跳过。弹药是贴着炮口生成的，头一刻它多半还嵌在
		//   发射器自己那一格的碰撞箱里 —— {@code clip} 从方块内部出发会立刻报命中，
		//   于是 TNT 在炮口原地爆炸、其它弹体一离膛就被判「命中」后卸载。
		if (warmup < 2) {
			return false;
		}
		Vec3 delta = to.subtract(from);
		double length = delta.length();
		if (length < 1.0E-6D) {
			return false;
		}
		Vec3 dir = delta.scale(1.0D / length);
		Vec3 end = to.subtract(dir.scale(0.01D));
		BlockHitResult hit = level.clip(new ClipContext(from, end,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
		if (hit.getType() != HitResult.Type.BLOCK) {
			return false;
		}
		// 命中点离起点太近（≤ 0.6 格）= 还在炮口里，不算「撞上方块」。
		if (hit.getLocation().distanceToSqr(from) < 0.36D) {
			return false;
		}
		placeAtPoint(entity, hit.getLocation().subtract(dir.scale(0.02D)));
		triggerProjectileContact(entity, dir);
		endBoost(entity, "hit-block");
		FullFunnyMod.LOGGER.debug(
				"[whirlwind_launcher] lob hit block: entity={} type={} pos=({}, {}, {})",
				entity.getId(), entity.getType().toShortString(), fmt(hit.getLocation().x),
				fmt(hit.getLocation().y), fmt(hit.getLocation().z));
		return true;
	}

	/** 把实体放到某个点（玩家必须走 teleportTo：位置是客户端权威的）。 */
	private static void placeAtPoint(Entity entity, Vec3 point) {
		if (entity instanceof ServerPlayer player && player.level() instanceof ServerLevel level) {
			// 26.1.2：改用原版 8 参重载（相对位移空集 + resetCamera = true，
			// 与 1.21.1 那个便利重载里的 setCamera(this) 等价）。
			player.teleportTo(level, point.x, point.y, point.z, Set.of(),
					player.getYRot(), player.getXRot(), true);
			player.fallDistance = 0.0F;
			return;
		}
		entity.setPos(point.x, point.y, point.z);
		entity.setDeltaMovement(Vec3.ZERO);
	}

	/**
	 * <b>弹体「首次接触」的那一下</b>：按类型把「命中该发生的事」就地安排上。
	 *
	 * <ul>
	 *   <li><b>TNT</b>：引信清零 ⇒ 原版 {@code PrimedTnt#tick} 本刻就 {@code explode()}；</li>
	 *   <li><b>箭</b>：速度清零（交给原版落地 / 插住的那套逻辑）；</li>
	 *   <li><b>其它弹射物</b>（药水 / 末影珍珠 / 雪球 / 风弹…）：给一点朝接触点的速度，
	 *       本刻原版 {@code tick} 立刻 {@code move} 过去、走它自己的 {@code onHit} ——
	 *       该破的破、该传送的传送、该炸的炸，一套原版结算不重写。</li>
	 * </ul>
	 */
	private static void triggerProjectileContact(Entity entity, Vec3 dir) {
		if (entity instanceof PrimedTnt tnt) {
			tnt.setFuse(0);
			return;
		}
		if (entity instanceof AbstractArrow arrow) {
			arrow.setDeltaMovement(Vec3.ZERO);
			return;
		}
		if (entity instanceof Projectile projectile) {
			projectile.setDeltaMovement(dir.scale(0.5D));
		}
	}

	/**
	 * ⑤ 自由落体（<b>仅旧存档兼容</b>：新弹体的下降已并入 {@link #descendPhase} 的
	 * 连续俯冲，不会再进入本阶段；读档读到停在 {@link #PHASE_FALL} 的旧弹体时照旧走这里）。
	 *
	 * <p>匀加速下落，落到落点顶面那一刻结算弹射物效果（即时生效）。
	 *
	 * <p>速度 = 上一刻速度 + 加速度（旧数据里反解出来的，见旧版 {@code startFall}），
	 * 于是整段下落是平滑的加速曲线；XZ 恒为落点格中心
	 * （{@link #LOB_LANDING_X} / {@link #LOB_LANDING_Z}），下落始终对着落点那一列。
	 */
	private static void fallPhase(ServerLevel level, Entity entity, CompoundTag boost) {
		double planeX = boost.getDoubleOr(LOB_LANDING_X, 0.0D);
		double planeZ = boost.getDoubleOr(LOB_LANDING_Z, 0.0D);
		double top = boost.getDoubleOr(LOB_LANDING_TOP, 0.0D);
		int left = boost.getIntOr(LOB_FALL_LEFT, 0);
		double speed = boost.getDoubleOr(LOB_FALL_SPEED, 0.0D) + boost.getDoubleOr(LOB_FALL_ACCEL, 0.0D);
		double nextY = entity.getY() - speed;
		// 兜底：加速度为 0（旧存档 / 反解异常）时按「剩余距离 / 剩余刻数」匀速插值，照样能落地。
		if (speed <= 1.0E-4D) {
			speed = Math.max(0.05D, (entity.getY() - top) / Math.max(1, left));
			nextY = entity.getY() - speed;
		}
		if (nextY <= top || left <= 1) {
			// 最后一段也要扫实体：打锁定生物时，它就在落点那一列上 ——
			// 箭落进它身体的那一格就应该当场命中，而不是穿过去插在地上。
			if (!moveLobEntity(level, entity, boost, planeX, top, planeZ)) {
				return;
			}
			// ★ 落地这一刻就把弹射物自己的效果结算掉（玩家原话「弹射物要即时生效」「TNT 落地瞬爆」）：
			//   必须在 endBoost 之前 —— 药水 / 末影珍珠要走原版命中路径，而那条路径要靠
			//   LAUNCHED_TAG 才能认出「这是本发射器射出去的」（见 onProjectileImpact）。
			settleLandingImpact(level, entity);
			// 「landed」= 真的落地：endBoost 会在这个 reason 下把重力还回去。
			endBoost(entity, "landed");
			return;
		}
		if (!moveLobEntity(level, entity, boost, planeX, nextY, planeZ)) {
			return;
		}
		boost.putDouble(LOB_FALL_SPEED, speed);
		boost.putInt(LOB_FALL_LEFT, left - 1);
	}

	/** 非朝上玩家弹体的直线档：朝目标点直飞，到了就交回物理。 */
	private static void steerDirectShot(ServerLevel level, Entity entity, CompoundTag boost, int ticks) {
		Vec3 target = new Vec3(boost.getDoubleOr(LOB_DIRECT + "X", 0.0D),
				boost.getDoubleOr(LOB_DIRECT + "Y", 0.0D), boost.getDoubleOr(LOB_DIRECT + "Z", 0.0D));
		Vec3 origin = entity.position();
		Vec3 to = target.subtract(origin);
		double dist = to.length();
		if (dist <= 1.0E-6D) {
			endBoost(entity, "reached-target");
			return;
		}
		double step = Math.min(dist, SCAN_SPEED);
		Vec3 dir = to.scale(1.0D / dist);
		Vec3 next = origin.add(dir.scale(step));
		writeSteer(boost, dir, step, ticks);
		if (!moveLobEntity(level, entity, boost, next.x, next.y, next.z)) {
			return;
		}
		if (step >= dist) {
			endBoost(entity, "reached-target");
		}
	}

	/**
	 * 把弹体放到指定坐标（并且把速度清零 —— 位移全部由本状态机接管）。
	 *
	 * <p>玩家弹体必须走 {@code teleportTo}：服务端 {@code setPos} 对本人无效
	 * （{@code ServerGamePacketListenerImpl#handleMovePlayer} 以客户端上报为准），
	 * 只有位置包才能把他拽过去。顺带把朝向锁成发射时算好的「面向发射口」。
	 */
	private static void placeLobEntity(Entity entity, CompoundTag boost, double x, double y, double z) {
		float yaw = boost.getFloatOr(LOB_YAW, 0.0F);
		float pitch = boost.getFloatOr(LOB_PITCH, 0.0F);
		// 本刻位移写回 LAUNCH_DATA：{@link #onEntityTick} 靠它喷拖尾（沿用原来的键）。
		Vec3 from = entity.position();
		Vec3 delta = new Vec3(x - from.x, y - from.y, z - from.z);
		double moved = delta.length();
		if (moved > 1.0E-6D) {
			Vec3 dir = delta.scale(1.0D / moved);
			boost.putDouble(KEY_DX, dir.x);
			boost.putDouble(KEY_DY, dir.y);
			boost.putDouble(KEY_DZ, dir.z);
			boost.putDouble(KEY_SPEED, moved);
		}
		if (entity instanceof ServerPlayer player) {
			// 26.1.2：改用原版 8 参重载（相对位移空集 + resetCamera = true）。
			player.teleportTo((ServerLevel) entity.level(), x, y, z, Set.of(), yaw, pitch, true);
			player.fallDistance = 0.0F;
			return;
		}
		entity.setPos(x, y, z);
		entity.setDeltaMovement(Vec3.ZERO);
		// ★ 本单：<b>每刻把 needsSync 立起来</b>，让实体追踪包本刻就发一次坐标。
		//
		//   {@code ServerEntity#sendChanges} 发包的整块都套在
		//   {@code tickCount % updateInterval == 0 || needsSync || 数据脏} 这一层里，
		//   而箭 / 掉落物的 updateInterval 是 <b>20 刻</b> —— 只 setPos 不发包的话，
		//   客户端每 20 刻才看到它挪一次，整条抛物线就是「一格一格瞬移」。
		//   （{@code ServerEntity} 在发包末尾会把它清掉，所以要每刻重设。）
		entity.needsSync = true;
		// 箭 / 生物也锁朝向：观感上「弹体一直朝着发射口」，与玩家弹药一致。
		entity.setYRot(yaw);
		entity.setXRot(pitch);
	}

	/**
	 * 「位移 + 本刻线段上的实体命中检测」—— 状态机所有位移都走这里。
	 *
	 * <p><b>★ 修复「箭矢打不到生物」</b>：竖直检索是每刻直接 {@code setPos} 到远处，
	 * 原版 {@code Projectile#tick} 的碰撞检测只扫「本刻速度 × 1 刻」那一小段，
	 * 而我们把速度清零了 ⇒ 原版永远看不到这段位移，箭就这样从生物身体里穿过去。
	 * 这里在位移之前，自己用 {@link AABB#clip} 对「起点 → 终点」这条线段做一次扫掠，
	 * 命中最近的那只生物就按原版箭的伤害当场结算。
	 *
	 * @return {@code true} = 已经命中并收尾（调用方不要再位移 / 再生成落地环）
	 */
	private static boolean moveLobEntity(ServerLevel level, Entity entity, CompoundTag boost,
			double x, double y, double z) {
		if (hitEntityAlong(level, entity, entity.position(), new Vec3(x, y, z))) {
			return false;
		}
		placeLobEntity(entity, boost, x, y, z);
		return true;
	}

	/**
	 * 线段扫掠：这一段路上有没有生物被弹体撞到？
	 *
	 * <p><b>箭</b>（含药水箭）走原来的完整结算：命中事件 → 原版箭伤害 → 药水 → 击退 → 消失。
	 *
	 * <p><b>其它弹体</b>（★ 本轮新增：玩家原话「现在发射的子弹都有即时生效效果，
	 * 例如 TNT 在首次碰到生物…时立刻爆炸」）：只要有「有碰撞箱的弹体」——
	 * {@link PrimedTnt} 或任意 {@link Projectile}（药水 / 末影珍珠 / 雪球 / 风弹…）——
	 * 在扫掠盒里碰到生物，就把弹体摆到接触点、按类型触发它自己的效果并收尾。
	 * 以前这条只认箭，TNT / 药水会直接从生物身体里穿过去。
	 */
	private static boolean hitEntityAlong(ServerLevel level, Entity entity, Vec3 from, Vec3 to) {
		if (!(entity instanceof AbstractArrow) && !(entity instanceof PrimedTnt)
				&& !(entity instanceof Projectile)) {
			return false;
		}
		Vec3 delta = to.subtract(from);
		double travelled = delta.length();
		if (travelled < 1.0E-6D) {
			return false;
		}
		CompoundTag launch = entity.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		int launcherId = launch.getIntOr(LOB_LAUNCHER_ID, 0);
		Entity owner = entity instanceof Projectile projectile ? projectile.getOwner() : null;
		// 扫掠盒 = 这一段的包围盒 + 一个身位的余量（箭的宽度 + 生物的碰撞箱）。
		AABB sweep = new AABB(from, to).inflate(0.5D);
		LivingEntity closest = null;
		Vec3 point = null;
		double best = Double.MAX_VALUE;
		for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, sweep)) {
			if (!living.isAlive() || living.isSpectator() || !living.canBeHitByProjectile()) {
				continue;
			}
			// 发射器自己、弹药的主人（玩家 / 生物）、以及站在发射器顶面的乘客都不算命中目标。
			if (living.getId() == launcherId || living == owner
					|| living.getVehicle() instanceof WhirlwindLauncherEntity) {
				continue;
			}
			Optional<Vec3> clip = living.getBoundingBox().inflate(0.3D).clip(from, to);
			if (clip.isEmpty()) {
				continue;
			}
			double dist = from.distanceToSqr(clip.get());
			if (dist < best) {
				best = dist;
				closest = living;
				point = clip.get();
			}
		}
		if (closest == null) {
			return false;
		}
		Vec3 dir = delta.scale(1.0D / travelled);
		if (!(entity instanceof AbstractArrow arrow)) {
			// ★ 本轮：非箭弹体（TNT / 药水 / 珍珠 / 雪球 / 风弹…）—— 首次碰到生物就地生效。
			placeAtPoint(entity, point.subtract(dir.scale(0.05D)));
			triggerProjectileContact(entity, dir);
			endBoost(entity, "hit-entity");
			FullFunnyMod.LOGGER.debug(
					"[whirlwind_launcher] lob payload hit entity: entity={} type={} target={}",
					entity.getId(), entity.getType().toShortString(), closest.getType().toShortString());
			return true;
		}
		EntityHitResult hit = new EntityHitResult(closest, point);
		// ① 原版命中事件：附魔的额外伤害 / 击退、末影珍珠传送都在这里结算。
		ProjectileImpactEvent event = new ProjectileImpactEvent(arrow, hit);
		NeoForge.EVENT_BUS.post(event);
		if (event.isCanceled() || arrow.isRemoved()) {
			endBoost(arrow, "hit-entity");
			return true;
		}
		// ② 原版箭的伤害：速度 × 基础伤害（与 AbstractArrow#onHitEntity 同一条公式）。
		//    ★ 速度取「出膛速度」而不是本刻位移：检索 / 下落是 23~67 格/刻的演出速度，
		//    直接乘进去会变成四五十点伤害。出膛速度才是这颗箭「本来该有的」伤害
		//    （普通箭 1.76 × 2 = 4 点，与不发射器时完全一致）。
		double shotSpeed = launch.getDoubleOr(LOB_BASE_SPEED, 0.0D);
		double velocity = shotSpeed > 0.1D ? shotSpeed : Math.min(travelled, 6.0D);
		int damage = Mth.ceil(Mth.clamp(velocity * arrowBaseDamage(arrow), 1.0D, Integer.MAX_VALUE));
		// 26.1.2：{@code Entity#hurt} 变成「已废弃的 final 转发器」，正式入口是
		// {@code hurtServer(ServerLevel, ...)}（level 这里本来就是 ServerLevel，语义完全一致）。
		closest.hurtServer(level, level.damageSources().arrow(arrow, arrow.getOwner()), (float) damage);
		if (arrow instanceof Arrow potionArrow) {
			applyArrowPotionTo(potionArrow, closest);
		}
		// ③ 基础击退：横向 0.4（与原版箭的默认击退量级一致），竖直 0.1。
		Vec3 flat = delta.multiply(1.0D, 0.0D, 1.0D);
		if (flat.lengthSqr() > 1.0E-6D) {
			flat = flat.normalize();
			closest.push(flat.x * 0.4D, 0.1D, flat.z * 0.4D);
		}
		arrow.discard();
		endBoost(arrow, "hit-entity");
		FullFunnyMod.LOGGER.debug(
				"[whirlwind_launcher] lob arrow hit: arrow={} target={} damage={} speed={}",
				arrow.getId(), closest.getType().toShortString(), damage, fmt(travelled));
		return true;
	}

	/**
	 * 检索判据：这一格<b>算不算「挡住了弹体的方块」</b>。
	 *
	 * <p>空气 / 水 / 岩浆不算（挡不住弹体）；草、花这类没有碰撞箱的方块<b>算</b> ——
	 * 玩家本轮的要求是「检索到方块就视为无法击破」，所以只要不是空气 / 流体，
	 * 弹体就停在它前面。
	 */
	private static boolean isScanBlock(ServerLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return !state.isAir() && state.getFluidState().isEmpty();
	}

	/**
	 * <b>落地那一刻让「弹射物自己的效果」当场生效</b>（玩家原话
	 * 「弹射物要即时生效」「TNT 要求能够落地瞬爆」）。
	 *
	 * <h3>为什么不能直接交给原版</h3>
	 * 落点是本状态机用 {@code setPos} 摆出来的：弹体的速度被清零，也还没被原版物理
	 * 判定过碰撞。交回原版之后，箭要等下一刻 {@code move} 撞到地面才算「落地」，
	 * TNT 更要按自己的 80 刻引信在原地再闪 4 秒才炸 —— 都不叫「即时」。
	 *
	 * <h3>这里按类型把「命中该发生的事」当场做完</h3>
	 * <ul>
	 *   <li><b>TNT</b>：引信清零，{@link PrimedTnt#tick} 的 {@code fuse <= 0} 分支
	 *       会在<b>同一刻</b>直接引爆（不是 4 秒后）；</li>
	 *   <li><b>药水</b>：落地位置就在方块顶面，给一点向下速度后本刻原版 tick
	 *       立即撞地、走自己的 {@code onHit} 破瓶（喷溅 / 滞留 / 水），
	 *       数值与玩家手扔完全一致，不重复实现一遍原版逻辑。</li>
	 *   <li><b>药水箭</b>：按原版 {@code Arrow#doPostHurtEffects} 的规则（时长 ÷ 8），
	 *       把箭里的药水效果给落点附近的生物；</li>
	 *   <li><b>其它弹射物</b>（末影珍珠 / 冰弹 / 雪球 / 风弹 / 火焰弹…）：
	 *       给一点向下速度，让本刻原版 tick 立刻完成「碰到地面」的判定 ——
	 *       该传送的传送、该碎的碎、该炸的炸。</li>
	 * </ul>
	 *
	 * <p>调用点在 {@link #fallPhase} 落地分支、{@link #endBoost} 之前：
	 * 药水与末影珍珠走的是原版命中路径，而 {@code ProjectileImpactEvent} 里那条
	 * 「末影珍珠把发射器传过去」的分支要靠 {@link #LAUNCHED_TAG} 才认得出来。
	 */
	private static void settleLandingImpact(ServerLevel level, Entity entity) {
		if (entity instanceof PrimedTnt tnt) {
			// 引信清零即可：本刻的 onEntityTickPre 结束后，原版 PrimedTnt#tick
			// 会读到 fuse <= 0 并立刻调用 explode()，落地与爆炸是同一刻。
			tnt.setFuse(0);
			return;
		}
		if (entity instanceof Arrow arrow) {
			// 药水箭：原版落地不结算药水效果（只有命中生物才给），这里补一次。
			applyArrowPotionOnLanding(level, arrow);
			return;
		}
		if (entity instanceof Projectile projectile) {
			// 药水 / 末影珍珠 / 冰弹 / 雪球 / 风弹 / 火焰弹：这类弹体在命中时会自己结算并消失。
			// 本方法跑在 EntityTickEvent.Pre（实体自己的 tick 之前），所以只需要给一点
			// 向下速度 —— 本刻原版 tick 立即 move 撞地、走它自己的 onHit。
			// 千万别在这里手动 tick 或 discard：本刻原版 tick 仍会跑，
			// 手动 tick 会让药水破两次、TNT 炸两次。
			projectile.setDeltaMovement(0.0D, -0.5D, 0.0D);
		}
	}

	/**
	 * 药水箭落地：把箭里存着的药水效果<b>当场</b>发给落点附近的生物。
	 *
	 * <p>原版药水箭只在「命中生物」时才给效果（{@code Arrow#doPostHurtEffects}），
	 * 落地插在地上是一点效果都没有的。这里按同一条规则（时长 ÷ 8）在落点
	 * 2 格半径内补一次，让「落地时弹射物效果即时生效」对药水箭也成立。
	 */
	private static void applyArrowPotionOnLanding(ServerLevel level, Arrow arrow) {
		if (!arrowPotionContents(arrow).hasEffects()) {
			return;
		}
		AABB area = arrow.getBoundingBox().inflate(2.0D, 2.0D, 2.0D);
		for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, area)) {
			if (arrow.distanceToSqr(living) <= 4.0D) {
				applyArrowPotionTo(arrow, living);
			}
		}
	}

	/**
	 * 把药水箭里的效果<b>当场</b>给一只生物（原版 {@code Arrow#doPostHurtEffects} 的规则：
	 * 时长 ÷ 8，至少 1 刻）。
	 *
	 * <p>命中生物时由 {@link #hitEntityAlong} 调用，落地时由
	 * {@link #applyArrowPotionOnLanding} 调用 —— 两条路径同一份结算。
	 */
	private static void applyArrowPotionTo(Arrow arrow, LivingEntity living) {
		if (!living.isAffectedByPotions()) {
			return;
		}
		PotionContents contents = arrowPotionContents(arrow);
		if (!contents.hasEffects()) {
			return;
		}
		Entity source = arrow.getEffectSource();
		for (MobEffectInstance effect : contents.getAllEffects()) {
			int duration = Math.max(1, effect.mapDuration(base -> base / 8));
			living.addEffect(new MobEffectInstance(effect.getEffect(), duration, effect.getAmplifier(),
					effect.isAmbient(), effect.isVisible()), source);
		}
	}

	/** 药水箭里存着的药水数据（普通箭是 {@code PotionContents.EMPTY}）。 */
	private static PotionContents arrowPotionContents(Arrow arrow) {
		return arrow.getPickupItemStackOrigin()
				.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
	}

	/** 原版箭的默认基础伤害（{@code AbstractArrow} 里 {@code baseDamage} 字段的初值 = 2.0）。 */
	private static final double ARROW_DEFAULT_BASE_DAMAGE = 2.0D;

	/**
	 * 读箭的「基础伤害」（决定命中伤害的那一项）。
	 *
	 * <p><b>为什么绕一圈 NBT</b>：26.1.2 删掉了 {@code AbstractArrow#getBaseDamage()}，
	 * 而字段 {@code baseDamage} 是 <b>private</b>、只剩一个写入口 {@code setBaseDamage}。
	 * 原版存档里这个值写在 {@code damage} 键上（{@code addAdditionalSaveData} 写、
	 * {@code readAdditionalSaveData} 读、缺省 2.0），所以这里「先把箭存一遍、再把
	 * {@code damage} 读出来」等价于原来的 getter —— 与 {@code WhirlwindLauncherExtras#applyPiercing}
	 * 绕 NBT 改 {@code PierceLevel} 是同一套路，不是反射、也不改任何状态。
	 *
	 * <p>数值语义不变：普通箭 2.0、力量附魔 / 怪物射出的箭按它们自己的 baseDamage。
	 */
	private static double arrowBaseDamage(AbstractArrow arrow) {
		TagValueOutput output = TagValueOutput.createWithContext(
				ProblemReporter.DISCARDING, arrow.registryAccess());
		arrow.saveWithoutId(output);
		return output.buildResult().getDoubleOr("damage", ARROW_DEFAULT_BASE_DAMAGE);
	}

	/** 把「本刻的方向 / 速度 / 已飞刻数」写回 {@link #LAUNCH_DATA}（拖尾与时限都读它）。 */
	private static void writeSteer(CompoundTag boost, Vec3 dir, double speed, int ticks) {
		boost.putInt(KEY_TICKS, ticks);
		boost.putDouble(KEY_DX, dir.x);
		boost.putDouble(KEY_DY, dir.y);
		boost.putDouble(KEY_DZ, dir.z);
		boost.putDouble(KEY_SPEED, speed);
	}

	/**
	 * 一颗朝上 / 朝下用的弹药：要么是物品，要么是捕获生物的 NBT。
	 *
	 * @param payload       物品弹药（捕获生物时是 {@link ItemStack#EMPTY}）
	 * @param count         弹药数量（方块强度的「数量」用它，取扣之前的整摞数）
	 * @param capturedTag   捕获生物的 NBT（物品弹药时 {@code null}）
	 * @param capturedProbe 捕获生物的探针实体（不加入世界；物品弹药时 {@code null}）
	 */
	private record UpwardAmmo(ItemStack payload, int count, @Nullable CompoundTag capturedTag,
			@Nullable LivingEntity capturedProbe) {

		boolean captured() {
			return this.capturedTag != null;
		}

		String describe() {
			return this.captured() ? "captured_entity" : this.payload.getItem().toString();
		}

		/** 检索用的水平半径：取弹药碰撞箱宽度的一半（物品实体 0.5×0.5 ⇒ 0.25）。 */
		double halfWidth() {
			if (this.captured() && this.capturedProbe != null) {
				return Math.max(0.1D, this.capturedProbe.getBbWidth() * 0.5D);
			}
			// 玩家实测：发射出去的物品实体碰撞箱是 0.5×0.5×0.5；只按这个盒子算，
			// 不再外扩成 3×3。
			return 0.25D;
		}

		/**
		 * <b>「伤害值」</b>：这一发打到生物身上算多少伤害（落地时也用它结算）。
		 *
		 * <p>★ 本单：破坏力（能不能砸开方块）已整体取消 —— 检索遇到方块一律视为
		 * 无法击破、停在它前面，所以这里只剩「伤害」这一个用途。
		 */
		double damage(ServerLevel level, WhirlwindLauncherExtras.Snapshot extras, double speed, BlockPos at) {
			if (this.captured() && this.capturedProbe != null) {
				return Math.max(0.0D, this.capturedProbe.getMaxHealth() * 0.25D);
			}
			Item item = this.payload.getItem();
			if (item instanceof BlockItem blockItem) {
				return Math.max(0.0D,
						blockItem.getBlock().defaultBlockState().getDestroySpeed(level, at));
			}
			if (isProjectilePayload(this.payload)) {
				if (item == Items.ARROW || item == Items.SPECTRAL_ARROW || item == Items.TIPPED_ARROW) {
					return Math.ceil(speed * extras.arrowDamage());
				}
				return Math.ceil(Math.max(0.0D, projectileDamage(this.payload, extras)) * speed);
			}
			return Math.max(0.0D, itemAttackDamage(this.payload));
		}
	}

	/**
	 * 落点瞄准点（两端通用）：从落点那一格向下找到最近的实心方块，
	 * 返回那格的<b>顶面中心</b>。
	 *
	 * <p><b>★ 本轮：跟随朝向已关闭</b>（炮口恒竖直朝上，见
	 * {@code WhirlwindLauncherEntity#aimDirection}），客户端已不再调它；
	 * 方法保留是因为它和 {@code #fireUpwardShot} 的落点归一规则是同一套，
	 * 以后要做回瞄准预览时直接复用即可。参数放宽成 {@link Level}：
	 * 客户端只有 {@code ClientLevel}。
	 */
	public static Vec3 landingAimPoint(Level level, BlockPos landing) {
		return new Vec3(landing.getX() + 0.5D, resolveLandingBottom(level, landing) + 1.0D,
				landing.getZ() + 0.5D);
	}

	private static int resolveLandingBottom(Level level, BlockPos landing) {
		BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
		int minY = level.getMinY();
		for (int y = landing.getY(); y >= minY; y--) {
			probe.set(landing.getX(), y, landing.getZ());
			if (!level.getBlockState(probe).isAir()) {
				return y;
			}
		}
		return landing.getY();
	}

	/**
	 * 用「捕获生物的 NBT」生成一只<b>新的</b>生物。
	 *
	 * <p><b>为什么必须丢掉旧 UUID</b>：捕获时存下的是 {@code saveWithoutId} 的完整 NBT，
	 * 里面带着原来那只生物的 {@code UUID}。同一份 NBT 完全可能被用不止一次 ——
	 * 发射器回收成物品后又被放出、创造模式复制了带生物的发射器、甚至上一次发射出来的
	 * 那只个体还活着 —— 而 {@code ServerLevel#addFreshEntity} 遇到「UUID 已存在」会
	 * <b>直接返回 false</b>（原版日志 {@code UUID of added entity already exists}）。
	 * 表现就是：弹药槽里明明有生物、点击也有反应，但生物永远发不出去，且因为失败会
	 * 保留捕获物，之后每一发都撞同一个 UUID，彻底卡死。
	 *
	 * <p>发射出去的本来就该是一只「新的」生物，所以这里复制一份 NBT 并移除 {@code UUID}，
	 * 让原版构造函数自己分配一个新 UUID。其余数据（血量 / 名字 / 装备 / 驯服状态…）全部保留。
	 */
	@Nullable
	private static Entity createCapturedEntity(CompoundTag tag, ServerLevel level) {
		if (tag.isEmpty()) {
			return null;
		}
		CompoundTag spawnTag = tag.copy();
		spawnTag.remove("UUID");
		// 26.1.2：{@code EntityType#create(CompoundTag, Level)} 改成
		// {@code create(ValueInput, Level, EntitySpawnReason)} —— TagValueInput 就是
		// 「以 CompoundTag 为底」的那一套 ValueInput 实现，结构 / 键名完全不变；
		// 1.21.1 那个重载语义就是「按 id 建实体 + load(tag)」（不读 Passengers），
		// 所以这里用带 reason 的 create 而不是 loadEntityRecursive（后者会额外挂乘客）。
		return EntityType.create(
				TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), spawnTag),
				level, EntitySpawnReason.LOAD).orElse(null);
	}

	/**
	 * 在指定位置生成一颗朝上 / 朝下的弹药。
	 *
	 * @return 生成失败的实体；{@code null} = 失败
	 */
	/** 下砸 / 直上发射失败时把弹药还回发射器：物品回弹药槽，捕获生物放回生物槽。 */
	private static void restoreUpwardAmmo(WhirlwindLauncherEntity launcher, UpwardAmmo ammo) {
		if (ammo.captured()) {
			launcher.setCapturedEntity(ammo.capturedTag());
		} else if (!ammo.payload().isEmpty()) {
			launcher.restoreAmmo(ammo.payload().copy());
		}
	}

	@Nullable
	private static Entity spawnUpwardAmmo(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, UpwardAmmo ammo, Vec3 pos, Vec3 direction,
			double speed, boolean trail, @Nullable Player trigger,
			@Nullable IceSubBlock iceSubBlock) {
		Entity entity;
		if (ammo.captured()) {
			entity = createCapturedEntity(ammo.capturedTag(), level);
			if (!(entity instanceof LivingEntity)) {
				return null;
			}
		} else {
			Direction facing = direction.y > 0.0D ? Direction.UP : Direction.DOWN;
			entity = createProjectile(level, launcher, ammo.payload().copyWithCount(1), facing, pos, trigger);
		}
		entity.snapTo(pos.x, pos.y, pos.z, entity.getYRot(), entity.getXRot());
		entity.setNoGravity(true);
		entity.setDeltaMovement(direction.scale(speed));
		if (entity instanceof WindCharge) {
			entity.addTag(NO_WIND_REFILL_TAG);
		}
		if (entity instanceof Projectile) {
			extras.applyTo(entity, level);
		}
		if (entity instanceof IceEntity ice) {
			configureLauncherIce(ice, launcher, trigger, extras, iceSubBlock);
		}
		markLaunched(launcher, entity, direction, speed, trail, extras);
		if (trail) {
			CompoundTag boost = entity.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
			boost.putBoolean(KEY_CLOUD_TRAIL, true);
			entity.getPersistentData().put(LAUNCH_DATA, boost);
		}
		if (entity instanceof LivingEntity living) {
			// 玩家要求：发射的生物免疫下一次伤害。
			living.getPersistentData().putBoolean(NEXT_DAMAGE_IMMUNITY_KEY, true);
		}
		if (!level.addFreshEntity(entity)) {
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] spawn upward ammo cancelled: type={} pos=({}, {}, {})",
					entity.getType().toShortString(), fmt(pos.x), fmt(pos.y), fmt(pos.z));
			return null;
		}
		return entity;
	}

	/** 从改装槽里扣一个末影珍珠（找到时）。 */
	private static void consumeEnderPearl(WhirlwindLauncherEntity launcher, int slot) {
		Container container = launcher.getAmmoContainer();
		ItemStack stack = container.getItem(slot);
		if (stack.isEmpty() || !stack.is(Items.ENDER_PEARL)) {
			return;
		}
		stack.shrink(1);
		if (stack.isEmpty()) {
			container.setItem(slot, ItemStack.EMPTY);
		}
		container.setChanged();
	}

	/** 末影珍珠传送粒子：落点 + 炮口上方一格各一次。 */
	private static void pearlParticles(ServerLevel level, double landingX, double landingY, double landingZ,
			Vec3 muzzle) {
		level.sendParticles(ParticleTypes.PORTAL, landingX, landingY, landingZ, 32, 0.5D, 0.5D, 0.5D, 0.2D);
		level.sendParticles(ParticleTypes.PORTAL, muzzle.x, muzzle.y + 1.0D, muzzle.z, 32, 0.5D, 0.5D, 0.5D, 0.2D);
	}

	/**
	 * 超新星巨锤的环色：FFE4AE ↔ FF8FDE 循环渐变。
	 *
	 * <p><b>public</b> 是给客户端 {@code SupernovaRingParticle} 用的：
	 * 渐变颜色由服务端与客户端共用这一对常量，改这里两端同步生效。
	 */
	public static final int SUPERNOVA_RING_COLOR_A = 0xFFE4AE;
	public static final int SUPERNOVA_RING_COLOR_B = 0xFF8FDE;

	/**
	 * <b>★ 本轮：把一颗粒子发给整个维度（突破原版 32 格的「粒子距离」）。</b>
	 *
	 * <p>{@code Level#sendParticles(...)} 走的是原版那条
	 * 「只发给 32 格内的玩家、且包里 {@code overrideLimiter = false}」的路径。
	 * 朝上发射的竖井高两百多格（顶点 y=342），站在地面的玩家只有最下面三十几格收得到包 ——
	 * 这正好解释了玩家看到的不对称：
	 * <ul>
	 *   <li><b>向上</b>：雾从炮口起铺，起点就在玩家眼前 ⇒ 一段段「渐渐出现」；</li>
	 *   <li><b>向下</b>：雾一直在 342 上，全在 32 格外 ⇒ 只有当弹药掉进这 32 格时
	 *       才「一次性冒出来」。</li>
	 * </ul>
	 * 这里自己构造 {@link ClientboundLevelParticlesPacket}（{@code overrideLimiter = true}，
	 * 客户端不再按 32 格裁），并直接发给维度里<b>512 格内</b>的所有玩家 ——
	 * 于是整根竖井从头到尾都看得见，上下两段的显现速度才一致。
	 *
	 * <p>参数语义与 {@code ServerLevel#sendParticles} 完全一致：{@code count = 0} 时
	 * 三个 offset 会被当成初速度（粉尘环就靠这个）。
	 */
	private static void sendFarParticle(ServerLevel level, ParticleOptions options, double x, double y,
			double z, double xDist, double yDist, double zDist, double speed, int count) {
		double maxDistanceSqr = 512.0D * 512.0D;
		// 26.1.2：构造器在 {@code overrideLimiter} 之后多了一个 {@code alwaysShow}
		// （客户端「粒子效果」设置成「最少」时，这一颗是否仍有 1/10 概率显示）。
		// 1.21.1 没有这个概念 ⇒ 传 false，保持「最少粒子的玩家看不到」这条原有行为；
		// overrideLimiter 仍是 true（512 格内全发，客户端不按 32 格裁）。
		ClientboundLevelParticlesPacket packet = new ClientboundLevelParticlesPacket(options, true, false,
				x, y, z, (float) xDist, (float) yDist, (float) zDist, (float) speed, count);
		for (ServerPlayer player : level.players()) {
			if (player.distanceToSqr(x, y, z) <= maxDistanceSqr) {
				player.connection.send(packet);
			}
		}
	}

	/**
	 * 发一颗「粒子束」粒子：<b>原版 {@code dust_color}</b>（{@link DustParticleOptions}）。
	 *
	 * <p>与箭矢拖尾（{@link #emitTrail}）同一套粒子，整根束就是一条白色粉尘柱。
	 * 之前那套自定义 {@code beam_fade} 粒子（复用超新星冲击环的粉紫贴图）观感不对，已撤掉。
	 *
	 * <p><b>粒径怎么逐颗控制</b>：{@link DustParticleOptions} 自带 {@code scale} 字段，
	 * 服务端每颗单独构造一个 options 就能定大小（客户端 {@code DustParticleBase} 里
	 * {@code quadSize = 默认 0.1 × 0.75 × scale}，见 {@link #DUST_QUAD_UNIT}）。
	 * 所以末端渐隐在这里<b>只靠缩小粒径</b>：原版 dust 走 {@code PARTICLE_SHEET_OPAQUE}
	 * 不透明渲染，没有 alpha 可调。
	 *
	 * <p><b>{@code speed} 必须是 1</b>：客户端 {@code ClientPacketListener#handleParticleEvent}
	 * 在 {@code count == 0} 时算的是 {@code d0 = maxSpeed × xDist}（Y / Z 同理），
	 * 三个 offset 会被再乘一次 speed —— 传 0 会把初速度整个乘成 0。
	 */
	private static void sendBeamParticle(ServerLevel level, double x, double y, double z, double size) {
		float scale = (float) Math.max(0.05D, size / DUST_QUAD_UNIT);
		// 26.1.2：{@code DustParticleOptions} 的构造器从 (Vector3f, float) 改成 (int 颜色, float)，
		// 颜色是 ARGB。{@link #TRAIL_COLOR} 仍是原来的 Vector3f（纯白，对外 API 不变），
		// 这里用 {@link ARGB#colorFromFloat} 换成同一个颜色的 ARGB —— 与
		// IceHitProcedure / GalacticAnvilEventHandlerProcedure 的写法一致。
		DustParticleOptions particle = new DustParticleOptions(trailColorArgb(), scale);
		// 初速抖动（客户端 DustParticleBase 会再乘 0.1 ⇒ 实际漂移 0.02~0.03 格/刻）：
		// 让粉尘柱有点生气，不要僵成一条直线。Y 用拖尾上升速度的一半。
		sendFarParticle(level, particle, x, y, z,
				drift(level), TRAIL_RISE * 0.5D, drift(level), 1.0D, 0);
	}

	/**
	 * 按离粒子束末端的距离算这一颗的粒径（格）。
	 *
	 * <p>末端 {@link #BEAM_FADE_BLOCKS} 格内线性收小到 {@link #BEAM_TIP_RATIO}。
	 * <p>★ 本轮：这是<b>粒子束的视觉参数，不是玩家可调项</b>（配置里的粒子束条目已删除），
	 * 固定 2 格 —— 粒子束的长度已经由弹道本身决定（34 格竖井 / 抛物线），
	 * 渐隐只是让末端软一点。
	 */
	private static double beamFadeFactor(double distanceFromTip) {
		double fade = BEAM_FADE_BLOCKS;
		if (fade <= 1.0E-4D) {
			return 1.0D;
		}
		return Mth.clamp(distanceFromTip / fade, 0.0D, 1.0D);
	}

	/** 由渐隐系数映射出粒径（格）：全尺寸 {@link #BEAM_FULL_SIZE}，末端收到 {@link #BEAM_TIP_RATIO}。 */
	private static double beamSizeOf(double factor) {
		return BEAM_FULL_SIZE * (BEAM_TIP_RATIO + (1.0D - BEAM_TIP_RATIO) * factor);
	}

	/**
	 * 朝上打击的弹药拖尾：与风柱<b>同一套 dust_color 粒子</b>，让「下落的那颗弹药」和它上方的
	 * 柱体是同一个视觉语言（早先用的是 FIREWORK，白点烟花和云柱断层太明显）。
	 *
	 * <p>每颗弹药的行进轨迹上都撒粉，点位取「本刻走过的那一段」，于是拖尾自然连成一条线。
	 *
	 * <p><b>★ 本单：末端渐隐</b> —— 拖尾的末端就是弹体当前位置（back = 0 那头），
	 * 距末端 {@link #BEAM_FADE_BLOCKS} 格内的粉按距离收小<b>粒径</b>
	 * （原版 dust 不透明渲染，没有透明度可调）。
	 */
	private static void emitCloudTrail(ServerLevel level, Entity entity, Vec3 direction, double travelled) {
		emitCloudTrail(level, entity, direction, travelled, TRAIL_MAX_PARTICLES);
	}

	/**
	 * 同上，但可以指定「本刻最多几颗」。
	 *
	 * <p>给竖直检索 / 下落用：{@link #SCAN_SPEED} 是 67 格/刻，按默认的 6 颗上限铺出来
	 * 会在两百多格的竖井上只留一串稀疏的点，看不出「同一颗弹药飞过去」；
	 * 检索每刻只有几刻，放宽到 {@link #SCAN_TRAIL_MAX_PARTICLES} 才连得起来。
	 */
	private static void emitCloudTrail(ServerLevel level, Entity entity, Vec3 direction, double travelled,
			int maxParticles) {
		int count = Mth.clamp((int) Math.ceil(travelled * CLOUD_TRAIL_PER_BLOCK), 1, maxParticles);
		double halfHeight = entity.getBbHeight() * 0.5D;
		for (int i = 0; i < count; i++) {
			double back = travelled * (1.0D - (i + 0.5D) / count);
			double x = entity.getX() - direction.x * back;
			double y = entity.getY() + halfHeight - direction.y * back;
			double z = entity.getZ() - direction.z * back;
			double factor = beamFadeFactor(back);
			sendBeamParticle(level, x, y, z, beamSizeOf(factor));
		}
	}

	/**
	 * <b>★ 本轮新增：给「没有弹体去走」的那一段铺雾</b>（下降检索专用）。
	 *
	 * <p>下降检索时弹体是<b>悬停在顶点</b>的（见 {@link #descendPhase}：不这样做下落会显得突兀），
	 * 于是 {@link #onEntityTick} 里那套「按弹体本刻位移铺拖尾」在整段下降里都不会触发 —— 玩家
	 * 看到的就是「上升有雾、下降没雾」，自上而下那道柱体凭空消失了。
	 *
	 * <p>这里改成让<b>俯冲段自己铺</b>：弹体每刻扫过的那一段（{@code fromY} → {@code toY}）
	 * 按 {@link #CLOUD_TRAIL_PER_BLOCK} 的密度撒一遍同样的 {@code CLOUD}
	 * （抖动 0.1、速度 0.004，与 {@link #emitCloudTrail} 逐字一致）。
	 *
	 * <p><b>★ 高度对齐（玩家报的「柱体粒子和拖尾粒子高度不一致」）</b>：
	 * 上升段的弹体拖尾画在<b>弹体中心线</b>上（脚底 + 半身高，见 {@link #emitCloudTrail}），
	 * 而这里以前直接用检索游标的<b>脚底</b>高度 —— 两段在弧顶相接处错开整整半个身高
	 * （生物弹药 0.5~0.9 格），看上去就是「柱子和弹道对不上」。现在统一加
	 * {@code entity.getBbHeight() * 0.5}，柱体与拖尾落在同一条线上。
	 */
	private static void emitScanTrail(ServerLevel level, double x, double z, double fromY, double toY,
			Entity entity) {
		double distance = Math.abs(toY - fromY);
		if (distance <= 1.0E-4D) {
			return;
		}
		double center = entity.getBbHeight() * 0.5D;
		int count = Mth.clamp((int) Math.ceil(distance * CLOUD_TRAIL_PER_BLOCK), 1,
				SCAN_TRAIL_MAX_PARTICLES);
		for (int i = 0; i < count; i++) {
			// 点位取「这一段的等分中点」：首尾相接，下一段的起点正好接上上一段的终点。
			double y = fromY + (toY - fromY) * (i + 0.5D) / count + center;
			// ★ 本单：末端渐隐 —— 俯冲柱体的末端 = 靠近落点的那一头（toY 一侧），
			//   距末端 BEAM_FADE_BLOCKS 格内的雾按距离收小粒径。
			double factor = beamFadeFactor(Math.abs(y - center - toY));
			sendBeamParticle(level, x, y, z, beamSizeOf(factor));
		}
	}

	/** 物品的攻击伤害（主手默认值 1 + 物品自带 modifier；没有 modifier 就是 1）。 */
	private static double itemAttackDamage(ItemStack stack) {
		ItemAttributeModifiers modifiers = stack.get(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS);
		double damage = 1.0D;
		if (modifiers != null) {
			for (ItemAttributeModifiers.Entry entry : modifiers.modifiers()) {
				if (entry.attribute().value() == Attributes.ATTACK_DAMAGE.value()) {
					damage += entry.modifier().amount();
				}
			}
		}
		return Math.max(0.0D, damage);
	}

	/** 弹射物物品的「伤害值」：箭用弓弩改装后的 baseDamage，三叉戟 8，其它按物品攻击伤害。 */
	private static double projectileDamage(ItemStack payload, WhirlwindLauncherExtras.Snapshot extras) {
		Item item = payload.getItem();
		if (item == Items.ARROW || item == Items.SPECTRAL_ARROW || item == Items.TIPPED_ARROW) {
			return extras.arrowDamage();
		}
		if (item == Items.TRIDENT) {
			return 8.0D;
		}
		if (item == Items.SNOWBALL || item == Items.EGG || item == Items.EXPERIENCE_BOTTLE
				|| item == Items.POTION || item == Items.SPLASH_POTION || item == Items.LINGERING_POTION
				|| item == Items.WIND_CHARGE || item == Items.FIRE_CHARGE || item == Items.FIREWORK_ROCKET) {
			return 0.0D;
		}
		return itemAttackDamage(payload);
	}

	private record IceSubBlock(ItemStack stack, int slot) {
	}

	/**
	 * 在<b>两个改装槽</b>里从左到右找第一个能当 SubBlock 的物品。
	 *
	 * <p>只认冰块原本就支持的填装物（方块物品 / 龙息 / 回响碎片，见
	 * {@link IceSubBlockRules}）。这样改装槽里的弓、弩、附魔书、箭、末影珍珠等
	 * 不会被当成填装物吃掉 —— 玩家要的是「消耗改装槽物品来填充 SubBlock，
	 * 只能填充有效果的」。
	 *
	 * <p>找不到就返回 {@code null}：这一发仍然是普通冰块，不消耗任何改装物。
	 */
	@Nullable
	private static IceSubBlock findIceSubBlock(WhirlwindLauncherEntity launcher) {
		Container container = launcher.getAmmoContainer();
		for (int i = 0; i < WhirlwindLauncherEntity.EXTRA_COUNT; i++) {
			int slot = WhirlwindLauncherEntity.EXTRA_INDEX_START + i;
			ItemStack stack = container.getItem(slot);
			if (IceSubBlockRules.isPayload(stack)) {
				return new IceSubBlock(stack.copyWithCount(1), slot);
			}
		}
		return null;
	}

	/** 成功射出冰弹之后，从选中的改装槽扣 1 个填装物（多重射击也只扣 1 个）。 */
	private static void consumeIceSubBlock(WhirlwindLauncherEntity launcher, IceSubBlock subBlock) {
		Container container = launcher.getAmmoContainer();
		ItemStack current = container.getItem(subBlock.slot());
		// 发射期间槽位被别的东西改掉的话就不动它（宁可少扣，也不能误扣）。
		if (current.isEmpty() || !ItemStack.isSameItemSameComponents(current, subBlock.stack())) {
			return;
		}
		current.shrink(1);
		if (current.isEmpty()) {
			container.setItem(subBlock.slot(), ItemStack.EMPTY);
		}
		container.setChanged();
	}

	/**
	 * 把「旋风发射器射出的冰弹」配置成和玩家手扔冰弹一致、但由发射器推进的形态。
	 *
	 * <ul>
	 *   <li><b>基础伤害清零</b>：{@link WhirlwindLauncherExtras.Snapshot#applyTo} 会把箭的
	 *       {@code baseDamage} 写成 7 点左右，而 {@link IceEntity#onHitEntity} 在
	 *       {@code IceHitProcedure} 之后还会调 {@code super.onHitEntity} —— 不清零就是双倍伤害。
	 *       冰弹的真实伤害全在 {@code IceHitProcedure} 里按「硬度 × 速度」算；</li>
	 *   <li><b>力量</b>：写进 {@code PowerLevel}，{@code IceHitProcedure} 用它乘
	 *       {@code 1 + 0.25 × 等级}；</li>
	 *   <li><b>SubBlock</b>：从改装槽取到的填装物（没有就是普通冰块）；</li>
	 *   <li><b>主人</b>：优先这次发射的触发玩家，其次发射器的绑定主人 —— 龙息 / 回响碎片 /
	 *       沉重核心这些 SubBlock 效果需要 {@code LivingEntity} 主人；</li>
	 *   <li><b>{@link IceEntity#LAUNCHER_FIRED_KEY}</b>：告诉冰弹「速度由发射器每刻重写、
	 *       不要再自己加速，也不要读主人副手补 SubBlock」。</li>
	 * </ul>
	 */
	private static void configureLauncherIce(IceEntity ice, WhirlwindLauncherEntity launcher,
			@Nullable Player trigger, WhirlwindLauncherExtras.Snapshot extras,
			@Nullable IceSubBlock iceSubBlock) {
		ice.setBaseDamage(0.0D);
		ice.setSilent(true);
		ice.setCritArrow(false);
		ice.getPersistentData().putBoolean(IceEntity.LAUNCHER_FIRED_KEY, true);
		ice.getPersistentData().putInt("PowerLevel", extras.power());
		if (iceSubBlock != null) {
			ice.setSubBlock(iceSubBlock.stack());
		}
		Player shooter = trigger != null ? trigger : launcher.getOwner();
		if (shooter != null) {
			ice.setOwner(shooter);
		}
	}

	/**
	 * 朝下这一档的发射实现（见 {@link #fire} 的注释）。
	 *
	 * <p>五档：风弹 = 脚底自举；冰块 = {@link IceEntity} 弹射物（见 {@link #fireIceDownward}）；
	 * TNT = 已点燃的 {@link PrimedTnt}（见 {@link #fireTntDownward}）；
	 * 原版会发射的弹射物 = 自定义 {@link Projectile}（见 {@link #fireProjectileDownward}）；
	 * 其余物品 = 原版发射器风格的 {@link ItemEntity}。
	 *
	 * @return 是否真的消耗了这 1 个弹药（各档成功都算成功）
	 */
	private static boolean fireDownward(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, Vec3 muzzle,
			@Nullable Player trigger, boolean infinite, @Nullable IceSubBlock iceSubBlock) {
		if (payload.is(Items.WIND_CHARGE)) {
			// 风弹：脚底炸开 + 把自己顶上去（五格大跳）。不生成 WindCharge 实体，理由见 fire 的注释。
			// ★ 水平方向 / 要不要水平位移都按「触发这次发射的玩家」算（trigger 为 null 时沿用主人）。
			launcher.windChargeLaunch(level, trigger);
			level.levelEvent(1002, BlockPos.containing(muzzle.x, muzzle.y, muzzle.z), 0);
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] fire down: launcher={} payload=wind_charge muzzle=({}, {}, {}) bound={} trigger={}",
					launcher.getId(), fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), launcher.isBound(),
					trigger != null ? trigger.getName().getString() : "-");
			return true;
		}
		// ★ 冰块：朝下也要作为弹射物射出去。朝下时真正的出膛点（minY − 0.5）通常在地面里，
		//   所以出生点改用 downwardProjectileSpawn 找空位；方向仍然是竖直向下。
		if (payload.is(Items.ICE)) {
			return fireIceDownward(level, launcher, extras, payload, muzzle, trigger, infinite, iceSubBlock);
		}
		// ★ TNT：朝下也不能再掉成物品，必须生成一颗已点燃的 TNT 实体。
		if (payload.is(Items.TNT)) {
			return fireTntDownward(level, launcher, payload, muzzle, trigger, infinite);
		}
		// ★ 原版会发射的弹射物（箭 / 雪球 / 鸡蛋 / 药水 / 经验瓶 / 火焰弹 / 烟花…）：
		//   朝下也不能退化成物品。出生点避开地面 / 发射器身位，之后与水平方向一样吃本类的
		//   匀速推进、无重力与改装附魔。三叉戟这类没有原版发射器行为的 ProjectileItem
		//   不算，仍然按“没有效果 ⇒ 发射物品”落到下面的物品分支。
		if (isProjectilePayload(payload)) {
			return fireProjectileDownward(level, launcher, extras, payload, muzzle, trigger, infinite);
		}
		// 其它任何物品：生成物品实体（不是弹射物），位置避开方块 / 发射器身位。
		Vec3 eject = downwardEjectPosition(launcher, muzzle);
		// ★ 本轮：方块弹药在朝下这一档也是「方块实体」（玩家要求任意面都发射方块实体）。
		if (payload.getItem() instanceof BlockItem blockItem) {
			FallingBlockEntity falling = createFallingBlock(level,
					blockItem.getBlock().defaultBlockState(), eject);
			if (falling != null) {
				// 与下面那档一样的「蹦出来」初速：朝下时出膛点在地里，直接向下会钉死。
				falling.setDeltaMovement(
						(level.getRandom().nextDouble() - 0.5D) * 0.1D, 0.2D,
						(level.getRandom().nextDouble() - 0.5D) * 0.1D);
				applyFlintAndSteel(falling, extras);
				if (!level.addFreshEntity(falling)) {
					if (!infinite) {
						launcher.restoreAmmo(payload);
					}
					return false;
				}
				level.levelEvent(1002, BlockPos.containing(eject.x, eject.y, eject.z), 0);
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] fire down: launcher={} payload={} falling_block at=({}, {}, {})",
						launcher.getId(), payload.getItem(), fmt(eject.x), fmt(eject.y), fmt(eject.z));
				return true;
			}
		}
		ItemEntity itemEntity = new ItemEntity(level, eject.x, eject.y, eject.z, payload);
		itemEntity.setDefaultPickUpDelay();
		// 原版 DefaultDispenseItemBehavior 那种「蹦出来」的小初速（不用本类的匀速推进：
		// 朝下时出膛点在地里，向下 1.76 会把它钉死在方块里）。
		itemEntity.setDeltaMovement(
				(level.getRandom().nextDouble() - 0.5D) * 0.1D,
				0.2D,
				(level.getRandom().nextDouble() - 0.5D) * 0.1D);
		// ★ 打火石：朝下的普通物品也点燃，但加上抗烧标记，不会半路变成灰。
		applyFlintAndSteel(itemEntity, extras);
		if (!level.addFreshEntity(itemEntity)) {
			// 「无限」时本来就没扣弹药，这里也不还（否则凭空多出物品）。
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire down: addFreshEntity 被取消，弹药已退回（launcher={}）",
					launcher.getId());
			return false;
		}
		level.levelEvent(1002, BlockPos.containing(eject.x, eject.y, eject.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire down: launcher={} payload={} item at=({}, {}, {}) muzzle=({}, {}, {})",
				launcher.getId(), payload.getItem(), fmt(eject.x), fmt(eject.y), fmt(eject.z),
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z));
		return true;
	}

	/**
	 * 朝下发射<b>冰块</b>：生成本模组的 {@link IceEntity}（玩家在设计里把它定为弹射物），
	 * 不再走「其它物品掉成 {@link ItemEntity}」那一档。
	 *
	 * <p>朝下时出膛点（{@code box.minY − 0.5}）在发射器站在地上时位于地面方块内部，
	 * 冰弹会一出生就撞地。所以出生点由 {@link #downwardProjectileSpawn} 挑一个
	 * 「不在方块里、也不与发射器碰撞箱相交」的位置：悬空时就是正下方，贴地时改到身侧，
	 * 然后让它带着向下的巡航速度飞出去（贴地时下一 tick 就会命中地面，触发正常碎冰/填装物效果）。
	 *
	 * <p>多重射击在朝下这一档<b>只出一发</b>：绕竖直轴旋转 (0,−1,0) 仍然是 (0,−1,0)，
	 * 三发会重叠在同一个点上，没有意义。弹药仍然只扣 1 个。
	 *
	 * @return 是否成功生成（失败时按「无限」规则退回弹药）
	 */
	private static boolean fireIceDownward(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, Vec3 muzzle,
			@Nullable Player trigger, boolean infinite, @Nullable IceSubBlock iceSubBlock) {
		Vec3 spawn = downwardProjectileSpawn(launcher, muzzle);
		double speed = extras.speed(BASE_SPEED);
		IceEntity ice = new IceEntity(FullFunnyModEntities.ICE.get(), spawn.x, spawn.y, spawn.z, level, null);
		ice.setNoGravity(true);
		ice.setDeltaMovement(0.0D, -speed, 0.0D);
		// 与水平/朝上同一条顺序：先写改装附魔，再清掉冰弹不该用的箭基础伤害。
		extras.applyTo(ice, level);
		configureLauncherIce(ice, launcher, trigger, extras, iceSubBlock);
		Vec3 direction = new Vec3(0.0D, -1.0D, 0.0D);
		markLaunched(launcher, ice, direction, speed, false, extras);
		if (!level.addFreshEntity(ice)) {
			// 「无限」时本来就没扣弹药，这里也不还（否则凭空多出物品）。
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire down: ice addFreshEntity 被取消，弹药已退回（launcher={}）",
					launcher.getId());
			return false;
		}
		level.levelEvent(1002, BlockPos.containing(spawn.x, spawn.y, spawn.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire down: launcher={} payload={} ice at=({}, {}, {}) muzzle=({}, {}, {}) speed={} 填装物={}",
				launcher.getId(), payload.getItem(), fmt(spawn.x), fmt(spawn.y), fmt(spawn.z),
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), fmt(speed),
				iceSubBlock != null ? iceSubBlock.stack().getItem() : "-");
		return true;
	}

	/**
	 * 朝下发射<b>普通 {@link ProjectileItem}</b>（箭 / 雪球 / 鸡蛋 / 喷溅药水 / 经验瓶 /
	 * 火焰弹 / 烟花…）：原版效果是弹射物，不能因为朝下就退化成 {@link ItemEntity}。
	 *
	 * <p>与朝下冰块一样，真正的出膛点通常在地面 / 发射器身位里，所以先用
	 * {@link #downwardProjectileSpawn(WhirlwindLauncherEntity, Vec3, Entity)} 按<b>这个弹射物
	 * 自己的碰撞箱</b>找空位，再写方向、速度与改装附魔。多重射击朝下仍然只出一发
	 * （围绕竖直轴旋转 (0,−1,0) 没有意义，多发只会重叠）；弹药也只扣 1 个。
	 *
	 * @return 是否成功生成（失败时按「无限」规则退回弹药）
	 */
	private static boolean fireProjectileDownward(ServerLevel level, WhirlwindLauncherEntity launcher,
			WhirlwindLauncherExtras.Snapshot extras, ItemStack payload, Vec3 muzzle,
			@Nullable Player trigger, boolean infinite) {
		Entity created = createProjectile(level, launcher, payload.copy(), Direction.DOWN, muzzle, trigger);
		if (!(created instanceof Projectile projectile)) {
			// ProjectileItem#asProjectile 的契约就是返回 Projectile；万一某个模组违反契约，
			// 不发射、原样退回弹药，避免凭空吞掉物品。
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire down: {} 没有返回 Projectile，弹药已退回（launcher={}）",
					payload.getItem(), launcher.getId());
			return false;
		}
		Vec3 spawn = downwardProjectileSpawn(launcher, muzzle, projectile);
		projectile.setPos(spawn.x, spawn.y, spawn.z);
		projectile.setOldPosAndRot();
		double speed = extras.speed(BASE_SPEED);
		projectile.setNoGravity(true);
		projectile.setDeltaMovement(0.0D, -speed, 0.0D);
		// 与水平 / 朝上同一条顺序：先写改装附魔，再写“由发射器匀速推进”的标记。
		extras.applyTo(projectile, level);
		Vec3 direction = new Vec3(0.0D, -1.0D, 0.0D);
		markLaunched(launcher, projectile, direction, speed, isTrailedArrow(projectile), extras);
		if (!level.addFreshEntity(projectile)) {
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire down: projectile addFreshEntity 被取消，弹药已退回（launcher={}）",
					launcher.getId());
			return false;
		}
		level.levelEvent(1002, BlockPos.containing(spawn.x, spawn.y, spawn.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire down: launcher={} payload={} projectile={} at=({}, {}, {}) muzzle=({}, {}, {}) speed={}",
				launcher.getId(), payload.getItem(), projectile.getType(),
				fmt(spawn.x), fmt(spawn.y), fmt(spawn.z),
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), speed);
		return true;
	}

	// ------------------------------------------------------------------
	// TNT
	// ------------------------------------------------------------------

	/** {@code PrimedTnt} 的碰撞箱是 0.98 × 0.98（见原版 {@code EntityType.TNT}）。 */
	private static final double TNT_HALF_WIDTH = 0.49D;
	private static final double TNT_HEIGHT = 0.98D;

	/** 原版 TNT 的默认引信：4 秒。 */
	private static final int TNT_FUSE_TICKS = 80;

	/**
	 * 朝下发射 TNT：生成一颗<b>已点燃</b>的 {@link PrimedTnt}，而不是 {@link ItemEntity}。
	 *
	 * <p>朝下时出膛点通常在地面 / 发射器自己的身位里，所以出生点由
	 * {@link #downwardTntSpawn} 找空位（正下方、身侧、最后顶面）。TNT 比冰弹和物品都宽，
	 * 不能用它们的 0.9 / 0.35 格间距；这里的间距按 0.98 格碰撞箱重新算过。
	 *
	 * <p>不把它标成「本模组匀速推进」：朝下这一档本来就是「从身侧/下方蹦出来」，
	 * 之后交给原版 TNT 的重力与引信即可；否则一颗 1.76 格/刻的 TNT 会直接钉进地面。
	 *
	 * @return 是否成功生成（失败时按「无限」规则退回弹药）
	 */
	private static boolean fireTntDownward(ServerLevel level, WhirlwindLauncherEntity launcher,
			ItemStack payload, Vec3 muzzle, @Nullable Player trigger, boolean infinite) {
		Vec3 spawn = downwardTntSpawn(launcher, muzzle);
		Player owner = trigger != null ? trigger : launcher.getOwner();
		PrimedTnt tnt = new PrimedTnt(level, spawn.x, spawn.y, spawn.z, owner);
		tnt.setFuse(TNT_FUSE_TICKS);
		// 只给一点水平随机初速，Y 交给重力：这样出生在正下方时不会往上顶进发射器，
		// 出生在身侧时也会自然落地后继续燃烧。
		tnt.setDeltaMovement(
				(level.getRandom().nextDouble() - 0.5D) * 0.1D,
				0.0D,
				(level.getRandom().nextDouble() - 0.5D) * 0.1D);
		if (!level.addFreshEntity(tnt)) {
			if (!infinite) {
				launcher.restoreAmmo(payload);
			}
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] fire down: TNT addFreshEntity 被取消，弹药已退回（launcher={}）",
					launcher.getId());
			return false;
		}
		level.playSound(null, spawn.x, spawn.y, spawn.z,
				SoundEvents.TNT_PRIMED, SoundSource.BLOCKS, 1.0F, 1.0F);
		level.levelEvent(1002, BlockPos.containing(spawn.x, spawn.y, spawn.z), 0);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] fire down: launcher={} payload={} primed_tnt at=({}, {}, {}) muzzle=({}, {}, {}) fuse={}",
				launcher.getId(), payload.getItem(), fmt(spawn.x), fmt(spawn.y), fmt(spawn.z),
				fmt(muzzle.x), fmt(muzzle.y), fmt(muzzle.z), TNT_FUSE_TICKS);
		return true;
	}

	/**
	 * 水平四向 / 朝上时创建已点燃的 TNT。方向和速度之后由
	 * {@link #fireProjectiles} 统一写成「朝向 × 巡航速度」，与其它弹射物一致。
	 */
	private static PrimedTnt createPrimedTnt(ServerLevel level, WhirlwindLauncherEntity launcher,
			Direction facing, Vec3 muzzle, @Nullable Player trigger) {
		Vec3 spawn = tntSpawnPosition(launcher, facing, muzzle);
		Player owner = trigger != null ? trigger : launcher.getOwner();
		PrimedTnt tnt = new PrimedTnt(level, spawn.x, spawn.y, spawn.z, owner);
		tnt.setFuse(TNT_FUSE_TICKS);
		return tnt;
	}

	/**
	 * TNT 的出生点：TNT 半宽 0.49、高 0.98，不能直接复用箭 / 冰弹的出膛点
	 * （那些实体小，出膛点只离开发射器碰撞箱 0.5 格；TNT 会有一大截还压在发射器身位里，
	 * 被 {@link WhirlwindLauncherZone#onEntityJoin} 取消掉）。
	 *
	 * <p>水平方向从碰撞箱面再往外让出「半宽 + 0.1」；朝上从顶面之上 0.1 格开始；
	 * 朝下走 {@link #downwardTntSpawn}。
	 */
	private static Vec3 tntSpawnPosition(WhirlwindLauncherEntity launcher, Direction facing, Vec3 muzzle) {
		if (facing == Direction.DOWN) {
			return downwardTntSpawn(launcher, muzzle);
		}
		AABB box = launcher.getBoundingBox();
		double centerX = box.getCenter().x;
		double centerZ = box.getCenter().z;
		if (facing == Direction.UP) {
			Vec3 above = new Vec3(centerX, box.maxY + 0.1D, centerZ);
			if (isFreeTntSpawn(launcher, above, false)) {
				return above;
			}
			// 头顶正上方被方块挡住时，再抬高一点；仍不行也至少让它出现在顶面之上。
			return above.add(0.0D, 0.25D, 0.0D);
		}
		double baseDistance = Math.max(box.getXsize(), box.getZsize()) * 0.5D
				+ TNT_HALF_WIDTH + 0.1D;
		double y = launcher.getY() + MUZZLE_Y + launcher.bobOffset();
		for (double extra = 0.0D; extra <= 0.75D; extra += 0.25D) {
			Vec3 candidate = new Vec3(
					centerX + facing.getStepX() * (baseDistance + extra),
					y,
					centerZ + facing.getStepZ() * (baseDistance + extra));
			if (isFreeTntSpawn(launcher, candidate, false)) {
				return candidate;
			}
		}
		// 水平方向被墙挡住时退回顶面，至少保证实体能生成；它会按水平方向飞出去。
		return new Vec3(centerX, box.maxY + 0.1D, centerZ);
	}

	/**
	 * 朝下 TNT 的出生点：先试正下方（悬空时可用），再试身侧（贴地时最常用），
	 * 最后退到顶面之上。
	 *
	 * <p>正下方从 {@code box.minY − (TNT_HEIGHT + 0.1)} 起试，保证 TNT 的顶面
	 * 完全离开发射器底部；身侧离中心至少「发射器半宽 + TNT 半宽 + 0.15」。
	 */
	private static Vec3 downwardTntSpawn(WhirlwindLauncherEntity launcher, Vec3 muzzle) {
		AABB box = launcher.getBoundingBox();
		double centerX = box.getCenter().x;
		double centerZ = box.getCenter().z;
		for (double distance = TNT_HEIGHT + 0.1D; distance <= 2.5D; distance += 0.25D) {
			Vec3 candidate = new Vec3(centerX, box.minY - distance, centerZ);
			if (isFreeTntSpawn(launcher, candidate, true)) {
				return candidate;
			}
		}
		double sideDistance = Math.max(box.getXsize(), box.getZsize()) * 0.5D
				+ TNT_HALF_WIDTH + 0.15D;
		double y = box.minY + box.getYsize() * 0.5D;
		for (Vec3 side : EJECT_SIDES) {
			Vec3 candidate = new Vec3(
					centerX + side.x * sideDistance, y, centerZ + side.z * sideDistance);
			if (isFreeTntSpawn(launcher, candidate, true)) {
				return candidate;
			}
		}
		return new Vec3(centerX, box.maxY + 0.1D, centerZ);
	}

	/** TNT 在这个位置生成时：不在方块里、不与发射器碰撞箱相交；朝下时还避开已有实体。 */
	private static boolean isFreeTntSpawn(WhirlwindLauncherEntity launcher, Vec3 pos, boolean avoidEntities) {
		AABB tntBox = new AABB(
				pos.x - TNT_HALF_WIDTH, pos.y, pos.z - TNT_HALF_WIDTH,
				pos.x + TNT_HALF_WIDTH, pos.y + TNT_HEIGHT, pos.z + TNT_HALF_WIDTH);
		if (tntBox.intersects(launcher.getBoundingBox())) {
			return false;
		}
		if (avoidEntities) {
			if (!launcher.level().getEntities((Entity) null, tntBox).isEmpty()) {
				return false;
			}
			// 服务端的 getEntities() 不含玩家（见 WhirlwindLauncherEntity 里的同类说明），单独查一遍。
			for (Player player : launcher.level().players()) {
				if (player.getBoundingBox().intersects(tntBox)) {
					return false;
				}
			}
		}
		return launcher.level().noBlockCollision(null, tntBox);
	}

	/** 冰弹碰撞箱的半宽 / 高度（{@code full_funny:ice} 是 0.3 × 0.3）。 */
	private static final double ICE_HALF_WIDTH = 0.15D;
	private static final double ICE_HEIGHT = 0.3D;

	/**
	 * 朝下冰弹的出生点：先试真正的出膛点（悬空时可用），再试正下方几个距离，
	 * 然后试身侧四个方向（贴地时最常用），最后退到顶面之上。
	 *
	 * <p>判据与 {@link #isFreeItemSpawn} 相同：<b>不在方块里</b>，且<b>不与发射器碰撞箱相交</b>
	 * （后者会被 {@link WhirlwindLauncherZone#onEntityJoin} 取消掉）。
	 */
	private static Vec3 downwardProjectileSpawn(WhirlwindLauncherEntity launcher, Vec3 muzzle) {
		if (isFreeProjectileSpawn(launcher, muzzle)) {
			return muzzle;
		}
		AABB box = launcher.getBoundingBox();
		double centerX = box.getCenter().x;
		double centerZ = box.getCenter().z;
		// 1) 正下方：从近到远，避免出生在地面里。
		for (double distance = 0.35D; distance <= 2.0D; distance += 0.25D) {
			Vec3 candidate = new Vec3(centerX, box.minY - distance, centerZ);
			if (isFreeProjectileSpawn(launcher, candidate)) {
				return candidate;
			}
		}
		// 2) 身侧：半身高最稳妥（脚底通常就是地面）。
		double y = box.minY + box.getYsize() * 0.5D;
		for (Vec3 side : EJECT_SIDES) {
			Vec3 candidate = new Vec3(centerX + side.x * 0.9D, y, centerZ + side.z * 0.9D);
			if (isFreeProjectileSpawn(launcher, candidate)) {
				return candidate;
			}
		}
		// 3) 兜底：顶面之上，至少保证实体能出现。
		return new Vec3(centerX, box.maxY + ICE_HEIGHT * 0.5D + 0.1D, centerZ);
	}

	/** 冰弹在这个位置生成时：既不在方块里、也不与发射器碰撞箱相交。 */
	private static boolean isFreeProjectileSpawn(WhirlwindLauncherEntity launcher, Vec3 pos) {
		AABB iceBox = new AABB(
				pos.x - ICE_HALF_WIDTH, pos.y, pos.z - ICE_HALF_WIDTH,
				pos.x + ICE_HALF_WIDTH, pos.y + ICE_HEIGHT, pos.z + ICE_HALF_WIDTH);
		if (iceBox.intersects(launcher.getBoundingBox())) {
			return false;
		}
		// 朝下贴地时最常用的是「身侧」出生点；如果那里正好站着触发玩家 / 生物，
		// 冰弹会一出生就命中它。先避开所有实体，让 downwardProjectileSpawn 换一侧。
		if (!launcher.level().getEntities((Entity) null, iceBox).isEmpty()) {
			return false;
		}
		return launcher.level().noBlockCollision(null, iceBox);
	}

	/**
	 * 朝下<b>普通弹射物</b>的出生点：按该弹射物自己的碰撞箱找空位。
	 *
	 * <p>不能复用冰弹的固定 0.3 格碰撞箱：箭是 0.5、药水/雪球更小、火焰弹/风弹又不同。
	 * 这里会先把实体临时摆到候选点、读取它真实的 {@link Entity#getBoundingBox()}，再判断：
	 * 不在方块里、不与发射器相交、也不和已有实体（含玩家）重叠。找不到时退到顶面之上。
	 */
	private static Vec3 downwardProjectileSpawn(WhirlwindLauncherEntity launcher, Vec3 muzzle, Entity projectile) {
		if (isFreeProjectileSpawn(launcher, projectile, muzzle)) {
			return muzzle;
		}
		AABB box = launcher.getBoundingBox();
		double centerX = box.getCenter().x;
		double centerZ = box.getCenter().z;
		// 1) 正下方：从近到远。大碰撞箱（箭）需要离得更远才不会与发射器/地面相交。
		for (double distance = 0.35D; distance <= 2.5D; distance += 0.25D) {
			Vec3 candidate = new Vec3(centerX, box.minY - distance, centerZ);
			if (isFreeProjectileSpawn(launcher, projectile, candidate)) {
				return candidate;
			}
		}
		// 2) 身侧：距离按实体半宽计算，至少 0.9 格，避免大弹射物压进发射器。
		double sideDistance = Math.max(0.9D, projectile.getBbWidth() * 0.5D + MUZZLE_CLEARANCE + 0.1D);
		double y = box.minY + box.getYsize() * 0.5D;
		for (Vec3 side : EJECT_SIDES) {
			Vec3 candidate = new Vec3(centerX + side.x * sideDistance, y, centerZ + side.z * sideDistance);
			if (isFreeProjectileSpawn(launcher, projectile, candidate)) {
				return candidate;
			}
		}
		// 3) 兜底：顶面之上，至少保证实体能出现。
		return new Vec3(centerX, box.maxY + projectile.getBbHeight() * 0.5D + 0.1D, centerZ);
	}

	/** 普通弹射物在这个位置生成时：不在方块里、不与发射器相交，也不与已有实体（含玩家）重叠。 */
	private static boolean isFreeProjectileSpawn(WhirlwindLauncherEntity launcher, Entity projectile, Vec3 pos) {
		projectile.setPos(pos.x, pos.y, pos.z);
		AABB projectileBox = projectile.getBoundingBox();
		if (projectileBox.intersects(launcher.getBoundingBox())) {
			return false;
		}
		if (!launcher.level().getEntities((Entity) null, projectileBox).isEmpty()) {
			return false;
		}
		// 服务端的 getEntities() 不含玩家（与 isFreeTntSpawn 的说明一致），单独查一遍。
		for (Player player : launcher.level().players()) {
			if (player.getBoundingBox().intersects(projectileBox)) {
				return false;
			}
		}
		return launcher.level().noBlockCollision(null, projectileBox);
	}

	/** 物品实体碰撞箱的半宽 / 高度（{@code ItemEntity} 是 0.25 × 0.25）。 */
	private static final double ITEM_HALF_WIDTH = 0.125D;
	private static final double ITEM_HEIGHT = 0.25D;

	/** 从「朝下的出膛点」往身侧找空位时试的四个水平方向（先 +X，顺序固定便于复现）。 */
	private static final Vec3[] EJECT_SIDES = {
			new Vec3(1.0D, 0.0D, 0.0D),
			new Vec3(-1.0D, 0.0D, 0.0D),
			new Vec3(0.0D, 0.0D, 1.0D),
			new Vec3(0.0D, 0.0D, -1.0D),
	};

	/**
	 * 朝下发射「物品」时的出生点。
	 *
	 * <p>出膛点（{@code box.minY − 0.5}）在发射器站在地上时位于地面方块内部，而且正下方
	 * 被发射器自己的碰撞箱压着 —— 物品既不能在方块里，也不能生成在发射器身位里
	 * （{@link WhirlwindLauncherZone#onEntityJoin} 会把那种生成取消掉）。所以：
	 * <ol>
	 *   <li>先试正下方出膛点（悬空时就是它）；</li>
	 *   <li>否则在身侧（{@link #EJECT_SIDES} 四个方向、离中心 0.9 格、半身高）找一个
	 *       「不在方块里、且不与发射器碰撞箱相交」的位置；</li>
	 *   <li>都不行就放在顶面之上（至少保证物品能出现，而不是凭空消失）。</li>
	 * </ol>
	 */
	private static Vec3 downwardEjectPosition(WhirlwindLauncherEntity launcher, Vec3 muzzle) {
		if (isFreeItemSpawn(launcher, muzzle)) {
			return muzzle;
		}
		AABB box = launcher.getBoundingBox();
		double centerX = box.getCenter().x;
		double centerZ = box.getCenter().z;
		double y = box.minY + box.getYsize() * 0.5D;
		for (Vec3 side : EJECT_SIDES) {
			Vec3 candidate = new Vec3(centerX + side.x * 0.9D, y, centerZ + side.z * 0.9D);
			if (isFreeItemSpawn(launcher, candidate)) {
				return candidate;
			}
		}
		return new Vec3(centerX, box.maxY + ITEM_HEIGHT * 0.5D, centerZ);
	}

	/** 物品在这个位置生成时：既不在方块里、也不与发射器碰撞箱相交（后者会被占位区保护取消）。 */
	private static boolean isFreeItemSpawn(WhirlwindLauncherEntity launcher, Vec3 pos) {
		AABB itemBox = new AABB(
				pos.x - ITEM_HALF_WIDTH, pos.y, pos.z - ITEM_HALF_WIDTH,
				pos.x + ITEM_HALF_WIDTH, pos.y + ITEM_HEIGHT, pos.z + ITEM_HALF_WIDTH);
		if (itemBox.intersects(launcher.getBoundingBox())) {
			return false;
		}
		return launcher.level().noBlockCollision(null, itemBox);
	}


	/**
	 * 按<b>原版发射器</b>的规则把物品变成实体（玩家选的「按原版发射器规则转换（推荐）」）：
	 *
	 * <ul>
	 *   <li><b>原版注册为 {@link ProjectileDispenseBehavior} 的 {@link ProjectileItem}</b>
	 *       （箭 / 药水箭 / 光灵箭 / 雪球 / 鸡蛋 / 喷溅药水 / 滞留药水 / 经验瓶 / 火焰弹 /
	 *       烟花 / 风弹 …）⇒ 走 {@link ProjectileItem#asProjectile}，与原版行为的效果一致。
	 *       再用 {@link ProjectileItem#shoot} 给一次出膛方向 —— <b>这一步只为定「头朝哪边」</b>，
	 *       出膛速度随后由 {@code fire()} 统一改写成巡航速度（不这样做的话，箭在第一刻会朝着
	 *       {@code (0,0,0)} 那个无意义的方向、也就是「没头」的姿态飞出去）；
	 *       <b>三叉戟例外</b>：它实现了 {@link ProjectileItem}，但原版没有注册发射器行为，
	 *       所以按原版「没有效果 ⇒ 发射物品」落到 {@link ItemEntity} 那一档；</li>
	 *   <li><b>冰块</b> ⇒ 生成本模组的 {@link IceEntity}（不是物品实体）。它和玩家手扔的冰块
	 *       是同一个实体，SubBlock 由改装槽填充（见 {@link #findIceSubBlock}）；</li>
	 *   <li><b>TNT</b> ⇒ 生成<b>已点燃</b>的 {@link PrimedTnt}（不是掉落物）。朝下时走
	 *       {@link #fireTntDownward}，也不会退化成 {@link ItemEntity}；</li>
	 *   <li><b>其余物品</b> ⇒ 和原版默认发射器行为一样生成一个 {@link ItemEntity}
	 *       （原版 {@code DefaultDispenseItemBehavior#spawnItem} 的同一个路子；只是随机初速度
	 *       被本类的匀速推进取代了）。拾取延迟用原版默认（10 刻），免得刚出膛就被自己捡回去。</li>
	 * </ul>
	 *
	 * <p><b>★ 本轮：这个方法只服务「水平四向 + 朝上」</b>。朝下（{@link Direction#DOWN}）的冰块
	 * 走 {@link #fireIceDownward}（出生点要避开地面，不能直接用 {@code minY − 0.5}），
	 * 风弹和其余物品走 {@link #fireDownward}；朝下的物品<b>不</b>套本类的匀速推进
	 * （理由见 {@link #fire} 的注释）。
	 */
	/**
	 * <b>方块弹药 = 真正的「方块实体」</b>（玩家本轮要求：「任意面发射方块物品时 发射相应的方块实体」）。
	 *
	 * <p>以前方块物品被当成 {@link ItemEntity} 飞出去，落地只是掉一个方块物品；
	 * 现在生成 {@link FallingBlockEntity}，落地面会<b>直接变回方块</b>，
	 * 观感与原版沙子 / 铁砧下落完全一致。
	 *
	 * <p>为什么用 NBT 建而不是 {@code FallingBlockEntity#fall}：那个工厂会把
	 * 指定坐标的方块<b>设成空气</b>（它假设自己是从世界里挖出来的），
	 * 而这里的方块来自弹药槽，世界里根本没有对应方块。
	 *
	 * @return {@code null} = 这个方块类型建不出来（调用方退回物品实体）
	 */
	@Nullable
	private static FallingBlockEntity createFallingBlock(ServerLevel level, BlockState state, Vec3 pos) {
		CompoundTag tag = new CompoundTag();
		tag.putString("id", "minecraft:falling_block");
		tag.put("BlockState", NbtUtils.writeBlockState(state));
		// Time 必须 > 0：原版在 Time == 0 时会走「刚生成」的分支，某些版本会直接消失。
		tag.putInt("Time", 1);
		// ★ 本轮修复：<b>CancelDrop 必须写进「建实体用的 tag」里</b>。
		//   {@code EntityType.create(tag, level)} 在调用那一刻就把 tag 读完了
		//   （{@code readAdditionalSaveData}），之后再往这个 tag 里塞键，实体收不到 ——
		//   原来那行写在 create 之后，等于<b>从来没生效过</b>。
		//   没生效的后果：原版落地分支照样自己放方块、放不下就 discard，
		//   然后本类的 {@link #settleFallingBlock} 又在上一格补一块 —— 同一发弹药掉出两块。
		// ★ 本轮：<b>把原版「自己放方块」这一步彻底关掉</b>（NBT 的 CancelDrop）。
		//
		// 原版落地分支做两件事之一：放置、或者 discard() 什么也不留。而它判断「落点能不能放」
		// 用的是<b>脚底那一格</b>，浮点误差会把落点算进下面那块实心方块里；更麻烦的是
		// 「它已经放好了」和「落点被占、方块被丢掉」这两种结果，从方块层面<b>完全分不出来</b>
		// （都是同一格、同一种方块）—— 于是「打一块泥土落在泥土地上」就会被误判成
		// 「原版已经放好了」，结算代码直接返回，那一块泥土凭空消失。
		//
		// 关掉之后原版落地只 discard、不写世界，放置权归本类的 {@link #settleFallingBlock} 独占：
		// 放得下就放，放不下就掉一个物品，绝不会既没放下、也没掉出来。
		tag.putBoolean("CancelDrop", true);
		// 26.1.2：{@code EntityType#create(CompoundTag, Level)} 改成
		// {@code create(ValueInput, Level, EntitySpawnReason)}；语义仍是「按 id 建实体 + load(tag)」，
		// 所以 CancelDrop 依旧必须在调用<b>之前</b>写进 tag（见上一条注释）。
		Entity created = EntityType.create(
				TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag),
				level, EntitySpawnReason.LOAD).orElse(null);
		if (!(created instanceof FallingBlockEntity falling)) {
			return null;
		}
		falling.setPos(pos.x, pos.y, pos.z);
		// 落地变不回方块时也别额外掉物品：弹药已经消耗掉了。
		falling.dropItem = false;
		// ★ 本单：标记「这是发射器打出去的方块弹药」—— 沿途破坏 / 硬度伤害 / 命中反弹
		//   全都靠它认，朝下发射（没有 LAUNCHED_TAG）的那一档也认得出来。
		falling.getPersistentData().putBoolean(KEY_BLOCK_AMMO, true);
		return falling;
	}

	private static Entity createProjectile(ServerLevel level, WhirlwindLauncherEntity launcher,
			ItemStack payload, Direction facing, Vec3 muzzle, @Nullable Player trigger) {
		Item item = payload.getItem();
		if (item == Items.TNT) {
			// TNT 比箭 / 冰弹宽得多，出生点要单独避开发射器身位；之后同样按「朝向 × 巡航速度」飞。
			return createPrimedTnt(level, launcher, facing, muzzle, trigger);
		}
		if (item == Items.ICE) {
			// 冰弹的伤害 / 填装物 / 主人之后由 configureLauncherIce 补；
			// 这里只负责在出膛点生成实体，方向与速度由 fireProjectiles 统一写。
			return new IceEntity(FullFunnyModEntities.ICE.get(), muzzle.x, muzzle.y, muzzle.z, level, null);
		}
		if (item == Items.ENDER_PEARL) {
			// EnderpearlItem 不是 ProjectileItem，原版也没有发射器弹射物行为；
			// 这里显式造一颗无主 ThrownEnderpearl，命中时由本类把发射器传过去。
			ThrownEnderpearl pearl = new ThrownEnderpearl(
					net.minecraft.world.entity.EntityType.ENDER_PEARL, level);
			pearl.setPos(muzzle.x, muzzle.y, muzzle.z);
			pearl.setItem(payload.copy());
			return pearl;
		}
		if (item instanceof ProjectileItem projectileItem && hasProjectileDispenseBehavior(item)) {
			Projectile projectile = projectileItem.asProjectile(level, muzzle, payload, facing);
			projectileItem.shoot(projectile, facing.getStepX(), facing.getStepY(), facing.getStepZ(),
					(float) VANILLA_DISPENSER_POWER, 0.0F);
			return projectile;
		}
		if (item instanceof BlockItem blockItem) {
			// ★ 本轮：方块弹药 → 真正的方块实体（TNT / 冰块在上面已经各自分流走了）。
			FallingBlockEntity falling = createFallingBlock(level, blockItem.getBlock().defaultBlockState(), muzzle);
			if (falling != null) {
				return falling;
			}
		}
		ItemEntity itemEntity = new ItemEntity(level, muzzle.x, muzzle.y, muzzle.z, payload);
		itemEntity.setDefaultPickUpDelay();
		return itemEntity;
	}

	/**
	 * 出膛点：<b>从实体碰撞箱朝面外量 {@link #MUZZLE_CLEARANCE}</b>。
	 *
	 * <h3>为什么不是「实体中心 + 固定距离」</h3>
	 * 本实体<b>会跟着玩家走</b>，跟随时它的位置是连续插值的（可能停在两格之间，离格中心
	 * 最多偏半格）。用「中心 + 固定 0.85」的话，偏出去的那几刻会让弹射物的碰撞箱又和它自己的
	 * 碰撞箱相交 ⇒ 生成被占位区保护取消（弹药虽然会退回，但这一次发射就白费了）。
	 * 从<b>碰撞箱面</b>往外量就与「它现在在哪」无关：无论对齐与否，弹射物都生不出一丝重叠。
	 *
	 * <p>三个轴向各自取：水平面用 {@code maxX/minX/maxZ/minZ}，竖直向用
	 * {@code maxY/minY}（碰撞箱高 1.375，向上发射要从头顶之上、向下要从脚底之下出去）。
	 * 水平朝向时 y 取 {@link #MUZZLE_Y}（= 实体 y + 1）<b>再加上本体的浮动量</b>
	 * {@link WhirlwindLauncherEntity#bobOffset()} —— 玩家要求「出膛点跟着模型上下浮」；
	 * 竖直两向的 y 由碰撞箱面决定（再叠浮动会落进自己身位里，被占位保护取消）。
	 */
	/**
	 * 出膛点（炮口）。<b>★ 本轮改为 public</b>：客户端瞄准（
	 * {@code WhirlwindLauncherEntity#aimDirection}）要从同一个炮口指向落点，
	 * 本体微调的方向才和弹药真实弹道一致。
	 */
	public static Vec3 muzzlePosition(WhirlwindLauncherEntity launcher, Direction facing) {
		AABB box = launcher.getBoundingBox();
		double x = launcher.getX();
		double y = launcher.getY() + MUZZLE_Y + launcher.bobOffset();
		double z = launcher.getZ();
		switch (facing.getAxis()) {
			case X:
				x = facing.getStepX() > 0 ? box.maxX + MUZZLE_CLEARANCE : box.minX - MUZZLE_CLEARANCE;
				break;
			case Z:
				z = facing.getStepZ() > 0 ? box.maxZ + MUZZLE_CLEARANCE : box.minZ - MUZZLE_CLEARANCE;
				break;
			case Y:
				y = facing.getStepY() > 0 ? box.maxY + MUZZLE_CLEARANCE : box.minY - MUZZLE_CLEARANCE;
				break;
		}
		return new Vec3(x, y, z);
	}

	/** 只有箭（普通箭 / 光灵箭；药水箭也是 {@link Arrow}）才拖尾，见类注释。 */
	private static boolean isTrailedArrow(Entity projectile) {
		return projectile instanceof Arrow || projectile instanceof SpectralArrow;
	}

	/**
	 * 把「正在被本发射器推进（匀速 + 无重力）」这件事写到实体上（见类注释）。
	 *
	 * <p><b>★ 本单</b>：速度不再是固定的 {@link #BASE_SPEED}，而是<b>这一发出膛时的真实速度</b>
	 * （弓 / 弩当改装物时会高得多），方向也不再是「朝向的整数步长」而是真正算出来的方向
	 * （多重射击每一发都不同）。两者都写进 {@link #LAUNCH_DATA}，
	 * {@link #onEntityTick} 每刻就照着它们重写速度 —— 于是「匀速」这一条对弓弩也成立。
	 *
	 * @param direction 归一化后的出膛方向
	 * @param speed     出膛速度（格/刻）
	 * @param extras    改装物快照（只有「命中那一刻才结算」的几个等级会写进去）
	 */
	private static void markLaunched(WhirlwindLauncherEntity launcher, Entity projectile, Vec3 direction, double speed, boolean trail,
			WhirlwindLauncherExtras.Snapshot extras) {
		// ★ 本单：<b>取消发射时的活塞音效</b>（玩家要求）。
		//   原来这里 {@code playSound(PISTON_EXTEND)}，每发都「哐」一声；
		//   现在发射只留 {@code levelEvent(1002)}（原版发射器的发射声），
		//   活塞声连同 {@code Level} 局部变量一起删掉。
		// 玩家要求「发射的实体无视重力」：这里再压一次（fire() 里已经设过），
		// 保证「标记」与「状态」永远同生同灭 —— 之后每刻还会在 onEntityTick 里重申。
		projectile.setNoGravity(true);
		projectile.addTag(LAUNCHED_TAG);
		CompoundTag boost = new CompoundTag();
		boost.putDouble(KEY_DX, direction.x);
		boost.putDouble(KEY_DY, direction.y);
		boost.putDouble(KEY_DZ, direction.z);
		// 出膛那一刻的速度（本刻真正飞出去的距离）就是巡航速度：
		// 上一版这里是 0.0（从静止起步），本单取消加速后必须与 fire() 写进去的一致。
		boost.putDouble(KEY_SPEED, speed);
		boost.putInt(KEY_TICKS, 0);
		boost.putBoolean(KEY_TRAIL, trail);
		// ★ 本单：击退 / 特攻 / 引雷要等命中才结算，先把等级留在发射数据里（见 onProjectileImpact）。
		extras.writeLaunchData(boost);
		projectile.getPersistentData().put(LAUNCH_DATA, boost);
		if (extras.hasSupernovaHammer()) {
			projectile.addTag(SUPERNOVA_HAMMER_TAG);
			projectile.getPersistentData().putInt(SUPERNOVA_BLURRY_KEY, extras.blurryLevel());
		}
		if (projectile instanceof ThrownEnderpearl) {
			projectile.addTag(ENDER_PEARL_AMMO_TAG);
			CompoundTag data = projectile.getPersistentData();
			data.putInt(ENDER_PEARL_LAUNCHER_ID, launcher.getId());
			data.putDouble(ENDER_PEARL_START_X, projectile.getX());
			data.putDouble(ENDER_PEARL_START_Y, projectile.getY());
			data.putDouble(ENDER_PEARL_START_Z, projectile.getZ());
			data.putBoolean(ENDER_PEARL_RETURNABLE, !extras.infinite());
		}
		// ★ 打火石：出膛即点燃（生物 8 秒 / 物品实体带抗烧 / 弹射物带火）。
		applyFlintAndSteel(projectile, extras);
		// ★ 回响碎片：记下「发射位置 + 发射者」，命中 / 被捡走时沿这条线补一道音爆。
		if (projectile instanceof ItemEntity itemEntity && itemEntity.getItem().is(Items.ECHO_SHARD)) {
			markEchoAmmo(projectile, launcher);
		}
	}

	/**
	 * 给回响碎片弹药打标记并记下音爆的起点。
	 *
	 * <p>起点用<b>发射器本身</b>（脚下往上 1 格）而不是「落点上空 5 格」的生成点：
	 * 玩家看到的「从哪打出来的」是发射器，不是那颗凭空出现在高空的碎片。
	 * 发射者（绑定者）也一起存下来 —— 音爆声落在谁身上由它决定，没有绑定者就落在发射器上。
	 */
	private static void markEchoAmmo(Entity projectile, WhirlwindLauncherEntity launcher) {
		projectile.addTag(ECHO_AMMO_TAG);
		CompoundTag echo = new CompoundTag();
		echo.putDouble(ECHO_FROM_X, launcher.getX());
		echo.putDouble(ECHO_FROM_Y, launcher.getY() + 1.0D);
		echo.putDouble(ECHO_FROM_Z, launcher.getZ());
		UUID owner = launcher.getOwnerUUID();
		echo.putString(ECHO_SHOOTER, owner == null ? "" : owner.toString());
		projectile.getPersistentData().put(ECHO_DATA, echo);
	}

	/** 这个结束原因算不算「击中了东西」：只有撞方块 / 落地 / 卡住才补音爆，被移除 / 超时不补。 */
	private static boolean isEchoImpactReason(String reason) {
		return "horizontalCollision".equals(reason)
				|| "verticalCollision".equals(reason)
				|| "stopped".equals(reason);
	}

	/**
	 * 回响碎片触发：在「发射位置 → 当前触发位置」之间画一道音爆。
	 *
	 * <p>触发点有两处：{@link #endBoost} 里的撞击（撞方块 / 落地 / 卡住），
	 * 以及 {@link #onEchoAmmoPickup} 里的玩家拾取。标记与数据都只消费一次，
	 * 所以同一颗碎片不会「先落地补一道、再被捡起来又补一道」。
	 */
	private static void triggerEchoBeam(ServerLevel level, Entity ammo) {
		if (!ammo.entityTags().contains(ECHO_AMMO_TAG)) {
			return;
		}
		ammo.removeTag(ECHO_AMMO_TAG);
		CompoundTag echo = ammo.getPersistentData().getCompoundOrEmpty(ECHO_DATA);
		ammo.getPersistentData().remove(ECHO_DATA);
		if (echo.isEmpty()) {
			return;
		}
		Vec3 from = new Vec3(echo.getDoubleOr(ECHO_FROM_X, 0.0D), echo.getDoubleOr(ECHO_FROM_Y, 0.0D),
				echo.getDoubleOr(ECHO_FROM_Z, 0.0D));
		Vec3 to = new Vec3(ammo.getX(), ammo.getY() + ammo.getBbHeight() * 0.5D, ammo.getZ());
		Entity shooter = null;
		String uuidText = echo.getStringOr(ECHO_SHOOTER, "");
		if (!uuidText.isEmpty()) {
			try {
				shooter = level.getEntity(UUID.fromString(uuidText));
			} catch (IllegalArgumentException malformed) {
				shooter = null;
			}
		}
		sonicBeam(level, from, to, shooter);
	}

	/**
	 * 画一条音爆：沿途每格一颗 {@code SONIC_BOOM}，声音落在<b>发射者</b>身上
	 * （没有绑定者就落在发射位置，也就是发射器）。
	 *
	 * <p>长度上限 {@link #ECHO_BEAM_MAX_LENGTH}：朝上打击的发射点可能离落点几百格，
	 * 全画出来既看不见也白费带宽；超过上限只画前面这段，看起来仍然是「从发射器一路劈过去」。
	 */
	private static void sonicBeam(ServerLevel level, Vec3 from, Vec3 to, @Nullable Entity shooter) {
		Vec3 delta = to.subtract(from);
		double distance = delta.length();
		if (distance < 0.1D) {
			return;
		}
		double drawLength = Math.min(distance, ECHO_BEAM_MAX_LENGTH);
		Vec3 direction = delta.scale(1.0D / distance);
		int steps = Math.max(1, (int) Math.ceil(drawLength));
		for (int i = 0; i <= steps; i++) {
			Vec3 point = from.add(direction.scale(drawLength * i / steps));
			level.sendParticles(ParticleTypes.SONIC_BOOM, point.x, point.y, point.z, 1,
					0.0D, 0.0D, 0.0D, 0.0D);
		}
		Vec3 soundAt = shooter != null ? shooter.position() : from;
		level.playSound(null, soundAt.x, soundAt.y, soundAt.z, SoundEvents.WARDEN_SONIC_BOOM,
				SoundSource.PLAYERS, 3.0F, 1.0F);
		FullFunnyMod.LOGGER.debug(
				"[whirlwind_launcher] echo beam: from=({}, {}, {}) to=({}, {}, {}) length={} shooter={}",
				fmt(from.x), fmt(from.y), fmt(from.z), fmt(to.x), fmt(to.y), fmt(to.z),
				fmt(drawLength), shooter == null ? "launcher" : shooter.getId());
	}

	/** 回响碎片被玩家拾取：从发射位置到拾取位置补一道音爆（与撞地共用同一个消费点）。 */
	@SubscribeEvent
	public static void onEchoAmmoPickup(ItemEntityPickupEvent.Post event) {
		ItemEntity item = event.getItemEntity();
		if (!item.entityTags().contains(ECHO_AMMO_TAG)) {
			return;
		}
		if (!(item.level() instanceof ServerLevel level)) {
			return;
		}
		triggerEchoBeam(level, item);
	}

	// ------------------------------------------------------------------
	// 每刻推进
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本单：直线追踪弹的推进放在「实体自己tick之前」</b>
	 * （{@code EntityTickEvent.Pre}，只处理朝上发射的追踪弹，玩家弹体除外）。
	 *
	 * <p>为什么非得是 Pre：原版 {@code AbstractArrow#tick} 会<b>先</b>沿本刻速度
	 * {@code level.clip} 一次，撞到树叶这类方块就把 {@code inGround} 置上、速度清零；
	 * 等 Post 里再去撞碎方块，箭已经冻住了 —— 而且 {@code shouldFall()} 要求站位
	 * 0.06 格内没有碰撞才肯解冻，箭贴在方块脸上永远解不开，玩家看到的就是
	 * 「箭扎在树叶上，树叶一点事没有」。Pre 里先把本刻要走的那一段清干净，
	 * 原版移动时就无墙可撞，箭自然继续飞。
	 *
	 * <p>玩家弹体不在这里处理：服务端拿到的是客户端上报的位置（晚 1~2 刻），
	 * 提前 {@code setPos} 会被下一包移动数据拽回去（见 {@link #steerStraightShot}）。
	 * 捕获生物（{@link LivingEntity} 弹药）也不在这里：它自己的 {@code aiStep} 会重写
	 * {@code deltaMovement}，提前写速度会被它自己的 AI 覆盖，仍留在 Post 里推。
	 *
	 * <p>★ 本单例外：{@link #PHASE_BALLISTIC_REAL}（真·物理抛物线）在<b>任何</b>实体上都
	 * 走这里的 {@link #realBallisticPre} —— 包括生物与玩家。它们各自的「每刻重申速度」
	 * 必须抢在自己的 {@code tick()} 之前写进去，见那个方法的注释。
	 */
	@SubscribeEvent
	public static void onEntityTickPre(EntityTickEvent.Pre event) {
		Entity entity = event.getEntity();
		if (!(entity.level() instanceof ServerLevel level)) {
			return;
		}
		// ★ 本单：方块弹药<b>不再破坏方块</b>（玩家要求「取消方块破坏方块的能力」）——
		//   原来挂在这里的「刻前一路往下挖」（preTickBlockAmmo）整段删掉了。
		//   现在它和普通方块实体一样，撞上什么就落在那上面，由 tickBlockAmmo 的
		//   removed 分支 / settleFallingBlock 放回世界变回方块。
		if (!entity.entityTags().contains(LAUNCHED_TAG)) {
			return;
		}
		CompoundTag boost = entity.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		if (boost.isEmpty()) {
			return;
		}
		// ★ 本单：真·物理抛射（PHASE_BALLISTIC_REAL）—— 任何实体（含生物弹药）每刻只做
		//   「记录上一刻位置 + 锁定生物时重新算朝目标的初速度」，<b>不 setPos、不抢重力</b>，
		//   位移完全交给原版物理。这正是玩家要的「弹射物被抛出去、受重力、不在落点瞬移」。
		if (boost.getIntOr(LOB_PHASE, 0) == PHASE_BALLISTIC_REAL) {
			realBallisticPre(entity, boost);
			return;
		}
		// 其余脚本式弹道（竖井 / 直线 / 旧抛物线）只驱动非玩家、非生物的弹体；
		// 玩家与生物弹药由各自的路径（teleportTo / 此处跳过）处理。
		if (entity instanceof ServerPlayer || entity instanceof LivingEntity) {
			return;
		}
		if (!isLobShot(boost)) {
			return;
		}
		steerLobShot(level, entity, boost, boost.getIntOr(KEY_TICKS, 0));
	}

	/**
	 * 每刻推进所有「正在被本发射器推进」的实体（<b>匀速</b> + 无重力）。
	 *
	 * <p>时序（{@code EntityTickEvent.Post} = 实体自己那一整轮 {@code tick()} 之后）：
	 * <pre>
	 *   本刻：实体用「上一刻写进去的速度」完成了 move()（撞没撞、走了多远都已经定了）
	 *     ↓ 本方法
	 *   把同一个速度再写回 deltaMovement（下一刻照旧，即「恒速」）
	 *     ↓ 同时
	 *   沿「本刻真正走过的那一段」喷拖尾粒子
	 * </pre>
	 * <b>★ 本单取消加速</b>：速度恒为 {@link #BASE_SPEED}，不再有 {@code v_n = min(n·a, vmax)}。
	 * 出膛那一刻由 {@code fire()} 直接给到巡航速度（见 {@link #markLaunched}）。
	 */
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		Entity entity = event.getEntity();
		if (!(entity.level() instanceof ServerLevel level)) {
			return;
		}
		// ★ 方块弹药（本类造的 {@link FallingBlockEntity}）：沿途破坏 / 硬度伤害 / 命中反弹。
		//   必须放在 {@link #LAUNCHED_TAG} 初筛<b>之前</b> —— 朝下发射的方块没有那个 tag
		//   （它走原版自由落体），但同样要「砸到生物有伤害」。
		if (entity instanceof FallingBlockEntity fallingBlock) {
			tickBlockAmmo(level, fallingBlock);
		}
		// ★ 打火石点着的物品实体：火灭之后把「抗烧」恢复，别让物品永久无敌。
		//   这一段必须在 LAUNCHED_TAG 初筛之前：朝下的普通物品不走匀速推进，没有那个 tag。
		if (entity instanceof ItemEntity fireproofItem
				&& entity.entityTags().contains(FLINT_FIREPROOF_TAG)
				&& fireproofItem.getRemainingFireTicks() <= 0) {
			fireproofItem.setInvulnerable(false);
			entity.removeTag(FLINT_FIREPROOF_TAG);
		}
		// ★ 落地摆正箭矢（一次性，见 {@link #KEY_LANDED_POSE}）：必须在这一刻写，
		//   早一刻会被原版 {@code AbstractArrow#tick} 的 {@code lerpRotation} 改回去。
		//   连 {@code xRotO}（上一刻朝向）一起改：{@code AbstractArrow#tick} 的
		//   {@code lerpRotation(this.xRotO, 目标)} 以它为起点，只改 {@code xRot} 的话
		//   下一刻又会被拉回「抬头」（箭矢的 xRotO 全程停在发射那一颗的值上，不再刷新）。
		if (entity instanceof AbstractArrow landedArrow
				&& landedArrow.getPersistentData().getBooleanOr(KEY_LANDED_POSE, false)) {
			landedArrow.getPersistentData().remove(KEY_LANDED_POSE);
			landedArrow.setXRot(LANDED_ARROW_XROT);
			landedArrow.xRotO = LANDED_ARROW_XROT;
		}
		// 初筛：普通实体身上没有这个 tag，这里就返回了（零分配，见类注释）。
		if (!entity.entityTags().contains(LAUNCHED_TAG)) {
			return;
		}
		CompoundTag boost = entity.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		if (entity.isRemoved() || boost.isEmpty()) {
			endBoost(entity, entity.isRemoved() ? "removed" : "no-launch-data");
			return;
		}
		// ★ 本单：<b>真·物理抛射先走</b>（{@link #PHASE_BALLISTIC_REAL}）。
		//   它的位移完全由原版物理接管，下面那几条「恒速推进 / 碰撞旗标 / isInWall 总闸」
		//   一条都不适用。最要紧的是必须排在 {@code isInWall} 总闸<b>之前</b>：
		//   弹药是贴着炮口生成的，出膛第一刻往往还嵌在发射器自己那一格的碰撞箱里，
		//   总闸会把它当场判成「撞上方块」—— TNT 在炮口原地爆炸、其它弹体就地消失，
		//   这正是玩家看到的「弹药在空中命中、爆炸、然后被卸载」。
		if (boost.getIntOr(LOB_PHASE, 0) == PHASE_BALLISTIC_REAL) {
			realBallisticPost(level, entity, boost);
			return;
		}
		// ★ 本单：<b>第一次碰到方块就彻底收尾 —— 此后一颗粒子都不再生成。</b>
		//   检索各阶段本来都有自己的「撞方块」判据（rise/descend/直线的 stopped），
		//   但那些都是「沿本阶段路径」的判断：弹药斜着擦进墙角、从方块边缘挤过去、
		//   或平移段从方块侧面蹭进去时，没有任何一条会接住它 —— 而拖尾在下面还会
		//   按上一刻的位移继续铺，玩家看到的就是「已经扎进方块了还在往外冒粒子」。
		//   这里补一道最便宜的 AABB 总闸：真的嵌进方块 ⇒ 当场 endBoost
		//   （清 LAUNCH_DATA / LAUNCHED_TAG，本刻的拖尾与之后所有粒子都发不出来）。
		//   生物弹药与玩家除外：它们体积大、又自己走路，贴着方块擦过不该算命中。
		if (!(entity instanceof LivingEntity) && entity.isInWall()) {
			// ★ 本轮：非箭弹体（TNT / 药水 / 珍珠…）首次碰到方块 ⇒ 当场生效（TNT 立刻爆炸）。
			if (!(entity instanceof AbstractArrow)) {
				triggerProjectileContact(entity, Vec3.ZERO);
			}
			endBoost(entity, "hit-block");
			return;
		}
		// ★ 本单：玩家弹体 —— 落地 / 死亡就收尾（玩家的 {@code horizontalCollision} 等碰撞旗标
		//   在服务端不成立，不能用下面那两条判据；{@code onGround} 是客户端每包报上来的，可信）。
		if (entity instanceof ServerPlayer playerProjectile) {
			// 飞行期间不要攒摔落距离：被自己打出去、落地再吃一次摔落伤害说不过去。
			playerProjectile.fallDistance = 0.0F;
			if (playerProjectile.isDeadOrDying() || !playerProjectile.isAlive()) {
				endBoost(entity, "player-gone");
				return;
			}
			// ★ 本轮：落地判定交给 {@link #fallPhase}（自己算 Y，到落点顶面才收尾）。
			//   不能再靠 {@code onGround} —— 检索阶段每刻 {@code teleportTo} 到空中，
			//   客户端上报的 onGround 会滞后一两刻，会把这一发在半路误判成「已落地」。
		}
		// 玩家要求「发射的实体无视重力」：<b>每刻重申</b>。
		// 为什么不能只在 fire() 里设一次：推进要持续整段飞行，期间任何一条原版 / 其它模组
		// 路径（落地缓冲、被水冲、被爆炸改状态、读档…）都可能把 noGravity 改回 false，
		// 那一刻起弹射物就会开始下坠 —— 而玩家看到的正是「飞一半掉下去」。
		// 这里只在真的被改掉时才 set（isNoGravity 读的是同步字段，同值 set 不发包）。
		if (!entity.isNoGravity()) {
			entity.setNoGravity(true);
		}
		// 本刻 move() 用的就是上一刻写进去的那个速度（也是本刻真正走过的距离）。
		double travelled = boost.getDoubleOr(KEY_SPEED, 0.0D);
		Vec3 direction = new Vec3(boost.getDoubleOr(KEY_DX, 0.0D), boost.getDoubleOr(KEY_DY, 0.0D), boost.getDoubleOr(KEY_DZ, 0.0D));
		// ★ 水桶 / 岩浆桶：先用本刻实际走过的线段判断有没有撞到方块。
		//   命中就当场执行原版桶效果并移除物品实体；命中不了才继续按普通推进逻辑走，
		//   这样既不会在出膛口提前倒水，也不会让桶穿过方块后才在下一 tick 掉成物品。
		if (entity instanceof ItemEntity itemEntity && isFluidBucket(itemEntity.getItem())) {
			BlockHitResult bucketHit = findBucketImpact(level, itemEntity, direction);
			if (bucketHit != null && emptyBucketOnImpact(level, itemEntity, bucketHit)) {
				return;
			}
		}
		int ticks = boost.getIntOr(KEY_TICKS, 0) + 1;
		boolean lob = isLobShot(boost);
		// ★ 本单（玩家要求「第一次命中方块后不再生成粒子」）：
		//   <b>先判命中，再铺拖尾</b>。
		//   原来的顺序是先按「上一刻走过多远」铺一截雾、再判这一轮有没有撞墙，
		//   于是命中的那一颗弹药还会往墙里 / 墙外多撒一截 —— 看上去就是「已经碰到方块了还在冒」。
		//   挪到前面之后，撞上那一刻直接 endBoost 返回，一粒都不发。
		//
		//   判据（非朝上的恒速推进）：
		//   ① 碰撞旗标 —— Entity#move() 撞上时置的（雪球 / 鸡蛋 / 掉落物走这条）；
		//   ② 「这一轮 tick 里它到底动没动」—— <b>箭必须靠这条</b>：
		//      AbstractArrow#tick 的位移是 this.setPos(x + dx, y + dy, z + dz)，从不调用 move()，
		//      所以箭插进方块时 horizontalCollision / verticalCollision 永远是 false。
		//      Entity#xo/yo/zo 是 ServerLevel#tickNonPassenger 在 tick() 之前记下的旧坐标，
		//      而我们每刻写进去的速度恒为 BASE_SPEED，所以「三个坐标全都没变」= 被方块卡住了。
		//      （第 1 刻不判：刚出膛那一轮坐标记录可能还没刷新，从第 2 刻起判就够。）
		//   朝上发射的检索弹不在这里判：它的位移由状态机每刻 setPos 接管，
		//   有没有撞上方块由 risePhase / descendPhase / isInWall 总闸负责。
		boolean stopped = !lob && ticks > 1
				&& entity.getX() == entity.xo && entity.getY() == entity.yo && entity.getZ() == entity.zo;
		if (!lob && (entity.horizontalCollision || entity.verticalCollision || stopped)) {
			// ★ 本轮：首次碰到方块 / 生物就当场生效（TNT 立刻爆炸、药水立刻破瓶）。
			if (!(entity instanceof AbstractArrow)) {
				triggerProjectileContact(entity, Vec3.ZERO);
			}
			endBoost(entity, entity.horizontalCollision ? "horizontalCollision"
					: entity.verticalCollision ? "verticalCollision" : "stopped");
			return;
		}
		// ★ 本单：抛物线阶段（{@link #PHASE_BALLISTIC}）的拖尾由 {@link #ballisticPhase}
		//   在位移之后「沿本刻真实线段」自己铺（见 {@link #emitSegmentTrail}）——
		//   这里必须跳过，否则会多画一条按「上一刻旧方向」走的假拖尾，正是玩家看到的
		//   「粒子和弹射物各走各的」。其余脚本阶段（竖井上升 / 平移 / 下落…）仍用这里的通用拖尾。
		if (boost.getIntOr(LOB_PHASE, 0) != PHASE_BALLISTIC
				&& boost.getBooleanOr(KEY_TRAIL, false) && travelled > 0.0D) {
			if (boost.getBooleanOr(KEY_CLOUD_TRAIL, false)) {
				emitCloudTrail(level, entity, direction, travelled,
						lob ? SCAN_TRAIL_MAX_PARTICLES : TRAIL_MAX_PARTICLES);
			} else {
				emitTrail(level, entity, direction, travelled);
			}
		}
		// 可选自动收尾：目前只有「朝上挖穿的演示弹」写这个键；普通弹药 / 捕获生物
		// 都没有时间上限，推进只由撞墙 / 落地 / 停住结束。
		if (boost.contains(KEY_MAX_TICKS) && ticks >= boost.getIntOr(KEY_MAX_TICKS, 0)) {
			endBoost(entity, "max-ticks");
			return;
		}
		// ★ 本单：直线追踪弹（朝上发射）—— 方向 / 速度每刻朝目标重算，
		// 沿途破坏力够的方块直接撞碎；「首次命中」（砸不动 / 抵达 / 撞实体）在
		// steerStraightShot / endBoost 里收尾。下面恒速推进的代码它不走。
		//
		// ★ 本单修复：<b>箭 / 物品弹体的推进已经挪到 EntityTickEvent.Pre 里做完了</b>
		//   （见 {@link #onEntityTickPre}）。顺序必须是「先清路，再让原版 AbstractArrow#tick
		//   自己移动」，否则箭会先撞停在树叶上、把 inGround 冻住，Post 里的破坏永远来不及。
		//   这里只补三件事：
		//     ① 玩家弹体仍在本事件里推（服务端不能提前改玩家的位置）；
		//     ② 捕获生物（可能带 AI）也仍在本事件里推（它自己的 aiStep 会重写 deltaMovement）；
		//     ③ 「本刻写进去的速度不小，却原地没动」= 被生物 / 别的逻辑拦住 ⇒ 首次命中，停拖尾。
		if (lob) {
			// ★ 本轮：位移全部由 {@link #steerLobShot} 的状态机接管（Pre 负责箭 / 物品，
			//   这里负责玩家与捕获生物 —— 前者的位置客户端权威、后者的 aiStep 会重写速度）。
			//   这里<b>不再</b>做「原地没动 = 命中」的兜底：状态机每刻主动 setPos，
			//   坐标变没变与命中与否已经无关。
			boost.putInt(KEY_TICKS, ticks);
			if (entity instanceof ServerPlayer || entity instanceof LivingEntity) {
				steerLobShot(level, entity, boost, ticks);
			}
			syncPlayerProjectile(entity);
			return;
		}
		// ★ 恒定速度：不再累加，也不再有上限。速度取自「发射那一刻写进标记里的那个」
		//   （弓 / 弩当改装物时会高于 BASE_SPEED），抵掉原版箭的 0.99/刻 阻力也靠这一行。
		//   （撞墙 / 停住的判定已经挪到拖尾之前，见上面那段注释 —— 命中即停粒子。）
		double speed = travelled > 0.0D ? travelled : BASE_SPEED;
		// 临时诊断（见 LAUNCH_TRACE）：把前几十刻的「速度 / 坐标 / 重力开关」打出来。
		// 玩家报「飞一半掉下去」时，这几行就能区分「真的受重力」与「被别的逻辑停住」。
		if (LAUNCH_TRACE && ticks <= LAUNCH_TRACE_TICKS) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] boost tick: entity={} t={} speed={} pos=({}, {}, {}) noGravity={} onGround={}",
					entity.getId(), ticks, fmt(speed),
					fmt(entity.getX()), fmt(entity.getY()), fmt(entity.getZ()),
					entity.isNoGravity(), entity.onGround());
		}
		// ★ 本单：水中无速度衰减（玩家原话「弹药要求：在水中无速度衰减」）。
		//   时序上弹体是「先按被水拖慢的速度完成本刻 move()、再走到这里」——
		//   Post 里重写速度只能保证下一刻的初速，本刻已经少走的那段补不回来，
		//   观感就是「一入水就减速」。这里把「应走 − 实走（沿弹道方向的投影）」的差值
		//   当场补走：用 move(SELF, …) 而不是 setPos，真撞到东西会被原版碰撞裁剪，不会穿墙。
		//   玩家弹体例外：位置是客户端权威，服务端替他 move 会被下一包移动数据拽回去。
		if (entity.isInWater() && !(entity instanceof ServerPlayer)) {
			Vec3 actual = new Vec3(entity.getX() - entity.xo,
					entity.getY() - entity.yo, entity.getZ() - entity.zo);
			// direction 是单位向量（出膛 / steerDirectShot 写入时都 normalize 过），
			// 点积 = 本刻沿弹道方向实际走了几格。
			double deficit = speed - actual.dot(direction);
			if (deficit > 1.0E-3D) {
				entity.move(net.minecraft.world.entity.MoverType.SELF, direction.scale(deficit));
			}
		}
		boost.putInt(KEY_TICKS, ticks);
		boost.putDouble(KEY_SPEED, speed);
		entity.setDeltaMovement(direction.scale(speed));
		syncPlayerProjectile(entity);
	}

	/**
	 * <b>★ 本单：改装附魔里「命中那一刻才结算」的效果</b>
	 * （冲击 / 击退、亡灵杀手、节肢杀手、穿刺、引雷）。
	 *
	 * <p>为什么必须挂在命中事件上：这几条都要看<b>打到了谁</b> —— 原版也全都挂在
	 * {@code AbstractArrow#onHitEntity} 与目标类型标签上（{@code EntityTypeTags.SENSITIVE_TO_*}）。
	 * 具体结算在 {@link WhirlwindLauncherExtras#applyImpact}，这里只做两道筛选：
	 * 「是不是本发射器射出去的（{@link #LAUNCHED_TAG} + {@link #LAUNCH_DATA}）」、
	 * 「打到的是不是一个生物」。玩家自己的箭 / 别的模组的弹射物完全不受影响。
	 *
	 * <p>本事件在 {@code onHit} 之前触发、且不改动原版命中结果：附魔的<b>额外</b>伤害与击退
	 * 是叠加在原版那一下之上的（箭本身的基础伤害已经在出膛时写进 {@code baseDamage} 了）。
	 */
	@SubscribeEvent
	public static void onProjectileImpact(ProjectileImpactEvent event) {
		Entity projectile = event.getProjectile();
		if (!(projectile.level() instanceof ServerLevel level)) {
			return;
		}
		if (!projectile.entityTags().contains(LAUNCHED_TAG)) {
			return;
		}
		if (projectile.entityTags().contains(ENDER_PEARL_AMMO_TAG)) {
			// 末影珍珠：命中后发射器本体传送到命中位置，并取消原版珍珠的瞬移。
			if (level.getEntity(projectile.getPersistentData().getIntOr(ENDER_PEARL_LAUNCHER_ID, 0))
					instanceof WhirlwindLauncherEntity launcher) {
				launcher.teleportTo(projectile.getX(), projectile.getY(), projectile.getZ());
				launcher.setDeltaMovement(Vec3.ZERO);
			}
			projectile.discard();
			event.setCanceled(true);
			return;
		}
		CompoundTag launch = projectile.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		if (launch.isEmpty()) {
			return;
		}
		if (!(event.getRayTraceResult() instanceof EntityHitResult hit)) {
			return;
		}
		WhirlwindLauncherExtras.applyImpact(level, projectile, hit.getEntity(), launch);
	}

	/**
	 * 末影珍珠弹药：从出膛点算直线飞行 128 格仍未命中 ⇒ 卸载并返还。
	 *
	 * <p>返还先塞回发射器弹药容器；容器全满时，已绑定的发射器把弹药掉在绑定者脚下，
	 * 未绑定的掉在发射器脚下。改装槽有「无限」时这一发本来就没扣，因此不返还。
	 */
	@SubscribeEvent
	public static void onEnderPearlAmmoTick(EntityTickEvent.Post event) {
		if (!(event.getEntity() instanceof ThrownEnderpearl pearl)
				|| !pearl.entityTags().contains(ENDER_PEARL_AMMO_TAG)
				|| !(pearl.level() instanceof ServerLevel level)) {
			return;
		}
		CompoundTag data = pearl.getPersistentData();
		double dx = pearl.getX() - data.getDoubleOr(ENDER_PEARL_START_X, 0.0D);
		double dy = pearl.getY() - data.getDoubleOr(ENDER_PEARL_START_Y, 0.0D);
		double dz = pearl.getZ() - data.getDoubleOr(ENDER_PEARL_START_Z, 0.0D);
		if (dx * dx + dy * dy + dz * dz < ENDER_PEARL_MAX_DISTANCE_SQR) {
			return;
		}
		if (data.getBooleanOr(ENDER_PEARL_RETURNABLE, false)
				&& level.getEntity(data.getIntOr(ENDER_PEARL_LAUNCHER_ID, 0))
						instanceof WhirlwindLauncherEntity launcher) {
			launcher.restoreAmmoAtOwner(new ItemStack(Items.ENDER_PEARL));
		}
		pearl.discard();
	}

	/**
	 * 找出水桶 / 岩浆桶这一 tick 撞到的方块。
	 *
	 * <p>不能只看 {@link Entity#horizontalCollision} / {@link Entity#verticalCollision}：
	 * {@code ItemEntity#tick} 走的是 {@code Entity#move}，碰撞旗标会在本刻末尾被置上；
	 * 但物品实体是「先移动、再在 Post 事件里处理」，所以用 {@code xo/yo/zo → 当前坐标}
	 * 这条<b>本刻实际走过的线段</b>做一次 {@link Level#clip} 最准确，也能直接拿到
	 * 命中面的方向，交给 {@link BucketItem#emptyContents} 决定把液体放在哪一格。
	 *
	 * <p>中心射线从方块角上擦过时（碰撞箱已经报了碰撞、但中心没进方块）再扫描中心附近
	 * 一格范围，按飞行反方向作为命中面兜底；正常直射时不会走到那条分支。
	 */
	@Nullable
	private static BlockHitResult findBucketImpact(ServerLevel level, ItemEntity bucket, Vec3 direction) {
		double halfHeight = bucket.getBbHeight() * 0.5D;
		Vec3 from = new Vec3(bucket.xo, bucket.yo + halfHeight, bucket.zo);
		Vec3 to = new Vec3(bucket.getX(), bucket.getY() + halfHeight, bucket.getZ());
		if (from.distanceToSqr(to) < 1.0E-8D) {
			// 已经贴住方块、被碰撞钳住时中心可能没动；沿飞行方向补一小段射线。
			to = from.add(direction.scale(0.25D));
		}
		BlockHitResult hit = level.clip(new ClipContext(from, to,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bucket));
		if (hit.getType() == HitResult.Type.BLOCK) {
			return hit;
		}
		if (!bucket.horizontalCollision && !bucket.verticalCollision) {
			return null;
		}
		Vec3 centerPoint = new Vec3(bucket.getX(), bucket.getY() + halfHeight, bucket.getZ());
		BlockPos center = BlockPos.containing(centerPoint);
		BlockPos nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (BlockPos pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
			if (level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
				continue;
			}
			double distance = Vec3.atCenterOf(pos).distanceToSqr(centerPoint);
			if (distance < nearestDistance) {
				nearest = pos.immutable();
				nearestDistance = distance;
			}
		}
		if (nearest == null) {
			return null;
		}
		return new BlockHitResult(bucket.position(), nearestBlockFace(centerPoint, nearest), nearest, false);
	}

	/** 从一个点看方块最近的一面（只用于中心射线擦过方块角时的兜底命中面）。 */
	private static Direction nearestBlockFace(Vec3 point, BlockPos pos) {
		Vec3 center = Vec3.atCenterOf(pos);
		double dx = point.x - center.x;
		double dy = point.y - center.y;
		double dz = point.z - center.z;
		double ax = Math.abs(dx);
		double ay = Math.abs(dy);
		double az = Math.abs(dz);
		if (ax >= ay && ax >= az) {
			return dx >= 0.0D ? Direction.EAST : Direction.WEST;
		}
		if (ay >= ax && ay >= az) {
			return dy >= 0.0D ? Direction.UP : Direction.DOWN;
		}
		return dz >= 0.0D ? Direction.SOUTH : Direction.NORTH;
	}

	/**
	 * 水桶 / 岩浆桶命中方块：执行原版桶的「倒出内容物」。
	 *
	 * <p>复用的是 {@link BucketItem#emptyContents} / {@link BucketItem#checkExtraContent}，
	 * 所以：
	 * <ul>
	 *   <li>水桶 → 在命中面外侧生成水源；</li>
	 *   <li>岩浆桶 → 生成岩浆源；</li>
	 *   <li>鱼桶 / 美西螈桶 / 蝌蚪桶 → 先放水，再由 {@code checkExtraContent} 按
	 *       {@code BUCKET_ENTITY_DATA} 释放原来的生物（热带鱼的图案 / 颜色也不会丢）；</li>
	 *   <li>下界等超热维度 → 由原版 {@code emptyContents} 自己处理蒸发，不额外造水。</li>
	 * </ul>
	 *
	 * <p>成功之后桶物品实体本身被移除（它是这一次发射的弹药，不是可回收的掉落物）；
	 * 放置液体和释放生物期间沿用原版发射器的「生成实体可短暂与发射器相交」窗口，
	 * 避免贴脸发射时鱼被 {@link WhirlwindLauncherZone} 的占位区保护取消。
	 *
	 * @return 是否真的倒出了内容物并移除了桶实体
	 */
	private static boolean emptyBucketOnImpact(ServerLevel level, ItemEntity bucketEntity, BlockHitResult hit) {
		if (!(bucketEntity.getItem().getItem() instanceof BucketItem bucket)) {
			return false;
		}
		Fluid fluid = bucket.content;
		boolean water = fluid.is(FluidTags.WATER);
		if (!water && !fluid.is(FluidTags.LAVA)) {
			return false;
		}
		ItemStack contentStack = bucketEntity.getItem().copyWithCount(1);
		boolean placed = false;
		try {
			pushVanillaDispenseSpawnBypass();
			placed = bucket.emptyContents(null, level, hit.getBlockPos(), hit, contentStack);
			if (placed) {
				BlockPos contentPos = bucketContentPos(level, hit, water);
				bucket.checkExtraContent(null, level, contentStack, contentPos);
			}
		} catch (RuntimeException exception) {
			FullFunnyMod.LOGGER.warn(
					"[whirlwind_launcher] bucket impact failed: item={} hit={} direction={}",
					bucketEntity.getItem().getItem(), hit.getBlockPos(), hit.getDirection(), exception);
		} finally {
			popVanillaDispenseSpawnBypass();
		}
		if (!placed) {
			return false;
		}
		BlockPos contentPos = bucketContentPos(level, hit, water);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] bucket impact: item={} fluid={} hit={} face={} content={}",
				bucketEntity.getItem().getItem(), fluid.is(FluidTags.LAVA) ? "lava" : "water",
				hit.getBlockPos(), hit.getDirection(), contentPos);
		bucketEntity.removeTag(LAUNCHED_TAG);
		bucketEntity.getPersistentData().remove(LAUNCH_DATA);
		bucketEntity.discard();
		return true;
	}

	/** 倒出液体后内容物实际所在的格：命中格（可替换时）或命中面外侧；再退到上方 / 命中面外侧。 */
	private static BlockPos bucketContentPos(ServerLevel level, BlockHitResult hit, boolean water) {
		BlockPos hitPos = hit.getBlockPos();
		if (hasBucketFluid(level, hitPos, water)) {
			return hitPos;
		}
		BlockPos adjacent = hitPos.relative(hit.getDirection());
		if (hasBucketFluid(level, adjacent, water)) {
			return adjacent;
		}
		BlockPos above = hitPos.above();
		if (hasBucketFluid(level, above, water)) {
			return above;
		}
		return adjacent;
	}

	/** 这一格是不是水（{@code water = true}）或岩浆（{@code false}）——源 / 流动都算。 */
	private static boolean hasBucketFluid(ServerLevel level, BlockPos pos, boolean water) {
		FluidState state = level.getFluidState(pos);
		return !state.isEmpty() && state.getType().is(water ? FluidTags.WATER : FluidTags.LAVA);
	}

	/**
	 * <b>方块弹药每刻结算（刻后）</b>：入流体落地 → 命中生物 → 首次命中反弹。
	 *
	 * <p>★ 本单（玩家要求「取消方块破坏方块的能力」）：<b>方块弹药不再破坏任何方块</b>。
	 * 早先那套「刻前一路往下挖」（{@code preTickBlockAmmo} / {@code digLayersBelow} /
	 * {@code digOneLayer} / {@code canBreakWith}）已经整段删掉 —— 现在它砸到地上就只是
	 * 一块会飞的方块，撞上什么就停在那上面。
	 *
	 * <p>剩下的规则：
	 * <ol>
	 *   <li>它有<b>相当于自己硬度的伤害</b>（硬度 −1 的基岩按「无限硬度」记一个大数）；</li>
	 *   <li>击中生物时<b>反弹</b>（<b>Y 速度不变</b>，水平分量取反）；</li>
	 *   <li><b>其它方向</b>发射的方块也有伤害，但伤害之后<b>直接掉到地上变回方块</b>（不反弹）；</li>
	 *   <li><b>一入流体就变方块</b>（水 / 岩浆），不再被弹道带着穿过整片水域；</li>
	 *   <li>落地 / 被原版 discard 时，由 {@link #settleFallingBlock} 把方块放回世界。</li>
	 * </ol>
	 *
	 * <h3>为什么挂在 {@code EntityTickEvent.Post} 且不限 {@link #LAUNCHED_TAG}</h3>
	 * 朝下的方块没有那个 tag（它不走本类推进），但同样要有伤害 —— 所以统一按
	 * {@link #KEY_BLOCK_AMMO} 认。
	 *
	 * <h3>为什么「硬度」直接取 {@code getDestroySpeed}</h3>
	 * 那就是玩家平时说的「方块硬度」（石头 1.5 / 黑曜石 50 / 基岩 −1）；
	 * −1 在<b>弹药侧</b>表示「无限硬度」，伤害取 {@link #BLOCK_AMMO_INFINITE_DAMAGE}。
	 */
	private static void tickBlockAmmo(ServerLevel level, FallingBlockEntity falling) {
		CompoundTag data = falling.getPersistentData();
		if (!data.getBooleanOr(KEY_BLOCK_AMMO, false)) {
			return;
		}
		// 原版落地分支可能已经把它 discard（落点那一格被算成「被占」）。这里补一次
		// 「放回世界」——settleFallingBlock 有自己的去重标记，重复调用无副作用。
		if (falling.isRemoved()) {
			settleFallingBlock(level, falling);
			return;
		}
		BlockState ammoState = falling.getBlockState();
		if (ammoState.isAir()) {
			return;
		}
		CompoundTag boost = data.getCompoundOrEmpty(LAUNCH_DATA);
		boolean launched = falling.entityTags().contains(LAUNCHED_TAG);
		// 出膛首刻还嵌在炮口 / 发射器身位里：这一格既不砸、也不结算。
		// 朝上那一路用 LOB_REAL_TICKS 计数（真物理抛射不累加 KEY_TICKS），两个取大。
		int warmup = blockAmmoWarmup(falling, data);
		// ★ 本轮：<b>一入流体就当场变成方块</b>（玩家报「发射的方块实体入流体不会变方块」）。
		//
		// 为什么必须在别的判断之前：本类对弹体有一条「水中无速度衰减」的补偿
		// （见 onEntityTick 里那段 deficit 补位移），方块弹药进了水也照样按弹道全速穿过去；
		// 深水里它根本等不到原版/本类的「落地」那一刻，从湖这头进水、那头出水，
		// 整个湖一路穿完 —— 玩家看到的就是「进水了，然后什么都没有」。
		//
		// 所以改成「碰到流体这一格就结算」：水/岩浆会被这块方块顶替（见 canSettleAt 允许流体格），
		// 观感就是「方块砸进水里，咚一下变成方块」。放不下的情况由 settleFallingBlock 掉成物品。
		// 出膛首刻不判：炮口本身泡在水里时，不该把方块直接拍在自己脸上。
		if (warmup >= 1 && isInsideFluid(level, falling)) {
			settleFallingBlock(level, falling);
			return;
		}
		float hardness = ammoState.getDestroySpeed(level, falling.blockPosition());
		if (data.getBooleanOr(KEY_BLOCK_AMMO_HIT, false)) {
			return;
		}
		// ★ 出膛首刻不判「命中生物」：方块刚离开炮口时还贴着发射器身位 —— 1.4 格的
		//   判定盒会把站在发射器旁边的玩家 / 生物（以及发射器自己的乘客以外的近邻）
		//   当成命中目标，整发在炮口就地结算 + 反弹，看起来就是「一发出去就往回弹」。
		//   和上面流体判定用同一条暖机门（朝上那一路 LOB_* 计数、水平那一路 KEY_TICKS）。
		if (warmup < 1) {
			return;
		}
		// ① 命中生物：伤害 = 自己的硬度（−1 = 无限硬度 ⇒ 一个大数）
		LivingEntity target = findBlockAmmoVictim(level, falling, boost);
		if (target == null) {
			return;
		}
		data.putBoolean(KEY_BLOCK_AMMO_HIT, true);
		float damage = hardness < 0.0F ? BLOCK_AMMO_INFINITE_DAMAGE : Math.max(1.0F, hardness);
		// 26.1.2：{@code Entity#hurt} 变成「已废弃的 final 转发器」，正式入口是
		// {@code hurtServer(ServerLevel, ...)}（level 这里本来就是 ServerLevel，语义完全一致）。
		target.hurtServer(level, level.damageSources().fallingBlock(falling), damage);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] block ammo hit: block={} hardness={} target={} damage={}"
						+ " pos=({}, {}, {})",
				ammoState.getBlock(), fmt(hardness), target.getType().toShortString(), fmt(damage),
				fmt(falling.getX()), fmt(falling.getY()), fmt(falling.getZ()));
		// ③ 反弹 / 落地
		if (isUpwardBlockAmmo(boost)) {
			// 朝上发射的方块（真·物理抛物线）：水平反向、Y 分量原样保留 = 弹开。
			bounceBlockAmmo(falling, boost);
		} else if (launched) {
			// 水平发射的方块：伤害之后不再推进，交回原版物理落地 ⇒ settleFallingBlock 放回方块。
			endBoost(falling, "block-ammo-hit");
		}
		// 朝下的方块（没有 LAUNCH_DATA）什么都不用做：它本来就在自由落体，
		// 落地那一刻原版 / tickBlockAmmo 的 removed 分支会把方块放回去。
	}

	/**
	 * 弹体所在的那一格（以及碰撞箱中心那一格）里有没有流体。
	 *
	 * <p>为什么不用 {@code Entity#isInWater()}：它判的是「眼睛 / 碰撞箱某处泡在水里」，
	 * 对 0.98 宽的方块实体来说，站在水面那一格上沿时它可能还是 false，
	 * 于是「进水」会晚一 tick 才认出来。直接读方块格里的 {@code FluidState} 最干脆：
	 * 水 / 岩浆 / 模组流体一视同仁（不用列举 Fluid 类型）。
	 */
	private static boolean isInsideFluid(ServerLevel level, FallingBlockEntity falling) {
		BlockPos cell = falling.blockPosition();
		if (!level.getFluidState(cell).isEmpty()) {
			return true;
		}
		BlockPos middle = BlockPos.containing(falling.getX(),
				falling.getY() + falling.getBbHeight() * 0.5D, falling.getZ());
		return !middle.equals(cell) && !level.getFluidState(middle).isEmpty();
	}

	/**
	 * 方块弹药的暖机刻数：出膛后过了几刻。
	 *
	 * <p>被本类恒速推进的（{@link #LAUNCHED_TAG}）用 {@code KEY_TICKS}；
	 * 朝上真物理抛射另外记 {@code LOB_REAL_TICKS}，两个取大。
	 * 没有 tag 的（朝下发射、纯自由落体）用 {@code tickCount}。
	 */
	private static int blockAmmoWarmup(FallingBlockEntity falling, CompoundTag data) {
		if (!falling.entityTags().contains(LAUNCHED_TAG)) {
			return falling.tickCount;
		}
		CompoundTag boost = data.getCompoundOrEmpty(LAUNCH_DATA);
		return Math.max(boost.getIntOr(KEY_TICKS, 0), boost.getIntOr(LOB_REAL_TICKS, 0));
	}

	/**
	 * 方块弹药的判定盒：<b>本刻起点 + 本刻终点</b>两个「中心 ±{@code range}」的立方体并集。
	 *
	 * <p>只用当前位置会漏掉「一 tick 走 2~3 格」时穿过的那几格（真物理抛射的初速就有
	 * 2~3 格/刻）；用 {@code xo/yo/zo} 把整段路径包进来，命中生物才不漏。
	 * 刚生成 / 刚跨维度时 {@code xo} 可能还是 (0,0,0)，与当前位置差得离谱时退回单点。
	 *
	 * <p>★ 它<b>只用于「命中生物」</b>：方块弹药已经不再破坏任何方块
	 * （玩家本单要求「取消方块破坏方块的能力」），所以没有第二个用途。
	 */
	private static AABB blockAmmoSweepBox(Entity entity, double range) {
		Vec3 now = entity.position();
		double px = entity.xo;
		double py = entity.yo;
		double pz = entity.zo;
		if (Math.abs(px - now.x) + Math.abs(py - now.y) + Math.abs(pz - now.z) > 8.0D) {
			px = now.x;
			py = now.y;
			pz = now.z;
		}
		return new AABB(
				Math.min(px, now.x) - range,
				Math.min(py, now.y) - range,
				Math.min(pz, now.z) - range,
				Math.max(px, now.x) + range,
				Math.max(py, now.y) + range,
				Math.max(pz, now.z) + range);
	}

	/** 1.4³ 判定盒里离弹体最近的一只可伤害生物（排除发射器自己、发射器乘客）。 */
	@Nullable
	private static LivingEntity findBlockAmmoVictim(ServerLevel level, FallingBlockEntity falling,
			CompoundTag boost) {
		AABB sweep = blockAmmoSweepBox(falling, BLOCK_AMMO_HIT_RANGE);
		int launcherId = boost.getIntOr(LOB_LAUNCHER_ID, 0);
		LivingEntity closest = null;
		double best = Double.MAX_VALUE;
		for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, sweep)) {
			if (!living.isAlive() || living.isSpectator() || !living.canBeHitByProjectile()) {
				continue;
			}
			if (living.getId() == launcherId || living.getVehicle() instanceof WhirlwindLauncherEntity) {
				continue;
			}
			double distance = living.distanceToSqr(falling);
			if (distance < best) {
				best = distance;
				closest = living;
			}
		}
		return closest;
	}

	/**
	 * 这一发方块弹药是不是「朝上发射」的那一档。
	 *
	 * <p>判据是<b>有没有抛物线目标点</b>（{@code LOB_TARGET_*}，见 {@link #isLobShot}）：
	 * 朝上发射（无论锁定生物的定点打击 {@link #PHASE_BALLISTIC} 还是固定落点的真物理抛射
	 * {@link #PHASE_BALLISTIC_REAL}）都会写它；水平发射的方块走恒速直线推进、不写，
	 * 朝下的方块连 {@code LAUNCH_DATA} 都没有。
	 * 玩家规则里「击中生物时反弹」只属于朝上这一档，其余方向打完直接落地变方块。
	 *
	 * <p>★ 这里不能只认 {@code PHASE_BALLISTIC_REAL}：锁定档已经改回脚本抛物线
	 * （{@link #PHASE_BALLISTIC}），只认真物理那一档会让「锁定发射的方块打到生物不反弹」。
	 */
	private static boolean isUpwardBlockAmmo(CompoundTag boost) {
		return isLobShot(boost);
	}

	/**
	 * 方块弹药击中生物后<b>反弹</b>：水平分量取反，<b>Y 分量一点不动</b>（玩家原话）。
	 *
	 * <p>实现方式是「改乘恒速直线推进」：把抛物线键（{@code LOB_TARGET_*} / 锁定 UUID /
	 * 抛物线刻数）摘掉、{@code LOB_PHASE} 改成一个不认识的值，于是
	 * {@link #onEntityTickPre} 不再走状态机、{@link #onEntityTick} 走通用分支 ——
	 * 那股分支的特性正好是「每刻重申 noGravity + 恒速」，也就是玩家要的
	 * 「弹开后 Y 速度不变、继续飞」；撞到方块 / 落地时 {@code endBoost} 会把它放回世界。
	 *
	 * <p>★ 修复「命中生物后向上飞」：<b>速度不能只看 {@code deltaMovement}</b>。
	 * 锁定生物那一档是<b>脚本抛物线</b>（{@link #PHASE_BALLISTIC}），位移由状态机每刻
	 * {@code setPos} 接管、{@code placeLobEntity} 每刻把速度清零 —— 命中生物那一刻
	 * {@code deltaMovement} <b>永远是零</b>，旧代码于是走「速度为零 ⇒ 给一点向上的反冲」
	 * 分支，方块以恒速 + 无重力一路飞上天（还要飞满 60 秒保险丝）。
	 * 现在零速度时改用 {@code placeLobEntity} 每刻写回 {@code LAUNCH_DATA} 的
	 * 「本刻真实位移」（{@code KEY_DX/DY/DZ × KEY_SPEED}）—— 命中前的真实飞行方向。
	 *
	 * <p>★ 连这个位移也拿不到（真的静止时被命中，例如停在弧顶保持段）就<b>不再反弹</b>：
	 * 按水平发射同款收尾（{@code endBoost}），重力还回去、方块自然落地变回方块 ——
	 * 「向上的反冲」那一下就是旧 bug 的直接来源，删掉。
	 */
	private static void bounceBlockAmmo(FallingBlockEntity falling, CompoundTag boost) {
		Vec3 velocity = falling.getDeltaMovement();
		if (velocity.lengthSqr() < 1.0E-8D) {
			// 脚本抛物线档：setPos 接管位移、deltaMovement 恒零 —— 取状态机记录的本刻真实位移。
			double speed = boost.getDoubleOr(KEY_SPEED, 0.0D);
			Vec3 direction = new Vec3(boost.getDoubleOr(KEY_DX, 0.0D), boost.getDoubleOr(KEY_DY, 0.0D),
					boost.getDoubleOr(KEY_DZ, 0.0D));
			if (speed > 1.0E-4D && direction.lengthSqr() > 1.0E-8D) {
				velocity = direction.scale(speed);
			}
		}
		Vec3 bounced = new Vec3(-velocity.x, velocity.y, -velocity.z);
		double length = bounced.length();
		if (length < 1.0E-4D) {
			// 没有可用的飞行速度：不再给向上的反冲（那就是「命中后向上飞」的 bug）。
			// 交回原版物理：重力恢复，方块从命中点自然落下、落地变回方块。
			falling.getPersistentData().put(LAUNCH_DATA, boost);
			endBoost(falling, "block-ammo-hit");
			return;
		}
		boost.remove(LOB_TARGET_X);
		boost.remove(LOB_TARGET_Y);
		boost.remove(LOB_TARGET_Z);
		boost.remove(LOB_LOCK_UUID);
		boost.remove(LOB_REAL_TICKS);
		boost.putInt(LOB_PHASE, -1);
		// 从「暖机结束」开始计：反弹后的第一刻就允许再次判碰撞，别再等两刻。
		boost.putInt(KEY_TICKS, 2);
		boost.putDouble(KEY_DX, bounced.x / length);
		boost.putDouble(KEY_DY, bounced.y / length);
		boost.putDouble(KEY_DZ, bounced.z / length);
		boost.putDouble(KEY_SPEED, length);
		falling.getPersistentData().put(LAUNCH_DATA, boost);
		falling.setDeltaMovement(bounced);
		falling.needsSync = true;
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] block ammo bounced: block={} v=({}, {}, {}) pos=({}, {}, {})",
				falling.getBlockState().getBlock(), fmt(bounced.x), fmt(bounced.y), fmt(bounced.z),
				fmt(falling.getX()), fmt(falling.getY()), fmt(falling.getZ()));
	}

	/**
	 * <b>方块弹药落地：由本类亲手把方块放回世界，不再交给原版 {@code FallingBlockEntity}。</b>
	 *
	 * <h3>原版为什么放不下来</h3>
	 * {@code FallingBlockEntity#tick()} 的落地分支只看「它<b>脚底那一格</b>」：
	 * <pre>
	 *   BlockPos pos  = this.blockPosition();                       // y 向下取整
	 *   BlockState at = level.getBlockState(pos);
	 *   boolean can   = at.canBeReplaced(...) &amp;&amp; this.blockState.canSurvive(level, pos);
	 *   if (can) level.setBlock(pos, blockState, 3);
	 *   else { this.discard(); if (dropItem) spawnAtLocation(block); }   // ← 方块直接没了
	 * </pre>
	 * 我们的弹体是<b>被逐刻 {@code setDeltaMovement} / {@code setPos} 推着走</b>的：
	 * 落地时 {@code y} 经常带着半格以下的误差压在方块顶面<b>之下</b>
	 * （例如顶面是 80，实体 y 落在 79.998），{@code blockPosition()} 于是指向
	 * <b>下面那块实心方块</b>，原版据此判定「落点被占」→ {@code discard()}。
	 * 而 {@code createFallingBlock} 已经把 {@code dropItem} 关掉（弹药已消耗，不想再掉物品），
	 * 于是玩家看到的就是「方块实体落地，然后什么也没留下」。
	 *
	 * <p>日志里的
	 * {@code launch end: type=falling_block reason=removed pos=(..., 80.00, ...)} 正是这一条 ——
	 * {@code y} 打印成整数只是因为格式化保留两位，真实值在顶面下方一点点。
	 *
	 * <h3>这里怎么做</h3>
	 * <ol>
	 *   <li>落点格能放就放在落点格（{@code canBeReplaced} 且方块自己 {@code canSurvive}）；
	 *       替换草 / 雪层、入水成块走的也是它；</li>
	 *   <li><b>落点处已经有方块</b> → 落点向上一格、再上一格……<b>不限格数</b>，
	 *       直到没有方块的格子（= 放在那一摞方块的顶上）。这是玩家本轮要求的规则，
	 *       取代原来「往上最多 3 格」的封顶 —— 树冠 / 房檐下面整列被占时也找得到顶，
	 *       而<b>不再</b>像以前那样转头往下找、把方块放进落点下方的窟窿（投放错误）；</li>
	 *   <li>落点是空的但放不下（弹体在半空被移除、上下都没有支撑）→ 保留原来的
	 *       「往上 3 格再往下 3 格」小范围兜底；</li>
	 *   <li>全都放不下 ⇒ <b>掉成方块物品</b>。宁可掉一个物品，也绝不让弹药凭空消失。</li>
	 * </ol>
	 * 全程<b>只读周围方块、只写目标那一格</b>：不会摧毁、不会替换、也不会让任何
	 * 别的方块掉落 —— 「落地顺手砸掉硬度比自己小的方块」这种事在这里不存在。
	 */
	private static void settleFallingBlock(ServerLevel level, FallingBlockEntity falling) {
		CompoundTag data = falling.getPersistentData();
		if (data.getBooleanOr(KEY_BLOCK_SETTLED, false)) {
			return;
		}
		data.putBoolean(KEY_BLOCK_SETTLED, true);
		BlockState state = falling.getBlockState();
		if (state.isAir() || state.getBlock() == Blocks.AIR) {
			return;
		}
		BlockPos origin = falling.blockPosition();
		// ★ 本轮：<b>先试「它现在这一格」，再考虑往上 / 往下找。</b>
		//
		// 以前这里还有一句「这一格已经是同一种方块 ⇒ 认为原版已经放好，直接返回」，
		// 那是个坑：{@code createFallingBlock} 现在带 {@code CancelDrop=true}，原版<b>不会</b>
		// 替我们放方块，所以「同一格有同种方块」只可能是本来就长在那儿的
		// （打一块泥土落在泥土地上必然成立）—— 照旧返回的话这一块就凭空没了。
		// 现在一律自己放：放得下就放，放不下才轮到下面的兜底。
		BlockPos target = null;
		if (canSettleAt(level, state, origin)) {
			// 首选还是落点自己这一格：正常落地（脚下实心）、替换草 / 雪层、入水成块都是它。
			target = origin;
		} else if (!level.getBlockState(origin).canBeReplaced()) {
			// ★ 玩家要求：落点处已经有方块 ⇒ 落点向上一格、再上一格 …… 直到没有方块。
			//   以前是「往上最多 3 格、再往下最多 3 格」：落点上方一整列被占（树冠 / 房檐 /
			//   对着墙根发射）时，3 格找不到就轮到「往下找」—— 方块被放进落点<b>下方</b>
			//   的窟窿里（投放错误），或者最后掉成物品凭空消失。
			//   现在这一路<b>不限格数</b>：一路爬到第一个能放的格子（= 那一摞方块的顶上）为止。
			//   世界顶部由 {@code isInWorldBounds} 拦住，循环必然终止。
			for (BlockPos pos = origin.above(); level.isInWorldBounds(pos); pos = pos.above()) {
				if (canSettleAt(level, state, pos)) {
					target = pos;
					break;
				}
			}
		} else {
			// 落点本身是空的（空气 / 可替换 / 流体）但放不下 —— 多半是「弹体在半空就被
			// 移除」（指令 / 其它模组），这一格上下都没有支撑。保持原来的小范围找法：
			// 先往上 3 格（浮点误差把原点算进下半格时，真正的落点就在上面一两格），
			// 再往下 3 格（让它落到下方地面上）。
			for (int dy = 1; dy <= 3 && target == null; dy++) {
				BlockPos pos = origin.above(dy);
				if (canSettleAt(level, state, pos)) {
					target = pos;
				}
			}
			for (int dy = 1; dy <= 3 && target == null; dy++) {
				BlockPos pos = origin.below(dy);
				if (canSettleAt(level, state, pos)) {
					target = pos;
				}
			}
		}
		if (target != null) {
			BlockState replaced = level.getBlockState(target);
			if (level.setBlock(target, state, 3)) {
				// replaced 明确写进日志：只有「原方块是可替换的（空气 / 草 / 雪层 / 水 / 岩浆）」
				// 才会被顶替，实心方块一律绕开往上 / 往下找 —— 落地<b>不会</b>砸掉任何硬方块。
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] falling block settled: block={} at=({}, {}, {}) replaced={} entity={}",
						state, target.getX(), target.getY(), target.getZ(), replaced, falling.getId());
				falling.discard();
				return;
			}
		}
		// 一格都放不下：掉回物品。dropItem 被关掉了，这里必须自己补 —— 否则弹药蒸发。
		// ★ 掉完必须 discard：否则这个「已经结算过」的实体还会留在世界里继续往下掉，
		//   掉出世界边界时原版会把它静默删掉（玩家偶尔还会看到一块方块在半空飘）。
		// 26.1.2：{@code Entity#spawnAtLocation} 的第一个参数改成 ServerLevel
		// （1.21.1 是从 {@code this.level()} 自己取的）。语义不变：
		// 在实体脚下生成一个该方块的物品实体，返回那个 ItemEntity（这里不需要）。
		falling.spawnAtLocation(level, state.getBlock());
		falling.discard();
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] falling block could not settle, dropped as item: block={} near=({}, {}, {})",
				state, fmt(falling.getX()), fmt(falling.getY()), fmt(falling.getZ()));
	}

	/**
	 * 这一格能不能放下这块方块。
	 *
	 * <p>三条判据：
	 * <ol>
	 *   <li><b>格子可替换</b> —— 空气 / 草 / 雪层这类原版「可替换」状态；
	 *       <b>流体格（水 / 岩浆 / 模组流体）一律算可替换</b>，不看 {@code canBeReplaced()}
	 *       —— 玩家要求「方块弹药进水就变方块」，水必须能被这块方块顶掉。
	 *       （原版水本身也是 {@code replaceable}，这里只是把模组流体的口子也补上。）</li>
	 *   <li>{@code canSurvive()} —— 兜住「火把必须贴墙」这类对方位有要求的方块；</li>
	 *   <li><b>下面要有支撑</b> —— 否则撞墙收尾时会把方块直接钉在半空。
	 *       判据用「下方不是可替换方块」，所以「草 → 泥土」照样算有支撑，
	 *       而「空气 → 空气」会被拒绝。这条也是 {@code canSurvive} 管不到的
	 *       （沙子 / 沙砾这类 {@code FallingBlock} 的 {@code canSurvive} 恒为 true）。
	 *       流体算支撑：水里放下的方块就贴在这一格，不需要额外的硬地面。</li>
	 * </ol>
	 */
	private static boolean canSettleAt(ServerLevel level, BlockState state, BlockPos pos) {
		if (!level.isInWorldBounds(pos)) {
			return false;
		}
		BlockState at = level.getBlockState(pos);
		boolean submerged = !at.getFluidState().isEmpty();
		if (!submerged && !at.canBeReplaced()) {
			return false;
		}
		if (!state.canSurvive(level, pos)) {
			return false;
		}
		BlockState under = level.getBlockState(pos.below());
		if (!under.getFluidState().isEmpty()) {
			return true;
		}
		return !under.canBeReplaced();
	}

	/**
	 * 这次 {@code endBoost} 是不是「整发已经停下 / 已经落地」的收尾 —— 只有这种收尾才该放方块。
	 *
	 * <p>「reached-target」「max-ticks」「no-launch-data」这些是「推进结束但人还在空中」，
	 * 此时放方块会把它钉在半空，所以一律不处理，交回原版物理掉下去。
	 */
	private static boolean isSettlingReason(String reason) {
		return "landed".equals(reason) || "removed".equals(reason)
				|| "rise-blocked".equals(reason) || "hit-block".equals(reason)
				|| "stopped".equals(reason) || "verticalCollision".equals(reason)
				|| "horizontalCollision".equals(reason);
	}

	/**
	 * 推进结束：摘标记 + 把重力还给原版物理（之后就是普通箭 / 掉落物的物理了）。
	 *
	 * <p>★ 这里加 {@code reason} 与一行 INFO 日志：玩家报「发射的实体还是会受重力」时，
	 * 这一行能直接说明<b>是哪一条判据结束了推进</b>（撞墙 / 被卡住 / 实体被移除），
	 * 以及结束时它还在不在空中 —— 不用再靠猜。
	 */
	private static void endBoost(Entity entity, String reason) {
		// ★ 方块弹药：整发收尾的这一刻，由本类亲手把方块放回世界
		//   （原版落地判定会把落点那一格误判成「被占」，直接 discard，见 settleFallingBlock）。
		//
		// ★ 本轮：<b>方块弹药只在「真的落地」时结算，撞墙不算。</b>
		//   撞墙只做「结束推进 + 还回重力」，之后它按原版自由落体掉到地面，
		//   落地那一刻原版 discard（CancelDrop）→ {@link #tickBlockAmmo} 的 removed 分支
		//   把它放回世界变回方块。（方块弹药<b>不破坏方块</b>，所以这里不需要为「继续往下挖」留后路。）
		if (entity instanceof FallingBlockEntity fallingBlock
				&& entity.level() instanceof ServerLevel blockLevel
				&& isSettlingReason(reason)
				&& (!fallingBlock.getPersistentData().getBooleanOr(KEY_BLOCK_AMMO, false)
						|| "removed".equals(reason))) {
			settleFallingBlock(blockLevel, fallingBlock);
		}
		CompoundTag boost = entity.getPersistentData().getCompoundOrEmpty(LAUNCH_DATA);
		int ticks = boost.getIntOr(KEY_TICKS, 0);
		double speed = boost.getDoubleOr(KEY_SPEED, 0.0D);
		// 回响碎片「击中」的那一刻：沿发射线补一道音爆。
		// 放在清 LAUNCH_DATA 之前只是顺序上的方便 —— 音爆的起点存在独立的 ECHO_DATA 子标签里，
		// 不依赖 LAUNCH_DATA；标记只消费一次，所以先处理最稳妥（演示弹 / 普通弹药都会走到）。
		if (isEchoImpactReason(reason) && entity.level() instanceof ServerLevel echoLevel) {
			triggerEchoBeam(echoLevel, entity);
		}
		// ★ 本轮：落地那一刻把箭矢摆成「头朝下」。
		//   整段飞行都锁着「面向炮口」的朝向（箭矢在朝上发射时 xRot = +90，也就是抬头），
		//   而 {@code AbstractArrow#tick} 的 {@code lerpRotation} 每刻只转 20% —— 落地的
		//   头两刻根本翻不回来，箭就以「抬头」的姿势插在地上。
		//   箭矢的 {@code xRot = -90} 才是「箭头朝下扎进地面」，与
		//   {@code AbstractArrow#tick} 里「按本刻速度算朝向」给坠地箭的结果一致。
		//   这里先直接设一次（兜底），真正定稿放在 {@link #onEntityTick} 的 Post 里
		//   （原版 {@code tick} 会把 Pre 里设的朝向再 lerp 一次）。
		if ("landed".equals(reason) && entity instanceof AbstractArrow arrow) {
			arrow.setXRot(LANDED_ARROW_XROT);
			arrow.xRotO = LANDED_ARROW_XROT;
			arrow.getPersistentData().putBoolean(KEY_LANDED_POSE, true);
		}
		// ★ 玩家要求「TNT 落地瞬爆」：除了完整流程的「landed」，检索被方块挡住
		//   （rise-blocked，TNT 插在那块方块下面）也算「撞上了」—— 引信清零，
		//   原版 PrimedTnt#tick 会在同一刻引爆，而不是贴着方块再闪 4 秒。
		if (entity instanceof PrimedTnt tnt
				&& ("landed".equals(reason) || "rise-blocked".equals(reason))) {
			tnt.setFuse(0);
		}
		// ★ 本单：生物弹药飞行期间被临时关掉了 AI（见 muteBallisticAi），收尾时还回去 ——
		//   否则被抛出去的那只羊会永远呆站在原地。只恢复「我们自己关掉的」（LOB_AI_MUTED）。
		if (boost.getBooleanOr(LOB_AI_MUTED, false) && entity instanceof Mob mutedMob) {
			mutedMob.setNoAi(false);
		}
		// ★ 本单：直线追踪弹「首次命中任何事物」——推进收尾的这一刻停掉拖尾。
		// 拖尾不用手动关：LAUNCH_DATA 一清，下一刻 onEntityTick 就不会再喷。
		entity.removeTag(LAUNCHED_TAG);
		entity.getPersistentData().remove(LAUNCH_DATA);
		// 水桶 / 岩浆桶为了避免半路被捡走用了 setNeverPickUp()；推进一旦结束
		// （例如撞到方块但没能倒出内容物），必须把拾取延迟恢复成正常值，
		// 否则它会被永久钉在地上，玩家也拿不回来。
		if (entity instanceof ItemEntity itemEntity) {
			itemEntity.setPickUpDelay(10);
		}
		// ★ 本单：玩家当弹体飞出去时是<b>隐身</b>的（整段弹道看不见人、装备与手持物），
		//   推进一收尾就把可见性还回去 —— 否则落地后玩家会永远隐身。
		if (entity instanceof ServerPlayer launchedPlayer) {
			launchedPlayer.setInvisible(false);
		}
		// ★ 玩家要求「发射的实体无视重力」：<b>还在空中飞着的弹射物</b>就别把重力还回去。
		// 为什么：推进结束只代表「不再替它写速度」，如果这一刻它还在空中（例如擦到墙、
		// 或被某条判据提前收尾），一恢复重力就会当场开始下坠 —— 玩家看到的正是「飞一半掉下去」。
		// 掉落物（ItemEntity）例外：它本来就该落地，留着无重力会永远飘着。
		// 「landed」是检索流程的终点（真的落在落点上了）：这一档必须把重力还回去，
		// 否则弹射物会贴着落点继续飘。
		// ★ 本单：「rise-blocked」也是检索流程的终点 —— 弹体停在方块下面，
		//   这<b>不是</b>「飞一半」，整发已经结束。留着无重力会让箭永远悬在树叶底下
		//   （inGround 永远不成立，光灵箭这类「未插上方块就每刻撒粒子」的弹射物
		//   会一直在原地冒粒子）。这里同样把重力还回去，让弹体自然落回地面。
		boolean landedHere = "landed".equals(reason) || "rise-blocked".equals(reason);
		boolean keepFloating = entity instanceof Projectile && !landedHere
				&& !entity.onGround() && !entity.isInWater() && !entity.isInWall();
		entity.setNoGravity(keepFloating);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] launch end: entity={} type={} reason={} ticks={} speed={} pos=({}, {}, {})"
						+ " onGround={} gravityRestored={}",
				entity.getId(), entity.getType().toShortString(), reason, ticks, fmt(speed),
				fmt(entity.getX()), fmt(entity.getY()), fmt(entity.getZ()), entity.onGround(), !keepFloating);
	}

	/**
	 * <b>★ 本轮新增：弹射物被本实体弹回时，先把「本发射器推进」收尾。</b>
	 *
	 * <p>调用点是 {@link WhirlwindLauncherEntity#deflection} —— 它会在
	 * {@code Projectile#hitTargetOrDeflectSelf} 里、{@code onHit} 之前被调用。
	 * 如果这里不摘标记，{@link #onEntityTick} 下一刻就会把速度重写成「原来的朝向 × 1.76」，
	 * 反弹立刻被抵消，表现为箭贴着发射器前后抽搐。
	 *
	 * <p>与 {@link #endBoost} 的唯一区别：<b>把重力还回去</b>。
	 * {@code endBoost} 为了「别飞一半掉下去」会给空中的弹射物保留无重力；
	 * 但被弹回的弹射物应该像原版 Breeze 弹回的箭一样边飞边落 —— 所以这里显式
	 * {@code setNoGravity(false)}。掉落物不经过这里（它不是 {@code Projectile}）。
	 *
	 * <p>没有 {@code LAUNCHED_TAG} 的弹射物（玩家自己射的箭、风弹等）直接返回，
	 * 不产生任何副作用 —— 它们的反弹完全交给原版 {@code REVERSE}。
	 */
	public static void stopBoostOnDeflection(Entity entity) {
		if (!entity.entityTags().contains(LAUNCHED_TAG)) {
			return;
		}
		endBoost(entity, "deflected-by-launcher");
		// endBoost 对空中的弹射物会保留 noGravity（见那里的 keepFloating），
		// 但「被弹回」恰恰应该交回普通重力：边飞边落才像被弹开。
		entity.setNoGravity(false);
	}

	/**
	 * 沿「本刻走过的那一段」撒一串<b>向上漂浮的白色 dust 粒子</b>（见类注释的「拖尾」）。
	 *
	 * <p>{@code count = 0} 是这里的关键：客户端那条分支只生成 <b>1 个</b>粒子、且速度
	 * 就是我们给的三元组（{@code (speed·dx, speed·dy, speed·dz)}），于是「向上」终于能传过去 ——
	 * 代价是每颗一个包，所以密度（{@link #TRAIL_PARTICLES_PER_BLOCK}）与上限
	 * （{@link #TRAIL_MAX_PARTICLES}）都压得比上一版小。
	 */
	private static void emitTrail(ServerLevel level, Entity entity, Vec3 direction, double travelled) {
		int count = Mth.clamp((int) Math.ceil(travelled * TRAIL_PARTICLES_PER_BLOCK), 1, TRAIL_MAX_PARTICLES);
		// 26.1.2：DustParticleOptions 改成 (int ARGB, float) —— 见 sendBeamParticle 的注释。
		DustParticleOptions particle = new DustParticleOptions(trailColorArgb(), TRAIL_SCALE);
		double halfHeight = entity.getBbHeight() * 0.5D;
		for (int i = 0; i < count; i++) {
			// 本刻那一段上的一个点：t = 0 是本刻起点（最旧），t = 1 是本刻终点（= 箭现在的位置）。
			double back = travelled * (1.0D - (i + 0.5D) / count);
			double x = entity.getX() - direction.x * back + spread(level);
			double y = entity.getY() + halfHeight - direction.y * back + spread(level);
			double z = entity.getZ() - direction.z * back + spread(level);
			level.sendParticles(particle, x, y, z, 0,
					drift(level), TRAIL_RISE, drift(level), 1.0D);
		}
	}

	/** 拖尾粒子的位置抖动（±{@link #TRAIL_SPREAD} 格）。 */
	private static double spread(ServerLevel level) {
		return (level.getRandom().nextDouble() * 2.0D - 1.0D) * TRAIL_SPREAD;
	}

	/** 拖尾粒子的横向速度抖动（±{@link #TRAIL_DRIFT}，单位见 {@link #TRAIL_RISE}）。 */
	private static double drift(ServerLevel level) {
		return (level.getRandom().nextDouble() * 2.0D - 1.0D) * TRAIL_DRIFT;
	}

	/** 日志用的两位小数（本类自己的小工具，避免为了两行日志去引 String.format 全限定名）。 */
	private static String fmt(double value) {
		return String.format("%.2f", value);
	}
}

