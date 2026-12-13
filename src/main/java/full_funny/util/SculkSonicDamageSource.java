package full_funny.util;

import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/**
 * <b>幽匿音波的伤害源</b>：与 {@link DiscDamageSource} 一样输出「xx被xx用xx砸扁了」，
 * 但额外携带<b>触发音波的那枚幽匿飞盘</b>，让 {@code SculkDiscEffects#onDeath} 认得出
 * 「这一下是音波打死的」，从而照常结算额外经验 / 幽匿蔓延 / 成就。
 *
 * <p>为什么需要单独一类：音波是「已满条的下一次攻击直接发出」，这一下<b>不生成飞盘实体</b>，
 * 死亡事件里 {@code getDirectEntity()} 是玩家而不是 {@code ThrowingDiscEntity}，
 * 旧的形态 / 经验结算逻辑就认不出来了。把载体栈直接挂在伤害源上是最轻的桥接。
 */
public final class SculkSonicDamageSource extends DiscDamageSource {

	/** 触发音波的幽匿飞盘（保留形态组件，供击杀结算读）。 */
	private final ItemStack carrier;

	public SculkSonicDamageSource(Holder<DamageType> type, Entity directEntity,
			Entity causingEntity, Component weaponName, ItemStack carrier) {
		super(type, directEntity, causingEntity, weaponName);
		this.carrier = carrier;
	}

	public ItemStack carrier() {
		return this.carrier;
	}

	/** 死亡消息仍走父类那句「被…用…砸扁了」——音波也是这枚飞盘打出来的。 */
	@Override
	public Component getLocalizedDeathMessage(LivingEntity victim) {
		return super.getLocalizedDeathMessage(victim);
	}
}
