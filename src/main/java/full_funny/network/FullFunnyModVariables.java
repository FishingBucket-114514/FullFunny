package full_funny.network;

import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;

import full_funny.FullFunnyMod;

@EventBusSubscriber
public class FullFunnyModVariables {
	public static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES = DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, FullFunnyMod.MODID);
	public static boolean ice_place_flag = false;
	public static boolean ice_shoot_flag = false;

	@SubscribeEvent
	public static void init(FMLCommonSetupEvent event) {
	}
}