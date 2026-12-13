/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.Registries;

import full_funny.FullFunnyMod;

public class FullFunnyModTabs {
	public static final DeferredRegister<CreativeModeTab> REGISTRY = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, FullFunnyMod.MODID);
	public static final DeferredHolder<CreativeModeTab, CreativeModeTab> FULL_FUNNY = REGISTRY.register("full_funny",
			() -> CreativeModeTab.builder().title(Component.translatable("item_group.full_funny.full_funny")).icon(() -> new ItemStack(FullFunnyModItems.SUPERNOVA_WARHAMMER.get())).displayItems((parameters, tabData) -> {
				tabData.accept(FullFunnyModBlocks.GALACTIC_ANVIL.get().asItem());
				tabData.accept(FullFunnyModItems.SUPERNOVA_WARHAMMER.get());
				tabData.accept(FullFunnyModItems.INHIBITOR.get());
				tabData.accept(FullFunnyModBlocks.STRANGE_BLUE_ICE.get().asItem());
			tabData.accept(FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
			}).build());
}