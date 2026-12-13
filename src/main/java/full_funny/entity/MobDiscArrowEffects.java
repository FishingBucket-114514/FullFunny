package full_funny.entity;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.potion.PotionDiscData;

/**
 * <b>射手怪原版「箭矢药水效果」在飞盘上的复刻</b>（玩家要求）。
 *
 * <p>这些效果来自原版骷髅变种射出的药箭，和飞盘自带的
 * {@code POTION_DISC} 药水条目是<b>两套独立来源</b>：
 * <ul>
 *   <li><b>流浪者</b> → 缓慢 600 刻（原版 {@code Stray#getArrow}）；</li>
 *   <li><b>沼骸</b> → 中毒 100 刻（原版 {@code Bogged#getArrow}）；</li>
 *   <li><b>焦骸</b> → 虚弱 600 刻（原版 {@code Parched#getArrow}）。</li>
 * </ul>
 *
 * <p>★ 焦骸的追加规则：若这枚飞盘<b>还带有「虚弱 I」药水残留项</b>，
 * 那么命中时给的虚弱升为<b>虚弱 II</b>（时长仍是原版箭矢的 600 刻）。
 * 药水条目本身仍由 {@code PotionDiscEffects} 正常结算并扣残留量。
 *
 * <p>只认<b>主人本人</b>是这些变种；玩家扔的、狼叼的飞盘不受影响。
 *
 * <p>★ 玩家追加要求：这些变种生物<b>近战攻击</b>也带相应的药水效果
 * （见 {@link #onVariantMelee}）。用 {@link MobDiscEquipment#isVariant} 的永久身份标记
 * 识别 —— 就算被缴械退役成近战，效果依然跟着它。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class MobDiscArrowEffects {

	private MobDiscArrowEffects() {
	}

	/**
	 * ★ 飞盘变种生物的近战攻击带「相应的药水效果」（流浪者缓慢 / 沼骸中毒 / 焦骸虚弱）。
	 *
	 * <p>严判近战直击：伤害源实体是这只生物本人、且直接伤害实体也是它（不是飞盘 / 箭 /
	 * 环绕体），避免一次攻击被算成两次；再要求它有飞盘变种的永久身份标记。
	 * 效果口径与飞盘命中完全一致（同一套时长 / 等级），只是近战没有盘可读残留，
	 * 焦骸这里按无「虚弱 I」残留处理 ⇒ 给虚弱 I。
	 */
	@SubscribeEvent
	public static void onVariantMelee(LivingDamageEvent.Post event) {
		if (event.getInflictedDamage() <= 0.0F || !(event.getEntity().level() instanceof ServerLevel level)) {
			return;
		}
		if (!(event.getSource().getEntity() instanceof Mob attacker) || attacker == event.getEntity()) {
			return;
		}
		// 近战直击：直接造成伤害的必须是攻击者本人（飞盘 / 箭 / 环绕体的 directEntity 不同）。
		if (event.getSource().getDirectEntity() != attacker) {
			return;
		}
		if (!MobDiscEquipment.isVariant(attacker)) {
			return;
		}
		apply(level, attacker, ItemStack.EMPTY, event.getEntity(), false);
	}

	/**
	 * 命中成功后，按主人是哪种骷髅变种挂上对应的原版箭矢效果。
	 *
	 * @param owner  飞盘 / 环绕体的主人（{@code null} 时直接跳过）
	 * @param disc   这一枚飞盘（用来检查药水残留项）
	 * @param target 被打中的生物
	 */
	public static void apply(ServerLevel level, @Nullable Entity owner, ItemStack disc, LivingEntity target) {
		apply(level, owner, disc, target, hasWeaknessResidue(disc));
	}

	/**
	 * 带「命中前快照」的版本。
	 *
	 * <p>药水飞盘的结算会先把这一下消耗的残留量扣掉（甚至把最后 1 点耗尽后删掉整个条目），
	 * 如果等扣完再读 {@link #hasWeaknessResidue}，最后一点「虚弱 I」就会读不到，
	 * 这一下反而只给虚弱 I。调用方必须在 {@code PotionDiscEffects} 之前先取快照。
	 */
	public static void apply(ServerLevel level, @Nullable Entity owner, ItemStack disc, LivingEntity target,
			boolean weaknessResidue) {
		if (owner == null || owner == target) {
			return;
		}
		if (owner instanceof net.minecraft.world.entity.monster.skeleton.Stray) {
			target.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 600), owner);
			return;
		}
		if (owner instanceof net.minecraft.world.entity.monster.skeleton.Bogged) {
			target.addEffect(new MobEffectInstance(MobEffects.POISON, 100), owner);
			return;
		}
		if (owner instanceof net.minecraft.world.entity.monster.skeleton.Parched) {
			// 原版焦骸药箭：虚弱 I 600 刻；若飞盘自带「虚弱 I」残留项则升为 II。
			int amplifier = weaknessResidue ? 1 : 0;
			target.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 600, amplifier), owner);
		}
	}

	/**
	 * 这枚飞盘是否还有「虚弱」药水残留项（残余量 &gt; 0 才算）。
	 *
	 * <p>必须在药水结算<b>之前</b>调用（见上面的快照说明）。
	 */
	public static boolean hasWeaknessResidue(ItemStack disc) {
		if (disc == null || disc.isEmpty()) {
			return false;
		}
		PotionDiscData data = disc.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null) {
			return false;
		}
		for (PotionDiscData.Entry entry : data.entries()) {
			if (entry.charges() <= 0 || entry.pending()) {
				continue;
			}
			for (MobEffectInstance effect : entry.potion().getAllEffects()) {
				if (effect.getEffect().value() == MobEffects.WEAKNESS.value()) {
					return true;
				}
			}
		}
		return false;
	}
}
