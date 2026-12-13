package full_funny.events;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;

import full_funny.FullFunnyMod;
import full_funny.item.VariantSpawnEggItem;

/**
 * <b>精英溺尸掉落忠诚三叉戟</b>（玩家指定）。
 *
 * <p>规则：
 * <ul>
 *   <li>只有带 {@link VariantSpawnEggItem#ELITE_TAG} 标记的精英溺尸才有专属掉落；</li>
 *   <li><b>前提</b>：必须是<b>玩家击杀</b>，且<b>击杀瞬间玩家与溺尸都在水里</b>
 *       —— 不满足时完全不追加忠诚三叉戟；</li>
 *   <li>概率按难度：简单 5% / 普通 10% / 困难 15%；</li>
 *   <li>掉的是<b>忠诚 I 三叉戟</b>，避免和普通溺尸的「无附魔三叉戟」混淆。</li>
 * </ul>
 *
 * <p>同时把原版战利品表里可能掉出的<b>普通三叉戟</b>从掉落列表移除
 * —— 精英溺尸手里拿的就是忠诚三叉戟，不该再掉一把无附魔的，概率口径才干净。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class EliteDrownedDrops {

	private EliteDrownedDrops() {
	}

	@SubscribeEvent
	public static void onLivingDrops(LivingDropsEvent event) {
		LivingEntity victim = event.getEntity();
		if (!(victim instanceof Drowned)) {
			return;
		}
		// 只看精英标记的溺尸（刷怪蛋生成时写入 persistent data）。
		boolean elite = victim.getPersistentData()
				.getBoolean(VariantSpawnEggItem.ELITE_TAG).orElse(false);
		if (!elite) {
			return;
		}

		// 精英溺尸只掉忠诚三叉戟：先移除原版战利品表可能掉出的普通三叉戟。
		event.getDrops().removeIf(drop -> drop.getItem().getItem() == Items.TRIDENT);

		// 前提 1：玩家击杀（含玩家投出的忠诚武器 / 其它由玩家造成的伤害）。
		Entity killer = event.getSource().getEntity();
		if (!(killer instanceof Player player)) {
			return;
		}
		// 前提 2：击杀瞬间玩家和溺尸都在水里。
		if (!player.isInWater() || !victim.isInWater()) {
			return;
		}
		// 概率按难度。
		float chance = switch (victim.level().getDifficulty()) {
			case EASY -> 0.05F;
			case NORMAL -> 0.10F;
			case HARD -> 0.15F;
			default -> 0.10F; // PEACEFUL： Follow Normal
		};
		if (victim.getRandom().nextFloat() >= chance) {
			return;
		}

		// 造一把忠诚 I 三叉戟，按原版物品掉落的方式加入掉落列表。
		ItemStack trident = loyaltyTrident(victim.level().registryAccess());
		event.getDrops().add(new net.minecraft.world.entity.item.ItemEntity(
				victim.level(), victim.getX(), victim.getY(), victim.getZ(), trident));
	}

	/** 生成一把忠诚 I 的三叉戟。 */
	private static ItemStack loyaltyTrident(net.minecraft.core.RegistryAccess registries) {
		ItemStack trident = new ItemStack(Items.TRIDENT);
		var holder = registries.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.LOYALTY);
		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(trident));
		mutable.set(holder, 1);
		EnchantmentHelper.setEnchantments(trident, mutable.toImmutable());
		return trident;
	}
}
