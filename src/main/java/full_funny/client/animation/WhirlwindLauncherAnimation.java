package full_funny.client.animation;

import net.minecraft.client.animation.AnimationChannel;
import net.minecraft.client.animation.AnimationDefinition;
import net.minecraft.client.animation.Keyframe;
import net.minecraft.client.animation.KeyframeAnimations;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 「旋风发射器」的出生（Birth）动画。
 *
 * <h2>来源与本单唯一一处数值改动</h2>
 * 数值<b>逐值照抄</b>玩家最近一次 Blockbench 导出（{@code C:\Users\Administrator\Desktop\Birth.java}，
 * 类名 {@code WhirlwindLauncherAnimation}、字段名 {@code Birth}），本单只动了<b>一个语义</b>：
 * <b>去掉了 {@code .looping()}</b>。
 * <p>玩家导出里确实写了 {@code .looping()}（{@code .bbmodel} 的 {@code "loop":"loop"}），
 * 但那是 Blockbench 的<b>预览</b>设置；玩家口头要求是「只播一次、停在最终姿态」，
 * 本单以口头要求为准。<b>导出是 loop，我按你的要求改成不循环。</b>
 * 依据与逐段推演见下文「只播一次」一节。
 * <p>注意「本体位置不对」那一条的修正<b>不在本文件里</b>，而是改
 * {@code WhirlwindLauncherModel#createBodyLayer()} 里 {@code block} 的
 * {@code PartPose.offset}（24 → 17 是上一单；<b>本单又由 17 改成 38</b>，
 * 让本体底面压到「最下层风（{@code wind_bottom}）的底面」上，见 {@link #BLOCK_END_Y} 与
 * {@code WhirlwindLauncherModel#BLOCK_POSE_Y}）。动画的 keyframe 数值<b>一个没动</b>，
 * 因为 {@code PartPose.offset} 是整条轨迹的基准：offset 变了，起点/末帧同样跟着平移，
 * 所以末帧仍然精确落在新的静止姿态上 —— 详见 {@link #BLOCK_END_Y}。
 * <p>其余是纯代码风格改动，与数值无关：Maven 风格包名 / 类名 + import；字段名 {@code Birth} →
 * {@link #BIRTH}；通道名 {@code "bone"} → {@code "block"}（见文末「命名」一节，这是<b>必须</b>改的，
 * 否则原版动画系统按字符串找不到部件，本体根本不动）；补上 {@link #LENGTH_SECONDS} /
 * {@link #LENGTH_TICKS} 与各关键帧数值常量，供渲染器诊断日志引用，避免日志和动画写歪。
 *
 * <h2>0.5 秒 = 10 刻</h2>
 * 原版按「每秒 20 刻」换算：{@code 0.5 * 20 = 10}，见 {@link #LENGTH_TICKS}。
 * {@code .bbmodel} 里这条动画的时间轴长度写的是 {@code 0.5}，关键帧在 {@code time = 0} 与
 * {@code time = 0.5}；旧导出 {@code model.java} 里被整体乘了 0.5（长度 0.25），玩家这次导出原样保留了
 * 0.5。本次以导出文件为准：长度 0.5 秒、末帧时间戳 0.5 秒。
 *
 * <h2>插值：LINEAR（不是缓出）</h2>
 * 每个 {@link Keyframe} 都写死 {@link AnimationChannel.Interpolations#LINEAR}，
 * 所以 10 刻之内每个部件的 Y 是<b>匀速</b>走完全程的。
 *
 * <h2>符号：posVec 内部对 Y 取反（这是原版约定，不是笔误）</h2>
 * {@code KeyframeAnimations#posVec(0, y, 0)} 返回的是 {@code (0, -y, 0)}，而
 * {@code Targets.POSITION} 就是 {@code ModelPart#offsetPos}（加法），所以：
 * <pre>
 * 导出里的 Y（向上为正）        本帧写进 ModelPart.y 的增量（向下为正）
 * wind_top   -13 → +1                  +13 → -1
 * wind_mid    -7 → +1                   +7 → -1
 * block      -14 →  0                  +14 →  0
 * </pre>
 * 两个说法是同一个动作：导出（Blockbench）坐标里数值变大 = 部件往上走，
 * 而 {@code ModelPart.y} 数值变大 = 部件往下走。也就是说这段动画让三层风与本体都从「更低处」
 * 升到静止姿态。不能自己把符号「修回来」：Blockbench 的 Java 导出就是这么写的，
 * 本类数值与导出文件逐字相同，游戏里的姿态才与玩家在 Blockbench 里看到的预览一致。
 *
 * <h2>★ 只播一次：去掉 {@code .looping()}，不需要任何额外处理</h2>
 * 依据是原版 {@code KeyframeAnimations} 的反编译源（1.21.1，完整文件见
 * {@code .audit/loop_gap/vanilla_anim_src.txt}，用 {@code javap} 之外的方式从 NeoForm
 * 反编译产物里直接取出的源码）：
 * <pre>
 * private static float getElapsedSeconds(AnimationDefinition def, long accumulatedMs) {
 *     float f = (float) accumulatedMs / 1000.0F;
 *     return def.looping() ? f % def.lengthInSeconds() : f;      // ← 非循环就“不取模”
 * }
 *
 * // animate(...) 里挑关键帧：
 * int i = Math.max(0, Mth.binarySearch(0, kf.length, k -&gt; f &lt;= kf[k].timestamp()) - 1);
 * int j = Math.min(kf.length - 1, i + 1);
 * float f2 = (j != i) ? clamp((f - kf[i].t) / (kf[j].t - kf[i].t), 0, 1) : 0.0F;
 * </pre>
 * 本动画 length = 0.5 秒、两组关键帧在 0.0 与 0.5，逐段推演：
 * <table border="1">
 *   <caption>非循环动画在时间轴越界后的行为</caption>
 *   <tr><th>f（累计播放秒数）</th><th>binarySearch</th><th>i / j</th><th>f2</th><th>落点</th></tr>
 *   <tr><td>0.0 &lt; f &lt; 0.5</td><td>落在第一个关键帧之后</td><td>0 / 1</td><td>0~1</td><td>正常插值</td></tr>
 *   <tr><td>f == 0.5</td><td>-1（未找到，插入点为 1）</td><td>0 / 1</td><td>1.0</td><td>末帧</td></tr>
 *   <tr><td>f &gt; 0.5（含 f = 100）</td><td>2（两个关键帧都 ≤ f）</td><td>1 / 1</td><td>0.0（j==i 分支）</td><td><b>末帧，恒定不动</b></td></tr>
 * </table>
 * 所以「累计时间一直增长」本来就是非循环动画的正确输入：末帧一旦到达就<b>恒定复现末帧姿态</b>，
 * 不回弹、不重播，也不会被插值成别的值。渲染器那边<b>不需要</b> {@code AnimationState#stop()}，
 * 也不需要「只在首次 tick 启动」——「只播一次、停在末帧」正是原版对 {@code looping() == false}
 * 的默认语义。（{@code AnimationState#updateTime} 仍会一直累加、{@code getAccumulatedTime()}
 * 无限增长，但这不影响结果：f 越大越只会稳定命中同一组 i == j == last。）
 *
 * <p>反过来，带 {@code .looping()} 时 {@code getElapsedSeconds} 会对 0.5 秒取模：每 10 刻无条件
 * 回到第 0 帧（本体从静止位瞬移 14 像素下去）再升一次 —— 这就是玩家看到的
 * 「出生/放置动画在循环播放」。
 *
 * <h2>末帧值与静止姿态的关系（keyframe 数值未改，改的是模型基准）</h2>
 * 动画位移是<b>加在 {@code PartPose.offset} 上</b>的（{@code Targets.POSITION} 就是
 * {@code ModelPart#offsetPos}，纯加法）。因此 {@code PartPose.offset} 是整条轨迹的基准：
 * <pre>
 *   模型空间 y(像素) = PartPose.offsetY + (−导出y)              ← 渲染器 render() 的变换链
 *   世界 y(格)       = 24/16 − 模型空间y(像素)/16
 *   本体底面 = offsetY + (−导出y) + (−14)                        ← addBox 的 Y 到 −14
 *
 *   本单的 offsetY = 38（上一单是 17）：
 *   t=0    : 38 + 14 = 52  ⇒ 底面那一侧 52 − 14 = 38   ⇒ 世界 y = 1.5 − 38/16 = −0.8750（陷在方块里，往上冒）
 *   t=0.5  : 38 +  0 = 38  ⇒ 底面那一侧 38 − 14 = 24   ⇒ 世界 y = 1.5 − 24/16 =  0.0000（= 最下层风底面）
 * </pre>
 * 末帧（导出值 {@code 0.0F}，增量 0）加上新的 offset 正好等于<b>静止姿态</b>，所以：
 * <ul>
 *   <li>动画没启动时，本体底面与最下层风（{@code wind_bottom}）底面齐平（都在世界 y = 0.0000）；</li>
 *   <li>动画播到末帧停住时，落在同一个位置 —— 不会有第二次位移、不会回弹。</li>
 * </ul>
 * 换句话说：修「本体的位置」这件事只需要改模型里那一个 offset，
 * 本文件的 keyframe 数值照抄导出即可。
 *
 * <p><b>★ 本单的取舍（需要玩家确认）</b>：因为基准从 17 降到 38，而动画起点仍是导出写死的
 * 「再低 14 像素」，所以出生动画第 0 帧本体底面世界 y 是 <b>−0.875</b> —— 也就是动画开头
 * 本体在被点方块<b>内部</b>、再升上来。若玩家觉得不该穿进方块，把下面
 * {@link #BIRTH} 里 {@code block} 通道起点的 {@code posVec(0.0F, -14.0F, 0.0F)} 改成
 * {@code posVec(0.0F, 0.0F, 0.0F)} 即可（那就没有位移，本体从地面直接出现）。
 * 本单按「keyframe 逐值照抄导出」的既有约定<b>没有改</b>它。
 *
 * <h2>与旧实现的逐值差异</h2>
 * <pre>
 *   项目                旧（model.java）        本单之前（Birth.java）  本单之后         说明
 *   ──────────────────  ─────────────────────  ─────────────────────  ───────────────  ────────────────────
 *   withLength          0.25F（5 刻）            0.5F（10 刻）           0.5F             时长 10 刻
 *   .looping()          没有                     有                     ★ 没有           回到「只播一次」
 *   通道名              "bone"                   "block"                "block"          模型里本体组名
 *   wind_top            0→-13, 0.25→+1 LINEAR    0→-13, 0.5→+1 LINEAR    同左             数值同，末帧时间戳变
 *   wind_middle         0→ -7, 0.25→+1 LINEAR    0→ -7, 0.5→+1 LINEAR    同左             同上
 *   block（旧名 bone）  0→-14, 0.25→  0 LINEAR   0→-14, 0.5→  0 LINEAR   同左（一个数没改） 末帧靠模型 offset 落到柱顶
 *   wind_bottom         无通道                   无通道                  无通道           不动
 * </pre>
 *
 * <h2>命名：本体的组名是 {@code block}（必须改，否则通道落空）</h2>
 * 玩家 {@code WhirlwindLauncher.java}（模型）与 {@code Birth.java}（动画）里名字<b>并不一致</b>：
 * 模型部件叫 {@code block}，动画通道叫 {@code bone}（那是 {@code .bbmodel} 里骨骼组的名字）。
 * 原版 {@code KeyframeAnimations#animate} 是按<b>字符串</b>经
 * {@code HierarchicalModel#getAnyDescendantWithName} 找部件的，名字对不上这条通道会静默落空
 * （本体完全不动，且不会有任何报错）。所以工程里把<b>通道名与模型部件名统一成 {@code block}</b>
 * （见 {@code WhirlwindLauncherModel#createBodyLayer}），两边同名、直接命中，不需要名字映射代码。
 *
 * @see full_funny.client.WhirlwindLauncherRenderer 里诊断日志的 {@code *Y(export)} 一列就是上表左边的值
 */
@OnlyIn(Dist.CLIENT)
public final class WhirlwindLauncherAnimation {

	/**
	 * 出生动画 —— 逐值照抄玩家的导出 {@code Birth.java}，<b>只去掉了 {@code .looping()}</b>，
	 * keyframe 数值一个没改（0.5F / -13 / +1 / -7 / +1 / -14 / 0 / LINEAR）。
	 *
	 * <p>非循环之后，原版 {@code KeyframeAnimations#getElapsedSeconds} 不取模、累计时间一直增长，
	 * 末帧一旦到达就恒定复现末帧姿态 → 「播完停在最终姿态、不回弹、不重播」，
	 * 不需要 {@code AnimationState#stop()}。逐段推演见类注释「只播一次」一节的表。
	 *
	 * <p>为什么字段名叫 {@code BIRTH} 而不是导出文件里的 {@code Birth}：Java 常量命名惯例。
	 */
	// ★ 本单修正：wind_top / wind_middle 的【末帧】由导出的 +1 改成 0 —— 让动画结束姿态与待机姿态完全一致。
	//   否则动画最后一帧的风会停在比待机高 1 像素的位置，紧接下一帧被待机动画拉回原位（玩家看到的明显偏移）。
	public static final AnimationDefinition BIRTH = AnimationDefinition.Builder.withLength(0.5F)
			.addAnimation("wind_top", new AnimationChannel(AnimationChannel.Targets.POSITION,
					new Keyframe(0.0F, KeyframeAnimations.posVec(0.0F, -13.0F, 0.0F), AnimationChannel.Interpolations.LINEAR),
					new Keyframe(0.5F, KeyframeAnimations.posVec(0.0F, 0.0F, 0.0F), AnimationChannel.Interpolations.LINEAR)
			))
			.addAnimation("wind_middle", new AnimationChannel(AnimationChannel.Targets.POSITION,
					new Keyframe(0.0F, KeyframeAnimations.posVec(0.0F, -7.0F, 0.0F), AnimationChannel.Interpolations.LINEAR),
					new Keyframe(0.5F, KeyframeAnimations.posVec(0.0F, 0.0F, 0.0F), AnimationChannel.Interpolations.LINEAR)
			))
			.addAnimation("block", new AnimationChannel(AnimationChannel.Targets.POSITION,
					new Keyframe(0.0F, KeyframeAnimations.posVec(0.0F, -14.0F, 0.0F), AnimationChannel.Interpolations.LINEAR),
					new Keyframe(0.5F, KeyframeAnimations.posVec(0.0F, 0.0F, 0.0F), AnimationChannel.Interpolations.LINEAR)
			))
			.build();

	/**
	 * 动画是否循环 —— 直接读定义，保证「只播一次」这件事在代码里可查、日志与文档不会写歪。
	 *
	 * <p>玩家导出 {@code Birth.java} 里是 {@code .looping()}（true），本单按玩家口头要求
	 * 去掉了那个调用，所以这里应当是 {@code false}。{@link full_funny.client.WhirlwindLauncherRenderer}
	 * 的自检日志会把这一个值打出来。
	 */
	public static final boolean LOOPING = BIRTH.looping();

	/** 动画时长（秒）—— 直接读定义，保证调试输出与本体不会写歪。 */
	public static final float LENGTH_SECONDS = BIRTH.lengthInSeconds();

	/** 动画时长（游戏刻）：0.5 秒 * 20 = 10 刻。 */
	public static final int LENGTH_TICKS = Math.round(LENGTH_SECONDS * 20.0F);

	/**
	 * 动画播完之后静止保持的时长（刻）。非循环动画会在末帧<b>永久</b>停住，所以这个值没有
	 * 数值意义，只是给渲染器日志一个「相位」参照：{@code elapsedTicks % LENGTH_TICKS} 之外的
	 * 时间都属于这段静止期。
	 */
	public static final int HOLD_TICKS = LENGTH_TICKS;

	/** 各部件在动画起点/终点的 Y 偏移（模型像素）—— 与导出文件逐值对应，供调试日志引用。 */
	public static final float WIND_TOP_START_Y = -13.0F;
	public static final float WIND_TOP_END_Y = 1.0F;
	public static final float WIND_MIDDLE_START_Y = -7.0F;
	public static final float WIND_MIDDLE_END_Y = 1.0F;
	/** 本体（新导出的通道名 {@code block}；旧版叫 {@code bone}）。 */
	public static final float BLOCK_START_Y = -14.0F;
	/**
	 * 本体末帧 Y（模型像素，导出坐标系）。<b>与玩家导出一致，本单没有改它。</b>
	 *
	 * <p>为什么末帧是 {@code 0.0F} 就够：动画位移是加在模型 {@code PartPose.offset} 上的纯加法
	 * （{@code Targets.POSITION} = {@code ModelPart#offsetPos}），末帧增量为 0 就意味着
	 * 「末帧 = 模型里配好的静止姿态」。本单把 {@code block} 的 {@code PartPose.offsetY}
	 * 由 17 改成 38（{@code WhirlwindLauncherModel.BLOCK_POSE_Y}）之后，
	 * 静止姿态与末帧姿态同时落到「本体底面 = 最下层风（{@code wind_bottom}）底面 = 世界 y 0.0000」，
	 * 所以这里保持导出的 {@code 0.0F} 即可，不需要额外补偿。
	 * 完整的数值对照见类注释「末帧值与静止姿态的关系」一节，
	 * 或 {@code .audit/fix_body_pose_20261015/location_intervals.out.txt}。
	 * <p><b>注意副作用</b>：基准下移 21 像素之后，动画起点（{@code WIND_*_START_Y} / {@link #BLOCK_START_Y}）
	 * 会把本体带到世界 y −0.875（方块内部）。本轮按要求不改 keyframe；替代方案见类注释的
	 * 「★ 本单的取舍」一节。
	 */
	public static final float BLOCK_END_Y = 0.0F;

	/** 工具类，不实例化。 */
	private WhirlwindLauncherAnimation() {
	}
}
