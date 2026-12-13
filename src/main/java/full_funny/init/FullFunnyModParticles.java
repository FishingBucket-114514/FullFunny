/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.api.distmarker.Dist;

import full_funny.client.particle.FreezingParticle;
import full_funny.client.particle.SupernovaKillParticle;
import full_funny.client.particle.SupernovaRingParticle;

@EventBusSubscriber(Dist.CLIENT)
public class FullFunnyModParticles {
	@SubscribeEvent
	public static void registerParticles(RegisterParticleProvidersEvent event) {
		event.registerSpriteSet(FullFunnyModParticleTypes.FREEZING.get(), FreezingParticle::provider);
		event.registerSpriteSet(FullFunnyModParticleTypes.SUPERNOVA_KILL.get(), SupernovaKillParticle::provider);
		event.registerSpriteSet(FullFunnyModParticleTypes.SUPERNOVA_RING.get(), SupernovaRingParticle::provider);
	}
}