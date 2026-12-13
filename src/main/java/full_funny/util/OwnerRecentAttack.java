package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.world.entity.LivingEntity;

/**
 * <b>「主人最近主动攻击过的那只生物」—— 带时效。</b>
 *
 * <h2>为什么需要这一层</h2>
 * <p>原版 {@link LivingEntity#getLastHurtMob()} 是<b>永久</b>的：玩家十分钟前砍过的一只僵尸，
 * 只要它没死，这个字段就一直指着它。而项目里「主人主动攻击的生物」是跟随物的
 * 一条索敌来源（{@code OrbitingDiscEntity#findTarget} 分支 2、{@code WolfThrowDiscGoal}
 * 分支 2），于是出现玩家报的现象：
 *
 * <blockquote>
 * 拿剑砍了一只怪（<b>身上一枚环绕盘都没有</b>）→ 过一会儿把第一枚盘放出去跟随
 * → 这枚盘<b>立刻冲向那只早就不知道跑哪去的怪</b>。
 * </blockquote>
 *
 * <p>「主动攻击」的本意是「我正在打的那只」，这是一个<b>几秒内</b>的意图，
 * 不该是一条永久记录。所以这里统一加一个时间窗：超过
 * {@link #MEMORY_TICKS} 刻（默认 5 秒）就不再算「正在打它」。
 *
 * <h2>时间戳口径</h2>
 * <p>原版 {@code lastHurtMobTimestamp} 存的是<b>攻击者自己的 {@code tickCount}</b>
 * （已用字节码确认：{@code setLastHurtMob} 里写的是 {@code this.tickCount}），
 * 所以年龄 = {@code owner.tickCount - owner.getLastHurtMobTimestamp()}，
 * 与游戏时间 / 世界时间无关，也不需要额外的事件订阅。
 */
public final class OwnerRecentAttack {

	/**
	 * 「主动攻击」的有效窗口（刻）。5 秒。
	 *
	 * <p>取值理由：短于一场近战交手的节奏（玩家在打谁，跟着打谁），
	 * 又远长于一次走位 / 挥空，不会在换目标时闪断。
	 */
	public static final int MEMORY_TICKS = 100;

	private OwnerRecentAttack() {
	}

	/**
	 * 主人<b>最近 {@link #MEMORY_TICKS} 刻内</b>主动攻击过的生物。
	 *
	 * @return 没有记录、或已经超出时间窗 ⇒ {@code null}
	 */
	public static @Nullable LivingEntity recentlyAttacked(@Nullable LivingEntity owner) {
		return attackedAfter(owner, -1);
	}

	/**
	 * 主人<b>在 {@code sinceOwnerTick} 之后</b>、且在最近 {@link #MEMORY_TICKS} 刻内
	 * 主动攻击过的生物。
	 *
	 * <h3>为什么要「之后」这一层（玩家要求：无需等待）</h3>
	 * <p>只靠时间窗是不够的：玩家拿剑砍一只怪，<b>紧接着</b>（1 秒内）把第一枚盘放出去跟随，
	 * 那枚盘照样会冲向刚砍的怪 —— 玩家明确要求这种情况<b>不该发生</b>，
	 * 而且不许用「等几秒再放盘」来规避。
	 *
	 * <p>所以再加一条硬闸门：<b>只认「这枚盘已经在场时」发生的攻击</b>。
	 * 刚部署的盘拿不到部署之前的任何战绩，第一趟一定按索敌规则自己找目标。
	 *
	 * <p>★ 这里的比较是合法的：原版 {@code lastHurtMobTimestamp} 存的就是
	 * <b>攻击者自己的 {@code tickCount}</b>（字节码确认），
	 * 而 {@code sinceOwnerTick} 取的也是同一个实体的 {@code tickCount}，
	 * 同一个单调递增的时钟，直接比大小即可。
	 *
	 * @param sinceOwnerTick 只认时间戳 ≥ 它的攻击；{@code < 0} 表示不设这条闸门
	 */
	public static @Nullable LivingEntity attackedAfter(@Nullable LivingEntity owner, int sinceOwnerTick) {
		if (owner == null) {
			return null;
		}
		LivingEntity last = owner.getLastHurtMob();
		if (last == null) {
			return null;
		}
		int stamp = owner.getLastHurtMobTimestamp();
		// 部署之前打的：这枚盘不该记得，直接当作没有。
		if (sinceOwnerTick >= 0 && stamp < sinceOwnerTick) {
			return null;
		}
		int age = owner.tickCount - stamp;
		// age < 0：理论上不会发生（同一实体的 tickCount 单调递增），保守起见当作过期。
		return age >= 0 && age <= MEMORY_TICKS ? last : null;
	}

	/**
	 * 主人是不是<b>刚刚</b>主动打了这一只。
	 *
	 * <p>用于「打它就等于恢复索敌 / 解除抑制」这类判定 —— 必须带时效，
	 * 否则很久以前打过一次，抑制就永远解不掉了。
	 */
	public static boolean justAttacked(@Nullable LivingEntity owner, @Nullable LivingEntity target) {
		return target != null && recentlyAttacked(owner) == target;
	}
}
