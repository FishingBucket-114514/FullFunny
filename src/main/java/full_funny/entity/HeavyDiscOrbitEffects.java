package full_funny.entity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import full_funny.FullFunnyMod;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscSmashAdvancements;
import full_funny.util.HeavyDiscReference;

/**
 * <b>忠诚重盘在环绕中时，玩家自己的近战攻击也带「重锤特性」。</b>
 *
 * <p>玩家原话：「忠诚重盘：<b>所有攻击</b>都带有重锤特性（附魔取决于那个重盘，
 * 冷却时间：I 15s、II 7.5s、III+ 5s；伤害和附魔效果倍率：0.5 / 0.75 / 1）」。
 *
 * <p>玩家后续又补了两条（就是本类的核心规则）：
 * <ol>
 *   <li><b>触发次数按跟随的重盘数量叠加</b> —— 身上环绕着 3 枚重盘，一次跳劈就结算 3 份
 *       「重锤粉碎 + 那枚盘自己的附魔」；</li>
 *   <li><b>冷却按每枚重盘独立计算</b> —— 以前是一张「玩家 → 冷却」表，任意一枚盘触发后
 *       所有盘一起进冷却，多盘完全没有意义；现在冷却记在<b>每一枚环绕实体</b>上。</li>
 * </ol>
 *
 * <p>结算顺序（尽量贴原版 {@code Player#attack}）：
 * <ol>
 *   <li>玩家<b>本体近战</b>命中（{@code source.getDirectEntity() == player}，飞盘 / 箭 / 召唤物不算）；</li>
 *   <li>这次攻击真的在<b>下落</b>（{@code fallDistance > 1.5}，与原版重锤同门槛）；</li>
 *   <li>收集所有<b>冷却已好</b>的环绕重盘，逐枚结算伤害（基础粉碎 + 三段式 + 致密，再乘忠诚倍率）；</li>
 *   <li>逐枚结算那枚盘<b>自己的附魔</b>（{@link EnchantmentHelper#doPostAttackEffectsWithItemSource}）——
 *       必须在 {@code resetFallDistance()} <b>之前</b>，否则风爆这类「看摔落高度」的附魔会以为没在落；</li>
 *   <li>清掉摔落距离（原版 {@code postHurtEnemy} 的行为，一次坠落只算一次重击）；</li>
 *   <li>击退、粉碎音效、环形尘暴与碎块各做一次（取最高倍率），不随盘数重复播放。</li>
 * </ol>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class HeavyDiscOrbitEffects {

	/** 重锤粉碎的基础附加伤害（点）：和原版重锤下砸的量级接近。 */
	private static final float SMASH_BASE_DAMAGE = 5.0F;

	/**
	 * 重击门槛（格）：与原版 {@code MaceItem} 一致 —— 下落高度超过 1.5 才算重击。
	 *
	 * <p>低于它说明玩家只是站在地上挥了一下，不该借到重锤的粉碎、击退与那套音效。
	 */
	private static final float SMASH_FALL_THRESHOLD = 1.5F;

	/**
	 * 玩家 → （环绕实体 UUID → 冷却结束的游戏刻）。
	 *
	 * <p><b>每枚重盘各记一份</b>：玩家要求「独立计算冷却时间」。用环绕实体的 UUID 而不是
	 * 物品槽 / orbitId —— 槽位会随着背包整理变化，orbitId 每次重新部署都会换新的；
	 * 实体 UUID 在这一次环绕期间是稳定的，正是「这一枚盘」的身份。
	 */
	private static final Map<UUID, Map<UUID, Long>> DISC_COOLDOWNS = new HashMap<>();

	/**
	 * <b>此刻正在结算「环绕重盘借给玩家的近战附加伤害」的玩家</b>（{@code null} = 没有）。
	 *
	 * <p>用途：让 {@code SupernovaWarhammerKillMobProcedure} 认出「这一下击杀是重盘的近战攻击
	 * 造成的」，从而<b>不</b>再借用超新星巨锤的击杀效果 —— 玩家要求两种「借用」不能串在一起。
	 *
	 * <p>只在同一次 {@code hurtServer} / 附魔结算的调用栈内有效：设置后立刻在 {@code finally}
	 * 里还原，不会跨 tick 残留。服务端单线程，所以一个静态槽位足够；用 {@code begin/end}
	 * 保存旧值，万一嵌套调用（附加伤害又触发一次本事件）也不会把外层的标记弄丢。
	 */
	private static @Nullable UUID orbitSmashPlayer;

	/** 标记开始，返回旧值（给 {@link #endOrbitSmash(UUID)} 还原）。 */
	private static UUID beginOrbitSmash(ServerPlayer player) {
		UUID previous = orbitSmashPlayer;
		orbitSmashPlayer = player.getUUID();
		return previous;
	}

	private static void endOrbitSmash(@Nullable UUID previous) {
		orbitSmashPlayer = previous;
	}

	/** 这次击杀是不是「重盘借给玩家的近战攻击」造成的（服务端判定）。 */
	public static boolean isOrbitSmashMelee(ServerPlayer player) {
		return player != null && player.getUUID().equals(orbitSmashPlayer);
	}

	/** 重击冷却刻数：忠诚 I 15s / II 7.5s / III+ 5s。 */
	public static int smashCooldownTicks(int loyalty) {
		return loyalty <= 1 ? 20 * 15 : loyalty == 2 ? 20 * 15 / 2 : 20 * 5;
	}

	/** 伤害 / 附魔倍率：忠诚 I 0.5、II 0.75、III+ 1。 */
	public static float smashMultiplier(int loyalty) {
		return loyalty <= 1 ? 0.5F : loyalty == 2 ? 0.75F : 1.0F;
	}

	/**
	 * 复刻 {@code MaceItem#getAttackDamageBonus} 的三段式加成，再把致密等
	 * 「摔落伤害」附魔按每格累加进来。
	 *
	 * <p><b>三种形态共用这一份公式</b>（扔出去的盘、环绕盘自己砸、玩家近战借重锤）：
	 * 同一枚重盘在三种情况下必须打出同一个数，玩家就是拿它们互相对比出来的 bug。
	 *
	 * <pre>
	 *   fall <= 3 : 4 * fall
	 *   fall <= 8 : 12 + 2 * (fall - 3)
	 *   fall >  8 : 22 + fall - 8
	 * </pre>
	 *
	 * @param weapon 要读附魔的那枚重盘（致密 {@code density} 走
	 *               {@link EnchantmentHelper#modifyFallBasedDamage}）
	 * @param fall   这一下的摔落高度（格）
	 */
	public static float smashDamageBonus(ServerLevel level, LivingEntity victim, DamageSource source,
			ItemStack weapon, float fall) {
		double damage;
		if (fall <= 3.0F) {
			damage = 4.0D * fall;
		} else if (fall <= 8.0F) {
			damage = 12.0D + 2.0D * (fall - 3.0D);
		} else {
			damage = 22.0D + fall - 8.0D;
		}
		double perBlock = EnchantmentHelper.modifyFallBasedDamage(level, weapon, victim, source, 0.0F);
		return (float) (damage + perBlock * fall);
	}

	private HeavyDiscOrbitEffects() {
	}

	/**
	 * <b>重锤粉碎的那一套特效</b>（环绕重盘 / 玩家近战共用），与「扔出去的重盘」逐条一致。
	 *
	 * <p>玩家反馈「重击没特效 / 特效不一样」：之前只有一声音效加几颗暴击粒子，
	 * 和扔出去的重盘（{@code ThrowingDiscEntity#playSmashFeedback}）差得明显。这里改成同一套：
	 * <ol>
	 *   <li><b>音效</b>：目标贴地 → {@code MACE_SMASH_GROUND}（落差 &gt; 5 用 HEAVY）；
	 *       悬空 → {@code MACE_SMASH_AIR}；</li>
	 *   <li><b>冲击波</b>：{@code levelEvent(2013, 目标脚下方块, 750)} —— 原版 {@code MaceItem#knockback}
	 *       的那一行，客户端会生成整整一圈 {@code DUST_PILLAR} 环形尘暴；</li>
	 *   <li><b>落地碎块</b>：贴地时按落差复刻 {@code spawnExtraParticlesOnFall}
	 *       （脚下方块顶面撒 {@code BLOCK} 碎屑，数量 {@code clamp(50×落差, 0, 200)}）。</li>
	 * </ol>
	 *
	 * @param fallDistance 这一下的「下落高度」——决定用普通还是重型音效、以及碎块数量
	 */
	public static void playSmashEffect(ServerLevel level, LivingEntity target, float fallDistance) {
		Vec3 hitPos = target.position();
		boolean onGround = target.onGround();
		level.playSound(null, hitPos.x, hitPos.y, hitPos.z,
				onGround
						? (fallDistance > 5.0F ? SoundEvents.MACE_SMASH_GROUND_HEAVY : SoundEvents.MACE_SMASH_GROUND)
						: SoundEvents.MACE_SMASH_AIR,
				SoundSource.PLAYERS, 1.0F, 1.0F);
		// 原版 MaceItem#knockback 里的那一行：让客户端生成 DUST_PILLAR 冲击波。
		level.levelEvent(2013, target.getOnPos(), 750);
		if (onGround) {
			spawnSmashParticles(level, hitPos, fallDistance);
		}
	}

	/** 落地碎块：1:1 复刻原版 {@code spawnExtraParticlesOnFall}（数量按落差换算）。 */
	private static void spawnSmashParticles(ServerLevel level, Vec3 hitPos, float fallDistance) {
		BlockPos ground = smashParticleBlock(level, hitPos);
		if (ground == null) {
			// 脚下 8 格内全是空气：没有方块可崩，不硬造白闪 / 烟充数。
			return;
		}
		float fall = Math.max(fallDistance, 1.5F);
		int count = (int) Mth.clamp(50.0D * fall, 0.0D, 200.0D);
		BlockState state = level.getBlockState(ground);
		BlockParticleOption shards = new BlockParticleOption(ParticleTypes.BLOCK, state);
		Vec3 at = ground.getCenter().add(0.0D, 0.5D, 0.0D);
		level.sendParticles(shards, at.x, at.y, at.z, count, 0.3D, 0.3D, 0.3D, 0.15D);
	}

	/** 命中点下方最近的「会挡人的方块」；全是空气返回 {@code null}。 */
	private static @Nullable BlockPos smashParticleBlock(ServerLevel level, Vec3 pos) {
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

	@SubscribeEvent
	public static void onPlayerMelee(LivingDamageEvent.Post event) {
		if (!(event.getEntity().level() instanceof ServerLevel level)) {
			return;
		}
		LivingEntity victim = event.getEntity();
		DamageSource source = event.getSource();
		if (!(source.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		// 只认玩家本体近战：飞盘 / 箭 / 宠物打的都不算，否则会自己触发自己
		if (source.getDirectEntity() != player) {
			return;
		}
		// ★ 不排除「这一下把目标打死了」：原版 {@code Player#attack} 在目标死亡时仍然会走
		//   {@code doPostAttackEffects}，风爆这类「affected: attacker」的附魔本来就该炸。
		//   以前这里写了 {@code !victim.isAlive()} 直接返回，于是玩家跳劈秒怪时
		//   跟随重盘的附魔一次都不会触发（玩家反馈的「无法触发跟随的飞盘的附魔」）。
		if (victim == player) {
			return;
		}

		// ★ 重锤特性不是无条件的被动：原版重锤要求攻击者正在下落（fallDistance > 1.5）。
		//   以前这里只看「身上有没有环绕重盘」，于是站在地上平A也会追加粉碎伤害、
		//   冲击波和重击音效 —— 玩家反馈的「重锤攻击特性即使不满足条件也能触发」。
		//   判在冷却之前：不满足条件就不该消耗冷却，玩家可以继续平A，留着跳劈那一下。
		if (player.fallDistance <= SMASH_FALL_THRESHOLD) {
			return;
		}

		// ★ 玩家最新规则：跟随重盘借给玩家的特殊攻击<b>不再按盘数叠加</b>。
		//   一次跳劈只触发一次，但效果取所有冷却已好的重盘里最高的附魔等级
		//   （这样破甲 + 致密可以同时生效），冷却取这些盘里最短的那个。
		long now = level.getGameTime();
		Map<UUID, Long> cooldowns = DISC_COOLDOWNS.computeIfAbsent(player.getUUID(),
				key -> new HashMap<>());
		// 环绕实体每次重新部署都会换 UUID：顺手清掉已经过期的条目，表不会越滚越大。
		cooldowns.values().removeIf(until -> until <= now);
		List<OrbitingDiscEntity> allHeavy = new ArrayList<>();
		List<OrbitingDiscEntity> ready = new ArrayList<>();
		for (OrbitingDiscEntity disc : DiscOrbit.orbiters(player)) {
			ItemStack stack = disc.getStack();
			if (!HeavyDiscReference.isHeavyDisc(stack) || disc.getLoyalty() <= 0) {
				continue;
			}
			allHeavy.add(disc);
			Long until = cooldowns.get(disc.getUUID());
			if (until == null || until <= now) {
				ready.add(disc);
			}
		}
		if (ready.isEmpty()) {
			return;
		}

		// 这一趟的摔落高度：所有盘共用同一个（玩家就是这一个跳劈）。
		float fall = (float) player.fallDistance;

		// ★ 效果（忠诚倍率 + 附魔并集）取<b>所有</b>跟随重盘的最高值；
		//   冷却取本次真正能触发的那几枚里最短的。
		int bestLoyalty = 0;
		int cooldownTicks = Integer.MAX_VALUE;
		for (OrbitingDiscEntity disc : allHeavy) {
			bestLoyalty = Math.max(bestLoyalty, disc.getLoyalty());
		}
		for (OrbitingDiscEntity disc : ready) {
			cooldownTicks = Math.min(cooldownTicks, smashCooldownTicks(disc.getLoyalty()));
		}
		float bestMultiplier = smashMultiplier(bestLoyalty);
		ItemStack merged = mergeEnchantments(allHeavy);

		// 先把所有可用盘都压进冷却，再结算伤害 —— 附加伤害会再触发一次本事件
		// （playerAttack），那时这些盘都已在冷却里，递归会立刻返回，不会自己叠自己。
		for (OrbitingDiscEntity disc : ready) {
			cooldowns.put(disc.getUUID(), now + cooldownTicks);
		}

		// 只算一次：三段式 + 致密（每格 ×等级×0.5）取合并后的附魔，再乘最高忠诚倍率。
		float bonus = smashDamageBonus(level, victim, source, merged, fall);
		float totalDamage = (SMASH_BASE_DAMAGE + bonus) * bestMultiplier;

		DamageSource smashSource = level.damageSources().playerAttack(player);
		if (totalDamage > 0.0F) {
			// ★ 目标刚吃过主伤害，{@code invulnerableTime} 还是满的（20）——
			//   直接 {@code hurtServer} 会被无敌帧判掉，附加伤害一点也进不去
			//   （玩家反馈的「跟随重盘的附魔 / 特性打不出来」就是这里）。
			//   临时清零后再还原：既让这一下进得去，又不破坏玩家的正常连击节奏。
			int previousInvulnerable = victim.invulnerableTime;
			victim.invulnerableTime = 0;
			// ★ 标记这一下是「重盘借来的近战攻击」：期间造成的击杀不会再去借用超新星巨锤。
			UUID previousSmash = beginOrbitSmash(player);
			try {
				victim.hurtServer(level, smashSource, totalDamage);
			} finally {
				endOrbitSmash(previousSmash);
				// 恢复成「主伤害留下的无敌」和这一下打出来的无敌中更长的一个；
				// 至少 1 秒，避免主伤害本来就没写无敌时被这段清零带走。
				victim.invulnerableTime = Math.max(20,
						Math.max(previousInvulnerable, victim.invulnerableTime));
			}
		}
		// ★ 玩家要求：这一记特殊攻击**打死了目标**就立刻重置冷却 ——
		//   下次攻击还能再触发一次，触发之后才重新进冷却（连杀不被冷却掐断）。
		//   冷却是在上面「先压冷却再结算」那一步写进去的（防递归），所以这里要把它撤掉。
		//   判定用 {@code isDeadOrDying()}：hurtServer 之后目标已经进入死亡流程，
		//   isAlive() 在某些死亡动画阶段仍为 true，两者取或更稳。
		if (!victim.isAlive() || victim.isDeadOrDying()) {
			for (OrbitingDiscEntity disc : ready) {
				cooldowns.remove(disc.getUUID());
			}
		}

		// ★ 重盘借给玩家的这一记跳劈 → 原版「天赐良机」（一次重击造成 ≥100 点伤害）。
		//   原版 trigger 的 {@code dealt} 是「这一击的合计原始伤害」，所以这里把
		//   主伤害（{@code getOriginalDamage}，减伤前）与刚结算的重盘粉碎附加相加后判门槛。
		//   重盘不是 {@code minecraft:mace}，原版触发器（主手 mace + mace_smash）认不出来，
		//   只能直接记原版 criterion。
		if (totalDamage > 0.0F) {
			DiscSmashAdvancements.tryAwardOverOverkill(level, player,
					event.getOriginalDamage() + totalDamage);
		}

		// ★ 附魔只结算一次：用合并后的那枚栈（每条附魔取所有可用盘里的最高等级），
		//   这样破甲与致密可以同时生效，但火焰附加 / 击退这类不会再按盘数叠加。
		//   必须在 {@code resetFallDistance()} 之前 —— 风爆这类附魔要读攻击者的摔落高度。
		//   全程打上「重盘近战」标记：风爆把别的生物炸死时也不能借用超新星巨锤。
		//
		// ★★ 原版重锤砸中瞬间的手感（{@code MaceItem#hurtEnemy}）：把下落速度清零到
		//   Y = 0.01，<b>并给玩家发一个 motion 包</b>，同时记下这一次冲量的落点。
		//   - 只有 0.01 而没有 motion 包时，客户端玩家仍带着自己的下落速度（客户端玩家
		//     的位置 / 速度是客户端积分的，服务端 setDeltaMovement 不会自动同步），
		//     风爆爆炸的向上冲量先被下落速度抵消一大截，弹射高度就明显偏小；
		//   - 同步之后才是「砸中 → 短暂悬停 → 风爆掀飞」的原版节奏。
		//   这两步和有没有风爆无关：只要这一下满足重击条件就该发生（原版就是这样）。
		Vec3 impactPos;
		if (player.isIgnoringFallDamageFromCurrentImpulse()
				&& player.currentImpulseImpactPos != null
				&& player.currentImpulseImpactPos.y <= player.position().y) {
			impactPos = player.currentImpulseImpactPos;
		} else {
			impactPos = player.position();
		}
		player.setDeltaMovement(player.getDeltaMovement().with(Direction.Axis.Y, 0.01D));
		player.setIgnoreFallDamageFromCurrentImpulse(true, impactPos);
		player.connection.send(new ClientboundSetEntityMotionPacket(player));
		if (victim.onGround()) {
			player.setSpawnExtraParticlesOnFall(true);
		}

		UUID previousEnchantSmash = beginOrbitSmash(player);
		try {
			player.fallDistance = fall;
			EnchantmentHelper.doPostAttackEffectsWithItemSource(level, victim, source, merged);
		} finally {
			endOrbitSmash(previousEnchantSmash);
		}

		// 原版重锤砸中后会清掉下落距离：一次坠落只算一次重击，也免掉随后的落地摔伤。
		player.resetFallDistance();

		// ★ 风爆（wind_burst）的向上冲量是在上面 {@code doPostAttackEffects} 里由服务端
		//   算出来的，而<b>客户端玩家的位置 / 速度由客户端自己积分</b> —— 服务端改了
		//   {@code deltaMovement} 不会自动同步给客户端。少这一条同步包，客户端仍带着
		//   原来的下落速度继续走，观感就是：
		//   · 缺少原版「砸中 → 短暂滞空」的那一顿；
		//   · 风爆的向上冲量先被下落速度抵掉一大截，<b>弹射高度明显偏小</b>。
		//   所以在附魔结算（含风爆）之后再补一次 motion 包，把真实速度交给客户端。
		player.connection.send(new ClientboundSetEntityMotionPacket(player));

		// 击退 / 特效只做一次（取最高倍率），避免 N 枚盘同时播 N 套音效。
		// 目标已经被这一下打死时不再推它（免得尸体滑出去），但粉碎音效 / 尘暴照放。
		// push = 从玩家指向目标（希望目标被推走的方向）；26.1.2 的 knockback 会减去
		// 传入比值，所以传反向，否则目标会朝玩家/飞盘方向被吸过来。
		Vec3 push = victim.position().subtract(player.position());
		double horizontal = Math.hypot(push.x, push.z);
		if (victim.isAlive() && horizontal > 1.0E-4D) {
			victim.knockback(0.7D * bestMultiplier, -push.x / horizontal, -push.z / horizontal);
		}
		playSmashEffect(level, victim, fall);
	}

	/**
	 * 把所有可用重盘的附魔<b>并集</b>压到一份栈上：同一附魔取最高等级。
	 *
	 * <p>玩家要求「特殊攻击效果取决于所有该类型飞盘的所有附魔条目里等级最高的」，
	 * 于是破甲 V 的一枚 + 致密 V 的另一枚 ⇒ 这一次重击同时吃到两者，而不是只算其中一枚。
	 * 副本不影响环绕实体手里的真实物品。
	 */
	private static ItemStack mergeEnchantments(List<OrbitingDiscEntity> ready) {
		ItemStack merged = ready.get(0).getStack().copy();
		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(merged));
		for (OrbitingDiscEntity disc : ready) {
			ItemEnchantments enchantments = EnchantmentHelper.getEnchantmentsForCrafting(disc.getStack());
			for (var entry : enchantments.entrySet()) {
				mutable.upgrade(entry.getKey(), entry.getIntValue());
			}
		}
		EnchantmentHelper.setEnchantments(merged, mutable.toImmutable());
		return merged;
	}

	/** 玩家下线时把他那一整张「每枚盘的冷却」清掉。 */
	@SubscribeEvent
	public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		DISC_COOLDOWNS.remove(event.getEntity().getUUID());
	}
}
