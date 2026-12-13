package full_funny.item;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import full_funny.entity.SculkSonicWave;
import full_funny.entity.ThrowingDiscEntity;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscTargeting;
import full_funny.util.SculkBarDisplay;
import full_funny.util.SculkDiscTraits;

/**
 * <b>「幽匿飞盘」</b>—— 碰撞伤害 6（与钻石飞盘同档），带一整套幽匿 / 音波机制。
 *
 * <p>物品层面它仍然是一枚普通飞盘（{@link ThrowingDiscItem}）：右击掷出、无重力穿透飞行、
 * 撞墙反弹、回旋归位、耐久磨损全部照旧。它多的东西都在两处：
 * <ol>
 *   <li><b>两个数据组件</b>（{@code full_funny:sculk_attacks} 攻击累计次数、
 *       {@code full_funny:sculk_spread} 形态），见 {@link full_funny.init.FullFunnyModDataComponents}；</li>
 *   <li><b>自己画的那条小进度条</b>：默认是耐久条，Ctrl + 右键切成攻击累计条
 *       （颜色 {@code #009295}，由空到满填充）。</li>
 * </ol>
 *
 * <h2>手势（玩家最新指定）</h2>
 * <ul>
 *   <li><b>Ctrl + 右键</b>（非 GUI）⇒ 切换形态一 / 形态二（客户端发包，服务端改组件）；</li>
 *   <li><b>物品栏里 Ctrl + 右键</b> ⇒ 切换进度条显示（耐久 / 攻击累计）；</li>
 *   <li><b>Shift + Ctrl + 右键</b> ⇒ 切换跟随形态（与所有带忠诚的飞盘 / 三叉戟统一）。</li>
 * </ul>
 *
 * <p>形态写在组件里，物品模型用 {@code minecraft:has_component} 直接切贴图 —— 换形态是
 * <b>数据驱动</b>的，客户端没有任何贴图判断代码。切换入口在客户端（Ctrl 不会同步到服务端），
 * 由 {@code sculk_spread_toggle} 包告知服务端哪只手，服务端改完组件顺手把那一格同步回客户端。
 */
public class SculkThrowingDiscItem extends ThrowingDiscItem {

	/** 攻击累计 0~2 次的条色（玩家最初指定的 {@code #009295}）。 */
	private static final int ATTACK_BAR_COLOR = 0x009295;

	/** 攻击累计 3~5 次：{@code #31D1DD}。 */
	private static final int ATTACK_BAR_COLOR_MID = 0x31D1DD;

	/** 攻击累计 6 次到满（8 次）：{@code #44E3EE}。 */
	private static final int ATTACK_BAR_COLOR_HIGH = 0x44E3EE;

	/** 3~5 次区间起点。 */
	private static final int ATTACK_BAR_MID_FROM = 3;

	/** 6 次到满区间起点。 */
	private static final int ATTACK_BAR_HIGH_FROM = 6;

	public SculkThrowingDiscItem(Properties properties, float attackDamage) {
		super(properties, attackDamage);
	}


	/**
	 * 有没有那条小条。
	 *
	 * <p>耐久模式沿用原版（只有掉过耐久才显示）；攻击累计模式<b>一直显示</b> ——
	 * 玩家要看的就是「攒了几次」，0 次时那条空槽本身就是信息。
	 */
	@Override
	public boolean isBarVisible(ItemStack stack) {
		return SculkBarDisplay.showsAttacks() || super.isBarVisible(stack);
	}

	/** 13 像素宽的条：攻击模式按 {@code 次数 / 8} 填，耐久模式走原版。 */
	@Override
	public int getBarWidth(ItemStack stack) {
		if (SculkBarDisplay.showsAttacks()) {
			float fraction = (float) SculkDiscTraits.attacks(stack) / SculkDiscTraits.MAX_ATTACKS;
			return Mth.clamp(Math.round(13.0F * fraction), 0, 13);
		}
		return super.getBarWidth(stack);
	}

	/**
	 * 攻击模式按累计次数变色：0~2 次 {@code #009295}、3~5 次 {@code #31D1DD}、
	 * 6 次到满 {@code #44E3EE}；耐久模式仍是原版那条绿→红的渐变。
	 */
	@Override
	public int getBarColor(ItemStack stack) {
		if (SculkBarDisplay.showsAttacks()) {
			int attacks = SculkDiscTraits.attacks(stack);
			if (attacks >= ATTACK_BAR_HIGH_FROM) {
				return ATTACK_BAR_COLOR_HIGH;
			}
			if (attacks >= ATTACK_BAR_MID_FROM) {
				return ATTACK_BAR_COLOR_MID;
			}
			return ATTACK_BAR_COLOR;
		}
		return super.getBarColor(stack);
	}

	// ------------------------------------------------------------------
	// Ctrl + 右键 = 切形态（不掷出；入口在客户端，见 SculkBarClientEvents）
	// ------------------------------------------------------------------

	/**
	 * 潜行 / Ctrl 手势的优先级：<b>切形态与跟随形态的入口都在客户端</b>，
	 * 服务端这里只负责：环绕中吞右键、刚切过形态时吞右键、以及正常的音波 / 掷出。
	 *
	 * <p>为什么判在服务端：组件必须由服务端改，客户端那份只是镜像。
	 * 客户端这次返回 {@link InteractionResult#SUCCESS} 只是为了正常摆手 + 不被当成「没点到」。
	 */
	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		ItemStack held = player.getItemInHand(hand);

		// ★ 已经处于环绕形态：右键永远先当「跟随形态」，不能被其它手势抢走。
		if (DiscOrbit.isDeployed(held)) {
			return super.use(level, player, hand);
		}
		// ★ 刚刚用 Ctrl+右键 切过形态 ⇒ 这一下右键不是"扔盘子"，直接吞掉。
		//   服务端读不到 Ctrl 键状态，只能靠客户端在切换包里打的标记。
		if (SculkDiscTraits.toggledJustNow(player) || DiscOrbit.toggledJustNow(player)) {
			return InteractionResult.SUCCESS;
		}
		// ★ 刚刚用潜行+右键点过名 ⇒ 优先级高于切形态，这一下不切也不扔。
		if (full_funny.util.DiscManualTarget.pointedJustNow(player)) {
			return InteractionResult.SUCCESS;
		}

		// ★ 累计条满 + 幽匿飞盘本体：这一次「攻击」直接发音波，不掷飞盘。
		//   「特殊攻击只有本体能放」——必须手上这枚就是幽匿飞盘（借用攻击已移除）。
		// ★ 音波还必须「指示器被填充」（准星指着射程内可击中目标）；否则即使条满了，
		//   也当普通攻击把飞盘掷出去（不发音波、不清零）。
		LivingEntity sonic = !player.isShiftKeyDown() ? sonicTarget(player, held) : null;
		if (sonic != null) {
			if (level instanceof ServerLevel serverLevel) {
				fireSonic(serverLevel, player, hand, held, sonic);
			}
			return InteractionResult.SUCCESS;
		}
		return super.use(level, player, hand);
	}

	/**
	 * 对着方块右键：除音波外，其余全部交给父类（不潜行时父类返回 {@code PASS}，
	 * 原版随后会走 {@link #use} 把飞盘掷出，手感与以前完全一致）。
	 */
	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return super.useOn(context);
		}
		ItemStack held = player.getItemInHand(context.getHand());
		// ★ 环绕中：右键方块同样先算「跟随形态」。
		if (DiscOrbit.isDeployed(held)) {
			return super.useOn(context);
		}
		// ★ 刚刚切换过形态 ⇒ 这一下不是"用方块"，吞掉。
		if (SculkDiscTraits.toggledJustNow(player) || DiscOrbit.toggledJustNow(player)) {
			return InteractionResult.SUCCESS;
		}
		// 对着方块满条右键：同样要「指示器被填充」才发音波
		LivingEntity sonic = !player.isShiftKeyDown() ? sonicTarget(player, held) : null;
		if (sonic != null) {
			if (context.getLevel() instanceof ServerLevel serverLevel) {
				fireSonic(serverLevel, player, context.getHand(), held, sonic);
			}
			return InteractionResult.SUCCESS;
		}
		return super.useOn(context);
	}

	/**
	 * 判断「这一次右键能不能发音波」—— 与射程指示器<b>完全同一个判定</b>。
	 *
	 * <p>条件：手里是幽匿飞盘本体、累计条满、且准星指着一只在射程内的可击中生物
	 * （{@link DiscTargeting#hittableTarget}）。任何一条不满足都返回 {@code null}，
	 * 调用方应当把这次右键当成普通攻击（把飞盘掷出去）。
	 *
	 * @return 可以发音波时返回锁定的目标；否则 {@code null}
	 */
	public static @org.jspecify.annotations.Nullable LivingEntity sonicTarget(Player player, ItemStack held) {
		if (player == null || !SculkDiscTraits.isSculkDisc(held) || !SculkDiscTraits.isFull(held)) {
			return null;
		}
		int hunting = 0;
		try {
			hunting = DiscEnchantments.level(player.level().registryAccess(), held,
					DiscEnchantments.HUNTING);
		} catch (RuntimeException ignored) {
			hunting = 0;   // 客户端进世界那一瞬附魔表可能还没同步，退回无寻猎
		}
		double reach = ThrowingDiscEntity.reachRange(held, hunting);
		return DiscTargeting.hittableTarget(player, reach);
	}

	/**
	 * 满条那一下：从玩家眼睛发一道音波，然后<b>立刻清零</b>。
	 *
	 * <p>{@code target} 由 {@link #sonicTarget} 提前判定好（保证与指示器一致），
	 * 不再在方法内部重新锁定，音波瞄的就是指示器点亮的那只生物。
	 */
	private static void fireSonic(ServerLevel level, Player player, InteractionHand hand,
			ItemStack held, @org.jspecify.annotations.Nullable LivingEntity target) {
		SculkSonicWave.fire(level, player, held, target);

		SculkDiscTraits.setAttacks(held, 0);
		if (player instanceof ServerPlayer serverPlayer) {
			int slot = hand == InteractionHand.MAIN_HAND
					? player.getInventory().getSelectedSlot()
					: Inventory.SLOT_OFFHAND;
			SculkDiscTraits.syncSlot(serverPlayer, slot);
		}
	}
}
