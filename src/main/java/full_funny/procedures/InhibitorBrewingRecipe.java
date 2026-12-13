package full_funny.procedures;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.brewing.BrewingRecipe;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.event.brewing.RegisterBrewingRecipesEvent;

import full_funny.init.FullFunnyModItems;

/** 无阻剂的酿造配方：粗制的药水 + 奇怪的蓝冰 → 无阻剂。 */
@EventBusSubscriber
public final class InhibitorBrewingRecipe {

	private InhibitorBrewingRecipe() {
	}

	@SubscribeEvent
	public static void register(RegisterBrewingRecipesEvent event) {
		Ingredient mundane = DataComponentIngredient.of(false,
				DataComponents.POTION_CONTENTS,
				new PotionContents(Potions.AWKWARD),
				Items.POTION);
		event.getBuilder().addRecipe(new BrewingRecipe(
				mundane,
				Ingredient.of(FullFunnyModItems.STRANGE_BLUE_ICE.get()),
				new ItemStack(FullFunnyModItems.INHIBITOR.get())));
	}
}
