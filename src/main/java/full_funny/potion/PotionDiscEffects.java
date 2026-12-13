package full_funny.potion;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import full_funny.entity.ThrowingDiscEntity;
import full_funny.util.CreativeOwner;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscReach;

/**
 * <b>药水飞盘的命中效果</b>：命中生物给目标挂效果、喷溅范围作用、滞留生成区域云。
 *
 * <h2>数量公式（玩家指定）</h2>
 * <ul>
 *   <li>条目中的作用时长 = 药水效果秒数 / 15 秒（即 {@code floor(总秒数 / 15)} 次）；</li>
 *   <li>总秒数取<b>最长的一项效果</b>的时长（保证最长的效果不缩水，见 {@link #representativeSeconds}）；</li>
 *   <li><b>带即时效果时额外 +1 点残留量</b>（瞬间伤害 / 瞬间治疗这类时长为 0 的也要能命中一次）；</li>
 *   <li>最后至少留 1 次；三种形态（饮用 / 喷溅 / 滞留）统一按这一条算。</li>
 * </ul>
 *
 * <h2>作用范围（玩家指定）</h2>
 * <p>喷溅 / 滞留的范围取决于飞盘的射程：金飞盘 = 正常药水范围 × 1.5。
 * 正常喷溅 {@link #VANILLA_SPLASH_RANGE} = 4 格，正常滞留云半径 {@link #VANILLA_CLOUD_RADIUS} = 3 格。
 * 比例 = {@code DiscReach.of(飞盘) / DiscReach.GOLD}，所以金盘正好 1.5×、铁盘 32/64× 等。
 */
public final class PotionDiscEffects {

	/** 原版喷溅药水的范围（格）：{@code AbstractThrownPotion.SPLASH_RANGE}。 */
	public static final double VANILLA_SPLASH_RANGE = 4.0D;
	/** 原版滞留云半径（格）：{@code ThrownLingeringPotion} 的 {@code setRadius(3.0F)}。 */
	public static final double VANILLA_CLOUD_RADIUS = 3.0D;

	/** 喷溅 / 滞留相对金飞盘的放大系数：金飞盘 = 正常 × 1.5。 */
	private static final double GOLD_MULTIPLIER = 1.5D;

	/** 区域效果云的持续时间（刻）：与原版滞留药水一致 600 刻 = 30 秒。 */
	private static final int CLOUD_DURATION = 600;

	/** 药水飞盘落水时把效果泼给周围生物的范围（格）：玩家指定半径 1.5 格。 */
	public static final double FLUID_BURST_RADIUS = 1.5D;

	/**
	 * <b>每次命中给多少秒效果</b>：玩家指定「总时长 ÷ 15 秒 = 残余量」，
	 * 因此每条效果在合成进飞盘时就要压成 15 秒（300 刻），
	 * 而不是把整瓶药水的原始时长原样存进去。
	 */
	public static final int CHARGE_TICKS = 15 * 20;

	private PotionDiscEffects() {
	}

	/**
	 * 把药水效果的时长换成「代表性秒数」—— 一律取<b>最长的一项效果</b>的时长。
	 *
	 * <p>★ 玩家要求（截图：20 秒神龟却算出 2 次）：
	 * <ul>
	 *   <li>单项效果：就是它自己的时长 —— 180 秒 ⇒ {@code 180 / 15 = 12} 次；</li>
	 *   <li>多项效果：取最长那项 —— 缓慢 20 秒 + 抗性 20 秒 ⇒ {@code 20 / 15 = 1} 次余 5 秒。</li>
	 * </ul>
	 * 旧的「最长 + 0.5 × 最短」会把神龟 20+20 秒虚增成 30 秒 ⇒ 2 次、余数丢失；
	 * 也会把单项 3 分钟算成 270 秒 ⇒ 18 次。取最长能保证时长最长的效果不缩水，
	 * 其它较短效果跟着整瓶一起被压缩，正是「以免药水效果丢失」的口径。
	 *
	 * <p>时长以刻计（{@link MobEffectInstance#getDuration()}），除以 20 得秒。
	 * 瞬间效果时长 0 → 返回的秒数会是 0，调用方用 {@code Math.max(1, ...)} 兜底。
	 */
	public static float representativeSeconds(PotionContents contents) {
		int longest = 0;
		for (MobEffectInstance effect : contents.getAllEffects()) {
			longest = Math.max(longest, Math.max(0, effect.getDuration()));
		}
		return longest / 20.0F;
	}

	/**
	 * 由药水内容 + 形态算出残余量（见类注释的数量公式）。
	 *
	 * <p>玩家最新要求：条目作用时长 = 效果时长（秒）/ 15 秒，即时效果再加 1 点。
	 * 滞留形以前按 {@code seconds / 5} 算，现在与饮用 / 喷溅统一成 {@code seconds / 15}。
	 */
	public static int chargesFor(PotionContents contents, byte form) {
		float seconds = representativeSeconds(contents);
		int charges = (int) Math.floor(seconds / 15.0F);
		if (hasInstantEffect(contents)) {
			charges += 1;
		}
		return Math.max(1, charges);
	}

	/**
	 * <b>把整瓶药水换算成「一次命中」的内容</b>：非瞬间效果时长压到
	 * {@link #CHARGE_TICKS}（15 秒），瞬间效果 / 无限时长保持原样。
	 *
	 * <p>残余量仍由 {@link #chargesFor(PotionContents, byte)} 按<b>原始</b>药水算出，
	 * 所以 8 分钟药水 ⇒ 32 次，每次给 15 秒，用完正好覆盖原来的 8 分钟。
	 * 短于 15 秒的药水（如 10 秒）只有 1 次，保持自己的完整时长。
	 *
	 * <p>注意：不能把压过的效果再和原 potion holder 一起传进 {@link PotionContents}——
	 * 那样 {@code getAllEffects()} 会把原版效果重新拼回来。这里把 potion 置空、
	 * 全部效果写进 customEffects，同时保留自定义颜色 / 名称。
	 */
	public static PotionContents perChargeContents(PotionContents source) {
		return contentsWithDuration(source, false);
	}

	/**
	 * ★ 满额单次内容：把每个非瞬时效果<b>固定压到 {@link #CHARGE_TICKS}（15 秒）</b>。
	 *
	 * <p>与 {@link #perChargeContents} 的区别：后者用 {@code min(原时长, 15秒)}，
	 * 单人短药水（如 5 秒）会原样保留 5 秒。但<b>多瓶累加</b>时（4 瓶×5 秒 = 20 秒），
	 * 那一「次」charge 应给满 15 秒，余数 5 秒另算；若仍用单瓶 sample 的 5 秒，
	 * 主条目与多余条目都会变成 5 秒，总时长从 20 秒缩水成 10 秒。
	 * 凑不满 15 秒的短 brew 由配方层单独保留原时长，不走这里。
	 */
	public static PotionContents fullChargeContents(PotionContents source) {
		List<MobEffectInstance> scaled = new ArrayList<>();
		for (MobEffectInstance effect : source.getAllEffects()) {
			int duration = effect.getDuration();
			if (duration > 0 && !effect.isInfiniteDuration()) {
				duration = CHARGE_TICKS;
			}
			MobEffectInstance one = new MobEffectInstance(effect.getEffect(), duration,
					effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon());
			one.copyBlendState(effect);
			scaled.add(one);
		}
		return new PotionContents(Optional.empty(), source.customColor(), scaled, source.customName());
	}

	/**
	 * <b>多余条目</b>：药水时长除以 15 秒后的余数部分。
	 *
	 * <p>每条效果的时长取它自己 {@code duration % 300}（15 秒）的余数；
	 * 正好整除的效果不进多余条目，瞬时效果也不进（主条目那份已经额外 +1 次）。
	 *
	 * @return {@code null} 表示没有任何余数（不需要多余条目）
	 */
	public static PotionContents remainderContents(PotionContents source) {
		// 总时长不足 15 秒：主条目次数 1、时长取药水原值，本来就没有余数。
		if (representativeSeconds(source) < 15.0F) {
			return null;
		}
		PotionContents result = contentsWithDuration(source, true);
		for (MobEffectInstance ignored : result.getAllEffects()) {
			return result;
		}
		return null;
	}

	/**
	 * 把药水内容按「一次命中」的时长重算。
	 *
	 * @param remainder {@code true} = 只保留每条效果时长对 300 刻取余后的部分；
	 *                  {@code false} = 压到 300 刻（短于 15 秒的药水保持原时长）
	 */
	private static PotionContents contentsWithDuration(PotionContents source, boolean remainder) {
		List<MobEffectInstance> scaled = new ArrayList<>();
		for (MobEffectInstance effect : source.getAllEffects()) {
			int duration = effect.getDuration();
			if (duration > 0 && !effect.isInfiniteDuration()) {
				if (remainder) {
					duration %= CHARGE_TICKS;
					if (duration <= 0) {
						continue;   // 整除 ⇒ 没有多余量
					}
				} else {
					duration = Math.min(duration, CHARGE_TICKS);
				}
			} else if (remainder) {
				// 瞬时效果 / 无限时长效果没有「余数」概念，不进多余条目。
				continue;
			}
			MobEffectInstance one = new MobEffectInstance(effect.getEffect(), duration,
					effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon());
			one.copyBlendState(effect);
			scaled.add(one);
		}
		return new PotionContents(Optional.empty(), source.customColor(), scaled, source.customName());
	}

	/**
	 * 一瓶药水的「代表时长」（刻）—— 用于<b>多瓶同类药水先加总、再统一 ÷15 秒</b>。
	 *
	 * <p>逐瓶各算一次余数会生成 N 条独立的多余条目，总量还会因重复合成丢失；
	 * 先把代表时长累加成一个池，只除一次，余数只留一条。
	 */
	public static int representativeTicks(PotionContents contents) {
		return Math.round(representativeSeconds(contents) * 20.0F);
	}

	/**
	 * 按指定「多余时长」生成余数条目的内容：保留源药水的效果种类 / 等级 / 颜色，
	 * 每条效果的时长压到不超过 {@code remainderTicks}（余数 < 15 秒）。
	 *
	 * <p>这样叠加后的新余数 = (多余1 + 多余2) - 15 秒，能原样写进 pending 条目。
	 *
	 * @return {@code null} 表示没有可保留的余数效果
	 */
	public static PotionContents remainderForTicks(PotionContents source, int remainderTicks) {
		if (remainderTicks <= 0) {
			return null;
		}
		List<MobEffectInstance> scaled = new ArrayList<>();
		for (MobEffectInstance effect : source.getAllEffects()) {
			int duration = effect.getDuration();
			if (duration <= 0 || effect.isInfiniteDuration()) {
				continue;   // 瞬时 / 无限效果没有余数概念
			}
			int d = Math.min(duration, remainderTicks);
			if (d <= 0) {
				continue;
			}
			MobEffectInstance one = new MobEffectInstance(effect.getEffect(), d,
					effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon());
			one.copyBlendState(effect);
			scaled.add(one);
		}
		if (scaled.isEmpty()) {
			return null;
		}
		return new PotionContents(Optional.empty(), source.customColor(), scaled, source.customName());
	}

	/** 这瓶药水里有没有「即时生效」的效果（瞬间伤害 / 瞬间治疗等）。 */
	public static boolean hasInstantEffect(PotionContents contents) {
		for (MobEffectInstance effect : contents.getAllEffects()) {
			if (effect.getEffect().value().isInstantenous()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 这枚飞盘对应的喷溅 / 滞留范围（格）= 正常范围 × 1.5 × (飞盘射程 / 金飞盘射程)。
	 *
	 * <p>金飞盘 64 格 ⇒ 正好正常 × 1.5；铁 32 格 ⇒ 约 0.75×；铜 24 格 ⇒ 约 0.56×。
	 * 下限 0.5 格，避免射程极短时完全没有范围。
	 */
	public static double areaRange(ItemStack discStack, double vanillaRange) {
		double reach = DiscReach.of(discStack);
		double ratio = Math.max(0.1D, reach / DiscReach.GOLD);
		return Math.max(0.5D, vanillaRange * GOLD_MULTIPLIER * ratio);
	}

	/**
	 * 命中生物：<b>逐条</b>按各自形态作用（残余量 &lt;= 0 的条目早已被移除，这里再挡一次），
	 * 然后把所有条目的残余量各扣 1。
	 *
	 * @return {@code true} = 至少有一条条目真的生效了
	 */
	public static boolean onEntityHit(ServerLevel level, ThrowingDiscEntity disc,
			Entity owner, LivingEntity target, Vec3 hitPos, PotionDiscData data) {
		boolean[] consume = new boolean[data.entries().size()];
		boolean any = false;
		for (int i = 0; i < data.entries().size(); i++) {
			PotionDiscData.Entry entry = data.entries().get(i);
			if (entry.charges() <= 0 || entry.pending()) {
				// ★ 「多余条目」在这一阶段是锁着的、<b>没有生效</b>，绝不能跟着扣残留量。
				//   它只有 1 点残留：以前这里跳过不应用、却让 spend() 全条目 -1，
				//   于是第一下命中就把余数条目扣没了，主条目耗尽时已无「支条目」可转正。
				continue;
			}
			any = true;
			applyEntry(level, disc, owner, disc.getDiscStack(), target, hitPos, entry, true);
			consume[i] = true;
		}
		if (any) {
			// 只扣真正生效的那几条；spendMatching 内部会 normalize（转正 + 多余去重）。
			spendEntries(disc, data, i -> consume[i]);
		} else if (needsUnlock(data)) {
			// ★ 主条目已全部耗尽、只剩「多余」条目：它们永远不会被上面跳过生效，
			//   所以必须主动收口一次，否则永远卡在锁住状态（不转正 BUG）。
			normalizeEntries(disc, data);
		}
		return any;
	}

	/** 列表里是否全是 pending（需要转正）或存在重复 pending（需要合并）。 */
	private static boolean needsUnlock(PotionDiscData data) {
		boolean hasNormal = false;
		int pendingCount = 0;
		for (PotionDiscData.Entry e : data.entries()) {
			if (e.charges() <= 0) {
				continue;
			}
			if (e.pending()) {
				pendingCount++;
			} else {
				hasNormal = true;
			}
		}
		return pendingCount > 0 && (!hasNormal || pendingCount > 1);
	}

	/** 把 normalize 后的数据写回飞盘物品栈。 */
	private static void normalizeEntries(ThrowingDiscEntity disc, PotionDiscData data) {
		disc.getDiscStack().set(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get(), data.normalize());
	}

	/**
	 * 命中方块：逐条按各自形态作用（饮用形不作用），<b>只扣真正生效的那几条</b>。
	 *
	 * <p>玩家要求「饮用形条目只在成功造成伤害时才释放并扣残留量」——所以撞方块时
	 * 只有喷溅 / 滞留形会被扣，纯饮用形的盘撞墙不消耗任何残留量。
	 *
	 * @return {@code true} = 至少有一条条目真的生效了
	 */
	public static boolean onBlockHit(ServerLevel level, ThrowingDiscEntity disc,
			Entity owner, Vec3 hitPos, PotionDiscData data) {
		boolean[] consume = new boolean[data.entries().size()];
		boolean any = false;
		for (int i = 0; i < data.entries().size(); i++) {
			PotionDiscData.Entry entry = data.entries().get(i);
			if (entry.charges() <= 0 || entry.pending()) {
				continue;
			}
			if (!entry.isSplash() && !entry.isLingering()) {
				continue;   // 饮用形撞方块不释放，也就不扣
			}
			applyEntry(level, disc, owner, disc.getDiscStack(), null, hitPos, entry, false);
			consume[i] = true;
			any = true;
		}
		if (any) {
			spendEntries(disc, data, i -> consume[i]);
		} else if (needsUnlock(data)) {
			normalizeEntries(disc, data);
		}
		return any;
	}

	/**
	 * <b>环绕（跟随）飞盘命中生物时的药水结算</b>（玩家要求）。
	 *
	 * <ul>
	 *   <li><b>喷溅 / 滞留形</b>：在命中处<b>原地释放</b>（范围喷溅 / 区域云），不看伤害是否成立；</li>
	 *   <li><b>饮用形</b>：<b>只有这一下真的造成了伤害</b>（{@code damaged = true}）才给目标挂效果，
	 *       否则不释放、也不扣残留量。</li>
	 * </ul>
	 * 生效的条目各扣 1 点，写回主人身上那份真实的物品栈（玩家的话顺带把那一格同步给客户端）。
	 *
	 * @param discStack 环绕体对应的<b>真实</b>物品栈（{@code DiscOrbit.findStack} 的结果）
	 * @param damaged   这一下是否真的对目标造成了伤害
	 * @return {@code true} = 至少有一条条目生效
	 */
	public static boolean onOrbitHit(ServerLevel level, Entity owner, ItemStack discStack,
			LivingEntity target, boolean damaged) {
		if (discStack.isEmpty()) {
			return false;
		}
		PotionDiscData data = discStack.get(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || data.isEmpty()) {
			return false;
		}
		Vec3 at = target.position();
		boolean[] consume = new boolean[data.entries().size()];
		boolean any = false;
		for (int i = 0; i < data.entries().size(); i++) {
			PotionDiscData.Entry entry = data.entries().get(i);
			if (entry.charges() <= 0 || entry.pending()) {
				continue;
			}
			if (entry.isSplash() || entry.isLingering()) {
				applyEntry(level, owner, owner, discStack, null, at, entry, false);
				consume[i] = true;
				any = true;
			} else if (damaged) {
				applyEntry(level, owner, owner, discStack, target, at, entry, true);
				consume[i] = true;
				any = true;
			}
		}
		if (!any) {
			if (needsUnlock(data)) {
				discStack.set(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get(), data.normalize());
				syncOwnerSlot(owner, discStack);
			}
			return false;
		}
		// 创造模式主人 / 生物主人（玩家驯服的狼除外）「效果照给、残留量不扣」。
		if (noPotionConsume(owner)) {
			if (needsUnlock(data)) {
				discStack.set(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get(), data.normalize());
				syncOwnerSlot(owner, discStack);
			}
			return true;
		}
		discStack.set(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get(),
				data.spendMatching(i -> consume[i]));
		syncOwnerSlot(owner, discStack);
		return true;
	}

	/** 改完主人身上那枚飞盘之后，把这一格重新发给客户端（否则 tooltip 里的残留量是旧的）。 */
	private static void syncOwnerSlot(Entity owner, ItemStack stack) {
		if (!(owner instanceof ServerPlayer player)) {
			return;
		}
		int slot = DiscOrbit.findSlot(player, DiscOrbit.deployedId(stack));
		if (slot >= 0) {
			full_funny.util.SculkDiscTraits.syncSlot(player, slot);
		}
	}

	/**
	 * <b>药水飞盘进入流体</b>：把所有条目的效果<b>全额</b>泼给半径 1.5 格内、
	 * 且泡在<b>同一种流体</b>里的全部生物（玩家最新要求）。
	 *
	 * <p>规则：
	 * <ul>
	 *   <li>飞盘本身立刻丢失全部药水效果（调用方负责清掉 {@code POTION_DISC} 组件）；</li>
	 *   <li>不区分饮用 / 喷溅 / 滞留：三种形态都直接把效果挂上去，不再生成区域云；</li>
	 *   <li><b>时间会叠加</b> —— 直接走原版 {@code addEffect}，同效果同等级会累加持续时间；</li>
	 *   <li>只影响「同一片流体」里的生物：水里的飞盘不会把岸上的生物淹进去，
	 *       岩浆同理；主人自己也在范围内时同样会吃到效果。</li>
	 * </ul>
	 *
	 * @return {@code true} = 飞盘确实浸在流体里（调用方应当清空药水组件）
	 */
	public static boolean burstOnFluidEntry(ServerLevel level, ThrowingDiscEntity disc, PotionDiscData data) {
		if (data == null || data.entries().isEmpty()) {
			return false;
		}
		Fluid fluid = fluidIn(level, disc.getBoundingBox());
		if (fluid == null) {
			return false;
		}
		Vec3 center = disc.position();
		double radius = FLUID_BURST_RADIUS;
		AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
				center.x + radius, center.y + radius, center.z + radius);
		double radiusSqr = radius * radius;

		int color = PotionContents.EMPTY.getColor();
		boolean colorChosen = false;
		for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box)) {
			if (!entity.isAffectedByPotions()) {
				continue;
			}
			// 以「半径 1.5 格」为准，不按包围盒相交算 —— 大体积生物也要中心进圈才吃。
			if (entity.getBoundingBox().getCenter().distanceToSqr(center) > radiusSqr) {
				continue;
			}
			// 必须和飞盘泡在同一片流体里；岸上 / 船上的生物不受影响。
			if (!isInSameFluid(level, entity.getBoundingBox(), fluid)) {
				continue;
			}
			for (PotionDiscData.Entry entry : data.entries()) {
				if (entry.charges() <= 0 || entry.pending()) {
					continue;
				}
				if (!colorChosen) {
					color = entry.potion().getColor();
					colorChosen = true;
				}
				// scale = 1.0：全额时长，不做距离衰减；同效果会由 addEffect 累加时间。
				applyTo(level, disc, disc.getOwner(), entity, entry.potion(), 1.0D);
			}
		}

		// 视听反馈：和喷溅药水破瓶一样，让玩家知道药水在流体里炸开了。
		level.playSound(null, center.x, center.y, center.z,
				SoundEvents.SPLASH_POTION_BREAK, SoundSource.NEUTRAL, 1.0F, 1.0F);
		level.levelEvent(2002, BlockPos.containing(center), color);
		return true;
	}

	/** 这个包围盒碰到的第一种流体；没有流体时返回 {@code null}。 */
	public static Fluid fluidIn(ServerLevel level, AABB box) {
		BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
		BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			FluidState state = level.getFluidState(pos);
			if (!state.isEmpty() && state.getHeight(level, pos) > 0.0F) {
				return state.getType();
			}
		}
		return null;
	}

	/** 这个包围盒是不是泡在指定流体里（按 {@code FluidType} 判，水源 / 流动水算同一种）。 */
	private static boolean isInSameFluid(ServerLevel level, AABB box, Fluid fluid) {
		var fluidType = fluid.getFluidType();
		BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
		BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			FluidState state = level.getFluidState(pos);
			if (!state.isEmpty() && state.getHeight(level, pos) > 0.0F
					&& state.getType().getFluidType() == fluidType) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 哪些主体使用药水飞盘时<b>不扣残留量</b>（效果照常生效）：
	 * <ul>
	 *   <li>创造模式玩家本人 / 主人是创造玩家的驯服生物（{@link CreativeOwner}）；</li>
	 *   <li>其它<b>生物</b>（怪物 / 中立生物 / 非玩家驯服的狼）—— 玩家要求；</li>
	 *   <li>例外：<b>玩家驯服的狼</b>照常消耗，它替玩家叼盘出手时与玩家本人同口径。</li>
	 * </ul>
	 */
	private static boolean noPotionConsume(Entity owner) {
		if (CreativeOwner.hasInfiniteMaterials(owner)) {
			return true;
		}
		if (owner instanceof Mob mob) {
			return !(mob instanceof Wolf wolf && wolf.isTame());
		}
		return false;
	}

	/** 只扣 {@code which} 判定为 true 的条目，并写回飞盘的同步栈。 */
	private static void spendEntries(ThrowingDiscEntity disc, PotionDiscData data,
			java.util.function.IntPredicate which) {
		// ★ 玩家要求：药水效果照常释放，但<b>不消耗残留量</b>的主体：
		//   创造模式玩家本人 / 主人是创造模式玩家的狗 / 普通生物
		//   （玩家驯服的狼除外 —— 它替主人出手时照常消耗）。
		if (noPotionConsume(disc.getOwner())) {
			return;
		}
		ItemStack stack = disc.getDiscStack();
		if (stack.isEmpty()) {
			return;
		}
		stack.set(full_funny.init.FullFunnyModDataComponents.POTION_DISC.get(), data.spendMatching(which));
		disc.setDiscStack(stack);
	}

	/**
	 * 单条药水效果按形态作用。
	 *
	 * <p>喷溅形 = 在命中点<b>释放</b>一次喷溅（范围带距离衰减 + 原版破瓶音与药水色水花）；
	 * 滞留形 = 生成区域效果云；饮用形 = 只给命中的那一只生物挂效果（撞方块不作用）。
	 *
	 * @param source    效果归属的实体（扔出去的飞盘 / 环绕体 / 主人）
	 * @param discStack 这枚飞盘的物品栈（只用来按射程算范围）
	 * @param onEntity  {@code true} = 命中生物；{@code false} = 命中点（饮用形不作用）
	 */
	private static void applyEntry(ServerLevel level, Entity source, Entity owner, ItemStack discStack,
			LivingEntity target, Vec3 hitPos, PotionDiscData.Entry entry, boolean onEntity) {
		if (entry.isSplash()) {
			// ★ 喷溅形：命中生物 / 撞方块都「释放」——以命中点为中心的范围作用。
			//   之前误改成「只给单体挂效果、撞方块什么都不做」，玩家反馈「碰到方块和生物时
			//   都没有释放」，这里恢复原版喷溅语义（含音效与药水色粒子）。
			splash(level, source, owner, entry.potion(), hitPos,
					areaRange(discStack, VANILLA_SPLASH_RANGE));
		} else if (entry.isLingering()) {
			lingering(level, source, owner, entry.potion(), hitPos,
					areaRange(discStack, VANILLA_CLOUD_RADIUS));
		} else if (onEntity && target != null) {
			// 饮用形：只挂单体效果
			applyTo(level, source, owner, target, entry.potion(), 1.0D);
		}
	}

	/** 单体挂效果：瞬间效果按原版 {@code applyInstantenousEffect}，其余 {@code addEffect}。 */
	private static void applyTo(ServerLevel level, Entity source, Entity owner,
			LivingEntity target, PotionContents contents, double scale) {
		for (MobEffectInstance effect : contents.getAllEffects()) {
			if (effect.getEffect().value().isInstantenous()) {
				effect.getEffect().value().applyInstantenousEffect(
						level, source, owner, target, effect.getAmplifier(), scale);
			} else {
				MobEffectInstance copy = new MobEffectInstance(effect.getEffect(),
						effect.mapDuration(d -> (int) (d * scale + 0.5D)),
						effect.getAmplifier(), effect.isAmbient(), effect.isVisible());
				if (!copy.endsWithin(20)) {
					target.addEffect(copy, source);
				}
			}
		}
	}

	/** 喷溅：以命中点为中心、按飞盘射程缩放的球内所有生物挂效果（带距离衰减）。 */
	private static void splash(ServerLevel level, Entity source, Entity owner,
			PotionContents contents, Vec3 center, double radius) {
		// ★ 与 {@code ThrownPotion#splash} 同一套「释放」反馈：
		//   破瓶音 + 2002 号世界事件（参数是药水颜色，客户端会喷一圈对应颜色的水花）。
		//   之前这里只有范围判定、没有任何音画，玩家看到的就只是「碰上去什么都没发生」。
		level.playSound(null, center.x, center.y, center.z,
				SoundEvents.SPLASH_POTION_BREAK, SoundSource.NEUTRAL, 1.0F, 1.0F);
		level.levelEvent(2002, BlockPos.containing(center), contents.getColor());

		AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
				center.x + radius, center.y + radius, center.z + radius);
		List<LivingEntity> targets = new ArrayList<>(level.getEntitiesOfClass(LivingEntity.class, box));
		for (LivingEntity entity : targets) {
			if (!entity.isAffectedByPotions()) {
				continue;
			}
			double dist = center.distanceTo(entity.getBoundingBox().getCenter());
			if (dist > radius) {
				continue;
			}
			double scale = 1.0D - dist / radius;
			applyTo(level, source, owner, entity, contents, scale);
		}
	}

	/** 滞留：在命中点生成区域效果云（半径按飞盘射程缩放）。 */
	private static void lingering(ServerLevel level, Entity source, Entity owner,
			PotionContents contents, Vec3 center, double radius) {
		AreaEffectCloud cloud = new AreaEffectCloud(level, center.x, center.y, center.z);
		if (owner instanceof LivingEntity living) {
			cloud.setOwner(living);
		}
		float r = (float) Math.max(0.5D, radius);
		cloud.setRadius(r);
		cloud.setRadiusOnUse(-0.5F);
		cloud.setDuration(CLOUD_DURATION);
		cloud.setWaitTime(10);
		cloud.setRadiusPerTick(-r / CLOUD_DURATION);
		cloud.setPotionContents(contents);
		level.addFreshEntity(cloud);
	}
}
