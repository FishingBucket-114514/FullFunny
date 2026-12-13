package full_funny.util;

import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.phys.Vec3;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.entity.OrbitingDiscEntity;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.init.FullFunnyModEntities;
import full_funny.item.ThrowingDiscItem;

/**
 * <b>「忠诚环绕」的共用口径</b>：附魔等级、环绕点数、部署 / 收回、耐久写入。
 *
 * <h2>玩家定的规则（本类只负责数据面）</h2>
 * <ul>
 *   <li>只有带 {@code minecraft:loyalty} 的飞盘 / 三叉戟能进入环绕形态；</li>
 *   <li>每个物品占用的环绕点数：忠诚 I = 3、II = 2、III+ = 1；</li>
 *   <li>上限：飞盘与三叉戟共用，读配置 {@code max_orbit_points}（默认 4 点）；</li>
 *   <li>物品<b>本体留在背包</b>（玩家要求「物品不消失」），组件
 *       {@code full_funny:orbit_deployed} 存一个 UUID 作为这枚环绕体的身份；</li>
 *   <li>物品模型读这个组件：存在 ⇒ 灰色空盘图标
 *       （{@code textures/item/empty_disc.png}，原 GUI 那张的副本，必须放 item/ 才会进物品图集）。</li>
 * </ul>
 *
 * <p>环绕实体只持有一份用于渲染 / 结算的物品栈副本，<b>永远不会掉出物品</b>；
 * 耐久始终写回玩家背包里的那一份，所以召回 / 退出游戏都不会复制物品。
 */
public final class DiscOrbit {

	/** 原版忠诚。 */
	public static final ResourceKey<Enchantment> LOYALTY = vanilla("loyalty");

	/** 原版引雷。 */
	public static final ResourceKey<Enchantment> CHANNELING = vanilla("channeling");

	/** 原版激流。 */
	public static final ResourceKey<Enchantment> RIPTIDE = vanilla("riptide");
	/** 穿刺：每级对水生 / 涉水生物 +2.5 点伤害（原版口径）。 */
	public static final ResourceKey<Enchantment> IMPALING = vanilla("impaling");
	/** 锐利：每级 +0.5，第一级额外 +0.5（原版口径）。 */
	public static final ResourceKey<Enchantment> SHARPNESS = vanilla("sharpness");

	/**
	 * 环绕点数上限的<b>旧默认值</b>（3）。
	 *
	 * <p>实际判定已改为读配置 {@link FullFunnyConfig#maxOrbitPoints()}；这里保留常量
	 * 只是给旧代码 / 外部引用一个稳定的默认值，不再参与任何计算。
	 */
	public static final int DISC_POINT_CAP = 4;

	/** 同 {@link #DISC_POINT_CAP}：旧的三叉戟上限默认值，不再参与计算。 */
	public static final int TRIDENT_POINT_CAP = 4;

	/**
	 * 「刚刚用 <b>Shift+Ctrl+右键</b> 切过跟随形态」的玩家标记（UUID → 到期 tick）。
	 *
	 * <p>为什么需要：{@code Shift+Ctrl} 里的 Ctrl <b>不会同步到服务端</b>，服务端物品的
	 * {@code use()} 读不到。切换请求由客户端发 {@code orbit_toggle} 包完成，这里打一个
	 * 极短的标记，让同一刻可能还会到达服务端的 {@code use()} 把这次右键<b>吞掉</b>，
	 * 不要顺手把刚收回的飞盘 / 三叉戟扔出去。
	 */
	private static final java.util.Map<UUID, Long> TOGGLE_GUARD = new java.util.concurrent.ConcurrentHashMap<>();

	/** 标记宽度（刻）：足够覆盖同一次右键的 {@code use()} 调用。 */
	private static final long TOGGLE_GUARD_TICKS = 5L;

	private DiscOrbit() {
	}

	/** 客户端成功发出切换请求 / 服务端执行切换时调用，吞掉同一刻的右键。 */
	public static void markToggleJustNow(Player player) {
		if (player == null) {
			return;
		}
		TOGGLE_GUARD.put(player.getUUID(), player.level().getGameTime() + TOGGLE_GUARD_TICKS);
	}

	/** 这名玩家刚刚是不是切过跟随形态（是 ⇒ 物品的 {@code use()} 应当直接返回 SUCCESS）。 */
	public static boolean toggledJustNow(Player player) {
		if (player == null) {
			return false;
		}
		Long until = TOGGLE_GUARD.get(player.getUUID());
		if (until == null) {
			return false;
		}
		if (player.level().getGameTime() > until) {
			TOGGLE_GUARD.remove(player.getUUID());
			return false;
		}
		return true;
	}

	private static ResourceKey<Enchantment> vanilla(String name) {
		return ResourceKey.create(Registries.ENCHANTMENT, Identifier.withDefaultNamespace(name));
	}

	// ------------------------------------------------------------------
	// 附魔等级
	// ------------------------------------------------------------------

	public static int level(RegistryAccess registries, ItemStack stack, ResourceKey<Enchantment> key) {
		if (registries == null || stack == null || stack.isEmpty()) {
			return 0;
		}
		return registries.lookupOrThrow(Registries.ENCHANTMENT).get(key)
				.map(holder -> EnchantmentHelper.getItemEnchantmentLevel(holder, stack))
				.orElse(0);
	}

	public static int loyalty(RegistryAccess registries, ItemStack stack) {
		return level(registries, stack, LOYALTY);
	}

	/** 手持物品栈的忠诚等级（内部取 level 的 registryAccess）。 */
	public static int loyalty(ItemStack stack, RegistryAccess registries) {
		return loyalty(registries, stack);
	}

	// ------------------------------------------------------------------
	// 点数
	// ------------------------------------------------------------------

	/**
	 * 这一件物品自己会占用多少点数（给物品提示用）。
	 *
	 * <p>玩家指定口径：<b>初始 3 点，附魔每升一级少 1 点，最低 1 点</b> —— 见
	 * {@link #pointsCost(int)}（忠诚 I=3 / II=2 / III+=1）。
	 *
	 * <p>免费名额的判定是<b>全局</b>的，单件物品不好判断自己是不是那一枚免费，
	 * 所以这里始终返回它本身的费用。
	 */
	public static int pointsCostFor(ItemStack stack, Player player) {
		if (stack == null || stack.isEmpty() || player == null) {
			return 0;
		}
		return pointsCost(loyalty(stack, player.level().registryAccess()));
	}

	public static int pointsCost(int loyaltyLevel) {
		if (loyaltyLevel <= 0) {
			return 0;
		}
		return switch (loyaltyLevel) {
			case 1 -> 3;
			case 2 -> 2;
			default -> 1;
		};
	}

	public static boolean isTrident(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.getItem() == Items.TRIDENT;
	}

	/**
	 * 环绕点数上限 —— 飞盘与三叉戟共用，读配置 {@code max_orbit_points}（默认 4）。
	 *
	 * <p>不再按物品种类区分：参数 {@code stack} 仅为兼容旧调用方保留。
	 */
	public static int cap(ItemStack stack) {
		return FullFunnyConfig.maxOrbitPoints();
	}

	/**
	 * <b>背包里可环绕的物品件数</b>（玩家要求：跟随数量按背包内数目决定，不再按忠诚点数池）。
	 *
	 * <p>只数带忠诚、且是飞盘 / 三叉戟的物品，按堆叠数量累加。飞盘与三叉戟合并计算 ——
	 * 背包里有几件，场上就最多能同时跟随几枚（创造模式不受此限）。
	 */
	public static int deployableCount(Player player) {
		if (player == null) {
			return 0;
		}
		Inventory inventory = player.getInventory();
		int count = 0;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (stack.isEmpty()) {
				continue;
			}
			boolean known = stack.getItem() instanceof ThrowingDiscItem
					|| HeavyDiscReference.isThrowingDisc(stack)
					|| isTrident(stack);
			if (known && loyalty(stack, player.level().registryAccess()) > 0) {
				count += stack.getCount();
			}
		}
		return count;
	}

	/** 玩家此刻实际在飞的环绕体数量（服务端按实体数，最准）。 */
	public static int liveOrbitCount(ServerLevel level, ServerPlayer player) {
		if (level == null || player == null) {
			return 0;
		}
		return orbiters(player).size();
	}

	/**
	 * 客户端可读的「在场环绕数」：按背包里带 {@code orbit_deployed} 组件的物品件数算
	 * （客户端拿不到服务端实体列表，但物品组件是同步的）。
	 */
	public static int liveCountForClient(Player player) {
		if (player == null) {
			return 0;
		}
		Inventory inventory = player.getInventory();
		int count = 0;
		java.util.Set<String> ids = new java.util.HashSet<>();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (!id.isEmpty() && ids.add(id)) {
				count++;
			}
		}
		return count;
	}

	/** 创造模式：跟随数量不受背包件数限制（玩家要求）。 */
	public static boolean ignoresOrbitLimit(Player player) {
		return player != null && player.getAbilities().instabuild;
	}

	/**
	 * 玩家当前已经占用的环绕点数（<b>飞盘与三叉戟共用同一个池子</b>）。
	 *
	 * <p>玩家要求：飞盘和三叉戟公用环绕点数。所以这里不再按类别分池，
	 * 所有已部署的飞盘 / 三叉戟都按忠诚 I/II/III+ 折算成点数累加。
	 *
	 * <p>{@code like} 参数保留只为兼容调用方，不再影响统计范围。
	 */
	public static int usedPoints(Player player, ItemStack like) {
		return usedPoints(player);
	}

	/**
	 * 选出「应当免费」的那一枚跟随三叉戟。
	 *
	 * <p>玩家规则：<b>消耗点数最高的那枚跟随三叉戟不消耗点数</b>。
	 *
	 * <p>「最高」按 {@link #pointsCost(int)} 的实际费用比较；
	 * 并列时固定取<b>槽位最小</b>的那一枚 —— 这样不会每刻换人、点数来回跳。
	 *
	 * @return 该免费的三叉戟；没有已部署三叉戟时返回 {@code null}
	 */
	public static @Nullable ItemStack freeTridentStack(Player player) {
		if (player == null) {
			return null;
		}
		// ★ 玩家最新规则：只有环绕中的三叉戟<b>多于 1 枚</b>时才免最高费那一枚；
		//   只剩最后一枚时照常计费，避免只有一把三叉戟却白嫖 3 点。
		if (deployedTridentCount(player) <= 1) {
			return null;
		}
		Inventory inventory = player.getInventory();
		ItemStack best = null;
		int bestCost = 0;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (deployedId(stack).isEmpty() || !isTrident(stack)) {
				continue;
			}
			int cost = pointsCost(loyalty(stack, player.level().registryAccess()));
			// 严格大于才换人 ⇒ 并列时保留槽位更小的那枚
			if (cost > bestCost) {
				bestCost = cost;
				best = stack;
			}
		}
		return best;
	}

	/**
	 * 池子里当前已部署的三叉戟数量。
	 *
	 * <p>用于「三叉戟额外环绕一个」的例外判定：只要还没有三叉戟在环绕，
	 * 即使点数已满也允许再部署一个。
	 */
	public static int deployedTridentCount(Player player) {
		if (player == null) {
			return 0;
		}
		Inventory inventory = player.getInventory();
		int count = 0;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (!deployedId(stack).isEmpty() && isTrident(stack)) {
				count++;
			}
		}
		return count;
	}

	/**
	 * 不分池子的总点数（飞盘与三叉戟共用），<b>按部署 id 去重</b>。
	 *
	 * <p>玩家要求：复制物品<b>不再切换形态</b>，复制品会带着同一个 {@code orbit_deployed}
	 * id 留在背包里。它们代表的仍是同一枚环绕体，所以这里按 id 去重 —— 同 id 只算一次费用，
	 * 否则复制一次就把「占用」凭空抬高 3 点，tooltip 会一直暗红。
	 *
	 * <p>服务端额外要求 id 能对应到真实环绕实体（残留 id 不算）；客户端拿不到实体列表，
	 * 只按 id 去重即可。
	 */
	public static int usedPoints(Player player) {
		if (player == null) {
			return 0;
		}
		// 场上真实存在的环绕 id（只有服务端拿得到实体列表）
		java.util.Set<String> alive = null;
		if (player instanceof ServerPlayer sp) {
			alive = new java.util.HashSet<>();
			for (OrbitingDiscEntity entity : orbiters(sp)) {
				alive.add(entity.getOrbitId());
			}
		}
		// ★ 玩家规则：消耗点数最高的那枚跟随三叉戟免费 —— 按 id 跳过（复制品同 id 也一并跳过）。
		//   ★ 注意 freeTridentStack 没有跟随三叉戟时返回 null（@Nullable），必须先判空，
		//   直接 .isEmpty() 会在「悬停带忠诚的物品、但场上没有跟随三叉戟」时 NPE 崩溃。
		ItemStack freeTrident = freeTridentStack(player);
		String freeId = freeTrident == null ? "" : deployedId(freeTrident);

		Inventory inventory = player.getInventory();
		int total = 0;
		java.util.Set<String> counted = new java.util.HashSet<>();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (id.isEmpty()) {
				continue;
			}
			// 同一部署 id 只算一次（复制品带同 id，不该重复计费）
			if (!counted.add(id)) {
				continue;
			}
			if (!freeId.isEmpty() && freeId.equals(id)) {
				continue;
			}
			if (alive != null && !alive.contains(id)) {
				continue;
			}
			total += pointsCost(loyalty(stack, player.level().registryAccess()));
		}
		return total;
	}

	/**
	 * <b>物品被放进「别的容器」时取消绑定</b>（玩家要求）。
	 *
	 * <p>玩家定的口径：移动、复制物品都<b>不切换形态</b>；只有「丢在地上」和
	 * 「转移到其他容器」才取消绑定。丢弃已由
	 * {@code ThrowingDiscItem#onDroppedByPlayer} / {@code OrbitTridentHandler#onToss} 处理，
	 * 这里补上后者 —— 扫描当前打开菜单里<b>不属于玩家背包</b>的槽位（箱子、其它模组容器等），
	 * 把带 {@code orbit_deployed} 的那几份清组件 + 让环绕体收回。
	 *
	 * <p>玩家自己的背包槽（含热键栏、副手、护甲）容器就是 {@link Inventory}，会被跳过；
	 * 鼠标上的「手持/光标」栈不在任何槽里，也不会被碰 —— 所以搬动、复制都不会触发这里。
	 *
	 * @return 取消了几份绑定
	 */
	public static int cancelBindingsInOpenContainers(ServerPlayer player) {
		if (player == null || player.containerMenu == null) {
			return 0;
		}
		Inventory own = player.getInventory();
		int cleared = 0;
		java.util.Set<String> ids = new java.util.HashSet<>();
		for (net.minecraft.world.inventory.Slot slot : player.containerMenu.slots) {
			if (slot == null || slot.container == own) {
				continue;
			}
			ItemStack stack = slot.getItem();
			String id = deployedId(stack);
			if (id.isEmpty()) {
				continue;
			}
			// 清组件（图标立刻变回普通物品）。同 id 的多份可能都被放进去，记下来统一处理实体。
			writeId(stack, "");
			ids.add(id);
			cleared++;
		}
		if (cleared > 0) {
			player.containerMenu.broadcastChanges();
			// ★ 复制品同 id：只要背包里还剩一份，就让环绕体继续跟着，不能因为挪走一份就收回。
			if (player.level() instanceof ServerLevel level) {
				for (String id : ids) {
					if (!findStack(player, id).isEmpty()) {
						continue;
					}
					OrbitingDiscEntity entity = findEntity(level, player, id);
					if (entity != null) {
						entity.beginRecall();
					}
				}
			}
		}
		return cleared;
	}

	/**
	 * 清掉背包里<b>没有对应实体</b>的部署 id（创造模式复制产生的幽灵物品）。
	 *
	 * <p>这些物品其实没在环绕，却带着 deployedId，会让图标显示成「环绕中」、
	 * 也不能再次部署。清掉后它就变回普通可部署物品。
	 *
	 * @return 清理了几个格子
	 */
	public static int pruneGhostDeployments(Player player) {
		if (player == null) {
			return 0;
		}
		if (!(player instanceof ServerPlayer sp)) {
			return 0;
		}
		java.util.Set<String> alive = new java.util.HashSet<>();
		for (OrbitingDiscEntity entity : orbiters(sp)) {
			alive.add(entity.getOrbitId());
		}
		Inventory inventory = player.getInventory();
		int pruned = 0;
		java.util.Set<String> seen = new java.util.HashSet<>();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (id.isEmpty()) {
				continue;
			}
			// 无实体，或同一 id 第二次出现（复制品）⇒ 清掉这个格子的 id
			boolean duplicate = !seen.add(id);
			if (!alive.contains(id) || duplicate) {
				writeId(stack, "");
				pruned++;
			}
		}
		return pruned;
	}

	// ------------------------------------------------------------------
	// 部署状态
	// ------------------------------------------------------------------

	/** 部署 id；空栈 / 未部署返回空串。 */
	public static String deployedId(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return "";
		}
		String id = stack.get(FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
		return id == null ? "" : id;
	}

	public static boolean isDeployed(ItemStack stack) {
		return !deployedId(stack).isEmpty();
	}

	private static void writeId(ItemStack stack, String id) {
		writeId(stack, id, true);
	}

	/**
	 * @param touchIcon {@code true} = 顺带切换幽灵图标（背包里那份）；
	 *                  {@code false} = 只写 id（环绕体的渲染副本，不该带图标覆盖）
	 */
	private static void writeId(ItemStack stack, String id, boolean touchIcon) {
		if (id == null || id.isEmpty()) {
			stack.remove(FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
			if (touchIcon) {
				restoreTridentIcon(stack);
			}
		} else {
			stack.set(FullFunnyModDataComponents.ORBIT_DEPLOYED.get(), id);
			if (touchIcon) {
				applyTridentGhostIcon(stack);
			}
		}
	}

	/** 跟随形态三叉戟用的图标：{@code full_funny:item/empty_trident}。 */
	private static final Identifier GHOST_TRIDENT_MODEL =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "empty_trident");

	/**
	 * 三叉戟进入跟随（环绕）形态时，把物品栏图标换成幽灵三叉戟。
	 *
	 * <p>玩家要求：环绕中的三叉戟图标用 {@code empty_trident}，和世界里黑白色调、
	 * 半透明的模型对应。三叉戟是原版物品、加不了自定义物品模型 JSON，所以直接覆盖
	 * 原版的 {@code minecraft:item_model} 组件。
	 */
	private static void applyTridentGhostIcon(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !isTrident(stack)) {
			return;
		}
		stack.set(DataComponents.ITEM_MODEL, GHOST_TRIDENT_MODEL);
	}

	/**
	 * 收回时把图标还原成原版三叉戟。
	 *
	 * <p>★ 这里<b>不比较当前值</b>，直接移除 item_model 覆盖：
	 * 之前写成 {@code GHOST_TRIDENT_MODEL.equals(stack.get(ITEM_MODEL))} 才移除，
	 * 只要值有任何差异（例如被别的逻辑重新设过、或 Identifier 比较不成立），
	 * 组件就会残留 —— 表现正是玩家反馈的「变回去之后三叉戟纹理丢失」
	 * （组件还指着幽灵模型，但已不在跟随态，图标就解析不出来）。
	 */
	/** 原版三叉戟的物品定义 id。 */
	private static final Identifier VANILLA_TRIDENT_MODEL =
			Identifier.withDefaultNamespace("trident");

	private static void restoreTridentIcon(ItemStack stack) {
		if (stack == null || stack.isEmpty() || !isTrident(stack)) {
			return;
		}
		// ★ 不再用 remove：实测移除后客户端偶尔不重新解析模型，那一格变成空白。
		//   改成显式写回原版 id，客户端拿到的一定是一个有效模型。
		Identifier current = stack.get(DataComponents.ITEM_MODEL);
		if (current != null && FullFunnyMod.MODID.equals(current.getNamespace())) {
			stack.set(DataComponents.ITEM_MODEL, VANILLA_TRIDENT_MODEL);
		}
	}

	/**
	 * 已经在<b>环绕实体</b>上占用的点数（<b>飞盘与三叉戟共用同一个池子</b>）。
	 *
	 * <p>和 {@link #usedPoints(Player, ItemStack)} 的差别：那个读背包里的组件，这个数实体。
	 * 两者理论上相等；实机出现过「组件和实体不同步 → 点数看起来是 0 → 能无限部署」，
	 * 所以部署时取两者的<b>较大值</b>当真正占用，宁可少放一枚也不要叠一圈。
	 *
	 * <p>★ 必须和 usedPoints 口径一致：都<b>不分池</b>。否则共用一个池子时，
	 * 这里若只数同类物品，{@code Math.max} 会拿到偏小的值，导致超上限部署。
	 */
	public static int livePoints(ServerLevel level, ServerPlayer player, ItemStack like) {
		if (level == null || player == null) {
			return 0;
		}
		// ★ 必须与 usedPoints 同口径：都扣除「免费的那一枚三叉戟」。
		//   否则 tryDeploy 里 max(usedPoints, livePoints) 会取到未扣免费的大值，
		//   造成「明明只占 2 点却放不出第 4 枚」（玩家反馈的 bug）。
		java.util.Set<String> freeIds = freeTridentOrbitIds(player);
		int total = 0;
		for (OrbitingDiscEntity entity : orbiters(player)) {
			if (freeIds.contains(entity.getOrbitId())) {
				continue;
			}
			total += pointsCost(entity.getLoyalty());
		}
		return total;
	}

	/**
	 * 找出「应当免费」的那枚三叉戟对应的部署 id 集合（0 或 1 个）。
	 *
	 * <p>枚举原则与 {@link #freeTridentStack(Player)} 完全一致：费用最高者免费，
	 * 并列取槽位最小。返回 id 而非 ItemStack，便于按实体比对。
	 */
	private static java.util.Set<String> freeTridentOrbitIds(Player player) {
		java.util.Set<String> result = new java.util.HashSet<>();
		if (player == null || deployedTridentCount(player) <= 1) {
			return result;
		}
		Inventory inventory = player.getInventory();
		String bestId = null;
		int bestCost = 0;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (id.isEmpty() || !isTrident(stack)) {
				continue;
			}
			int cost = pointsCost(loyalty(stack, player.level().registryAccess()));
			if (cost > bestCost) {
				bestCost = cost;
				bestId = id;
			}
		}
		if (bestId != null) {
			result.add(bestId);
		}
		return result;
	}

	/**
	 * 当前是否<b>真的有</b>跟随中的三叉戟。
	 *
	 * <p>玩家规则：「没有跟随三叉戟时不能标记水下目标」——
	 * 水下目标的标记载体就是三叉戟，没有它就没有能下水的东西。
	 */
	public static boolean hasOrbitingTrident(Player player) {
		if (player == null) {
			return false;
		}
		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (!deployedId(stack).isEmpty() && isTrident(stack)) {
				return true;
			}
		}
		// 服务端再看一眼实体（背包组件可能尚未刷新）
		if (player instanceof ServerPlayer sp) {
			for (OrbitingDiscEntity entity : orbiters(sp)) {
				if (isTrident(entity.getStack())) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * 目标是否处在<b>水下</b>（身体泡水或眼睛泡水都算）。
	 *
	 * <p>玩家规则里「水下目标」要单独对待：飞盘打不到，
	 * 且必须存在跟随三叉戟才允许标记。
	 */
	public static boolean isUnderwaterTarget(net.minecraft.world.entity.LivingEntity target) {
		if (target == null) {
			return false;
		}
		return target.isInWater() || target.isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
	}

	/** 这件物品能不能进入环绕形态（忠诚 > 0，且是飞盘或三叉戟）。 */
	public static boolean canOrbit(Player player, ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		boolean known = stack.getItem() instanceof ThrowingDiscItem
				|| HeavyDiscReference.isThrowingDisc(stack)
				|| isTrident(stack);
		return known && loyalty(stack, player.level().registryAccess()) > 0;
	}

	/** 在背包里找出部署 id 对应的物品栈；找不到返回 {@link ItemStack#EMPTY}。 */
	public static ItemStack findStack(Player player, String orbitId) {
		if (player == null || orbitId == null || orbitId.isEmpty()) {
			return ItemStack.EMPTY;
		}
		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (orbitId.equals(deployedId(stack))) {
				return stack;
			}
		}
		return ItemStack.EMPTY;
	}

	/**
	 * <b>生物主人</b>（叼着飞盘的狼）身上找出部署 id 对应的物品。
	 *
	 * <p>狼没有背包，飞盘就放在它的主手槽里；主手没有再看副手，都没有就返回空。
	 */
	public static ItemStack findStack(net.minecraft.world.entity.LivingEntity owner, String orbitId) {
		if (owner == null || orbitId == null || orbitId.isEmpty()) {
			return ItemStack.EMPTY;
		}
		if (owner instanceof Player player) {
			return findStack(player, orbitId);
		}
		ItemStack hand = owner.getMainHandItem();
		if (orbitId.equals(deployedId(hand))) {
			return hand;
		}
		ItemStack offHand = owner.getOffhandItem();
		return orbitId.equals(deployedId(offHand)) ? offHand : ItemStack.EMPTY;
	}

	/** 部署 id 在背包里的槽位；-1 = 不在背包（可能仍在手上以外的容器）。 */
	public static int findSlot(Player player, String orbitId) {
		if (player == null || orbitId == null || orbitId.isEmpty()) {
			return -1;
		}
		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			if (orbitId.equals(deployedId(inventory.getItem(i)))) {
				return i;
			}
		}
		return -1;
	}

	/** 这件物品对应的环绕实体（按部署 id 精确匹配）。 */
	public static @Nullable OrbitingDiscEntity findEntity(ServerLevel level, ServerPlayer owner, String orbitId) {
		if (level == null || owner == null || orbitId == null || orbitId.isEmpty()) {
			return null;
		}
		for (OrbitingDiscEntity entity : level.getEntitiesOfClass(OrbitingDiscEntity.class,
				owner.getBoundingBox().inflate(96.0D))) {
			if (entity.isOwnedBy(owner) && orbitId.equals(entity.getOrbitId())) {
				return entity;
			}
		}
		return null;
	}

	/**
	 * 部署三叉戟前的<b>预演点数结算</b>：把候选那枚也算进环绕池，先挑出最高费免费的一枚，
	 * 再看剩余占用是否仍在上限内。
	 *
	 * <p>玩家原话场景：已有两枚三叉戟、剩余点数只有 1，此时再跟一枚忠诚 I（3 点）——
	 * 旧逻辑先拿 3 点去比余额，直接拒绝；新逻辑先把新的一枚当成「最高费免费」，
	 * 余额不变，于是可以跟随。
	 */
	private static boolean wouldFitPointCap(Player player, ItemStack candidate) {
		if (player == null || player.getAbilities().instabuild) {
			return true;
		}
		int cap = FullFunnyConfig.maxOrbitPoints();
		java.util.Map<String, Integer> costs = new java.util.LinkedHashMap<>();
		java.util.Set<String> tridentIds = new java.util.HashSet<>();
		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (id.isEmpty() || costs.containsKey(id)) {
				continue;
			}
			costs.put(id, pointsCost(loyalty(stack, player.level().registryAccess())));
			if (isTrident(stack)) {
				tridentIds.add(id);
			}
		}
		String candidateId = "\u0000candidate";
		costs.put(candidateId, pointsCost(loyalty(candidate, player.level().registryAccess())));
		tridentIds.add(candidateId);
		String freeId = null;
		if (tridentIds.size() > 1) {
			int best = -1;
			for (java.util.Map.Entry<String, Integer> entry : costs.entrySet()) {
				if (tridentIds.contains(entry.getKey()) && entry.getValue() > best) {
					best = entry.getValue();
					freeId = entry.getKey();
				}
			}
		}
		int total = 0;
		for (java.util.Map.Entry<String, Integer> entry : costs.entrySet()) {
			if (entry.getKey().equals(freeId)) {
				continue;
			}
			total += entry.getValue();
		}
		return total <= cap;
	}

	/**
	 * 尝试把一件物品部署成环绕体。
	 *
	 * @return 成功部署返回 true；没有忠诚 / 点数不够 / 已经在环绕中返回 false
	 */
	public static boolean tryDeploy(ServerPlayer player, ItemStack stack) {
		if (!(player.level() instanceof ServerLevel level) || stack.isEmpty() || isDeployed(stack)) {
			return false;
		}
		int loyalty = loyalty(stack, player.level().registryAccess());
		if (loyalty <= 0) {
			return false;
		}
		// ★ 三叉戟先算「最高费免费」再判点数：多枚三叉戟时，即使只剩 1 点，
		//   忠诚 I（3 点）的那一枚也能成为免费的那枚，从而正常跟随。
		if (isTrident(stack) && !wouldFitPointCap(player, stack)) {
			return false;
		}
		// ★ 玩家要求：跟随数量按背包内物品件数决定（飞盘 + 三叉戟合并计算）。
		//   创造模式不受此限，可以超上限跟随。
		if (!ignoresOrbitLimit(player)) {
			int allowed = deployableCount(player);
			int live = liveOrbitCount(level, player);
			if (live >= allowed) {
				return false;
			}
		}

		String orbitId = UUID.randomUUID().toString();
		writeId(stack, orbitId);

		ItemStack renderStack = stack.copy();
		renderStack.setCount(1);
		// 渲染副本也要带同一个 id，物品模型才会解析成灰色空盘。
		writeId(renderStack, orbitId, false);

		OrbitingDiscEntity entity = new OrbitingDiscEntity(FullFunnyModEntities.ORBITING_DISC.get(), level,
				player, renderStack, orbitId, loyalty);
		entity.setPos(entity.desiredOrbitPosition());
		level.addFreshEntity(entity);
		return true;
	}

	/**
	 * <b>给生物主人部署环绕体</b>（狼叼着忠诚盘时用）。
	 *
	 * <p>和玩家那条 {@link #tryDeploy(ServerPlayer, ItemStack)} 的区别：
	 * 生物没有背包、也没有环绕点数池，盘就放在它的主手槽里 —— 部署 id 直接写在
	 * 主手那份真身上，{@link #findStack(LivingEntity, String)} / {@link #wearMob}
	 * 按主手就能找回它，耐久照样会磨损。
	 *
	 * <p>一条生物只允许一枚环绕体（狼只有一张嘴）。
	 *
	 * @return 成功部署返回 true
	 */
	public static boolean tryDeployForMob(ServerLevel level, net.minecraft.world.entity.LivingEntity owner,
			ItemStack stack) {
		if (level == null || owner == null || stack.isEmpty() || isDeployed(stack)) {
			return false;
		}
		int loyalty = loyalty(stack, level.registryAccess());
		if (loyalty <= 0) {
			return false;
		}
		// 已经有环绕体了就不再叠（一张嘴只叼一枚）。
		if (!level.getEntitiesOfClass(OrbitingDiscEntity.class, owner.getBoundingBox().inflate(64.0D),
				e -> e.isOwnedBy(owner)).isEmpty()) {
			return false;
		}
		String orbitId = UUID.randomUUID().toString();
		writeId(stack, orbitId);
		ItemStack renderStack = stack.copy();
		renderStack.setCount(1);
		writeId(renderStack, orbitId, false);

		OrbitingDiscEntity entity = new OrbitingDiscEntity(FullFunnyModEntities.ORBITING_DISC.get(), level,
				owner, renderStack, orbitId, loyalty);
		entity.setPos(entity.desiredOrbitPosition());
		level.addFreshEntity(entity);
		return true;
	}

	/** 收回这一件物品对应的环绕体。 */
	public static boolean recall(ServerPlayer player, ItemStack stack) {
		String orbitId = deployedId(stack);
		if (orbitId.isEmpty()) {
			return false;
		}
		writeId(stack, "");
		if (player.level() instanceof ServerLevel level) {
			OrbitingDiscEntity entity = findEntity(level, player, orbitId);
			if (entity != null) {
				entity.beginRecall();
			}
		}
		return true;
	}

	/**
	 * <b>清理复制品</b>：同一个环绕 id 只允许存在一份物品栈。
	 *
	 * <p>创造模式中键取物、{@code /give} 带组件的物品、或者别的复制手段，会把
	 * {@code full_funny:orbit_deployed} 一起复制过去，结果是「一份物品、两枚环绕体」
	 * 或者「复制品永远处于跟随状态、再也放不出去」。
	 * 这里按「先出现的保留、后面出现的清组件」处理，等于自动取消复制品的跟随状态。
	 *
	 * <p>由 {@code OrbitLifecycleEvents} 每 10 刻扫一次（含鼠标上拿着的那一份）。
	 *
	 * @return 清掉了几份
	 */
	public static int sanitizeDuplicates(ServerPlayer player) {
		if (player == null) {
			return 0;
		}
		java.util.Set<String> seen = new java.util.HashSet<>();
		int cleaned = 0;

		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String id = deployedId(stack);
			if (id.isEmpty()) {
				continue;
			}
			if (seen.add(id)) {
				continue;
			}
			// 同一个 id 第二次出现 ⇒ 复制品：取消跟随状态（变成普通飞盘 / 三叉戟）
			stack.remove(FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
			SculkDiscTraits.syncSlot(player, i);
			cleaned++;
		}

		ItemStack carried = player.containerMenu.getCarried();
		String carriedId = deployedId(carried);
		if (!carriedId.isEmpty() && !seen.add(carriedId)) {
			carried.remove(FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
			player.containerMenu.setCarried(carried);
			cleaned++;
		}
		return cleaned;
	}

	/**
	 * <b>重新上线 / 换维度后把「跟随中」的物品重新放回环绕。</b>
	 *
	 * <p>玩家要求「冲进游戏保留物品状态」：以前退出会把组件清掉，再上线就变成普通飞盘、
	 * 得重新潜行右键放一次。现在组件跟着物品走（存档里也在），上线这里按组件把实体补回来。
	 *
	 * <p>四种情况：
	 * <ul>
	 *   <li>实体已经在了（同一维度重进 / 没被回收）⇒ 不动，避免放两枚；</li>
	 *   <li>组件还在但物品已经不能环绕（没忠诚了 / 换了物品）⇒ 摘掉组件，别让它卡在「跟随中」；</li>
	 *   <li><b>同一 id 出现多份（复制出来的）</b> ⇒ 玩家要求「跟随数量由物品定、复制不切换形态」：
	 *       保留跟随外观，但给多出来的那份<b>换一个全新 id</b>，让它成为独立一枚 —— 既生成自己的
	 *       跟随实体，也按自己的忠诚等级占用点数（否则同 id 被去重 ⇒ 没实体、没点数）；</li>
	 *   <li>否则按原槽位重建一枚环绕体。</li>
	 * </ul>
	 */
	public static void restoreAll(ServerPlayer player) {
		if (player == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		// 先收集这个玩家「已经在飞的」orbitId：搜索半径给得很大，避免实体在稍远处又被补一枚。
		java.util.Set<String> live = new java.util.HashSet<>();
		for (OrbitingDiscEntity entity : level.getEntitiesOfClass(OrbitingDiscEntity.class,
				player.getBoundingBox().inflate(512.0D))) {
			if (entity.isOwnedBy(player) && !entity.getOrbitId().isEmpty()) {
				live.add(entity.getOrbitId());
			}
		}

		Inventory inventory = player.getInventory();
		java.util.Set<String> claimed = new java.util.HashSet<>();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			String orbitId = deployedId(stack);
			if (orbitId.isEmpty()) {
				continue;
			}
			int loyalty = loyalty(stack, level.registryAccess());
			if (loyalty <= 0) {
				writeId(stack, "");
				SculkDiscTraits.syncSlot(player, i);
				continue;
			}
			// ★ 复制品：同一 id 第二份起换成新 id，成为独立的一枚跟随物（也独立占点数）。
			//   第一份保留原 id（对应场上已有的实体 / 这次要重建的那一枚）。
			if (!claimed.add(orbitId)) {
				orbitId = UUID.randomUUID().toString();
				writeId(stack, orbitId);
				SculkDiscTraits.syncSlot(player, i);
				claimed.add(orbitId);
			}
			if (live.contains(orbitId)) {
				continue;
			}
			ItemStack renderStack = stack.copy();
			renderStack.setCount(1);
			writeId(renderStack, orbitId, false);
			OrbitingDiscEntity entity = new OrbitingDiscEntity(FullFunnyModEntities.ORBITING_DISC.get(),
					level, player, renderStack, orbitId, loyalty);
			entity.setPos(entity.desiredOrbitPosition());
			level.addFreshEntity(entity);
			live.add(orbitId);
		}
	}

	/**
	 * <b>收回超出点数上限的环绕体</b>（玩家要求：切回非创造模式后自动收到不超上限）。
	 *
	 * <p>★ 修「切模式后多出来的三叉戟不解除绑定」：以前按「在场数 &gt; 背包可环绕件数」判定，
	 * 但复制出来的每份都有独立物品 + 独立实体，两者永远相等 ⇒ 一枚都收不回。现在改按
	 * <b>占用点数 &gt; 配置上限（{@code max_orbit_points}，默认 4 点）</b>判定，
	 * 和 tooltip「环绕点数 X/Y」完全同口径（含「最高消耗三叉戟免费」那条老规则）。
	 *
	 * <p>创造模式、<b>旁观模式</b>直接跳过（旁观只隐藏、不动物品与数目）；
	 * 其它模式从最新部署的（列表尾部）开始收，直到占用点数 ≤ 上限。
	 * 收回时清掉背包里所有带该 id 的物品组件，让物品变回普通形态。
	 *
	 * @return 收回了几枚
	 */
	public static int recallExcess(ServerPlayer player) {
		if (player == null || !(player.level() instanceof ServerLevel level) || ignoresOrbitLimit(player)) {
			return 0;
		}
		// ★ 旁观模式只隐藏跟随物，不改动物品绑定与数目（切入/切出旁观都不该收回）。
		if (player.isSpectator()) {
			return 0;
		}
		int cap = FullFunnyConfig.maxOrbitPoints();
		java.util.List<OrbitingDiscEntity> orbiting = new java.util.ArrayList<>(orbiters(player));
		// 与 usedPoints 同口径：最高消耗的那枚三叉戟免费、不计占用。
		java.util.Set<String> freeIds = freeTridentOrbitIds(player);
		int points = 0;
		for (OrbitingDiscEntity entity : orbiting) {
			if (!freeIds.contains(entity.getOrbitId())) {
				points += pointsCost(entity.getLoyalty());
			}
		}
		if (points <= cap) {
			return 0;
		}
		int recalled = 0;
		for (int i = orbiting.size() - 1; i >= 0 && points > cap; i--) {
			OrbitingDiscEntity entity = orbiting.get(i);
			String id = entity.getOrbitId();
			// 免费那枚不计点数，收它不降低占用 —— 留给最后，先收计费的。
			if (freeIds.contains(id)) {
				continue;
			}
			points -= pointsCost(entity.getLoyalty());
			// 清掉背包里所有带这个 id 的物品组件，变回普通形态。
			if (!id.isEmpty()) {
				Inventory inventory = player.getInventory();
				for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
					ItemStack stack = inventory.getItem(slot);
					if (id.equals(deployedId(stack))) {
						writeId(stack, "");
					}
				}
			}
			entity.beginRecall();
			recalled++;
		}
		return recalled;
	}

	/**
	 * <b>取消这名玩家所有跟随物的锁定目标</b>（玩家要求：切旁观者模式后自动取消所有目标）。
	 *
	 * <p>只清「打谁」这件事，<b>不动</b>跟随状态、不动物品组件、不收回飞盘 ——
	 * 切回生存模式后飞盘还在原地绕，只是需要重新按规则索敌。
	 * 包括跟随三叉戟（它们和飞盘共用 {@link OrbitingDiscEntity}）。
	 */
	public static void cancelAllTargets(ServerPlayer player) {
		if (player == null) {
			return;
		}
		for (OrbitingDiscEntity disc : orbiters(player)) {
			disc.clearLockedTarget();
		}
	}

	/** 收回该玩家的全部环绕体（死亡 / 退出 / 丢弃兜底）。 */	public static void recallAll(ServerPlayer player) {
		if (player == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		for (OrbitingDiscEntity entity : level.getEntitiesOfClass(OrbitingDiscEntity.class,
				player.getBoundingBox().inflate(96.0D))) {
			if (entity.isOwnedBy(player)) {
				if (!entity.getOrbitId().isEmpty()) {
					ItemStack stack = findStack(player, entity.getOrbitId());
					if (!stack.isEmpty()) {
						writeId(stack, "");
					}
				}
				entity.beginRecall();
			}
		}
	}

	/**
	 * 把耐久损耗写回背包里的那一份物品栈。
	 *
	 * @return true = 物品这一下被打碎（调用方应移除物品 / 收回环绕体）
	 */
	public static boolean wear(ServerPlayer player, String orbitId, int points) {
		if (player == null || points <= 0) {
			return false;
		}
		ItemStack stack = findStack(player, orbitId);
		if (stack.isEmpty() || !stack.isDamageableItem()) {
			return false;
		}
		// ★ 玩家要求：<b>跟随三叉戟的一切行为都不消耗耐久</b>。
		//   这里是跟随形态唯一的耐久扣减入口（撞击 / 攻击 / 各类特效都走它），
		//   所以在这里统一豁免即可覆盖「一切行为」，不必逐处判断。
		if (isTrident(stack)) {
			return false;
		}
		// ★ 玩家要求：创造模式玩家的跟随飞盘同样不消耗耐久。
		if (CreativeOwner.hasInfiniteMaterials(player)) {
			return false;
		}
		int damage = stack.getDamageValue() + points;
		if (damage >= stack.getMaxDamage()) {
			stack.shrink(1);
			return true;
		}
		stack.setDamageValue(damage);
		// 背包里的物品栈不会自动同步组件 / 耐久，手动补一包
		int slot = findSlot(player, orbitId);
		SculkDiscTraits.syncSlot(player, slot);
		return false;
	}

	/**
	 * 生物主人的耐久扣减（狼叼着飞盘环绕时用）。
	 *
	 * <p>口径与 {@link #wear(ServerPlayer, String, int)} 完全一致：武器槽里的真身扣耐久，
	 * 耐久归零就把飞盘从主手拿走并返回 {@code true}。
	 */
	public static boolean wearMob(net.minecraft.world.entity.LivingEntity owner, String orbitId, int points) {
		if (owner == null || points <= 0 || orbitId == null || orbitId.isEmpty()) {
			return false;
		}
		ItemStack stack = findStack(owner, orbitId);
		if (stack.isEmpty() || !stack.isDamageableItem() || isTrident(stack)) {
			return false;
		}
		// ★ 玩家要求：主人是创造模式玩家的狗（叼着忠诚飞盘环绕）不消耗耐久。
		if (CreativeOwner.hasInfiniteMaterials(owner)) {
			return false;
		}
		int damage = stack.getDamageValue() + points;
		if (damage >= stack.getMaxDamage()) {
			if (stack == owner.getMainHandItem()) {
				owner.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
			} else if (stack == owner.getOffhandItem()) {
				owner.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, ItemStack.EMPTY);
			}
			return true;
		}
		stack.setDamageValue(damage);
		if (stack == owner.getMainHandItem()) {
			owner.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
		} else {
			owner.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, stack);
		}
		return false;
	}

	/** 这件物品近战 / 环绕攻击的基础伤害。 */
	public static float baseDamage(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return 1.0F;
		}
		if (stack.getItem() instanceof ThrowingDiscItem disc) {
			return disc.getAttackDamage();
		}
		if (isTrident(stack)) {
			// 原版三叉戟投掷 8 点；环绕沿用这个数
			return 8.0F;
		}
		return 1.0F;
	}

	/**
	 * 环绕体 / 物品的搜索半径（格）。
	 *
	 * <p>玩家指定口径：<b>三叉戟 {@code 16+8n}，水中 ×1.5</b>；
	 * <b>飞盘 {@code 7.5+3.5n}，水中 ×0.5</b>。
	 *
	 * <p>水中倍率按物品种类分开 —— 飞盘入水后射程大幅缩水，三叉戟入水反而扩大，
	 * 这是玩家明确分开定的两条规则，不要再合并成一个系数。
	 */
	public static double seekRadius(ItemStack stack, int loyalty, boolean inWater) {
		boolean trident = isTrident(stack);
		double base = trident ? 16.0D + 8.0D * loyalty : 7.5D + 3.5D * loyalty;
		if (!inWater) {
			return base;
		}
		return base * (trident ? 1.5D : 0.5D);
	}

	/**
	 * 这名玩家身上<b>最远</b>的那枚环绕体的搜索半径。
	 *
	 * <p>玩家要求「右键点名的范围取所有盘里最长的那个」：一圈里可能同时挂着飞盘和三叉戟
	 * （三叉戟 16+8n，飞盘 7.5+3.5n），右键只该有一个统一的口径 —— 取最大的那个，
	 * 免得「对着远处的怪点了半天没反应，因为先问的那枚是短射程飞盘」。
	 *
	 * @return 没有任何环绕体时返回 0
	 */
	public static double maxSeekRadius(ServerPlayer player) {
		double best = 0.0D;
		for (OrbitingDiscEntity disc : orbiters(player)) {
			best = Math.max(best, seekRadius(disc.getStack(), disc.getLoyalty(), player.isInWater()));
		}
		return best;
	}

	/** 主手 / 副手 / 背包里所有正在环绕的物品（调试 / Jade 用）。 */
	public static List<OrbitingDiscEntity> orbiters(ServerPlayer player) {
		if (!(player.level() instanceof ServerLevel level)) {
			return List.of();
		}
		return level.getEntitiesOfClass(OrbitingDiscEntity.class,
				player.getBoundingBox().inflate(96.0D), entity -> entity.isOwnedBy(player));
	}

	/**
	 * <b>全体环绕体共用的相位钟</b>（按主人 UUID 区分）。
	 *
	 * <p>★ 修「多枚不排成圆」：以前相位取每枚自己的 {@code tickCount}，而复制出来的实体是
	 * 分几次巡检才生成的，出生时刻不同 ⇒ 相位各不相同 ⇒ 全散开了。现在所有环绕体读同一个
	 * 时钟，只剩 {@code 2π/count} 的槽位差，自然均分一圈。
	 *
	 * <p>水中速度减半靠「少累计刻」实现：每 2 个水中刻才推进 1 个基准刻，
	 * 这样角速度是陆地的 0.5 倍，又不会在进出水时相位跳变，且跨重新登录仍连续。
	 */
	private static final java.util.Map<java.util.UUID, long[]> ORBIT_CLOCK = new java.util.HashMap<>();

	public static long orbitClock(net.minecraft.world.entity.LivingEntity owner, boolean inWater) {
		long gameTime = owner.level().getGameTime();
		long[] clock = ORBIT_CLOCK.computeIfAbsent(owner.getUUID(), k -> new long[]{gameTime, -1L, 0L});
		// 兼容旧格式（两元素数组），补出第 3 格「半刻余数」。
		if (clock.length < 3) {
			clock = new long[]{clock[0], clock[1], 0L};
			ORBIT_CLOCK.put(owner.getUUID(), clock);
		}
		if (clock[1] != gameTime) {
			long delta = clock[1] < 0L ? 0L : gameTime - clock[1];
			if (inWater) {
				// 水中半速：累积的「半刻」每满 2 个才推进 1 个相位刻，余数留到下一刻。
				long halves = clock[2] + delta;
				clock[0] += halves / 2L;
				clock[2] = halves % 2L;
			} else {
				// 陆地基准：每刻 +1。
				clock[0] += delta;
			}
			clock[1] = gameTime;
		}
		// 长时间不在线的主人清掉时钟，避免 Map 无限增长。
		if (ORBIT_CLOCK.size() > 256) {
			ORBIT_CLOCK.entrySet().removeIf(e -> gameTime - e.getValue()[1] > 1200L);
		}
		return clock[0];
	}

	/**
	 * 环绕体相对主人的理想位置。
	 *
	 * <p>不是「水平画一个圆」：玩家明确要求「别光水平绕」。所以轨道做成<b>立体</b>的 ——
	 * 角速度恒定推进，半径按一个低频正弦「呼吸」（进进出出），高度按两倍角频上下穿行，
	 * 再叠一层与刻数相关的慢速起伏。多枚时按 {@code 2π/count} 均分相位，
	 * 高度相位也带 {@code index} 偏移，所以不会挤在同一个平面 / 同一条线上。
	 */
	public static Vec3 orbitPosition(net.minecraft.world.entity.LivingEntity owner, int index, int count, int tick,
			int radiusTier) {
		int slots = Math.max(1, count);
		double angle = tick * 0.10D + (Math.PI * 2.0D) * index / slots;
		double radius = 1.9D + 0.25D * Math.max(0, radiusTier);
		// 半径呼吸：轨道是个变形的环，飞盘一会儿靠近一会儿甩远
		double radiusMod = 1.0D + 0.16D * Math.sin(angle + index * 1.7D);
		// 高度：绕一圈上下穿行两次，再叠一层慢速整体起伏 ⇒ 立体编队
		double height = 1.15D
				+ Math.sin(angle * 2.0D + index * 0.9D) * 0.55D
				+ Math.sin(tick * 0.06D + index * 2.1D) * 0.22D;
		height = Mth.clamp(height, 0.45D, 2.4D);
		double r = radius * radiusMod;
		return owner.position().add(Math.cos(angle) * r, height, Math.sin(angle) * r);
	}

	/** 供语言文件 / 调试用的模组 id。 */
	public static String modId() {
		return FullFunnyMod.MODID;
	}
}
