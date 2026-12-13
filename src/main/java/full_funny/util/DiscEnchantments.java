package full_funny.util;

import java.util.Map;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

import full_funny.FullFunnyMod;

/**
 * <b>飞盘专属附魔</b>的注册 id 与等级查询。
 *
 * <p>飞盘相关附魔全部走数据包注册（{@code data/full_funny/enchantment/*.json}），
 * Java 侧只需要知道它们的 {@link ResourceKey}：
 * <ul>
 *   <li>{@code momentum_increase}（<b>动量增加</b>）—— 只作用于普通飞盘：
 *       出手速度 {@code V0 = (1 + 0.2n) V}，碰撞只改方向不减速，
 *       伤害同样按 {@code D = D0 × (1 + 0.2n)} 缩放（5 级 ×2）—— 与速度、物理冲量比
 *       三条曲线统一，见 {@link #momentumDamageMultiplier}。旧 id {@code kinetic_increase}
 *       已彻底删除（JSON / 语言条目 / Java 键都不再注册），避免出现两个同名附魔；</li>
 *   <li>{@code hunting}（寻猎）—— 重盘第一次命中后追踪范围每级 +1 格（普通飞盘飞行途中转向）。</li>
 * </ul>
 *
 * <p>★ 「万有引力（attraction）」附魔已整体删除：附魔 JSON、工具栏标签、Java 侧读取与
 * 吸引逻辑都不在了，这里也不再有 {@code ATTRACTION} 键 —— 别再从旧备份把它带回来。
 *
 * <p>「借用重盘」的普通飞盘要能把重盘上的附魔一起算进来，所以这里同时提供
 * 「本体等级 ∪ 合并附魔表等级」的查询：同一个附魔取最高等级，
 * 与 {@link HeavyMaceReference} 的借用规则一致。
 */
public final class DiscEnchantments {

	/** 动量增加的新注册名（附魔台 / 战利品 / 生物装备都产出这个 id）。 */
	public static final ResourceKey<Enchantment> MOMENTUM_INCREASE = key("momentum_increase");

	/**
	 * 读「动量增加」等级。
	 *
	 * <p>旧 id {@code kinetic_increase} 已整体删除：它当年虽然 weight=1 且 supported_items 为空，
	 * 但仍会被注册进附魔表，在 JEI / 附魔列表里显示成第二个「动量增加」。现在只认新 id。
	 */
	public static int momentumLevel(RegistryAccess registries, ItemStack stack) {
		return level(registries, stack, MOMENTUM_INCREASE);
	}

	/** 每级速度倍率增量：出手速 {@code V0 = (1 + 0.2n) V}。 */
	public static final double MOMENTUM_SPEED_PER_LEVEL = 0.2D;

	/**
	 * 每级<b>伤害</b>倍率增量：{@code D = D0 × (1 + 0.2n)}。
	 *
	 * <p>玩家反馈原「每级 +1（5 级 ×6）」过强，2026-12-13 改为与速度系数一致的 0.2n：
	 * 5 级 ×2（重盘基础 6 点 → 12 点）。伤害、出手速度、物理冲量比三条曲线统一。
	 */
	public static final double MOMENTUM_DAMAGE_PER_LEVEL = 0.2D;

	/** 速度倍率 {@code V0 / V}。 */
	public static double speedMultiplier(int level) {
		return 1.0D + MOMENTUM_SPEED_PER_LEVEL * Math.max(0, level);
	}

	/**
	 * 动量增伤倍率：{@code D = D0 × (1 + 0.2n)}（5 级 ×2）。
	 *
	 * <p>物理上，碰撞只改方向不减速时冲量比 {@code |J|/|J0| = V0/V = 1 + 0.2n}
	 * （{@code J = Delta p}，入射出射速率同为 V0、偏转角相同，m 与 sin(theta/2) 约掉）。
	 * 现在伤害系数取 {@value #MOMENTUM_DAMAGE_PER_LEVEL}，正好等于冲量比系数，
	 * 伤害、出手速度、冲量比三者同曲线。
	 *
	 * <p>速度仍按 {@code 1 + 0.2n}（飞行手感不变）；伤害走同一条曲线。
	 */
	public static float momentumDamageMultiplier(int level) {
		return (float) (1.0D + MOMENTUM_DAMAGE_PER_LEVEL * Math.max(0, level));
	}

	/** 寻猎：所有飞盘可附；投掷锁定与飞行转向共用 n 格半径，重盘另有首击后近处追踪。 */
	public static final ResourceKey<Enchantment> HUNTING = key("hunting");

	/**
	 * 弹力（elasticity）：这一趟的<b>弹射次数上限 ×(2 × 等级)</b>。
	 *
	 * <p>玩家指定：最高 IV 级，公式 2n —— 也就是 I 级 ×2、II 级 ×4、III 级 ×6、IV 级 ×8；
	 * 无附魔（n=0）时保底 ×1（不放大也不缩小）。
	 * 材质基础值见 {@code ThrowingDiscEntity#ricochetLimitFor}（金 8 / 下界合金·重盘 5 /
	 * 钻石·幽匿·末影 4 / 铁 3 / 铜 2），所以金盘 IV 级是 64 次。
	 */
	public static final ResourceKey<Enchantment> ELASTICITY = key("elasticity");

	private DiscEnchantments() {
	}

	/**
	 * <b>飞行中的飞盘</b>的击退加成 —— 只吃<b>冲击（Punch）</b>。
	 *
	 * <p>玩家要求把两个附魔的收益拆开：
	 * <ul>
	 *   <li><b>冲击</b> ⇒ 增幅<b>飞行中</b>飞盘打中生物的击退；</li>
	 *   <li><b>击退</b> ⇒ 增幅<b>跟随（环绕）飞盘</b>与<b>手持飞盘近战</b>的击退（见
	 *       {@link #meleeKnockbackBonus}）。</li>
	 * </ul>
	 *
	 * <p>两个附魔在原版数据里都是 {@code minecraft:knockback} 效果，
	 * {@code linear(base=1.0, per_level_above_first=1.0)} ⇒ 每级 +1。
	 */
	public static int flyingKnockbackBonus(RegistryAccess registries, ItemStack stack) {
		return level(registries, stack, Enchantments.PUNCH);
	}

	/**
	 * <b>跟随（环绕）飞盘 / 手持飞盘近战</b>的击退加成 —— 只吃<b>击退（Knockback）</b>。
	 *
	 * <p>与 {@link #flyingKnockbackBonus} 成对，各自只认自己那一个附魔（玩家要求）。
	 */
	public static int meleeKnockbackBonus(RegistryAccess registries, ItemStack stack) {
		return level(registries, stack, Enchantments.KNOCKBACK);
	}

	/**
	 * 火焰附加在飞盘三种形态下的统一结算：投掷飞行命中、环绕（跟随）飞盘命中。
	 *
	 * <p>原版火焰附加的数据效果要求 {@code damage_source_properties.is_direct = true}，
	 * 而飞盘的伤害源把 {@code directEntity} 记成飞盘自己、{@code causingEntity} 是主人，
	 * 不是「直接攻击」，所以 {@link EnchantmentHelper#doPostAttackEffectsWithItemSource}
	 * 不会替飞盘点火。这里按原版火焰附加的时长（每级 4 秒）显式点燃。
	 *
	 * <p>玩家手持飞盘的近战攻击仍由原版 {@code Player#attack} 的 post-attack 结算，
	 * 不需要在飞盘实体里重复处理。
	 */
	public static void igniteWithFireAspect(net.minecraft.server.level.ServerLevel level,
			LivingEntity target, ItemStack stack) {
		int fireAspect = fireAspectLevel(level.registryAccess(), stack);
		if (fireAspect > 0 && target != null && target.isAlive()) {
			target.igniteForSeconds(4.0F * fireAspect);
		}
	}

	/** 这件物品上的火焰附加等级（没有 / 注册表里找不到都算 0）。 */
	public static int fireAspectLevel(RegistryAccess registries, ItemStack stack) {
		return level(registries, stack, Enchantments.FIRE_ASPECT);
	}

	private static ResourceKey<Enchantment> key(String name) {
		return ResourceKey.create(Registries.ENCHANTMENT,
				Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, name));
	}

	/** 这件物品上这个附魔的等级；没有 / 注册表里找不到都算 0。 */
	public static int level(RegistryAccess registries, ItemStack stack, ResourceKey<Enchantment> enchantment) {
		if (registries == null || stack == null || stack.isEmpty()) {
			return 0;
		}
		return registries.lookupOrThrow(Registries.ENCHANTMENT).get(enchantment)
				.map(holder -> EnchantmentHelper.getItemEnchantmentLevel(holder, stack))
				.orElse(0);
	}

	/**
	 * 本体等级与「借来的重盘附魔并集」取最高。
	 *
	 * @param merged 背包里所有重盘的合并附魔；不借重盘时传 {@code null}
	 */
	public static int level(RegistryAccess registries, ItemStack stack,
			HeavyMaceReference.Merged merged, ResourceKey<Enchantment> enchantment) {
		int best = level(registries, stack, enchantment);
		if (merged == null) {
			return best;
		}
		for (Map.Entry<Holder<Enchantment>, Integer> entry : merged.levels().entrySet()) {
			if (entry.getKey().is(enchantment)) {
				best = Math.max(best, entry.getValue());
			}
		}
		return best;
	}
}
