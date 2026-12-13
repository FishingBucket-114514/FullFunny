/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.core.registries.Registries;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.particles.ParticleType;

import full_funny.FullFunnyMod;

public class FullFunnyModParticleTypes {
	public static final DeferredRegister<ParticleType<?>> REGISTRY = DeferredRegister.create(Registries.PARTICLE_TYPE, FullFunnyMod.MODID);
	public static final DeferredHolder<ParticleType<?>, SimpleParticleType> FREEZING = REGISTRY.register("freezing", () -> new SimpleParticleType(false));
	public static final DeferredHolder<ParticleType<?>, SimpleParticleType> SUPERNOVA_KILL = REGISTRY.register("supernova_kill", () -> new SimpleParticleType(false));
	public static final DeferredHolder<ParticleType<?>, SimpleParticleType> SUPERNOVA_RING = REGISTRY.register("supernova_ring", () -> new SimpleParticleType(false));
}
