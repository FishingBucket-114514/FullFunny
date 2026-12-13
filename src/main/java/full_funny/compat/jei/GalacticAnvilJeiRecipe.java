package full_funny.compat.jei;

import java.util.List;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** 银河砧在 JEI 里展示的一条配方/用途。 */
public record GalacticAnvilJeiRecipe(List<ItemStack> inputs, ItemStack output, Component description) {
}
