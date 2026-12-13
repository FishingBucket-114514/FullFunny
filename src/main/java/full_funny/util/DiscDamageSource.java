package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * <b>飞盘的伤害源</b>：行为与 {@code damageSources().thrown(飞盘, 投掷者)} 完全一致，
 * 只把死亡消息换成玩家要的那一句 ——「<b>xx被xx用xx砸扁了</b>」。
 *
 * <h2>为什么要继承 DamageSource</h2>
 * 原版 {@link DamageSource#getLocalizedDeathMessage} 只有在「凶手的<b>主手</b>物品有自定义名称」时
 * 才会用 {@code death.attack.*.item}（三个参数）；飞盘是投掷物，投掷者主手拿着的往往就是另一枚飞盘，
 * 拿不到「打中你的那枚飞盘叫什么」。所以这里直接覆写这个方法，把<b>飞盘自己的名字</b>作为第三个参数。
 *
 * <p>伤害类型仍然复用 {@code THROWN} 的 {@link Holder}（由调用方传入），所以
 * 「是投掷伤害」「吃弹射物相关判定」「护甲 / 附魔照常结算」这些行为一个字都没变，
 * 变的只有聊天栏里那一行字。
 *
 * <p>死亡消息由<b>服务端</b>组装成 {@code Component} 再广播，所以这个子类只存在于服务端，
 * 客户端不需要认识它。
 */
public class DiscDamageSource extends DamageSource {

	/** 玩家指定的死亡消息键，见 {@code lang} 里的 {@code death.attack.full_funny.disc_flatten}。 */
	public static final String MESSAGE_KEY = "death.attack.full_funny.disc_flatten";

	/** 打中人的那枚飞盘叫什么（附魔名 / 铁砧改名都会体现出来）。 */
	private final Component weaponName;

	public DiscDamageSource(Holder<DamageType> type, Entity directEntity,
			@Nullable Entity causingEntity, Component weaponName) {
		super(type, directEntity, causingEntity);
		this.weaponName = weaponName;
	}

	/**
	 * 「受害者被凶手用某枚飞盘砸扁了」。
	 *
	 * <p>凶手不存在（发射器 / 命令召出的飞盘）时退回原版文案，不会出现「被 用 砸扁了」这种空档。
	 */
	@Override
	public Component getLocalizedDeathMessage(LivingEntity victim) {
		Entity killer = this.getEntity();
		if (killer == null) {
			return super.getLocalizedDeathMessage(victim);
		}
		return Component.translatable(MESSAGE_KEY,
				victim.getDisplayName(), killer.getDisplayName(), this.weaponName);
	}
}
