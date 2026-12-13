package full_funny;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRules;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.RegisterEvent;

/**
 * 本模组的自定义游戏规则。
 *
 * <table>
 *   <tr><th>注册名</th><th>中文名</th><th>描述</th><th>默认</th></tr>
 *   <tr><td>black_hole_affects_players</td><td>黑洞影响玩家</td><td>用于控制黑洞是否吸引玩家</td><td>true</td></tr>
 *   <tr><td>dose_hole_grow</td><td>黑洞属性成长</td><td>用于控制黑洞是否因半径变大而其他属性变大</td><td>true</td></tr>
 *   <tr><td>do_mob_throwing_disc_have_effects</td><td>飞盘变种带药水</td><td>用于控制飞盘变种生物手里的飞盘是否可能附带药水效果</td><td>true</td></tr>
 * </table>
 *
 * <p>翻译放在 {@code assets/full_funny_gamerules/lang/*.json} —— 故意用独立命名空间目录，
 * 因为 MCreator 会重写它自己的 {@code assets/full_funny/lang/*.json}；
 * 而 {@code ClientLanguage} 是遍历所有命名空间加载翻译的，放这里一样生效且不会被覆盖。
 * <b>26.1.2 起翻译键由原版按新规则名生成，是
 * {@code gamerule.minecraft.black_hole_affects_players}（含 {@code .description}），
 * 不再是 1.21.1 的 {@code gamerule.blackHoleAffectsPlayers}</b>。
 *
 * <p><b>26.1.2 的两处 API 变动（规则名与注册时机都是被迫改的）：</b>
 * <ol>
 *   <li>规则名必须是小写 + 下划线：{@code GameRules.registerBoolean} 走
 *       {@code Registry.register(BuiltInRegistries.GAME_RULE, String, GameRule)}，内部
 *       {@code Identifier.parse(name)} 只接受 {@code [a-z0-9/._-]}，原来驼峰的
 *       {@code blackHoleAffectsPlayers} / {@code DoseHoleGrow} 会直接抛
 *       {@code IdentifierException}，规则根本建不出来。</li>
 *   <li>注册时机：26.1.2 的原版注册表在 {@code Bootstrap} 结束时就被冻结，
 *       NeoForge 只在「Registry initialization」阶段临时解冻并逐个注册表派发
 *       {@link RegisterEvent}，所以必须在 {@code RegisterEvent} 里注册。
 *       以前在 mod 构造阶段直接 {@code GameRules.register(...)} 会因为
 *       "Registry is already frozen" 失败（而且失败被 try/catch 吞掉，规则会静默消失）。
 *       这个时机仍然早于任何存档的 {@code GameRules} 实例被创建，原注释的要求依然满足。</li>
 * </ol>
 *
 * <p>整个注册包在 try/catch 里：万一将来原版又改签名，也只是规则不存在、按默认值走，不会崩。
 */
public final class BlackHoleGameRule {

    /**
     * 规则一：黑洞是否吸引/杀害玩家。
     *
     * <p>1.21.1 时是 {@code blackHoleAffectsPlayers}，26.1.2 只接受 [a-z0-9/._-]，故改为下划线。
     */
    public static final String RULE_AFFECTS_PLAYERS = "black_hole_affects_players";
    /**
     * 规则二：黑洞是否因半径变大而其它属性一起变大。
     * 1.21.1 时是 {@code DoseHoleGrow}，26.1.2 只接受 [a-z0-9/._-]，故改为下划线
     * （原意若为 DoesHoleGrow，改这一个字符串即可）。
     */
    public static final String RULE_DOSE_HOLE_GROW = "dose_hole_grow";

    /**
     * 规则三：飞盘变种生物手里的飞盘是否可能附带药水效果。
     *
     * <p>玩家给的开关名是 {@code DoMobThrowingDiscHaveEffects}；26.1.2 的游戏规则名
     * 只接受 {@code [a-z0-9/._-]}（见类注释），所以这里落成下划线形式
     * {@code do_mob_throwing_disc_have_effects}，命令里就是
     * {@code /gamerule do_mob_throwing_disc_have_effects false}。
     */
    public static final String RULE_MOB_THROWING_DISC_EFFECTS = "do_mob_throwing_disc_have_effects";

    private static GameRule<Boolean> affectsPlayersRule;
    private static GameRule<Boolean> doseHoleGrowRule;
    private static GameRule<Boolean> mobThrowingDiscEffectsRule;

    private BlackHoleGameRule() {
    }

    /**
     * 注册全部规则。必须在 mod 构造阶段调用一次（见 FullFunnyMod 的 mod constructor 用户代码块），
     * 实际注册发生在 {@link RegisterEvent}（游戏规则注册表那一轮）里。
     * 任何一步失败都只是"没有这条规则"，不影响游戏运行。
     */
    public static synchronized void register(IEventBus modEventBus) {
        modEventBus.addListener(RegisterEvent.class, BlackHoleGameRule::onRegisterGameRule);
    }

    private static synchronized void onRegisterGameRule(RegisterEvent event) {
        // RegisterEvent 会为每个注册表各派发一次；只认游戏规则那一轮。
        if (!Registries.GAME_RULE.equals(event.getRegistryKey())) {
            return;
        }
        if (affectsPlayersRule == null) {
            affectsPlayersRule = registerQuietly(RULE_AFFECTS_PLAYERS, true);
        }
        if (doseHoleGrowRule == null) {
            doseHoleGrowRule = registerQuietly(RULE_DOSE_HOLE_GROW, true);
        }
        if (mobThrowingDiscEffectsRule == null) {
            mobThrowingDiscEffectsRule = registerQuietly(RULE_MOB_THROWING_DISC_EFFECTS, true);
        }
    }

    private static GameRule<Boolean> registerQuietly(String name, boolean defaultValue) {
        try {
            return GameRules.registerBoolean(name, GameRuleCategory.MISC, defaultValue);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean read(GameRule<Boolean> rule, Level level, boolean fallback) {
        if (rule == null) return fallback;
        try {
            // 26.1.2：游戏规则不再挂在 Level 上（Level 没有 getGameRules()），
            // 统一由 MinecraftServer 持有（ServerLevel#getGameRules 也是转发到它）。
            // 拿不到服务端 = 纯客户端 / 尚未进世界，按默认值走。
            net.minecraft.server.MinecraftServer server = level.getServer();
            return server == null ? fallback : server.getGameRules().get(rule);
        } catch (Throwable ignored) {
            // 规则不在这个存档的规则表里（例如规则表比注册更早建立）：按默认值走，绝不崩。
            return fallback;
        }
    }

    /** 黑洞是否允许吸引/杀死玩家。 */
    public static boolean affectsPlayers(Level level) {
        return read(affectsPlayersRule, level, true);
    }

    /**
     * 黑洞是否"因半径变大而其它属性一起变大"：
     * 每 tick 吞吐按 K·R³ 增长、破坏/吸引范围随半径增长、吞噬方块累积会让半径变大。
     */
    public static boolean doseHoleGrow(Level level) {
        return read(doseHoleGrowRule, level, true);
    }

    /**
     * 飞盘变种生物手里的飞盘是否可能附带药水效果（默认开）。
     *
     * <p>关掉只影响「新生成时摇不摇药水」，已经带药的飞盘不受影响。
     */
    public static boolean mobThrowingDiscHaveEffects(Level level) {
        return read(mobThrowingDiscEffectsRule, level, true);
    }
}
