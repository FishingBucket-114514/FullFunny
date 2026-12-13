package full_funny.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentTarget;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/**
 * <b>「重锤」标签 + 超新星巨锤的「击杀效果引用」。</b>
 *
 * <h2>玩家要的规则</h2>
 * <ul>
 *   <li>重锤（原版 {@code minecraft:mace}）和超新星巨锤都算<b>重锤</b> —— 靠物品标签
 *       {@code full_funny:heavy_maces} 判定，以后再加别的重锤只要进标签即可；</li>
 *   <li>主手拿着<b>非</b>超新星巨锤的重锤（例如原版重锤）击杀生物时，<b>只要背包里有超新星巨锤</b>，
 *       这一次击杀就<b>借用</b>超新星巨锤的击杀效果（清场 / 爆炸粒子 / 狂热标记）；
 *       借用完，<b>所有</b>超新星巨锤一起进入冷却
 *       （{@code special_effect_reference_cooldown}，默认 60 刻）；</li>
 *   <li>主手直接拿超新星巨锤击杀 = 原逻辑，<b>不看冷却</b>（自己的效果自己随便用）；</li>
 *   <li>借用时用到的附魔 = 背包里<b>所有</b>超新星巨锤附魔的<b>并集</b>，同一附魔取<b>最高等级</b>。
 *       例：背包里有「风爆 III」和「风爆 II + 界限模糊」，这次击杀就按「风爆 III + 界限模糊」算。</li>
 * </ul>
 *
 * <h2>为什么冷却记在「物品类型」上</h2>
 * {@link net.minecraft.world.item.ItemCooldowns} 是按 {@link Item} 记的，不区分具体那一把
 * —— 正好就是玩家说的「超新星巨锤<b>集体</b>进入冷却」：一次 {@code addCooldown} 覆盖背包里
 * 所有超新星巨锤，快捷栏上每一把都会显示冷却扫光（服务端 {@code ServerItemCooldowns}
 * 会发 {@code ClientboundCooldownPacket}，客户端才有那个动画）。
 *
 * <p>冷却只用来<b>掐断引用</b>：{@link #borrow} 在冷却中返回 {@code null}。
 * 主手拿超新星巨锤本体的击杀路径根本不走这里，所以冷却不会影响「自己打」。
 */
public final class HeavyMaceReference {

	/** 重锤标签：{@code data/full_funny/tags/item/heavy_maces.json}。 */
	public static final TagKey<Item> HEAVY_MACES = TagKey.create(Registries.ITEM,
			// 26.1.2：ResourceLocation 整体改名 Identifier。
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "heavy_maces"));

	/** 一次借用得到的「合并附魔表」：附魔 → 背包里所有超新星巨锤上的最高等级。 */
	public record Merged(Map<Holder<Enchantment>, Integer> levels) {

		/** 这一项的等级；没有就是 0。 */
		public int level(Holder<Enchantment> enchantment) {
			Integer level = this.levels.get(enchantment);
			return level == null ? 0 : level;
		}
	}

	private HeavyMaceReference() {
	}

	/** 这件东西算不算重锤（含超新星巨锤）。标签在客户端也会同步，物品提示那边同样能用。 */
	public static boolean isHeavyMace(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.is(HEAVY_MACES);
	}

	/** 是不是超新星巨锤本体。 */
	public static boolean isSupernova(ItemStack stack) {
		return stack != null && !stack.isEmpty()
				&& stack.getItem() == FullFunnyModItems.SUPERNOVA_WARHAMMER.get();
	}

	/**
	 * 主手拿着「非超新星巨锤的重锤」时，尝试借一次超新星巨锤的击杀效果。
	 *
	 * @return 合并后的附魔表；<b>不能借</b>时返回 {@code null}，调用方应直接放弃这次击杀效果
	 *         （背包里没有超新星巨锤 / 正在冷却 / 不是玩家）
	 */
	@Nullable
	public static Merged borrow(ServerPlayer player) {
		return borrow(player, null);
	}

	/**
	 * 借一次超新星巨锤的击杀效果，并可把<b>击杀用的那把武器</b>（典型：狗叼的重盘）
	 * 的附魔一起并进附魔表 —— 玩家要求「附魔取决于两把武器上的所有附魔，每种取等级最高」。
	 *
	 * <p>关闭借用开关 / 冷却中 / 背包没有超新星巨锤时仍然返回 {@code null}，和
	 * {@link #borrow(ServerPlayer)} 完全同口径；{@code extraWeapon} 只是把并集的来源
	 * 多算一把，不改变「能不能借」的判定。传空栈（玩家自己用重锤击杀的老路径）时
	 * 与不带这个参数的重载逐字节等价。
	 */
	@Nullable
	public static Merged borrow(ServerPlayer player, @Nullable ItemStack extraWeapon) {
		if (player == null) {
			return null;
		}
		// ★ 借用攻击总开关（配置页「借用攻击」第一项）：关掉时掐断超新星巨锤的借用。
		//   主手拿超新星巨锤本体的击杀根本不走这个 borrow 方法，所以本体不受影响。
		if (!FullFunnyConfig.supernovaBorrowAttackEnabled()) {
			return null;
		}
		// 冷却中 = 不能借。冷却为 0 时永远不会进冷却，等于不限次。
		// 26.1.2：ItemCooldowns 的查询 / 设置都改成按 ItemStack（内部按"冷却组 id"记，
		// 默认就是物品 id，见 ItemCooldowns#getCooldownGroup），所以传一个该物品的栈即可，
		// 仍然是"整类超新星巨锤一起冷却"。
		if (player.getCooldowns().isOnCooldown(supernovaStack())) {
			return null;
		}
		List<ItemStack> sources = supernovas(player);
		if (sources.isEmpty()) {
			return null;
		}
		// ★ 驯服的狗用重盘击杀：把那枚重盘也并进附魔表，和背包里所有超新星巨锤一起
		//   按「同一附魔取最高等级」合并。sources 是 supernovas() 新建的 ArrayList，
		//   这里 append 不会动到玩家背包里任何一格。
		if (extraWeapon != null && !extraWeapon.isEmpty()) {
			sources.add(extraWeapon);
		}
		return merge(sources);
	}

	/**
	 * 借用成功之后调用：把<b>所有</b>超新星巨锤压进冷却（按物品类型记，一次覆盖全部）。
	 *
	 * <p>配置为 0 时什么都不做 —— 玩家要的「0 = 不冷却」。
	 */
	public static void startCooldown(ServerPlayer player) {
		if (player == null) {
			return;
		}
		int ticks = FullFunnyConfig.specialEffectReferenceCooldownTicks();
		if (ticks > 0) {
			player.getCooldowns().addCooldown(supernovaStack(), ticks);
		}
	}

	/**
	 * 「超新星巨锤」的样板物品栈，只用来查 / 设置这一类物品的冷却。
	 *
	 * <p>26.1.2 的 {@code ItemCooldowns} 以冷却组 id（默认 = 物品 id）为键，
	 * 所以随便造一个该物品的空栈就能命中整类物品的冷却，和 1.21.1 按 {@code Item} 记完全等价。
	 */
	private static ItemStack supernovaStack() {
		return new ItemStack(FullFunnyModItems.SUPERNOVA_WARHAMMER.get());
	}

	/**
	 * 背包（主背包 + 副手）里所有的超新星巨锤；不含护甲槽与容器内的。
	 *
	 * <p>26.1.2：{@code Inventory#items / #offhand} 都变成 private 了 ——
	 * {@code items} 现在只有 36 个主背包槽，用 {@code getNonEquipmentItems()} 读；
	 * 副手是独立的装备槽（{@code Inventory#SLOT_OFFHAND}），用 {@code player.getOffhandItem()} 读。
	 */
	private static List<ItemStack> supernovas(ServerPlayer player) {
		List<ItemStack> found = new ArrayList<>();
		collect(found, player.getInventory().getNonEquipmentItems());
		collect(found, List.of(player.getOffhandItem()));
		return found;
	}

	private static void collect(List<ItemStack> out, List<ItemStack> slots) {
		for (ItemStack stack : slots) {
			if (isSupernova(stack)) {
				out.add(stack);
			}
		}
	}

	/**
	 * 把若干把超新星巨锤的附魔合成一张「并集表」，同一附魔取最高等级。
	 *
	 * <p>{@link EnchantmentHelper#getEnchantmentsForCrafting(ItemStack)} 在 1.21 里就是
	 * 「这把物品身上真实带有的附魔」（含创造模式 / 指令强加的），比逐项
	 * {@code getEnchantmentLevel(holder)} 更适合做并集 —— 后者要先知道查哪个附魔。
	 */
	private static Merged merge(List<ItemStack> stacks) {
		Map<Holder<Enchantment>, Integer> levels = new HashMap<>();
		for (ItemStack stack : stacks) {
			ItemEnchantments enchantments = EnchantmentHelper.getEnchantmentsForCrafting(stack);
			if (enchantments.isEmpty()) {
				continue;
			}
			for (Holder<Enchantment> enchantment : enchantments.keySet()) {
				int level = enchantments.getLevel(enchantment);
				levels.merge(enchantment, level, Math::max);
			}
		}
		return new Merged(Collections.unmodifiableMap(levels));
	}

	// ==================================================================
	// 借用附魔的 post-attack 补发（风爆等「命中后效果」）
	// ==================================================================

	/**
	 * <b>为什么需要「存单 / 取单」两步走，而不是在死亡事件里直接放效果。</b>
	 *
	 * <p>死亡事件（{@code LivingDeathEvent}）在 {@code target.hurt()} <b>内部</b>触发，此时
	 * 原版这次攻击的后续流程还没跑完，顺序是：
	 * <ol>
	 *   <li>{@code target.hurt()} —— 死者在里面死亡，<b>死亡事件在这里触发</b>；</li>
	 *   <li>{@code MaceItem#hurtEnemy} —— 把攻击者的 Y 速度清成 0.01（准备落地）、
	 *       设置「这次摔落免伤」；</li>
	 *   <li>{@code EnchantmentHelper#doPostAttackEffects} —— <b>原版风爆在这里结算</b>
	 *       （此时 {@code fallDistance} 还没被重置，风爆的「摔落 ≥ 1.5」条件仍成立）；</li>
	 *   <li>{@code MaceItem#postHurtEnemy} —— 重置 {@code fallDistance}。</li>
	 * </ol>
	 * 如果在第 1 步就把借来的风爆放出去，玩家刚被弹起就会被第 2 步的清零动作按回地上
	 * —— 弹不起来。所以死亡事件里只「存单」，由 mixin 挂在第 3 步原版结算点之后「取单」补发。
	 */
	private static final Map<UUID, PendingPostAttack> PENDING_POST_ATTACK = new HashMap<>();

	/** 一次借用击杀的待补发记录：死者实体（用于核对）+ 合并附魔表。 */
	private record PendingPostAttack(Entity victim, Merged merged) {
	}

	/**
	 * 死亡事件里调用：记录「这次借用击杀还欠一次 post-attack 效果」。
	 * 攻击管线马上（同 tick、同一攻击）就会走到取单的 mixin。
	 */
	public static void stashPostAttack(ServerPlayer player, Entity victim, Merged merged) {
		PENDING_POST_ATTACK.put(player.getUUID(), new PendingPostAttack(victim, merged));
	}

	/**
	 * <b>只能由 {@code EnchantmentHelperPostAttackMixin} 调用</b>（原版
	 * {@code doPostAttackEffectsWithItemSource} 的尾部）。
	 *
	 * <p>核对条件：存单存在 / 死者就是这次的受害者 / 死者确实死了。任何一条不满足都不动存单 ——
	 * 特别注意 {@code Player.attack} 的横扫分支会对<b>横扫波及的其它生物</b>也各调一次
	 * post-attack，受害者不是存单里那只时不能把存单清掉（真正的主目标还在后面）。
	 *
	 * <p>补发时逐个附魔比较「借来的等级」和「手里重锤自己的等级」：手里的更高或相同就跳过
	 * （原版已经按手里那把结算过了），只有借来的<b>更高</b>才按高等级补一次。
	 * 例：手拿无附魔重锤、背包里有风爆 III 超新星巨锤 ⇒ 这次击杀按风爆 III 放一次风爆。
	 */
	public static void applyStashedPostAttackIfKilled(ServerPlayer player, Entity victim,
			DamageSource damageSource, @Nullable ItemStack heldWeapon) {
		PendingPostAttack pending = PENDING_POST_ATTACK.get(player.getUUID());
		if (pending == null || pending.victim() != victim
				|| !(victim instanceof net.minecraft.world.entity.LivingEntity dying) || !dying.isDeadOrDying()) {
			return;
		}
		PENDING_POST_ATTACK.remove(player.getUUID());
		// 26.1.2：ServerPlayer#serverLevel() 被删，ServerPlayer#level() 的返回类型已经是 ServerLevel。
		ServerLevel level = player.level();
		ItemStack weapon = heldWeapon != null && !heldWeapon.isEmpty() ? heldWeapon : player.getMainHandItem();
		EnchantedItemInUse item = new EnchantedItemInUse(weapon, EquipmentSlot.MAINHAND, player);
		for (Map.Entry<Holder<Enchantment>, Integer> entry : pending.merged().levels().entrySet()) {
			Holder<Enchantment> enchantment = entry.getKey();
			int borrowedLevel = entry.getValue();
			if (borrowedLevel <= weapon.getEnchantmentLevel(enchantment)) {
				continue;
			}
			// 只补 ATTACKER 侧的效果（风爆就是它）；VICTIM 侧原版会从受害者装备里自己结算。
			enchantment.value().doPostAttack(level, borrowedLevel, item, EnchantmentTarget.ATTACKER,
					victim, damageSource);
		}
	}
}
