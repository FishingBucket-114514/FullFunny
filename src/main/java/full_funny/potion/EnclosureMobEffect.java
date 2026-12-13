package full_funny.potion;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;

/**
 * <b>幽闭</b>（{@code saturation_blindness}）：幽匿飞盘专属的失明效果。
 *
 * <p>与原版 {@code BLINDNESS} 分开，这样普通失明药水完全不受本模组的
 * 黑白滤镜 / 1.25 格雾距影响，只有幽匿飞盘命中才会触发。
 */
public class EnclosureMobEffect extends MobEffect {

	public EnclosureMobEffect() {
		super(MobEffectCategory.HARMFUL, 0x31D1DD);
	}
}
