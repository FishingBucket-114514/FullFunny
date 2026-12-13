package full_funny.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

import full_funny.entity.BlackHoleEntity;

/**
 * 客户端黑洞缓存 —— 性能用。
 *
 * <p>三个 mixin（粒子、实体缩小、掉落方块飞行）都需要"当前有哪些黑洞"。
 * 如果每次都去遍历 {@code level.entitiesForRendering()}，代价就是
 * O(粒子数 × 实体数)、O(实体数 × 实体数) —— 粒子动辄上千、方块实体上百，
 * 每 tick/每帧都是几十万次迭代，非常吃性能。
 *
 * <p>这里做一个"每个客户端 tick 只扫描一次"的缓存：同一 tick 内所有调用者共用同一份结果，
 * 于是总代价从 O(n×m) 降到 O(n + m)（黑洞通常只有 1~2 个）。
 * 用 {@code level.getGameTime()} 当刷新标记，不需要注册任何事件。
 */
public final class BlackHoleCache {

    private static List<BlackHoleEntity> cached = List.of();
    private static long lastRefreshTick = Long.MIN_VALUE;

    private BlackHoleCache() {
    }

    /** 当前世界里的黑洞（每个客户端 tick 最多重新扫描一次）。 */
    public static List<BlackHoleEntity> holes() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return List.of();

        long now = level.getGameTime();
        if (now != lastRefreshTick) {
            lastRefreshTick = now;
            cached = scan(level);
        }
        return cached;
    }

    private static List<BlackHoleEntity> scan(ClientLevel level) {
        List<BlackHoleEntity> found = null;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof BlackHoleEntity hole)) continue;
            if (!hole.isAlive() || hole.getRenderRadius() <= 0.0F) continue;
            if (found == null) found = new ArrayList<>(2);
            found.add(hole);
        }
        return found == null ? List.of() : found;
    }

    /** 与 IceHitProcedure 保持一致的吸引半径公式：R=1.5 时 16 格。 */
    public static double rangeOf(BlackHoleEntity hole) {
        // 优先用服务端同步过来的真实半径（规则关闭时是固定 48，与公式完全不同）
        float synced = hole.getRenderReach();
        if (synced > 0.0F) return synced;
        return 16.0D * Math.sqrt(Math.max(hole.getRenderRadius(), 0.1D) / 1.5D);
    }
}
