package full_funny.entity;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.ItemStack;

import full_funny.util.DiscOrbit;

/**
 * <b>「狼嘴里叼着飞盘」的共用口径</b>（玩家要求）。
 *
 * <p>为什么用<b>主手槽</b>存这枚盘，而不是另开一个组件：
 * <ol>
 *   <li>{@link DiscOrbit#findStack(LivingEntity, String)} 与
 *       {@link DiscOrbit#wearMob(LivingEntity, String, int)} 本来就是按「主手 / 副手」
 *       找生物主人身上的飞盘 —— 忠诚盘自动环绕（{@link OrbitingDiscEntity}）这条线
 *       可以直接复用，不需要再写一套；</li>
 *   <li>{@code ThrowingDiscEntity#returnToOwner()} 对 {@link Mob} 主人也是把盘放回主手，
 *       所以狼扔出去的盘会自己飞回嘴里，能反复掷。</li>
 * </ol>
 *
 * <p>渲染上狼并不像玩家那样有「手持物品层」，所以主手槽里的盘平时看不见 ——
 * 客户端由 {@code WolfMouthDiscLayer} 专门把它画在嘴的位置。
 */
public final class WolfDiscCarry {

	private WolfDiscCarry() {
	}

	/** 这只狼嘴里那枚飞盘（主手槽；空栈 = 没叼着）。 */
	public static ItemStack discInMouth(Wolf wolf) {
		return wolf.getMainHandItem();
	}

	/** 嘴里是不是叼着一枚飞盘（含重盘 —— 它继承自 {@code ThrowingDiscItem}）。 */
	public static boolean hasDisc(Wolf wolf) {
		return wolf.getMainHandItem().getItem() instanceof full_funny.item.ThrowingDiscItem;
	}

	/** 把一枚盘放进嘴里（主手槽）。 */
	public static void putInMouth(Wolf wolf, ItemStack stack) {
		wolf.setItemSlot(EquipmentSlot.MAINHAND, stack);
	}

	/** 清空嘴（取出 / 扔掉 / 死亡时用）。 */
	public static void clearMouth(Wolf wolf) {
		wolf.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
	}

	/**
	 * 这枚盘的主人算不算「这条狼的友方」—— 用来决定狼该不该去叼。
	 *
	 * <p>玩家要求「投掷出去的飞盘在靠近<b>被自己驯服</b>的狼时」，所以只叼
	 * <b>主人自己扔的</b>盘：投掷者必须是这条狼的拥有者。
	 */
	public static boolean isOwnersDisc(Wolf wolf, ThrowingDiscEntity disc) {
		LivingEntity owner = wolf.getOwner();
		return owner != null && disc.getOwner() == owner;
	}

	/**
	 * 忠诚盘：叼进嘴里后自动开启跟随状态（环绕这条狼）。
	 *
	 * <p>环绕体侧已经支持「生物主人」（{@code ownerEntity()}、{@code wearMob}），
	 * 这里把盘先放进嘴里，再让 {@link DiscOrbit#tryDeployForMob} 把部署 id 写到主手那份真身上
	 * —— 环绕体每刻靠 {@code findStack(LivingEntity)} 在主手找回它，耐久也据此磨损。
	 *
	 * @return 成功部署返回 true
	 */
	public static boolean tryAutoOrbit(Wolf wolf, ItemStack stack) {
		if (!(wolf.level() instanceof ServerLevel level) || stack.isEmpty()) {
			return false;
		}
		if (DiscOrbit.loyalty(stack, level.registryAccess()) <= 0) {
			return false;
		}
		// 真身先落进主手槽，部署 id 才会写在「环绕体找得到的那一份」上。
		putInMouth(wolf, stack);
		if (DiscOrbit.tryDeployForMob(level, wolf, wolf.getMainHandItem())) {
			return true;
		}
		// 部署失败（例如已经有环绕体）：留在嘴里当普通盘用。
		return false;
	}

	/**
	 * 这条狼现在能不能去叼飞盘：已驯服、没坐下、嘴里空着、主人是玩家。
	 */
	public static boolean canFetch(Wolf wolf) {
		if (!wolf.isTame() || wolf.isOrderedToSit() || wolf.isBaby()) {
			return false;
		}
		if (hasDisc(wolf)) {
			return false;
		}
		return wolf.getOwner() != null;
	}

	/**
	 * 这只生物算不算「玩家自己的」—— 取盘时判断要不要记仇。
	 *
	 * <p>{@link TamableAnimal#isOwnedBy(LivingEntity)} 已经覆盖「驯服且主人是他」这一档。
	 */
	public static boolean isOwnedBy(Mob mob, @Nullable LivingEntity player) {
		return player != null && mob instanceof TamableAnimal tame && tame.isOwnedBy(player);
	}

	/** 掷盘用的手（狼没有副手概念，统一主手）。 */
	public static InteractionHand throwingHand() {
		return InteractionHand.MAIN_HAND;
	}
}
