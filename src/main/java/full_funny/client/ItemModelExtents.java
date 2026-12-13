package full_funny.client;

import java.util.List;

import org.joml.Vector3f;
import org.joml.Vector3fc;

import net.minecraft.client.resources.model.geometry.BakedQuad;

/**
 * 物品模型包围盒（extents）计算，带一点外扩余量。
 *
 * <p>为什么需要外扩：26.1.2 的 GUI 对「超出槽位的物品」走
 * {@code OversizedItemRenderer}（渲染到 PiP 纹理再 blit），矩形来自
 * {@code GuiItemRenderState#calculateOversizedItemBounds}：
 *
 * <pre>
 *   actualXSize = ceil(aabb.xsize * 16)
 *   actualYSize = ceil(aabb.ysize * 16)
 *   actualX     = x + floor(aabb.minX * 16) + 8
 *   actualY     = y - floor(aabb.maxY * 16) + 8
 * </pre>
 *
 * 给的是<b>整像素</b>矩形：只要模型的顶点没落在整像素上（我们的模型是 3D 立方体，
 * 还被 {@code display.gui} 旋转过，几乎必然不是整像素），最上面 / 最左边就会差
 * 不到 1 像素被切掉 —— 观感就是「上面还有一小部分被遮挡」。
 *
 * <p>所以这里把原始 AABB 每个方向外扩 {@link #PAD}（0.09 格 ≈ 1.44 像素），返回 8 个角点
 * 当作 extents。外扩只会让 PiP 纹理大一点点（多出来的部分是透明的），不影响世界内渲染：
 * 世界里的剔除/GUI 里的包围盒都只是「够不够大」。
 */
public final class ItemModelExtents {

	/** 每个方向的外扩量（单位：格；1 像素 = 1/16 = 0.0625）。 */
	private static final float PAD = 0.09F;

	private ItemModelExtents() {
	}

	/** 与 {@code CuboidItemModelWrapper.computeExtents} 等价，但 AABB 每边多留 {@link #PAD}。 */
	public static Vector3fc[] computePadded(List<BakedQuad> quads) {
		Vector3fc[] raw = CuboidExtents.compute(quads);
		if (raw.length == 0) {
			return raw;
		}
		float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
		float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
		for (Vector3fc v : raw) {
			minX = Math.min(minX, v.x());
			minY = Math.min(minY, v.y());
			minZ = Math.min(minZ, v.z());
			maxX = Math.max(maxX, v.x());
			maxY = Math.max(maxY, v.y());
			maxZ = Math.max(maxZ, v.z());
		}
		minX -= PAD;
		minY -= PAD;
		minZ -= PAD;
		maxX += PAD;
		maxY += PAD;
		maxZ += PAD;

		Vector3fc[] padded = new Vector3fc[8];
		int i = 0;
		for (float x : new float[] { minX, maxX }) {
			for (float y : new float[] { minY, maxY }) {
				for (float z : new float[] { minZ, maxZ }) {
					padded[i++] = new Vector3f(x, y, z);
				}
			}
		}
		return padded;
	}

	/** 只是给 {@link net.minecraft.client.renderer.item.CuboidItemModelWrapper#computeExtents} 起个别名。 */
	private static final class CuboidExtents {
		private static Vector3fc[] compute(List<BakedQuad> quads) {
			return net.minecraft.client.renderer.item.CuboidItemModelWrapper.computeExtents(quads);
		}
	}
}
