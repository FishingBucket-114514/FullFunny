package full_funny.init;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;

import full_funny.FullFunnyMod;
import full_funny.procedures.ArrowThroughShootingTickProcedure;

@EventBusSubscriber(modid = FullFunnyMod.MODID)
public class FullFunnyModEventHandlers {

    /**
     * 每 tick 对所有实体调用一次。
     * 若实体是弹射物，则调用 ArrowThroughShootingTickProcedure。
     */
    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Post event) {
        Entity entity = event.getEntity();

        // 只处理弹射物
        if (entity instanceof Projectile) {
            ArrowThroughShootingTickProcedure.execute(entity);
        }
    }
}