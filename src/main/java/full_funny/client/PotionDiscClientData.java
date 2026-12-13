package full_funny.client;

import full_funny.potion.PotionDiscData;

/** 客户端缓存：药水飞盘界面当前显示的条目数据。 */
public final class PotionDiscClientData {

	private static PotionDiscData data = new PotionDiscData(java.util.List.of());
	private static boolean offhand;

	private PotionDiscClientData() {
	}

	public static void set(PotionDiscData newData, boolean newOffhand) {
		data = newData;
		offhand = newOffhand;
	}

	public static PotionDiscData data() {
		return data;
	}

	public static boolean offhand() {
		return offhand;
	}
}
