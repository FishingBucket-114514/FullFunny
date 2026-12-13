package full_funny.util;

import java.util.UUID;

/**
 * 超新星巨锤的一个「分组」：名称 + 颜色。
 *
 * <p>颜色只存 RGB（{@code 0xRRGGBB}），渲染轮廓时再补不透明 alpha。
 */
public record SupernovaGroup(UUID id, String name, int color) {

	public static final int DEFAULT_COLOR = 0xFFAA00;

	public SupernovaGroup {
		if (id == null) {
			throw new IllegalArgumentException("group id cannot be null");
		}
		String clean = name == null ? "" : name.strip();
		if (clean.isEmpty()) {
			clean = "未命名分组";
		}
		if (clean.length() > 32) {
			clean = clean.substring(0, 32);
		}
		name = clean;
		color &= 0xFFFFFF;
	}

	public int argb() {
		return 0xFF000000 | color;
	}
}
