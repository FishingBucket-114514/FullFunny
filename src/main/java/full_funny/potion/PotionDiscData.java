package full_funny.potion;

import java.util.ArrayList;
import java.util.List;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.alchemy.PotionContents;

/**
 * <b>「药水飞盘」的数据组件内容</b>：药水与飞盘合成后写进飞盘里，随物品存档 / 同步。
 *
 * <h2>多条目（玩家要求：效果可以叠加）</h2>
 * <p>一枚飞盘可以同时带<b>多条药水效果</b>，每条是一个 {@link Entry}：
 * <ul>
 *   <li>{@link Entry#charges()} —— 这一条的残余量。每次命中生物 / 撞方块，<b>所有条目一起 -1</b>；</li>
 *   <li>{@link Entry#form()} —— 这一条的形态：{@link #DRINK} / {@link #SPLASH} / {@link #LINGERING}；</li>
 *   <li>{@link Entry#potion()} —— 原版 {@link PotionContents}，装着实际效果列表。</li>
 * </ul>
 * <p>★ 残余量扣到 0 的条目<b>直接从列表里移除</b>（视为不存在，tooltip 也不再显示这一行）；
 * 全部条目都没了 ⇒ {@link #entries()} 为空，数据组件仍在但不再产生任何效果。
 *
 * <p>用原版 {@code PotionContents} 而不是自己存一串效果：它是 26.1.2 药水物品的<b>唯一</b>权威数据，
 * 自带 CODEC / STREAM_CODEC，可直接进数据组件，多效果药水（神龟等）与自定义药水都能原样带过来。
 *
 * <p><b>旧档兼容</b>：早期版本是扁平的 {@code {charges, form, potion}} 单条格式；{@link #CODEC}
 * 先试新的 {@code {entries:[...]}}，失败再退回旧格式并包成单条，老存档里的药水飞盘不会失效。
 */
public record PotionDiscData(List<Entry> entries) {

	/** 饮用形：命中生物时只给目标挂效果。 */
	public static final byte DRINK = 0;
	/** 喷溅形：命中时按飞盘射程范围挂效果。 */
	public static final byte SPLASH = 1;
	/** 滞留形：命中时生成区域效果云。 */
	public static final byte LINGERING = 2;

	/**
	 * 一条药水效果记录：残余量 + 形态 + 药水内容。
	 */
	public record Entry(int charges, byte form, PotionContents potion, boolean pending) {

		/** 旧格式的三参构造：普通条目（非多余条目）。 */
		public Entry(int charges, byte form, PotionContents potion) {
			this(charges, form, potion, false);
		}

		public static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
				Codec.INT.fieldOf("charges").forGetter(Entry::charges),
				Codec.BYTE.fieldOf("form").forGetter(Entry::form),
				PotionContents.CODEC.fieldOf("potion").forGetter(Entry::potion),
				Codec.BOOL.optionalFieldOf("pending", false).forGetter(Entry::pending)
		).apply(instance, Entry::new));

		public static final StreamCodec<RegistryFriendlyByteBuf, Entry> STREAM_CODEC =
				StreamCodec.composite(
						ByteBufCodecs.VAR_INT, Entry::charges,
						ByteBufCodecs.BYTE, Entry::form,
						PotionContents.STREAM_CODEC, Entry::potion,
						ByteBufCodecs.BOOL, Entry::pending,
						Entry::new);

		/** 这一条扣 1 点；返回 {@code null} 表示已耗尽、应当从列表移除。 */
		public Entry spend() {
			int left = this.charges - 1;
			return left > 0 ? new Entry(left, this.form, this.potion, this.pending) : null;
		}

		/** 解锁「多余条目」（主条目耗尽后由 {@link #spendMatching} 调用）。 */
		public Entry unlock() {
			return this.pending ? new Entry(this.charges, this.form, this.potion, false) : this;
		}

		public boolean isSplash() {
			return this.form == SPLASH;
		}

		public boolean isLingering() {
			return this.form == LINGERING;
		}
	}

	/** 新格式：多个条目。 */
	private static final Codec<PotionDiscData> LIST_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Entry.CODEC.listOf().fieldOf("entries").forGetter(PotionDiscData::entries)
	).apply(instance, PotionDiscData::new));

	/** 旧格式：扁平单条 → 包成一条。只用于读老存档，Always 以新格式写回。 */
	private static final Codec<PotionDiscData> LEGACY_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("charges").forGetter(d -> d.entries().isEmpty() ? 0 : d.entries().get(0).charges()),
			Codec.BYTE.fieldOf("form").forGetter(d -> d.entries().isEmpty() ? DRINK : d.entries().get(0).form()),
			PotionContents.CODEC.fieldOf("potion")
					.forGetter(d -> d.entries().isEmpty() ? PotionContents.EMPTY : d.entries().get(0).potion())
	).apply(instance, (c, f, p) -> new PotionDiscData(List.of(new Entry(c, f, p)))));

	public static final Codec<PotionDiscData> CODEC = Codec.either(LIST_CODEC, LEGACY_CODEC)
			.xmap(either -> either.map(d -> d, d -> d), Either::left);

	public static final StreamCodec<RegistryFriendlyByteBuf, PotionDiscData> STREAM_CODEC =
			StreamCodec.composite(
					ByteBufCodecs.<RegistryFriendlyByteBuf, Entry>list().apply(Entry.STREAM_CODEC),
					PotionDiscData::entries,
					PotionDiscData::new);

	/**
	 * 所有条目各扣 1 点残余量；<b>扣到 0 的条目直接移除</b>（不再是这条记录）。
	 */
	public PotionDiscData spend() {
		return spendMatching(index -> true);
	}

	/**
	 * <b>只让指定条目</b>各扣 1 点残余量，其余条目原样保留。
	 *
	 * <p>玩家要求「饮用形条目的药水只在<b>真正造成伤害</b>时才释放并扣残留量」——
	 * 撞方块那一下只有喷溅 / 滞留形真的生效，饮用形不该被白白扣掉，所以需要这种
	 * 按条目挑着扣的写法（全扣走 {@link #spend()} 就行）。
	 *
	 * @param which 入参是条目下标，返回 {@code true} 表示这一条要扣 1
	 */
	public PotionDiscData spendMatching(java.util.function.IntPredicate which) {
		List<Entry> next = new ArrayList<>();
		for (int i = 0; i < this.entries.size(); i++) {
			Entry e = this.entries.get(i);
			if (!which.test(i)) {
				next.add(e);
				continue;
			}
			Entry left = e.spend();
			if (left != null) {
				next.add(left);
			}
		}
		// ★ 统一收口：转正 + 合并重复多余条目（见 normalize()）。
		return normalizeList(next);
	}

	/**
	 * <b>收口处理</b>：让数据在任何变更后都保持两条不变量（玩家反馈的两个 BUG 都在这里修）。
	 *
	 * <ol>
	 *   <li><b>按配对转正</b>：每条「多余条目」只要找不到同形态、同效果种类 / 等级的
	 *       普通主条目（主条目已耗尽或本来就没有），就立刻解锁 —— 否则它会因为 pending
	 *       被跳过生效、又永远等不到对应主条目来触发解锁，形成死锁。仍存在对应主条目的
	 *       多余条目保持锁定，符合「主条目耗尽后子条目才生效」的设定；</li>
	 *   <li><b>多余条目去重复</b>：同形态、同效果种类 / 等级的多余条目合并成一条
	 *       （残留量相加、时长取最长），避免反复合成把「多余」越积越多。</li>
	 * </ol>
	 *
	 * <p>这是纯函数：返回新的数据，入参不变。调用方负责把结果写回物品栈。
	 */
	public PotionDiscData normalize() {
		return normalizeList(new ArrayList<>(this.entries));
	}

	/**
	 * <b>强制把所有「多余条目」转正</b>（pending ⇒ false）。
	 *
	 * <p>与 {@link #normalize()} 的条件转正不同：这是给「玩家在管理界面主动删除」用的——
	 * 删掉一部分后，剩下的多余条目不再需要等到主条目全部耗尽，直接解锁可用。
	 * 纯函数，返回新数据；调用方负责写回物品栈。
	 */
	public PotionDiscData unlockAll() {
		List<Entry> next = new ArrayList<>();
		for (Entry e : this.entries) {
			next.add(e.unlock());
		}
		return new PotionDiscData(List.copyOf(next));
	}

	/** 对可变列表做 {@link #normalize()} 的两步处理，返回不可变结果。 */
	private static PotionDiscData normalizeList(List<Entry> list) {
		// ① 先合并重复的多余条目（同形态 + 同效果种类/等级 ⇒ 一条）。
		//    必须先合并再转正：否则两条同效果的多余条目会各自变成普通条目，
		//    留下重复行，且「多余条目不会减少」的 BUG 会复现。
		List<Entry> merged = new ArrayList<>();
		for (Entry e : list) {
			if (e.charges() <= 0) {
				continue;
			}
			if (!e.pending()) {
				merged.add(e);
				continue;
			}
			int at = -1;
			for (int i = 0; i < merged.size(); i++) {
				Entry other = merged.get(i);
				if (other.pending() && sameKind(other.potion(), e.potion()) && other.form() == e.form()) {
					at = i;
					break;
				}
			}
			if (at < 0) {
				merged.add(e);
			} else {
				Entry other = merged.get(at);
				int longerTicks = Math.max(representativeTicks(other.potion()), representativeTicks(e.potion()));
				merged.set(at, new Entry(other.charges() + e.charges(), other.form(),
						withDuration(other.potion(), longerTicks), true));
			}
		}

		// ② 按配对转正：每条多余条目若找不到同形态、同效果种类/等级的普通主条目，
		//    说明主条目已耗尽（或本来就没有），立即解锁。
		//    ★ 不能沿用旧的「列表里还有任何普通条目就全部锁住」——效果完全不同的
		//      普通条目（如虚弱）会让其他效果的多余条目永远等不到转正，形成死锁。
		for (int i = 0; i < merged.size(); i++) {
			Entry pending = merged.get(i);
			if (!pending.pending()) {
				continue;
			}
			boolean hasMain = false;
			for (Entry other : merged) {
				if (!other.pending() && other.charges() > 0
						&& other.form() == pending.form()
						&& sameKind(other.potion(), pending.potion())) {
					hasMain = true;
					break;
				}
			}
			if (!hasMain) {
				merged.set(i, pending.unlock());
			}
		}
		return new PotionDiscData(List.copyOf(merged));
	}

	/** 效果种类 / 等级是否一致（忽略时长）。与配方里的 sameEffectKinds 同口径。 */
	private static boolean sameKind(net.minecraft.world.item.alchemy.PotionContents a,
			net.minecraft.world.item.alchemy.PotionContents b) {
		List<net.minecraft.world.effect.MobEffectInstance> left = new ArrayList<>();
		a.getAllEffects().forEach(left::add);
		List<net.minecraft.world.effect.MobEffectInstance> right = new ArrayList<>();
		b.getAllEffects().forEach(right::add);
		if (left.size() != right.size()) {
			return false;
		}
		boolean[] used = new boolean[right.size()];
		for (net.minecraft.world.effect.MobEffectInstance x : left) {
			boolean found = false;
			for (int j = 0; j < right.size(); j++) {
				if (used[j]) {
					continue;
				}
				net.minecraft.world.effect.MobEffectInstance y = right.get(j);
				if (x.getEffect().equals(y.getEffect()) && x.getAmplifier() == y.getAmplifier()) {
					used[j] = true;
					found = true;
					break;
				}
			}
			if (!found) {
				return false;
			}
		}
		return true;
	}

	private static int representativeTicks(net.minecraft.world.item.alchemy.PotionContents contents) {
		int max = 0;
		for (net.minecraft.world.effect.MobEffectInstance effect : contents.getAllEffects()) {
			if (!effect.isInfiniteDuration()) {
				max = Math.max(max, effect.getDuration());
			}
		}
		return max;
	}

	private static net.minecraft.world.item.alchemy.PotionContents withDuration(
			net.minecraft.world.item.alchemy.PotionContents source, int ticks) {
		List<net.minecraft.world.effect.MobEffectInstance> scaled = new ArrayList<>();
		for (net.minecraft.world.effect.MobEffectInstance effect : source.getAllEffects()) {
			scaled.add(effect.isInfiniteDuration() ? effect
					: new net.minecraft.world.effect.MobEffectInstance(effect.getEffect(), ticks,
							effect.getAmplifier(), effect.isAmbient(), effect.isVisible(), effect.showIcon()));
		}
		return new net.minecraft.world.item.alchemy.PotionContents(
				java.util.Optional.empty(), source.customColor(), scaled, source.customName());
	}

	/** 是否还有任何可用条目（残余量 &gt; 0 且不是被锁住的多余条目）。 */
	public boolean hasUsable() {
		for (Entry e : this.entries) {
			if (e.charges() > 0 && !e.pending()) {
				return true;
			}
		}
		return false;
	}

	public boolean isEmpty() {
		return this.entries.isEmpty();
	}
}
