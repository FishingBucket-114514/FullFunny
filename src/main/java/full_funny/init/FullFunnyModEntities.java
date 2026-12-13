/*
*    MCreator note: This file will be REGENERATED on each build.
*/
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Entity;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;

import full_funny.entity.IceEntity;

import full_funny.FullFunnyMod;

public class FullFunnyModEntities {
	public static final DeferredRegister<EntityType<?>> REGISTRY = DeferredRegister.create(Registries.ENTITY_TYPE, FullFunnyMod.MODID);
	public static final DeferredHolder<EntityType<?>, EntityType<IceEntity>> ICE = register("ice",
			EntityType.Builder.<IceEntity>of(IceEntity::new, MobCategory.MISC).setShouldReceiveVelocityUpdates(true).setTrackingRange(64).setUpdateInterval(1).sized(0.3f, 0.3f));
	// Start of user code block custom entities
	/**
	* 黑洞的视觉载体（渲染见 full_funny.client.BlackHoleRenderer）。
	*
	* <p>刻意放在 user code block 里，并且用全限定名而不用 import ——
	* MCreator 重新生成这个文件时会保留 user code block，但不会保留你自己加的 import。
	*
	* <p>noSave()：黑洞是临时物体，不会残留进存档。
	* updateInterval 取最大值：它永远不动，只需要同步半径（同步数据变化会立即发包，不受这个间隔限制）。
	*
	* <p><b>noSummon() 已删除（玩家要求「能在 /summon 里找到并召唤」）。</b>
	* 1.21.1 里 {@code EntityType.Builder#noSummon()} 只是把 {@code summon} 字段置 false，
	* 而 {@code /summon} 的<b>补全</b>（{@code SuggestionProviders.SUMMONABLE_ENTITIES}：
	* {@code BuiltInRegistries.ENTITY_TYPE.stream().filter(canSummon)}）与<b>执行</b>
	* （{@code SummonCommand} 三个 executes 分支都走 {@code ResourceArgument#getSummonableEntityType}，
	* 那里 {@code if (!canSummon()) throw ERROR_NOT_SUMMONABLE_ENTITY}）都按它过滤，
	* 所以带 noSummon 时「补全里没有、手打全名也报 not summonable」。
	* <b>noSave() 保留</b>：它控制的是 {@code canSerialize()}（会不会写进存档），与 /summon 无关。
	* 被 /summon 出来的黑洞半径是同步字段默认值 0（不画出来、也不参与任何逻辑），
	* 它的生命周期仍由 {@code IceHitProcedure} 里那条程序管理的链路负责（/kill 只会请求收缩）。
	*/
	public static final DeferredHolder<EntityType<?>, EntityType<full_funny.entity.BlackHoleEntity>> BLACK_HOLE = register("black_hole",
			EntityType.Builder.<full_funny.entity.BlackHoleEntity>of(full_funny.entity.BlackHoleEntity::new, MobCategory.MISC).sized(0.0F, 0.0F).clientTrackingRange(10).updateInterval(Integer.MAX_VALUE).noSave().fireImmune());
	/**
	* 「旋风发射器」实体（渲染见 full_funny.client.WhirlwindLauncherRenderer）。
	*
	* <p><b>★ 本单把它从 {@code PathfinderMob} 改回了普通 {@code Entity}</b>（玩家要求
	* 「实体没有生命值属性」）。只要它还是 {@code LivingEntity}，任何血条/tooltip 模组都能从
	* {@code getHealth()/getMaxHealth()} 读到血量并画出来；现在：
	* <pre>
	*   不是 LivingEntity / Mob  ⇒ 没有 getHealth()/getMaxHealth()/AttributeMap
	*   存档里不再有 Health 键   ⇒ /data get entity 看不到它
	*   因此这里<b>不再需要</b> EntityAttributeCreationEvent 的属性注册（已删）
	* </pre>
	* 「未绑定 = 绝对不动 + 精确对齐方块格」这个不变量仍然由三条一起保证：
	* 物理只由 {@code applyOwnPhysics()} 发起（未绑定时直接 return）、每刻清零速度、
	* 受不受重力只由 {@code isNoGravity()} 决定。
	* A* 寻路也仍然保留 —— 算法要的那个 {@code Mob} 由
	* {@code WhirlwindLauncherEntity#createPathTo()} 临时造一个「不进世界、不 tick 的宿主」来满足，
	* 用的还是同一个 {@code GroundPathNavigation}。
	* 详见 {@code WhirlwindLauncherEntity} 的类注释「本单第 1 条的结构性决定」。
	*
	* <p>它原来是方块 full_funny:whirlwind_launcher 的方块实体，现在改成实体。方块那一套已经
	* <b>彻底删除</b>（方块注册 / 方块实体 / 方块模型 / blockstate / 掉落表都移除了），
	* 只剩实体 + 一个用来放置它的普通物品（{@code FullFunnyModItems.WHIRLWIND_LAUNCHER}）。
	*
	* <p>和 BLACK_HOLE 一样放在 user code block 里并用全限定名 —— MCreator 重新生成这个文件时会保留
	* user code block，但不会保留你自己加的 import。
	*
	* <p>尺寸 <b>1.0 × 1.375</b>，<b>刻意不是 0</b>：面板上的右键（打开 GUI / 拴绳绑定）
	* 与左键（镐子回收）都要靠原版
	* {@code ProjectileUtil#getEntityHitResult} 命中它，而那个方法用的是
	* {@code getBoundingBox()}，尺寸为 0 的空盒永远不可能被射线打到。
	* <b>★ 本单</b>：{@code canBeCollidedWith()} 返回 {@code isBound()} —— <b>只有绑定中的发射器</b>
	* 才参与实体碰撞，玩家可以站在碰撞箱顶面（{@code y + 1.375}；模型 0.8 倍缩放后本体方块的
	* 可视顶面是 {@code y + 1.300}，风柱顶端只有 {@code y + 1.050}，所以玩家实际踩的是<b>方块</b>）上，
	* 并在它移动时被一起带着走；未绑定 / 已解绑的会被实体直接穿过，不会挡路。
	* 绑定时它会挡住玩家（原版只有船 / 潜影贝是这么做的）。这 1.0 的宽度也是 A*
	* {@code entityWidth = floor(1.0 + 1) = 2} 的来源（见 {@code WhirlwindLauncherEntity.PathHost}——
	* 改尺寸时要复核那个宿主的选型；A* 用的 {@code PathNavigationRegion} 不查实体碰撞，
	* 所以「变实心」不影响寻路）。
	*
	* <p>clientTrackingRange(10) = 160 格（单位为区块），updateInterval 用 <b>1</b>（每刻都发位置包）。
	* 原版 {@code ServerEntity#sendChanges}（1.21.1 第 121 行）把<b>全部</b>位置包与
	* {@code ClientboundSetEntityMotionPacket} 都放在
	* {@code if (this.tickCount % this.updateInterval == 0 || this.entity.hasImpulse || this.entity.getEntityData().isDirty())}
	* 这一个条件里。{@code updateInterval} 取 {@code Integer.MAX_VALUE} 时，只有「同步字段变化」
	* 或 {@code hasImpulse} 才会发包，而 {@code hasImpulse} 只由 {@code Entity#markHurt()} 置位
	* （本实体是 {@code isInvulnerable()} 的，永远不会被置位）—— 于是「稳稳跟着走」的那段时间里
	* 客户端几乎收不到位置更新，只能靠自己本地物理外推，看起来会「一顿一顿 / 停一下再窜一下」。
	* 后来从默认的 3 再降到 1，是因为<b>快速下落时点不中 / 触发不了</b>：
	* 飞行玩家站在发射器上、它自己也在自由落体，3 刻才来一次位置包意味着客户端的位置最多落后
	* 3 刻；服务端按「自己那份真实位置」做 4 格交互判定，下落越快、差得越远，
	* 左键 / 右键都会在服务端被拒（玩家说的「下落速度过快时无法触发」）。
	* 每刻发包 + {@code lerpTo} 在大位移时直接对齐（见 {@code WhirlwindLauncherEntity#lerpTo}）
	* 把这段误差压到一个包周期以内；服务端另有一个按速度放宽交互距离的兜底
	* （{@code ServerGamePacketListenerImplLauncherReachMixin}）。数值只影响发包频率，
	* 不影响服务端任何行为。
	* noSummon()：<b>已删除</b>（本单；玩家要求「能在 /summon 补全里找到并召唤」）。
	* 它原来写着「不给 /summon 用（放置走右键）」，而 1.21.1 的 {@code canSummon()} 同时卡住了
	* /summon 的补全（{@code SuggestionProviders.SUMMONABLE_ENTITIES}）与执行
	* （{@code ResourceArgument#getSummonableEntityType}），所以那一行让实体在 /summon 里
	* 「既看不见、也召不出来」。放置逻辑（{@code WhirlwindLauncherPlacement}）与 /summon 互不影响。
	* <b>不加 noSave()</b>：玩家没回收就退出游戏的话，实体本身会留在存档里
	* （出生刻也一起存，读档后不会重播放置动画）。
	* /summon 出来的实体走 {@code Entity#load}，NBT 里没有 SpawnTick ⇒ -1（不播放放置动画）、
	* 没有 BoundOwner ⇒ 未绑定（noPhysics、绝对不动），与「放下来但没拴绳」的状态一致。
	*/
	public static final DeferredHolder<EntityType<?>, EntityType<full_funny.entity.WhirlwindLauncherEntity>> WHIRLWIND_LAUNCHER = register("whirlwind_launcher",
			EntityType.Builder.<full_funny.entity.WhirlwindLauncherEntity>of(full_funny.entity.WhirlwindLauncherEntity::new, MobCategory.MISC).sized(1.0F, 1.375F).clientTrackingRange(10).updateInterval(1).fireImmune());

	/**
	 * 「飞盘」投掷物（渲染见 full_funny.client.ThrowingDiscRenderer）。
	 *
	 * <p>放在 user code block 里、用全限定名而不用 import —— MCreator 重新生成这个文件时会保留
	 * user code block，但不会保留自己加的 import。
	 *
	 * <p>MobCategory.MISC + 尺寸 0.5×0.25（飞盘本身很扁）；updateInterval 1 保证客户端插值平滑。
	 */
	public static final DeferredHolder<EntityType<?>, EntityType<full_funny.entity.ThrowingDiscEntity>> THROWING_DISC = register("throwing_disc",
			EntityType.Builder.<full_funny.entity.ThrowingDiscEntity>of(full_funny.entity.ThrowingDiscEntity::new, MobCategory.MISC).sized(0.5F, 0.25F).clientTrackingRange(8).updateInterval(1));

	/**
	 * 「忠诚环绕」飞盘 / 三叉戟（渲染见 full_funny.client.OrbitingDiscRenderer）。
	 *
	 * <p>没有碰撞、无重力、每刻直接按主人身边的角度重算位置；物品本体留在玩家背包里，
	 * 实体只负责环绕 / 攻击 / 渲染。尺寸与飞盘相同，方便 Jade / 准星选中。
	 */
	public static final DeferredHolder<EntityType<?>, EntityType<full_funny.entity.OrbitingDiscEntity>> ORBITING_DISC = register("orbiting_disc",
			EntityType.Builder.<full_funny.entity.OrbitingDiscEntity>of(full_funny.entity.OrbitingDiscEntity::new, MobCategory.MISC).sized(0.5F, 0.25F).clientTrackingRange(8).updateInterval(1).fireImmune());

	/**
	 * 「末影飞盘碰撞点残影」（渲染见 full_funny.client.DiscAfterimageRenderer）。
	 *
	 * <p>末影飞盘的飞行是模拟结算的，本体隐身；在每个模拟碰撞点留一个
	 * 对应状态的飞盘残影，让人看清它撞过哪儿。纯视觉：noSave()、无重力 /
	 * 无碰撞 / 不可攻击，5 刻后自行 discard。
	 */
	public static final DeferredHolder<EntityType<?>, EntityType<full_funny.entity.DiscAfterimageEntity>> DISC_AFTERIMAGE = register("disc_afterimage",
			EntityType.Builder.<full_funny.entity.DiscAfterimageEntity>of(full_funny.entity.DiscAfterimageEntity::new, MobCategory.MISC).sized(0.5F, 0.25F).clientTrackingRange(16).updateInterval(1).noSave().fireImmune());
	// End of user code block custom entities
	private static <T extends Entity> DeferredHolder<EntityType<?>, EntityType<T>> register(String registryname, EntityType.Builder<T> entityTypeBuilder) {
		// 26.1.2：EntityType.Builder#build(String) 换成了 build(ResourceKey<EntityType<?>>)；
		// DeferredRegister 的 Function<Identifier, …> 重载正好把「这次注册用的 Identifier」交给我们，
		// 由它拼出 ResourceKey（与 DeferredRegister.Entities#registerEntityType 内部做法一致）。
		return REGISTRY.register(registryname,
				key -> entityTypeBuilder.build(ResourceKey.create(Registries.ENTITY_TYPE, key)));
	}
}