/*
 *	MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.core.registries.Registries;

import full_funny.potion.EnclosureMobEffect;
import full_funny.potion.ThroughShootingMobEffect;

import full_funny.FullFunnyMod;

public class FullFunnyModMobEffects {
	public static final DeferredRegister<MobEffect> REGISTRY = DeferredRegister.create(Registries.MOB_EFFECT, FullFunnyMod.MODID);
	public static final DeferredHolder<MobEffect, MobEffect> THROUGH_SHOOTING = REGISTRY.register("through_shooting", ThroughShootingMobEffect::new);
	/** 幽闭（幽匿飞盘专属失明）：图标 textures/mob_effect/saturation_blindness.png。 */
	public static final DeferredHolder<MobEffect, MobEffect> ENCLOSURE = REGISTRY.register("saturation_blindness", EnclosureMobEffect::new);
}