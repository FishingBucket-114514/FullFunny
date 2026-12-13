/*
*    MCreator note: This file will be REGENERATED on each build.
*/
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.transfer.item.WorldlyContainerWrapper;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;

import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.core.registries.BuiltInRegistries;

import full_funny.block.entity.GalacticAnvilBlockEntity;

import full_funny.FullFunnyMod;

@EventBusSubscriber
public class FullFunnyModBlockEntities {
	public static final DeferredRegister<BlockEntityType<?>> REGISTRY = DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, FullFunnyMod.MODID);
	public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<GalacticAnvilBlockEntity>> GALACTIC_ANVIL = register("galactic_anvil", FullFunnyModBlocks.GALACTIC_ANVIL, GalacticAnvilBlockEntity::new);

	// Start of user code block custom block entities
	/**
	* 方块「旋风发射器」的方块实体类型<b>已删除</b>（连同
	* {@code full_funny.block.entity.WhirlwindLauncherBlockEntity} 与
	* {@code full_funny.client.wind.WhirlwindRenderer}）。
	*
	* <p>玩家要求「把方块彻底删掉，只保留实体」，所以这里不再注册
	* {@code full_funny:whirlwind_launcher} 这个 block entity type ——
	* 留着它就必须留着一个方块来 {@code BlockEntityType.Builder.of(...)}，
	* 而那个方块已经不存在了（{@code FullFunnyModBlocks.WHIRLWIND_LAUNCHER} 也已移除）。
	*
	* <p>实体版本（{@code full_funny.entity.WhirlwindLauncherEntity}）与方块实体无关，
	* 它的渲染注册在 {@code full_funny.client.WhirlwindLauncherRenderer} 里。
	*/
	// End of user code block custom block entities
	private static <T extends BlockEntity> DeferredHolder<BlockEntityType<?>, BlockEntityType<T>> register(String registryname, DeferredHolder<Block, Block> block, BlockEntityType.BlockEntitySupplier<T> supplier) {
		// 26.1.2：BlockEntityType.Builder 已删除，改为直接 new BlockEntityType(supplier, blocks...)
		// （第二个参数原来是 build(null) 里的「数据修正」参数，现在由注册表负责）。
		return REGISTRY.register(registryname, () -> new BlockEntityType<>(supplier, block.get()));
	}

	@SubscribeEvent
	public static void registerCapabilities(RegisterCapabilitiesEvent event) {
		// 26.1.2：Capabilities.ItemHandler.BLOCK → Capabilities.Item.BLOCK，
		// 值类型从 IItemHandler 换成 ResourceHandler<ItemResource>；
		// SidedInvWrapper（按面过滤的 IItemHandler）由 WorldlyContainerWrapper 顶替。
		event.registerBlockEntity(Capabilities.Item.BLOCK, GALACTIC_ANVIL.get(),
				(blockEntity, side) -> new WorldlyContainerWrapper(blockEntity, side));
	}
}