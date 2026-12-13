package full_funny.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModMobEffects;
import full_funny.network.SculkBlindMessage;
import full_funny.network.SculkSilenceMessage;
import full_funny.util.DiscOrbit;
import full_funny.util.SculkDiscTraits;
import full_funny.util.SculkSonicDamageSource;

/**
 * <b>幽匿飞盘命中时的那一整套「幽匿」效果</b>，以及击杀结算（额外经验 / 蔓延 / 成就）。
 *
 * <h2>命中的瞬间（玩家原话逐条对应）</h2>
 * <ul>
 *   <li>「给予其 3 秒黑暗、失明」—— {@link MobEffects#DARKNESS} + {@link MobEffects#BLINDNESS} 各 60 刻；</li>
 *   <li>「取消其索敌，并在接下来的 3 秒内无法索敌」——
 *       立刻用 {@link #purgeOwnerAggro} 强制清掉<b>对主人的全部仇恨</b>（当前目标 / lastHurtByMob /
 *       lastHurtByPlayer / 中立生物的持久怒气 / 监守者愤怒 / Brain 的 ATTACK_TARGET），
 *       并在 {@link #TARGET_LOCK} 挂一个 60 刻窗口：{@link LivingChangeTargetEvent} 拦下新目标，
 *       {@link #onEntityTick} 每 tick 再复查一次（Brain 型生物不走 {@code Mob#setTarget}）；</li>
 *   <li>「停止所有播放的声音静音，并播放所有玩家都能听到的圆盘命中的声音 0.3」——
 *       {@link SculkSilenceMessage#broadcast}（客户端静音 0.3 秒 + 放一声命中音）；</li>
 *   <li>幽匿音效与粒子：{@code SCULK_SOUL} 从被击中者身上飘起来，位置在命中点；</li>
 *   <li>攻击累计：<b>每次发射最多 +1</b>（连穿多只 / 连砸多轮都只算一次）。
 *       满 8 次后不再往上加 —— <b>下一次右键出手本身改为发一道音波</b>
 *       （见 {@code SculkThrowingDiscItem#fireSonic}，不扔飞盘、发完立刻清零）。</li>
 * </ul>
 *
 * <h2>击杀的瞬间</h2>
 * <ul>
 *   <li><b>经验托管</b>：把「原版该掉的经验球 + 15% 额外」一起记到飞盘上，
 *       地上不再掉经验球；飞盘正常飞回时才把这份经验加给玩家；中途被摧毁则在原地爆成经验球。
 *       音波击杀没有飞盘飞行过程，直接加给玩家；</li>
 *   <li><b>形态二（幽匿蔓延）</b>：以尸体为中心把可替换方块换成幽匿块，并给主人发成就「它蔓延了」。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class SculkDiscEffects {

	/** 黑暗 / 失明 / 禁止索敌的时长（刻）：玩家指定 3 秒。 */
	public static final int EFFECT_TICKS = 60;

	/**
	 * 幽匿飞盘命中<b>监守者</b>时的索敌封锁（刻）：玩家指定 5 秒。
	 *
	 * <p>封锁结束后才把主人写回 {@code ROAR_TARGET}，让它在「重新索敌」那一刻
	 * 重新播一次发现敌人的嘶吼动画 —— 而不是命中瞬间就吼。
	 */
	public static final int WARDEN_LOCK_TICKS = 100;

	/** 击杀额外经验的比例（玩家指定 15%）。 */
	private static final double BONUS_XP_RATIO = 0.15D;

	/** 蔓延的半径（格，水平）。 */
	private static final int SPREAD_RADIUS = 4;

	/** 蔓延尝试替换的方块数上限（越多越像「炸开一片」）。 */
	private static final int SPREAD_ATTEMPTS = 56;

	/**
	 * 成就 id：<b>原版「它蔓延了」</b>（{@code minecraft:adventure/kill_mob_near_sculk_catalyst}）。
	 *
	 * <p>玩家要求直接用原版成就，不额外加一个模组成就 —— 所以这里指向原版 holder，
	 * 幽匿蔓延时给它记上原版的 criterion。
	 */
	private static final Identifier SPREAD_ADVANCEMENT =
			Identifier.withDefaultNamespace("adventure/kill_mob_near_sculk_catalyst");

	/** 原版「它蔓延了」的 criterion 名（见 {@code minecraft:kill_mob_near_sculk_catalyst} 触发器）。 */
	private static final String SPREAD_CRITERION = "kill_mob_near_sculk_catalyst";

	/** 被幽匿「锁住索敌」的生物 → 封锁窗口（截止刻 + 主人 UUID）。 */
	private static final Map<UUID, AggroLock> TARGET_LOCK = new HashMap<>();

	/** 监守者 → 5 秒封锁结束该重新嘶吼的时刻（截止刻 + 主人 UUID）。 */
	private static final Map<UUID, AggroLock> WARDEN_ROAR_PENDING = new HashMap<>();

	/**
	 * 监守者 5 秒封锁写入实体 persistent data 的键（区块重载后恢复用）。
	 *
	 * <p>内存表 {@link #TARGET_LOCK} / {@link #WARDEN_ROAR_PENDING} 不随存档保存；
	 * 玩家走远、区块卸载再回来时，如果不把状态写进实体本身，5 秒封锁就会丢。
	 * 这里用 {@code gameTime} 作为绝对截止刻，重载后由 {@link #onEntityTick} 恢复。
	 */
	private static final String PERSIST_LOCK_UNTIL = "full_funny_warden_lock_until";
	private static final String PERSIST_ROAR_OWNER = "full_funny_warden_roar_owner";

	/**
	 * 一次「仇恨封锁」窗口。
	 *
	 * @param until 封锁到哪一刻（游戏刻）
	 * @param owner 幽匿飞盘 / 环绕体的主人 UUID —— 窗口内每 tick 强制清掉「对主人的仇恨」；
	 *              没记到主人时为 {@code null}，只做全局索敌封锁
	 */
	private record AggroLock(long until, @Nullable UUID owner) {
	}

	/** 玩家手持幽匿盘近战的触发冷却：玩家 UUID → 下次可触发的游戏刻。 */
	private static final Map<UUID, Long> PLAYER_AGGRO_COOLDOWN = new HashMap<>();

	private SculkDiscEffects() {
	}

	// ------------------------------------------------------------------
	// 命中
	// ------------------------------------------------------------------

	/**
	 * 幽匿飞盘本体命中一次生物后的全部效果。
	 *
	 * @param disc   打中人的那枚飞盘
	 * @param target 被打中的生物
	 * @param hitPos 命中点（粒子 / 静音声都以它为中心）
	 */
	public static void onSculkHit(ServerLevel level, ThrowingDiscEntity disc,
			LivingEntity target, Vec3 hitPos) {
		// 扔出去的飞盘：沿用原逻辑（载体栈 + 本趟只能 +1 + 同步）
		// ★ 主人一并传进去：命中后要强制清掉「对主人的仇恨」，并在 3 秒内每 tick 复查。
		onSculkHit(level, target, disc.getOwner(), hitPos, disc.sculkCarrierStack(),
				disc.consumeSculkScore(), disc::syncSculkCarrier);
	}

	/**
	 * 幽匿命中效果（<b>与实体类型解耦</b>的版本）。
	 *
	 * <p>跟随形态（{@code OrbitingDiscEntity}）和投掷形态共用这一套，
	 * 效果包括：黑暗 + 失明、清仇恨并静默 3 秒、静音广播、幽匿粒子、攻击累计 +1。
	 *
	 * @param carrier    物品栏里那枚幽匿飞盘（用于累计攻击数；空栈表示不计）
	 * @param owner      飞盘 / 环绕体的主人（用于「强制删除对主人的仇恨」；{@code null} 表示没记到）
	 * @param countAttack 本趟是否还能 +1（投掷形态每趟只放行一次；环绕形态恒为 true 由调用方决定）
	 * @param onCounted   真正 +1 之后的回调（用于把改动同步回客户端），可为 {@code null}
	 */
	public static void onSculkHit(ServerLevel level, LivingEntity target, @Nullable Entity owner,
			Vec3 hitPos, ItemStack carrier, boolean countAttack, @Nullable Runnable onCounted) {
		target.addEffect(new MobEffectInstance(MobEffects.DARKNESS, EFFECT_TICKS, 0, false, false, true));
		// ★ 幽匿失明的实现回到「原版失明机制」：必须给原版 BLINDNESS，
		//   原版 FogRenderer 的 BlindnessFogEnvironment 才会 applicable，
		//   才会把雾距写进 FogData UBO —— 这才是「以玩家为中心的球形可见区」
		//   （近处可见、远处黑）。单纯给自定义效果是做不到这一点的。
		//   ★ 用标准 amplifier=0，与普通失明药水完全同参 —— 不改动原版失明的任何行为。
		//   区分「幽匿失明」只靠下面的 ENCLOSURE 效果：客户端两个雾 mixin 与后处理
		//   全部用 SculkBlindnessClient.isActive() 判定，只有挂了幽闭才生效；
		//   普通失明药水（没有幽闭）一律走原版，不受黑白滤镜 / 黑雾影响。
		target.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, EFFECT_TICKS, 0, false, false, true));
		// 「幽闭」作为独立效果保留：给玩家看的名字 / 图标 / 客户端是幽匿失明的判定锚点。
		target.addEffect(new MobEffectInstance(
				FullFunnyModMobEffects.ENCLOSURE, EFFECT_TICKS, 0, false, false, true));
		// ★ 玩家要求：幽匿失明是「画面黑白滤镜 + 只能看见 0.75 格」，原版失明没有这个渲染。
		//   只通知被打中的玩家本人，其他玩家不受影响（网络消息同时也是客户端判定的兜底窗口）。
		if (target instanceof ServerPlayer blinded) {
			SculkBlindMessage.send(blinded, EFFECT_TICKS);
		}

		// ★ 取消索敌 + 一段时间内不许重新锁人（「攻击不会吸引仇恨」）。
		//   ★★ 玩家追加要求：还要<b>强制删除对主人的仇恨</b> —— 目标 / lastHurtByMob /
		//   中立生物的持久怒气 / 监守者的愤怒 / Brain 的 ATTACK_TARGET 全部清掉，
		//   并在封锁窗口内每 tick 复查（Brain 型生物不走 Mob#setTarget，光靠事件取消拦不住）。
		//   普通生物 3 秒；<b>监守者 5 秒</b>（玩家指定）。
		boolean wardenHit = target instanceof Warden;
		int lockTicks = wardenHit ? WARDEN_LOCK_TICKS : EFFECT_TICKS;
		purgeOwnerAggro(level, target, owner, lockTicks);

		// ★ 幽匿飞盘命中监守者：这一刻先<b>彻底失去目标</b>（连同 ROAR_TARGET / 怒气 / 姿态
		//   全部清掉），但<b>不立刻吼</b>；5 秒封锁结束、重新索敌时才把主人写回 ROAR_TARGET，
		//   让「发现敌人 → 嘶吼」那一段动画重新播一遍。
		if (target instanceof Warden warden) {
			clearWardenTargeting(warden, owner);
			if (owner != null) {
				WARDEN_ROAR_PENDING.put(warden.getUUID(),
						new AggroLock(level.getGameTime() + lockTicks, owner.getUUID()));
			}
			// ★ 写进实体持久数据：区块卸载 / 重进后由 onEntityTick 恢复封锁与「到期嘶吼」。
			persistWardenLock(warden, level.getGameTime() + lockTicks, owner);
		}

		// ★ 静音 0.3 秒 + 所有玩家都能听到的一声圆盘命中
		SculkSilenceMessage.broadcast(level, hitPos);

		// ★ 静音只发生在「听觉」层面：振动照旧从这里发出去。
		//   玩家要求「让监守者以当地为声源进行 AI 活动」—— 幽匿感测体 / 监守者听的从来不是
		//   客户端放出来的声音，而是 {@link GameEvent}。不补这一下的话，整段静音对监守者
		//   等于什么都没发生；补了之后它会把这个命中点当成声源，过来查看 / 起疑。
		//   用 {@code PROJECTILE_LAND}：它在 {@code #warden_can_listen} 里，语义也正好是
		//   「有东西砸到这儿了」。
		level.gameEvent(null, GameEvent.PROJECTILE_LAND, hitPos);

		level.sendParticles(ParticleTypes.SCULK_SOUL, hitPos.x, hitPos.y + 0.4D, hitPos.z,
				10, 0.3D, 0.4D, 0.3D, 0.02D);
		level.sendParticles(ParticleTypes.SCULK_CHARGE_POP, hitPos.x, hitPos.y + 0.3D, hitPos.z,
				6, 0.25D, 0.25D, 0.25D, 0.0D);

		// ★ 攻击累计：
		//   现在音波在「满条后下一次出手」时就直接发出（见 SculkThrowingDiscItem.fireSonic），
		//   不再在命中时追加。所以这里只负责 +1，而且「每次发射最多加 1 点」
		//   （disc.consumeSculkScore 本趟只放行一次）。
		//   本枚飞盘已经满条（等着下一次出手发音波）时就不再往上加，停在 8。
		if (carrier == null || carrier.isEmpty() || SculkDiscTraits.isFull(carrier)) {
			return;
		}
		if (countAttack) {
			SculkDiscTraits.setAttacks(carrier, SculkDiscTraits.attacks(carrier) + 1);
			if (onCounted != null) {
				onCounted.run();
			}
		}
	}

	/** 生物想换目标时：还在「幽匿静默」窗口里就把新目标拦下来（清空目标仍放行）。 */
	@SubscribeEvent
	public static void onChangeTarget(LivingChangeTargetEvent event) {
		LivingEntity entity = event.getEntity();
		if (!(entity.level() instanceof ServerLevel level)) {
			return;
		}
		AggroLock lock = TARGET_LOCK.get(entity.getUUID());
		if (lock == null) {
			return;
		}
		if (level.getGameTime() > lock.until()) {
			TARGET_LOCK.remove(entity.getUUID());
			return;
		}
		// ★ 只拦「锁上新目标」。把目标设成 {@code null}（我们自己清仇恨时就在这么做）必须放行，
		//   否则 {@link #onEntityTick} 里的 {@code mob.setTarget(null)} 会被这条规则自己取消掉，
		//   目标永远清不掉。
		if (event.getNewAboutToBeSetTarget() != null) {
			event.setCanceled(true);
		}
	}

	/**
	 * <b>忠诚跟随的幽匿飞盘借给玩家的近战特殊攻击</b>。
	 *
	 * <p>★ 与飞盘飞行命中完全同步：直接走 {@link #onSculkHit}，黑暗 / 失明、清仇恨并
	 * 静默、静音广播、幽匿粒子一次给全（音波也走同一条）。不再只清一个 target。
	 *
	 * <p>玩家要求「不可叠加」：多个跟随幽匿盘同时就绪也只触发一次，然后按最短冷却
	 * 进入 CD；效果等级取所有跟随幽匿盘里最高的忠诚。
	 *
	 * <p>★ 玩家最新规则（bug 修复）：<b>只有真正在环绕（跟随）中的幽匿盘</b>才借出这一下。
	 * 仅仅把幽匿盘拿在手里、没有部署（{@code orbit_deployed}）时，近战攻击
	 * <b>不会</b>触发飞盘命中时的整套幽匿效果 —— 黑暗 / 失明、清仇恨、静音、粒子
	 * 都属于飞盘本身的远程命中，不能靠空手 / 拿盘平A白拿一次。
	 * 只有真正的近战直击（directEntity = 玩家）才算。
	 */
	@SubscribeEvent
	public static void onSculkPlayerMelee(LivingDamageEvent.Post event) {
		if (!(event.getEntity().level() instanceof ServerLevel level)) {
			return;
		}
		LivingEntity victim = event.getEntity();
		if (!(event.getSource().getEntity() instanceof ServerPlayer player)) {
			return;
		}
		if (event.getSource().getDirectEntity() != player) {
			return;
		}

		// ★ 不再从主手取「未跟随的幽匿盘」：手持近战不该触发远程命中效果。
		int loyalty = 0;
		int cooldownTicks = Integer.MAX_VALUE;
		ItemStack carrier = ItemStack.EMPTY;
		for (OrbitingDiscEntity disc : DiscOrbit.orbiters(player)) {
			ItemStack stack = disc.getStack();
			if (!SculkDiscTraits.isSculkDisc(stack) || disc.getLoyalty() <= 0) {
				continue;
			}
			loyalty = Math.max(loyalty, disc.getLoyalty());
			cooldownTicks = Math.min(cooldownTicks, meleeCooldownTicks(disc.getLoyalty()));
			if (carrier.isEmpty()) {
				carrier = stack;
			}
		}
		if (loyalty <= 0) {
			return;
		}

		long now = level.getGameTime();
		Long until = PLAYER_AGGRO_COOLDOWN.get(player.getUUID());
		if (until != null && now < until) {
			return;
		}
		PLAYER_AGGRO_COOLDOWN.put(player.getUUID(), now + cooldownTicks);

		// 与飞行命中 / 环绕命中 / 音波同一套效果；countAttack=false：借给近战的这一下不攒条。
		onSculkHit(level, victim, player, victim.getBoundingBox().getCenter(), carrier, false, null);
	}

	/** 借给玩家近战的幽匿特殊攻击冷却：忠诚 I 10 秒，II+ 5 秒。 */
	private static int meleeCooldownTicks(int loyalty) {
		return loyalty <= 1 ? 20 * 10 : 20 * 5;
	}

	/**
	 * 解除幽匿遗留的「3 秒不许索敌」锁。
	 *
	 * <p>只有幽匿命中才该锁住目标；下一趟如果是<b>没有借到幽匿攻击</b>的普通飞盘命中同一只怪，
	 * 必须先把残留的锁清掉，否则 {@link #onChangeTarget} 会把 {@code HurtByTargetGoal}
	 * 重新锁人的动作全cancel，表现为「打了怪但怪不追我」——这正是玩家的 bug 反馈。
	 */
	public static void unlockTarget(LivingEntity target) {
		TARGET_LOCK.remove(target.getUUID());
		WARDEN_ROAR_PENDING.remove(target.getUUID());
		if (target instanceof Warden warden) {
			clearPersistentWardenLock(warden);
		}
	}

	/** 把监守者的 5 秒封锁写进实体 persistent data（随区块存档保存）。 */
	private static void persistWardenLock(Warden warden, long until, @Nullable Entity owner) {
		var data = warden.getPersistentData();
		data.putLong(PERSIST_LOCK_UNTIL, until);
		if (owner != null) {
			data.putString(PERSIST_ROAR_OWNER, owner.getUUID().toString());
		} else {
			data.remove(PERSIST_ROAR_OWNER);
		}
	}

	/** 清掉监守者身上的 5 秒封锁持久数据。 */
	private static void clearPersistentWardenLock(Warden warden) {
		var data = warden.getPersistentData();
		data.remove(PERSIST_LOCK_UNTIL);
		data.remove(PERSIST_ROAR_OWNER);
	}

	/**
	 * 区块重载后，把监守者身上的持久封锁恢复回内存表。
	 *
	 * <p>只在内存表里没有这一条时恢复（避免覆盖刚命中时写入的更新状态）；
	 * 已经过期的条目直接清掉，不再补吼。
	 */
	private static void restoreWardenLock(ServerLevel level, Warden warden) {
		var data = warden.getPersistentData();
		long until = data.getLongOr(PERSIST_LOCK_UNTIL, 0L);
		if (until <= 0L) {
			return;
		}
		if (level.getGameTime() >= until) {
			clearPersistentWardenLock(warden);
			return;
		}
		UUID id = warden.getUUID();
		if (TARGET_LOCK.containsKey(id)) {
			return;
		}
		UUID ownerId = parseUuid(data.getStringOr(PERSIST_ROAR_OWNER, ""));
		TARGET_LOCK.put(id, new AggroLock(until, ownerId));
		if (ownerId != null) {
			WARDEN_ROAR_PENDING.put(id, new AggroLock(until, ownerId));
		}
	}

	/** 宽松解析 UUID：空串 / 损坏的字符串返回 {@code null}。 */
	@Nullable
	private static UUID parseUuid(String value) {
		if (value == null || value.isEmpty()) {
			return null;
		}
		try {
			return UUID.fromString(value);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	/**
	 * <b>「这一下不引仇恨」</b>：清掉目标与「谁打了我」的记录，
	 * 并可选地在 {@code ticks} 刻内禁止重新锁人 + 强制清掉对主人的仇恨（0 = 只清当次）。
	 *
	 * <p>环绕形态的幽匿飞盘用它实现「攻击不引仇恨」；玩家手持幽匿盘近战时
	 * 也走这里，额外按忠诚给监守者 1.5 / 3 / 5 秒的「失去目标」。
	 *
	 * @param owner 仇恨的主人（窗口内每 tick 复查「有没有重新恨上他」）；可为 {@code null}
	 */
	public static void suppressAggro(ServerLevel level, LivingEntity target, @Nullable Entity owner, int ticks) {
		purgeOwnerAggro(level, target, owner, ticks);
	}

	/**
	 * <b>强制删除对主人的仇恨，并在 {@code ticks} 刻内不许再恨上主人</b>。
	 *
	 * <p>「删除」不只是 {@code setTarget(null)} —— 仇恨在 26.1.2 里至少存在四个地方，
	 * 少清一个，3 秒一过或者下一 tick 就会原样捡回来：
	 * <ol>
	 *   <li>{@code Mob#setTarget} 的当前目标；</li>
	 *   <li>{@code lastHurtByMob} / {@code lastHurtByPlayer} —— {@code HurtByTargetGoal}
	 *       就是靠它反咬的，而且玩家那条是<b>独立字段</b>；</li>
	 *   <li><b>中立生物</b>（僵尸猪灵 / 狼 / 蜜蜂 / 铁傀儡）的持久怒气
	 *       （{@code NeutralMob#getPersistentAngerTarget}），它会在窗口结束后自己恢复仇恨；</li>
	 *   <li><b>Brain 型生物</b>（猪灵 / 疣猪兽 / 监守者）的 {@code ATTACK_TARGET} 记忆 ——
	 *       这类生物<b>不经过</b> {@code Mob#setTarget}，{@code LivingChangeTargetEvent} 也拦不到。</li>
	 * </ol>
	 *
	 * <p>监守者的「愤怒值」单独记在 {@code AngerManagement} 里，命中主人时一并 {@code clearAnger}。
	 *
	 * <p>窗口内由 {@link #onEntityTick} 每 tick 复查一次最终状态（兜住 Brain 直接写记忆的情况）。
	 */
	public static void purgeOwnerAggro(ServerLevel level, LivingEntity target,
			@Nullable Entity owner, int ticks) {
		// 谁打了我：先抹掉，否则 3 秒锁定一过 HurtByTargetGoal 会照着它把仇恨捡回来。
		target.setLastHurtByMob(null);
		if (target instanceof Mob mob) {
			mob.setTarget(null);
			mob.setAggressive(false);
			// 玩家专用字段（僵尸 / 骷髅的追击 AI 会读）是独立的，单独清。
			mob.setLastHurtByPlayer((Player) null, 0);
			// 中立生物的怒气是持久化的：只清 target 的话，窗口一结束它又恨你。
			if (mob instanceof NeutralMob neutral) {
				neutral.stopBeingAngry();
			}
			// 监守者：愤怒值单独记，命中主人时彻底清掉对他的那一份。
			if (mob instanceof Warden warden && owner != null) {
				warden.clearAnger(owner);
			}
			// Brain 型生物：攻击目标在记忆里，直接抹掉。
			Brain<?> brain = mob.getBrain();
			if (brain != null) {
				brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
			}
		}

		if (ticks <= 0) {
			return;
		}
		// 顺手清理过期条目：这张表只记「窗口内不许恨主人」，不清会随战斗次数一直涨。
		if (TARGET_LOCK.size() > 256) {
			long now = level.getGameTime();
			TARGET_LOCK.entrySet().removeIf(entry -> entry.getValue().until() < now);
		}
		TARGET_LOCK.put(target.getUUID(),
				new AggroLock(level.getGameTime() + ticks, owner == null ? null : owner.getUUID()));
	}

	/**
	 * <b>幽匿飞盘命中监守者：完全重置它的索敌，并让它重新播一遍「发现敌人 → 吼叫」。</b>
	 *
	 * <h3>为什么这样就能重新吼</h3>
	 * 监守者的行为不是 goal，而是 Brain 活动：{@code WardenAi#updateActivity} 每 tick 用
	 * {@code setActiveActivityToFirstValid([EMERGE, DIG, ROAR, FIGHT, INVESTIGATE, SNIFF, IDLE])}
	 * 挑第一个<b>记忆条件满足</b>的活动。{@code Roar} 行为的条件正是：
	 * <ul>
	 *   <li>{@code ROAR_TARGET} 存在；</li>
	 *   <li>{@code ATTACK_TARGET} 不存在（一旦有攻击目标就走 FIGHT，不会再吼）。</li>
	 * </ul>
	 * 所以「清掉攻击目标 + 把主人写回 ROAR_TARGET」下个 AI tick 就会进入 ROAR 活动，
	 * 播放冲敌人吼叫的动画（{@code Pose.ROARING} + {@code roarAnimationState}）与音效，
	 * 并在 {@code Roar#start} 里对目标加一份怒气 —— 和它第一次发现玩家时完全一样。
	 *
	 * <p>必须连 {@code ROAR_SOUND_COOLDOWN} / {@code ROAR_SOUND_DELAY} 一起清：
	 * 上一次吼叫留下的冷却会让新的一次只剩动作没有声音。
	 *
	 * <p>愤怒值也要清零（主人 + 当前最愤怒的对象）：否则它会立刻重新满足 FIGHT 的条件，
	 * ROAR 还没轮到就被打断。
	 */
	private static void resetWardenAggro(Warden warden, @Nullable Entity owner) {
		clearWardenTargeting(warden, owner);
		// 重新「发现敌人」：把主人写回 ROAR_TARGET，ROAR 活动下 tick 自动接管。
		if (owner instanceof LivingEntity living) {
			warden.getBrain().setMemory(MemoryModuleType.ROAR_TARGET, living);
		}
	}

	/** 只把监守者<b>打回「没有目标」的干净状态</b>，不重新写 ROAR_TARGET（不吼）。 */
	private static void clearWardenTargeting(Warden warden, @Nullable Entity owner) {
		Brain<?> brain = warden.getBrain();
		// 1) 清掉索敌 / 吼叫 / 行走的记忆（eraseMemory 对未注册记忆安全，不会抛异常）
		brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
		brain.eraseMemory(MemoryModuleType.ROAR_TARGET);
		brain.eraseMemory(MemoryModuleType.ROAR_SOUND_COOLDOWN);
		brain.eraseMemory(MemoryModuleType.ROAR_SOUND_DELAY);
		brain.eraseMemory(MemoryModuleType.WALK_TARGET);
		brain.eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);

		// 2) 怒气清零：主人一份 + 当前最愤怒的那一份，尽量回到 CALM
		if (owner != null) {
			warden.clearAnger(owner);
		}
		warden.getAngerManagement().getActiveEntity().ifPresent(warden::clearAnger);

		// 3) 姿态归位：上一次吼叫 / 嗅探的姿势没退掉的话，动画会一直卡在那个 pose
		//    （26.1.2 没有 {@code Pose.DEFAULT}，站立就是 {@link Pose#STANDING}）
		if (warden.getPose() == Pose.ROARING || warden.getPose() == Pose.SNIFFING) {
			warden.setPose(Pose.STANDING);
		}

	}

	/**
	 * 封锁窗口内<b>每 tick 复查一次</b>「有没有重新恨上主人」。
	 *
	 * <p>为什么不能只靠 {@link #onChangeTarget}：它拦的是 {@code Mob#setTarget}，而 Brain 型生物
	 * 的攻击目标是行为直接写进 {@code ATTACK_TARGET} 记忆的，根本不走那个方法。
	 * 这里直接看最终状态：当前目标 / {@code lastHurtByMob} / 中立怒气 / Brain 记忆，
	 * 任何一条指向主人就清掉 —— 这样无论目标是被哪种 AI 设上去的，3 秒内都恨不起来。
	 */
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		if (!(mob.level() instanceof ServerLevel level)) {
			return;
		}

		// ★ 区块重载后先把监守者身上的持久封锁恢复到内存表（不恢复的话，玩家走远再回来
		//   5 秒封锁就丢了）。放在最前面，后面的「到期嘶吼」「每 tick 清目标」才有数据可用。
		if (mob instanceof Warden warden) {
			restoreWardenLock(level, warden);
		}

		// ★ 监守者的 5 秒封锁到期：此刻才重新「发现敌人」并播嘶吼动画。
		AggroLock pending = WARDEN_ROAR_PENDING.get(mob.getUUID());
		if (pending != null && level.getGameTime() >= pending.until()) {
			WARDEN_ROAR_PENDING.remove(mob.getUUID());
			if (mob instanceof Warden warden) {
				clearPersistentWardenLock(warden);
				Entity owner = pending.owner() == null
						? null : level.getEntityInAnyDimension(pending.owner());
				if (owner != null && owner.level() == level) {
					resetWardenAggro(warden, owner);
				}
			}
		}

		if (TARGET_LOCK.isEmpty()) {
			return;
		}
		AggroLock lock = TARGET_LOCK.get(mob.getUUID());
		if (lock == null) {
			return;
		}
		if (level.getGameTime() >= lock.until()) {
			TARGET_LOCK.remove(mob.getUUID());
			if (mob instanceof Warden warden) {
				clearPersistentWardenLock(warden);
			}
			return;
		}
		// ★ 监守者的 5 秒禁索敌要<b>彻底</b>：Brain 的愤怒 / 振动可能在封锁窗口里
		//   把它重新锁到别的玩家身上（不只是主人），所以窗口内每 tick 把攻击目标、
		//   吼叫目标与姿态一起清掉；窗口一结束才由上面的 ROAR_PENDING 重新「发现敌人」。
		if (mob instanceof Warden warden) {
			Brain<?> brain = warden.getBrain();
			warden.setTarget(null);
			brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
			brain.eraseMemory(MemoryModuleType.ROAR_TARGET);
			if (warden.getPose() == Pose.ROARING || warden.getPose() == Pose.SNIFFING) {
				warden.setPose(Pose.STANDING);
			}
		}
		UUID ownerId = lock.owner();
		if (ownerId == null) {
			return;
		}
		Entity owner = level.getEntityInAnyDimension(ownerId);
		if (owner == null || owner.level() != level) {
			return;
		}

		if (mob.getTarget() == owner) {
			mob.setTarget(null);   // onChangeTarget 只拦非 null 目标，这个清空能过
		}
		if (mob.getLastHurtByMob() == owner) {
			mob.setLastHurtByMob(null);
		}
		if (mob instanceof NeutralMob neutral) {
			var anger = neutral.getPersistentAngerTarget();
			if (anger != null && ownerId.equals(anger.getUUID())) {
				neutral.stopBeingAngry();
			}
		}
		Brain<?> brain = mob.getBrain();
		// ★ 必须用 {@code getMemoryInternal}：{@code getMemory} 走的是
		//   {@code getMemorySlot}，对<b>没有注册这条记忆</b>的生物（史莱姆 / 蝙蝠 / 绝大多数
		//   非 Brain 生物）会直接抛 {@code IllegalStateException: Unregistered memory fetched}，
		//   而且是在 {@code EntityTickEvent} 里抛 —— 会直接把服务器 tick 崩掉（已实测）。
		//   {@code getMemoryInternal} / {@code eraseMemory} 用的是 {@code getMemorySlotIfPresent}，
		//   未注册时返回 empty / 什么都不做，安全。
		// ★ 26.1.2 的 getMemoryInternal 在「没注册这条记忆」时返回 <b>null</b>（不是
		//   Optional.empty()）—— 史莱姆等生物就是这样，直接 .orElse 会 NPE 崩服务器 tick。
		var attackTarget = brain == null ? null : brain.getMemoryInternal(MemoryModuleType.ATTACK_TARGET);
		if (attackTarget != null && attackTarget.orElse(null) == owner) {
			brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
		}
	}

	// ------------------------------------------------------------------
	// 击杀
	// ------------------------------------------------------------------

	/**
	 * 幽匿飞盘打死生物：按形态结算「额外经验」或「幽匿蔓延」。
	 *
	 * <p>为什么挂在 {@link LivingDeathEvent} 而不是在 {@code hurtServer} 之后自己判
	 * {@code !isAlive()}：伤害可能来自火焰 / 摔落等延迟来源，只有在
	 * 「死亡真正发生」这一刻拿到的 {@code getSource().getDirectEntity()} 才是准确的归因。
	 */
	@SubscribeEvent
	public static void onDeath(LivingDeathEvent event) {
		LivingEntity dead = event.getEntity();
		if (!(dead.level() instanceof ServerLevel level)) {
			return;
		}

		// 三种来源都要结算：
		//   ① 飞盘砸死（幽匿本体）：directEntity 是 ThrowingDiscEntity（扔出去的）；
		//   ② 跟随形态砸死：directEntity 是 OrbitingDiscEntity；
		//   ③ 音波打死：满条那一下不扔盘，directEntity 是玩家，靠伤害源上的 carrier 认。
		ThrowingDiscEntity disc = null;
		// 跟随形态没有「托管的经验」，用 null 区分
		OrbitingDiscEntity orbiter = null;
		ItemStack carrier;
		boolean sonic = event.getSource() instanceof SculkSonicDamageSource;
		if (sonic) {
			carrier = ((SculkSonicDamageSource) event.getSource()).carrier();
		} else if (event.getSource().getDirectEntity() instanceof ThrowingDiscEntity thrown
				&& thrown.isSculkPower()) {
			disc = thrown;
			carrier = disc.sculkCarrierStack();
		} else if (event.getSource().getDirectEntity() instanceof OrbitingDiscEntity orbiting) {
			orbiter = orbiting;
			// 跟随形态的物品栈就是结算用的那份（含 orbit 组件），直接取
			carrier = orbiting.getStack().copy();
			if (!SculkDiscTraits.isSculkDisc(carrier)) {
				return;
			}
		} else {
			return;
		}
		if (carrier.isEmpty()) {
			return;
		}

		// 凶手（结算经验 / 成就用）：飞盘击杀取盘主；音波击杀取伤害源上的玩家。
		// disc 可能是 null（跟随形态），此时从环绕体取主人
		Entity owner = sonic
				? event.getSource().getEntity()
				: (disc != null ? disc.getOwner() : (orbiter != null ? orbiter.getOwner() : null));

		// ★ 借用攻击已移除：飞盘只可能是幽匿本体（音波也只由本体放），不再有借用冷却。

		// ★ 经验托管（玩家要求）：
		//   1. 击杀时算出「原版本该掉的经验球 + 幽匿 15% 额外」，一起记到飞盘上；
		//   2. 地上不再生成经验球（skipDropExperience）；
		//   3. 飞盘正常飞回 → returnToOwner 把托管的经验直接加给玩家；
		//      中途被摧毁 → ThrowingDiscEntity#remove 就地爆成经验球，经验不会丢。
		//   音波击杀没有飞盘实体承载，那枚幽匿盘就在玩家手上（等于已经「飞回」），
		//   所以直接把这份经验加给玩家。
		int reward = dead.getExperienceReward(level, owner);
		int bonus = reward <= 0 ? 0 : Math.max(1, (int) Math.ceil(reward * BONUS_XP_RATIO));
		int carried = reward + bonus;
		if (carried > 0) {
			dead.skipDropExperience();
			if (sonic || disc == null) {
				// 音波 / 跟随形态：没有飞盘实体承载托管经验，直接加给玩家
				if (owner instanceof ServerPlayer player) {
					player.giveExperiencePoints(carried);
				}
			} else {
				disc.addBonusXp(carried);
			}
		}

		if (SculkDiscTraits.isSpread(carrier)) {
			spreadSculk(level, dead.blockPosition());
			awardSpread(level, owner);
		}
	}

	/**
	 * 幽匿蔓延：以尸体为中心，把周围的 {@link BlockTags#SCULK_REPLACEABLE} 方块换成幽匿块。
	 *
	 * <p>不碰「有实体站着的那一格」，也不碰非可替换方块（矿石 / 箱子 / 基岩）—— 蔓延只吃土石，
	 * 不会把玩家的建筑吃掉。
	 */
	private static void spreadSculk(ServerLevel level, BlockPos center) {
		RandomSource random = level.getRandom();
		for (int i = 0; i < SPREAD_ATTEMPTS; i++) {
			BlockPos pos = center.offset(
					random.nextInt(SPREAD_RADIUS * 2 + 1) - SPREAD_RADIUS,
					random.nextInt(5) - 2,
					random.nextInt(SPREAD_RADIUS * 2 + 1) - SPREAD_RADIUS);
			if (!level.isLoaded(pos)) {
				continue;
			}
			BlockState state = level.getBlockState(pos);
			if (!state.is(BlockTags.SCULK_REPLACEABLE)) {
				continue;
			}
			// 有实体站在这格里就不换（避免把怪 / 玩家封进方块）
			if (!level.getEntities((Entity) null, new AABB(pos), Entity::isAlive).isEmpty()) {
				continue;
			}
			level.setBlock(pos, Blocks.SCULK.defaultBlockState(), 3);
		}
		// 尸体那一格如果有空间，立一个幽匿催发器 —— 蔓延的「源头」看起来才像回事
		BlockPos source = center;
		if (level.getBlockState(source).is(BlockTags.SCULK_REPLACEABLE)
				&& level.getBlockState(source.above()).isAir()) {
			level.setBlock(source, Blocks.SCULK_CATALYST.defaultBlockState(), 3);
		}
		level.sendParticles(ParticleTypes.SCULK_SOUL, center.getX() + 0.5D, center.getY() + 0.5D,
				center.getZ() + 0.5D, 24, 1.2D, 0.6D, 1.2D, 0.03D);
	}

	/**
	 * 给主人发原版「它蔓延了」成就（没有主人 / 不是玩家 / 成就数据没加载时静默跳过）。
	 *
	 * <p>直接记原版 criterion {@code kill_mob_near_sculk_catalyst} —— 原版这个成就是
	 * 「在幽匿催发器附近击杀生物」，幽匿飞盘蔓延时正好符合它的语义，不需要另建一个。
	 */
	private static void awardSpread(ServerLevel level, @Nullable Entity owner) {
		if (!(owner instanceof ServerPlayer player)) {
			return;
		}
		AdvancementHolder holder = level.getServer().getAdvancements().get(SPREAD_ADVANCEMENT);
		if (holder != null) {
			player.getAdvancements().award(holder, SPREAD_CRITERION);
		}
	}
}
