package full_funny.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;

/**
 * <b>飞盘的「弹射物口径」统一规则。</b>
 *
 * <p>玩家要求：飞盘和箭矢一样属于弹射物，所以<b>碰到不吃弹射物的目标时，要按原版来处理</b>，
 * 而不是继续走我们自己的伤害管线：
 *
 * <ol>
 *   <li><b>末影人</b>：原版 {@code EnderMan#hurtServer} 只要伤害源带
 *       {@link DamageTypeTags#IS_PROJECTILE}（飞盘的 {@code minecraft:thrown} 就在这个 tag 里），
 *       就<b>不做伤害结算</b>，而是随机传送 64 次（成功一次即返回）；同样地，
 *       原版里「近战 / 玩家攻击」这种非弹射物伤害照常能伤它 —— 那是玩家自己的攻击，
 *       不经过飞盘这条链，因此不受这里影响。</li>
 *   <li><b>对弹射物免疫的生物</b>（典型：二阶段凋零）：完全无视，连事件都不该触发。</li>
 * </ol>
 *
 * <h2>为什么光靠「伤害源是 thrown」不够</h2>
 * 末影人那条分支让 {@code hurtServer} 返回 {@code true}（它确实「传送成功」了），
 * 于是调用方会误以为「这一下打实了」，接着去结算<b>药水残留 / 幽匿音波 / 仇恨 / 重击反馈</b>
 * —— 瞬伤药水、音波这些照样能把末影人打死。所以这里对末影人一律返回
 * <b>「没造成伤害」</b>：调用方据此跳过后面整套命中反馈。
 *
 * <p>本类只做「能不能伤 / 怎么伤」这一层判断，不扣耐久、不播反馈，那些仍由各调用方决定。
 */
public final class DiscProjectileRules {

	private DiscProjectileRules() {
	}

	/**
	 * 这类目标是不是「飞盘打上去也不会掉血」。
	 *
	 * <p>用于在伤害结算<b>之前</b>就分流：末影人（会传送走）与弹射物免疫生物（完全无视）。
	 */
	public static boolean blocksDiscDamage(ServerLevel level, LivingEntity target) {
		return target instanceof EnderMan || ProjectileImmunity.isImmune(level, target);
	}

	/**
	 * 按原版弹射物的方式对目标结算一次「命中」。
	 *
	 * @return {@code true} = 真的造成了伤害；{@code false} = 被原版弹射物规则挡下
	 *         （末影人已经传送走 / 目标对弹射物免疫），调用方应据此跳过药水、仇恨、
	 *         重击反馈等后续结算
	 */
	public static boolean hurtAsProjectile(ServerLevel level, DamageSource source,
			LivingEntity target, float damage) {
		// ① 弹射物免疫：连 hurtServer 都不调，避免触发事件 / 无敌帧 / 击退之类的副作用。
		if (ProjectileImmunity.isImmune(level, target)) {
			return false;
		}
		// ② 末影人：照原版 EnderMan#hurtServer 的「弹射物分支」走一遍 —— 传送，不掉血。
		if (target instanceof EnderMan enderman) {
			// 保险：万一调用方给的不是弹射物伤害源（例如音波），原版会走进「普通伤害」分支，
			// 末影人就会真的掉血。这里换成原版箭矢同款的 thrown 源，确保永远是传送分支。
			DamageSource projectile = source.is(DamageTypeTags.IS_PROJECTILE)
					? source
					: level.damageSources().thrown(source.getDirectEntity(), source.getEntity());
			enderman.hurtServer(level, projectile, damage);
			return false;
		}
		// ③ 普通目标：照旧。
		return target.hurtServer(level, source, damage);
	}
}
