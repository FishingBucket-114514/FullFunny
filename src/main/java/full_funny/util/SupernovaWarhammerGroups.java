package full_funny.util;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import net.neoforged.neoforge.network.PacketDistributor;

import full_funny.item.SupernovaWarhammerItem;
import full_funny.network.SupernovaGroupActionMessage;
import full_funny.network.SupernovaGroupsMessage;

/**
 * 超新星巨锤的「分组」数据（服务端权威，存在玩家 PersistentData 里）。
 *
 * <p>每个玩家有自己独立的分组列表；右键生物时，生物会被记到当前选中的分组里。
 * 分组只影响轮廓颜色和分组列表，不影响 {@link SupernovaWarhammerMarks#sharesGroup}
 * 的按玩家隔离逻辑。
 */
public final class SupernovaWarhammerGroups {

	/** 分组列表键：{@code [{Id,Name,Color}, ...]}。 */
	public static final String GROUPS_TAG = "SupernovaWarhammerGroups";

	/** 当前选中分组 UUID 的键（字符串）。 */
	public static final String ACTIVE_TAG = "SupernovaWarhammerActiveGroup";

	public static final String DEFAULT_NAME = "默认分组";
	public static final int DEFAULT_COLOR = SupernovaGroup.DEFAULT_COLOR;
	public static final int MAX_GROUPS = 32;

	private SupernovaWarhammerGroups() {
	}

	/** 读取玩家分组；不保证至少有一个，调用方通常先 {@link #ensureDefaults(Player)}。 */
	public static List<SupernovaGroup> groups(Player player) {
		CompoundTag data = player.getPersistentData();
		// 26.1.2：CompoundTag 的读接口全改成 Optional / *Or 便捷方法，而且 getList
		// 不再需要（也不再接受）元素类型参数（旧的 getList(name, Tag.TAG_COMPOUND) 已删）。
		ListTag list = data.getListOrEmpty(GROUPS_TAG);
		List<SupernovaGroup> result = new ArrayList<>();
		for (int i = 0; i < list.size(); i++) {
			CompoundTag tag = list.getCompoundOrEmpty(i);
			try {
				UUID id = UUID.fromString(tag.getStringOr("Id", ""));
				if (result.stream().anyMatch(group -> group.id().equals(id))) {
					continue;
				}
				result.add(new SupernovaGroup(id, tag.getStringOr("Name", ""), tag.getIntOr("Color", 0)));
			} catch (RuntimeException ignored) {
				// 坏条目跳过，不让一条手改数据废掉整个列表。
			}
		}
		return result;
	}

	/**
	 * 保证玩家至少有一个分组，且当前选中分组有效。
	 *
	 * <p>空列表自动补一个「默认分组」；选中项失效时落到第一个分组。
	 */
	public static void ensureDefaults(Player player) {
		List<SupernovaGroup> groups = groups(player);
		UUID active = activeId(player);
		boolean changed = false;
		if (groups.isEmpty()) {
			groups.add(new SupernovaGroup(UUID.randomUUID(), DEFAULT_NAME, DEFAULT_COLOR));
			active = groups.get(0).id();
			changed = true;
		}
		if (active == null || find(groups, active) == null) {
			active = groups.get(0).id();
			changed = true;
		}
		if (changed || player.getPersistentData().getListOrEmpty(GROUPS_TAG).isEmpty()) {
			write(player, groups, active);
		}
	}

	/** 当前选中分组；没有时返回默认分组（并确保已写入）。 */
	public static SupernovaGroup active(Player player) {
		ensureDefaults(player);
		List<SupernovaGroup> groups = groups(player);
		UUID active = activeId(player);
		SupernovaGroup group = find(groups, active);
		return group != null ? group : groups.get(0);
	}

	public static SupernovaGroup find(Player player, UUID id) {
		if (id == null) {
			return null;
		}
		return find(groups(player), id);
	}

	public static UUID activeId(Player player) {
		// 26.1.2：getString(name) 返回 Optional<String>，缺键用 getStringOr 拿空串（与 1.21.1 行为一致）。
		String value = player.getPersistentData().getStringOr(ACTIVE_TAG, "");
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return UUID.fromString(value);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	/** 某只生物在玩家视角下使用的轮廓色。找不到对应分组时回落到当前分组。 */
	public static int colorFor(Player player, UUID groupId) {
		SupernovaGroup group = find(player, groupId);
		if (group == null) {
			group = active(player);
		}
		return group != null ? group.color() : DEFAULT_COLOR;
	}

	/** 新建或更新分组并保存；{@code id} 为空 / 找不到时新建。 */
	public static void save(ServerPlayer player, UUID id, String name, int color) {
		ensureDefaults(player);
		List<SupernovaGroup> groups = groups(player);
		SupernovaGroup existing = find(groups, id);
		if (existing == null) {
			if (groups.size() >= MAX_GROUPS) {
				return;
			}
			UUID newId = UUID.randomUUID();
			groups.add(new SupernovaGroup(newId, name, color));
		} else {
			groups.set(groups.indexOf(existing), new SupernovaGroup(id, name, color));
		}
		write(player, groups, activeId(player));
		syncMarked(player);
	}

	public static void delete(ServerPlayer player, UUID id) {
		if (id == null) {
			return;
		}
		ensureDefaults(player);
		List<SupernovaGroup> groups = groups(player);
		groups.removeIf(group -> group.id().equals(id));
		if (groups.isEmpty()) {
			groups.add(new SupernovaGroup(UUID.randomUUID(), DEFAULT_NAME, DEFAULT_COLOR));
		}
		UUID active = activeId(player);
		if (id.equals(active) || find(groups, active) == null) {
			active = groups.get(0).id();
		}
		write(player, groups, active);
		syncMarked(player);
	}

	public static void select(ServerPlayer player, UUID id) {
		ensureDefaults(player);
		List<SupernovaGroup> groups = groups(player);
		SupernovaGroup group = find(groups, id);
		if (group == null) {
			return;
		}
		write(player, groups, group.id());
		// 旧标记 / 没有分组记录的标记会回落到当前分组，需要刷新轮廓色。
		syncMarked(player);
	}

	/** 发给客户端并打开分组界面。 */
	public static void openScreen(ServerPlayer player) {
		ensureDefaults(player);
		send(player, true);
	}

	/** 手上（主手或副手）是否拿着超新星巨锤。 */
	private static boolean holdingWarhammer(Player player) {
		return player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
				|| player.getOffhandItem().getItem() instanceof SupernovaWarhammerItem;
	}

	/** 处理客户端动作并回发最新列表。 */
	public static void handleAction(ServerPlayer player, SupernovaGroupActionMessage.Action action,
			UUID groupId, String name, int color) {
		switch (action) {
			case REQUEST -> {
				// ★ 玩家要求：界面入口从「右击」改成「按 G」。客户端已经校验过手持，
				// 服务端再验一次（数据包不可信），不手持巨锤就不给开。
				if (holdingWarhammer(player)) {
					openScreen(player);
				}
				return;
			}
			case SAVE -> save(player, groupId, name, color);
			case DELETE -> delete(player, groupId);
			case SELECT -> select(player, groupId);
		}
		send(player, false);
	}

	private static void send(ServerPlayer player, boolean open) {
		List<SupernovaGroup> groups = groups(player);
		PacketDistributor.sendToPlayer(player,
				new SupernovaGroupsMessage(List.copyOf(groups), activeId(player), open));
	}

	/**
	 * 分组颜色 / 删除变化后，把玩家已经标过的生物重新同步一遍颜色。
	 *
	 * <p>只在玩家主动保存 / 删除分组时调用，频率很低；遍历当前世界实体，
	 * 只会给「确实被该玩家标过」的实体发包。
	 */
	private static void syncMarked(ServerPlayer player) {
		if (!(player.level() instanceof net.minecraft.server.level.ServerLevel level)) {
			return;
		}
		for (Entity entity : level.getAllEntities()) {
			if (SupernovaWarhammerMarks.isMarkedBy(entity, player.getUUID())) {
				SupernovaWarhammerMarks.syncTo(player, entity);
			}
		}
	}

	private static SupernovaGroup find(List<SupernovaGroup> groups, UUID id) {
		if (id == null) {
			return null;
		}
		for (SupernovaGroup group : groups) {
			if (group.id().equals(id)) {
				return group;
			}
		}
		return null;
	}

	private static void write(Player player, List<SupernovaGroup> groups, UUID active) {
		ListTag list = new ListTag();
		for (SupernovaGroup group : groups) {
			CompoundTag tag = new CompoundTag();
			tag.putString("Id", group.id().toString());
			tag.putString("Name", group.name());
			tag.putInt("Color", group.color());
			list.add(tag);
		}
		CompoundTag data = player.getPersistentData();
		data.put(GROUPS_TAG, list);
		if (active != null) {
			data.putString(ACTIVE_TAG, active.toString());
		} else {
			data.remove(ACTIVE_TAG);
		}
	}
}
