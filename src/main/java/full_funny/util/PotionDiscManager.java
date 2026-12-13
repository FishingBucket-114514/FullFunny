package full_funny.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.InteractionHand;

import full_funny.init.FullFunnyModDataComponents;
import full_funny.potion.PotionDiscData;

/**
 * <b>药水飞盘「药水管理界面」的服务端逻辑</b>。
 *
 * <p>玩家在界面里删除飞盘上的药水条目时，删下来的药水效果不会白白消失：
 * 只要玩家点选了背包格，这一格里的<b>箭矢</b>会转一组<b>药水箭</b>、<b>玻璃瓶</b>会转一瓶
 * <b>瓶装药水</b>；已存在的<b>各种药水 / 药水箭</b>则直接写入转过来的效果（与原效果合并）。
 * 没点选格子时就只是删除，不消耗背包物品。
 *
 * <p>删除本身是权威的：只在服务端改玩家手上那枚飞盘的 {@link PotionDiscData}。
 */
public final class PotionDiscManager {

	private PotionDiscManager() {
	}

	/**
	 * 删除指定条目，并把删下来的效果转成药水箭 / 瓶装药水。
	 *
	 * @param player 操作的玩家（服务端）
	 * @param hand   拿着飞盘的手
	 * @param indices 要删的条目下标（可以多个）
	 * @param doses  每条删除的剂量；{@code <=0} 时什么都不做，{@code >=} 该条残留 ⇒ 删掉整条
	 *               （Ctrl+A 全选左键会传极大值来整条处理所有条目）
	 * @param invSlots 玩家在界面点选的背包格子；非空时只把这些格子里的箭 / 瓶转换，
	 *                 留空 ⇒ 只删药水、<b>不转换任何物品</b>（玩家可能只想删掉不利效果）
	 * @return 是否真的删掉了东西
	 */
	public static boolean delete(Player player, InteractionHand hand, List<Integer> indices, int doses,
			List<Integer> invSlots) {
		ItemStack disc = player.getItemInHand(hand);
		if (disc.isEmpty()) {
			return false;
		}
		PotionDiscData data = disc.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || data.entries().isEmpty() || doses <= 0) {
			return false;
		}

		List<PotionDiscData.Entry> entries = new ArrayList<>(data.entries());
		List<MobEffectInstance> harvested = new ArrayList<>();
		boolean changed = false;

		// 从后往前删，避免下标偏移；收集被删条目的效果。
		List<Integer> sorted = new ArrayList<>(indices);
		sorted.removeIf(i -> i < 0 || i >= entries.size());
		sorted.sort(java.util.Comparator.reverseOrder());
		for (int index : sorted) {
			PotionDiscData.Entry entry = entries.get(index);
			if (entry.charges() <= 0) {
				continue;
			}
			collectEffects(entry.potion(), harvested);
			if (doses >= entry.charges()) {
				entries.remove(index);       // 整条删除
			} else {
				entries.set(index, new PotionDiscData.Entry(
						entry.charges() - doses, entry.form(), entry.potion(), entry.pending()));
			}
			changed = true;
		}

		if (!changed) {
			return false;
		}

		// 收口：先按多余态去重合并，再强制转正全部子条目（玩家要求：删完后剩下的子条目直接转正）。
		PotionDiscData next = new PotionDiscData(entries).normalize().unlockAll();
		if (next.entries().isEmpty()) {
			disc.remove(FullFunnyModDataComponents.POTION_DISC.get());
		} else {
			disc.set(FullFunnyModDataComponents.POTION_DISC.get(), next);
		}

		// 把删下来的效果装进玩家点选的那一格箭 / 瓶。没点选则什么都不转：
		// 玩家可能只是想把不利的药水效果删掉，不该平白消耗背包物品。
		if (!harvested.isEmpty() && invSlots != null && !invSlots.isEmpty()) {
			PotionContents potion = new PotionContents(Optional.empty(), Optional.empty(), harvested, Optional.empty());
			convertInventory(player.getInventory(), potion, new java.util.HashSet<>(invSlots));
		}
		return true;
	}

	/**
	 * 单独删除某一条里的一个子效果（界面里 {@code └} 行的删除键）。
	 *
	 * <p>以 {@link PotionContents#getAllEffects()} 的顺序为准：删掉下标 {@code childIndex}
	 * 的那一条，其余效果原样保留。重建时去掉基础 potion 引用、把剩余效果全部当作自定义效果，
	 * 这样新 contents 的 {@code getAllEffects()} 与界面看到的顺序完全一致，不会因基础效果叠加而错位。
	 * 若一条效果都不剩，则整条移除。
	 *
	 * <p>只有玩家点选了背包格子时才把删下来的效果转进那一格的箭 / 瓶；未点选则只删不转。
	 *
	 * @param entryIndex 条目下标
	 * @param childIndex 该条内子效果下标
	 * @return 是否真的删掉了东西
	 */
	public static boolean deleteChild(Player player, InteractionHand hand, int entryIndex, int childIndex,
			List<Integer> invSlots) {
		ItemStack disc = player.getItemInHand(hand);
		if (disc.isEmpty()) {
			return false;
		}
		PotionDiscData data = disc.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || entryIndex < 0 || entryIndex >= data.entries().size()) {
			return false;
		}

		List<PotionDiscData.Entry> entries = new ArrayList<>(data.entries());
		PotionDiscData.Entry entry = entries.get(entryIndex);
		List<MobEffectInstance> effects = new ArrayList<>();
		for (MobEffectInstance e : entry.potion().getAllEffects()) {
			effects.add(e);
		}
		if (childIndex < 0 || childIndex >= effects.size()) {
			return false;
		}

		MobEffectInstance removed = effects.remove(childIndex);
		PotionContents source = entry.potion();
		if (effects.isEmpty()) {
			entries.remove(entryIndex); // 一条效果都不剩 ⇒ 整条删除
		} else {
			PotionContents rebuilt = new PotionContents(Optional.empty(), source.customColor(),
					effects, source.customName());
			entries.set(entryIndex, new PotionDiscData.Entry(
					entry.charges(), entry.form(), rebuilt, entry.pending()));
		}

		PotionDiscData next = new PotionDiscData(entries).normalize().unlockAll();
		if (next.entries().isEmpty()) {
			disc.remove(FullFunnyModDataComponents.POTION_DISC.get());
		} else {
			disc.set(FullFunnyModDataComponents.POTION_DISC.get(), next);
		}

		// 只有玩家点选了背包格子，才把删下来的这一个效果转进那一格的箭 / 瓶。
		List<MobEffectInstance> harvested = new ArrayList<>();
		collectEffects(new PotionContents(Optional.empty(), Optional.empty(), List.of(removed), Optional.empty()),
				harvested);
		if (!harvested.isEmpty() && invSlots != null && !invSlots.isEmpty()) {
			PotionContents potion = new PotionContents(Optional.empty(), Optional.empty(), harvested, Optional.empty());
			convertInventory(player.getInventory(), potion, new java.util.HashSet<>(invSlots));
		}
		return true;
	}

	/**
	 * 把当前飞盘上的全部药水条目转移到另一个飞盘（背包 {@code targetSlot} 那格）。
	 *
	 * <p>是「移动」而非「复制」：目标拿到全部条目后，源飞盘移除药水数据组件。
	 * 目标若已有药水条目则追加在其后（再统一收口转正 / 去重）；目标必须是一枚飞盘，
	 * 且不能正好是源飞盘本身（手上那枚不在背包槽里，但做一次引用校验更稳妥）。
	 *
	 * @param targetSlot 目标飞盘在玩家背包里的格子下标
	 * @return 是否真的转移成功
	 */
	public static boolean transfer(Player player, InteractionHand hand, int targetSlot) {
		ItemStack source = player.getItemInHand(hand);
		if (source.isEmpty()) {
			return false;
		}
		PotionDiscData srcData = source.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (srcData == null || srcData.entries().isEmpty()) {
			return false;
		}

		Inventory inventory = player.getInventory();
		if (targetSlot < 0 || targetSlot >= inventory.getContainerSize()) {
			return false;
		}
		ItemStack target = inventory.getItem(targetSlot);
		if (!HeavyDiscReference.isThrowingDisc(target) || target == source) {
			return false;
		}

		// 目标已有条目 ⇒ 追加；然后统一收口（转正 + 多余去重）。
		List<PotionDiscData.Entry> merged = new ArrayList<>();
		PotionDiscData tgtData = target.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (tgtData != null) {
			merged.addAll(tgtData.entries());
		}
		merged.addAll(srcData.entries());
		target.set(FullFunnyModDataComponents.POTION_DISC.get(), new PotionDiscData(merged).normalize());

		// 源飞盘清空：转移完成。
		source.remove(FullFunnyModDataComponents.POTION_DISC.get());
		return true;
	}

	/**
	 * 把一份药水的效果并入 {@code out}：<b>按效果种类归并</b>（不看等级）。
	 *
	 * <p>★ 玩家要求（转移 BUG）：
	 * <ul>
	 *   <li><b>等级取最高</b>——同种效果即使等级不同也只留一条，等级取两者最大的；</li>
	 *   <li><b>时长相加</b>——同种效果的时长叠加，而不是取最长那条；</li>
	 *   <li><b>非即时效果保住时长</b>——重建时原样带上原时长，绝不因为等级合并被压成 0 / 20 刻
	 *       （否则 tooltip 会当成即时效果、不显示括号里的时长，命中时也被 {@code endsWithin(20)} 跳过）。</li>
	 * </ul>
	 *
	 * <p>无限时长（{@link MobEffectInstance#INFINITE_DURATION}）视为特殊值：任一源是无限 ⇒ 结果无限；
	 * 否则普通效果时长逐刻相加。
	 */
	private static void collectEffects(PotionContents contents, List<MobEffectInstance> out) {
		for (MobEffectInstance effect : contents.getAllEffects()) {
			int at = -1;
			for (int i = 0; i < out.size(); i++) {
				if (out.get(i).getEffect().equals(effect.getEffect())) {
					at = i;
					break;
				}
			}
			if (at < 0) {
				out.add(copyEffect(effect, effect.getDuration(), effect.getAmplifier()));
				continue;
			}
			MobEffectInstance existing = out.get(at);
			int amplifier = Math.max(existing.getAmplifier(), effect.getAmplifier());
			int duration = addDurations(existing.getDuration(), effect.getDuration());
			out.set(at, copyEffect(effect, duration, amplifier));
		}
	}

	/** 时长相加；任一方是无限时长则结果为无限。 */
	private static int addDurations(int a, int b) {
		int inf = MobEffectInstance.INFINITE_DURATION;
		if (a == inf || b == inf) {
			return inf;
		}
		return Math.max(0, a) + Math.max(0, b);
	}

	/** 以指定的时长 / 等级重建效果，其余属性（环境 / 可见 / 图标 / 混合状态）原样保留。 */
	private static MobEffectInstance copyEffect(MobEffectInstance src, int duration, int amplifier) {
		MobEffectInstance one = new MobEffectInstance(src.getEffect(), duration, amplifier,
				src.isAmbient(), src.isVisible(), src.showIcon());
		one.copyBlendState(src);
		return one;
	}

	/**
	 * 把删下来的效果转移到玩家点选的那一格：箭 → 药水箭、玻璃瓶 → 瓶装药水，
	 * 各种药水 / 药水箭则把效果并入原有内容。每组只取 1 个来转换，避免一次操作
	 * 消耗掉玩家整组资源。
	 *
	 * @param allowedSlots 非 null 时只处理这些格子（界面点选的）；null = 处理全部
	 */
	private static void convertInventory(Inventory inventory, PotionContents potion,
			java.util.Set<Integer> allowedSlots) {
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			// 玩家点选了格子 ⇒ 只在这些格子里转换；没点选则全部。
			if (allowedSlots != null && !allowedSlots.contains(i)) {
				continue;
			}
			ItemStack stack = inventory.getItem(i);
			if (stack.isEmpty()) {
				continue;
			}
			ItemStack converted = null;
			if (stack.is(Items.ARROW)) {
				converted = new ItemStack(Items.TIPPED_ARROW, 1);
				// ★ 玩家要求：转移到药水箭上的效果时长一律 1 秒（20 刻），即时效果同样按 1 秒处理。
				converted.set(DataComponents.POTION_CONTENTS, arrowContents(potion));
			} else if (stack.is(Items.GLASS_BOTTLE)) {
				converted = new ItemStack(Items.POTION, 1);
				converted.set(DataComponents.POTION_CONTENTS, potion);
			} else if (stack.is(Items.POTION) || stack.is(Items.SPLASH_POTION)
					|| stack.is(Items.LINGERING_POTION) || stack.is(Items.TIPPED_ARROW)) {
				converted = new ItemStack(stack.getItem(), 1);
				PotionContents merged = mergeContents(stack.get(DataComponents.POTION_CONTENTS), potion);
				// ★ 药水箭（含已有药箭的合并）：全部效果压成 1 秒；瓶装药水保持合并后的原时长。
				converted.set(DataComponents.POTION_CONTENTS,
						stack.is(Items.TIPPED_ARROW) ? arrowContents(merged) : merged);
			}
			if (converted != null) {
				// ★ 玩家要求：转移出来的药水箭不再对效果时长打折。
				//   原版药箭自带 POTION_DURATION_SCALE（命中施加 / tooltip 都读它，默认会缩短时长），
				//   这里显式写 1.0F 覆盖，让箭上的效果时长与飞盘上显示的完全一致。
				if (converted.is(Items.TIPPED_ARROW)) {
					converted.set(DataComponents.POTION_DURATION_SCALE, 1.0F);
				}
				stack.shrink(1);
				insert(inventory, converted, i);
			}
		}
	}

	/**
	 * ★ 药水箭专用时长口径（玩家 BUG 修复）：
	 *
	 * <p><b>非即时效果</b>（缓慢 / 抗性 / 力量等）保留源药水里的<b>真实时长</b>——
	 * 之前一刀切压成 20 刻（1 秒），恰好触发 {@code endsWithin(20)}：tooltip 不显示括号时长、
	 * 命中时也被 {@code !copy.endsWithin(20)} 跳过，看起来就像「非即时效果变成了即时效果、没有时长」。
	 * 现在原样保留时长，等级 / 颜色 / 自定义名 / 环境 / 可见 / 图标一并带上。
	 *
	 * <p>只有<b>即时效果</b>（瞬间伤害 / 瞬间治疗，时长本来就是 0）才用 20 刻占位——
	 * 由效果类型决定它依旧是瞬间生效，设 20 刻只为让箭上的时长栏数据一致，不影响语义。
	 */
	private static final int ARROW_EFFECT_TICKS = 20;

	private static PotionContents arrowContents(PotionContents source) {
		List<MobEffectInstance> effects = new ArrayList<>();
		for (MobEffectInstance effect : source.getAllEffects()) {
			boolean instant = effect.getEffect().value().isInstantenous();
			int duration = instant ? ARROW_EFFECT_TICKS : effect.getDuration();
			effects.add(copyEffect(effect, duration, effect.getAmplifier()));
		}
		return new PotionContents(Optional.empty(), source.customColor(), effects, source.customName());
	}

	/** 把转过来的效果并入目标物品原有药水内容；按「效果+等级」去重、时长取最长。 */
	private static PotionContents mergeContents(PotionContents base, PotionContents added) {
		List<MobEffectInstance> effects = new ArrayList<>();
		Optional<Integer> color = Optional.empty();
		Optional<String> name = Optional.empty();
		if (base != null) {
			color = base.customColor();
			name = base.customName();
			collectEffects(base, effects);
		}
		collectEffects(added, effects);
		return new PotionContents(Optional.empty(), color, effects, name);
	}

	/** 优先放回原格子（空了就放进去），否则塞进背包。 */
	private static void insert(Inventory inventory, ItemStack stack, int preferredSlot) {
		if (inventory.getItem(preferredSlot).isEmpty()) {
			inventory.setItem(preferredSlot, stack);
			return;
		}
		inventory.add(stack);
	}
}
