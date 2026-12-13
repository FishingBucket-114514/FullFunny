package full_funny.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import full_funny.entity.DiscAfterimageEntity;
import full_funny.init.FullFunnyModEntities;

/**
 * <b>飞盘残影的统一生成入口</b>（服务端）。
 *
 * <p>末影飞盘有两条完全不同的伤害路径，但玩家要求它们撞上去的瞬间<b>长得一模一样</b>：
 * <ul>
 *   <li>扔出去的末影盘：整条弹射轨迹一次性算完（{@code enderInstantFlight}），
 *       命中点补残影 —— 见 {@code ThrowingDiscEntity#spawnDiscAfterimage}；</li>
 *   <li>跟随（环绕）形态的末影盘：每刻由 {@code OrbitingDiscEntity#attack} 结算伤害，
 *       以前<b>什么残影都没有</b>，打怪时看不到「盘撞在它身上」。</li>
 * </ul>
 * 两边都走这里，保证是同一枚 {@link DiscAfterimageEntity}、同一份物品栈、同一套偏移口径。
 *
 * <p>姿态（自转相位）由调用方传入的 {@code spinSeed} 决定：扔出去的那枚用
 * {@code tickCount}，环绕那枚也用 {@code tickCount} —— 都是「撞上那一瞬」的相位。
 */
public final class DiscAfterimages {

    /** 撞方块的表面外推量（格）：原 {@code ThrowingDiscEntity#BLOCK_HIT_SURFACE_OFFSET}。 */
    public static final double BLOCK_SURFACE_OFFSET = 0.08D;

    /**
     * 撞生物的表面外推量（格）。
     *
     * <p>比撞方块的 0.08 稍大：生物没有规整的平面，交点还带着包围盒余量，
     * 外推多一点残影才不会半枚埋进模型里。
     */
    public static final double ENTITY_SURFACE_OFFSET = 0.12D;

    private DiscAfterimages() {
    }

    /** 在指定世界坐标放一枚短命残影（5 刻后自行 discard）。 */
    public static void spawnAt(ServerLevel level, ItemStack disc, Vec3 pos, int spinSeed) {
        if (level == null || disc == null || disc.isEmpty() || pos == null) {
            return;
        }
        DiscAfterimageEntity ghost =
                new DiscAfterimageEntity(FullFunnyModEntities.DISC_AFTERIMAGE.get(), level);
        ghost.setDisc(disc);
        ghost.setSpinSeed(spinSeed);
        ghost.setPos(pos.x, pos.y, pos.z);
        level.addFreshEntity(ghost);
    }

    /**
     * 命中生物：残影贴在<b>目标朝飞盘那一侧</b>的表面上。
     *
     * <p>做法是「从目标包围盒中心朝飞盘方向打一条射线，取交点」，再沿同一方向外推
     * {@link #ENTITY_SURFACE_OFFSET} 格 —— 既不会半枚埋进身体，也不会飘在外面看着像没撞上。
     *
     * @param from 飞盘（或投射物）当前所在位置
     */
    public static void spawnAtEntityHit(ServerLevel level, ItemStack disc, LivingEntity target,
            Vec3 from, int spinSeed) {
        if (level == null || target == null || from == null) {
            return;
        }
        AABB box = target.getBoundingBox();
        Vec3 center = box.getCenter();
        Vec3 dir = from.subtract(center);
        dir = dir.lengthSqr() < 1.0E-6D ? new Vec3(0.0D, 1.0D, 0.0D) : dir.normalize();
        double reach = box.getSize() + 1.0D;
        Vec3 fallback = center.add(dir.scale(box.getSize() * 0.5D));
        Vec3 surface = box.clip(center, center.add(dir.scale(reach))).orElse(fallback);
        spawnAt(level, disc, surface.add(dir.scale(ENTITY_SURFACE_OFFSET)), spinSeed);
    }
}
