package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import full_funny.FullFunnyMod;

/**
 * <b>重盘 / 末影飞盘的专属伤害类型 —— 用来绕过举盾。</b>
 *
 * <h2>为什么非得新建伤害类型</h2>
 * <p>26.1.2 的格挡已经完全组件化（{@code DataComponents.BLOCKS_ATTACKS}）：
 * {@code LivingEntity#applyItemBlocking} 里会读盾牌组件上的
 * {@code bypassedBy}（一个 {@link net.minecraft.core.HolderSet}），
 * 目标伤害类型在里面就<b>整段跳过格挡</b>；而原版盾牌的 {@code bypassedBy}
 * 指向标签 {@code #minecraft:bypasses_shield}
 * （{@code Items} 里构造盾牌时取的就是 {@code DamageTypeTags.BYPASSES_SHIELD}）。
 *
 * <p>所以「让某一次攻击无视举盾」<b>不存在运行时开关</b>，只能让那次攻击换一个
 * 挂在 {@code #minecraft:bypasses_shield} 里的伤害类型。原版 {@code thrown}
 * 与 {@code mob_attack} 都不在该标签里，因此必须自带两个类型：
 *
 * <ul>
 *   <li>{@link #HEAVY_DISC} —— <b>重盘</b>。同时挂进
 *       {@code #minecraft:is_projectile}，保留它原本 {@code thrown} 的弹射物身份
 *       （末影人仍然会传送躲开重盘、二阶段凋零仍然免疫），只额外获得无视举盾。</li>
 *   <li>{@link #ENDER_DISC} —— <b>末影飞盘</b>。<b>不</b>挂 {@code is_projectile}：
 *       玩家要求它能伤害末影人，而 {@code EnderMan#hurtServer} 见到弹射物只会传送、
 *       不掉血。这一点与它原来用 {@code mobAttack} 的意图完全一致。</li>
 * </ul>
 *
 * <p>两个类型的 {@code message_id} 都是 {@code full_funny.disc_bypass}，
 * 只为「没有凶手」的极端情况（发射器 / 指令召出的飞盘）兜一条死亡消息；
 * 有凶手时 {@link DiscDamageSource} 会改写成「被 xx 砸扁了」。
 *
 * <p>数据文件：
 * {@code data/full_funny/damage_type/{heavy_disc,ender_disc}.json}、
 * {@code data/minecraft/tags/damage_type/{bypasses_shield,is_projectile}.json}。
 */
public final class DiscDamageTypes {

	/** 重盘（锤盘）专用伤害类型：无视举盾，但仍是弹射物口径。 */
	public static final ResourceKey<DamageType> HEAVY_DISC = key("heavy_disc");

	/** 末影飞盘专用伤害类型：无视举盾，且<b>不是</b>弹射物（才打得到末影人）。 */
	public static final ResourceKey<DamageType> ENDER_DISC = key("ender_disc");

	private DiscDamageTypes() {
	}

	private static ResourceKey<DamageType> key(String name) {
		return ResourceKey.create(Registries.DAMAGE_TYPE,
				Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, name));
	}

	/**
	 * 这枚飞盘的攻击要不要<b>无视举盾</b>（玩家最新要求：<b>只有重盘</b>）。
	 *
	 * <p>★ 末影飞盘曾经也在这里绕过举盾，但玩家已改为「和其他飞盘一样会被盾挡，
	 *   挡下后在模拟轨迹位置掉落、主人失去物品」。因此这里与 {@link #holderFor} 都不再
	 *   放行末影盘 —— 它退回非弹射物的近战源（能打末影人，但会被盾挡）。
	 *
	 * <p>调用方除了换伤害类型，还必须<b>跳过自己那套手动盾面判定</b>
	 * （{@code ThrowingDiscEntity#blocksWithShield} /
	 * {@code OrbitingDiscEntity#isShieldBlocking}），否则飞盘会在打中之前就被判定成
	 * 「撞盾 ⇒ 掉在地上」，伤害类型再怎么配也没机会生效。
	 */
	public static boolean bypassesShield(ItemStack stack) {
		return HeavyDiscReference.isHeavyDisc(stack);
	}

	/**
	 * 按飞盘种类取对应的伤害类型 Holder。
	 *
	 * @return 普通飞盘 / 取不到注册表时返回 {@code null} —— 调用方退回原版伤害源
	 */
	public static @Nullable Holder<DamageType> holderFor(Level level, ItemStack stack) {
		if (level == null) {
			return null;
		}
		// ★ 玩家最新要求：末影飞盘不再绕过举盾 ⇒ 不再取挂 bypasses_shield 的 ENDER_DISC
		//   类型；调用方会退回非弹射物近战源（照常能伤末影人）。
		ResourceKey<DamageType> which;
		if (HeavyDiscReference.isHeavyDisc(stack)) {
			which = HEAVY_DISC;
		} else {
			return null;
		}
		return level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).get(which).orElse(null);
	}

	/**
	 * 造一个「无视举盾」的伤害源。
	 *
	 * @param direct 直接实体（飞盘自己）
	 * @param owner  凶手；可为 {@code null}（发射器 / 指令）
	 * @return 普通飞盘 / 注册表缺项时返回 {@code null}
	 */
	public static @Nullable DamageSource source(Level level, ItemStack stack,
			Entity direct, @Nullable Entity owner) {
		Holder<DamageType> holder = holderFor(level, stack);
		if (holder == null) {
			return null;
		}
		return new DamageSource(holder, direct, owner);
	}
}
