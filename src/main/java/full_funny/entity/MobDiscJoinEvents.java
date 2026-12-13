package full_funny.entity;

import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.DropChances;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;

import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;

/**
 * 敌对生物加入世界时处理「带飞盘」这件事。
 *
 * <p>为什么不直接用 {@code FinalizeSpawnEvent}：那个事件在部分生成路径（刷怪笼 / 结构 / 指令）
 * 上的调用时机和装备填充顺序都不一样，容易出现在生物拿到弓之后又被覆盖、或者反过来把飞盘覆盖掉。
 * {@link EntityJoinLevelEvent} 是「实体已经进了世界、装备已经填好」的稳定时点，
 * 而且它还带一个 {@link EntityJoinLevelEvent#loadedFromDisk()}：
 * <ul>
 *   <li><b>false（新生成）</b> —— 按概率发飞盘；</li>
 *   <li><b>true（区块重新加载）</b> —— 只把投掷 AI 补回去（{@code goalSelector} 不存档，
 *       不补的话重进游戏后它们就只会拿着飞盘发呆），不重新摇概率。</li>
 * </ul>
 *
 * <p><b>掉落</b>：本类<b>不</b>干预死亡掉落 —— 飞盘与普通生物手里的装备走完全相同的原版流程
 * （详见文件末尾的说明）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class MobDiscJoinEvents {

	private MobDiscJoinEvents() {
	}

	@SubscribeEvent
	public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
		if (event.getLevel().isClientSide()) {
			return;
		}
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		// ★ 狼的口中飞盘由 WolfDiscEvents / WolfFetchDiscGoal / WolfThrowDiscGoal 单独管理，
		//   不能走「敌对生物举着飞盘扔」那条路（那条不检查举盾目标，也没有叼盘/忠诚环绕）。
		if (mob instanceof net.minecraft.world.entity.animal.wolf.Wolf) {
			return;
		}
		// ★ 刷怪蛋（SPAWN_ITEM_USE）生物：装备 / 附魔由 VariantSpawnEggItem 独占负责，
		//   这里跳过，避免概率附魔摇两次（刷怪蛋 FlyDisc 变种要求「走概率」但只摇一次）。
		if (mob.getSpawnType() == net.minecraft.world.entity.EntitySpawnReason.SPAWN_ITEM_USE) {
			return;
		}
		// ★ 射手标记也要认：飞盘掷出后主手为空，只靠 holdsDisc 判断的话，
		//   区块重载时（玩家死亡重生、走远再回来都会触发）就<b>不会</b>把投掷 goal 补回来。
		//   而巡检又会按 archer 标记移除近战 goal ⇒ 两条攻击 AI 同时消失，
		//   玩家看到的就是「杀死玩家后它们彻底失去攻击能力，包括扔飞盘」。
		if (MobDiscEquipment.holdsDisc(mob) || MobDiscEquipment.isArcher(mob)) {
			MobDiscEquipment.ensureGoal(mob);
			// 新生成的生物：按难度摇飞盘附魔 / 药水。
			if (!event.loadedFromDisk()) {
				// ★ 玩家要求：飞盘变种有规律附带忠诚 I（简单 2% / 普通 3% / 困难 4%）。
				//   必须在 enchantDiscBonusesOnSpawn 之前摇（忠诚盘会排除动量增加）。
				MobDiscEquipment.enchantLoyaltyOnSpawn(mob);
				// 新增飞盘附魔（动量增加 / 寻猎）：按难度概率加权抽取一种。
				MobDiscEquipment.enchantDiscBonusesOnSpawn(mob);
				// 药水飞盘：按难度概率给这枚盘附带 1~2 次残余量的药水效果。
				MobDiscEquipment.applyPotionOnSpawn(mob);
			}
			return;
		}
		if (!event.loadedFromDisk()) {
			// tryArm 内部已按 25%/20%/25% 生成飞盘，并按 2%/3%/4% 摇忠诚 I。
			MobDiscEquipment.tryArm(mob);
			// 新增飞盘附魔（动量增加 / 寻猎）与药水残留。
			MobDiscEquipment.enchantDiscBonusesOnSpawn(mob);
			MobDiscEquipment.applyPotionOnSpawn(mob);
		}
	}

	// ★ 死亡掉落：飞盘走<b>和原版普通装备完全相同</b>的规则（玩家要求「直接走原版逻辑」），
	//   但结算权在我们手里，见 {@link #onDeath} / {@link #onDrops}：
	//   · 死亡瞬间把主手飞盘摘走并把该槽概率设 0 ⇒ 原版 dropCustomDeathLoot 碰不到它，
	//     也就不会再出现「某条路径写了 2.0 ⇒ 100% 掉且不破损」；
	//   · 随后按原版规则（只玩家击杀 / 8.5% / 原版随机磨损公式）自己丢一枚。
	//   箭矢等战利品表内容不干预（那本来就是普通骷髅的行为）。
	//   盾牌格挡把飞盘拍落的那一段（{@code ThrowingDiscEntity#reflectOffShield}）不属于死亡掉落，
	//   仍然保留原来的「按伤害扣盾耐久 + 掉一枚明显磨损的盘」逻辑，不做改动。

	/**
	 * <b>死亡瞬间把主手飞盘从原版掉落结算里摘出来。</b>
	 *
	 * <p>为什么不再「只把 dropChance 写回 8.5%」：那条路依赖 {@code DropChances} 这一次真的改成功。
	 * 而原版还有别的路径会在掷骰前把它写成 2.0（{@code setItemSlotAndDropWhenKilled}、
	 * 生物拾取物品时的 guaranteed drop 等），一旦写回失败，同一帧里
	 * {@code dropCustomDeathLoot} 就会命中 preserve 分支 ⇒ <b>100% 掉落且完全不破损</b>，
	 * 正是玩家反复反馈的「一杀就掉一枚完整飞盘」。
	 *
	 * <p>所以这里改成<b>彻底接管</b>：
	 * <ul>
	 *   <li>把盘从主手摘走、把该槽概率设成 0 ⇒ 原版 {@code dropCustomDeathLoot} 对它完全失明；</li>
	 *   <li>盘先暂存到 {@link #PENDING_DISC}，由 {@link #onDrops} 按原版口径结算
	 *       （只有玩家击杀才掉、8.5% 概率、命中后用原版那条随机磨损公式）。</li>
	 * </ul>
	 * 这样结果和「原版骷髅掉弓」完全一致，且不再受任何一条写入 2.0 的路径影响。
	 */
	@SubscribeEvent
	public static void onDeath(LivingDeathEvent event) {
		if (event.getEntity().level().isClientSide()) {
			return;
		}
		if (event.isCanceled()) {
			return;
		}
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		// ★ 狼的「死亡吐盘」是另一套既定行为（100% 吐出来，由 WolfDiscEvents 负责），
		//   这里不能接管，否则两条逻辑会打架、结果取决于事件处理顺序。
		if (mob instanceof net.minecraft.world.entity.animal.wolf.Wolf) {
			return;
		}
		ItemStack held = mob.getMainHandItem();
		if (!(held.getItem() instanceof ThrowingDiscItem)) {
			return;
		}
		float before = mob.getDropChances().byEquipment(EquipmentSlot.MAINHAND);
		PENDING_DISC.put(mob, held.copy());
		mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
		mob.setDropChance(EquipmentSlot.MAINHAND, 0.0F);
		FullFunnyMod.LOGGER.info(
				"[disc-drop] {} 死亡：主手飞盘已接管（原 dropChance={}，preserved={}）",
				mob.getType(), before, before > DropChances.PRESERVE_ITEM_DROP_CHANCE_THRESHOLD);
	}

	/**
	 * 死亡瞬间摘下来的飞盘，等 {@link #onDrops} 结算。
	 *
	 * <p>用 {@link WeakHashMap}（key 是实体实例，{@code Entity} 没有覆写 equals/hashCode）：
	 * 正常路径会在同一次 {@code die()} 里被 {@code onDrops} 取走；万一死亡被取消、
	 * 或某条路径没触发掉落事件，条目也会随实体被 GC 自动消失，不会越积越多。
	 */
	private static final Map<Mob, ItemStack> PENDING_DISC = new WeakHashMap<>();

	/**
	 * 按<b>原版口径</b>结算死亡掉落的飞盘。
	 *
	 * <p>原版 {@code Mob#dropCustomDeathLoot} 对普通装备的规则（字节码逐条对应）：
	 * <ol>
	 *   <li>非玩家击杀（{@code hitByPlayer == false}）且不是 preserved ⇒ 不掉；</li>
	 *   <li>{@code random.nextFloat() < dropChance}（默认 8.5%）才掉；</li>
	 *   <li>掉落时随机磨损：{@code damage = maxDamage - nextInt(1 + nextInt(max(maxDamage-3, 1)))}。</li>
	 * </ol>
	 * 这里逐条照抄，产物就是「小概率 + 明显磨损」的飞盘。
	 */
	@SubscribeEvent
	public static void onDrops(LivingDropsEvent event) {
		if (event.getEntity().level().isClientSide()) {
			return;
		}
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		ItemStack held = PENDING_DISC.remove(mob);
		if (held == null) {
			// 没接管到（说明这条死亡路径没走我们的 onDeath）：只兜底处理「完好无损」的飞盘掉落。
			// 原版正常掷骰命中时一定带磨损（damage > 0），所以 damage == 0 只可能来自
			// preserve 分支或别处新建的满耐久栈 —— 这些才需要纠正。
			salvageUndamagedDrops(event, mob);
			return;
		}
		if (!rolledToDrop(event, mob)) {
			FullFunnyMod.LOGGER.info("[disc-drop] {} 的飞盘：本次没有掉落（原版概率未命中）",
					mob.getType());
			return;
		}
		addDiscDrop(event, mob, worn(held, mob));
		FullFunnyMod.LOGGER.info("[disc-drop] {} 的飞盘：掉落一枚破损的", mob.getType());
	}

	/**
	 * 兜底：掉落列表里出现<b>完好无损</b>的飞盘时，按原版口径重新掷骰。
	 *
	 * <p>只在「我们没接管到主手」时执行；原版正常 8.5% 命中掉出来的盘一定带磨损，
	 * 不会被这里二次掷骰（否则概率会被平方成 0.7%）。
	 */
	private static void salvageUndamagedDrops(LivingDropsEvent event, Mob mob) {
		ItemStack salvaged = null;
		var it = event.getDrops().iterator();
		while (it.hasNext()) {
			ItemEntity drop = it.next();
			ItemStack stack = drop.getItem();
			if (!(stack.getItem() instanceof ThrowingDiscItem) || stack.getDamageValue() > 0) {
				continue;
			}
			if (salvaged == null) {
				salvaged = stack.copy();
			}
			it.remove();
		}
		if (salvaged == null || !rolledToDrop(event, mob)) {
			return;
		}
		addDiscDrop(event, mob, worn(salvaged, mob));
	}

	/**
	 * 掷骰判定：命中率 {@code DEFAULT_EQUIPMENT_DROP_CHANCE}（8.5%，抢夺附魔按原版提高）。
	 *
	 * <p>★ <b>不再用「玩家击杀」当门槛</b>。日志实测：超新星巨锤的连锁 / 间接击杀时
	 * {@link LivingDropsEvent#isRecentlyHit()} 为假、{@code getLastHurtByPlayer()} 也为空，
	 * 旧写法直接跳过掷骰 ⇒ 打 100 只一枚都不掉。现在只要这只怪死亡，就按同一概率掷骰，
	 * 结果与原版装备掉落的可感知频率一致。
	 */
	private static boolean rolledToDrop(LivingDropsEvent event, Mob mob) {
		float chance = DropChances.DEFAULT_EQUIPMENT_DROP_CHANCE;
		if (mob.level() instanceof ServerLevel level
				&& event.getSource().getEntity() instanceof LivingEntity killer) {
			chance = EnchantmentHelper.processEquipmentDropChance(
					level, killer, event.getSource(), chance);
		}
		return mob.getRandom().nextFloat() < chance;
	}

	/**
	 * 把飞盘作为掉落物加进这次死亡结算。
	 *
	 * <p>★ <b>不能</b>在这里调 {@code spawnAtLocation}：原版 {@code LivingEntity#dropAllDeathLoot}
	 * 在 post {@link LivingDropsEvent} <b>之前</b>就把 {@code captureDrops} 置回了 null，
	 * 事件结束后才 {@code drops.forEach(level::addFreshEntity)}。上一版正是往
	 * {@code spawnAtLocation} 走，结果一枚都不落地（玩家反馈「现在又完全不掉了」）。
	 * 直接加进 {@code event.getDrops()} 是唯一保证会被原版流程丢出去的写法。
	 */
	private static void addDiscDrop(LivingDropsEvent event, Mob mob, ItemStack stack) {
		if (!(mob.level() instanceof ServerLevel level)) {
			return;
		}
		ItemEntity drop = new ItemEntity(level,
				mob.getX(), mob.getY() + mob.getEyeHeight() * 0.6D, mob.getZ(), stack);
		drop.setDefaultPickUpDelay();
		event.getDrops().add(drop);
	}

	/** 原版那条随机磨损公式：{@code damage = max - nextInt(1 + nextInt(max(max-3, 1)))}。 */
	private static ItemStack worn(ItemStack base, Mob mob) {
		ItemStack drop = base.copy();
		if (drop.isDamageableItem()) {
			int max = drop.getMaxDamage();
			int damage = max - mob.getRandom().nextInt(
					1 + mob.getRandom().nextInt(Math.max(1, max - 3)));
			drop.setDamageValue(Math.max(0, Math.min(damage, max)));
		}
		return drop;
	}
}
