package full_funny.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import full_funny.FullFunnyMod;
import full_funny.item.SupernovaWarhammerItem;

/**
 * 客户端记录「<b>我</b>给哪些生物标了组」，并据此决定发光轮廓。
 *
 * <p>★ 玩家要求：<b>组的创建者</b>（= 给那只生物标组的玩家）能看见自己组里生物的轮廓，
 * <b>非组所属者看不见</b>。所以状态必须是每个客户端私有的：服务端只把「你标了它 / 你没标」
 * 发给本人（见 {@code SupernovaMarkMessage}），这个类只保存本地玩家的标记集合 ——
 * 别人的组压根没同步过来，自然看不见。
 *
 * <h3>★ 本轮：轮廓改成自己画（不再借原版 {@code GLOWING}）</h3>
 * 上一版只写了「该不该发光」的判定（{@link #shouldGlow}），却<b>没有任何地方调用它</b>
 * —— 原版那条 {@code shouldEntityAppearGlowing} 的混入早就不在了，于是「标了组也看不见轮廓」。
 *
 * <p>现在交给 {@link SupernovaWarhammerOutlineRenderer}：它在地形之后、实体之前，
 * 先把生物的<b>本体可见像素</b>（实体贴图 / 盔甲贴图按 alpha 抠形；附魔闪光和
 * 手持 / 穿戴物品 sprite 不算本体）画成纯色剪影，再让边圈向屏幕八个方向各偏移
 * 「轮廓粗细」个像素、丢掉落在剪影内部的像素 —— 只剩一圈外轮廓，
 * <b>并且带深度测试</b> —— 方块、生物、手持物都能正确挡住它，不再是穿墙透视。
 * 这个类只负责「哪些生物该画 + 用什么颜色」。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerClientGlow {

	/** 与旧实现一致：手持巨锤时最多看到 64 格内的标组生物。 */
	private static final double GLOW_RANGE = 64.0D;

	/** 没有指定分组时的默认轮廓色（与旧计分板队伍的 {@code ChatFormatting.GOLD} 相同）。 */
	public static final int GOLD = 0xFFAA00;

	/** 实体 id → 分组信息（颜色 / 组名 / 标组者显示名）。只收自己相关的包，所以天然按玩家隔离。 */
	private static final Map<Integer, MarkInfo> MY_MARKS = new HashMap<>();

	/**
	 * <b>额外的描边目标</b>：实体 id → ARGB。
	 *
	 * <p>环绕飞盘复用超新星巨锤那一套剪影描边（屏幕空间膨胀，形状按贴图 alpha 走、
	 * 能被方块 / 生物遮挡、光影下也是纯色），只是颜色固定 {@code D97AFE}、
	 * 而且不需要玩家手上有巨锤。每刻由 {@code OrbitTrailClient} 重填。
	 */
	private static final Map<Integer, Integer> EXTRA_OUTLINES = new HashMap<>();

	/**
	 * <b>环绕飞盘 / 三叉戟本体</b>：实体 id → ARGB。
	 *
	 * <p>玩家要求「跟随飞盘 / 三叉戟的模型要有描边」。它们和 {@link #EXTRA_OUTLINES}
	 * （飞盘锁定的目标）共用同一套剪影管线，但必须<b>单独一层</b>捕获：如果把飞盘本体
	 * 和它锁定的怪画进同一张剪影，两个模型之间的空白也会被膨胀出一圈边，
	 * 看起来就像「描边浮在空气里」。每刻由 {@code OrbitTrailClient} 重填。
	 */
	private static final Map<Integer, Integer> ORBIT_BODIES = new HashMap<>();

	/** 供 Jade 显示的一行分组信息。 */
	public record MarkInfo(int color, String groupName, String ownerName) {
	}

	public static final MarkInfo EMPTY_MARK = new MarkInfo(GOLD, "", "");

	/** 射程指示器当前亮起的目标 id（{@code -1} = 没有），描边与投掷锁定共用这一只。 */
	private static int indicatorOutlineId = -1;

	/** 飞盘指示器锁定目标的描边色（玩家要求改为白色）。 */
	public static final int DISC_OUTLINE_COLOR = 0xFFFFFFFF;

	/** 实体卸载清理的节流计数。 */
	private static int pruneTicker;

	private SupernovaWarhammerClientGlow() {
	}

	/** 网络包入口：记下 / 忘掉「我标过这只生物」，并保存分组颜色、组名、标组者显示名。 */
	public static void setMarked(int entityId, boolean marked, int color, String groupName, String ownerName) {
		if (marked) {
			MY_MARKS.put(entityId, new MarkInfo(
					color & 0xFFFFFF,
					groupName == null ? "" : groupName,
					ownerName == null ? "" : ownerName));
		} else {
			MY_MARKS.remove(entityId);
		}
	}

	/** 本地玩家是否给这只生物标过组（不含手持 / 距离条件）。 */
	public static boolean isMarkedByLocalPlayer(Entity entity) {
		return MY_MARKS.containsKey(entity.getId());
	}

	/** 这只生物轮廓应该用的颜色；没有标记时返回默认金色。 */
	public static int markColor(Entity entity) {
		// 额外目标（环绕飞盘 / 它锁定的生物）优先：它们的颜色是固定的 D97AFE
		Integer extra = EXTRA_OUTLINES.get(entity.getId());
		if (extra != null) {
			return extra & 0xFFFFFF;
		}
		Integer body = ORBIT_BODIES.get(entity.getId());
		if (body != null) {
			return body & 0xFFFFFF;
		}
		MarkInfo info = MY_MARKS.get(entity.getId());
		return info != null ? info.color() : GOLD;
	}

	/** Jade 用：分组信息；没有标记返回 {@link #EMPTY_MARK}。 */
	public static MarkInfo markInfo(Entity entity) {
		return MY_MARKS.getOrDefault(entity.getId(), EMPTY_MARK);
	}

	/**
	 * 本地玩家是不是正握着超新星巨锤（主手或副手）。
	 *
	 * <p>标组本身要用巨锤（潜行 + 标组键，见 {@code SupernovaWarhammerMarkKey}），
	 * 轮廓也只在握着它的时候显示 —— 这是这个功能一直以来的规则（见类注释）。
	 */
	public static boolean holdsWarhammer(Player player) {
		return player != null
				&& (player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
						|| player.getOffhandItem().getItem() instanceof SupernovaWarhammerItem);
	}

	/**
	 * 这一帧<b>要画轮廓</b>的实体列表（{@link SupernovaWarhammerOutlineRenderer} 用）。
	 *
	 * <p>三类来源：
	 * <ol>
	 *   <li><b>标组生物</b>：本地玩家标过它、且正握着超新星巨锤；</li>
	 *   <li><b>{@link #EXTRA_OUTLINES} 里登记的额外目标</b>（环绕飞盘锁定的生物 —— 用同一套
	 *       剪影管线，颜色固定 D97AFE，不要求手持巨锤）；</li>
	 *   <li><b>{@link #ORBIT_BODIES} 里的环绕飞盘 / 三叉戟本体</b>（单独一层剪影）。</li>
	 * </ol>
	 *
	 * <p>过滤条件：在当前世界、{@value #GLOW_RANGE} 格内。
	 * <b>没有视线判断</b> —— 是否被挡住交给深度测试逐像素判定，
	 * 不再用「眼睛能不能看见它」这种一刀切的粗判。
	 */
	public static List<Entity> outlineTargets() {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			return List.of();
		}
		boolean warhammer = holdsWarhammer(player);
		if (EXTRA_OUTLINES.isEmpty() && ORBIT_BODIES.isEmpty() && (MY_MARKS.isEmpty() || !warhammer)) {
			return List.of();
		}
		double rangeSqr = GLOW_RANGE * GLOW_RANGE;
		List<Entity> targets = new ArrayList<>(
				MY_MARKS.size() + EXTRA_OUTLINES.size() + ORBIT_BODIES.size());
		if (warhammer) {
			collect(mc, player, MY_MARKS.keySet(), rangeSqr, targets);
		}
		collect(mc, player, EXTRA_OUTLINES.keySet(), rangeSqr, targets);
		collect(mc, player, ORBIT_BODIES.keySet(), rangeSqr, targets);
		return targets;
	}

	private static void collect(Minecraft mc, LocalPlayer player, Iterable<Integer> ids, double rangeSqr,
			List<Entity> out) {
		for (Integer id : ids) {
			Entity entity = mc.level.getEntity(id);
			if (entity == null || entity == player || entity.isRemoved()) {
				continue;
			}
			if (entity.distanceToSqr(player) > rangeSqr) {
				continue;
			}
			if (!out.contains(entity)) {
				out.add(entity);
			}
		}
	}

	/**
	 * 登记 / 清空「额外的描边目标」（环绕飞盘）。
	 *
	 * <p>每刻由 {@code OrbitTrailClient} 重填一次：只有正在环绕的飞盘才描，
	 * 收手 / 消失后自然不再出现。
	 */
	public static void setExtraOutline(int entityId, int argb) {
		EXTRA_OUTLINES.put(entityId, argb);
	}

	public static void clearExtraOutlines() {
		EXTRA_OUTLINES.clear();
		// 指示器这一笔单独记 id，clearExtraOutlines 不清它（OrbitTrailClient 每刻都会清一遍）。
		indicatorOutlineId = -1;
	}

	/**
	 * 登记 / 清除「射程指示器亮起的目标」描边。
	 *
	 * <p>每 tick 由 {@code DiscRangeIndicator} 按与投掷相同的 {@code huntingTarget} 口径重填；
	 * 换目标时旧的那只立刻撤销描边。
	 */
	public static void setIndicatorOutline(@Nullable LivingEntity target) {
		int id = target == null ? -1 : target.getId();
		if (indicatorOutlineId >= 0 && indicatorOutlineId != id) {
			EXTRA_OUTLINES.remove(indicatorOutlineId);
		}
		indicatorOutlineId = id;
		if (id >= 0) {
			EXTRA_OUTLINES.put(id, DISC_OUTLINE_COLOR);
		}
	}

	/**
	 * 这个实体是「额外描边目标」吗（环绕飞盘的描边层）。
	 *
	 * <p>描边渲染器靠它把实体分到两个描边层：标组生物用超新星巨锤那套粗细，
	 * 飞盘这一层用自己的粗细（配置 {@code throwing_disc.outline_thickness}）。
	 */
	public static boolean isExtraOutline(Entity entity) {
		return EXTRA_OUTLINES.containsKey(entity.getId());
	}

	/**
	 * 这个实体是不是「寻猎锁定的目标」（射程指示器亮起的那只）。
	 *
	 * <p>它同样在 {@link #EXTRA_OUTLINES} 里，但描边走独立的一层、固定 2 像素，
	 * 和飞盘本体的粗细（配置 {@code throwing_disc.outline_thickness}）互不影响。
	 */
	public static boolean isHuntingOutline(Entity entity) {
		return indicatorOutlineId >= 0 && indicatorOutlineId == entity.getId();
	}

	/** 登记一枚「环绕飞盘 / 三叉戟本体」的描边颜色（每刻由 {@code OrbitTrailClient} 重填）。 */
	public static void setOrbitBody(int entityId, int argb) {
		ORBIT_BODIES.put(entityId, argb);
	}

	public static void clearOrbitBodies() {
		ORBIT_BODIES.clear();
	}

	/** 这个实体是不是「环绕飞盘 / 三叉戟本体」（单独一层，不和它锁定的目标混剪影）。 */
	public static boolean isOrbitBody(Entity entity) {
		return ORBIT_BODIES.containsKey(entity.getId());
	}

	/** 诊断用：当前登记的额外描边目标数。 */
	public static int extraOutlineCount() {
		return EXTRA_OUTLINES.size();
	}

	/** 诊断用：当前登记的环绕本体描边数。 */
	public static int orbitBodyCount() {
		return ORBIT_BODIES.size();
	}

	/** 这个实体是不是「我的标组」——给 {@code getTeamColor} 混入用（原版轮廓 / 霓虹光效上色）。 */
	public static boolean isMyMark(Entity entity) {
		return MY_MARKS.containsKey(entity.getId());
	}

	@SubscribeEvent
	public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
		MY_MARKS.clear();
		EXTRA_OUTLINES.clear();
		ORBIT_BODIES.clear();
	}

	@SubscribeEvent
	public static void onClone(ClientPlayerNetworkEvent.Clone event) {
		// 死亡重生 / 换维度会换一个客户端世界，旧 id 全部作废；StartTracking 会重新同步。
		MY_MARKS.clear();
		EXTRA_OUTLINES.clear();
		ORBIT_BODIES.clear();
	}

	@SubscribeEvent
	public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
		MY_MARKS.clear();
		EXTRA_OUTLINES.clear();
		ORBIT_BODIES.clear();
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			if (!MY_MARKS.isEmpty()) {
				MY_MARKS.clear();
			}
			return;
		}
		// 每 20 tick 清一次已经不在世界里的 id：实体走出跟踪范围后客户端实体会被移除，
		// 它的 id 以后可能被新实体复用，留着会让新实体「白捡」一个轮廓。
		if (++pruneTicker < 20) {
			return;
		}
		pruneTicker = 0;
		MY_MARKS.keySet().removeIf(id -> mc.level.getEntity(id) == null);
	}
}
