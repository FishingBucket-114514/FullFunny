package full_funny.entity;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

import full_funny.FullFunnyMod;
import full_funny.item.SupernovaWarhammerItem;

/**
 * <b>改装物（原话「镶嵌物」，本单改名）</b>—— 发射器容器里<b>除弹药槽以外的两个槽</b>（槽位 2、3）
 * 放进去的物品会给发射器加<b>特性</b>。本类把「这两个槽里到底有什么、合起来是什么效果」读成一个
 * {@link Snapshot}，开火 / 耐久磨损 / 末影珍珠传送都只读这一个快照，别处不再各自扫容器。
 *
 * <h2>玩家原话</h2>
 * <blockquote>
 *   「首先 弓、弩会修改发射器发射初速度和伤害 取决于最大蓄力伤害 支持附魔
 *    无限附魔会让GUI内所有物品不会消耗 耐久附魔支持所有有耐久值属性的物品
 *    如果那个物品有耐久 那么它们的耐久等级计算为相乘
 *    力量 冲击 多重射击等弓弩附魔同理
 *    其中风弹会在旋风发射器转换为普通发射器前检查 如果有 那么不会消失 损失一个物品 然后风量恢复至100%
 *    末影珍珠 在玩家距离跟随状态的旋风发射器超过22.5格时 会传送至玩家位置 同时消耗一个物品」
 * </blockquote>
 * 玩家随后补的两条裁定：
 * <ul>
 *   <li>「除了弹药槽以外的所有槽位都有效果」⇒ 特性的<b>来源</b>永远是槽位 2、3
 *       （{@link WhirlwindLauncherEntity#EXTRA_INDEX_START} 起的 {@code EXTRA_COUNT} 格），
 *       弹药槽只是被<b>作用</b>的对象（例如「无限」让弹药也不消耗）；</li>
 *   <li>「两个改装槽的耐久等级相乘」⇒ {@link Snapshot#unbreakingLevel()} 是<b>各槽等级之积</b>
 *       （两个耐久 III ⇒ 9 级；只有一个 ⇒ 就是它自己；一个都没有 ⇒ 0 = 不保护）。</li>
 * </ul>
 *
 * <h2>数值全部对齐原版（1.21.1 源码逐条核对过）</h2>
 * <table border="1">
 *   <caption>附表</caption>
 *   <tr><th>附魔</th><th>原版数据</th><th>本类怎么用</th></tr>
 *   <tr><td>力量</td><td>{@code AddValue(perLevel(0.5))}</td>
 *       <td>{@link #POWER_DAMAGE_PER_LEVEL}：每级 +0.5 直接加到箭的 baseDamage</td></tr>
 *   <tr><td>锋利</td><td>{@code AddValue(perLevel(1.0, 0.5))}</td>
 *       <td>{@code 0.5 + 0.5×等级}（等级 1 = +1.0）</td></tr>
 *   <tr><td>亡灵杀手/节肢杀手/穿刺</td><td>{@code AddValue(perLevel(2.5))} + 目标类型标签</td>
 *       <td>命中那一刻按 {@code EntityTypeTags.SENSITIVE_TO_*} 结算</td></tr>
 *   <tr><td>冲击/击退</td><td>{@code AddValue(perLevel(1.0))}</td>
 *       <td>命中时按原版 {@code doKnockback} 的公式推一把</td></tr>
 *   <tr><td>火矢</td><td>{@code Ignite(100 刻)}</td><td>出膛即点燃 100 刻（命中即点燃 5 秒）</td></tr>
 *   <tr><td>火焰附加</td><td>{@code Ignite(perLevel(4.0) 秒)}</td><td>4×等级 秒</td></tr>
 *   <tr><td>多重射击</td><td>{@code PROJECTILE_COUNT +2/级}、{@code PROJECTILE_SPREAD +10°/级}</td>
 *       <td>1 级 = 3 发、±10° 锥形散布（原版数值）</td></tr>
 *   <tr><td>穿透</td><td>{@code PROJECTILE_PIERCING +1/级}</td><td>写进箭的 {@code PierceLevel}</td></tr>
 *   <tr><td>快速装填</td><td>{@code CROSSBOW_CHARGE_TIME -0.25 秒/级}（= -5 刻）</td>
 *       <td>红石蓄力刻数 {@code 8 - 5×等级}（不低于 1）</td></tr>
 *   <tr><td>无限</td><td>{@code AMMO_USE → 0}</td>
 *       <td>GUI 内<b>所有</b>物品都不消耗（弹药不扣、耐久不掉）</td></tr>
 *   <tr><td>耐久</td><td>{@code RemoveBinomial(等级/(等级+1))}</td>
 *       <td>免掉耐久的概率 = 等级/(等级+1)，等级取<b>两槽相乘</b></td></tr>
 *   <tr><td>经验修补</td><td>{@code REPAIR_WITH_XP ×2}</td>
 *       <td>每次发射消耗主人 1 个经验等级，把这一轮掉的耐久修回 2 点/件</td></tr>
 *   <tr><td>引雷</td><td>雷暴 + 命中时落雷</td><td>雷暴天气命中生物时落雷</td></tr>
 * </table>
 *
 * <p><b>弓 / 弩</b>：原版满蓄力的初速度就是 {@code 3.0}（{@code BowItem: f × 3.0F}）
 * 与 {@code 3.15}（{@code CrossbowItem.ARROW_POWER}），玩家裁定「直接用弓弩自己的原版数值」，
 * 所以有弓弩时发射初速度就换成这两个数（没有时保持本模组原来的 1.76）。
 * 伤害不需要额外写：原版箭的伤害就是 {@code ceil(速度 × baseDamage)}（{@code baseDamage} 默认 2.0），
 * 速度 3.0 ⇒ 6 点，正是「最大蓄力伤害」。
 *
 * <h2>不支持的附魔</h2>
 * 只有「对<b>射出去的那个东西本身</b>有意义的附魔」才认，与本机制无关的一律忽略：
 * <ul>
 *   <li>{@code 忠诚}（原版三叉戟专属：扔出去自己飞回来）—— 原版的箭本来也没有这个行为，
 *       硬做就要改写「推进结束」那条核心路径，收益不值风险，所以<b>不生效也不写日志</b>；</li>
 *   <li>{@code 激流 / 深海探索者 / 水下呼吸}等只在「手持 / 穿戴 / 水里」才有意义的附魔；</li>
 *   <li>{@code 保护 / 效率 / 时运 / 精准采集}等与射击无关的附魔。</li>
 * </ul>
 * 附魔书放在改装槽里也认（原版 {@code getEnchantmentsForCrafting} 会去读 {@code STORED_ENCHANTMENTS}）。
 */
public final class WhirlwindLauncherExtras {

	private WhirlwindLauncherExtras() {
	}

	// ------------------------------------------------------------------
	// 数值（全部对齐原版，见类注释的表）
	// ------------------------------------------------------------------

	/** 弓满蓄力时的原版初速度（{@code BowItem#releaseUsing}：{@code f(满) = 1.0} → {@code f × 3.0F}）。 */
	public static final double BOW_SPEED = 3.0D;

	/** 弩射箭的原版初速度（{@code CrossbowItem.ARROW_POWER}）。 */
	public static final double CROSSBOW_SPEED = 3.15D;

	/** 多重射击每级增加的弹数（原版 {@code PROJECTILE_COUNT: AddValue(perLevel(2.0))}）。 */
	public static final int MULTISHOT_EXTRA_PER_LEVEL = 2;

	/** 多重射击每级的散布角（原版 {@code PROJECTILE_SPREAD: AddValue(perLevel(10.0))}，单位：度）。 */
	public static final double MULTISHOT_SPREAD_PER_LEVEL = 10.0D;

	/** 快速装填每级缩短的蓄力刻数（原版 {@code CROSSBOW_CHARGE_TIME: -0.25 秒/级} = -5 刻/级）。 */
	public static final int QUICK_CHARGE_TICKS_PER_LEVEL = 5;

	/** 蓄力刻数下限：再快也得等 1 刻，免得「同一刻开火两次」。 */
	public static final int MIN_CHARGE_TICKS = 1;

	/** 末影珍珠：玩家离「跟随中」的发射器超过这么多格 ⇒ 发射器传送到玩家身边（玩家原话 22.5）。 */
	public static final double ENDER_PEARL_RANGE = 22.5D;

	/** {@link #ENDER_PEARL_RANGE} 的平方（每刻比较用，省一次开方）。 */
	public static final double ENDER_PEARL_RANGE_SQR = ENDER_PEARL_RANGE * ENDER_PEARL_RANGE;

	/** 经验修补：1 个经验等级修回多少点耐久（原版 {@code REPAIR_WITH_XP ×2}）。 */
	public static final int MENDING_REPAIR_PER_XP = 2;

	/** 火矢：点燃刻数（原版 {@code Ignite(100)} = 5 秒）。 */
	public static final int FLAME_FIRE_TICKS = 100;

	/** 火焰附加：每级点燃秒数 × 20（原版 {@code Ignite(perLevel(4.0) 秒)}）。 */
	public static final int FIRE_ASPECT_TICKS_PER_LEVEL = 80;

	/** 原版箭的基础伤害（{@code AbstractArrow.baseDamage} 的默认值）。 */
	public static final double ARROW_BASE_DAMAGE = 2.0D;

	/** 力量：每级加到箭基础伤害上的值（原版 {@code AddValue(perLevel(0.5))}）。 */
	public static final double POWER_DAMAGE_PER_LEVEL = 0.5D;

	/** 锋利：等级 1 的基础加成（原版 {@code AddValue(perLevel(1.0, 0.5))} 的 base）。 */
	public static final double SHARPNESS_BASE_DAMAGE = 0.5D;

	/** 锋利：每级再加的伤害。 */
	public static final double SHARPNESS_DAMAGE_PER_LEVEL = 0.5D;

	/** 亡灵杀手 / 节肢杀手 / 穿刺：每级对「目标类型标签」内生物加的伤害。 */
	public static final double SLAYER_DAMAGE_PER_LEVEL = 2.5D;

	/** 「界限模糊」附魔；存放在改装槽的超新星巨锤上时，传给发射出去的弹射物。 */
	private static final ResourceKey<Enchantment> BLURRY_BOUNDARIES = ResourceKey.create(
			Registries.ENCHANTMENT, Identifier.parse("full_funny:blurry_boundaries"));

	// ---- 发射数据里、留给「命中那一刻」结算的键（见 {@link #applyImpact}）----

	/** 击退总等级（冲击 + 击退）。 */
	public static final String KEY_KNOCKBACK = "ExtraKnockback";
	/** 亡灵杀手等级。 */
	public static final String KEY_SMITE = "ExtraSmite";
	/** 节肢杀手等级。 */
	public static final String KEY_BANE = "ExtraBane";
	/** 穿刺等级。 */
	public static final String KEY_IMPALING = "ExtraImpaling";
	/** 引雷等级（有就落雷）。 */
	public static final String KEY_CHANNELING = "ExtraChanneling";
	/** 火焰附加「命中时点燃多少秒」（原版 {@code Ignite(perLevel(4.0) 秒)}；火矢那 5 秒走的是箭自身的着火）。 */
	public static final String KEY_FIRE_SECONDS = "ExtraFireSeconds";

	// ------------------------------------------------------------------
	// 读快照
	// ------------------------------------------------------------------

	/** 读一台发射器的改装槽（每次开火读一次就够，别在循环里反复读）。 */
	public static Snapshot read(WhirlwindLauncherEntity launcher) {
		return read(launcher.getAmmoContainer());
	}

	/**
	 * 扫描容器里的<b>两个改装槽</b>，把「有哪些物品、它们合起来给什么效果」读成快照。
	 *
	 * <p>多条同类附魔取<b>最大等级</b>（例如槽 1 放力量 V 的弓、槽 2 放冲击 II 的弓 ⇒ 两个效果都有）；
	 * 耐久是唯一的例外，按玩家裁定<b>相乘</b>（见 {@link Snapshot#unbreakingLevel()}）。
	 */
	public static Snapshot read(Container container) {
		ItemStack bow = ItemStack.EMPTY;
		ItemStack crossbow = ItemStack.EMPTY;
		int power = 0;
		int punch = 0;
		int flame = 0;
		int fireAspect = 0;
		int infinity = 0;
		int unbreaking = 1;
		boolean sawUnbreaking = false;
		int quickCharge = 0;
		int multishot = 0;
		int piercing = 0;
		int sharpness = 0;
		int smite = 0;
		int bane = 0;
		int impaling = 0;
		int knockback = 0;
		int channeling = 0;
		int mending = 0;
		int blurryLevel = 0;
		boolean flintAndSteel = false;
		ItemStack supernovaHammer = ItemStack.EMPTY;

		for (int i = 0; i < WhirlwindLauncherEntity.EXTRA_COUNT; i++) {
			ItemStack stack = container.getItem(WhirlwindLauncherEntity.EXTRA_INDEX_START + i);
			if (stack.isEmpty()) {
				continue;
			}
			// ★ 本轮新增：打火石不是附魔物品，必须在「没有附魔就 continue」之前识别。
			//   只要任意一个改装槽里有打火石，这一发弹药就会带火（见 WhirlwindLauncherFiring）。
			if (stack.is(Items.FLINT_AND_STEEL)) {
				flintAndSteel = true;
			}
			if (supernovaHammer.isEmpty() && stack.getItem() instanceof SupernovaWarhammerItem) {
				supernovaHammer = stack.copy();
			}
			if (bow.isEmpty() && stack.getItem() instanceof BowItem) {
				bow = stack;
			}
			if (crossbow.isEmpty() && stack.getItem() instanceof CrossbowItem) {
				crossbow = stack;
			}
			// 附魔书也算（getEnchantmentsForCrafting 会去读 STORED_ENCHANTMENTS）——
			// 玩家要「尽可能支持更多附魔」，摆在槽里的附魔书按同一套规则生效。
			ItemEnchantments enchants = EnchantmentHelper.getEnchantmentsForCrafting(stack);
			if (enchants.isEmpty()) {
				continue;
			}
			for (Holder<Enchantment> holder : enchants.keySet()) {
				int level = enchants.getLevel(holder);
				ResourceKey<Enchantment> key = holder.unwrapKey().orElse(null);
				if (key == null || level <= 0) {
					continue;
				}
				if (key.equals(Enchantments.POWER)) {
					power = Math.max(power, level);
				} else if (key.equals(Enchantments.PUNCH)) {
					punch = Math.max(punch, level);
				} else if (key.equals(Enchantments.FLAME)) {
					flame = Math.max(flame, level);
				} else if (key.equals(Enchantments.FIRE_ASPECT)) {
					fireAspect = Math.max(fireAspect, level);
				} else if (key.equals(Enchantments.INFINITY)) {
					infinity = Math.max(infinity, level);
				} else if (key.equals(Enchantments.UNBREAKING)) {
					// ★ 玩家裁定：两个改装槽的耐久等级「相乘」。
					unbreaking *= level;
					sawUnbreaking = true;
				} else if (key.equals(Enchantments.QUICK_CHARGE)) {
					quickCharge = Math.max(quickCharge, level);
				} else if (key.equals(Enchantments.MULTISHOT)) {
					multishot = Math.max(multishot, level);
				} else if (key.equals(Enchantments.PIERCING)) {
					piercing = Math.max(piercing, level);
				} else if (key.equals(Enchantments.SHARPNESS)) {
					sharpness = Math.max(sharpness, level);
				} else if (key.equals(Enchantments.SMITE)) {
					smite = Math.max(smite, level);
				} else if (key.equals(Enchantments.BANE_OF_ARTHROPODS)) {
					bane = Math.max(bane, level);
				} else if (key.equals(Enchantments.IMPALING)) {
					impaling = Math.max(impaling, level);
				} else if (key.equals(Enchantments.KNOCKBACK)) {
					knockback = Math.max(knockback, level);
				} else if (key.equals(Enchantments.CHANNELING)) {
					channeling = Math.max(channeling, level);
				} else if (key.equals(Enchantments.MENDING)) {
					mending = Math.max(mending, level);
				} else if (key.equals(BLURRY_BOUNDARIES)) {
					blurryLevel = Math.max(blurryLevel, level);
				}
			}
		}
		// 一个耐久都没有 ⇒ 0（= 完全不保护）；有就取乘积（见类注释）。
		if (!sawUnbreaking) {
			unbreaking = 0;
		}
		// 弓弩两个都摆时优先认弩（原版初速度更高，玩家裁定「用弓弩自己的原版数值」）。
		ItemStack ranged = crossbow.isEmpty() ? bow : crossbow;
		return new Snapshot(ranged, !crossbow.isEmpty(), power, punch, flame, fireAspect, infinity,
				unbreaking, quickCharge, multishot, piercing, sharpness, smite, bane, impaling,
				knockback, channeling, mending, flintAndSteel, supernovaHammer, blurryLevel);
	}

	/**
	 * 在<b>改装槽</b>（除弹药槽以外的所有槽）里找第一个 {@code item}，返回容器下标；找不到返回 {@code -1}。
	 */
	public static int findExtraItem(Container container, Item item) {
		for (int i = 0; i < WhirlwindLauncherEntity.EXTRA_COUNT; i++) {
			int slot = WhirlwindLauncherEntity.EXTRA_INDEX_START + i;
			ItemStack stack = container.getItem(slot);
			if (!stack.isEmpty() && stack.is(item)) {
				return slot;
			}
		}
		return -1;
	}

	/** 把 {@code v} 绕竖直轴转 {@code degrees} 度（多重射击的锥形散布用；长度不变）。 */
	public static Vec3 rotateAroundY(Vec3 v, double degrees) {
		double radians = Math.toRadians(degrees);
		double cos = Math.cos(radians);
		double sin = Math.sin(radians);
		return new Vec3(v.x * cos + v.z * sin, v.y, -v.x * sin + v.z * cos);
	}

	// ------------------------------------------------------------------
	// 快照
	// ------------------------------------------------------------------

	/**
	 * 某一刻「两个改装槽合起来」的全部效果。不可变，可以随便传给别的方法用。
	 *
	 * @param rangedWeapon 槽里的弓 / 弩（{@code EMPTY} = 没有）
	 * @param crossbow     {@link #rangedWeapon} 是不是弩（决定初速度取 3.15 还是 3.0）
	 */
	public record Snapshot(ItemStack rangedWeapon, boolean crossbow, int power, int punch, int flame,
			int fireAspect, int infinity, int unbreaking, int quickCharge, int multishot, int piercing,
			int sharpness, int smite, int bane, int impaling, int knockback, int channeling,
			int mending, boolean flintAndSteel, ItemStack supernovaHammer, int blurryLevel) {

		/** 有没有弓 / 弩当改装物。 */
		public boolean hasRangedWeapon() {
			return !this.rangedWeapon.isEmpty();
		}

		/**
		 * 发射初速度：有弓弩就用弓弩的原版数值（玩家裁定），没有就用 {@code fallback}
		 * （正常是 {@code WhirlwindLauncherFiring.BASE_SPEED = 1.76}）。
		 */
		public double speed(double fallback) {
			if (!this.hasRangedWeapon()) {
				return fallback;
			}
			return this.crossbow ? CROSSBOW_SPEED : BOW_SPEED;
		}

		/** 一次发射几发弹射物（原版多重射击 1 级 = 3 发：1 + 2）。 */
		public int projectileCount() {
			return 1 + MULTISHOT_EXTRA_PER_LEVEL * this.multishot;
		}

		/** 多发时两发之间的夹角（度）；单发时无意义。 */
		public double spreadDegrees() {
			return MULTISHOT_SPREAD_PER_LEVEL * this.multishot;
		}

		/** 红石蓄力要缩短多少刻（快速装填）。 */
		public int chargeTicksReduction() {
			return QUICK_CHARGE_TICKS_PER_LEVEL * this.quickCharge;
		}

		/** 改装槽里有超新星巨锤：本次发射的弹射物击杀时按巨锤击杀逻辑清理复制体。 */
		public boolean hasSupernovaHammer() {
			return !this.supernovaHammer.isEmpty();
		}

		/** 超新星巨锤上的界限模糊等级（0 = 没有）。 */
		public int blurryLevel() {
			return this.blurryLevel;
		}

		/** 无限：GUI 内所有物品都不消耗（弹药不扣、耐久不掉）。 */
		public boolean infinite() {
			return this.infinity > 0;
		}

		/** 生效的耐久等级（两个改装槽相乘；0 = 一个耐久附魔都没有，不保护）。 */
		public int unbreakingLevel() {
			return this.unbreaking;
		}

		/**
		 * 箭的基础伤害。
		 *
		 * <p>原版箭的最终伤害是 {@code ceil(速度 × baseDamage)}（见 {@code AbstractArrow#onHitEntity}），
		 * 所以这里只改 {@code baseDamage}：力量每级 +0.5、锋利 {@code 0.5 + 0.5×等级}。
		 * 亡灵杀手 / 节肢杀手 / 穿刺要看目标类型，留给命中那一刻（见 {@link #applyImpact}）。
		 */
		public double arrowDamage() {
			double damage = ARROW_BASE_DAMAGE + POWER_DAMAGE_PER_LEVEL * this.power;
			if (this.sharpness > 0) {
				damage += SHARPNESS_BASE_DAMAGE + SHARPNESS_DAMAGE_PER_LEVEL * this.sharpness;
			}
			return damage;
		}

		/** 出膛后点燃多少刻（火矢优先于火焰附加，都是「命中即点燃」）。 */
		public int fireTicks() {
			if (this.flame > 0) {
				return FLAME_FIRE_TICKS;
			}
			return this.fireAspect * FIRE_ASPECT_TICKS_PER_LEVEL;
		}

		/** 命中时要推的击退等级（冲击 + 击退）。 */
		public int knockbackPower() {
			return this.punch + this.knockback;
		}

		/** 命中时要给目标点燃多少秒（火焰附加：4 秒/级；没有就是 0）。 */
		public int fireSeconds() {
			return this.fireAspect * (FIRE_ASPECT_TICKS_PER_LEVEL / 20);
		}

		/** 有没有任何「命中那一刻」才结算的效果（决定要不要往发射数据里写那几个键）。 */
		public boolean hasImpactEffects() {
			return this.knockbackPower() > 0 || this.smite > 0 || this.bane > 0 || this.impaling > 0
					|| this.channeling > 0 || this.fireSeconds() > 0;
		}

		/** 把「命中那一刻」要用的等级写进发射数据（见 {@link #applyImpact}）。 */
		public void writeLaunchData(CompoundTag launch) {
			if (this.knockbackPower() > 0) {
				launch.putInt(KEY_KNOCKBACK, this.knockbackPower());
			}
			if (this.smite > 0) {
				launch.putInt(KEY_SMITE, this.smite);
			}
			if (this.bane > 0) {
				launch.putInt(KEY_BANE, this.bane);
			}
			if (this.impaling > 0) {
				launch.putInt(KEY_IMPALING, this.impaling);
			}
			if (this.channeling > 0) {
				launch.putInt(KEY_CHANNELING, this.channeling);
			}
			if (this.fireSeconds() > 0) {
				launch.putInt(KEY_FIRE_SECONDS, this.fireSeconds());
			}
		}

		/** 出膛时把这些效果写到弹射物上（只有箭才吃得到，见方法体）。 */
		public void applyTo(Entity projectile, Level level) {
			if (!(projectile instanceof AbstractArrow arrow)) {
				// 雪球 / 药水 / 风弹 / 掉落物都没有「基础伤害」「穿透」「点燃」这些概念：
				// 它们只吃「初速度」（那一条在 fire() 里写 deltaMovement，与实体类型无关）。
				return;
			}
			// 26.1.2：AbstractArrow#getBaseDamage() 已移除（baseDamage 字段私有、只留 setter），
			// 所以这里直接写入同一个值 —— 结果与原来「不同才写」完全一致。
			arrow.setBaseDamage(this.arrowDamage());
			int fire = this.fireTicks();
			if (fire > 0) {
				arrow.setRemainingFireTicks(fire);
			}
			if (this.piercing > 0) {
				applyPiercing(arrow, this.piercing);
			}
		}

		/** 日志用的一行摘要（只在真的开火时打一行）。 */
		public String describe() {
			StringBuilder out = new StringBuilder();
			if (this.hasRangedWeapon()) {
				out.append(this.crossbow ? "弩" : "弓").append(' ');
			}
			appendIf(out, "力量", this.power);
			appendIf(out, "冲击", this.punch);
			appendIf(out, "火矢", this.flame);
			appendIf(out, "火焰附加", this.fireAspect);
			appendIf(out, "无限", this.infinity);
			appendIf(out, "耐久", this.unbreaking);
			appendIf(out, "快速装填", this.quickCharge);
			appendIf(out, "多重射击", this.multishot);
			appendIf(out, "穿透", this.piercing);
			appendIf(out, "锋利", this.sharpness);
			appendIf(out, "亡灵杀手", this.smite);
			appendIf(out, "节肢杀手", this.bane);
			appendIf(out, "穿刺", this.impaling);
			appendIf(out, "击退", this.knockback);
			appendIf(out, "引雷", this.channeling);
			appendIf(out, "经验修补", this.mending);
			if (this.hasSupernovaHammer()) {
				out.append("超新星巨锤 ");
				appendIf(out, "界限模糊", this.blurryLevel);
			}
			if (this.flintAndSteel) {
				out.append("打火石 ");
			}
			return out.isEmpty() ? "无" : out.toString().trim();
		}

		private static void appendIf(StringBuilder out, String name, int level) {
			if (level > 0) {
				out.append(name).append(level).append(' ');
			}
		}
	}

	/**
	 * 给箭设穿透等级。
	 *
	 * <h3>为什么要绕一圈 NBT</h3>
	 * {@code AbstractArrow#setPierceLevel(byte)} 是 <b>private</b>，外部没有写入口
	 * （1.21.1 的 {@code setPierceLevel} 只在「带武器构造」时被调用）。所以这里
	 * 「先把箭自己存一遍、改掉 {@code PierceLevel}、再读回来」—— 存回来的标签里
	 * 位置 / 速度 / 拾取物 / 其它一切都在，等于原样带回，只多了穿透等级。
	 */
	private static void applyPiercing(AbstractArrow arrow, int level) {
		// 26.1.2：实体的存档读写从 CompoundTag 改成 ValueOutput / ValueInput，
		// TagValueOutput / TagValueInput 就是「以 CompoundTag 为底」的那一套实现，
		// 所以下面依旧是同一件事：先把箭自己存一遍、改掉 PierceLevel、再读回来。
		ProblemReporter reporter = ProblemReporter.DISCARDING;
		TagValueOutput output = TagValueOutput.createWithContext(reporter, arrow.registryAccess());
		arrow.saveWithoutId(output);
		CompoundTag tag = output.buildResult();
		tag.putByte("PierceLevel", (byte) Math.min(level, Byte.MAX_VALUE));
		arrow.load(TagValueInput.create(reporter, arrow.registryAccess(), tag));
	}

	// ------------------------------------------------------------------
	// 耐久磨损（开火成功之后调一次）
	// ------------------------------------------------------------------

	/**
	 * 开一枪之后给 GUI 里<b>所有带耐久的物品</b>扣 1 点耐久（原版工具那套规则）。
	 *
	 * <p>规则（全部是玩家原话 + 原版数值）：
	 * <ol>
	 *   <li><b>无限</b>在改装槽里 ⇒ 直接返回：GUI 内所有物品都不消耗；</li>
	 *   <li>每件物品<b>真的掉耐久的概率 = 1/(耐久等级+1)</b>（原版非盔甲耐久 = RemoveBinomial(等级/(等级+1))，
	 *       这里等效成「先掷骰，免掉就跳过」）。耐久等级是<b>两个改装槽相乘</b>（玩家裁定）；</li>
	 *   <li>耐久掉到上限 ⇒ 那一件（整摞里 1 个）碎掉，播原版 {@code ITEM_BREAK}；</li>
	 *   <li><b>经验修补</b>在改装槽里：主人还有经验等级 ⇒ 每次发射消耗 1 级，把这一轮掉掉的耐久
	 *       每件修回 {@link #MENDING_REPAIR_PER_XP} 点（原版 REPAIR_WITH_XP ×2）。</li>
	 * </ol>
	 */
	public static void wear(ServerLevel level, WhirlwindLauncherEntity launcher, Snapshot extras) {
		if (extras.infinite()) {
			return;
		}
		Container container = launcher.getAmmoContainer();
		int unbreaking = extras.unbreakingLevel();
		List<ItemStack> worn = new ArrayList<>();
		boolean changed = false;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty() || !stack.isDamageableItem()) {
				continue;
			}
			// 26.1.2：Level#random 字段私有化，改用 getRandom()
			if (unbreaking > 0 && level.getRandom().nextInt(unbreaking + 1) != 0) {
				continue; // 免掉这一次（概率 = 等级/(等级+1)）
			}
			int next = stack.getDamageValue() + 1;
			if (next >= stack.getMaxDamage()) {
				stack.shrink(1);
				if (stack.isEmpty()) {
					container.setItem(slot, ItemStack.EMPTY);
				}
				level.playSound(null, launcher.getX(), launcher.getY(), launcher.getZ(),
						SoundEvents.ITEM_BREAK, SoundSource.NEUTRAL, 0.8F, 1.0F);
			} else {
				stack.setDamageValue(next);
				worn.add(stack);
			}
			changed = true;
		}
		if (extras.mending() > 0 && !worn.isEmpty()
				&& launcher.getOwner() instanceof ServerPlayer owner && owner.experienceLevel > 0) {
			owner.giveExperienceLevels(-1);
			for (ItemStack stack : worn) {
				stack.setDamageValue(Math.max(0, stack.getDamageValue() - MENDING_REPAIR_PER_XP));
			}
		}
		if (changed) {
			container.setChanged();
		}
	}

	// ------------------------------------------------------------------
	// 命中那一刻才结算的效果（击退 / 特攻 / 引雷）
	// ------------------------------------------------------------------

	/**
	 * 弹射物<b>命中生物</b>时结算改装物带来的效果。调用点在
	 * {@code WhirlwindLauncherFiring#onProjectileImpact}（{@code ProjectileImpactEvent}）。
	 *
	 * <p>为什么放在命中事件里而不是出膛时：击退、亡灵杀手 / 节肢杀手 / 穿刺、引雷都要看
	 * <b>打到了谁</b>（原版这几条也都挂在 {@code onHitEntity} / 目标类型标签上）。
	 *
	 * @param projectile 打出去的那个弹射物（必须还带着 {@code LAUNCH_DATA}）
	 * @param target     被打到的生物
	 * @param launch     发射数据（{@link Snapshot#writeLaunchData(CompoundTag)} 写进去的那几个键）
	 */
	public static void applyImpact(ServerLevel level, Entity projectile, Entity target, CompoundTag launch) {
		// 26.1.2：CompoundTag#getInt 返回 Optional<Integer>，改用带默认值的 getIntOr
		int knockback = launch.getIntOr(KEY_KNOCKBACK, 0);
		if (knockback > 0 && target instanceof LivingEntity living && living.isAlive()) {
			// 公式逐字抄原版 AbstractArrow#doKnockback（1.21.1）。
			double resistance = Math.max(0.0D, 1.0D - living.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
			Vec3 push = projectile.getDeltaMovement().multiply(1.0D, 0.0D, 1.0D).normalize()
					.scale(knockback * 0.6D * resistance);
			if (push.lengthSqr() > 0.0D) {
				living.push(push.x, 0.1D, push.z);
			}
		}
		if (!(target instanceof LivingEntity living) || !living.isAlive()) {
			return;
		}
		// 亡灵杀手 / 节肢杀手 / 穿刺：按原版的目标类型标签结算（伤害源仍是「箭」，
		// 所以经验 / 死亡信息 / 其它模组的判据都与被箭射中一致）。
		double bonus = 0.0D;
		// 26.1.2：EntityType#is(TagKey) 移除，改走 builtInRegistryHolder()（同一个标签判据）
		EntityType<?> targetType = target.getType();
		bonus += SLAYER_DAMAGE_PER_LEVEL * launch.getIntOr(KEY_SMITE, 0)
				* (targetType.builtInRegistryHolder().is(EntityTypeTags.SENSITIVE_TO_SMITE) ? 1.0D : 0.0D);
		bonus += SLAYER_DAMAGE_PER_LEVEL * launch.getIntOr(KEY_BANE, 0)
				* (targetType.builtInRegistryHolder().is(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS) ? 1.0D : 0.0D);
		bonus += SLAYER_DAMAGE_PER_LEVEL * launch.getIntOr(KEY_IMPALING, 0)
				* (targetType.builtInRegistryHolder().is(EntityTypeTags.SENSITIVE_TO_IMPALING) ? 1.0D : 0.0D);
		if (bonus > 0.0D && projectile instanceof AbstractArrow arrow) {
			living.hurt(level.damageSources().arrow(arrow, arrow.getOwner()), (float) bonus);
		}
		int fireSeconds = launch.getIntOr(KEY_FIRE_SECONDS, 0);
		if (fireSeconds > 0) {
			living.igniteForSeconds(fireSeconds);
		}
		// 火焰附加：命中时给目标点燃 4×等级 秒（原版 Ignite(perLevel(4.0) 秒)）。
		// 用 igniteForSeconds 而不是改箭的着火时间：原版箭的「命中点燃」固定 5 秒（火矢），
		// 火焰附加是挂在近战 POST_ATTACK 上的另一条，最长的那一条生效（igniteForTicks 只升不降）。
		// 引雷：原版三叉戟要求雷暴天气（WeatherCheck.thundering），这里同样只在雷暴时落雷。
		if (launch.getIntOr(KEY_CHANNELING, 0) > 0 && level.isThundering()) {
			// 26.1.2：EntityType#create(Level) 需要显式给出生成原因（TRIGGERED = 由玩家/物品触发）
			LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level, EntitySpawnReason.TRIGGERED);
			if (bolt != null) {
				// 26.1.2：Entity#moveTo 更名为 snapTo
				bolt.snapTo(target.getX(), target.getY(), target.getZ());
				level.addFreshEntity(bolt);
				level.playSound(null, target.getX(), target.getY(), target.getZ(),
						SoundEvents.TRIDENT_THUNDER, SoundSource.WEATHER, 5.0F, 1.0F);
				FullFunnyMod.LOGGER.info("[whirlwind_launcher] 引雷：改装物命中 {} ⇒ 落雷", target.getType().toShortString());
			}
		}
	}
}
