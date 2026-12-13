package full_funny.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

import full_funny.init.FullFunnyModDataComponents;
import full_funny.item.ThrowingDiscItem;
import full_funny.potion.PotionDiscData;
import full_funny.potion.PotionDiscEffects;

/**
 * <b>药水 + 飞盘 ⇒ 药水飞盘</b>（工作台无序，保留飞盘全部属性与物品名称）。
 *
 * <h3>规则（玩家指定）</h3>
 * <ul>
 *   <li><b>1 枚飞盘</b>（{@link ThrowingDiscItem} 系）+ <b>1~N 瓶药水</b>
 *       （饮用 / 喷溅 / 滞留三种皆可）；</li>
 *   <li>产物 = 那枚飞盘的副本 —— 耐久、附魔、<b>物品名称原样保留</b>（{@code copyWithCount(1)}）；</li>
 *   <li>★ <b>一条一效果</b>：一瓶药水若带多种状态效果，合成时<b>拆成多个条目</b>——
 *       每个条目只有一种药水形态 + 一种状态效果（玩家指定）；</li>
 *   <li>★ <b>效果条目叠加</b>：每瓶药水往已有的 {@code POTION_DISC} 数据里追加条目 ——
 *       已经带药水效果的飞盘再合一次，旧条目保留、新条目追加；<b>若已有条目与新增条目的
 *       效果种类 / 等级 / 时长 / 形态完全一致，则不再追加，直接给那一条加残留量</b>；</li>
 *   <li>★ <b>不改物品名</b>：合成出来仍叫「铁飞盘 / 钻石飞盘」等原名，药水信息在 tooltip 单独显示；</li>
 *   <li>★ <b>返还空瓶</b>：每瓶参与合成的药水在剩余物格留一个 {@link Items#GLASS_BOTTLE}。</li>
 * </ul>
 */
public class PotionDiscRecipe extends CustomRecipe {

	/** 无状态配方，与别的特殊配方同一个单例写法。 */
	public static final PotionDiscRecipe INSTANCE = new PotionDiscRecipe();
	public static final MapCodec<PotionDiscRecipe> MAP_CODEC = MapCodec.unit(INSTANCE);
	public static final StreamCodec<RegistryFriendlyByteBuf, PotionDiscRecipe> STREAM_CODEC = StreamCodec.unit(INSTANCE);
	public static final RecipeSerializer<PotionDiscRecipe> SERIALIZER = new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	private PotionDiscRecipe() {
	}

	@Override
	public boolean matches(CraftingInput input, Level level) {
		return findDisc(input) != null && !potions(input).isEmpty() && onlyDiscAndPotions(input);
	}

	@Override
	public ItemStack assemble(CraftingInput input) {
		ItemStack disc = findDisc(input);
		if (disc == null) {
			return ItemStack.EMPTY;
		}
		List<ItemStack> potions = potions(input);
		if (potions.isEmpty()) {
			return ItemStack.EMPTY;
		}

		// ★ 保留飞盘全部属性：直接在飞盘副本上写组件，不动耐久 / 附魔 / 原命名。
		ItemStack result = disc.copyWithCount(1);
		// ★ 叠加：先取飞盘上已有的条目（可能是老药水飞盘），再按「同类型效果」分组追加。
		// ★ 一条一效果：已有飞盘上的多效果条目先拆开，新合成的药水也按单个效果拆。
		//   每个条目最终 = 一种药水形态 + 一种状态效果。
		List<PotionDiscData.Entry> entries = new ArrayList<>();
		PotionDiscData existing = result.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (existing != null) {
			for (PotionDiscData.Entry old : existing.entries()) {
				entries.addAll(splitEntry(old));
			}
		}

		// ★ 同类型药水效果（形态 + 单个效果种类 / 等级）先加总时长，再统一 ÷15 秒。
		//   逐瓶各算一次余数会生成 N 条独立的多余条目，而且已有同类主条目时旧 / 新余数
		//   双双丢失；分组累加后只除一次，只留一条多余条目，总量也不会丢。
		List<BrewGroup> groups = new ArrayList<>();
		for (ItemStack potion : potions) {
			byte form = formOf(potion);
			PotionContents contents = potion.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
			if (!contents.hasEffects()) {
				continue;
			}
			// 一瓶药水可能有多种状态效果：逐个拆开，各自成一条。
			for (PotionContents single : splitContents(contents)) {
				BrewGroup group = null;
				for (BrewGroup candidate : groups) {
					if (candidate.form == form && sameEffectKinds(candidate.sample, single)) {
						group = candidate;
						break;
					}
				}
				if (group == null) {
					group = new BrewGroup(form, single);
					groups.add(group);
				}
				group.totalTicks += PotionDiscEffects.representativeTicks(single);
				if (PotionDiscEffects.hasInstantEffect(single)) {
					group.instantCount++;
				}
			}
		}

		for (BrewGroup group : groups) {
			PotionContents sample = group.sample;
			int pending = indexOfPending(entries, group.form, sample);

			// ★ 玩家要求：新余数和飞盘上「原有多余时长」叠加；叠加满 15 秒就转 1 次到主条目，
			//   新的多余时长 = (多余1 + 多余2) - 15 秒。
			int oldRemainderTicks = pending >= 0
					? PotionDiscEffects.representativeTicks(entries.get(pending).potion()) : 0;
			int pool = group.totalTicks + oldRemainderTicks;
			int addedCharges = pool / PotionDiscEffects.CHARGE_TICKS + group.instantCount;
			int remainderTicks = pool % PotionDiscEffects.CHARGE_TICKS;

			// 短于 15 秒的纯时长药水保持原时长给 1 次，不拆出多余条目。
			boolean shortBrew = pool < PotionDiscEffects.CHARGE_TICKS && group.instantCount == 0;
			if (shortBrew) {
				addedCharges = 1;
				remainderTicks = 0;
			}

			// ★ 主条目「一次命中」的内容：
			//   短 brew 保持单瓶原时长；其余一律给满 15 秒（不能沿用单瓶 sample 的短时长，
			//   否则 4 瓶×5 秒会算成主条目 5 秒 + 多余 5 秒，总量从 20 秒缩水成 10 秒）。
			PotionContents charge = shortBrew ? sample : PotionDiscEffects.fullChargeContents(sample);
			int normal = indexOfSameEffects(entries, group.form, charge);

			if (addedCharges > 0) {
				if (normal >= 0) {
					PotionDiscData.Entry old = entries.get(normal);
					entries.set(normal, new PotionDiscData.Entry(
							old.charges() + addedCharges, old.form(), old.potion()));
				} else {
					entries.add(new PotionDiscData.Entry(addedCharges, group.form, charge));
				}
			}

			if (remainderTicks > 0) {
				PotionContents remainder = PotionDiscEffects.remainderForTicks(sample, remainderTicks);
				if (remainder != null) {
					if (pending >= 0) {
						entries.set(pending, new PotionDiscData.Entry(1, group.form, remainder, true));
					} else {
						entries.add(new PotionDiscData.Entry(1, group.form, remainder, true));
					}
				}
			} else if (pending >= 0) {
				entries.remove(pending);
			}
		}

		if (entries.isEmpty()) {
			return ItemStack.EMPTY;
		}
		// ★ 收口：转正 + 合并重复多余条目（玩家反馈「多余条目不会减少 / 转正」）。
		result.set(FullFunnyModDataComponents.POTION_DISC.get(),
				new PotionDiscData(List.copyOf(entries)).normalize());
		return result;
	}

	/**
	 * ★ 玩家要求：<b>只有饮用形药水</b>（{@link Items#POTION}）合成后留下空玻璃瓶；
	 * 喷溅 / 滞留药水不返还。
	 */
	@Override
	public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
		NonNullList<ItemStack> remaining = NonNullList.withSize(input.size(), ItemStack.EMPTY);
		for (int i = 0; i < input.size(); i++) {
			if (input.getItem(i).is(Items.POTION)) {
				remaining.set(i, new ItemStack(Items.GLASS_BOTTLE));
			}
		}
		return remaining;
	}

	@Override
	public RecipeSerializer<PotionDiscRecipe> getSerializer() {
		return SERIALIZER;
	}

	/**
	 * ★ 把一份可能含多种状态效果的药水内容拆成若干「单效果」内容。
	 * 每个返回值只带一种状态效果，保留原等级 / 颜色 / 自定义名；无效果时返回空列表。
	 */
	private static List<PotionContents> splitContents(PotionContents contents) {
		List<PotionContents> out = new ArrayList<>();
		for (MobEffectInstance effect : contents.getAllEffects()) {
			out.add(new PotionContents(Optional.empty(), contents.customColor(),
					List.of(effect), contents.customName()));
		}
		return out;
	}

	/**
	 * ★ 把一个已有条目拆成若干「单效果」条目（形态 / 残余量 / pending 原样保留）。
	 * 本来就是单效果的条目原样返回，避免无谓重建。
	 */
	private static List<PotionDiscData.Entry> splitEntry(PotionDiscData.Entry entry) {
		PotionContents potion = entry.potion();
		int effectCount = 0;
		for (MobEffectInstance ignored : potion.getAllEffects()) {
			effectCount++;
		}
		if (effectCount <= 1) {
			return List.of(entry);
		}
		List<PotionDiscData.Entry> out = new ArrayList<>();
		for (PotionContents single : splitContents(potion)) {
			out.add(new PotionDiscData.Entry(entry.charges(), entry.form(), single, entry.pending()));
		}
		return out;
	}

	/** 一组「同类型药水效果」：形态 + 效果种类 / 等级（不比时长），时长在这里累加。 */
	private static final class BrewGroup {
		final byte form;
		final PotionContents sample;
		int totalTicks;
		int instantCount;

		BrewGroup(byte form, PotionContents sample) {
			this.form = form;
			this.sample = sample;
		}
	}

	/** 找同形态、同效果种类 / 等级的 pending（多余）条目；不比时长。 */
	private static int indexOfPending(List<PotionDiscData.Entry> entries, byte form,
			PotionContents potion) {
		for (int i = 0; i < entries.size(); i++) {
			PotionDiscData.Entry entry = entries.get(i);
			if (entry.pending() && entry.form() == form && sameEffectKinds(entry.potion(), potion)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * 两份药水内容的「效果种类 + 等级」是否一致（<b>不比时长</b>）。
	 *
	 * <p>用于把「同类但时长不同」的多瓶药水归到同一组累加，以及匹配多余条目
	 *（多余条目的时长是被压过的余数，自然不能和整瓶药水比时长）。
	 */
	private static boolean sameEffectKinds(PotionContents a, PotionContents b) {
		List<MobEffectInstance> left = new ArrayList<>();
		a.getAllEffects().forEach(left::add);
		List<MobEffectInstance> right = new ArrayList<>();
		b.getAllEffects().forEach(right::add);
		if (left.size() != right.size()) {
			return false;
		}
		boolean[] used = new boolean[right.size()];
		for (MobEffectInstance x : left) {
			boolean found = false;
			for (int j = 0; j < right.size(); j++) {
				if (used[j]) {
					continue;
				}
				MobEffectInstance y = right.get(j);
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

	/**
	 * 在已有条目里找「与将要新增的这条完全等价」的那一条。
	 *
	 * <p>等价的口径（玩家指定）：<b>触发形态相同</b>（饮用 / 喷溅 / 滞留），且
	 * <b>每条效果的种类、等级、时长都一致</b>；条数也要一致。
	 *
	 * @return 命中的下标；没有等价条目返回 {@code -1}
	 */
	private static int indexOfSameEffects(List<PotionDiscData.Entry> entries, byte form,
			PotionContents potion) {
		for (int i = 0; i < entries.size(); i++) {
			PotionDiscData.Entry entry = entries.get(i);
			// 多余条目是被锁住的余量，不参与「相同条目合并」。
			if (entry.pending()) {
				continue;
			}
			if (entry.form() == form && sameEffects(entry.potion(), potion)) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * 两份药水内容的「效果集合」是否完全相同。
	 *
	 * <p>不直接比 {@link PotionContents#equals(Object)}：那还会比 {@code potion} 这个
	 * 原版药水 id 与自定义颜色 —— 同一份效果从「原版药水」和「自定义效果」两条路写进来
	 * 会判成不同。玩家要的是<b>按实际效果比</b>，所以这里逐条配效果 / 等级 / 时长。
	 */
	private static boolean sameEffects(PotionContents a, PotionContents b) {
		List<MobEffectInstance> left = new ArrayList<>();
		a.getAllEffects().forEach(left::add);
		List<MobEffectInstance> right = new ArrayList<>();
		b.getAllEffects().forEach(right::add);
		if (left.size() != right.size()) {
			return false;
		}
		boolean[] used = new boolean[right.size()];
		for (MobEffectInstance x : left) {
			boolean found = false;
			for (int j = 0; j < right.size(); j++) {
				if (used[j]) {
					continue;
				}
				MobEffectInstance y = right.get(j);
				if (x.getEffect().equals(y.getEffect())
						&& x.getAmplifier() == y.getAmplifier()
						&& x.getDuration() == y.getDuration()) {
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

	private static byte formOf(ItemStack potion) {		if (potion.is(Items.LINGERING_POTION)) {
			return PotionDiscData.LINGERING;
		}
		if (potion.is(Items.SPLASH_POTION)) {
			return PotionDiscData.SPLASH;
		}
		return PotionDiscData.DRINK;
	}

	/** 输入里所有药水（饮用 / 喷溅 / 滞留），按槽位顺序。 */
	private static List<ItemStack> potions(CraftingInput input) {
		List<ItemStack> found = new ArrayList<>();
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getItem(i);
			if (isPotion(stack)) {
				found.add(stack);
			}
		}
		return found;
	}

	/** 所有非空槽必须正好是「飞盘 + 药水」，不允许夹带其它物品。 */
	private static boolean onlyDiscAndPotions(CraftingInput input) {
		int discs = 0;
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getItem(i);
			if (stack.isEmpty()) {
				continue;
			}
			if (stack.getItem() instanceof ThrowingDiscItem) {
				discs++;
			} else if (!isPotion(stack)) {
				return false;
			}
		}
		return discs == 1;
	}

	private static boolean isPotion(ItemStack stack) {
		return !stack.isEmpty() && (stack.is(Items.POTION) || stack.is(Items.SPLASH_POTION)
				|| stack.is(Items.LINGERING_POTION));
	}

	private static ItemStack findDisc(CraftingInput input) {
		ItemStack found = null;
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getItem(i);
			if (!stack.isEmpty() && stack.getItem() instanceof ThrowingDiscItem) {
				if (found != null) {
					return null;
				}
				found = stack;
			}
		}
		return found;
	}
}
