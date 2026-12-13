package full_funny.events;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.LootTableLoadEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/**
 * <b>把飞盘加入原版战利品表</b>（玩家要求：「和原版物品一样加入战利品表」）。
 *
 * <h2>为什么用事件而不是 JSON</h2>
 * <p>26.1.2 的战利品表是 data-driven 的，模组可以直接覆写
 * {@code data/minecraft/loot_table/chests/xxx.json}。但<b>整表覆盖</b>会让玩家
 * 其它模组 / 数据包对同一张表的修改全部失效 —— 这是很糟糕的兼容性行为。
 * NeoForge 的 {@link LootTableLoadEvent} 允许在<b>原表的基础上追加池子</b>，
 * 不覆盖、不冲突，所以走这条路。
 *
 * <h2>掉落分布</h2>
 * <ul>
 *   <li>沉船宝箱：铜 / 铁飞盘（低概率，1 枚）—— 沉船本来就是「航海杂物」；</li>
 *   <li>林地府邸：金 / 钻石飞盘（稀有）；</li>
 *   <li>废弃矿井：铜 / 铁飞盘（常见一点）；</li>
 *   <li>堡垒遗迹宝藏：下界合金飞盘（极稀有，1 枚）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class FullFunnyLootEvents {

	private FullFunnyLootEvents() {
	}

	@SubscribeEvent
	public static void onLootTableLoad(LootTableLoadEvent event) {
		ResourceKey<LootTable> key = event.getKey();

		if (isOneOf(key, BuiltInLootTables.SHIPWRECK_TREASURE)) {
			addPool(event.getTable(), 1,
					LootItem.lootTableItem(FullFunnyModItems.COPPER_THROWING_DISC.get()).setWeight(6),
					LootItem.lootTableItem(FullFunnyModItems.IRON_THROWING_DISC.get()).setWeight(4));
			return;
		}
		if (isOneOf(key, BuiltInLootTables.WOODLAND_MANSION)) {
			addPool(event.getTable(), 1,
					LootItem.lootTableItem(FullFunnyModItems.GOLDEN_THROWING_DISC.get()).setWeight(4),
					LootItem.lootTableItem(FullFunnyModItems.DIAMOND_THROWING_DISC.get()).setWeight(2));
			return;
		}
		if (isOneOf(key, BuiltInLootTables.ABANDONED_MINESHAFT)) {
			addPool(event.getTable(), 1,
					LootItem.lootTableItem(FullFunnyModItems.COPPER_THROWING_DISC.get()).setWeight(8),
					LootItem.lootTableItem(FullFunnyModItems.IRON_THROWING_DISC.get()).setWeight(5));
			return;
		}
		if (isOneOf(key, BuiltInLootTables.BASTION_TREASURE)) {
			addPool(event.getTable(), 1,
					LootItem.lootTableItem(FullFunnyModItems.NETHERITE_THROWING_DISC.get()).setWeight(1));
		}
	}

	/**
	 * 往表里追加一个「空池 + 有内容池」的组合。
	 *
	 * <p>NeoForge 推荐做法：先加一个 {@link ConstantValue#exactly(0)} 的空池占位，
	 * 避免某些版本对池子数量的假设出错；再加真正的内容池。
	 */
	private static void addPool(LootTable table, int rolls, net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer.Builder<?>... entries) {
		// 空池占位
		table.addPool(LootPool.lootPool()
				.setRolls(ConstantValue.exactly(0.0F))
				.build());
		// 真正的内容池
		LootPool.Builder builder = LootPool.lootPool()
				.setRolls(ConstantValue.exactly(1.0F));
		for (net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer.Builder<?> entry : entries) {
			builder.add(entry);
		}
		table.addPool(builder.build());
	}

	private static boolean isOneOf(ResourceKey<LootTable> key, ResourceKey<LootTable> candidate) {
		return key != null && key.equals(candidate);
	}
}
