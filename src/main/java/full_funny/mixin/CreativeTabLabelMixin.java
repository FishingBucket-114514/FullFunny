package full_funny.mixin;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * <b>修复：带药水 / 附魔 / 耐久等组件的模组物品丢失创造模式物品栏标签</b>。
 *
 * <h2>根因</h2>
 * 创造栏屏幕的 {@code getTooltipFromContainerItem} 会遍历所有没有搜索栏的标签页，
 * 对每个调 {@link CreativeModeTab#contains(ItemStack)}，命中就把标签页标题（蓝色）插进 tooltip。
 * 而原版 {@code contains} 是 {@code displayItemsSearchTab.contains(stack)} ——
 * <b>ItemStack 全组件精确相等</b>。创造栏里登记的是干净的 {@code new ItemStack(item)}，
 * 一旦物品被合成成「药水飞盘」（多了 {@code POTION_DISC} 组件）、被磨损（多了 DAMAGE）、
 * 或带附魔 / 改名，就不再精确相等 ⇒ 遍历不到任何标签页 ⇒ 蓝色「妙趣横生」消失。
 *
 * <h2>修复</h2>
 * 只对<b>本模组命名空间（{@code full_funny}）的物品</b>放宽判定：标签页的条目集合里
 * 只要有<b>同一个物品</b>（忽略组件差异），就算命中，返回 {@code true}。
 * 其它模组 / 原版物品完全走原版逻辑，不受影响。
 */
@OnlyIn(Dist.CLIENT)
@Mixin(CreativeModeTab.class)
public abstract class CreativeTabLabelMixin {

	@Inject(method = "contains", at = @At("HEAD"), cancellable = true)
	private void fullFunny$labelForComponentItems(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
		if (stack.isEmpty()) {
			return;
		}
		var key = BuiltInRegistries.ITEM.getKey(stack.getItem());
		if (key == null || !"full_funny".equals(key.getNamespace())) {
			return; // 非本模组物品：原版精确匹配
		}

		java.util.Set<ItemStack> entries = this.displayItemsSearchTab();
		if (entries == null) {
			return;
		}
		for (ItemStack entry : entries) {
			if (!entry.isEmpty() && entry.getItem() == stack.getItem()) {
				cir.setReturnValue(true);
				return;
			}
		}
		// 本模组物品但标签页里根本没有这个物品 ⇒ 交给原版（返回 false）
	}

	/** 暴露私有的 displayItemsSearchTab 字段。 */
	@Accessor("displayItemsSearchTab")
	abstract java.util.Set<ItemStack> displayItemsSearchTab();
}
