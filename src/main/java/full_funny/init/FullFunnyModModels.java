/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.api.distmarker.Dist;

import full_funny.client.model.ModelWhirlwindLauncher;

@EventBusSubscriber(Dist.CLIENT)
public class FullFunnyModModels {
	@SubscribeEvent
	public static void registerLayerDefinitions(EntityRenderersEvent.RegisterLayerDefinitions event) {
		event.registerLayerDefinition(ModelWhirlwindLauncher.LAYER_LOCATION, ModelWhirlwindLauncher::createBodyLayer);
	}
}