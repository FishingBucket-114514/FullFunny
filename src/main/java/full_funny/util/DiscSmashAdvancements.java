package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * <b>重盘的重击 → 原版挑战进度「天赐良机」</b>
 * （{@code minecraft:adventure/overoverkill}）。
 *
 * <h2>为什么不能靠原版触发器自然触发</h2>
 * 原版那条进度的条件是
 * {@code player_hurt_entity} + {@code damage.dealt.min = 100} +
 * 伤害源 {@code direct_entity} 是<b>玩家且主手为 {@code minecraft:mace}</b> +
 * 伤害类型带 {@code minecraft:mace_smash} 标签。
 *
 * <p>重盘刻意<b>没有</b>继承 {@link net.minecraft.world.item.MaceItem}（见
 * {@code MaceThrowingDiscItem} 的注释：一枚投掷物套原版重锤的攻击逻辑没有意义），
 * 所以「主手是 mace」「伤害类型是 mace_smash」这两条永远不成立 ——
 * 无论伤害多高，原版触发器都不会认。
 *
 * <p>因此这里直接记原版 holder 的 criterion，和 {@code SculkDiscEffects#awardSpread}
 * 「幽匿蔓延记『它蔓延了』」是同一个思路：<b>复用原版进度，不新增模组进度</b>。
 * 判定口径保留原版进度里真正体现强度的部分：<b>一次重击造成 ≥100 点伤害</b>，
 * 低于它不发放（否则就成了一条随便跳劈就送的普通进度）。
 *
 * <h2>三处调用点</h2>
 * 三种形态共用同一份重击公式（{@link HeavyDiscOrbitEffects#smashDamageBonus}），
 * 所以三处都要记，玩家拿哪一枚重盘、以哪种方式砸出 100 点都算：
 * <ul>
 *   <li>扔出去的飞盘：{@code ThrowingDiscEntity#applyHit}；</li>
 *   <li>环绕中自己砸：{@code OrbitingDiscEntity#attack}；</li>
 *   <li>玩家近战借重锤：{@code HeavyDiscOrbitEffects#onPlayerMelee}。</li>
 * </ul>
 */
public final class DiscSmashAdvancements {

	/** 原版「天赐良机」的进度 id。 */
	private static final Identifier OVEROVERKILL =
			Identifier.withDefaultNamespace("adventure/overoverkill");

	/** 原版「天赐良机」的 criterion 名（与进度 JSON 里 {@code criteria.overoverkill} 对应）。 */
	private static final String OVEROVERKILL_CRITERION = "overoverkill";

	/**
	 * 原版进度 JSON 里的伤害门槛（{@code damage.dealt.min}）。
	 *
	 * <p>26.1.2 的 {@code overoverkill} 要求 <b>100 点</b>（不是早期版本的 50）——
	 * 改门槛时请先看 jar 里的 {@code data/minecraft/advancement/adventure/overoverkill.json}。
	 */
	public static final float OVEROVERKILL_MIN_DAMAGE = 100.0F;

	private DiscSmashAdvancements() {
	}

	/**
	 * 重击命中成功后判一次「天赐良机」。
	 *
	 * @param level       发生命中的服务端世界
	 * @param attacker    这一下重击的归属者（只有玩家才会拿进度；怪物 / 发射器静默跳过）
	 * @param dealtDamage 这一下重击<b>造成前</b>的原始伤害（护甲减伤前，与原版
	 *                    {@code player_hurt_entity} 的 {@code damage.dealt} 同口径）
	 */
	public static void tryAwardOverOverkill(ServerLevel level, @Nullable Entity attacker, float dealtDamage) {
		if (!(attacker instanceof ServerPlayer player)) {
			return;
		}
		if (dealtDamage < OVEROVERKILL_MIN_DAMAGE) {
			return;
		}
		// 进度数据没加载（比如服务端刚起、玩家还没同步）时静默跳过，不抛异常打断伤害结算。
		AdvancementHolder holder = level.getServer().getAdvancements().get(OVEROVERKILL);
		if (holder == null) {
			return;
		}
		player.getAdvancements().award(holder, OVEROVERKILL_CRITERION);
	}
}
