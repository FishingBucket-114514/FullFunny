/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredBlock;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.material.MapColor;

import full_funny.block.StrangeBlueIceBlock;
import full_funny.block.GalacticAnvilBlock;

import full_funny.FullFunnyMod;

/**
 * 方块注册（26.1.2）。
 *
 * <p>26.1.2 的 {@code BlockBehaviour} 构造期会取 {@code effectiveDescriptionId()}，也就是
 * {@code requireNonNull(this.id, "Block id not set")}：<b>方块 id 必须在 new 之前写进
 * Properties</b>。所以必须走 {@code DeferredRegister.Blocks#registerBlock(name, factory, props)}，
 * 由它把 {@code Properties#setId(ResourceKey<Block>)} 打好再交给构造函数——
 * 这和原版 {@code Blocks}、MCreator 26.1.2 生成物是同一个形状。
 *
 * <p>1.21.1 那种「构造函数里 {@code Properties.of()...} 一把梭 + {@code REGISTRY.register(name, X::new)}」
 * 在 26.1.2 会在注册时抛 “Block id not set” 崩服，所以这里把属性链搬到了注册参数里；
 * 每一条属性（mapColor / sound / strength / lightLevel / requiresCorrectToolForDrops /
 * noOcclusion / postProcess / emissiveRendering / isRedstoneConductor / speedFactor / instrument）
 * 都与 1.21.1 版逐项相同，顺序也相同。
 */
public class FullFunnyModBlocks {
	public static final DeferredRegister.Blocks REGISTRY = DeferredRegister.createBlocks(FullFunnyMod.MODID);
	public static final DeferredBlock<Block> GALACTIC_ANVIL;
	public static final DeferredBlock<Block> STRANGE_BLUE_ICE;
	static {
		GALACTIC_ANVIL = REGISTRY.registerBlock("galactic_anvil", GalacticAnvilBlock::new, properties -> properties.mapColor(MapColor.COLOR_MAGENTA).sound(SoundType.AMETHYST_CLUSTER).strength(5f, 1200f)
				.lightLevel(blockstate -> 13).requiresCorrectToolForDrops().noOcclusion()
				// 26.1.2：hasPostProcess(boolean) 变成了 postProcess(PostProcess)，
				// 语义从"这块有没有后处理"变成"要对哪个坐标做后处理"；
				// 返回自身坐标 = 1.21.1 的 hasPostProcess(...) -> true（原版 Blocks::postProcessSelf 就是这么写的）。
				.postProcess((bs, br, bp) -> bp)
				.emissiveRendering((bs, br, bp) -> true).isRedstoneConductor((bs, br, bp) -> false));
		STRANGE_BLUE_ICE = REGISTRY.registerBlock("strange_blue_ice", StrangeBlueIceBlock::new,
				properties -> properties.mapColor(MapColor.ICE).sound(SoundType.GLASS).strength(2.8f).requiresCorrectToolForDrops().speedFactor(0.989f).instrument(NoteBlockInstrument.CHIME));
	}
	// Start of user code block custom blocks
	// End of user code block custom blocks
}
