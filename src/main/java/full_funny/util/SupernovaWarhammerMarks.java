package full_funny.util;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import net.neoforged.neoforge.network.PacketDistributor;

import full_funny.item.SupernovaWarhammerItem;
import full_funny.network.SupernovaMarkMessage;

/**
 * 超新星巨锤的「标组」数据（服务端权威）。
 *
 * <p>★ 玩家要求：<b>每个玩家的标组互相独立</b> —— A 标记的生物只属于 A 的组，
 * B 标记的同一种生物属于 B 的组；A 击杀自己组里的生物时<b>只能</b>清理 A 组，
 * 而且发光轮廓也<b>只有给这只生物标组的玩家</b>看得见。
 *
 * <p>所以一个实体不再用一个全局布尔 {@code SuperpowerImmunity} 表示「被标记」，
 * 而是在持久数据里保存<b>标记过它的玩家 UUID 列表</b>：
 * <pre>
 * ForgeData {
 *   SupernovaMarkOwners: [ "uuid-A", "uuid-B" ]   // 谁给这只生物标了组
 *   SuperpowerImmunity: 1b                        // 旧版遗留字段，新逻辑只读不写
 * }
 * </pre>
 *
 * <p>旧存档里只有布尔字段、没有列表的实体被视为「升级前的全局标记」：它没有记录
 * 是哪个玩家标的，所以无法自动拆成按玩家分组。玩家标一次组就会把该实体升级成
 * 新的按玩家列表；要恢复原来的标记，各玩家分别标一次即可。
 *
 * <p>这个类只在服务端调用（潜行右击 / 标组键位切换、击杀复制、跟踪同步）。
 */
public final class SupernovaWarhammerMarks {

	/** 保存「给这只生物标过组的玩家 UUID」的列表键。 */
	public static final String OWNERS_TAG = "SupernovaMarkOwners";

	/** 每个 owner 对应的分组 UUID：{@code {玩家UUID: 分组UUID}}。 */
	public static final String GROUPS_TAG = "SupernovaMarkGroups";

	/**
	 * 旧版（1.1.x）的全局标记字段。
	 *
	 * <p>新逻辑<b>只读不写</b>：它现在只用来识别「升级前就存在的全局标记」。
	 * 这样既不会把旧存档里的标记状态抹掉，也能在标组时判断是否需要提示玩家重新标组。
	 * 新的按玩家分组只认 {@link #OWNERS_TAG} 列表。
	 */
	public static final String LEGACY_TAG = "SuperpowerImmunity";

	/**
	 * 「标组键位」那条路允许多远切换：32 格。
	 *
	 * <p>这不是游戏性范围 —— 客户端用的是原版准星拾取（{@code GameRenderer#pick}），
	 * 只能选到 {@code Player#entityInteractionRange()}（默认 3 格）以内、且没被方块挡住的目标。
	 * 这里留 32 格只是给「交互距离被属性 / 模组拉长」的情况兜底，
	 * 同时挡住「伪造一个远处实体的 id 往服务端发」的包。
	 */
	public static final double MAX_KEY_MARK_DISTANCE = 32.0D;

	/**
	 * 同一只生物的切换去抖（tick）。
	 *
	 * <p>原版<b>按住右键</b>时 {@code Minecraft#startUseItem} 每 4 tick 重来一次
	 * （见 {@code Minecraft.java:2031}），也就是说按住不放会以 5 次/秒的速度来回切换标记。
	 * 5 tick 刚好卡在重复间隔之后一点点：既能吃掉这些自动重发，
	 * 又不影响玩家真的想「标一下再取消」时的手速。
	 */
	private static final long TOGGLE_DEBOUNCE_TICKS = 5L;

	/** 玩家 → 上一次切换的生物 + 当时的游戏刻（只用来去抖，几十个玩家量级）。 */
	private static final Map<UUID, LastToggle> LAST_TOGGLE = new HashMap<>();

	private record LastToggle(int entityId, long tick) {
	}

	private SupernovaWarhammerMarks() {
	}

	/** 读取这只生物的标组 owner 集合（副本，可安全修改）。 */
	public static Set<UUID> owners(Entity entity) {
		return readOwners(entity.getPersistentData());
	}

	/**
	 * 从持久数据里读出所有 owner。
	 *
	 * <p>正常格式是字符串列表 {@code ["uuid-A", "uuid-B"]}。这里额外兼容三种旧格式：
	 * <ul>
	 *   <li>顶层 {@code StringTag}（早期版本只存「一个 UUID 字符串」）——这正是
	 *       「后标记的玩家顶替先标记」的根源：旧代码写字符串，新代码如果只认列表，
	 *       就会把它当成没有 owner 然后整体覆盖；</li>
	 *   <li>顶层 {@code IntArrayTag}（{@code CompoundTag#putUUID} 的写法）；</li>
	 *   <li>复合标签 / 列表元素里的 {@code UUID} 子标签。</li>
	 * </ul>
	 * 把这些旧值读出来后，{@link #toggle} 会用新列表整体重写，完成一次升级。
	 */
	private static Set<UUID> readOwners(CompoundTag data) {
		Tag raw = data.get(OWNERS_TAG);
		if (raw == null) {
			return new HashSet<>();
		}
		Set<UUID> owners = new HashSet<>();
		if (raw instanceof ListTag list) {
			for (int i = 0; i < list.size(); i++) {
				addOwner(owners, list.get(i));
			}
		} else {
			addOwner(owners, raw);
		}
		return owners;
	}

	private static void addOwner(Set<UUID> owners, Tag tag) {
		if (tag == null) {
			return;
		}
		try {
			switch (tag.getId()) {
				// 26.1.2：Tag#getAsString() 被删，改成返回 Optional 的 asString()。
				case Tag.TAG_STRING -> tag.asString().map(UUID::fromString).ifPresent(owners::add);
				// 26.1.2：NbtUtils#loadUUID(Tag) 被删，改用 UUIDUtil#uuidFromIntArray(int[])。
				case Tag.TAG_INT_ARRAY -> {
					if (tag instanceof IntArrayTag intArray) {
						owners.add(UUIDUtil.uuidFromIntArray(intArray.getAsIntArray()));
					}
				}
				case Tag.TAG_COMPOUND -> addOwner(owners, ((CompoundTag) tag).get("UUID"));
				default -> {
					// 未知格式：忽略，不让一条坏数据废掉整只生物的标组。
				}
			}
		} catch (RuntimeException ignored) {
			// 损坏 / 手改过的条目直接跳过。
		}
	}

	/** 这只生物有没有被任何玩家标组（含旧存档的布尔标记）。 */
	public static boolean isMarked(Entity entity) {
		return !owners(entity).isEmpty()
				// 26.1.2：getBoolean(name) 返回 Optional<Boolean>，缺键用 getBooleanOr(name, false)。
				|| entity.getPersistentData().getBooleanOr(LEGACY_TAG, false);
	}

	/** 这只生物是不是被 {@code playerId} 标组的。 */
	public static boolean isMarkedBy(Entity entity, UUID playerId) {
		for (UUID owner : owners(entity)) {
			if (owner.equals(playerId)) {
				return true;
			}
		}
		return false;
	}

	/** 这只生物属于 {@code playerId} 的哪个分组；没有记录（旧标记）返回 {@code null}。 */
	public static UUID groupFor(Entity entity, UUID playerId) {
		if (playerId == null) {
			return null;
		}
		// 26.1.2：getCompound 返回 Optional，缺键用 getCompoundOrEmpty —— 与旧的
		// "getCompound 在缺键时返回新建的空 CompoundTag" 行为一致。
		CompoundTag groups = entity.getPersistentData().getCompoundOrEmpty(GROUPS_TAG);
		String raw = groups.getStringOr(playerId.toString(), "");
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return UUID.fromString(raw);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	/**
	 * 切换「我自己」对这只生物的标组，并返回切换后<b>我</b>是否还标着它。
	 *
	 * <p>只增删自己的 UUID：别人标的组原样保留，所以 A 取消标记不会把 B 的组也取消。
	 *
	 * <p>实现上先读出完整 owner 集合快照，改完再<b>重建</b>一个新列表写回
	 * （而不是直接改 {@code CompoundTag#getList} 返回的列表），这样：
	 * <ul>
	 *   <li>两个玩家先后标记同一只生物时，第二个玩家读到的是「已经含第一个玩家」的集合，
	 *       追加自己的 UUID，不会把前一个 owner 挤掉；</li>
	 *   <li>旧版本留下的「单个 UUID 字符串 / int 数组」会被读进集合并升级成列表格式。</li>
	 * </ul>
	 */
	/**
	 * 切换标组，并把这次标记记到 {@code groupId}（可以为 {@code null}，表示不指定分组）。
	 * <p>一般不要直接调它：走 {@link #toggleFor(ServerPlayer, Entity)}，那里有完整校验。
	 */
	public static boolean toggle(Entity target, Player player, @Nullable UUID groupId) {
		CompoundTag data = target.getPersistentData();
		Set<UUID> owners = new TreeSet<>(readOwners(data));
		boolean marked = owners.add(player.getUUID());
		if (!marked) {
			owners.remove(player.getUUID());
		}

		ListTag list = new ListTag();
		for (UUID owner : owners) {
			list.add(StringTag.valueOf(owner.toString()));
		}
		// 始终写回（包括空列表）：顺手清掉旧格式，避免旧数据和列表同时存在。
		data.put(OWNERS_TAG, list);

		// 26.1.2：getCompound 返回 Optional，缺键用 getCompoundOrEmpty（新建空表，行为同 1.21.1）。
		CompoundTag groups = data.getCompoundOrEmpty(GROUPS_TAG);
		String ownerKey = player.getUUID().toString();
		if (marked && groupId != null) {
			groups.putString(ownerKey, groupId.toString());
		} else {
			groups.remove(ownerKey);
		}
		if (groups.isEmpty()) {
			data.remove(GROUPS_TAG);
		} else {
			data.put(GROUPS_TAG, groups);
		}
		// 注意：这里不再回写 LEGACY_TAG。那个布尔字段现在只代表「升级前的全局标记」，
		// 回写会把新标记伪装成旧标记，也会把旧存档的标记状态抹掉。
		return marked;
	}

	/**
	 * 服务端统一的「切换标组」入口：<b>潜行右击</b>（{@code SupernovaWarhammerItem#interactLivingEntity}）
	 * 与<b>标组键位</b>（{@code SupernovaWarhammerMarkKey} + {@code SupernovaMarkTargetMessage}）都走这里。
	 *
	 * <p>两条路共用同一道校验，因为键位那条是<b>客户端发来的实体 id</b>，属于不可信输入：
	 * <ul>
	 *   <li>目标必须活着、是生物、和玩家在同一个世界、不是玩家自己；</li>
	 *   <li>距离不超过 {@link #MAX_KEY_MARK_DISTANCE}；</li>
	 *   <li>玩家手上（主手或副手）必须拿着超新星巨锤 —— 否则谁都能发个包给任意生物标组。</li>
	 * </ul>
	 *
	 * <p>切完立刻给本人同步一次（客户端轮廓只认本地标记表）。
	 *
	 * @return 真的切换了才为 {@code true}（校验没过 / 目标不存在都是 {@code false}）
	 */
	public static boolean toggleFor(ServerPlayer player, @Nullable Entity target) {
		if (target == null || target == player || !target.isAlive() || !(target instanceof LivingEntity)) {
			return false;
		}
		if (target.level() != player.level()) {
			return false;
		}
		if (player.distanceToSqr(target) > MAX_KEY_MARK_DISTANCE * MAX_KEY_MARK_DISTANCE) {
			return false;
		}
		if (!holdsWarhammerMainHand(player)) {
			return false;
		}
		long now = player.level().getGameTime();
		// 先清掉过期的去抖记录（只留最近一小会儿的，避免名字表随着玩家数一直涨）。
		LAST_TOGGLE.entrySet().removeIf(entry -> now - entry.getValue().tick() > 20L);
		LastToggle last = LAST_TOGGLE.get(player.getUUID());
		if (last != null && last.entityId() == target.getId() && now - last.tick() < TOGGLE_DEBOUNCE_TICKS) {
			// 同一次「按住右键」被原版自动重发：忽略，不然标记会以 5 次/秒来回切。
			return false;
		}
		LAST_TOGGLE.put(player.getUUID(), new LastToggle(target.getId(), now));
		SupernovaWarhammerGroups.ensureDefaults(player);
		SupernovaGroup group = SupernovaWarhammerGroups.active(player);
		toggle(target, player, group != null ? group.id() : null);
		syncTo(player, target);
		return true;
	}

	/**
	 * 主手或副手是不是拿着超新星巨锤（服务端校验用）。
	 *
	 * <p>客户端有一份同名判定（{@code SupernovaWarhammerClientGlow#holdsWarhammer}）：
	 * 那边是 {@code @OnlyIn(Dist.CLIENT)} 的，服务端不能引用，所以这里各自独立一份。
	 */
	public static boolean holdsWarhammer(Player player) {
		return player != null
				&& (player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
						|| player.getOffhandItem().getItem() instanceof SupernovaWarhammerItem);
	}

	/**
	 * <b>主手</b>拿着超新星巨锤。
	 *
	 * <p>★ 玩家要求：标组只认<b>主手</b> —— 副手拿巨锤时可以看轮廓（{@link #holdsWarhammer}），
	 * 但不能给生物标组。服务端校验（{@link #toggleFor}）和客户端的触发判定都用这条。
	 */
	public static boolean holdsWarhammerMainHand(Player player) {
		return player != null && player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem;
	}

	/**
	 * 拿着巨锤的那只手（优先主手）。
	 *
	 * <p>用来挥对的那只手：客户端本地挥手、服务端广播挥手都用它，两边看起来才一致。
	 * 两只手都没有巨锤时返回主手（调用方本来就会先过 {@link #holdsWarhammer} 校验）。
	 */
	public static InteractionHand warhammerHand(Player player) {
		return player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
				? InteractionHand.MAIN_HAND
				: InteractionHand.OFF_HAND;
	}

	/**
	 * 两只生物是否属于同一个标组。
	 *
	 * <p>标组有且只有三种互斥状态：
	 * <ol>
	 *   <li><b>按玩家分组</b>（{@code owners} 非空）：只有和对方<b>至少共享一个 owner，
	 *       且该 owner 对应的分组 UUID 相同</b>才同组。同一个玩家的两个不同分组、
	 *       以及 A / B 不同玩家的组，即使同类型也不会互相波及；</li>
	 *   <li><b>旧存档兼容组</b>（没有 owner，但旧布尔字段为 true）：只能和同样处于
	 *       兼容组的生物同组；</li>
	 *   <li><b>未分组</b>（没有 owner，旧布尔字段为 false）：只能和同样未分组的生物同组。</li>
	 * </ol>
	 *
	 * <p>关键点：未分组（状态 3）<b>绝不能</b>匹配带 owner 的实体（状态 1）。
	 * 否则击杀一只普通生物时，会把周围所有玩家标过组的生物一起清掉 —— 这正是之前的 Bug。
	 */
	public static boolean sharesGroup(Entity a, Entity b) {
		Set<UUID> aOwners = owners(a);
		Set<UUID> bOwners = owners(b);

		if (!aOwners.isEmpty()) {
			if (bOwners.isEmpty()) {
				return false;
			}
			for (UUID owner : aOwners) {
				if (!bOwners.contains(owner)) {
					continue;
				}
				// 同一个玩家可能有多个命名分组：必须 owner + groupId 都一致。
				// 旧存档没有 groupId 的标记双方都为 null 时仍视为同一组。
				UUID aGroup = groupFor(a, owner);
				UUID bGroup = groupFor(b, owner);
				if (Objects.equals(aGroup, bGroup)) {
					return true;
				}
			}
			return false;
		}

		// a 没有任何 owner：只能和同样没有 owner、且旧布尔状态一致的实体同组。
		if (!bOwners.isEmpty()) {
			return false;
		}
		boolean aLegacy = a.getPersistentData().getBooleanOr(LEGACY_TAG, false);
		boolean bLegacy = b.getPersistentData().getBooleanOr(LEGACY_TAG, false);
		return aLegacy == bLegacy;
	}

	/**
	 * 把「这只生物是否被我标组」同步给指定玩家。
	 *
	 * <p>客户端拿不到实体的持久数据，所以发光判断必须靠这个包：服务端在
	 * 切换标组（潜行右击 / 标组键位）、玩家开始跟踪实体（登录 / 走进范围 / 换维度）时各发一次。
	 * 只发给本人，别的玩家收不到 —— 这正是「只有标组者能看见轮廓」。
	 */
	public static void syncTo(ServerPlayer player, Entity entity) {
		if (player.connection == null) {
			return;
		}
		boolean marked = isMarkedBy(entity, player.getUUID());
		UUID groupId = groupFor(entity, player.getUUID());
		SupernovaGroup group = marked ? SupernovaWarhammerGroups.find(player, groupId) : null;
		if (marked && group == null) {
			group = SupernovaWarhammerGroups.active(player);
		}
		int color = marked ? SupernovaWarhammerGroups.colorFor(player, groupId) : 0;
		String groupName = group != null ? group.name() : "";
		String ownerName = marked ? player.getDisplayName().getString() : "";
		PacketDistributor.sendToPlayer(player,
				new SupernovaMarkMessage(entity.getId(), marked, color, groupName, ownerName));
	}

	/** 通知客户端忘掉某个实体 id 的标记（实体离开跟踪范围时用，避免 id 复用后误发光）。 */
	public static void clearOnClient(ServerPlayer player, Entity entity) {
		if (player.connection == null) {
			return;
		}
		PacketDistributor.sendToPlayer(player,
				new SupernovaMarkMessage(entity.getId(), false, 0, "", ""));
	}
}
