package full_funny.item;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.Spawner;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import full_funny.init.FullFunnyModItems;

/**
 * <b>飞盘 / 忠诚三叉戟变种生物刷怪蛋</b>。
 *
 * <p>原版 {@link SpawnEggItem} 在 26.1.2 里由 DataComponent 驱动、没有可覆写的「生成钩子」，
 * 所以这里继承它只为拿到<b>原版的双色 tint + 刷怪蛋模型</b>（颜色来自
 * {@code Item.Properties#spawnEgg(EntityType)} 写入的 ENTITY_DATA 组件），
 * 但 {@link #useOn} / {@link #use} 全部自己实现 —— 在生成生物后按 {@link Kind} 装备：
 * <ul>
 *   <li>{@link Kind#DISC} 系：主手塞一枚<b>忠诚 I</b> 的铁 / 金飞盘，头盔照旧；
 *       放出来就是 {@code MobLoyaltyAutoOrbit} 认得的「飞盘变种」，会自动进入环绕跟随。</li>
 *   <li>{@link Kind#LOYALTY_TRIDENT_DROWNED}：主手塞一枚<b>忠诚 I</b> 三叉戟，
 *       血量随机 30~40、护甲 = 普通僵尸(2.0) × 1.5~2.5，并打上
 *       {@code full_funny_trident_elite} 标记 —— 环绕三叉戟据此按难度用
 *       10 / 7.5 / 5 秒的攻击间隔、5 / 6 / 7 点伤害。</li>
 * </ul>
 *
 * <p>「放出后是飞盘变种」= 装备在<b>生成那一刻</b>写好，走的仍是
 * {@code MobLoyaltyAutoOrbit} 每 20 刻的自动部署，不需要玩家再来一遍。
 */
public final class VariantSpawnEggItem extends SpawnEggItem {

	/** 这一枚刷怪蛋放出的是什么变种。 */
	public enum Kind {
		/** 骷髅（持弓）：铁飞盘 + 头盔。 */
		SKELETON_DISC(net.minecraft.world.entity.EntityType.SKELETON, false),
		/** 流浪者（持弓）：铁飞盘 + 头盔。 */
		STRAY_DISC(net.minecraft.world.entity.EntityType.STRAY, false),
		/** 沼骸（持弓）：铁飞盘 + 头盔。 */
		BOGGED_DISC(net.minecraft.world.entity.EntityType.BOGGED, false),
		/** 焦骸（持弓）：铁飞盘 + 头盔。 */
		PARCHED_DISC(net.minecraft.world.entity.EntityType.PARCHED, false),
		/** 猪灵（持弩）：金飞盘 + 头盔。 */
		PIGLIN_DISC(net.minecraft.world.entity.EntityType.PIGLIN, true),
		/** 忠诚三叉戟溺尸（精英）。 */
		LOYALTY_TRIDENT_DROWNED(net.minecraft.world.entity.EntityType.DROWNED, false);

		private final net.minecraft.world.entity.EntityType<? extends Mob> type;
		private final boolean golden;

		Kind(net.minecraft.world.entity.EntityType<? extends Mob> type, boolean golden) {
			this.type = type;
			this.golden = golden;
		}

		public net.minecraft.world.entity.EntityType<? extends Mob> type() {
			return this.type;
		}
	}

	/** 精英三叉戟溺尸的标记键（写入实体 persistent data，环绕体据此改攻击间隔）。 */
	public static final String ELITE_TAG = "full_funny_trident_elite";

	private final Kind kind;

	public VariantSpawnEggItem(Kind kind, Item.Properties properties) {
		// spawnEgg(EntityType) 写入 ENTITY_DATA 组件 —— tint / 模型都靠它。
		super(properties.spawnEgg(kind.type()));
		this.kind = kind;
	}

	public Kind kind() {
		return this.kind;
	}

	/*
	 * ★ 放置生物的逻辑逐条照抄原版 SpawnEggItem（26.1.2 字节码），只在 spawnMob 拿到
	 *   生成的实体后追加「变种装备」。原版规则和这里唯一的差别是「生成哪一只 + 装备」，
	 *   放置位置 / 刷怪笼交互 / 液体判定 / 和平难度 / 消耗与统计全部与原版一致。
	 *
	 *   旧实现有三处和原版不符：
	 *   ① useOn 用 clicked.relative(face) + canBeReplaced 判定，而原版看的是
	 *      「被点方块的碰撞箱是否为空」：空 → 生成在被点格，非空 → 生成在点击面那一格。
	 *      草、花、水、半砖这类无碰撞方块上，旧实现会把生物放在头顶一格。
	 *   ② 完全没处理刷怪笼：原版对着刷怪笼右键是「改刷怪笼类型」，不是生成生物。
	 *   ③ use（对着空气/液体右键）旧实现直接在玩家脚下生成；原版只有在瞄准液体方块
	 *      且通过 mayInteract / mayUseItemAt 时才在该液体格生成，否则 PASS。
	 */

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Level level = context.getLevel();
		if (!(level instanceof ServerLevel serverLevel)) {
			return InteractionResult.SUCCESS;
		}
		ItemStack stack = context.getItemInHand();
		BlockPos clicked = context.getClickedPos();
		Direction face = context.getClickedFace();
		BlockState state = level.getBlockState(clicked);
		BlockEntity blockEntity = level.getBlockEntity(clicked);

		// 原版：右击刷怪笼 = 改刷怪笼的实体类型，不生成生物、不装备变种。
		if (blockEntity instanceof Spawner spawner) {
			EntityType<?> type = SpawnEggItem.getType(stack);
			if (type == null) {
				return InteractionResult.FAIL;
			}
			if (!serverLevel.isSpawnerBlockEnabled()) {
				if (context.getPlayer() instanceof ServerPlayer serverPlayer) {
					serverPlayer.sendSystemMessage(
							Component.translatable("advMode.notEnabled.spawner"));
				}
				return InteractionResult.FAIL;
			}
			spawner.setEntityId(type, level.getRandom());
			level.sendBlockUpdated(clicked, state, state, 3);
			level.gameEvent(context.getPlayer(), GameEvent.BLOCK_CHANGE, clicked);
			stack.shrink(1);
			return InteractionResult.SUCCESS;
		}

		// 原版：被点方块碰撞箱为空 → 生成在被点格；否则生成在点击面相邻格。
		BlockPos spawnAt = state.getCollisionShape(level, clicked).isEmpty()
				? clicked
				: clicked.relative(face);
		return spawnMob(context.getPlayer(), stack, serverLevel, spawnAt,
				true, clicked.equals(spawnAt) || face == Direction.UP);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		ItemStack stack = player.getItemInHand(hand);
		BlockHitResult hit = getPlayerPOVHitResult(level, player, ClipContext.Fluid.SOURCE_ONLY);
		if (hit.getType() != HitResult.Type.BLOCK) {
			return InteractionResult.PASS;
		}
		if (!(level instanceof ServerLevel serverLevel)) {
			return InteractionResult.SUCCESS;
		}
		BlockPos pos = hit.getBlockPos();
		// 原版：use() 只处理「瞄准液体方块」这一种情况，其余一律 PASS。
		if (!(level.getBlockState(pos).getBlock() instanceof LiquidBlock)) {
			return InteractionResult.PASS;
		}
		if (level.mayInteract(player, pos) && player.mayUseItemAt(pos, hit.getDirection(), stack)) {
			InteractionResult result = spawnMob(player, stack, serverLevel, pos, false, false);
			if (result == InteractionResult.SUCCESS) {
				player.awardStat(Stats.ITEM_USED.get(this));
			}
			return result;
		}
		return InteractionResult.FAIL;
	}

	/**
	 * 原版 {@code SpawnEggItem#spawnMob} 的逐条复刻 + 变种装备钩子。
	 *
	 * <p>和平难度敌对生物拒绝生成、{@code EntityType.spawn} 的 7 参重载（会应用
	 * stack 上的 ENTITY_DATA 组件）、成功才 {@code consume} 并发 {@code ENTITY_PLACE}
	 * 游戏事件，全部与原版一致。失败时返回 FAIL 且不消耗物品。
	 */
	private InteractionResult spawnMob(Player spawner, ItemStack stack, ServerLevel level,
			BlockPos pos, boolean yOffset, boolean teleport) {
		EntityType<?> type = SpawnEggItem.getType(stack);
		if (type == null) {
			return InteractionResult.FAIL;
		}
		if (!type.isAllowedInPeaceful() && level.getDifficulty() == Difficulty.PEACEFUL) {
			return InteractionResult.FAIL;
		}
		Entity entity = type.spawn(level, stack, spawner, pos,
				EntitySpawnReason.SPAWN_ITEM_USE, yOffset, teleport);
		if (entity != null) {
			stack.consume(1, spawner);
			level.gameEvent(spawner, GameEvent.ENTITY_PLACE, pos);
			if (entity instanceof Mob mob) {
				if (this.kind == Kind.LOYALTY_TRIDENT_DROWNED) {
					equipEliteDrowned(mob, level.getRandom());
				} else if (mob.getVehicle() == null) {
					// ★ 玩家要求：正在骑其他生物的单位不出现飞盘变种（蜘蛛骑士等）。
					equipDiscVariant(mob, level.getRandom());
				}
			}
		}
		return InteractionResult.SUCCESS;
	}

	/**
	 * 飞盘变种：铁 / 金飞盘，按难度有 2% / 3% / 4% 的概率附带<b>忠诚 I</b>。
	 *
	 * <p>再按难度概率摇「动量增加 / 寻猎」与药水残留；忠诚盘在那边会排除动量增加。
	 * 带忠诚的盘会被 {@code MobLoyaltyAutoOrbit} 接管成环绕形态，与自然生成一致。
	 */
	private void equipDiscVariant(Mob mob, RandomSource random) {
		ItemStack disc = new ItemStack(this.kind.golden
				? FullFunnyModItems.GOLDEN_THROWING_DISC.get()
				: FullFunnyModItems.IRON_THROWING_DISC.get());
		mob.setItemSlot(EquipmentSlot.MAINHAND, disc);
		// ★ 永久身份：退役成近战后近战攻击仍要带相应药水效果，靠这个标记认。
		full_funny.entity.MobDiscEquipment.markVariant(mob);
		// ★ 装备掉落概率回到原版默认，避免刷怪蛋生成的飞盘变种一死就必掉盘。
		mob.setDropChance(EquipmentSlot.MAINHAND,
				net.minecraft.world.entity.DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE);
		// ★ 玩家要求：飞盘变种按难度有 2% / 3% / 4% 的概率附带忠诚 I。
		//   必须早于 enchantDiscBonusesOnSpawn：那边看到忠诚会排除「动量增加」。
		full_funny.entity.MobDiscEquipment.enchantLoyaltyOnSpawn(mob);
		// 新增飞盘附魔（动量增加 / 寻猎）：与自然生成走同一套难度概率 + 权重。
		full_funny.entity.MobDiscEquipment.enchantDiscBonusesOnSpawn(mob);
		// 药水飞盘：与自然生成走同一套难度概率与 1~2 次残余量。
		full_funny.entity.MobDiscEquipment.applyPotionOnSpawn(mob);
		// 挂投掷 AI：刷怪蛋生物在 EntityJoinLevelEvent 里被跳过，这里补上，
		// 否则飞盘怪会拿着飞盘发呆。（万一这枚盘带着忠诚，MobLoyaltyAutoOrbit 会接管环绕，
		// ThrowingDiscMobGoal.canThrowHeld 会拒绝对忠诚盘投掷，两者不冲突。）
		full_funny.entity.MobDiscEquipment.ensureGoal(mob);
		// ★ 玩家要求：飞盘变种生物不再发头盔（原为骷髅防日光焚烧）。
	}

	/** 忠诚三叉戟溺尸：忠诚 I 三叉戟 + 血量 30~40 + 护甲 1.5~2.5 倍 + 精英标记。 */
	private void equipEliteDrowned(Mob mob, RandomSource random) {
		ItemStack trident = new ItemStack(Items.TRIDENT);
		forceLoyalty(mob.level(), trident, 1);
		mob.setItemSlot(EquipmentSlot.MAINHAND, trident);
		// ★ 三叉戟同样回到原版掉落概率，避免刷怪蛋生成的精英溺尸必掉武器。
		mob.setDropChance(EquipmentSlot.MAINHAND,
				net.minecraft.world.entity.DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE);
		// 忠诚三叉戟变种：动量增加 I~III 按 1% / 2% / 4% 单独摇。
		full_funny.entity.MobDiscEquipment.enchantKineticOnLoyaltySpawn(mob);

		// 血量 30~40（含端点）。
		float hp = 30.0F + random.nextFloat() * 10.0F;
		AttributeInstance health = mob.getAttribute(Attributes.MAX_HEALTH);
		if (health != null) {
			health.setBaseValue(hp);
			mob.setHealth(hp);
		}
		// 护甲 = 普通僵尸基础 2.0 × 1.5~2.5。
		AttributeInstance armor = mob.getAttribute(Attributes.ARMOR);
		if (armor != null) {
			armor.setBaseValue(2.0D * (1.5D + random.nextDouble()));
		}
		// 精英标记：环绕三叉戟据此按难度取攻击间隔。
		mob.getPersistentData().putBoolean(ELITE_TAG, true);
	}

	/** 给物品强制写忠诚附魔（覆盖已有等级）。 */
	private static void forceLoyalty(Level level, ItemStack stack, int loyaltyLevel) {
		var holder = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
				.getOrThrow(Enchantments.LOYALTY);
		ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(
				EnchantmentHelper.getEnchantmentsForCrafting(stack));
		mutable.set(holder, loyaltyLevel);
		EnchantmentHelper.setEnchantments(stack, mutable.toImmutable());
	}
}
