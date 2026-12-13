package full_funny.item;

import net.minecraft.world.item.Item;

/**
 * <b>「重盘」—— 同时是飞盘，也是重锤。</b>
 *
 * <p>物品层面它仍然是一枚飞盘（{@link ThrowingDiscItem}），所以：
 * <ul>
 *   <li>右击掷出、无重力穿透飞行、撞墙反弹、回旋归位、耐久磨损……全部照旧；</li>
 *   <li>{@code ThrowingDiscEntity#getDamage()} 里 {@code instanceof ThrowingDiscItem}
 *       依然成立，碰撞伤害由构造参数给出。</li>
 * </ul>
 *
 * <p>「重锤」那一半不靠继承 {@code MaceItem}（Java 单继承，而且原版重锤的整套攻击逻辑
 * 对一枚扔出去的投掷物毫无意义），而是：
 * <ul>
 *   <li>进物品标签 {@code full_funny:heavy_maces}（重锤标签）与
 *       {@code full_funny:throwing_discs}（飞盘标签）；</li>
 *   <li>进 {@code minecraft:enchantable/mace}，能吃重锤系附魔（密度 / 破甲 / 风爆）；</li>
 *   <li>飞行时由 {@link full_funny.entity.ThrowingDiscEntity} 主动「贴近目标 → 升到它头顶 →
 *       垂直俯冲砸下」，用<b>飞盘自己的摔落距离</b>（不是玩家 {@code fallDistance}）触发重击增伤。</li>
 * </ul>
 *
 * <p>来源：<b>工作台无序转化</b> —— 沉重核心 + 下界合金飞盘
 * （{@code minecraft:crafting_transmute}，继承输入的全部组件，附魔不会丢）；
 * 物品 id 与贴图同名，都是 {@code mace_throwing_disc}，耐久 2031、耐火。
 */
public class MaceThrowingDiscItem extends ThrowingDiscItem {

	public MaceThrowingDiscItem(Item.Properties properties, float attackDamage) {
		super(properties, attackDamage);
	}
}
