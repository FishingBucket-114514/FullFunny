package full_funny.client;

// 26.1.2：net.minecraft.Util 整体挪到了 net.minecraft.util.Util（只有包名变，getMillis 还在）。
import net.minecraft.util.Util;
import net.minecraft.util.Mth;

/**
 * 缩放倍率的<b>关键帧曲线</b>（主视角放大和自由视角相机缩放共用同一套）。
 *
 * <p>曲线是<b>对数倍率空间里的三次 Hermite 曲线</b>：{@code log(倍率)} 均匀变化时，
 * 画面「被放大多少倍」的主观速度才是均匀的（1→4 倍与 4→16 倍看起来一样快），
 * 不会出现「倍率越大、同样的显示变化越不明显」的先快后慢。
 *
 * <p>每个关键帧有三条约束：
 * <ul>
 *   <li><b>终点速度为 0</b>：曲线是「贴」到目标倍率上的，落点不会突然定住；</li>
 *   <li><b>起点速度沿用当前速度</b>：滚轮中途改目标、松开再按，都从画面<b>正在移动</b>
 *       的速度接上去，不会先刹停再重新起步（之前「滑到一半停一下」就是这里断开的）；</li>
 *   <li><b>起点速度做单调限制</b>（≤ 3 倍平均速度）：即使上一帧速度很快，也不会冲过
 *       目标再弹回来。</li>
 * </ul>
 *
 * <p>时长是按<b>峰值速度</b>算出来的，不是拍脑袋写的常数：
 * {@code 时长 = 3 × |Δlog(倍率)| ÷ 峰值速度上限}，再夹在 90～360ms 之间。
 * 因此滚轮一格很快、1→16 这种大跨度也不会拖太久，而且不同距离下<b>最大缩放速度
 * 基本一致</b> —— 「放大的速度」是算好的，不会距离越大越慢或越快。
 *
 * <p>线程安全：只在客户端渲染 / 事件线程上取用，和原来的静态倍率字段一样。
 */
final class ZoomAnimation {

	/**
	 * 峰值缩放速度上限：每秒跨多少「e 倍」（约 2.718 倍 / 秒）。
	 *
	 * <p>三次 Hermite 带着上限起点速度时，峰值速度最多是平均速度的 3 倍，
	 * 所以时长 = 3 × 对数距离 ÷ 这个上限。从静止起步时实际峰值约为它的一半
	 * （约 11 e 倍 / 秒），这个值是体感比较利落、又不至于看不清中间过程的档位。
	 */
	private static final double MAX_PEAK_E_FOLD_PER_SECOND = 22.0D;

	/** 三次 Hermite 的峰值系数：峰值速度 = 3 × 平均速度。 */
	private static final double PEAK_FACTOR = 3.0D;

	/** 再小的调整也至少给 90ms：滚轮一格不会看起来像瞬移。 */
	private static final double MIN_DURATION_MS = 90.0D;

	/** 再大的跨度也封顶 360ms：1→16 不会被拖成慢动作。 */
	private static final double MAX_DURATION_MS = 360.0D;

	/** 当前显示倍率。 */
	private double value;

	/** 本段曲线的起点对数倍率，以及终点相对起点的对数距离（带符号）。 */
	private double fromLog;
	private double logSpan;

	/** 本段曲线的目标倍率（倍率空间，用来判断要不要重新起一段）。 */
	private double target;

	/**
	 * 起点归一化斜率 {@code m0 = velocity × duration / logSpan}，限制在 0..3。
	 *
	 * <p>归一化后曲线在 s=0 处的导数正好等于它，s=1 处为 0；0..3 是三次 Hermite
	 * 的单调区间，所以不会过冲。
	 */
	private double startSlope;

	/** 当前对数倍率速度（log 倍率 / 毫秒），下一段曲线用它接上速度。 */
	private double velocity;

	/** 本段曲线的起始时间戳（ms）和时长（ms）。 */
	private long startMs;
	private double durationMs;

	ZoomAnimation(double initial) {
		reset(initial);
	}

	/** 当前倍率（不推进动画；渲染时想拿「这一帧的值」用这个）。 */
	double value() {
		return value;
	}

	/**
	 * 把动画朝 {@code aim} 推进一帧，并返回推进后的倍率。
	 *
	 * <p>{@code aim} 没变时沿用当前关键帧；变了（按住 / 松开 / 滚轮改目标）就以当前
	 * 位置和当前速度为起点重新起一段曲线，所以中途改目标既不会跳变、也不会停顿。
	 */
	double update(double aim) {
		long now = Util.getMillis();
		if (aim != target) {
			retarget(aim, now);
		}
		advance(now);
		return value;
	}

	/** 以当前位置 + 当前速度为新起点，朝 {@code aim} 起一段新的关键帧。 */
	private void retarget(double aim, long now) {
		double currentLog = Math.log(Math.max(value, 1.0E-6D));
		double aimLog = Math.log(Math.max(aim, 1.0E-6D));
		double span = aimLog - currentLog;

		fromLog = currentLog;
		logSpan = span;
		target = aim;
		startMs = now;

		if (Math.abs(span) < 1.0E-6D) {
			// 已经在目标上：不用动画，直接收尾。
			value = aim;
			velocity = 0.0D;
			startSlope = 0.0D;
			durationMs = 0.0D;
			return;
		}

		// 峰值速度决定时长：跨度越大给的时间越长，但封顶，保证大跨度也不会慢。
		durationMs = Mth.clamp(
				Math.abs(span) * PEAK_FACTOR / MAX_PEAK_E_FOLD_PER_SECOND * 1000.0D,
				MIN_DURATION_MS, MAX_DURATION_MS);

		// 只在「还没走过头」时沿用当前速度；目标反向时必然要经过 0，不能硬拽。
		double slope = span * velocity > 0.0D ? velocity * durationMs / span : 0.0D;
		startSlope = Mth.clamp(slope, 0.0D, PEAK_FACTOR);
	}

	/** 按真实时间求这一帧的曲线值。 */
	private void advance(long now) {
		if (durationMs <= 0.0D) {
			value = target;
			velocity = 0.0D;
			return;
		}
		double t = Mth.clamp((now - startMs) / durationMs, 0.0D, 1.0D);

		// 三次 Hermite：p(s) = (s³-2s²+s)·m0 + (3s²-2s³)
		// p(0)=0、p(1)=1、p'(0)=m0、p'(1)=0。
		double h01 = t * t * (3.0D - 2.0D * t);
		double h10 = t * (t - 1.0D) * (t - 1.0D);
		double p = h01 + h10 * startSlope;
		value = Math.exp(fromLog + logSpan * p);

		// p'(s) = m0·(3s²-4s+1) + 6s(1-s)
		double dp = startSlope * (3.0D * t * t - 4.0D * t + 1.0D) + 6.0D * t * (1.0D - t);
		velocity = logSpan * dp / durationMs;

		if (t >= 1.0D) {
			// 终点速度本身就是 0，这里只抹掉浮点误差，不是「跳」过去。
			value = target;
			velocity = 0.0D;
		}
	}

	/** 立即归位（离开世界 / 开关自由视角时用），不播动画。 */
	void reset(double newValue) {
		value = newValue;
		fromLog = Math.log(Math.max(newValue, 1.0E-6D));
		logSpan = 0.0D;
		target = newValue;
		startSlope = 0.0D;
		velocity = 0.0D;
		startMs = Util.getMillis();
		durationMs = 0.0D;
	}
}
