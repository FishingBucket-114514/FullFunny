package full_funny.procedures;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

import full_funny.util.SupernovaWarhammerMarks;

/**
 * 超新星巨锤标组的同步（服务端）。
 *
 * <p>旧实现每 4 tick 扫一次周围 64 格，给被标记的实体加全局 {@code GLOWING} 效果和
 * 全局计分板队伍。那套做法的问题：
 * <ul>
 *   <li>{@code GLOWING} 是<b>全局</b>的：任何玩家（甚至没拿巨锤）都能看到轮廓；</li>
 *   <li>队伍也是全局的：所有玩家的标组混在一起，击杀分不清组；</li>
 *   <li>每 4 tick 对每个手持巨锤的玩家做一次全量扫描 + 视线射线，开销不小。</li>
 * </ul>
 *
 * <p>现在标记按玩家保存在实体持久数据里（{@code SupernovaWarhammerMarks}），
 * 轮廓完全交给客户端按「本地玩家自己的标记集合」判断（{@code SupernovaWarhammerClientGlow}）。
 * 服务端只需要在<b>玩家开始跟踪一个实体</b>时把「你标没标它」发给他：
 * 登录、走进追踪范围、换维度都会触发这个事件，客户端就能在实体出现的第一时间知道。
 *
 * <p>停止跟踪时补发一次 false，避免客户端残留的 id 在以后被别的实体复用时误发光
 * （客户端也会定期清理，这里只是更快一步）。
 */
@EventBusSubscriber
public class SuperpowerGlowProcedure {

    /** 旧版全局发光用的计分板队伍名；新逻辑不再使用，启动时清掉旧存档里的残留。 */
    private static final String LEGACY_TEAM = "superpower_immunity_team";

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        Scoreboard scoreboard = event.getServer().getScoreboard();
        PlayerTeam legacy = scoreboard.getPlayerTeam(LEGACY_TEAM);
        if (legacy != null) {
            // 只删队伍本身（连同成员关系），不会动实体数据。
            // 旧存档里被加进这个队伍的生物从此不再显示金色名牌 / 轮廓。
            scoreboard.removePlayerTeam(legacy);
        }
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            // 只在「玩家确实标过它」时发包：StartTracking 会对登录 / 走进范围的每个实体触发，
            // 无条件发包会给每个玩家每次登录刷几百个小包。
            if (SupernovaWarhammerMarks.isMarkedBy(event.getTarget(), player.getUUID())) {
                SupernovaWarhammerMarks.syncTo(player, event.getTarget());
            }
        }
    }

    @SubscribeEvent
    public static void onStopTracking(PlayerEvent.StopTracking event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            // 只有自己标过的才需要通知客户端忘掉；别人的组本来就没同步给他。
            if (SupernovaWarhammerMarks.isMarkedBy(event.getTarget(), player.getUUID())) {
                SupernovaWarhammerMarks.clearOnClient(player, event.getTarget());
            }
        }
    }
}
