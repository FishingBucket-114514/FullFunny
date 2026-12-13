package full_funny.item;

import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.api.distmarker.Dist;

import net.minecraft.world.level.Level;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionHand;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

import full_funny.procedures.InhibitorUseFinishProcedure;

public class InhibitorItem extends Item {
	/**
	 * 26.1.2：物品的 {@code Item.Properties} 由 {@code FullFunnyModItems} 传进来
	 * （新版的注册辅助 {@code DeferredRegister.Items#registerItem} 要往 Properties 里写物品 id，
	 * 否则 {@code Item} 构造函数里的 {@code itemIdOrThrow()} 会抛 “Item id not set”）。
	 * 「堆叠上限 16」这条数值保持原样。
	 */
	public InhibitorItem(Item.Properties properties) {
		super(properties.stacksTo(16));
	}

	@Override
	public ItemUseAnimation getUseAnimation(ItemStack itemstack) {
		// 26.1.2：UseAnim 改名为 ItemUseAnimation（枚举项名称不变）。
		return ItemUseAnimation.DRINK;
	}

	// PORT-TODO(26.1.2 删除了 Item#getDrinkingSound()：饮用音效改由 Consumable 组件提供。
	//   1.21.1 这里返回 SoundEvents.EMPTY = 「刻意不发声」；26.1.2 里没有 Consumable 组件的物品
	//   本来就不播饮用音效（LivingEntity#updateUsingItem 不再触发音效），行为等价。
	//   若以后要加回自定义音效，应改成给 Properties 加 Consumable 组件。)

	@Override
	public int getUseDuration(ItemStack itemstack, LivingEntity livingEntity) {
		return 25;
	}

	@Override
	@OnlyIn(Dist.CLIENT)
	public void appendHoverText(ItemStack itemstack, Item.TooltipContext context, TooltipDisplay display, Consumer<Component> list, TooltipFlag flag) {
		// 26.1.2：appendHoverText 多了 TooltipDisplay 参数，输出从 List<Component> 改成 Consumer<Component>。
		super.appendHoverText(itemstack, context, display, list, flag);
		list.accept(Component.translatable("item.full_funny.inhibitor.description_0"));
	}

	@Override
	public InteractionResult use(Level world, Player entity, InteractionHand hand) {
		// 26.1.2：InteractionResultHolder<ItemStack> 已删除，Item#use 直接返回 InteractionResult。
		InteractionResult ar = super.use(world, entity, hand);
		entity.startUsingItem(hand);
		return ar;
	}

	@Override
	public ItemStack finishUsingItem(ItemStack itemstack, Level world, LivingEntity entity) {
		ItemStack retval = super.finishUsingItem(itemstack, world, entity);
		double x = entity.getX();
		double y = entity.getY();
		double z = entity.getZ();
		InhibitorUseFinishProcedure.execute(entity, itemstack);
		return retval;
	}
}
