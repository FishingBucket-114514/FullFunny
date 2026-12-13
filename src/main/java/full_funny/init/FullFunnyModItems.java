/*
*    MCreator note: This file will be REGENERATED on each build.
*/
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ToolMaterial;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.BlockItem;

import full_funny.item.SupernovaWarhammerItem;
import full_funny.item.InhibitorItem;

import full_funny.FullFunnyMod;

import java.util.function.Function;

public class FullFunnyModItems {
	public static final DeferredRegister.Items REGISTRY = DeferredRegister.createItems(FullFunnyMod.MODID);
	public static final DeferredItem<Item> SUPERNOVA_WARHAMMER;
	public static final DeferredItem<BlockItem> GALACTIC_ANVIL;
	public static final DeferredItem<Item> INHIBITOR;
	public static final DeferredItem<BlockItem> STRANGE_BLUE_ICE;
	static {
		SUPERNOVA_WARHAMMER = register("supernova_warhammer", SupernovaWarhammerItem::new);
		GALACTIC_ANVIL = block(FullFunnyModBlocks.GALACTIC_ANVIL, properties -> properties.rarity(Rarity.EPIC).fireResistant());
		INHIBITOR = register("inhibitor", InhibitorItem::new);
		STRANGE_BLUE_ICE = block(FullFunnyModBlocks.STRANGE_BLUE_ICE);
	}
	// Start of user code block custom items
	/**
	* 「旋风发射器」物品 —— <b>普通 {@link Item}，不再是 {@link BlockItem}</b>。
	*
	* <p>方块 {@code full_funny:whirlwind_launcher} 已经<b>彻底删除</b>
	* （方块类 / 方块实体 / 方块模型 / blockstate / 掉落表 / mineable 标签项全部移除），
	* 所以这里不能再写 {@code block(FullFunnyModBlocks.WHIRLWIND_LAUNCHER)} ——
	* 那个 {@code DeferredBlock} 字段已经不存在了，而且 {@code BlockItem} 也失去了它指向的方块。
	*
	* <p>注册名仍然是 {@code full_funny:whirlwind_launcher}（路径不变），所以：
	* <ul>
	*   <li>语言键 {@code item.full_funny.whirlwind_launcher} 照旧生效（名字仍是「旋风发射器」）；</li>
	*   <li>物品模型 {@code models/item/whirlwind_launcher.json} 照旧按这个名字加载；</li>
	*   <li>{@link FullFunnyModTabs} 里那一项、以及
	*       {@code full_funny.entity.WhirlwindLauncherPlacement} 与
	*       {@code WhirlwindLauncherEntity#interact} 里的 {@code held.is(...)} 判断都不用改。</li>
	* </ul>
	*
	* <p><b>用法不变</b>：手持它右击方块<b>顶面</b> → 在上面那一格生成「旋风发射器」<b>实体</b>
	* 并消耗一个（见 {@code WhirlwindLauncherPlacement}）；右击其它面什么都不做。
	* 手持<b>镐子类物品</b>左键（攻击）发射器实体 → 回收成物品。
	*
	* <p>字段与赋值刻意都写在 user code block 里：MCreator 重新生成本文件时会保留
	* user code block，但不会保留你手加在 static 块里的那行。用全限定名是为了少加 import。
	*/
	public static final DeferredItem<Item> WHIRLWIND_LAUNCHER = register("whirlwind_launcher", full_funny.item.WhirlwindLauncherItem::new);

	/**
	* 「飞盘」（Throwing Disc）六种材质。
	*
	 * <p>按 Minecraft Wiki 的 Throwing Disc 移植：右击掷出、无重力穿透飞行、撞墙反弹、回旋回到手里。
	 * 伤害按玩家指定的数值定（铜 4 / 铁 5 / 金 3 / 钻石 6 / 下界合金 7 / 重盘 6 / 幽匿 6）；下界合金飞盘耐火。
	 *
	 * <p>字段放在 user code block 里（与 {@link #WHIRLWIND_LAUNCHER} 同理）：MCreator 重新生成
	 * 本文件时会保留这一段，不会保留手加在 static 块里的行。
	 */
	// ★ 玩家要求：飞盘可铁砧修补，材料按材质对应（26.1.2 用 Properties#repairable
	//   写 REPAIRABLE 数据组件，铁砧按它判定合法修补材料）。
	public static final DeferredItem<Item> COPPER_THROWING_DISC = disc("copper_throwing_disc", 4.0F, 190, false, ToolMaterial.COPPER.enchantmentValue(), Items.COPPER_INGOT);
	public static final DeferredItem<Item> IRON_THROWING_DISC = disc("iron_throwing_disc", 5.0F, 250, false, ToolMaterial.IRON.enchantmentValue(), Items.IRON_INGOT);
	public static final DeferredItem<Item> GOLDEN_THROWING_DISC = disc("golden_throwing_disc", 3.0F, 32, false, ToolMaterial.GOLD.enchantmentValue(), Items.GOLD_INGOT);
	public static final DeferredItem<Item> DIAMOND_THROWING_DISC = disc("diamond_throwing_disc", 6.0F, 1561, false, ToolMaterial.DIAMOND.enchantmentValue(), Items.DIAMOND);
	public static final DeferredItem<Item> NETHERITE_THROWING_DISC = disc("netherite_throwing_disc", 7.0F, 2031, true, ToolMaterial.NETHERITE.enchantmentValue(), Items.NETHERITE_INGOT);

	/**
	 * 「末影飞盘」（玩家要求）：耐久 751、碰撞伤害 5.0、铁砧用末影珍珠修复。
	 *
	 * <p>用四颗末影珍珠合成，跳过飞行过程直接回收，沿途生成末影珍珠传送粒子，
	 * 并能伤害末影人等弹射物免疫生物；跟随形态给主人一次性弹射物免疫（按忠诚等级冷却）。
	 * 行为分支集中在 {@link full_funny.util.EnderDiscTraits} 与各调用点。
	 */
	public static final DeferredItem<Item> ENDER_THROWING_DISC = disc("ender_throwing_disc", 5.0F, 250, false, ToolMaterial.IRON.enchantmentValue(), Items.ENDER_PEARL);

	/**
	 * 「幽匿飞盘」—— 玩家要求新增的第七种飞盘（碰撞伤害 6，与钻石飞盘同档、耐久沿用钻石级）。
	 *
	 * <p>它带自己的 {@link full_funny.item.SculkThrowingDiscItem}（两个数据组件 + 一条自定义进度条），
	 * 所以不能走 {@link #disc} 这个工厂。来源是<b>锻造台</b>：
	 * 监守盔甲纹饰 + 钻石飞盘 + 监守者掉落的幽匿催发体（特殊锻造配方，保留飞盘身上的
	 * 附魔 / 命名 / 耐久 / 药水残留，见 {@code recipe/SculkDiscRecipe}）。
	 */
	public static final DeferredItem<Item> SCULK_THROWING_DISC =
			REGISTRY.registerItem("sculk_throwing_disc",
					properties -> new full_funny.item.SculkThrowingDiscItem(properties, 6.0F),
					// ★ 幽匿飞盘用回响碎片在铁砧上修补
					properties -> discProperties(properties, 1561, false, ToolMaterial.DIAMOND.enchantmentValue())
					.repairable(Items.ECHO_SHARD));

	/**
	 * 「重盘」—— 同时是飞盘也是重锤，耐久 2031（与下界合金飞盘一致）、耐火。
	 * 物品 id 用 {@code mace_throwing_disc}（与贴图文件同名）；中文名仍是「重盘」。
	 * 来源：<b>锻造台</b> —— 涡流盔甲纹饰 + 下界合金飞盘 + 沉重核心
	 * （{@code minecraft:smithing_transform}，继承输入的全部组件，附魔不会丢）。
	 * 单独走 {@link #maceDisc} 工厂是因为它要用 {@link full_funny.item.MaceThrowingDiscItem}，
	 * 并带上重锤系附魔能力（{@code Properties#enchantable}，与超新星巨锤一致）。
	 */
	public static final DeferredItem<Item> MACE_THROWING_DISC =
			maceDisc("mace_throwing_disc", 6.0F, 2031, true, Items.BREEZE_ROD);

	/**
	 * 变种生物刷怪蛋（玩家要求）：放出后直接是「飞盘变种」或「忠诚三叉戟溺尸」。
	 *
	 * <p>★ 只保留<b>远程变种</b>：持弓的骷髅 / 流浪者 / 沼骸 / 焦骸、持弩的猪灵。
	 * 僵尸 / 尸壳 / 僵尸猪灵 / 猪灵蛮兵等近战生物的飞盘变种已按玩家要求删除。
	 *
	 * <p>模型 / 双色 tint 由 {@code Item.Properties#spawnEgg(EntityType)} + 原版刷怪蛋模板提供；
	 * 生成后装备逻辑全在 {@link full_funny.item.VariantSpawnEggItem}。
	 */
	public static final DeferredItem<Item> SKELETON_DISC_SPAWN_EGG =
			variantEgg("skeleton_disc_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.SKELETON_DISC);
	public static final DeferredItem<Item> STRAY_DISC_SPAWN_EGG =
			variantEgg("stray_disc_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.STRAY_DISC);
	public static final DeferredItem<Item> BOGGED_DISC_SPAWN_EGG =
			variantEgg("bogged_disc_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.BOGGED_DISC);
	public static final DeferredItem<Item> PARCHED_DISC_SPAWN_EGG =
			variantEgg("parched_disc_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.PARCHED_DISC);
	public static final DeferredItem<Item> PIGLIN_DISC_SPAWN_EGG =
			variantEgg("piglin_disc_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.PIGLIN_DISC);
	public static final DeferredItem<Item> LOYALTY_TRIDENT_DROWNED_SPAWN_EGG =
			variantEgg("loyalty_trident_drowned_spawn_egg", full_funny.item.VariantSpawnEggItem.Kind.LOYALTY_TRIDENT_DROWNED);

	/** 注册一枚变种刷怪蛋。{@code properties.spawnEgg(...)} 在 {@link VariantSpawnEggItem} 构造里做。 */
	private static DeferredItem<Item> variantEgg(String name, full_funny.item.VariantSpawnEggItem.Kind kind) {
		return REGISTRY.registerItem(name,
				properties -> new full_funny.item.VariantSpawnEggItem(kind, properties),
				Item.Properties::new);
	}

	// End of user code block custom items
	/**
	 * 26.1.2：注册物品必须走 {@code registerItem(name, factory, properties)} ——
	 * 它会把 {@code ResourceKey<Item>} 写进 {@code Item.Properties}（{@code setId}），
	 * 否则 {@code Item} 构造函数里的 {@code itemIdOrThrow()} 会抛 “Item id not set”。
	 */
	private static <I extends Item> DeferredItem<I> register(String name, Function<Item.Properties, ? extends I> supplier) {
		return REGISTRY.registerItem(name, supplier, Item.Properties::new);
	}

	/**
	 * 注册一枚飞盘：不可堆叠（{@code stacksTo(1)}）、带材质对应的耐久、耐火的下界合金版本。
	 *
	 * <p>26.1.2 的 {@code registerItem(String, Function<Properties, ? extends I>, UnaryOperator<Properties>)}
	 * 会先把 {@code ResourceKey<Item>} 写进 {@code Properties}（{@code setId}）再交给我们的 lambda，
	 * 所以这里不能直接 {@code new Item.Properties()} 传进去 —— 那样会丢 id 并抛 “Item id not set”。
	 */
	private static DeferredItem<Item> disc(String name, float attackDamage, int durability, boolean fireResistant, int enchantValue,
			Item repairItem) {
		return REGISTRY.registerItem(name,
				properties -> new full_funny.item.ThrowingDiscItem(properties, attackDamage),
				properties -> discProperties(properties, durability, fireResistant, enchantValue).repairable(repairItem));
	}

	/**
	 * 注册「重盘」：与普通飞盘同一套形状 / 耐久 / 耐火设置，额外带附魔能力
	 * （26.1.2 的附魔能力是数据组件 {@code minecraft:enchantable}），
	 * 让它能像重锤那样附「密度 / 破甲 / 风爆」。
	 *
	 * <p>★ 附魔能力取值见 {@link #discProperties}：重盘<b>用下界合金的</b>
	 * （{@code ToolMaterial.NETHERITE.enchantmentValue()}），不再写死 15。
	 *
	 * <p>普通飞盘同样带这个组件：飞盘专属附魔（动量增加 / 寻猎）
	 * 的 {@code supported_items} 就是 {@code #full_funny:throwing_discs}，没有这个组件
	 * 附魔台会直接判定「该物品无法附魔」。
	 */
	private static DeferredItem<Item> maceDisc(String name, float attackDamage, int durability, boolean fireResistant,
			Item repairItem) {
		return REGISTRY.registerItem(name,
				properties -> new full_funny.item.MaceThrowingDiscItem(properties, attackDamage),
				// ★ 玩家要求：重盘的物品品质改为「史诗」（物品名紫色，与下界合金飞盘区分开）。
				//   ★ 修补材料 = 旋风棒（原版 breeze_rod，铁砧上修重盘）。
				properties -> discProperties(properties, durability, fireResistant, ToolMaterial.NETHERITE.enchantmentValue())
						.rarity(Rarity.EPIC).repairable(repairItem));
	}

	/**
	 * 飞盘的通用物品属性。
	 *
	 * @param enchantValue <b>附魔能力</b>（26.1.2 是数据组件 {@code minecraft:enchantable}）。
	 *                     玩家要求「每种飞盘复用同名原版材质的附魔能力」，
	 *                     所以调用点统一传 {@code ToolMaterial.X.enchantmentValue()}，
	 *                     不在代码里写死数字 —— 原版哪天调整，飞盘自动跟着走。
	 *                     <ul>
	 *                       <li>铜 / 铁 / 金 / 钻石 / 下界合金 ⇒ 各自材质的原版值；</li>
	 *                       <li><b>末影飞盘</b> ⇒ 铁（{@code ToolMaterial.IRON}）；</li>
	 *                       <li><b>幽匿飞盘</b> ⇒ 钻石（{@code ToolMaterial.DIAMOND}）；</li>
	 *                       <li><b>重盘</b> ⇒ 下界合金（{@code ToolMaterial.NETHERITE}）。</li>
	 *                     </ul>
	 */
	private static Item.Properties discProperties(Item.Properties properties, int durability,
			boolean fireResistant, int enchantValue) {
		properties.stacksTo(1).durability(durability);
		if (fireResistant) {
			properties.fireResistant();
		}
		properties.enchantable(enchantValue);
		return properties;
	}

	private static DeferredItem<BlockItem> block(DeferredHolder<Block, Block> block) {
		return block(block, properties -> properties);
	}

	private static DeferredItem<BlockItem> block(DeferredHolder<Block, Block> block, java.util.function.UnaryOperator<Item.Properties> properties) {
		// 26.1.2：registerSimpleBlockItem = 写物品 id + Properties#useBlockDescriptionPrefix()。
		// 1.21.1 的 BlockItem 会自动把名字解析成 block.<ns>.<path>，26.1.2 需要显式声明，
		// 否则方块物品的名字会退化成 item.<ns>.<path>（语言文件里没有这一条）。
		return REGISTRY.registerSimpleBlockItem(block.getId().getPath(), block, properties);
	}
}