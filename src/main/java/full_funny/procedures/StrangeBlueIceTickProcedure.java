package full_funny.procedures;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.Level;
import net.minecraft.sounds.SoundSource;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.BlockPos;

public class StrangeBlueIceTickProcedure {
	public static void execute(LevelAccessor world, double x, double y, double z) {
		if ((world.getFluidState(BlockPos.containing(x, y - 1, z)).createLegacyBlock()).getBlock() == Blocks.LAVA && (world.getBlockState(BlockPos.containing(x, y - 2, z))).getBlock() == Blocks.SOUL_SOIL) {
			world.setBlock(BlockPos.containing(x, y - 1, z), Blocks.BASALT.defaultBlockState(), 3);
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.SMOKE, (x + 0.5), y, (z + 0.5), 5, 0.5, 0, 0.5, 0.15);
			if (world instanceof Level _level) {
				if (!_level.isClientSide()) {
					_level.playSound(null, BlockPos.containing(x + 0.5, y - 1, z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1);
				} else {
					_level.playLocalSound((x + 0.5), (y - 1), (z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1, false);
				}
			}
		}
		if ((world.getFluidState(BlockPos.containing(x - 1, y, z)).createLegacyBlock()).getBlock() == Blocks.LAVA && (world.getBlockState(BlockPos.containing(x - 1, y - 1, z))).getBlock() == Blocks.SOUL_SOIL) {
			world.setBlock(BlockPos.containing(x - 1, y, z), Blocks.BASALT.defaultBlockState(), 3);
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.SMOKE, (x - 1 + 0.5), (y + 1), (z + 0.5), 5, 0.5, 0, 0.5, 0.15);
			if (world instanceof Level _level) {
				if (!_level.isClientSide()) {
					_level.playSound(null, BlockPos.containing(x - 0.5, y, z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1);
				} else {
					_level.playLocalSound((x - 0.5), y, (z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1, false);
				}
			}
		}
		if ((world.getFluidState(BlockPos.containing(x + 1, y, z)).createLegacyBlock()).getBlock() == Blocks.LAVA && (world.getBlockState(BlockPos.containing(x + 1, y - 1, z))).getBlock() == Blocks.SOUL_SOIL) {
			world.setBlock(BlockPos.containing(x + 1, y, z), Blocks.BASALT.defaultBlockState(), 3);
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.SMOKE, (x + 1 + 0.5), (y + 1), (z + 0.5), 5, 0.5, 0, 0.5, 0);
			if (world instanceof Level _level) {
				if (!_level.isClientSide()) {
					_level.playSound(null, BlockPos.containing(x + 1 + 0.5, y, z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1);
				} else {
					_level.playLocalSound((x + 1 + 0.5), y, (z + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1, false);
				}
			}
		}
		if ((world.getFluidState(BlockPos.containing(x, y, z + 1)).createLegacyBlock()).getBlock() == Blocks.LAVA && (world.getBlockState(BlockPos.containing(x, y - 1, z + 1))).getBlock() == Blocks.SOUL_SOIL) {
			world.setBlock(BlockPos.containing(x, y, z + 1), Blocks.BASALT.defaultBlockState(), 3);
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.SMOKE, (x + 0.5), (y + 1), (z + 1 + 0.5), 5, 0.5, 0, 0.5, 0);
			if (world instanceof Level _level) {
				if (!_level.isClientSide()) {
					_level.playSound(null, BlockPos.containing(x + 0.5, y, z + 1 + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1);
				} else {
					_level.playLocalSound((x + 0.5), y, (z + 1 + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1, false);
				}
			}
		}
		if ((world.getFluidState(BlockPos.containing(x, y, z - 1)).createLegacyBlock()).getBlock() == Blocks.LAVA && (world.getBlockState(BlockPos.containing(x, y - 1, z - 1))).getBlock() == Blocks.SOUL_SOIL) {
			world.setBlock(BlockPos.containing(x, y, z - 1), Blocks.BASALT.defaultBlockState(), 3);
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.SMOKE, (x + 0.5), (y + 1), (z - 1 + 0.5), 5, 0.5, 0, 0.5, 0);
			if (world instanceof Level _level) {
				if (!_level.isClientSide()) {
					_level.playSound(null, BlockPos.containing(x + 0.5, y, z - 1 + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1);
				} else {
					_level.playLocalSound((x + 0.5), y, (z - 1 + 0.5), BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.lava.extinguish")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.NEUTRAL, 3, 1, false);
				}
			}
		}
	}
}