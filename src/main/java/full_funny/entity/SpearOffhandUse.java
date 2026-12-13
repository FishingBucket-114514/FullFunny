package full_funny.entity;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.KineticWeapon;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyConfig.DiscThrowTiming;
import full_funny.FullFunnyMod;
import full_funny.item.SculkThrowingDiscItem;
import full_funny.item.ThrowingDiscItem;

/**
 * <b>矛 + 副手飞盘可以同时使用</b>（玩家要求）。
 *
 * <h2>为什么原版做不到</h2>
 * <p>原版客户端 {@code Minecraft#startUseItem} 是「先主手、失败再副手」的顺序：
 * 主手矛的 {@code use()} 会 {@code startUsingItem} 并返回 {@code CONSUME}，
 * 于是<b>根本不会再去试副手</b> —— 玩家举着矛蓄力时，副手飞盘按右键毫无反应。
 *
 * <h2>什么时候扔（三档，可切换）</h2>
 * <p>由 {@link DiscThrowTiming} 决定（配置「飞盘 → 飞盘掷出时机」，主手矛 + 副手飞盘时
 * {@code `} + 右键轮换，顺序：造成伤害时 → 移速满足时 → 立刻掷出）：
 * <ul>
 *   <li><b>造成伤害时（ON_HIT）</b>：等矛这一下真的打中生物、{@link LivingDamageEvent.Post}
 *       确认伤害生效后才扔；</li>
 *   <li><b>移速满足时（ON_SPEED，默认）</b>：先记一条「待扔」，等<b>前摇过了、且矛的动能
 *       速度条件满足</b>再扔。前摇取矛自己的 {@link KineticWeapon#delayTicks()}；
 *       速度取 {@link KineticWeapon#damageConditions()} 的 {@code minSpeed()}。
 *       没有速度条件的矛在前摇结束当刻就扔（保持旧手感）；</li>
 *   <li><b>立刻掷出（IMMEDIATE）</b>：右键当刻就扔，完全不排队。</li>
 * </ul>
 *
 * <p><b>声波例外（玩家要求）</b>：副手是幽匿飞盘、累计条满且准星锁着目标时，
 * 这一下本来就是「发声波」而不是扔飞盘 —— <b>声波仍然即刻释放</b>，不看时机设置。
 *
 * <h2>其它限制</h2>
 * <ul>
 *   <li><b>矛必须在主手</b>：矛在副手、飞盘在主手时不做任何事（那种情况右键本来就用主手飞盘）；</li>
 *   <li>只在<b>服务端</b>触发；</li>
 *   <li>只认本模组的飞盘（{@link ThrowingDiscItem}）；</li>
 *   <li>飞盘自己的冷却 / 已部署跟随 / 水中禁用等规则全部照旧 ——
 *       我们只是<b>调一次它自己的 {@code use()}</b>，没有绕过任何判定。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class SpearOffhandUse {

	/** 玩家 → 待扔记录（采用的时机 + 矛的前摇 tick 数）。松手 / 换手 / 下线都会清掉。 */
	private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();

	private record Pending(DiscThrowTiming timing, int windup) {
	}

	private SpearOffhandUse() {
	}

	@SubscribeEvent
	public static void onUseItemStart(LivingEntityUseItemEvent.Start event) {
		if (!(event.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			return;
		}
		// ★ 玩家要求：矛必须在主手。副手矛不触发（那时右键本来就作用于主手物品）。
		if (event.getHand() != InteractionHand.MAIN_HAND) {
			return;
		}
		ItemStack spear = event.getItem();
		if (spear.isEmpty() || !spear.is(ItemTags.SPEARS)) {
			return;
		}
		ItemStack offHand = player.getItemInHand(InteractionHand.OFF_HAND);
		if (!(offHand.getItem() instanceof ThrowingDiscItem disc)) {
			return;
		}

		// ★ 幽匿飞盘满条 + 准星锁着目标 ⇒ 这一下是「发声波」，不是扔飞盘。
		//   玩家要求：声波还是<b>即刻释放</b>，不进「等前摇」队列。
		if (disc instanceof SculkThrowingDiscItem
				&& SculkThrowingDiscItem.sonicTarget(player, offHand) != null) {
			PENDING.remove(player.getUUID());
			disc.use(level, player, InteractionHand.OFF_HAND);
			return;
		}

		DiscThrowTiming timing = FullFunnyConfig.discThrowTiming();
		if (timing == DiscThrowTiming.IMMEDIATE) {
			// 「立刻掷出」：右键当刻就扔，不排队。
			PENDING.remove(player.getUUID());
			disc.use(level, player, InteractionHand.OFF_HAND);
			return;
		}
		Integer delay = windupTicks(spear);
		if (delay == null) {
			// 这把「矛」没有动能数据（理论上不会）：退回立刻扔。
			PENDING.remove(player.getUUID());
			disc.use(level, player, InteractionHand.OFF_HAND);
			return;
		}
		PENDING.put(player.getUUID(), new Pending(timing, delay));
	}

	/**
	 * 每刻检查：矛还在主手举着、副手还是飞盘，且已满足所选时机 ⇒ 扔出去。
	 *
	 * <p>{@code getTicksUsingItem()} 是原版「已经举了多少刻」，
	 * 和矛的 {@code delayTicks} 用同一条时间线。「造成伤害时」不在这里扔，
	 * 交给 {@link #onSpearDamage(LivingDamageEvent.Post)}。
	 */
	@SubscribeEvent
	public static void onPlayerTick(PlayerTickEvent.Post event) {
		if (!(event.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		Pending pending = PENDING.get(player.getUUID());
		if (pending == null) {
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			PENDING.remove(player.getUUID());
			return;
		}
		// 已经松手 / 换成别的物品 / 换手了 ⇒ 前摇没走完，不再补扔。
		if (!player.isUsingItem() || player.getUsedItemHand() != InteractionHand.MAIN_HAND
				|| !player.getUseItem().is(ItemTags.SPEARS)) {
			PENDING.remove(player.getUUID());
			return;
		}
		ItemStack offHand = player.getItemInHand(InteractionHand.OFF_HAND);
		if (!(offHand.getItem() instanceof ThrowingDiscItem disc)) {
			PENDING.remove(player.getUUID());
			return;
		}
		// 「造成伤害时」由真正的伤害事件驱动，这里不扔。
		if (pending.timing() == DiscThrowTiming.ON_HIT) {
			return;
		}
		int used = player.getTicksUsingItem();
		if (used < pending.windup()) {
			return;
		}
		if (pending.timing() == DiscThrowTiming.ON_SPEED
				&& !speedSatisfied(player, player.getUseItem(), used - pending.windup())) {
			return;
		}
		PENDING.remove(player.getUUID());
		FullFunnyMod.LOGGER.debug("[spear-offhand] 时机满足，扔出副手飞盘：timing={} used={} windup={}",
				pending.timing(), used, pending.windup());
		disc.use(level, player, InteractionHand.OFF_HAND);
	}

	/**
	 * 「移速满足时」：前摇之后，再看矛自己的动能速度条件。
	 *
	 * <p>没有 {@code damageConditions} 的矛视为「无速度门槛」，前摇一过就扔（旧行为）。
	 * 有门槛时按原版 {@code Condition#test} 的同一口径判向前速度：
	 * {@code getLookAngle().dot(KineticWeapon.getMotion(player)) >= minSpeed()}，
	 * 并且仍在 {@code maxDurationTicks()} 的时间窗内。
	 */
	private static boolean speedSatisfied(ServerPlayer player, ItemStack spear, int elapsed) {
		KineticWeapon weapon = spear.get(DataComponents.KINETIC_WEAPON);
		if (weapon == null) {
			return true;
		}
		KineticWeapon.Condition condition = weapon.damageConditions().orElse(null);
		if (condition == null) {
			return true;
		}
		double forward = player.getLookAngle().dot(KineticWeapon.getMotion(player));
		return elapsed <= condition.maxDurationTicks() && forward >= condition.minSpeed();
	}

	/**
	 * 「造成伤害时」：矛这一下真的打中了生物（伤害已经生效）⇒ 扔出副手飞盘。
	 *
	 * <p>用 {@link LivingDamageEvent.Post} 而不是 {@code LivingHurtEvent}：后者在伤害
	 * 真正结算前就触发，被护甲 / 免疫完全吃掉时也会进来；这里要和玩家看到的扣血一致。
	 */
	@SubscribeEvent
	public static void onSpearDamage(LivingDamageEvent.Post event) {
		if (event.getInflictedDamage() <= 0.0F
				|| !(event.getSource().getEntity() instanceof ServerPlayer player)) {
			return;
		}
		Pending pending = PENDING.get(player.getUUID());
		if (pending == null || pending.timing() != DiscThrowTiming.ON_HIT) {
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			PENDING.remove(player.getUUID());
			return;
		}
		// 只认主手矛；飞盘还在副手时才扔（掷出时飞盘会被 use() 从手里拿走）。
		if (!player.getMainHandItem().is(ItemTags.SPEARS)) {
			return;
		}
		ItemStack offHand = player.getItemInHand(InteractionHand.OFF_HAND);
		if (!(offHand.getItem() instanceof ThrowingDiscItem disc)) {
			PENDING.remove(player.getUUID());
			return;
		}
		PENDING.remove(player.getUUID());
		FullFunnyMod.LOGGER.debug("[spear-offhand] 矛造成伤害，扔出副手飞盘：damage={}",
				event.getInflictedDamage());
		disc.use(level, player, InteractionHand.OFF_HAND);
	}

	/** 取矛的前摇刻数（动能组件的 {@code delayTicks}）；没有动能数据 ⇒ {@code null}。 */
	private static @Nullable Integer windupTicks(ItemStack spear) {
		KineticWeapon weapon = spear.get(DataComponents.KINETIC_WEAPON);
		return weapon == null ? null : weapon.delayTicks();
	}

	/** 下线时清掉待扔记录（tick 不会再跑，留着只是内存垃圾）。 */
	@SubscribeEvent
	public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		PENDING.remove(event.getEntity().getUUID());
	}
}
