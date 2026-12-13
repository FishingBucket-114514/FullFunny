package full_funny;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;

import net.neoforged.fml.loading.FMLPaths;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Player;

import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.TranslatableEnum;

/**
 * 本模组的配置。
 *
 * <ul>
 *   <li><b>{@code full_funny-common.toml}</b>（{@link #COMMON_SPEC}）：游戏规则 ——
 *       旋风发射器顶面<b>能承载哪些生物</b>、<b>哪些发射器（绑定 / 未绑定）能承载</b>；
 *       超新星巨锤的子页结构为
 *       {@code [supernova_warhammer]}：震屏开关、界限模糊是否无视分组、
 *       击杀效果引用冷却、标组轮廓粗细，
 *       以及子页 {@code [supernova_warhammer.heavy_strike]}（界面名「重击特效」：
 *       阈值 / 振幅 / 多杀击杀数 / 最短与最长持续时间 / 伤害缩短力度）。</li>
 *   <li>首页（父页）除四个子页入口外，还有 {@code 冰块投掷玩法} 开关
 *       （{@link #ICE_THROWING_ENABLED}，默认关，决定是否开启原版冰块的投掷玩法）。</li>
 *   <li>第一层页面有四个：{@code 超新星巨锤}、{@code 旋风发射器}、{@code 飞盘}、
 *       {@code 借用攻击}（飞盘页是「射程指示器」与「主动索敌方式：我观看 / 我右键」；
 *       借用攻击页现只剩一个开关，决定超新星巨锤能不能被其它重锤借用）。</li>
 * </ul>
 */
public final class FullFunnyConfig {

	public enum CarrierCondition implements TranslatableEnum {
		/** 绑定 / 未绑定的发射器都能承载。默认。 */
		UNCONDITIONAL,
		/** 只有已绑定的发射器能承载。 */
		BOUND_ONLY,
		/** 只有未绑定的发射器能承载。 */
		UNBOUND_ONLY,
		/** 任何发射器都不承载（关闭承载功能）。 */
		NONE;

		@Override
		public Component getTranslatedName() {
			return Component.translatable(
					"full_funny.configuration.carrier_condition." + this.name());
		}
	}

	/**
	 * 环绕飞盘的<b>主动索敌方式</b>（配置里「飞盘 → 主动索敌方式」）。
	 *
	 * <p><b>我观看（LOOK）</b>：只认准星指向的生物 —— 视线移开就已经丢失目标，
	 * 所以<b>不做</b>「主人主动攻击 / 伤害过主人」这两条索敌，也<b>不做</b>潜行右键取消。
	 * <p><b>我右键（CLICK）/ 对我索敌（TARGET_ME）</b>：除各自指定方式外，
	 * 都<b>还包含</b>「主人主动攻击的生物」与「刚刚伤害过主人的生物」，
	 * 并且都能潜行右键取消当前锁定目标。
	 */
	public enum DiscSeekMode implements TranslatableEnum {
		/** 我观看：只攻击主人准星指向的生物（不做自主索敌 / 取消）。 */
		LOOK,
		/** 我右键：攻击主人右键点过的生物（见 {@code DiscManualTarget}）。 */
		CLICK,
		/** 对我索敌：攻击以主人为攻击目标的生物（{@code mob.getTarget() == owner}）。 */
		TARGET_ME;

		@Override
		public Component getTranslatedName() {
			return Component.translatable("full_funny.configuration.disc_seek_mode." + this.name());
		}
	}

	/**
	 * <b>主手拿矛、副手拿飞盘</b>时，右键之后副手飞盘的<b>掷出时机</b>
	 * （配置里「飞盘 → 飞盘掷出时机」；{@code `} + 右键也能轮换）。
	 *
	 * <p>顺序与配置下拉框、手势轮换、语言文件里的三项完全一致：
	 * <b>造成伤害时 → 移速满足时 → 立刻掷出 → 造成伤害时</b>。
	 */
	public enum DiscThrowTiming implements TranslatableEnum {
		/** 造成伤害时：等矛这一下真的打中了生物（伤害已经生效）才扔。 */
		ON_HIT,
		/** 移速满足时（默认）：前摇结束、且矛的动能速度条件满足才扔。 */
		ON_SPEED,
		/** 立刻掷出：右键当刻就扔，不等前摇。 */
		IMMEDIATE;

		@Override
		public Component getTranslatedName() {
			return Component.translatable("full_funny.configuration.disc_throw_timing." + this.name());
		}
	}

	/** 快捷栏右侧飞盘指示器的显示状态（配置里「飞盘 → 飞盘指示器」）。 */
	public enum DiscIndicatorMode implements TranslatableEnum {
		/** 显示（默认）。 */
		SHOW,
		/** 隐藏。 */
		HIDE;

		@Override
		public Component getTranslatedName() {
			return Component.translatable(
					"full_funny.configuration.disc_indicator_mode." + this.name());
		}
	}

	public enum CarryMode implements TranslatableEnum {
		/** 所有生物。 */
		ALL_CREATURES,
		/** 所有玩家。 */
		ALL_PLAYERS,
		/** 所有玩家，以及任意玩家的驯服生物（默认，等同旧版硬规则）。 */
		ALL_PLAYERS_AND_TAMED,
		/** 只允许这台发射器的绑定者。 */
		BOUND_OWNER,
		/** 绑定者，以及绑定者的驯服生物。 */
		BOUND_OWNER_AND_TAMED,
		/** 绑定者本人及其驯服生物以外的所有生物（发射器未绑定时 = 所有生物）。 */
		NOT_BOUND_OWNER,
		/** 绑定者本人及其驯服生物以外的所有生物，再加上绑定者的驯服生物。 */
		NOT_BOUND_OWNER_AND_BOUND_TAMED,
		/** 由「非绑定者」（绑定者以外的玩家）驯服的生物；未绑定时 = 所有玩家的驯服生物。 */
		NOT_BOUND_OWNER_TAMED,
		/** 由任意玩家驯服的生物（不含玩家本人）。 */
		PLAYER_TAMED,
		/** 非玩家生物：所有不是玩家的生物（包含野生 / 未驯服与玩家驯服的生物）。 */
		NOT_PLAYER,
		/** 没有玩家主人的生物（野生 / 未驯服；不含玩家本人）。 */
		NOT_PLAYER_TAMED,
		/** 非绑定者生物，以及由非绑定者玩家驯服的生物。 */
		NOT_BOUND_OWNER_AND_NOT_BOUND_OWNER_TAMED,
		/** 谁都不能站上去。 */
		NONE;

		@Override
		public Component getTranslatedName() {
			if (this == NOT_PLAYER) {
				// 不新增语言文件：没有对应翻译键时直接显示中文兜底；以后补键会自动切换。
				return Component.translatableWithFallback(
						"full_funny.configuration.carryable_creatures.NOT_PLAYER", "非玩家生物");
			}
			return Component.translatable(
					"full_funny.configuration.carryable_creatures." + this.name());
		}
	}

	// ------------------------------------------------------------------
	// 通用（服务端规则）配置
	// ------------------------------------------------------------------

	public static final ModConfigSpec COMMON_SPEC;

	/**
	 * 是否开启「原版冰块的投掷玩法」（首页开关，默认关）。
	 *
	 * <p>关掉后，手持原版冰块的右键 / 蓄力 / 松手发射全部交还原版（即只是个可放置的方块），
	 * 不进入「使用中」状态、不发射 {@code IceEntity}。旋风发射器把冰块当弹药发射是另一条链路，
	 * 不受这个开关影响（见 {@code WhirlwindLauncherFiring}）。
	 */
	public static final ModConfigSpec.BooleanValue ICE_THROWING_ENABLED;

	/**
	 * 防误伤（首页开关，默认开）：<b>只管飞盘这一类</b>的三件事。
	 *
	 * <p>受它控制的判定：飞盘命中、重盘猛击 / 俯冲的目标选择、寻猎锁定与描边 ——
	 * 开启时放过已驯服生物（原版宠物），关掉后照常作用于它们（口径完全一致）。
	 * <p>无论开关如何，主人本人、同乘单位、同队队友始终豁免。
	 */
	public static final ModConfigSpec.BooleanValue FRIENDLY_FIRE_PROTECTION;

	/** 旋风发射器顶面能承载哪些生物。 */
	public static final ModConfigSpec.EnumValue<CarryMode> CARRY_MODE;

	/** 承载方条件：哪些发射器（绑定 / 未绑定）能承载生物。 */
	public static final ModConfigSpec.EnumValue<CarrierCondition> CARRY_CONDITION;

	/** 超新星巨锤命中时是否发送震屏包。 */
	public static final ModConfigSpec.BooleanValue SUPERNOVA_SCREEN_SHAKE_ENABLED;

	/** 触发震屏所需的最小下落高度（格，严格大于）。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MIN_FALL_HEIGHT;

	/** 触发震屏所需的最小直接伤害（点，严格大于）。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MIN_DAMAGE;

	/** 震屏最小振幅。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MIN_AMPLITUDE;

	/** 震屏最大振幅。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MAX_AMPLITUDE;

	/** 多杀触发震屏所需的击杀数。 */
	public static final ModConfigSpec.IntValue SUPERNOVA_SCREEN_SHAKE_MASS_KILL_COUNT;

	/** 震屏最短时间（秒）：伤害 / 击杀不足时的下限。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MIN_DURATION;

	/** 震屏最长时间（秒）：伤害 / 击杀拉满时的上限。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_MAX_DURATION;

	/** 伤害缩短震屏的力度：越大，伤害不足时越靠近最短时间。 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_SCREEN_SHAKE_DAMAGE_RATIO;

	/** 界限模糊附魔击杀生物时是否无视分组。 */
	public static final ModConfigSpec.BooleanValue SUPERNOVA_BLURRY_IGNORES_GROUPS;

	/**
	 * 「特殊效果引用冷却时间」（刻）：主手拿着重锤标签里<b>不是</b>超新星巨锤的物品
	 * （例如原版重锤）击杀生物时，若背包里有超新星巨锤，这次击杀借用它的击杀效果，
	 * 同时所有超新星巨锤一起进入这段冷却。
	 */
	public static final ModConfigSpec.IntValue SUPERNOVA_REFERENCE_COOLDOWN;

	/**
	 * 标组轮廓的粗细（像素）。
	 *
	 * <p>{@code SupernovaWarhammerOutlineRenderer} 的描边做法是「把同一只生物朝屏幕八个方向
	 * 各偏移这么多像素各画一遍，再让生物本体把中间盖掉」，所以这个值约等于看起来的边宽。
	 * 纯客户端视觉参数，不参与任何服务端判定。
	 */
	public static final ModConfigSpec.DoubleValue SUPERNOVA_OUTLINE_THICKNESS;

	// ---- 旋风发射器弹道（发射那一刻读一次，飞行中的弹体不受影响） ----

	/** 命中延迟：整发（上升+平移+俯冲）的时长上限（刻）。 */
	public static final ModConfigSpec.IntValue LAUNCHER_HIT_DELAY;

	// ---- 旋风发射器 GUI：地图右上角「缩放 ×N」提示的动画时序 ----
	// 位置：FullFunny > 旋风发射器 > GUI > 缩放显示文本（两层子页）。

	/** 缩放提示的淡入时长（秒）；0 = 不显示。 */
	public static final ModConfigSpec.DoubleValue ZOOM_HINT_FADE_IN;

	/** 缩放提示的停留时长（秒）；0 = 不显示。 */
	public static final ModConfigSpec.DoubleValue ZOOM_HINT_HOLD;

	/** 缩放提示的淡出时长（秒）；0 = 不显示。 */
	public static final ModConfigSpec.DoubleValue ZOOM_HINT_FADE_OUT;

	/** 改变缩放时是否重新播放淡入动画。 */
	public static final ModConfigSpec.BooleanValue ZOOM_HINT_REPLAY;

	/**
	 * 快捷栏右侧「飞盘指示器」的显示状态：显示（默认）/ 隐藏。
	 *
	 * <p>纯客户端 HUD 开关：隐藏后，手里拿着飞盘、准星指着生物时不再出现
	 * 那枚飞盘图标 / 灰色「超出射程」图标。
	 */
	public static final ModConfigSpec.EnumValue<DiscIndicatorMode> THROWING_DISC_INDICATOR;

	/** 环绕飞盘的主动索敌方式：我观看 / 我右键。 */
	public static final ModConfigSpec.EnumValue<DiscSeekMode> THROWING_DISC_SEEK_MODE;

	/** 主手矛 + 副手飞盘时飞盘的掷出时机：造成伤害时 / 移速满足时 / 立刻掷出。 */
	public static final ModConfigSpec.EnumValue<DiscThrowTiming> THROWING_DISC_THROW_TIMING;

	/**
	 * 飞盘外轮廓的粗细（像素）—— 和「标组轮廓」是<b>两套独立的描边</b>
	 * （环绕中的飞盘 / 被右键点名的生物用这一套，标组生物用超新星巨锤那一套）。
	 * 纯客户端视觉参数，不参与任何判定。
	 */
	public static final ModConfigSpec.DoubleValue THROWING_DISC_OUTLINE_THICKNESS;

	/**
	 * 跟随物的<b>最大占用点数</b>（飞盘与三叉戟共用同一个池子）。
	 *
	 * <p>默认 4，调大后可以同时跟随更多件（仍受背包件数限制）。
	 * 单件占用仍按附忠诚等级折算（初始 3 / II=2 / III+=1），不随此项变化。
	 */
	public static final ModConfigSpec.IntValue MAX_ORBIT_POINTS;

	/**
	 * 叼着药水飞盘的狗读取飞盘时，<b>瞬间效果</b>（瞬间治疗 / 瞬间伤害等）的触发冷却（刻）。
	 *
	 * <p>默认 150 刻 = 7.5 秒；{@code 0} = 每刻都触发。非瞬间效果不受此项影响
	 * （它们每刻都会被续成 20 刻）。配置界面里因为范围很大，NeoForge 给的是输入框。
	 */
	public static final ModConfigSpec.IntValue WOLF_POTION_INSTANT_COOLDOWN;

	// ---- 借用攻击：可借用物品是否允许被借用（现仅剩超新星巨锤）----

	/** 是否允许其它重锤借用「超新星巨锤」的击杀效果 / 附魔。 */
	public static final ModConfigSpec.BooleanValue SUPERNOVA_BORROW_ATTACK;

	// ---- 缩放（C 键主视角缩放）----

	/**
	 * 固定缩放范围（玩家要求：删掉「最小 / 最大缩放倍率」两条配置，写死范围）。
	 *
	 * <p><b>最小 0.5 = 最多缩小 2 倍</b>（视野约 2 倍广），上限 16 倍放大；1.0 = 不改变视野。
	 * 沿用玩家最后一次设下的 0.5，删掉配置项后实际行为不变。
	 */
	public static final double ZOOM_MIN_FACTOR = 0.5D;

	/** 固定缩放范围的上限：最多放大 16 倍。 */
	public static final double ZOOM_MAX_FACTOR = 16.0D;

	/** 放大画面时是否收起手持物品（默认：是）。 */
	public static final ModConfigSpec.BooleanValue ZOOM_HIDE_HELD_ITEM;

	static {
		// ---- 通用：父页只留子页入口（超新星巨锤 / 旋风发射器 / 飞盘），避免父页过长 ----
		ModConfigSpec.Builder common = new ModConfigSpec.Builder();
		common.comment("妙趣横生游戏规则（服务端） / Full Funny gameplay rules (server side).");

		// 首页唯一实体开关：冰块投掷玩法。默认关 —— 关掉后原版冰块只是可放置的方块。
		ICE_THROWING_ENABLED = common
				.comment("这一条决定了是否开启对于原版冰块的投掷玩法 / Whether to enable the throwing gameplay for vanilla ice blocks.",
						"默认关：关闭后手持冰块右键 / 蓄力 / 发射全部还原为原版行为 /",
						"off by default: with it off, right-click charging and throwing a held ice block fall back to vanilla behavior.")
				.translation("full_funny.configuration.ice_throwing_enabled")
				.define("ice_throwing_enabled", false);

		// 防误伤：只覆盖飞盘相关判定（命中 / 重盘猛击俯冲 / 寻猎锁定与描边）。
		FRIENDLY_FIRE_PROTECTION = common
				.comment("防误伤：只控制飞盘相关的判定 / Friendly-fire protection: only governs the disc-related checks.",
						"默认开：飞盘命中、重盘猛击与俯冲、寻猎锁定与描边都会放过已驯服生物 /",
						"ON by default: disc hits, heavy-disc smashes/plunges and seeking locks spare tamed creatures.",
						"关掉后这三处会照常作用于已驯服生物（口径一致） /",
						"OFF: those three affect tamed creatures normally, consistently.")
				.translation("full_funny.configuration.friendly_fire_protection")
				.define("friendly_fire_protection", true);

		// 首页其余只有子页入口：点进去才是各自的参数（顺序即页面顺序）。
		common.comment("超新星巨锤：重击特效（震屏）、击杀效果引用与标组轮廓 /",
				"Supernova Warhammer: heavy-strike effects (screen shake), kill-effect reference and the marker outline.");
		common.translation("full_funny.configuration.supernova_warhammer");
		common.push("supernova_warhammer");

		SUPERNOVA_SCREEN_SHAKE_ENABLED = common
				.comment("是否触发超新星巨锤震屏 / Whether a qualifying hit sends a screen-shake effect.",
						"false = 关闭全部震屏，「重击特效」里的参数不生效且不可编辑 /",
						"disable all screen shake; the entries inside Heavy Strike are ignored and disabled.")
				.translation("full_funny.configuration.screen_shake_enabled")
				.define("screen_shake_enabled", true);

		// ---- 重击特效（子页）----
		// 原来这些项平铺在「超新星巨锤」页面上（开关下面那一长串），页面太长；
		// 现在收进「重击特效」一层子页，父页只留开关 / 击杀效果引用 / 轮廓粗细。
		// ★ 注意：挪进子页意味着 toml 里的路径变成 [supernova_warhammer.heavy_strike]，
		// 老配置文件里的旧值不会自动搬过来（运行时读取有兜底，见 parseApplied）。
		common.comment("重击特效：震屏的触发条件、振幅、时长与界限模糊的抹杀范围 /",
				"Heavy Strike: the screen-shake triggers, amplitude, duration and the Blurry Boundaries range.",
				"下列参数只在 screen_shake_enabled = true 时生效 /",
				"All entries below are only used when screen_shake_enabled = true.");
		common.translation("full_funny.configuration.heavy_strike");
		common.push("heavy_strike");

		SUPERNOVA_SCREEN_SHAKE_MIN_FALL_HEIGHT = common
				.comment("震屏所需的最小下落高度（格，严格大于）/ Minimum fall distance in blocks.",
						"默认 1.5；只在 screen_shake_enabled = true 时生效 /",
						"Default 1.5; only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_min_fall_height")
				.defineInRange("screen_shake_min_fall_height", 1.5D, 0.0D, 100.0D);
		SUPERNOVA_SCREEN_SHAKE_MIN_DAMAGE = common
				.comment("震屏所需的最小直接伤害（点，严格大于）/ Minimum direct damage in health points.",
						"默认 20.0；只在 screen_shake_enabled = true 时生效 /",
						"Default 20.0; only used when screen_shake_enabled = true.",
						"多杀触发（击杀数与合计最大生命另判）另计 /",
						"The mass-kill trigger uses its own kill-count and combined-max-health checks.")
				.translation("full_funny.configuration.screen_shake_min_damage")
				.defineInRange("screen_shake_min_damage", 20.0D, 0.0D, 1_000_000.0D);
		SUPERNOVA_SCREEN_SHAKE_MIN_AMPLITUDE = common
				.comment("震屏最小振幅 / Minimum screen-shake amplitude.",
						"默认 0.3；只在 screen_shake_enabled = true 时生效 /",
						"Default 0.3; only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_min_amplitude")
				.defineInRange("screen_shake_min_amplitude", 0.3D, 0.0D, 10.0D);
		SUPERNOVA_SCREEN_SHAKE_MAX_AMPLITUDE = common
				.comment("震屏最大振幅 / Maximum screen-shake amplitude.",
						"默认 1.125；建议不小于最小振幅 / Default 1.125; should be >= minimum amplitude.",
						"只在 screen_shake_enabled = true 时生效 / only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_max_amplitude")
				.defineInRange("screen_shake_max_amplitude", 1.125D, 0.0D, 10.0D);
		SUPERNOVA_SCREEN_SHAKE_MASS_KILL_COUNT = common
				.comment("多杀触发震屏所需击杀数 / Kills required for the mass-kill screen shake.",
						"默认 3；仍需合计最大生命达到 45 / Default 3; combined max health must still reach 45.",
						"只在 screen_shake_enabled = true 时生效 / only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_mass_kill_count")
				.defineInRange("screen_shake_mass_kill_count", 3, 1, 1000);
		SUPERNOVA_SCREEN_SHAKE_MIN_DURATION = common
				.comment("震屏最短时间（秒）：伤害和击杀不足时，震动也不会短于这个时间 /",
						"Shortest screen-shake duration in seconds: a weaker hit never shakes shorter than this.",
						"默认 0.0 = 不设下限 / Default 0.0 = no lower bound.",
						"只在 screen_shake_enabled = true 时生效 / only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_min_duration")
				.defineInRange("screen_shake_min_duration", 0.0D, 0.0D, 10.0D);
		SUPERNOVA_SCREEN_SHAKE_MAX_DURATION = common
				.comment("震屏最长时间（秒）：一击的伤害与击杀越多，越接近这个时间 /",
						"Longest screen-shake duration in seconds: more damage and kills push the shake towards it.",
						"默认 1.33；建议不小于最短时间 / Default 1.33; should be >= the shortest duration.",
						"只在 screen_shake_enabled = true 时生效 / only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_max_duration")
				.defineInRange("screen_shake_max_duration", 1.33D, 0.0D, 10.0D);
		SUPERNOVA_SCREEN_SHAKE_DAMAGE_RATIO = common
				.comment("伤害缩短震屏的力度 / How strongly missing damage shortens the shake.",
						"伤害越大震得越接近「最长时间」；伤害不够时按这一项向「最短时间」缩短 /",
						"More damage moves the shake towards the longest duration; when damage is low,",
						"this strength pulls it towards the shortest duration.",
						"数值越大：轻击震得很短、重击更突出；数值越小：各种攻击的震动时长越接近 /",
						"Higher = light hits shake much shorter and heavy hits stand out; lower = all hits feel similar.",
						"默认 2.5，必须大于 0 / Default 2.5, must be greater than 0.",
						"只在 screen_shake_enabled = true 时生效 / only used when screen_shake_enabled = true.")
				.translation("full_funny.configuration.screen_shake_damage_ratio")
				.defineInRange("screen_shake_damage_ratio", 2.5D, 0.1D, 100.0D);

		common.pop(); // heavy_strike

		// 「界限模糊是否无视分组」放在超新星巨锤的上一层（不在「重击特效」子页里），
		// 玩家要求：它是「标组 / 分组」相关的开关，跟震屏参数不是一类。
		SUPERNOVA_BLURRY_IGNORES_GROUPS = common
				.comment("界限模糊附魔是否无视分组 / Whether Blurry Boundaries ignores groups.",
						"是 = 带界限模糊的重锤击杀生物时，不同分组的生物也会被清理 /",
						"YES = a Blurry Boundaries kill also clears creatures in other groups.",
						"否 = 仍然只清理同一分组（默认）/",
						"NO = only the same group is cleared (default).")
				.translation("full_funny.configuration.blurry_boundaries_ignores_groups")
				.define("blurry_boundaries_ignores_groups", false);

		// ---- 重锤标签 / 超新星巨锤的「击杀效果引用」 ----
		// 范围刻意给到 72000 刻（1 小时）：默认 60 刻只是个手感值，玩家可以随意拉长，
		// 范围超过 256 所以 NeoForge 会给一个「输入框」而不是滑块 —— 想填 65 也能填得准。
		SUPERNOVA_REFERENCE_COOLDOWN = common
				.comment("用于控制重锤击杀时效果引用的冷却时间 /",
						"Cooldown of the warhammer kill-effect reference.",
						"主手拿着重锤（原版重锤 / 超新星巨锤）但不是超新星巨锤时击杀生物，",
						"只要背包里有超新星巨锤，这次击杀就会借用它的击杀效果，",
						"并让所有超新星巨锤一起进入这段冷却 /",
						"When a non-Supernova warhammer (e.g. the vanilla mace) kills a creature and",
						"a Supernova Warhammer is in the inventory, that kill borrows the Supernova's",
						"kill effect and every Supernova Warhammer goes on this cooldown.",
						"0 = 不冷却（可以无限引用）/ 0 = no cooldown (unlimited references).",
						"单位：游戏刻（20 刻 = 1 秒）/ Unit: game ticks (20 ticks = 1 second).",
						"默认：60 刻 = 3 秒，可填 0 ~ 72000 刻（1 小时）/ Default 60; range 0 ~ 72000.")
				.translation("full_funny.configuration.special_effect_reference_cooldown")
				.defineInRange("special_effect_reference_cooldown", 60, 0, 72_000);

		// ---- 标组轮廓：只影响客户端画出来的那圈发光边 ----
		// 做法是「把生物朝屏幕八个方向各偏移 N 像素各画一遍，本体再盖掉中间」，
		// 所以 N 就约等于看到的边宽 —— 玩家想多粗就调多粗，不必改代码重编译。
		SUPERNOVA_OUTLINE_THICKNESS = common
				.comment("标组轮廓的粗细（像素）/ Thickness of the creature-marker outline in pixels.",
						"轮廓是「把生物朝八个方向各偏移这么多像素各画一遍、本体再盖住中间」得到的，",
						"所以这个值约等于看到的边宽 /",
						"The outline is drawn eight times, each copy shifted by this many pixels; the body",
						"then covers the middle, so this value is roughly the visible edge width.",
						"数值越大描边越粗越亮；小于 0.5 会开始出现断点 /",
						"Higher = thicker and brighter; below 0.5 the ring starts to break up.",
						"默认：3.0 像素，可填 0.5 ~ 16.0 / Default 3.0; range 0.5 ~ 16.0.",
						"只影响客户端显示，不改变任何判定 / Client-side visual only.")
				.translation("full_funny.configuration.outline_thickness")
				.defineInRange("outline_thickness", 3.0D, 0.5D, 16.0D);

		common.pop();

		// ---- 旋风发射器：承载规则（第二页） ----
		// 只管「谁能站上去 / 谁随发射器移动」。
		common.comment("旋风发射器：顶面能承载哪些生物、哪些发射器能承载 /",
				"Whirlwind Launcher: which creatures may ride and which launchers may carry.",
				"这两条决定谁能站上去、谁随发射器移动 /",
				"These two decide who may ride along.");
		common.translation("full_funny.configuration.whirlwind_launcher");
		common.push("whirlwind_launcher");

		CARRY_MODE = common
				.comment("旋风发射器顶面能承载哪些生物 / Whirlwind Launcher: which creatures the top face carries.",
						"ALL_CREATURES = 所有生物 / every living creature.",
						"ALL_PLAYERS = 所有玩家 / all players.",
						"ALL_PLAYERS_AND_TAMED = 所有玩家及其驯服生物（默认） / all players + their tamed mobs (default).",
						"BOUND_OWNER = 绑定者 / only the launcher's bound owner.",
						"BOUND_OWNER_AND_TAMED = 绑定者及其驯服生物 / the bound owner and that owner's tamed mobs.",
						"NOT_BOUND_OWNER = 非绑定者（绑定者本人及其宠物以外的所有生物）/ every creature except the bound owner and their tamed mobs.",
						"NOT_BOUND_OWNER_AND_BOUND_TAMED = 非绑定者及绑定者驯服生物 / the same creatures + the bound owner's tamed mobs.",
						"NOT_BOUND_OWNER_TAMED = 非绑定者驯服生物 / mobs tamed by players other than the bound owner.",
						"PLAYER_TAMED = 玩家驯服生物 / mobs tamed by any player.",
						"NOT_PLAYER = 非玩家生物（含野生与驯服生物，不含玩家）/ all non-player creatures, wild or tamed.",
						"NOT_PLAYER_TAMED = 非玩家驯服生物 / mobs not tamed by any player (wild / unowned).",
						"NOT_BOUND_OWNER_AND_NOT_BOUND_OWNER_TAMED = 非绑定者及非绑定者驯服生物 / non-owner players + mobs tamed by them.",
						"NONE = 否 / nobody can stand on it.",
						"允许的生物会随发射器移动，并在骑乘时免疫摔落伤害 /",
						"Allowed creatures ride along and are exempt from fall damage while riding.")
				.translation("full_funny.configuration.carryable_creatures")
				.defineEnum("carryable_creatures", CarryMode.ALL_PLAYERS_AND_TAMED);
		CARRY_CONDITION = common
				.comment("旋风发射器承载方条件 / Whirlwind Launcher: which launchers may carry creatures.",
						"UNCONDITIONAL = 绑定与未绑定的发射器都能承载（默认）/ both bound and unbound launchers can carry (default).",
						"BOUND_ONLY = 只有已绑定的发射器能承载 / only bound launchers can carry.",
						"UNBOUND_ONLY = 只有未绑定的发射器能承载 / only unbound launchers can carry.",
						"NONE = 任何发射器都不承载（关闭承载）/ no launcher carries anything (disables carrying).",
						"这一条只决定「发射器自己」能不能承载，具体哪些生物能站上来仍由 carryable_creatures 决定 /",
						"This only controls whether the launcher itself may carry; which creatures may ride is still decided by carryable_creatures.")
				.translation("full_funny.configuration.carrier_condition")
				.defineEnum("carrier_condition", CarrierCondition.UNCONDITIONAL);

		// ---- 旋风发射器弹道：只留「命中延迟」一个拉动条 ----
		common.comment("旋风发射器弹道 / Whirlwind Launcher firing arc.",
				"每发弹药在发射那一刻读一次；飞行中的弹体不受改动影响 /",
				"Values are read once at fire time; projectiles already in flight are unaffected.");
		LAUNCHER_HIT_DELAY = common
				.comment("命中延迟（刻）：弹药从发射到命中的最长飞行时间 /",
						"Hit delay in ticks: the longest flight time from launch to impact.",
						"20 刻 = 1 秒，默认 50 刻 = 2.5 秒 / 20 ticks = 1 s; default 50 = 2.5 s.",
						"距离太远会自动缩短弹道；锁定生物的抛物线不受影响 /",
						"Long shots are shortened automatically; the locked-target parabola is unaffected.")
				.translation("full_funny.configuration.hit_delay")
				.defineInRange("hit_delay", 50, 10, 100);

		// ---- 旋风发射器 > GUI > 缩放显示文本：动画时序（三个滑动条 + 一个开关） ----
		// 这几项只影响客户端画出来的那行「缩放 ×N」，不参与任何服务端判定。
		common.comment("旋风发射器的界面（地图右上角那行「缩放 ×N」等） /",
				"Whirlwind Launcher GUI (such as the \"Zoom xN\" text above the map).");
		common.translation("full_funny.configuration.gui");
		common.push("gui");

		common.comment("缩放显示文本：改缩放时右上角出现的倍率提示 /",
				"Zoom hint: the multiplier text shown above the map when the zoom changes.");
		common.translation("full_funny.configuration.zoom_hint");
		common.push("zoom_hint");

		ZOOM_HINT_FADE_IN = common
				.comment("用于控制缩放值显示文本渐显动画的时长 / Fade-in duration of the zoom hint.",
						"为 0 时将不显示 / 0 hides the hint completely.",
						"默认：0.5 秒 / Default: 0.5 s.")
				.translation("full_funny.configuration.zoom_hint.fade_in")
				.defineInRange("fade_in", 0.5D, 0.0D, 1.5D);
		ZOOM_HINT_HOLD = common
				.comment("用于控制缩放值显示文本停留时长 / How long the zoom hint stays fully visible.",
						"为 0 时将不显示 / 0 hides the hint completely.",
						"默认：5 秒 / Default: 5 s.")
				.translation("full_funny.configuration.zoom_hint.hold")
				.defineInRange("hold", 5.0D, 0.0D, 15.0D);
		ZOOM_HINT_FADE_OUT = common
				.comment("用于控制缩放值显示文本渐隐动画的时长 / Fade-out duration of the zoom hint.",
						"为 0 时将不显示 / 0 hides the hint completely.",
						"默认：0.5 秒 / Default: 0.5 s.")
				.translation("full_funny.configuration.zoom_hint.fade_out")
				.defineInRange("fade_out", 0.5D, 0.0D, 1.5D);
		ZOOM_HINT_REPLAY = common
				.comment("缩放改变时是否重新播放动画 / Whether changing the zoom replays the animation.",
						"是 = 每次都从渐显重新放一遍（默认）/",
						"YES = restart from the fade-in on every change (default).",
						"否 = 文字已经在屏幕上时只延长停留时间，不重播渐显 /",
						"NO = while the text is visible, only extend the hold time instead of replaying the fade-in.")
				.translation("full_funny.configuration.zoom_hint.replay_on_change")
				.define("replay_on_change", true);

		common.pop(2);

		common.pop();

		// ---- 飞盘：单独一页（玩家要求「单开一页飞盘」） ----
		// ★ 这一行是配置页里「飞盘」小节的分类说明（tooltip）。原来写的是
		// 「HUD 显示与特殊飞盘的借用冷却」，但本节现在管的是射程指示器、主动索敌方式、
		// 外轮廓粗细，和「借用冷却」早已无关（玩家反馈「描述有误」）。
		// 游戏内的中文来自语言文件 full_funny.configuration.throwing_disc.tooltip，
		// 这里只是没有语言条目时的兜底，所以保持一句话概括。
		common.comment("飞盘：射程指示器、主动索敌方式、外轮廓粗细与叼盘狼的自动索敌。",
				"Throwing Disc: range indicator, active targeting mode, outline thickness and the wolf auto-targeting.");
		common.translation("full_funny.configuration.throwing_disc");
		common.push("throwing_disc");

		THROWING_DISC_INDICATOR = common
				.comment("飞盘指示器：显示 / 隐藏（默认显示）/ Disc indicator: show (default) or hide.",
						"用于控制飞盘指示器的显示和隐藏（就是快捷栏右边那个）/",
						"Controls whether the disc indicator next to the hotbar is shown or hidden.",
						"SHOW = 显示：手里拿着飞盘时，在快捷栏右侧画飞盘图标（射程内为本体，超出射程为灰色图标）。",
						"HIDE = 隐藏：完全不画这个指示器。")
				.translation("full_funny.configuration.show_disc_range_indicator")
				.defineEnum("indicator_mode", DiscIndicatorMode.SHOW);

		THROWING_DISC_SEEK_MODE = common
				.comment("环绕飞盘的主动索敌方式 / How an orbiting disc picks the creature you pointed at.",
						"CLICK = 我右键：攻击你右键点过的生物（默认）/ the creature you right-clicked (default).",
						"LOOK = 我观看：攻击你准星指着的生物 / whatever you are looking at.",
						"只影响「主人指定的生物」这一条优先级；打主人的怪、你打过的怪、",
						"以及烈焰人 / 凋零骷髅 / 凋零 / 幻翼 / 末影龙的自动锁定都不受影响 /",
						"Only affects the owner-designated priority; mobs that hit you, mobs you hit, and the",
						"auto-locked Blaze / Wither Skeleton / Wither / Phantom / Ender Dragon are unaffected.")
				.translation("full_funny.configuration.disc_seek_mode")
				.defineEnum("seek_mode", DiscSeekMode.CLICK);

		THROWING_DISC_THROW_TIMING = common
				.comment("主手拿矛、副手拿飞盘时，右键之后飞盘的掷出时机 /",
						"When holding a spear in the main hand and a disc offhand: when to throw the disc.",
						"ON_HIT = 造成伤害时：矛这一下真的打中生物（伤害生效）之后才扔 /",
						"ON_HIT = only after the spear actually damages a creature.",
						"ON_SPEED = 移速满足时（默认）：前摇结束且矛的动能速度条件满足才扔 /",
						"ON_SPEED = after the spear's windup, once its kinetic speed condition is met (default).",
						"IMMEDIATE = 立刻掷出：右键当刻就扔 / IMMEDIATE = throw on the very tick of right-click.",
						"主手矛 + 副手飞盘时，` + 右键切换的就是这一项（其余手持忠诚飞盘 / 三叉戟时切换索敌方式）/",
						"` + right-click cycles this when a spear is in the main hand; otherwise it cycles the seeking mode.")
				.translation("full_funny.configuration.disc_throw_timing")
				.defineEnum("throw_timing", DiscThrowTiming.ON_SPEED);

		THROWING_DISC_OUTLINE_THICKNESS = common
				.comment("飞盘外轮廓的粗细（像素）/ Thickness of the disc outline in pixels.",
						"环绕中的飞盘、以及被你右键点名的生物，都用这一圈轮廓 /",
						"Both the hovering discs and the creature you right-clicked use this outline.",
						"它和「超新星巨锤 → 标组轮廓」是两套独立的描边，粗细各自可调 /",
						"This is a separate outline from the Supernova Warhammer group-mark one; each has its own width.",
						"默认：3.5 像素，可填 0.5 ~ 16.0 / Default 3.5; range 0.5 ~ 16.0.",
						"只影响客户端显示，不改变任何判定 / Client-side visual only.")
				.translation("full_funny.configuration.disc_outline_thickness")
				.defineInRange("outline_thickness", 3.5D, 0.5D, 16.0D);

		MAX_ORBIT_POINTS = common
				.comment("跟随物的最大占用点数 / Maximum occupied points for orbiting items.",
						"飞盘与三叉戟共用这个池子；默认 4 /",
						"Discs and tridents share one pool; default 4.",
						"单件占用按附魔折算：初始 3，忠诚每升一级少 1 点，最低 1 点 —— 不随此项变化 /",
						"Per-item cost still comes from the Loyalty level (3 / 2 / 1) and is unaffected by this.",
						"调大后可同时跟随更多件（仍受背包里可环绕物品件数限制）/",
						"Raise it to follow more items at once (still capped by the number of items in your inventory).",
						"默认：4 点，可填 0 ~ 128（0 = 不允许任何计费跟随物，免费的那枚仍可跟随）/",
						"Default 4; range 0 ~ 128 (0 = no paid orbiters; the free trident still follows).",
						"物品提示「环绕点数 X/Y」里的 Y 与切模式收回都读这一项 /",
						"Both the tooltip \"orbit points X/Y\" and the game-mode recall read this value.")
				.translation("full_funny.configuration.max_orbit_points")
				.defineInRange("max_orbit_points", 4, 0, 128);

		WOLF_POTION_INSTANT_COOLDOWN = common
				.comment("叼盘狗的药水飞盘：瞬间效果的触发冷却（刻）/",
						"Instant-effect cooldown (ticks) for the wolf disc potion.",
						"狗嘴里叼着带药水条目的飞盘时，每刻获得所有条目的效果（各续 20 刻）；",
						"其中「瞬间治疗 / 瞬间伤害」这类即时效果不会每刻都生效，而是按这一项冷却 /",
						"While a wolf carries a potion disc it gains every entry's effect for 20 ticks each tick;",
						"instant effects only fire once per this cooldown instead of every tick.",
						"20 刻 = 1 秒，默认 150 刻 = 7.5 秒 / 20 ticks = 1 s; default 150 = 7.5 s.",
						"0 = 不冷却（每刻都触发，瞬间伤害会非常致命）/ 0 = no cooldown (fires every tick).",
						"可填 0 ~ 1000000 刻 / range 0 ~ 1000000 ticks.")
				.translation("full_funny.configuration.wolf_potion_instant_cooldown")
				.defineInRange("wolf_potion_instant_cooldown", 150, 0, 1_000_000);

		common.pop(); // throwing_disc

		// ---- 借用攻击：目前只有超新星巨锤一项 ----
		common.comment("借用攻击 / Borrowed attacks.",
				"决定超新星巨锤能不能被「其它重锤」借用击杀效果；",
				"关掉只掐断借用，本体照常使用 /",
				"Decides whether the Supernova Warhammer may lend its kill effect to other maces;",
				"turning it off only blocks borrowing — using the item itself is unaffected.");
		common.translation("full_funny.configuration.borrow_attack");
		common.push("borrow_attack");

		SUPERNOVA_BORROW_ATTACK = common
				.comment("超新星巨锤：是否允许被其它重锤借用攻击 /",
						"Whether the Supernova Warhammer may lend its kill effect / enchantments to other maces.",
						"开 = 主手拿别的重锤击杀、背包里有超新星巨锤时借用它的击杀效果（默认）/",
						"ON = a non-Supernova mace kill borrows the Supernova's kill effect (default).",
						"关 = 完全不借用，只用手里那把重锤自己的效果 /",
						"OFF = no borrowing; only the held mace's own effect is used.")
				.translation("full_funny.configuration.supernova_borrow_attack")
				.define("supernova_borrow_attack", true);

		common.pop(); // borrow_attack

		// ---- 缩放：C 键主视角缩放（单独一页；纯客户端显示参数） ----
		// ★ 玩家要求：删掉原来的「最小 / 最大缩放倍率」两条配置，范围写死为 0.5 ～ 16。
		common.comment("缩放：按住缩放键（默认 C）时主视角的倍率范围 /",
				"Zoom: the multiplier range of the in-game view while the zoom key (default C) is held.",
				"范围固定为 0.5（最多缩小 2 倍）～ 16（最多放大 16 倍）；1 = 不改变视野 /",
				"Fixed range: 0.5 (2x wider) to 16 (16x closer); 1 keeps the normal view.");
		common.translation("full_funny.configuration.zoom");
		common.push("zoom");

		ZOOM_HIDE_HELD_ITEM = common
				.comment("放大画面时是否收起手持的物品 / Whether to hide the held item while zooming in.",
						"默认：是（放大时物品滑出画面；关掉后放大仍会显示手持物品） /",
						"Default: true (the item slides out of view while zoomed in; false keeps it visible).")
				.translation("full_funny.configuration.zoom_hide_held_item")
				.define("zoom_hide_held_item", true);

		common.pop(); // zoom

		COMMON_SPEC = common.build();
	}

	// ------------------------------------------------------------------
	// 配置文件热读取（不依赖 ConfigValue 的缓存 / 重载事件）
	// ------------------------------------------------------------------

	/**
	 * 从 <b>磁盘上的 full_funny-common.toml</b> 读出来的当前值。
	 *
	 * <p>为什么不再用 {@code ConfigValue#get/getRaw()}：玩家在游戏运行中手改配置文件后，
	 * NeoForge 的文件监听有时只刷新客户端那一份 spec，服务端逻辑（震屏 / 承载 / 界限模糊）
	 * 仍拿到旧值，表现就是「改了文件，效果没变」。这里由模组自己盯文件时间戳，
	 * 文件一变就重新解析，读取方永远拿到最新值。
	 */
	private record Applied(boolean screenShakeEnabled, double minFallHeight, double minDamage,
			double minAmplitude, double maxAmplitude, int massKillCount, double minDuration,
			double maxDuration, double damageRatio, boolean blurryIgnoresGroups, CarryMode carryMode,
			CarrierCondition carrierCondition, int hitDelay, double zoomFadeIn, double zoomHold,
			double zoomFadeOut, boolean zoomReplay, int referenceCooldown, double outlineThickness,
			DiscIndicatorMode discIndicator, boolean supernovaBorrowAttack, DiscSeekMode discSeekMode,
			DiscThrowTiming discThrowTiming, double discOutlineThickness, int maxOrbitPoints,
			int wolfPotionInstantCooldown, boolean zoomHideHeldItem, boolean iceThrowingEnabled,
			boolean friendlyFireProtection) {
		private static final Applied DEFAULTS = new Applied(true, 1.5D, 20.0D, 0.3D, 1.125D, 3, 0.0D,
				1.33D, 2.5D, false, CarryMode.ALL_PLAYERS_AND_TAMED, CarrierCondition.UNCONDITIONAL,
				50, 0.5D, 5.0D, 0.5D, true, 60, 3.0D, DiscIndicatorMode.SHOW, true,
				DiscSeekMode.CLICK, DiscThrowTiming.ON_SPEED, 3.5D, 3, 150, true, false, true);
	}

	private static final long CONFIG_CHECK_INTERVAL_NANOS = 100_000_000L;
	private static final Object CONFIG_LOCK = new Object();
	private static volatile Applied applied = Applied.DEFAULTS;
	/** 上一次看到的 NeoForge 内存 spec 值；配置界面改下拉框时它会先变（文件可能还没保存）。 */
	private static volatile Applied lastSpec;
	private static volatile long lastConfigCheckNanos;
	private static long lastConfigModified = Long.MIN_VALUE;
	private static long lastConfigSize = -1L;

	private FullFunnyConfig() {
	}

	/** 文件变了吗？变了就重读；配置界面刚改过的内存 spec 优先。最多每 100ms 做一次文件 stat。 */
	private static Applied applied() {
		Applied spec = specApplied();
		if (spec != null) {
			synchronized (CONFIG_LOCK) {
				if (!spec.equals(lastSpec)) {
					lastSpec = spec;
					applied = spec;
				}
			}
		}
		long now = System.nanoTime();
		if (now - lastConfigCheckNanos < CONFIG_CHECK_INTERVAL_NANOS) {
			return applied;
		}
		synchronized (CONFIG_LOCK) {
			now = System.nanoTime();
			if (now - lastConfigCheckNanos < CONFIG_CHECK_INTERVAL_NANOS) {
				return applied;
			}
			lastConfigCheckNanos = now;
			refreshFromFile();
			return applied;
		}
	}

	private static void refreshFromFile() {
		Path path;
		try {
			path = FMLPaths.CONFIGDIR.get().resolve("full_funny-common.toml");
		} catch (RuntimeException notReady) {
			return;
		}
		try {
			if (!Files.isRegularFile(path)) {
				return;
			}
			long modified = Files.getLastModifiedTime(path).toMillis();
			long size = Files.size(path);
			if (modified == lastConfigModified && size == lastConfigSize) {
				return;
			}
			try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				CommentedConfig root = new TomlParser().parse(reader);
				Applied parsed = parseApplied(root);
				applied = parsed;
				// 刚应用的是文件值；把当前内存 spec 记作「已看过」，避免下一刻拿旧 spec 覆盖它。
				lastSpec = specApplied();
				lastConfigModified = modified;
				lastConfigSize = size;
			}
		} catch (Exception brokenOrHalfWritten) {
			// 文件正在被写入 / 暂时不合法：保留上一份好值，下次再试。
		}
	}

	/** 读 NeoForge 配置界面当前内存里的值（ConfigValue#set 后立刻可见，不必等文件保存）。 */
	@Nullable
	private static Applied specApplied() {
		try {
			double minAmplitude = clamp(SUPERNOVA_SCREEN_SHAKE_MIN_AMPLITUDE.getRaw(), 0.0D, 10.0D);
			double maxAmplitude = clamp(SUPERNOVA_SCREEN_SHAKE_MAX_AMPLITUDE.getRaw(), 0.0D, 10.0D);
			double minDuration = clamp(SUPERNOVA_SCREEN_SHAKE_MIN_DURATION.getRaw(), 0.0D, 10.0D);
			double maxDuration = Math.max(minDuration,
					clamp(SUPERNOVA_SCREEN_SHAKE_MAX_DURATION.getRaw(), 0.0D, 10.0D));
			CarryMode carryMode = CARRY_MODE.getRaw();
			CarrierCondition carrierCondition = CARRY_CONDITION.getRaw();
			if (carryMode == null || carrierCondition == null) {
				return null;
			}
			return new Applied(
					SUPERNOVA_SCREEN_SHAKE_ENABLED.getRaw(),
					clamp(SUPERNOVA_SCREEN_SHAKE_MIN_FALL_HEIGHT.getRaw(), 0.0D, 100.0D),
					clamp(SUPERNOVA_SCREEN_SHAKE_MIN_DAMAGE.getRaw(), 0.0D, 1_000_000.0D),
					minAmplitude,
					Math.max(minAmplitude, maxAmplitude),
					(int) clamp(SUPERNOVA_SCREEN_SHAKE_MASS_KILL_COUNT.getRaw(), 1.0D, 1000.0D),
					minDuration,
					maxDuration,
					clamp(SUPERNOVA_SCREEN_SHAKE_DAMAGE_RATIO.getRaw(), 0.1D, 100.0D),
					SUPERNOVA_BLURRY_IGNORES_GROUPS.getRaw(),
					carryMode,
					carrierCondition,
					(int) clamp(LAUNCHER_HIT_DELAY.getRaw(), 10.0D, 100.0D),
					clamp(ZOOM_HINT_FADE_IN.getRaw(), 0.0D, 1.5D),
					clamp(ZOOM_HINT_HOLD.getRaw(), 0.0D, 15.0D),
					clamp(ZOOM_HINT_FADE_OUT.getRaw(), 0.0D, 1.5D),
					ZOOM_HINT_REPLAY.getRaw(),
					(int) clamp(SUPERNOVA_REFERENCE_COOLDOWN.getRaw(), 0.0D, 72_000.0D),
					clamp(SUPERNOVA_OUTLINE_THICKNESS.getRaw(), 0.5D, 16.0D),
					indicatorModeOr(THROWING_DISC_INDICATOR.getRaw()),
					SUPERNOVA_BORROW_ATTACK.getRaw(),
					seekModeOr(THROWING_DISC_SEEK_MODE.getRaw()),
					timingOr(THROWING_DISC_THROW_TIMING.getRaw()),
					clamp(THROWING_DISC_OUTLINE_THICKNESS.getRaw(), 0.5D, 16.0D),
					(int) clamp(MAX_ORBIT_POINTS.getRaw(), 0.0D, 128.0D),
					(int) clamp(WOLF_POTION_INSTANT_COOLDOWN.getRaw(), 0.0D, 1_000_000.0D),
					ZOOM_HIDE_HELD_ITEM.getRaw(),
					ICE_THROWING_ENABLED.getRaw(),
					FRIENDLY_FIRE_PROTECTION.getRaw());
		} catch (RuntimeException notLoadedYet) {
			return null;
		}
	}

	private static Applied parseApplied(CommentedConfig root) {
		CommentedConfig shake = root.get("supernova_warhammer") instanceof CommentedConfig section
				? section
				: root;
		// 震屏这一组现在收在 [supernova_warhammer.heavy_strike]（「重击特效」子页）里；
		// 老配置文件里它们还平铺在 [supernova_warhammer] 下，读不到子页就退回旧位置 ——
		// 这样手改老 toml 依然生效，不会因为搬家而全部变回默认。
		// 「界限模糊是否无视分组」在上一层 [supernova_warhammer]（曾经也待过子页，两处都认）。
		CommentedConfig heavy = shake.get("heavy_strike") instanceof CommentedConfig section
				? section
				: shake;
		CommentedConfig whirlwind = root.get("whirlwind_launcher") instanceof CommentedConfig section
				? section
				: root;
		// GUI 的两层子页：whirlwind_launcher > gui > zoom_hint。
		// 老文件里这些键可能还没生成，逐层兜底到上一层，读不到就用默认值。
		CommentedConfig gui = whirlwind.get("gui") instanceof CommentedConfig section ? section : whirlwind;
		CommentedConfig zoomHint = gui.get("zoom_hint") instanceof CommentedConfig section ? section : gui;
		// 飞盘单独一页：老文件里还没有这一节时退回顶层读，读不到就用默认值。
		CommentedConfig disc = root.get("throwing_disc") instanceof CommentedConfig section ? section : root;
		// 借用攻击单独一页：老文件里还没有这一节时退回顶层读，读不到就用默认值（true = 照旧能借）。
		CommentedConfig borrow = root.get("borrow_attack") instanceof CommentedConfig section ? section : root;
		// 缩放单独一页；老文件里没有这一节时兜底到顶层（隐藏手持物品那一项）。
		CommentedConfig zoom = root.get("zoom") instanceof CommentedConfig section ? section : root;
		double minAmplitude = clamp(number(heavy, "screen_shake_min_amplitude", 0.3D), 0.0D, 10.0D);
		double maxAmplitude = clamp(number(heavy, "screen_shake_max_amplitude", 1.125D), 0.0D, 10.0D);
		double minDuration = clamp(number(heavy, "screen_shake_min_duration", 0.0D), 0.0D, 10.0D);
		double maxDuration = Math.max(minDuration,
				clamp(number(heavy, "screen_shake_max_duration", 1.33D), 0.0D, 10.0D));
		// 承载两条现在位于 [whirlwind_launcher] 子页；旧配置文件里它们还在顶层，
		// 两处都认，老存档 / 老 toml 的取值不会因为搬家而丢。
		CarryMode carryMode = enumValue(whirlwind, "carryable_creatures", null, CarryMode.class);
		if (carryMode == null) {
			carryMode = enumValue(root, "carryable_creatures", CarryMode.ALL_PLAYERS_AND_TAMED,
					CarryMode.class);
		}
		CarrierCondition carrierCondition = enumValue(whirlwind, "carrier_condition", null,
				CarrierCondition.class);
		if (carrierCondition == null) {
			carrierCondition = enumValue(root, "carrier_condition", CarrierCondition.UNCONDITIONAL,
					CarrierCondition.class);
		}
		// 新版是「飞盘指示器 = 显示 / 隐藏」；老文件里的 show_range_indicator=true/false 也认，
		// 免得升级后原本关掉指示器的人又被默认打开。
		DiscIndicatorMode indicator = enumValue(disc, "indicator_mode", null, DiscIndicatorMode.class);
		if (indicator == null) {
			indicator = bool(disc, "show_range_indicator", true)
					? DiscIndicatorMode.SHOW : DiscIndicatorMode.HIDE;
		}
		return new Applied(
				bool(shake, "screen_shake_enabled", true),
				clamp(number(heavy, "screen_shake_min_fall_height", 1.5D), 0.0D, 100.0D),
				clamp(number(heavy, "screen_shake_min_damage", 20.0D), 0.0D, 1_000_000.0D),
				minAmplitude,
				Math.max(minAmplitude, maxAmplitude),
				(int) clamp(number(heavy, "screen_shake_mass_kill_count", 3.0D), 1.0D, 1000.0D),
				minDuration,
				maxDuration,
				clamp(number(heavy, "screen_shake_damage_ratio", 2.5D), 0.1D, 100.0D),
				bool(shake, "blurry_boundaries_ignores_groups",
						bool(heavy, "blurry_boundaries_ignores_groups", false)),
				carryMode,
				carrierCondition,
				(int) clamp(number(whirlwind, "hit_delay", 50.0D), 10.0D, 100.0D),
				clamp(number(zoomHint, "fade_in", 0.5D), 0.0D, 1.5D),
				clamp(number(zoomHint, "hold", 5.0D), 0.0D, 15.0D),
				clamp(number(zoomHint, "fade_out", 0.5D), 0.0D, 1.5D),
				bool(zoomHint, "replay_on_change", true),
				(int) clamp(number(shake, "special_effect_reference_cooldown", 60.0D), 0.0D, 72_000.0D),
				clamp(number(shake, "outline_thickness", 3.0D), 0.5D, 16.0D),
				indicator,
				bool(borrow, "supernova_borrow_attack", true),
				seekModeOr(enumValue(disc, "seek_mode", DiscSeekMode.CLICK, DiscSeekMode.class)),
				timingOr(enumValue(disc, "throw_timing", DiscThrowTiming.ON_SPEED, DiscThrowTiming.class)),
				clamp(number(disc, "outline_thickness", 3.5D), 0.5D, 16.0D),
				(int) clamp(number(disc, "max_orbit_points", 4.0D), 0.0D, 128.0D),
				(int) clamp(number(disc, "wolf_potion_instant_cooldown", 150.0D), 0.0D, 1_000_000.0D),
				bool(zoom, "zoom_hide_held_item", true),
				// 首页开关在 toml 顶层；老配置文件没有这个键时回退默认关。
				bool(root, "ice_throwing_enabled", false),
				// 防误伤在 toml 顶层；老配置文件没有这个键时回退默认开。
				bool(root, "friendly_fire_protection", true));
	}

	/** 读旧格式 toml 里的单个布尔（新文件没分段时兜底用）。 */
	private static boolean bool(CommentedConfig config, String key, boolean fallback) {
		Object value = config.get(key);
		return value instanceof Boolean bool ? bool : fallback;
	}

	private static double number(CommentedConfig config, String key, double fallback) {
		Object value = config.get(key);
		return value instanceof Number number ? number.doubleValue() : fallback;
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

	private static <E extends Enum<E>> E enumValue(CommentedConfig config, String key, E fallback,
			Class<E> type) {
		Object value = config.get(key);
		if (!(value instanceof String text)) {
			return fallback;
		}
		try {
			return Enum.valueOf(type, text.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException invalid) {
			return fallback;
		}
	}

	// ------------------------------------------------------------------
	// 运行时读取：直接读磁盘上的 full_funny-common.toml
	// ------------------------------------------------------------------

	public static boolean supernovaScreenShakeEnabled() {
		return applied().screenShakeEnabled();
	}

	public static double supernovaScreenShakeMinFallHeight() {
		return applied().minFallHeight();
	}

	public static double supernovaScreenShakeMinDamage() {
		return applied().minDamage();
	}

	public static double supernovaScreenShakeMinAmplitude() {
		return applied().minAmplitude();
	}

	public static double supernovaScreenShakeMaxAmplitude() {
		return applied().maxAmplitude();
	}

	public static int supernovaScreenShakeMassKillCount() {
		return applied().massKillCount();
	}

	/** 震动时间下限（秒）。 */
	public static double supernovaScreenShakeMinDuration() {
		return applied().minDuration();
	}

	/** 震动时间上限（秒）。 */
	public static double supernovaScreenShakeMaxDuration() {
		return applied().maxDuration();
	}

	/** 伤害缩短震屏的力度：越大，伤害不足时越靠近最短时间。 */
	public static double supernovaScreenShakeDamageRatio() {
		return applied().damageRatio();
	}

	public static boolean supernovaBlurryIgnoresGroups() {
		return applied().blurryIgnoresGroups();
	}

	/**
	 * 「特殊效果引用冷却时间」（刻）。
	 *
	 * <p>主手拿着重锤标签里<b>不是</b>超新星巨锤的物品（原版重锤等）击杀生物、且背包里有超新星巨锤时，
	 * 这次击杀借用超新星巨锤的击杀效果，并让所有超新星巨锤进入这段冷却。
	 * {@code 0} = 不冷却。
	 */
	public static int specialEffectReferenceCooldownTicks() {
		return applied().referenceCooldown();
	}

	/**
	 * 标组轮廓的粗细（像素）。约等于看到的边宽；只影响客户端渲染，不参与任何判定。
	 */
	public static double outlineThicknessPixels() {
		return applied().outlineThickness();
	}

	/**
	 * 飞盘外轮廓的粗细（像素）：环绕中的飞盘 / 被右键点名的生物。
	 * 和 {@link #outlineThicknessPixels()}（标组轮廓）互不影响。
	 */
	public static double discOutlineThicknessPixels() {
		return applied().discOutlineThickness();
	}

	/** 跟随物的最大占用点数（飞盘与三叉戟共用；默认 3）。 */
	public static int maxOrbitPoints() {
		return applied().maxOrbitPoints();
	}

	/**
	 * 叼盘狗读取药水飞盘时，<b>瞬间效果</b>的触发冷却（刻）。
	 *
	 * <p>{@code 0} = 不冷却（每刻都触发）；默认 150 刻 = 7.5 秒。
	 */
	public static int wolfPotionInstantCooldownTicks() {
		return applied().wolfPotionInstantCooldown();
	}

	/**
	 * 是否开启原版冰块的投掷玩法（首页开关，默认关）。
	 *
	 * <p>只管手持冰块的右键蓄力 / 松手发射；旋风发射器把冰块当弹药发射不受影响。
	 */
	public static boolean iceThrowingEnabled() {
		return applied().iceThrowingEnabled();
	}

	/**
	 * 防误伤是否开启（首页开关，默认开）。只控制飞盘的命中 / 伤害类判定是否放过已驯服生物。
	 */
	public static boolean friendlyFireProtection() {
		return applied().friendlyFireProtection();
	}

	public static CarryMode carryableCreatures() {
		return applied().carryMode();
	}

	public static CarrierCondition carrierCondition() {
		return applied().carrierCondition();
	}

	// ---- 旋风发射器弹道（发射那一刻读一次） ----

	/** 命中延迟：固定落点弹道（上升+平移+俯冲）的时长上限（刻）。 */
	public static int launcherHitDelayTicks() {
		return applied().hitDelay();
	}

	// ---- 旋风发射器 GUI：缩放显示文本（客户端绘制，读 COMMON 配置即可） ----

	/** 缩放提示淡入时长（秒）；{@code 0} = 整条提示不显示。 */
	public static double zoomHintFadeInSeconds() {
		return applied().zoomFadeIn();
	}

	/** 缩放提示停留时长（秒）；{@code 0} = 整条提示不显示。 */
	public static double zoomHintHoldSeconds() {
		return applied().zoomHold();
	}

	/** 缩放提示淡出时长（秒）；{@code 0} = 整条提示不显示。 */
	public static double zoomHintFadeOutSeconds() {
		return applied().zoomFadeOut();
	}

	/** 改变缩放时是否从渐显重播一遍。 */
	public static boolean zoomHintReplayOnChange() {
		return applied().zoomReplay();
	}

	/** 快捷栏右侧的飞盘指示器是否显示（纯客户端 HUD 开关，默认显示）。 */
	public static boolean discIndicatorEnabled() {
		return applied().discIndicator() == DiscIndicatorMode.SHOW;
	}

	/** {@code null} 时按默认（显示）—— 配置还没加载完的那几刻会走到这里。 */
	private static DiscIndicatorMode indicatorModeOr(@Nullable DiscIndicatorMode mode) {
		return mode == null ? DiscIndicatorMode.SHOW : mode;
	}

	/** 环绕飞盘的主动索敌方式（我观看 / 我右键 / 对我索敌）。 */
	public static DiscSeekMode discSeekMode() {
		return applied().discSeekMode();
	}

	/**
	 * 按枚举声明顺序<b>轮换</b>索敌方式：我观看 → 我右键 → 对我索敌 → 我观看。
	 *
	 * <p>玩家要求：「手持忠诚飞盘 / 忠诚三叉戟时按 {@code `} + 右键」切换，
	 * 提示文本形如「索敌方式：我观看」。轮换顺序就是配置下拉框里的顺序，
	 * 玩家在界面上看到的三项与这里循环的三项完全一致。
	 *
	 * @return 切换后的新方式（用来拼提示文本）
	 */
	public static DiscSeekMode cycleDiscSeekMode() {
		DiscSeekMode[] all = DiscSeekMode.values();
		DiscSeekMode next = all[(discSeekMode().ordinal() + 1) % all.length];
		setDiscSeekMode(next);
		return next;
	}

	/**
	 * 写入索敌方式并立刻落盘（内存改动 {@code ConfigValue#set} 只改 spec，不会自己写文件）。
	 *
	 * <p>写完之后 {@link #applied()} 下一次调用就会走 {@code specApplied()} 拿到新值；
	 * 这里同时存盘，避免「改完切出去又变回来了」（文件监听会把磁盘上的旧值读回来）。
	 */
	public static void setDiscSeekMode(@Nullable DiscSeekMode mode) {
		if (mode == null) {
			return;
		}
		try {
			THROWING_DISC_SEEK_MODE.set(mode);
			saveCommonConfig();
		} catch (RuntimeException notLoadedYet) {
			// 配置还没加载（极早期 / 数据包未就绪）：下一次正常保存时会一起写出去。
		}
	}

	/** {@code null} 时按默认（我右键）—— 配置还没加载完的那几刻会走到这里。 */
	private static DiscSeekMode seekModeOr(@Nullable DiscSeekMode mode) {
		return mode == null ? DiscSeekMode.CLICK : mode;
	}

	/** 主手矛 + 副手飞盘时的掷出时机（造成伤害时 / 移速满足时 / 立刻掷出）。 */
	public static DiscThrowTiming discThrowTiming() {
		return applied().discThrowTiming();
	}

	/**
	 * 按枚举声明顺序轮换掷出时机：造成伤害时 → 移速满足时 → 立刻掷出 → 造成伤害时。
	 *
	 * <p>和 {@link #cycleDiscSeekMode()} 的区别只在触发条件：
	 * <b>主手矛 + 副手飞盘</b>时 {@code `} + 右键轮换这一项，其余情况轮换索敌方式。
	 *
	 * @return 切换后的新时机（用来拼「飞盘掷出时机：%s」提示）
	 */
	public static DiscThrowTiming cycleDiscThrowTiming() {
		DiscThrowTiming[] all = DiscThrowTiming.values();
		DiscThrowTiming next = all[(discThrowTiming().ordinal() + 1) % all.length];
		setDiscThrowTiming(next);
		return next;
	}

	/** 写入掷出时机并立刻落盘（和索敌方式一样，内存 spec 不会自己写文件）。 */
	public static void setDiscThrowTiming(@Nullable DiscThrowTiming timing) {
		if (timing == null) {
			return;
		}
		try {
			THROWING_DISC_THROW_TIMING.set(timing);
			saveCommonConfig();
		} catch (RuntimeException notLoadedYet) {
			// 配置还没加载（极早期 / 数据包未就绪）：下一次正常保存时会一起写出去。
		}
	}

	/** {@code null} 时按默认（移速满足时）—— 配置还没加载完的那几刻会走到这里。 */
	private static DiscThrowTiming timingOr(@Nullable DiscThrowTiming timing) {
		return timing == null ? DiscThrowTiming.ON_SPEED : timing;
	}

	/** 是否允许其它重锤借用超新星巨锤的击杀效果 / 附魔（关掉只影响借用，本体照常用）。 */
	public static boolean supernovaBorrowAttackEnabled() {
		return applied().supernovaBorrowAttack();
	}

	// ---- C 键主视角缩放：倍率范围（纯客户端显示参数） ----

	/**
	 * 缩放倍率下限（固定 0.5：最多缩小 2 倍）。
	 *
	 * <p><b>小于 1 = 缩小</b>（视野比正常更广）；按住缩放键时滚轮最低能滚到这里。
	 */
	public static double zoomMinFactor() {
		return ZOOM_MIN_FACTOR;
	}

	/** 缩放倍率上限（固定 16：最多放大 16 倍）。 */
	public static double zoomMaxFactor() {
		return ZOOM_MAX_FACTOR;
	}

	/** 放大画面时是否收起手持物品（默认：是）。 */
	public static boolean zoomHideHeldItem() {
		return applied().zoomHideHeldItem();
	}

	/**
	 * 配置界面里的自定义滑动条改完值后调一次：把 COMMON 配置写回
	 * {@code config/full_funny-common.toml}。
	 *
	 * <p>{@code ConfigValue#set} 只改内存、不落盘，NeoForge 的原生控件是在
	 * {@code onClose()} 里统一保存的；本模组的滑动条直接写值，所以自己补一次保存。
	 */
	public static void saveCommonConfig() {
		try {
			COMMON_SPEC.save();
		} catch (RuntimeException notLoadedYet) {
			// 配置还没加载（极少见）：下一次正常保存时会一起写出去。
		}
	}

	/**
	 * 把当前<b>真正生效</b>的通用配置写进日志。
	 *
	 * <p>玩家手改 {@code config/full_funny-common.toml} 后，日志里会立刻出现这行：
	 * 如果这里显示的值和文件里写的不一样，就说明 NeoForge 在加载时把它当成非法值纠正成默认了
	 * （原文件会被备份成 {@code full_funny-common-N.toml.bak}）。
	 */
	public static void logAppliedCommonConfig(String when) {
		FullFunnyMod.LOGGER.info(
				"[full_funny] common config {}: carryable_creatures={} carrier_condition={}"
						+ " shake[min={}s max={}s damage_ratio={}]",
				when, carryableCreatures(), carrierCondition(),
				supernovaScreenShakeMinDuration(), supernovaScreenShakeMaxDuration(),
				supernovaScreenShakeDamageRatio());
	}

	// ------------------------------------------------------------------
	// 「能不能承载」的判定（热路径每刻每个实体都会问）
	// ------------------------------------------------------------------

	/**
	 * 这台发射器<b>自己</b>此刻允不允许承载生物。
	 *
	 * <p>由 {@code carrier_condition} 决定：无条件 / 仅绑定 / 仅非绑定 / 无法承载。
	 * 配置尚未加载时按「无条件」处理，保持旧行为。
	 */
	public static boolean isCarrierAllowed(boolean bound) {
		return switch (carrierCondition()) {
			case UNCONDITIONAL -> true;
			case BOUND_ONLY -> bound;
			case UNBOUND_ONLY -> !bound;
			case NONE -> false;
		};
	}

	/**
	 * 同时检查「承载方条件」与「可承载生物」的完整判定。
	 *
	 * @param carrierBound 承载这台生物的发射器是否已绑定（通常传 {@code launcher.isBound()}）
	 */
	public static boolean isCarryable(Entity entity, @Nullable UUID boundOwner, boolean carrierBound) {
		return isCarrierAllowed(carrierBound) && isCarryable(entity, boundOwner);
	}

	/**
	 * 这个实体能不能被旋风发射器的顶面<b>承载</b>（站上去 / 跟着一起走 / 骑乘时免摔落伤害）。
	 *
	 * <p>这里<b>只</b>判断「生物类型」；发射器自己是否被允许承载（绑定 / 未绑定）由
	 * {@link #isCarrierAllowed(boolean)} 负责。实际调用点请用
	 * {@link #isCarryable(Entity, UUID, boolean)} 把两者一起判断。
	 *
	 * <p>判据完全由 {@code carryable_creatures} 下拉选项决定；绑定者相关模式需要传入
	 * 这台发射器的主人 UUID（未绑定时传 {@code null}，绑定者模式将不允许任何人）。
	 *
	 * <p>「非绑定者」= 绑定者本人及其驯服生物以外的<b>所有生物</b>；
	 * 「非绑定者驯服生物」= 由非绑定者玩家驯服的生物；
	 * 「非玩家驯服生物」= 没有玩家主人的生物（野生 / 未驯服）。发射器未绑定时没有可排除的
	 * 绑定者，因此「非绑定者」= 所有生物、「非绑定者驯服生物」= 所有玩家的驯服生物。
	 */
	public static boolean isCarryable(Entity entity, @Nullable UUID boundOwner) {
		if (!(entity instanceof LivingEntity living)) {
			return false;
		}
		CarryMode mode = carryableCreatures();
		return switch (mode) {
			case ALL_CREATURES -> true;
			case ALL_PLAYERS -> living instanceof Player;
			case ALL_PLAYERS_AND_TAMED -> living instanceof Player || tamedOwnerUuid(living) != null;
			case BOUND_OWNER -> boundOwner != null
					&& living instanceof Player player
					&& boundOwner.equals(player.getUUID());
			case BOUND_OWNER_AND_TAMED -> boundOwner != null
					&& ((living instanceof Player player && boundOwner.equals(player.getUUID()))
							|| boundOwner.equals(tamedOwnerUuid(living)));
			case NOT_BOUND_OWNER -> isNotBoundOwner(living, boundOwner);
			case NOT_BOUND_OWNER_AND_BOUND_TAMED -> isNotBoundOwner(living, boundOwner)
					|| (boundOwner != null && boundOwner.equals(tamedOwnerUuid(living)));
			case NOT_BOUND_OWNER_TAMED -> isTamedByNonOwner(living, boundOwner);
			case PLAYER_TAMED -> tamedOwnerUuid(living) != null;
			case NOT_PLAYER -> !(living instanceof Player);
			case NOT_PLAYER_TAMED -> !(living instanceof Player) && tamedOwnerUuid(living) == null;
			case NOT_BOUND_OWNER_AND_NOT_BOUND_OWNER_TAMED -> isNotBoundOwner(living, boundOwner)
					|| isTamedByNonOwner(living, boundOwner);
			case NONE -> false;
		};
	}

	/**
	 * 是不是「非绑定者」：绑定者本人及其驯服生物以外的<b>所有生物</b>。
	 *
	 * <p>原来这里只放行玩家，于是「非绑定者」连卫道士、僵尸这类普通生物都不承载；
	 * 现在普通生物也算非绑定者，只有绑定者本人和绑定者的宠物被排除。
	 *
	 * <p>发射器未绑定（{@code boundOwner == null}）时没有「绑定者」可排除，
	 * 所有生物都算非绑定者。
	 */
	private static boolean isNotBoundOwner(LivingEntity entity, @Nullable UUID boundOwner) {
		if (boundOwner == null) {
			return true;
		}
		if (entity instanceof Player player) {
			return !boundOwner.equals(player.getUUID());
		}
		UUID tamedOwner = tamedOwnerUuid(entity);
		return tamedOwner == null || !boundOwner.equals(tamedOwner);
	}

	/**
	 * 是不是「由非绑定者驯服的生物」：有玩家主人，且主人不是这台发射器的绑定者。
	 *
	 * <p>发射器未绑定时没有可排除的主人，因此所有被玩家驯服的生物都算。
	 */
	private static boolean isTamedByNonOwner(LivingEntity entity, @Nullable UUID boundOwner) {
		UUID owner = tamedOwnerUuid(entity);
		return owner != null && (boundOwner == null || !boundOwner.equals(owner));
	}

	/** 生物的主人 UUID；玩家 / 未驯服生物返回 {@code null}。 */
	@Nullable
	private static UUID tamedOwnerUuid(Entity entity) {
		// 26.1.2：OwnableEntity#getOwnerUUID() 被删掉了，改成 getOwnerReference()：
		// 一个可能为 null 的 EntityReference（存 UUID 或实体本身），取 UUID 走 getUUID()。
		if (entity instanceof TamableAnimal tame) {
			return tame.isTame() ? ownerUuid(tame.getOwnerReference()) : null;
		}
		if (entity instanceof AbstractHorse horse) {
			return horse.isTamed() ? ownerUuid(horse.getOwnerReference()) : null;
		}
		return entity instanceof OwnableEntity ownable ? ownerUuid(ownable.getOwnerReference()) : null;
	}

	/** EntityReference（主人引用）→ UUID；引用为 {@code null} 时返回 {@code null}。 */
	@Nullable
	private static UUID ownerUuid(@Nullable EntityReference<LivingEntity> reference) {
		return reference == null ? null : reference.getUUID();
	}
}
