package full_funny.entity;

import java.lang.reflect.Field;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;

import full_funny.FullFunnyMod;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscOrbit;

/**
 * <b>阻止生物投掷「忠诚三叉戟 / 忠诚飞盘」</b>（玩家反馈：溺尸会举手、甚至会真的扔出去）。
 *
 * <h2>为什么之前只挡举手不够</h2>
 * <p>原版 {@code Drowned#performRangedAttack} <b>直接</b>
 * {@code new ThrownTrident(...)} 后 {@code Projectile.spawnProjectileUsingShoot}，
 * <b>完全不经过</b> {@code startUsingItem} / {@code isUsingItem}。
 * 所以只取消 {@link LivingEntityUseItemEvent.Start} 只能让「举手动画」消失，
 * 投掷本体仍会照常生成 —— 玩家现在看到的「扔出去」就是这个路径。
 *
 * <h2>两道拦截</h2>
 * <ol>
 *   <li>{@link LivingEntityUseItemEvent.Start}：挡住举起动作（视觉层面，不举手）；</li>
 *   <li>{@link EntityJoinLevelEvent}：三叉戟实体真正加入世界前<b>直接取消</b>，
 *       从根源上不让它飞出去。这是投掷路径的兜底，与 AI 是否被移除无关。</li>
 * </ol>
 *
 * <p>两道都只针对<b>非玩家生物</b> + <b>带忠诚附魔 / 已部署跟随</b>的物品；
 * 玩家的激流 / 投掷、生物的普通三叉戟与普通飞盘都不受影响。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class LoyaltyUseGuard {

	/**
	 * 原版 {@code AbstractArrow.baseDamage} 是私有字段，没有 getter；
	 * 动量增加要在弹射物生成时「在原有伤害上再加」，所以这里反射读一次。
	 * 反射失败时退回玩家三叉戟的原版基础伤害 8 点。
	 */
	private static final Field BASE_DAMAGE_FIELD = findBaseDamageField();

	private LoyaltyUseGuard() {
	}

	private static Field findBaseDamageField() {
		try {
			Field field = AbstractArrow.class.getDeclaredField("baseDamage");
			field.setAccessible(true);
			return field;
		} catch (ReflectiveOperationException | SecurityException ignored) {
			return null;
		}
	}

	/**
	 * <b>动量增加 · 三叉戟弹射物</b>：玩家 / 生物投出的每一枚 {@link ThrownTrident}
	 * 在加入世界时读一次武器附魔，加成与飞盘完全一致：
	 * <ul>
	 *   <li>速度：{@code V0 = (1 + 0.2n) V}；</li>
	 *   <li>伤害：按动量比缩放 {@code D = D0 × (1 + 0.2n)}。</li>
	 * </ul>
	 */
	private static void applyKineticToTrident(ThrownTrident trident, ItemStack weapon) {
		int level = DiscEnchantments.momentumLevel(trident.level().registryAccess(), weapon);
		if (level <= 0) {
			return;
		}
		double factor = DiscEnchantments.speedMultiplier(level);
		Vec3 motion = trident.getDeltaMovement();
		double length = motion.length();
		if (length > 1.0E-6D) {
			trident.setDeltaMovement(motion.scale(factor));
			trident.needsSync = true;
		}

		double base = 8.0D;
		if (BASE_DAMAGE_FIELD != null) {
			try {
				base = BASE_DAMAGE_FIELD.getDouble(trident);
			} catch (IllegalAccessException ignored) {
				// 反射不可用时按玩家三叉戟的基础伤害兜底。
			}
		}
		trident.setBaseDamage(base * DiscEnchantments.momentumDamageMultiplier(level));
	}

	/** 第一道：不让生物把忠诚武器「举起来」（蓄力动画）。 */
	@SubscribeEvent
	public static void onUseItemStart(LivingEntityUseItemEvent.Start event) {
		LivingEntity user = event.getEntity();
		if (user instanceof Player || !(user instanceof Mob)) {
			return;
		}
		ItemStack stack = event.getItem();
		if (stack.isEmpty() || !isLoyaltyWeapon(stack, user)) {
			return;
		}
		event.setCanceled(true);
		if (user.isUsingItem()) {
			user.stopUsingItem();
		}
	}

	/**
	 * 第二道：拦截「飞出去的三叉戟实体」。
	 *
	 * <p>取消加入世界 ⇒ 实体不会生成，连飞行 / 命中都不会发生。
	 * 只认主人是<b>生物</b>（不是玩家）且投出的那枚三叉戟是忠诚 / 跟随状态的。
	 */
	@SubscribeEvent
	public static void onProjectileJoin(EntityJoinLevelEvent event) {
		if (!(event.getEntity() instanceof ThrownTrident trident)) {
			return;
		}
		if (event.getLevel().isClientSide()) {
			return;
		}
		// ★ 动量增加：玩家与生物投出的三叉戟都吃这份速度 / 伤害加成。
		//   取投掷时携带的那枚三叉戟（不是主人主手，避免主人已经换了武器）。
		ItemStack weapon = trident.getWeaponItem();
		if (!weapon.isEmpty() && weapon.getItem() == Items.TRIDENT) {
			applyKineticToTrident(trident, weapon);
		}
		Entity owner = trident.getOwner();
		// 玩家扔的忠诚三叉戟（含激流）完全放行。
		if (!(owner instanceof Mob)) {
			return;
		}
		if (weapon.isEmpty()) {
			return;
		}
		if (!isLoyaltyWeapon(weapon, (LivingEntity) owner)) {
			return;
		}
		// 取消 ⇒ 这枚三叉戟不会进入世界，不会飞出去。
		event.setCanceled(true);
	}

	/**
	 * 这件物品是不是「需要阻止生物投掷的忠诚武器」：
	 * 带忠诚附魔，或已经处于跟随（{@code orbit_deployed}）状态。
	 */
	private static boolean isLoyaltyWeapon(ItemStack stack, LivingEntity user) {
		if (user.level().isClientSide()) {
			return false;
		}
		boolean isTrident = stack.getItem() == Items.TRIDENT;
		boolean isDisc = stack.getItem() instanceof full_funny.item.ThrowingDiscItem;
		if (!isTrident && !isDisc) {
			return false;
		}
		// 跟随状态（已部署）也算 —— 玩家反馈「忠诚且跟随状态的三叉戟」也要拦。
		if (DiscOrbit.isDeployed(stack)) {
			return true;
		}
		return DiscOrbit.loyalty(stack, user.level().registryAccess()) > 0;
	}
}
