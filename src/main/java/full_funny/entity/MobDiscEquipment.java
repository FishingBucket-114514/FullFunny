package full_funny.entity;

import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

import full_funny.BlackHoleGameRule;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.init.FullFunnyModItems;
import full_funny.item.ThrowingDiscItem;
import full_funny.potion.PotionDiscData;

/**
 * <b>敌对生物也带飞盘</b>（玩家要求）。
 *
 * <p>规则（按玩家最后一次修订）：
 * <ul>
 *   <li><b>只有远程变种</b>才有飞盘：<b>持弓的骷髅</b>（含流浪者 / 沼骸 / 焦骸）与
 *       <b>持弩的猪灵</b>；僵尸 / 尸壳 / 溺尸 / 僵尸猪灵 / 僵尸村民等近战生物
 *       <b>不再生成飞盘变种</b>；凋零骷髅（不持弓）同样没有；</li>
 *   <li>原版猪灵蛮兵默认拿金斧、<b>不会自然持弩</b>，所以正常游戏里没有蛮兵飞盘变种；
 *       如果数据包 / 指令让它拿着弩，本类也认（走猪灵逻辑，频次 ×2）；</li>
 *   <li><b>材质按生物固定</b>：骷髅 → 铁盘；猪灵 / 猪灵蛮兵 → 金盘；</li>
 *   <li>骷髅带飞盘的同时<b>一定戴一顶「铁质及以下」的头盔</b>（皮革 / 金 / 锁链 / 铁）。
 *       这不只是装饰：26.1.2 的 {@code Mob#burnUndead} 会检查 {@code sunProtectionSlot()}
 *       （默认 {@code HEAD}），头上有任何装备就不会被日光点燃 —— 骷髅因此能活到把飞盘扔出来，
 *       而不是刚刷出来就烧起来。猪灵不惧日光，不额外发头盔。</li>
 * </ul>
 *
 * <p>拿到飞盘后会挂上对应的远程 AI（骷髅 {@link ThrowingDiscMobGoal}、猪灵
 * {@link PiglinDiscBrain}），让它们像用弓 / 弩一样投掷飞盘。飞盘飞出后会像玩家那样回旋，
 * 回到它手里可以再扔一次，耐久照样会磨损。
 */
public final class MobDiscEquipment {

	/** 手持槽：飞盘放在主手（渲染上就是它们举着飞盘）。 */
	private static final EquipmentSlot HAND = EquipmentSlot.MAINHAND;

	/** 头盔槽。 */
	private static final EquipmentSlot HEAD = EquipmentSlot.HEAD;

	/**
	 * 飞盘变种生物的出现几率（简单 / 普通 / 困难）：<b>25% / 20% / 25%</b>（玩家指定）。
	 *
	 * <p>持弓骷髅与持弩猪灵共用这一组难度概率；和平难度不生成。
	 */
	private static final float[] VARIANT_CHANCE = {0.25F, 0.20F, 0.25F};

	/**
	 * 飞盘变种生成时，手里那枚盘附带<b>忠诚 I</b> 的概率（简单 / 普通 / 困难）：
	 * <b>2% / 3% / 4%</b>（玩家指定）。
	 *
	 * <p>只附 I 级，且只在新生成时摇一次 —— 区块重载不会重复附魔。
	 * 带忠诚的盘会由 {@link MobLoyaltyAutoOrbit} 接管成「环绕」形态，和忠诚三叉戟变种一致。
	 */
	private static final float[] LOYALTY_SPAWN_CHANCE = {0.02F, 0.03F, 0.04F};

	/**
	 * 飞盘变种生物「附带新增飞盘附魔（动量增加 / 寻猎）」的难度概率：
	 * 简单 10% / 普通 20% / 困难 30%。
	 *
	 * <p>玩家原话只给了两种附魔的<b>权重</b>（动能 15、寻猎 7），没给触发概率；
	 * 这里沿用本 Mod 怪物装备「按难度递增」的一贯口径。权重直接从附魔注册表读取
	 * （{@code momentum_increase.json} / {@code hunting.json} 的 {@code weight}），
	 * 以后只改 JSON 就能调整两者的相对出现率。
	 */
	private static final float BONUS_ENCHANT_EASY = 0.10F;
	private static final float BONUS_ENCHANT_NORMAL = 0.20F;
	private static final float BONUS_ENCHANT_HARD = 0.30F;

	/**
	 * <b>忠诚武器变种生物</b>额外附带「动量增加」的概率（简单 1% / 普通 2% / 困难 4%）。
	 * 等级权重 I:II:III = 50%:30%:20%（玩家指定，只在生成时摇一次）。
	 */
	private static final float[] LOYALTY_KINETIC_CHANCE = {0.01F, 0.02F, 0.04F};
	private static final int[] KINETIC_LEVEL_CUTOFF = {50, 80, 100};

	/**
	 * 怪物飞盘附带药水效果的难度概率（简单 / 普通 / 困难），玩家给定：
	 * <ul>
	 *   <li>瞬间伤害 I：2% / 3% / 5%；</li>
	 *   <li>瞬间伤害 II：无 / 无 / 5%；</li>
	 *   <li>虚弱 I：2% / 2% / 3%；</li>
	 *   <li>中毒 I（沼骸改为凋零）：3% / 5% / 5%。</li>
	 * </ul>
	 * 四行<b>各自独立摇</b>，所以一枚盘可能同时带多种效果（与药水飞盘的叠加口径一致）。
	 */
	private static final float[] POTION_INSTANT_DAMAGE_I = {0.02F, 0.03F, 0.05F};
	private static final float[] POTION_INSTANT_DAMAGE_II = {0.0F, 0.0F, 0.05F};
	private static final float[] POTION_WEAKNESS = {0.02F, 0.02F, 0.03F};
	private static final float[] POTION_POISON = {0.03F, 0.05F, 0.05F};

	/** 虚弱 I 的持续秒数（简单 / 普通 / 困难）：8 / 12 / 15 秒。 */
	private static final int[] POTION_WEAKNESS_SECONDS = {8, 12, 15};

	/** 中毒 I（沼骸为凋零）的持续秒数：5 / 10 / 15 秒。 */
	private static final int[] POTION_POISON_SECONDS = {5, 10, 15};

	/** 怪物飞盘的药水残余量：固定 1~2 次（玩家要求）。 */
	private static final int POTION_CHARGES_MIN = 1;
	private static final int POTION_CHARGES_MAX = 2;

	/** 铁质及以下的头盔（皮革 / 金 / 锁链 / 铁），与玩家要求一致。 */

	private MobDiscEquipment() {
	}

	/**
	 * 这只生物要不要带飞盘、带的话概率多少。
	 *
	 * <p>★ 玩家要求：<b>只让「持弓的骷髅」和「持弩的猪灵」有飞盘变种</b>。
	 * 所以这里只认这两类，且必须<b>此刻手里真的拿着弓 / 弩</b>：
	 * <ul>
	 *   <li>骷髅 / 流浪者 / 沼骸 / 焦骸（{@link AbstractSkeleton}，凋零骷髅排除）持 {@code BowItem}；</li>
	 *   <li>猪灵持 {@code CrossbowItem}（猪灵蛮兵原版拿金斧、不会持弩，
	 *       只有数据包 / 指令给它塞了弩才会走到这里）。</li>
	 * </ul>
	 * 僵尸 / 尸壳 / 溺尸 / 僵尸猪灵 / 僵尸村民等近战生物一律返回 0。
	 *
	 * @return 0 表示这类生物不带飞盘
	 */
	private static float chanceFor(Mob mob) {
		if (!MobDiscThrower.isBowSkeleton(mob) && !MobDiscThrower.isCrossbowPiglin(mob)) {
			return 0.0F;
		}
		int tier = difficultyTier(mob);
		return tier < 0 ? 0.0F : VARIANT_CHANCE[tier];
	}

	/** 难度档：简单 0 / 普通 1 / 困难 2；和平（或未知）返回 -1。 */
	private static int difficultyTier(Mob mob) {
		return switch (mob.level().getDifficulty()) {
			case EASY -> 0;
			case NORMAL -> 1;
			case HARD -> 2;
			default -> -1;
		};
	}

	/**
	 * 各类生物固定拿哪种飞盘（玩家最后敲定的表）：
	 * <ul>
	 *   <li><b>持弩的猪灵 / 猪灵蛮兵 → 金</b>；</li>
	 *   <li><b>持弓的骷髅（含流浪者 / 沼骸 / 焦骸）→ 铁</b>；</li>
	 *   <li>其它（理论上不会走到这里）→ 铁兜底。重盘永远不给怪物。</li>
	 * </ul>
	 */
	private static Item discFor(Mob mob) {
		if (mob instanceof AbstractPiglin) {
			return FullFunnyModItems.GOLDEN_THROWING_DISC.get();
		}
		return FullFunnyModItems.IRON_THROWING_DISC.get();
	}

	/**
	 * 刚生成的敌对生物：按概率发一套「飞盘 + 头盔」，并挂上投掷 AI。
	 *
	 * <p>只在<b>新生成</b>时调用（{@code EntityJoinLevelEvent#loadedFromDisk()} 为 false），
	 * 否则每次区块加载都会重新摇一次概率，最后所有怪都会拿着飞盘。
	 */
	public static void tryArm(Mob mob) {
		if (!(mob instanceof Monster)) {
			return;
		}
		// ★ 玩家要求：骑在别的生物身上的（蜘蛛骑士之类）不生成飞盘变种。
		if (mob.getVehicle() != null) {
			return;
		}
		if (holdsDisc(mob) || hasDiscGoal(mob)) {
			return;
		}
		float chance = chanceFor(mob);
		if (chance <= 0.0F) {
			return;
		}
		RandomSource random = mob.getRandom();
		if (random.nextFloat() >= chance) {
			return;
		}

		mob.setItemSlot(HAND, new ItemStack(discFor(mob)));
		// ★ 装备掉落概率回到原版口径：26.1.2 的 Mob 默认 dropChances 会让通过
		//   某些装备路径发出的物品变成「必掉」。这里显式写回原版默认概率，
		//   免得飞盘变种生物一死就 100% 掉盘（和原版怪物装备规则不一致）。
		mob.setDropChance(HAND, net.minecraft.world.entity.DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE);
		// 这是「生成时就发给它的盘」，掉落后要按怪物掉落品质降级；捡来的盘不算。
		markBorrowed(mob, false);
		// ★ 永久身份：退役成近战后近战攻击仍要带相应药水效果，靠这个标记认。
		markVariant(mob);
		MobDiscThrower.rememberReach(mob);
		// ★ 玩家要求：飞盘变种有规律地附带忠诚 I（简单 2% / 普通 3% / 困难 4%）。
		//   必须在 enchantDiscBonusesOnSpawn 之前摇：忠诚盘会走「环绕」形态，
		//   那边的动量增加会给忠诚武器让位（只可能再抽到寻猎）。
		enchantLoyaltyOnSpawn(mob);
		// ★ 玩家要求：飞盘变种生物不再发头盔（原为骷髅防日光焚烧）。
		ensureGoal(mob);
	}

	/** 主手是不是拿着飞盘（含重盘，重盘继承自 {@code ThrowingDiscItem}）。 */
	public static boolean holdsDisc(Mob mob) {
		return mob.getMainHandItem().getItem() instanceof ThrowingDiscItem;
	}

	/**
	 * 把主手飞盘的掉落概率写回<b>原版默认</b>（{@code DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE} = 8.5%）。
	 *
	 * <p>飞盘就是一件普通的主手装备，口径必须和原版骷髅的弓完全一致。但有两种情况会把它
	 * 变成「必掉」：
	 * <ul>
	 *   <li><b>旧存档</b>：{@code DropChances} 是随实体存进 NBT 的，早期版本写进去的 2.0
	 *       （原版 preserve 阈值 &gt;1）会被原样读回来 ⇒ 死亡 100% 掉落，而且 preserve 分支
	 *       <b>不破损</b> —— 玩家看到的「每杀必掉一枚完整飞盘」就是这么来的；</li>
	 *   <li><b>原版拾取路径</b>：生物自己捡起地上的物品时，原版会把该槽设成 guaranteed drop。</li>
	 * </ul>
	 *
	 * <p>所以只要它手里拿着飞盘，就每次挂 AI / 巡检时都写回默认值 —— 不依赖哪条生成路径，
	 * 也不用再在死亡事件里做事后修正。
	 */
	public static void restoreVanillaDropChance(Mob mob) {
		if (holdsDisc(mob)) {
			mob.setDropChance(HAND,
					net.minecraft.world.entity.DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE);
		}
	}

	/**
	 * 飞盘变种生成时，按难度给手里那枚盘附上<b>忠诚 I</b>。
	 *
	 * <p>概率：简单 2% / 普通 3% / 困难 4%（玩家指定），等级固定 I、只在新生成时摇一次。
	 * 带忠诚的盘由 {@link MobLoyaltyAutoOrbit} 接管为环绕形态（和忠诚三叉戟变种一致）——
	 * {@code ThrowingDiscMobGoal} 会拒绝投掷忠诚盘，所以这类变种是「围着主人转的盘」。
	 *
	 * <p>调用时机必须在 {@link #enchantDiscBonusesOnSpawn(Mob)} <b>之前</b>：
	 * 那边看到忠诚会把「动量增加」的权重清零，只剩寻猎可抽。
	 */
	public static void enchantLoyaltyOnSpawn(Mob mob) {
		ItemStack hand = mob.getMainHandItem();
		if (!(hand.getItem() instanceof ThrowingDiscItem)) {
			return;
		}
		int tier = difficultyTier(mob);
		if (tier < 0 || mob.getRandom().nextFloat() >= LOYALTY_SPAWN_CHANCE[tier]) {
			return;
		}
		var registry = mob.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
		var loyalty = registry.getOrThrow(Enchantments.LOYALTY);
		if (EnchantmentHelper.getItemEnchantmentLevel(loyalty, hand) > 0) {
			return; // 已经有忠诚（例如捡来的盘）：不覆盖
		}
		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(hand));
		mutable.set(loyalty, 1);
		EnchantmentHelper.setEnchantments(hand, mutable.toImmutable());
		mob.setItemSlot(EquipmentSlot.MAINHAND, hand);
	}

	/**
	 * <b>忠诚武器变种生物</b>（手里是带忠诚的飞盘或三叉戟）额外摇一次动量增加。
	 *
	 * <p>概率按难度 1% / 2% / 4%；命中后按权重抽等级：
	 * I 50%、II 30%、III 20%。只在新生成时摇一次，已有动量增加不覆盖。
	 * 目前只有刷怪蛋放出的<b>忠诚三叉戟溺尸</b>会走这里（飞盘变种走自己的忠诚概率，
	 * 且忠诚飞盘在 {@link #enchantDiscBonusesOnSpawn(Mob)} 里已排除动能）。
	 */
	public static void enchantKineticOnLoyaltySpawn(Mob mob) {
		net.minecraft.world.item.ItemStack hand = mob.getMainHandItem();
		if (hand.isEmpty()) {
			return;
		}
		boolean isWeapon = hand.getItem() instanceof ThrowingDiscItem || hand.getItem() == Items.TRIDENT;
		if (!isWeapon) {
			return;
		}
		var registry = mob.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
		var loyalty = registry.getOrThrow(Enchantments.LOYALTY);
		if (EnchantmentHelper.getItemEnchantmentLevel(loyalty, hand) <= 0) {
			return;
		}
		var kinetic = registry.getOrThrow(full_funny.util.DiscEnchantments.MOMENTUM_INCREASE);
		// 旧 id 也算「已有」：旧存档里的附魔不该被新 id 再覆盖一次。
		if (full_funny.util.DiscEnchantments.momentumLevel(mob.level().registryAccess(), hand) > 0) {
			return; // 已有动量增加：不覆盖
		}

		int difficulty = switch (mob.level().getDifficulty()) {
			case EASY -> 0;
			case NORMAL -> 1;
			case HARD -> 2;
			default -> -1;
		};
		if (difficulty < 0) {
			return;
		}
		RandomSource random = mob.getRandom();
		if (random.nextFloat() >= LOYALTY_KINETIC_CHANCE[difficulty]) {
			return;
		}
		int roll = random.nextInt(100);
		// ★ 玩家要求：飞盘变种生物的飞盘附魔等级最多为二级。
		//   原权重 I 50% / II 30% / III 20% 不变，III 那 20% 并入 II（合计 II 50%）。
		int level = roll < KINETIC_LEVEL_CUTOFF[0] ? 1 : 2;

		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(hand));
		mutable.set(kinetic, level);
		EnchantmentHelper.setEnchantments(hand, mutable.toImmutable());
		mob.setItemSlot(EquipmentSlot.MAINHAND, hand);
	}

	/**
	 * 飞盘变种生物「有几率附带新增飞盘附魔」：<b>动量增加</b> / <b>寻猎</b> / <b>弹力增加</b>。
	 *
	 * <p>只对主手拿着 {@link ThrowingDiscItem} 的生物生效，按难度先摇一次触发概率
	 * （简单 10% / 普通 20% / 困难 30%），再用两种附魔在注册表里的
	 * {@code weight}（玩家指定：动能 15、寻猎 7、弹力增加 5）加权抽取<b>一种</b>，等级在
	 * {@code 1..max_level} 内随机。只在新生成时调用一次，区块重载不会重复附魔。
	 *
	 * <p>已是同一附魔的物品不覆盖（保持更高等级），与忠诚附魔的处理口径一致。
	 */
	public static void enchantDiscBonusesOnSpawn(Mob mob) {
		ItemStack hand = mob.getMainHandItem();
		if (!(hand.getItem() instanceof ThrowingDiscItem)) {
			return;
		}
		RandomSource random = mob.getRandom();
		float chance = switch (mob.level().getDifficulty()) {
			case EASY -> BONUS_ENCHANT_EASY;
			case NORMAL -> BONUS_ENCHANT_NORMAL;
			case HARD -> BONUS_ENCHANT_HARD;
			default -> 0.0F;
		};
		if (chance <= 0.0F || random.nextFloat() >= chance) {
			return;
		}

		var registry = mob.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
		var kinetic = registry.getOrThrow(full_funny.util.DiscEnchantments.MOMENTUM_INCREASE);
		var hunting = registry.getOrThrow(full_funny.util.DiscEnchantments.HUNTING);
		// ★ 玩家要求：弹力增加也进飞盘变种的附魔池（最高 II 级，
		//   等级上限在下面统一 clamp 到 2）。
		var elasticity = registry.getOrThrow(full_funny.util.DiscEnchantments.ELASTICITY);
		// ★ 忠诚武器的动量增加走 {@link #enchantKineticOnLoyaltySpawn(Mob)} 的
		//   1% / 2% / 4% 专用规则；这里只给非忠诚飞盘摇旧的动能 / 寻猎 / 弹力增加，
		//   免得忠诚变种被旧的高概率再附一次动能。
		var loyalty = registry.getOrThrow(Enchantments.LOYALTY);
		boolean loyal = EnchantmentHelper.getItemEnchantmentLevel(loyalty, hand) > 0;
		int kineticWeight = loyal ? 0 : Math.max(0, kinetic.value().getWeight());
		int huntingWeight = Math.max(0, hunting.value().getWeight());
		int elasticityWeight = Math.max(0, elasticity.value().getWeight());
		int totalWeight = kineticWeight + huntingWeight + elasticityWeight;
		if (totalWeight <= 0) {
			return;
		}
		int roll = random.nextInt(totalWeight);
		var chosen = kinetic;
		if (roll >= kineticWeight) {
			roll -= kineticWeight;
			chosen = hunting;
			if (roll >= huntingWeight) {
				chosen = elasticity;
			}
		}
		if (EnchantmentHelper.getItemEnchantmentLevel(chosen, hand) > 0) {
			return; // 已有同一附魔：不覆盖更高等级
		}
		// ★ 玩家要求：飞盘变种生物的飞盘附魔等级最多为二级。
		int maxLevel = Math.min(2, Math.max(1, chosen.value().getMaxLevel()));
		int level = 1 + random.nextInt(maxLevel);
		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(hand));
		mutable.set(chosen, level);
		EnchantmentHelper.setEnchantments(hand, mutable.toImmutable());
		mob.setItemSlot(EquipmentSlot.MAINHAND, hand);
	}

	/**
	 * 飞盘变种生物手里的飞盘<b>有几率附带药水效果</b>（玩家要求）。
	 *
	 * <table>
	 *   <tr><th>效果</th><th>简单</th><th>普通</th><th>困难</th><th>时长</th></tr>
	 *   <tr><td>瞬间伤害 I</td><td>2%</td><td>3%</td><td>5%</td><td>瞬时</td></tr>
	 *   <tr><td>瞬间伤害 II</td><td>—</td><td>—</td><td>5%</td><td>瞬时</td></tr>
	 *   <tr><td>虚弱 I</td><td>2%</td><td>2%</td><td>3%</td><td>8 / 12 / 15 秒</td></tr>
	 *   <tr><td>中毒 I（沼骸为凋零）</td><td>3%</td><td>5%</td><td>5%</td><td>5 / 10 / 15 秒</td></tr>
	 * </table>
	 *
	 * <p>四行各自独立摇。形态统一为<b>饮用形</b>（命中那一只才挂效果，不做范围 / 区域云）。
	 * 残余量固定 1~2 次 —— 这枚盘扔出去、或作为掉落物被捡起时都只够再用 1~2 下。
	 *
	 * <p>开关：游戏规则 {@code do_mob_throwing_disc_have_effects}
	 * （玩家原名 {@code DoMobThrowingDiscHaveEffects}；26.1.2 规则名只允许小写下划线）。
	 * 关掉只影响新生成时摇不摇，已经带药的飞盘不受影响。
	 *
	 * <p>只在新生成时调用一次；已有 {@code POTION_DISC} 组件的不覆盖。
	 */
	public static void applyPotionOnSpawn(Mob mob) {
		ItemStack hand = mob.getMainHandItem();
		if (!(hand.getItem() instanceof ThrowingDiscItem)) {
			return;
		}
		if (!BlackHoleGameRule.mobThrowingDiscHaveEffects(mob.level())) {
			return;
		}
		if (hand.has(FullFunnyModDataComponents.POTION_DISC.get())) {
			return;
		}
		int tier = switch (mob.level().getDifficulty()) {
			case EASY -> 0;
			case NORMAL -> 1;
			case HARD -> 2;
			default -> -1;
		};
		if (tier < 0) {
			return;
		}

		RandomSource random = mob.getRandom();
		// 1~2 次残余量，整枚盘共用同一个数（多条效果一起扣，一起耗尽）。
		int charges = POTION_CHARGES_MIN
				+ random.nextInt(POTION_CHARGES_MAX - POTION_CHARGES_MIN + 1);
		List<PotionDiscData.Entry> entries = new ArrayList<>();

		if (random.nextFloat() < POTION_INSTANT_DAMAGE_I[tier]) {
			entries.add(potionEntry(MobEffects.INSTANT_DAMAGE, 0, 0, charges));
		}
		if (random.nextFloat() < POTION_INSTANT_DAMAGE_II[tier]) {
			entries.add(potionEntry(MobEffects.INSTANT_DAMAGE, 1, 0, charges));
		}
		if (random.nextFloat() < POTION_WEAKNESS[tier]) {
			entries.add(potionEntry(MobEffects.WEAKNESS, 0,
					POTION_WEAKNESS_SECONDS[tier] * 20, charges));
		}
		if (random.nextFloat() < POTION_POISON[tier]) {
			// ★ 玩家注记：沼骸的中毒换成凋零，概率 / 时长沿用中毒那一行。
			Holder<MobEffect> effect = mob instanceof net.minecraft.world.entity.monster.skeleton.Bogged
					? MobEffects.WITHER
					: MobEffects.POISON;
			entries.add(potionEntry(effect, 0, POTION_POISON_SECONDS[tier] * 20, charges));
		}
		if (entries.isEmpty()) {
			return;
		}
		hand.set(FullFunnyModDataComponents.POTION_DISC.get(),
				new PotionDiscData(List.copyOf(entries)));
		mob.setItemSlot(EquipmentSlot.MAINHAND, hand);
	}

	/** 把「一种效果 + 时长 + 等级」包成一条饮用形药水记录。 */
	private static PotionDiscData.Entry potionEntry(Holder<MobEffect> effect, int amplifier,
			int durationTicks, int charges) {
		PotionContents contents = PotionContents.EMPTY.withEffectAdded(
				new MobEffectInstance(effect, durationTicks, amplifier));
		return new PotionDiscData.Entry(charges, PotionDiscData.DRINK, contents);
	}

	/** 这只生物身上是否已经挂了投掷 AI（防止重复添加 / 重复执行）。 */
	public static boolean hasDiscGoal(Mob mob) {
		for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
			if (wrapped.getGoal() instanceof ThrowingDiscMobGoal) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 补挂投掷 AI。
	 *
	 * <p>生物的目标列表（{@code goalSelector}）不会存档 —— 区块重新加载时是按构造函数重建的，
	 * 所以手里还拿着飞盘的生物需要在 {@code EntityJoinLevelEvent} 里把这条 AI 补回去，
	 * 否则重进游戏后它就只会拿着飞盘发呆。
	 */
	public static void ensureGoal(Mob mob) {
		markArcher(mob);
		// 每次挂 AI 都顺手把主手飞盘的掉落概率写回原版（见 restoreVanillaDropChance）。
		restoreVanillaDropChance(mob);
		// 与骷髅一致：持远程武器的怪不该有近战 goal，直接移掉（区块重建后会重挂，见巡检）。
		stripMeleeGoals(mob);
		// ★ 猪灵 / 猪灵蛮兵是 <b>Brain AI</b>：只往 goalSelector 塞投掷 goal 会被 Brain
		//   每 tick 设置的移动目标盖掉，而且 Brain 里的近战 / 弩行为还在 —— 猪灵会冲上来
		//   用飞盘敲人。所以这里换成「替换 Brain 的 FIGHT 活动」（见 PiglinDiscBrain）。
		if (mob instanceof AbstractPiglin) {
			PiglinDiscBrain.install(mob);
			return;
		}
		if (hasDiscGoal(mob)) {
			return;
		}
		// 优先级 2 与原版弓 AI 的定位一致（高于游荡 5/7、低于紧急行为）；
		// 占 MOVE+LOOK 后自己负责走位：远处贴近、射程内站定、被贴脸 strafe 后退。
		mob.goalSelector.addGoal(2, new ThrowingDiscMobGoal(mob));
	}

	/** 射手标记键（写在生物 persistent data 上，随存档保留）。 */
	private static final String ARCHER_TAG = "full_funny_disc_archer";

	/**
	 * ★ 飞盘变种<b>永久身份</b>标记：退役成近战后 {@link #ARCHER_TAG} 会变 false，
	 * 但近战攻击仍要带「相应的药水效果」，所以另立一个永不清除的标记来认「它曾经是飞盘变种」。
	 * 只在 {@link #tryArm} 真正发出飞盘时打上，随存档保留。
	 */
	private static final String VARIANT_TAG = "full_funny_disc_variant";

	/** 打上飞盘变种的永久身份（发盘时调用，永不清除）。 */
	public static void markVariant(Mob mob) {
		mob.getPersistentData().putBoolean(VARIANT_TAG, true);
	}

	/** 这只生物是不是（或曾经是）飞盘变种 —— 退役成近战后依然为 true。 */
	public static boolean isVariant(Mob mob) {
		return mob.getPersistentData().getBoolean(VARIANT_TAG).orElse(false);
	}

	/** 「正在找飞盘」标记键：缴械后先去找盘，实在找不到才转近战。 */
	private static final String SEEK_TAG = "full_funny_seek_disc";

	/** 找盘失败计数键：巡检每 20 刻 +1，累计到 {@link #SEEK_GIVE_UP} 次才放弃。 */
	private static final String SEEK_FAIL_TAG = "full_funny_seek_fail";

	/** 掉落飞盘上的「原主人 UUID」键：用来区分「老飞盘」（自己掉的）与「新飞盘」（别人的）。 */
	public static final String DISC_OWNER_TAG = "full_funny_disc_owner_uuid";

	/** 找盘失败的容忍次数：20 刻 × 6 = 6 秒找不到才转近战。 */
	private static final int SEEK_GIVE_UP = 6;

	/**
	 * <b>取件接触半径</b>（格）：和正常物品拾取一样，只有飞盘贴到身上才捡。
	 *
	 * <p>玩家要求：原来的 4.5 格是「拾取范围」，太大了 —— 远处根本没碰到的盘也会进背包。
	 * 现在 4.5（其实是更宽的 {@link #SEARCH_RADIUS}）只用于<b>寻路</b>：
	 * 范围内有盘就走过去，走到位、真正接触到了才捡。
	 */
	public static final double PICKUP_RADIUS = 0.5D;

	/** 主动寻路找盘的搜索半径（格）：范围内有飞盘就走过去捡（自己的优先）。 */
	public static final double SEARCH_RADIUS = 12.0D;

	/** 寻路目标实体 id / 下次允许重新寻路的时刻（避免每 tick moveTo 导致原地转圈）。 */
	private static final String SEEK_TARGET_TAG = "full_funny_seek_target";
	private static final String SEEK_REPATH_TAG = "full_funny_seek_repath";

	/** 这只射手手里这枚是不是<b>捡来的别人家的</b>盘（掉落时不按「怪物掉落品质」压耐久）。 */
	private static final String BORROWED_TAG = "full_funny_borrowed_disc";

	/** 寻路范围按难度给：简单 8 / 普通 12 / 困难 16 格（和平按普通）。 */
	public static double searchRadius(Mob mob) {
		return switch (mob.level().getDifficulty()) {
			case EASY -> 8.0D;
			case HARD -> 16.0D;
			default -> 12.0D;
		};
	}

	/**
	 * 怪物掉落飞盘的<b>统一破损耐久</b>：剩余 10%~30% 格耐久（红色区间）。
	 *
	 * <p>死亡按概率掉落与盾牌格挡掉落都走这里，保证两者耐久口径一致（玩家要求）。
	 *
	 * <p>★ 用「剩余占比」而不是原版 {@code dropCustomDeathLoot} 那条偏满的公式：
	 * 原版 {@code max - random.nextInt(1 + random.nextInt(max-3))} 平均剩余 ~75%，
	 * 对高耐久飞盘（铁 250 / 钻石 1561）几乎等于满耐久 —— 玩家看到的「完整飞盘」
	 * 就是这么来的。这里按原版生物掉落手持工具时「明显破损」的观感，把剩余量
	 * 压到最大耐久的 10%~30%（配合 {@code ThrowingDiscItem#getBarColor} 的纯红档）。
	 *
	 * <p>★ 降级只降不升：随机出的目标耐久若比飞盘原本的还高（例如一枚已经磨到只剩 4%
	 * 的盘，随机落到 10%~30%），旧写法会把 damage 直接覆盖成较小值，等于凭空把快碎的盘
	 * 「修好」、耐久反而变多。这里取「目标 damage」与「原 damage」中较大者，保证掉落
	 * 绝不会让耐久回升。
	 */
	public static ItemStack degradeDisc(ItemStack stack, RandomSource random) {
		if (stack.isEmpty() || !stack.isDamageableItem()) {
			return stack.copy();
		}
		int max = stack.getMaxDamage();
		// 剩余 10%~30% 耐久 ⇒ 耐久条落在红色区间（配合 ThrowingDiscItem#getBarColor 的纯红档）。
		int minLeft = Math.max(1, max / 10);
		int span = Math.max(1, max / 5);
		int left = minLeft + random.nextInt(span + 1);
		left = Math.min(left, max);
		// ★ 降级不回升：damage 取较大者 ⇒ 耐久只减不增。
		int targetDamage = Math.max(max - left, stack.getDamageValue());
		targetDamage = Math.min(targetDamage, max);
		ItemStack degraded = stack.copy();
		degraded.setDamageValue(targetDamage);
		return degraded;
	}

	/** 手里这枚盘是不是捡来的（不是它自己生成时就带着的那枚）。 */
	public static boolean isBorrowedDisc(Mob mob) {
		return mob.getPersistentData().getBoolean(BORROWED_TAG).orElse(false);
	}

	/** 取件 / 装备时记下这枚盘的来历。 */
	public static void markBorrowed(Mob mob, boolean borrowed) {
		mob.getPersistentData().putBoolean(BORROWED_TAG, borrowed);
	}

	/** 这只射手是否正在「找飞盘」（缴械后、还没放弃）。 */
	public static boolean isSeeking(Mob mob) {
		return mob.getPersistentData().getBoolean(SEEK_TAG).orElse(false);
	}

	/** 开始找盘：清零失败计数并置标记。 */
	public static void beginSeek(Mob mob) {
		mob.getPersistentData().putBoolean(SEEK_TAG, true);
		mob.getPersistentData().putInt(SEEK_FAIL_TAG, 0);
	}

	/** 结束找盘（捡回飞盘 / 放弃转近战都会调）。 */
	public static void endSeek(Mob mob) {
		mob.getPersistentData().putBoolean(SEEK_TAG, false);
		mob.getPersistentData().putInt(SEEK_FAIL_TAG, 0);
	}

	/** 找盘失败一次；返回 {@code true} 表示已连续失败到该放弃的程度。 */
	public static boolean recordSeekFail(Mob mob) {
		int fails = mob.getPersistentData().getIntOr(SEEK_FAIL_TAG, 0) + 1;
		mob.getPersistentData().putInt(SEEK_FAIL_TAG, fails);
		return fails >= SEEK_GIVE_UP;
	}

	/** 给一枚掉落的飞盘打上原主人 UUID（缴械 / 盾反掉盘时调用）。 */
	public static void tagDroppedDisc(net.minecraft.world.entity.item.ItemEntity drop,
			net.minecraft.world.entity.Entity owner) {
		if (owner != null) {
			drop.getPersistentData().putString(DISC_OWNER_TAG, owner.getUUID().toString());
		}
	}

	/**
	 * 在给定半径内找地上的飞盘；<b>优先「老飞盘」</b>（持久数据里原主人 UUID = 自己），
	 * 其次才按距离挑「新飞盘」。
	 *
	 * <p>寻路检测用 {@link #searchRadius(Mob)}（按难度 8/12/16），真正捡起时再按
	 * {@link #PICKUP_RADIUS}（贴身接触）判定 —— 两个范围分开。
	 *
	 * @return 找到的掉落飞盘，或 {@code null}
	 */
	public static net.minecraft.world.entity.item.ItemEntity findGroundDisc(Mob mob, double radius) {
		if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel level)) {
			return null;
		}
		String myUuid = mob.getUUID().toString();
		net.minecraft.world.entity.item.ItemEntity bestOld = null;
		double bestOldDist = Double.MAX_VALUE;
		net.minecraft.world.entity.item.ItemEntity bestAny = null;
		double bestAnyDist = Double.MAX_VALUE;
		for (net.minecraft.world.entity.item.ItemEntity drop : level.getEntitiesOfClass(
				net.minecraft.world.entity.item.ItemEntity.class,
				mob.getBoundingBox().inflate(radius),
				e -> !e.getItem().isEmpty() && e.getItem().getItem() instanceof ThrowingDiscItem)) {
			double dist = mob.distanceToSqr(drop);
			if (myUuid.equals(drop.getPersistentData().getStringOr(DISC_OWNER_TAG, ""))) {
				if (dist < bestOldDist) {
					bestOld = drop;
					bestOldDist = dist;
				}
			} else if (dist < bestAnyDist) {
				bestAny = drop;
				bestAnyDist = dist;
			}
		}
		return bestOld != null ? bestOld : bestAny;
	}

	/** 只看贴身接触范围有没有盘（正常拾取口径）。 */
	public static net.minecraft.world.entity.item.ItemEntity findGroundDisc(Mob mob) {
		return findGroundDisc(mob, PICKUP_RADIUS);
	}

	/**
	 * 射手找盘这一 tick 的行为：<b>范围内有盘就走过去，贴身了才捡</b>。
	 *
	 * <p>玩家要求：把「拾取范围」改回正常（贴身），被改的是<b>寻路范围</b> ——
	 * 搜索半径内（按难度 8/12/16）有飞盘就走向它，优先级「自己的老盘 &gt; 别人的盘」。
	 *
	 * <p>防转圈：只有目标换了 / 没有路径 / 40 刻到期才重新 {@code moveTo}，不每 tick 重算；
	 * 也<b>不再手动 setLookAt</b>（寻路自己会转向），且 {@code ArcherCombatEvents} 在找盘期间
	 * 不再掰身体朝向 —— 两套控制不会打架。
	 *
	 * @return {@code true} 表示本 tick 已由「找盘」接管（调用方不要再跑攻击走位）
	 */
	public static boolean tickSeek(Mob mob) {
		if (!isSeeking(mob)) {
			return false;
		}
		net.minecraft.world.entity.item.ItemEntity disc = findGroundDisc(mob, searchRadius(mob));
		if (disc == null) {
			mob.getNavigation().stop();
			return true; // 搜索范围内没盘：交给巡检累计失败次数
		}
		if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel level)) {
			return true;
		}
		long now = level.getGameTime();
		boolean touching = mob.distanceToSqr(disc) <= PICKUP_RADIUS * PICKUP_RADIUS
				|| mob.getBoundingBox().inflate(PICKUP_RADIUS).intersects(disc.getBoundingBox());
		if (touching) {
			ItemStack stack = disc.getItem().copy();
			boolean own = mob.getUUID().toString()
					.equals(disc.getPersistentData().getStringOr(DISC_OWNER_TAG, ""));
			// ★ 捡来的盘不改变它的「掉落品质」：只有自己的老盘才修回可用耐久；
			//   别人的盘照它自己的耐久来，之后仅按发射次数磨损（markBorrowed 让掉落时跳过降级）。
			markBorrowed(mob, !own);
			if (own) {
				restoreDiscDurability(stack);
			}
			mob.setItemSlot(HAND, stack);
			// ★ 掉率统一走原版：不管这枚盘是「生成时发的」还是「地上捡回来的」，
			//   主手槽都写成原版默认的装备掉落概率，死亡时由原版 dropCustomDeathLoot 掷骰。
			mob.setDropChance(HAND, net.minecraft.world.entity.DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE);
			MobDiscThrower.rememberReach(mob);
			disc.discard();
			endSeek(mob);
			ensureGoal(mob);
			return true;
		}

		int tracked = mob.getPersistentData().getIntOr(SEEK_TARGET_TAG, -1);
		long nextRepath = mob.getPersistentData().getLongOr(SEEK_REPATH_TAG, 0L);
		if (tracked != disc.getId() || now >= nextRepath || mob.getNavigation().isDone()) {
			mob.getNavigation().moveTo(disc, 1.0D);
			mob.getPersistentData().putInt(SEEK_TARGET_TAG, disc.getId());
			mob.getPersistentData().putLong(SEEK_REPATH_TAG, now + 40L);
		}
		return true;
	}

	/**
	 * 把「怪物掉落品质」的残破飞盘修回可用耐久。
	 *
	 * <p>{@code ThrowingDiscEntity#reflectOffShield} 掉出来的盘只剩 1~3 点耐久；直接再扔时
	 * {@code MobDiscThrower#throwAt} 会先 +1 磨损，若正好只剩 1 点就会达到上限、碎在手里且
	 * <b>不生成飞盘实体</b>（看起来就是「发射飞盘直接消失」）；就算还剩 2~3 点，第一次砸到
	 * 东西 {@code wearOut()} 也会立刻碎。「低耐久掉落」是给玩家捡去用的奖励，怪物自己捡回
	 * 来则是重新装备 —— 直接修满，保证能正常再扔。
	 */
	private static void restoreDiscDurability(ItemStack stack) {
		if (!stack.isEmpty() && stack.isDamageableItem() && stack.getDamageValue() > 0) {
			stack.setDamageValue(0);
		}
	}

	/**
	 * 把这只生物标记成「掷盘射手」。
	 *
	 * <p>用 persistent data 而不是「此刻手里有没有飞盘」：飞盘掷出后主手为空、
	 * 要等它回旋回手，这期间仍然要保持射手的走位与距离。
	 */
	public static void markArcher(Mob mob) {
		if (!isArcher(mob)) {
			mob.getPersistentData().putBoolean(ARCHER_TAG, true);
		}
	}

	/** 这只生物是不是「掷盘射手」。 */
	public static boolean isArcher(Mob mob) {
		return mob.getPersistentData().getBoolean(ARCHER_TAG).orElse(false);
	}

	/**
	 * 射手是否已经被<b>彻底缴械</b>：主手没飞盘，附近也找不到属于它的飞行中飞盘。
	 *
	 * <p>只有「真的丢了」（盾牌拍飞成掉落物、耐久耗尽碎掉）才为 {@code true}；
	 * 飞盘正常掷出、正在飞回来的途中，能按 {@code owner} 找到实体，所以不算缴械。
	 */
	public static boolean isDisarmed(Mob mob) {
		if (holdsDisc(mob)) {
			return false;
		}
		if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel level)) {
			return false;
		}
		return level.getEntitiesOfClass(ThrowingDiscEntity.class,
				mob.getBoundingBox().inflate(96.0D), disc -> disc.getOwner() == mob).isEmpty();
	}

	/**
	 * 射手找盘失败、彻底放弃 ⇒ 撤销射手身份并恢复近战。
	 *
	 * <p>玩家要求：这种「没盘可用」的近战是<b>弱化版</b>——
	 * <ul>
	 *   <li>伤害只有<b>空手伤害</b>（{@link net.minecraft.world.entity.ai.attributes.Attributes#ATTACK_DAMAGE}
	 *       = 1.0，与玩家空手一致），不再有怪物原本的近战伤害；</li>
	 *   <li>移速<b>减慢到僵尸水平</b>（{@code 0.23}，26.1.2 的属性口径）；</li>
	 *   <li>猪灵则调到<b>僵尸猪灵冲向目标的速度</b>——原版 0.23 基础 + 0.05 愤怒加成 = 0.28
	 *       （玩家印象里的「1.0」是旧版本的属性口径，26.1.2 整体缩小了十倍，见
	 *       {@code Player#createAttributes()} 的 0.1）。</li>
	 * </ul>
	 * 模拟原版「骷髅没弓就挂回近战」的行为，但保留上面的弱化。
	 */
	public static void retireArcher(Mob mob) {
		mob.getPersistentData().putBoolean(ARCHER_TAG, false);
		endSeek(mob);
		// ★ 弱化近战：空手伤害 + 减速（僵尸 / 僵尸猪灵口径）。
		applyWeakMeleeAttributes(mob);
		// 猪灵：把 Brain 的 FIGHT 活动换回原版（近战 / 长矛 / 弩）。
		if (mob instanceof AbstractPiglin) {
			PiglinDiscBrain.restore(mob);
			return;
		}
		for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
			String name = wrapped.getGoal().getClass().getSimpleName();
			if (name.contains("MeleeAttack") || name.contains("ZombieAttack") || name.contains("SpearUse")) {
				return; // 已经有近战 goal 了
			}
		}
		// MeleeAttackGoal 是原版近战 goal 的公开基类（ZombieAttackGoal 就继承它）。
		// 26.1.2 起它要求 PathfinderMob，不是所有 Mob 都满足，所以先判类型。
		if (mob instanceof net.minecraft.world.entity.PathfinderMob pathfinder) {
			mob.goalSelector.addGoal(3,
					new net.minecraft.world.entity.ai.goal.MeleeAttackGoal(pathfinder, 1.0D, false));
		}
	}

	/**
	 * 放弃找盘后的弱化属性：空手伤害 + 僵尸级移速（猪灵用僵尸猪灵冲速）。
	 *
	 * <p>都用 {@code setBaseValue} 直接改基础值，避免瞬时装甲 / BABY 修饰把值再加回去。
	 */
	private static void applyWeakMeleeAttributes(Mob mob) {
		var damage = mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
		if (damage != null) {
			damage.setBaseValue(1.0D); // 空手伤害（玩家空手 = 1）
		}
		var speed = mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
		if (speed != null) {
			// 僵尸 0.23；僵尸猪灵冲向目标 0.23 + 0.05 = 0.28
			speed.setBaseValue(mob instanceof AbstractPiglin ? 0.28D : 0.23D);
		}
	}

	/**
	 * 让射手做一次横向闪避（挨打时由 {@code ArcherCombatEvents} 按难度概率调用）。
	 *
	 * <p>两条 AI 各自维护自己的状态，所以这里只负责分流：
	 * <ul>
	 *   <li>猪灵（Brain AI）⇒ {@link PiglinDiscBrain#requestDodge}；</li>
	 *   <li>骷髅（goalSelector AI）⇒ 找到那条 {@link ThrowingDiscMobGoal} 直接请求。</li>
	 * </ul>
	 */
	public static void requestDodge(Mob mob, int side, net.minecraft.world.entity.LivingEntity attacker) {
		if (mob instanceof AbstractPiglin) {
			PiglinDiscBrain.requestDodge(mob, side, attacker);
			return;
		}
		for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
			if (wrapped.getGoal() instanceof ThrowingDiscMobGoal goal) {
				goal.requestDodge(side, attacker);
				return;
			}
		}
	}

	/**
	 * 移除生物的近战攻击 goal（僵尸 {@code ZombieAttackGoal} / 骷髅 {@code MeleeAttackGoal} /
	 * 26.1.2 {@code SpearUseGoal} 等）。射手只该扔飞盘。
	 *
	 * <p>按类名匹配，覆盖面广、不依赖具体原版类是否可见。区块重载会按构造函数重建 goal，
	 * 所以 {@code MobLoyaltyAutoOrbit} 每 20 刻巡检时也会再调一次。
	 */
	public static void stripMeleeGoals(Mob mob) {
		java.util.List<net.minecraft.world.entity.ai.goal.Goal> toRemove = new java.util.ArrayList<>();
		for (WrappedGoal wrapped : mob.goalSelector.getAvailableGoals()) {
			String name = wrapped.getGoal().getClass().getSimpleName();
			// 只认「近战攻击」类：不误伤投掷 / 游荡 / 看玩家 / 破门。
			if (name.contains("MeleeAttack") || name.contains("ZombieAttack")
					|| name.contains("SpearUse") || name.contains("DelayedAttack")) {
				toRemove.add(wrapped.getGoal());
			}
		}
		for (net.minecraft.world.entity.ai.goal.Goal goal : toRemove) {
			mob.goalSelector.removeGoal(goal);
		}
	}

}
