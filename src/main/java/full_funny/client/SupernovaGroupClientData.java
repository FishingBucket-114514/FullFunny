package full_funny.client;

import java.util.List;
import java.util.UUID;

// 26.1.2：javax.annotation（Java EE 的 JSR-305，JDK 25 已不再随附）统一换成 jspecify。
// 原版 26.1.2 自己用的就是 org.jspecify.annotations.Nullable。
import org.jspecify.annotations.Nullable;

import full_funny.util.SupernovaGroup;

/** 客户端缓存：服务端发来的分组列表和当前选中项。 */
public final class SupernovaGroupClientData {

	private static List<SupernovaGroup> groups = List.of();
	private static UUID active;

	private SupernovaGroupClientData() {
	}

	public static void set(List<SupernovaGroup> newGroups, @Nullable UUID newActive) {
		groups = List.copyOf(newGroups);
		active = newActive;
	}

	public static List<SupernovaGroup> groups() {
		return groups;
	}

	@Nullable
	public static UUID active() {
		return active;
	}

	@Nullable
	public static SupernovaGroup find(UUID id) {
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
}
