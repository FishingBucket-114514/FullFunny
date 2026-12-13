package full_funny.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.projectile.TridentModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.ThrownItemRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;
import net.minecraft.world.phys.Vec3;

import full_funny.FullFunnyMod;
import full_funny.client.particle.SupernovaParticlePipelines;
import full_funny.entity.OrbitingDiscEntity;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.util.DiscOrbit;

/**
 * <b>环绕飞盘 / 三叉戟的渲染器(禁止修改)。</b>
 *
 * <p>玩家定的外观：
 * <ol>
 *   <li><b>本体 = 这枚盘子自己的材质贴图</b>（重盘就是重盘、幽匿就是幽匿，<b>不</b>换成空盘图标；
 *       空盘图标只用于背包里那件物品的图标）。三叉戟例外：环绕态用原版 3D 投掷物模型。</li>
 *   <li><b>外轮廓</b>：复用超新星巨锤那套「捕获剪影 + 屏幕空间膨胀」管线，形状按本体 alpha 走。</li>
 *   <li><b>两套拖尾共用同一套「飘散」逻辑</b>（沿 buildGhostPath 历史轨迹逐份画、按 t 淡出缩小），
 *       只是飘散出来的几何不同：
 *     <ul>
 *       <li>飞盘 = 平面贴图 quad + 8 方向 D97AFE 描边 + 3 层 slab（见 {@link #submitGhosts}）；</li>
 *       <li>三叉戟 = 每份是一个 3D 三叉戟模型，沿真实轨迹散开（见 {@link #submitTrident}）。</li>
 *     </ul>
 *   </li>
 * </ol>
 */
public class OrbitingDiscRenderer extends EntityRenderer<OrbitingDiscEntity, OrbitingDiscRenderer.OrbitRenderState> {

    private static final float SPIN_DEGREES_PER_TICK = 22.5F;
    private static final float DISC_SCALE = 0.9F;
    private static final float CENTER_LIFT = 0.125F;

    /**
     * 跟随盘渲染补偿（刻数）。
     *
     * <p>环绕实体是服务端用 {@code setPos} 直接挪位置、每 2 刻同步一次的；
     * 客户端插值天然比「本地玩家每刻更新」慢约 1 刻。高速飞行 / 鞘翅时这一刻
     * 就是肉眼可见的落后。这里只在<b>渲染坐标</b>上把主人这一刻的位移补回去，
     * 不改服务端实体位置、命中判定或三叉戟动画。
     */
    private static final float FOLLOW_LAG_COMPENSATION_TICKS = 1.0F;

    // ---- 残影共用常量（飞盘 quad 与三叉戟模型同一套飘散曲线）----

    /** 贴着本体那份残影的不透明度（越往尾部越淡，尾部直接淡到 0）。 */
    /**
     * 最新一份残影的不透明度。
     *
     * <p>★ 原来 0.90：几乎不透明，与本体深度接近时会"抢色"，飞行中看着就是闪烁。
     * 降到 0.55 后即便重叠也只轻微叠色。
     */
    public static final float GHOST_ALPHA_NEWEST = 0.55F;
    /** 浓度随离本体远近衰减的指数：越大消失越快、尾部无硬边。 */
    private static final float GHOST_FADE_POWER = 1.6F;
    /** 最旧那份残影缩到本体的比例。 */
    private static final float GHOST_SCALE_OLDEST = 0.82F;

    /**
     * 残影厚度：飞盘 quad 沿法线叠几层（奇数才有一层正好在中间）。
     *
     * <p>★ 玩家要求（2026-12-12 04:38）「给残影加点厚度」：从 3 层 / 间距 0.05（总厚 ≈0.10）
     * 提到 5 层 / 间距 0.045（总厚 ≈0.18）。层数比单纯拉大间距更值 —— 层与层之间不会
     * 出现能看穿的缝，斜着看过去才像一枚有厚度的盘，而不是两张纸。
     */
    private static final int GHOST_SLAB_LAYERS = 5;
    /** 相邻两层间距（模型空间单位）。5 层 × 0.045 = 0.18 的总厚度。 */
    private static final double GHOST_SLAB_STEP = 0.045D;
    /** 前后两层透明度相对中间那层的比例。 */
    private static final float GHOST_SLAB_SIDE_ALPHA = 0.45F;

    /** 残影与本体之间的最小世界距离（格）；比这更近的残影不画，避免与本体抢深度。 */
    private static final double GHOST_MIN_SEPARATION = 0.22D;
    /** 残影三层 slab 相对本体的整体下压量（格），保证不与本体共面。 */
    private static final float GHOST_SLAB_BIAS = 0.06F;

    /** 飞盘残影描边采样方向数（8 = 每 45° 一个）。 */
    private static final int GHOST_OUTLINE_SAMPLES = 8;
    /** 飞盘残影描边宽度（相对本体尺寸的比例：紫底比本体大这么多，露出一圈边）。 */
    private static final double GHOST_OUTLINE_RADIUS = 0.06D;
    /** 飞盘残影描边不透明度（相对该份残影自身 alpha）。 */
    private static final float GHOST_OUTLINE_ALPHA = 0.55F;

    /** 相邻采样刻之间插值份数（密度）。 */
    private static final int GHOST_SUBSTEPS = 3;
    /** 残影最长拖多远（格，按真实路径长度）。 */
    private static final double GHOST_TRAIL_LENGTH = 2.0D;
    /** 单枚最多画几份残影（性能上限）。 */
    private static final int GHOST_MAX_COUNT = 22;

    /** 残影顶点 lightmap：全亮（emissive 顶点格式要求）。 */
    private static final int FULL_BRIGHT_LIGHT = 0xF000F0;
    // ---- 三叉戟竖直浮动 ----

    /** 三叉戟上下浮动速度（弧度 / 刻）。 */
    private static final float TRIDENT_BOB_SPEED = 0.12F;
    /** 三叉戟上下浮动幅度（格）。 */
    private static final float TRIDENT_BOB_AMPLITUDE = 0.18F;

    // ---- 三叉戟残影（3D 模型沿轨迹飘散）----

    /** 贴着本体那份三叉戟残影的不透明度（比飞盘低，3D 模型重叠更明显）。 */
    private static final float TRIDENT_GHOST_ALPHA_NEWEST = 0.32F;

    /** 三叉戟残影的淡出曲线指数（越大 ⇒ 尾部淡得越快）。 */
    private static final float TRIDENT_GHOST_FADE_POWER = 1.6F;

    /** 最旧一份三叉戟残影的缩放（越往尾部越小）。 */
    private static final float TRIDENT_GHOST_SCALE_OLDEST = 0.84F;

    /** 三叉戟残影最多画几份（3D 模型比飞盘 quad 贵，性能上限）。 */
    private static final int TRIDENT_GHOST_MAX_COUNT = 12;

    /**
     * ★ 三叉戟转向用<b>最大角速度</b>控制（度 / 刻），而不是「每刻逼近固定比例」。
     *
     * <p>旧写法每刻转掉剩余角的固定比例（尤其突变时 0.65 ⇒ 一帧转 65%），
     * 两帧就到位，玩家看到的就是「瞬间转完、非常生硬」。改成每刻<b>最多转这么多度</b>，
     * 于是 180° 需要约 180/14 ≈ 13 刻（0.65 秒）转完，是一段连续可见的弧线，
     * 转向灵动、有惯性、不生硬。
     */
    private static final float TRIDENT_TURN_DEG_PER_TICK = 14.0F;

    /** 回到待命姿态时转得更慢（更容易看清「转回来」的弧线）。 */
    private static final float TRIDENT_TURN_DEG_PER_TICK_IDLE = 9.0F;

    /** 每只环绕三叉戟的平滑朝向（entity id → [pitch, yaw]）。 */
    private static final Map<Integer, float[]> TRIDENT_AIM_STATES = new HashMap<>();

    /**
     * 三叉戟本体渲染类型：<b>不透明实体 + 幽灵三叉戟贴图</b>。
     *
     * <p>★ 这是从玩家确认「正常」的 11-22 22:56 导出 jar 反编译得到的<b>唯一</b>正确组合：
     * {@code RenderTypes.entitySolid(GhostTridentSpecialRenderer.TEXTURE)}，配合
     * {@code submitModel(..., RenderType, ...)} 重载（见 {@link #submitTrident}）。
     *
     * <p>11-23 的多次「修正」全部踩坑，别再改：
     * <ul>
     *   <li>换 {@link TridentModel#TEXTURE}（原版青蓝贴图）+ solid / cutout ⇒ 模型纯白；</li>
     *   <li>换 Identifier 重载（原版 ThrownTridentRenderer 同款）⇒ 同样纯白。</li>
     * </ul>
     * 原因不在贴图本身或 alpha 裁剪，而在于这条采样路径 ——
     * 只有上面这一套组合实际渲染正常。残影已在 11-23 删除，这里只负责本体。
     */
    private static final RenderType TRIDENT_GHOST_TYPE =
            RenderTypes.entitySolid(GhostTridentSpecialRenderer.TEXTURE);

    /** 三叉戟环绕态用的备用平面贴图（3D 模型渲染不使用；保留给 spriteTexture 兜底）。 */
    private static final Identifier TRIDENT_TEXTURE =
            Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/item/empty_trident.png");

    /** 贴图 → 残影渲染类型缓存。 */
    private static final Map<Identifier, RenderType> GHOST_TYPES = new HashMap<>();

    private final ItemModelResolver itemModelResolver;

    /** 三叉戟环绕体用的原版投掷物 3D 模型（和扔出去的忠诚三叉戟同一套）。 */
    private final TridentModel tridentModel;

    public OrbitingDiscRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.itemModelResolver = context.getItemModelResolver();
        this.tridentModel = new TridentModel(context.bakeLayer(ModelLayers.TRIDENT));
        this.shadowRadius = 0.0F;
    }

    @Override
    public OrbitRenderState createRenderState() {
        return new OrbitRenderState();
    }

    @Override
    public void extractRenderState(OrbitingDiscEntity entity, OrbitRenderState state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        // ★ 飞行 / 疾跑 / 滑翔 / 游泳时「看起来跟不上」的根因不是跟随速度，
        //   而是环绕实体每 2 刻才同步一次，客户端插值比玩家本身慢约 1 刻。
        //   只在正常环绕态、飞盘（三叉戟不动）上把主人这一刻的位移补进渲染坐标：
        //   早半刻补得多、晚半刻补得少，整段插值期间都贴着玩家，停下时自动归零。
        if (!state.trident && entity.isIdleOrbiting()
                && entity.getOwner() instanceof net.minecraft.world.entity.player.Player owner) {
            double weight = Mth.clamp(1.0F - partialTick, 0.0F, 1.0F)
                    * FOLLOW_LAG_COMPENSATION_TICKS;
            state.x += (owner.getX() - owner.xOld) * weight;
            state.y += (owner.getY() - owner.yOld) * weight;
            state.z += (owner.getZ() - owner.zOld) * weight;
        }
        // ★ 主人隐身 / 旁观时服务端会把环绕体 setInvisible(true)。描边走的是另一条管线、
        //   本来就跟着 invisible 隐藏；但本渲染器的 submit() 没走原版那道 invisible 闸门，
        //   于是只剩描边消失、本体还杵在场上。这里把状态带进 render state，submit 里统一跳过。
        state.hidden = entity.isInvisible();
        ItemStack stack = entity.getStack();

        // 本体显示「这枚盘子自己」的材质：orbit_deployed 组件只是背包图标用的，渲染时摘掉。
        // 三叉戟例外 —— 环绕态用 3D 模型。
        if (!stack.isEmpty() && stack.getItem() != Items.TRIDENT && DiscOrbit.isDeployed(stack)) {
            stack = stack.copy();
            stack.remove(FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
        }

        this.itemModelResolver.updateForNonLiving(state.item, stack, ItemDisplayContext.NONE, entity);
        state.texture = spriteTexture(stack);
        state.spinTicks = entity.tickCount + partialTick;
        state.trident = stack.getItem() == Items.TRIDENT;
        state.hasItem = !stack.isEmpty();
        // 残影路径：插值加密 + 按真实长度裁短（飞盘 quad 与三叉戟模型共用这条历史轨迹）。
        state.ghosts = buildGhostPath(OrbitTrailClient.history(entity.getId()), state.x, state.y, state.z);
        state.ghostBox = state.item.getModelBoundingBox();
        // ★ 弹射物式朝向：叉尖顺着「实际位移方向」指。
        //
        //   不能用 entity.getDeltaMovement()：那是服务端算出来的值，
        //   客户端不会随实体同步更新（环绕体是 setPos 直接挪位置），
        //   拿到的经常是 0 或陈旧值 —— 于是朝向永远是待命姿态（杆朝前）。
        //   改用 xOld/yOld/zOld 做差：这是客户端插值用的真实位置差，一定准确。
        double padX = entity.getX() - entity.xOld;
        double padY = entity.getY() - entity.yOld;
        double padZ = entity.getZ() - entity.zOld;
        state.velocityX = padX;
        state.velocityY = padY;
        state.velocityZ = padZ;
        // ★★ 服务端同步的「叉尖应指方向」——权威来源，根治 xOld 差值在插值 / 回位时反向
        state.headingX = entity.getHeadingX();
        state.headingY = entity.getHeadingY();
        state.headingZ = entity.getHeadingZ();
        // 实体自身角度：冲刺时由 faceToward(target) 指向目标，渲染照抄原版公式
        state.entityXRot = entity.getXRot(partialTick);
        state.entityYRot = entity.getYRot(partialTick);
        state.lungeSequence = entity.getLungeSequence();
        state.contactFace = entity.getContactFace();
        state.aimHoldTicks = entity.getAimHoldTicks();
        // 主人速度：用当前位移差（与实体的 xOld 同口径）估水平速度
        if (entity.getOwner() instanceof net.minecraft.world.entity.player.Player owner) {
            state.ownerVelocityX = owner.getX() - owner.xOld;
            state.ownerVelocityZ = owner.getZ() - owner.zOld;
        } else {
            state.ownerVelocityX = 0.0D;
            state.ownerVelocityZ = 0.0D;
        }

        // 冲刺目标（保留：用于判断此刻是否处在冲刺阶段，影响缓动速度）
        LivingEntity lungeTarget = entity.getLungeTarget();
        if (lungeTarget != null && !lungeTarget.isRemoved() && lungeTarget.isAlive()) {
            state.lungeTargetX = Mth.lerp(partialTick, lungeTarget.xOld, lungeTarget.getX());
            state.lungeTargetY = Mth.lerp(partialTick, lungeTarget.yOld,
                    lungeTarget.getY() + lungeTarget.getBbHeight() * 0.5D);
            state.lungeTargetZ = Mth.lerp(partialTick, lungeTarget.zOld, lungeTarget.getZ());
            state.hasLungeTarget = true;
            state.dashing = entity.isTridentDashing();
        } else {
            state.hasLungeTarget = false;
            state.dashing = false;
        }

        // ★★ 三叉戟朝向 = 飞行方向（玩家要求）：叉头朝向 == 速度矢量方向 == 移动方向，
        //    三者始终同步。这里唯一要做的就是把「目标角度」平滑地追上叉头当前角度，
        //    转弯要灵动、不生硬。
        //
        //    实现要点：
        //    · 不再「冲刺全程锁定一个角度」—— 那会让叉头与实际飞行方向脱节，是生硬的根源；
        //    · 也不再逐帧硬翻 180° —— 用角度插值走最短弧，镜头前表现为平滑转过去；
        //    · 只有方向突变 (相邻两帧差 > 阈值) 才临时加快，避免叉头跟不上身体。
        if (state.trident) {
            float[] target = tridentTargetAnglesFromVelocity(state);
            float[] smoothed = TRIDENT_AIM_STATES.get(entity.getId());

            // 命中后的保持期：<b>冻结朝向</b>，不重算也不缓动（玩家要求「扎住 0.33 秒」）。
            if (state.aimHoldTicks > 0 && smoothed != null) {
                state.aimPitch = smoothed[0];
                state.aimYaw = smoothed[1];
                return;
            }

            if (smoothed == null) {
                // 第一次见到这个实体：直接落到目标，避免从 (0,0) 甩过来
                smoothed = target.clone();
            } else {
                // ★★ 按<b>最大角速度</b>转向（度/刻），不再用「每刻逼近固定比例」。
                //   这样无论角度差多大，每帧最多转这么多度，180° 也要十几帧转完 ——
                //   是一段连续可见的转动弧线，不再「一瞬间转完」，转向灵动有惯性。
                float maxDeg = state.hasLungeTarget
                        ? TRIDENT_TURN_DEG_PER_TICK : TRIDENT_TURN_DEG_PER_TICK_IDLE;
                smoothed[0] = turnToward(smoothed[0], target[0], maxDeg);
                smoothed[1] = turnToward(smoothed[1], target[1], maxDeg);
            }
            TRIDENT_AIM_STATES.put(entity.getId(), smoothed);
            state.aimPitch = smoothed[0];
            state.aimYaw = smoothed[1];
        }
    }

    /**
     * 三叉戟的目标角度 {@code [pitch, yaw]}（度）—— 由 <b>飞行速度方向</b> 决定。
     *
     * <p>玩家要求：像弹射物（箭 / 投出的三叉戟）那样，<b>叉头顺着速度方向</b>，
     * 而不是朝目标或朝视线。
     *
     * <p>速度太小（待命悬停、绕圈）时方向没有意义，退回「枪尖朝下」的基准姿态，
     * 免得模型原地抽搐。
     */
    /** 环绕时三叉戟与竖直方向的最大夹角（度）。玩家指定 23.5°。 */
    private static final float TRIDENT_TILT_MAX_DEGREES = 23.5F;

    /** 摆动一个来回用多少刻。 */
    private static final float TRIDENT_TILT_PERIOD_TICKS = 60.0F;

    /** 摆动时绕竖直轴的自转速度（度/刻），让倾角方向也缓慢变化。 */
    private static final float TRIDENT_TILT_YAW_SPEED = 0.6F;

    private static final double TRIDENT_MIN_SPEED = 0.015D;

    /**
     * 三叉戟模型的「尖」在哪个轴上（+1 = -Y 方向，-1 = +Y 方向）。
     *
     * <p>TridentModel.createLayer 的几何：spike 在 y∈[-4,0]、pole 在 y∈[2,27]，
     * 所以<b>理论上尖在 -Y</b>。但实机如果看到「杆先撞上去」，就说明渲染时的
     * 根变换把它翻了，把这里改成 -1 即可。
     */
    private static final double TRIDENT_SPIKE_AXIS = -1.0D;

    /**
     * 三叉戟环绕时的目标角度 {@code [pitch, yaw]}（度）。
     *
     * <p>玩家要求：<b>叉头朝上，与竖直方向的夹角在 0°~23.5° 之间摆动</b>。
     *
     * <p>模型轴向（TridentModel.createLayer）：叉头 spike 在 -Y、杆 pole 在 +Y。
     * 所以让叉头朝上 = 把 -Y 旋到 +Y = 绕水平轴翻 180°。
     *
     * <p>倾角 θ（与世界 Y 轴夹角）与 pitch 的关系：
     * 代码先 XP(pitch) 再 YP(yaw)，实际作用 Y(X(v))，枪尖 (0,-1,0) 变为
     * (0, -cos p, -sin p)。要它朝上（+Y），需要 -cos p = +1 ⇒ p = 180°。
     * 于是 <b>pitch = 180° - θ</b> 时，叉头会偏离竖直 θ 度。
     *
     * <p>摆动：θ 在 0°~23.5° 之间正弦往复，周期 {@link #TRIDENT_TILT_PERIOD_TICKS} 刻。
     */
    /** 把接触面编码还原成法线 {@code [x, y, z]}。 */
    private static double[] normalOf(byte face) {
        return switch (face) {
            case 0 -> new double[] { 1, 0, 0 };
            case 1 -> new double[] { -1, 0, 0 };
            case 2 -> new double[] { 0, 1, 0 };
            case 3 -> new double[] { 0, -1, 0 };
            case 4 -> new double[] { 0, 0, 1 };
            case 5 -> new double[] { 0, 0, -1 };
            default -> new double[] { 0, 1, 0 };
        };
    }

    /**
     * 三叉戟的目标角度 {@code [pitch, yaw]}（度）—— <b>完全由实体速度方向决定</b>。
     *
     * <p>玩家要求（配合示意图）：
     * <ul>
     *   <li><b>冲刺 / 飞行时</b>：模型的【杆尾 → 叉头】这条直线必须与
     *       <b>实体速度方向共线</b>。注意不是「指向目标」也不是「垂直接触面」——
     *       玩家原话：「攻击生物时它的朝向并不是朝向生物」。</li>
     *   <li><b>悬停在玩家身边</b>：
     *       玩家不动 ⇒ 叉头竖直向上；
     *       玩家移动 ⇒ 顺着玩家速度的<b>反方向</b>倾斜 0~23.5°，
     *       像一根被空气阻力拖住的杆子。</li>
     * </ul>
     *
     * <p>反解公式（叉尖 = 模型 -Y，旋转顺序 XP → YP 即 Y(X(v))）：
     * <pre>pitch = acos(-dir.y)，  yaw = atan2(-dir.x, -dir.z)</pre>
     * 这是「让叉尖指向 {@code dir}」的解。
     */
    private static float[] tridentTargetAnglesFromVelocity(OrbitRenderState state) {
        // ---------- 1. 攻击 / 冲刺中：实体速度方向 = 叉头方向 ----------
        //   玩家要求「移动方向、速度矢量、叉头朝向三者始终同步」。冲刺时实体在飞，
        //   叉头就指速度方向 —— 直线突刺、激流冲刺全部走这里。
        //   ★ 只在有目标（攻击中）时启用：待命环绕时实体也在动（轨道切线），
        //     若照此处理叉头会平躺着转圈，破坏玩家另定的「待命时竖直浮动」姿态。
        double vx = state.velocityX;
        double vy = state.velocityY;
        double vz = state.velocityZ;
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        // ★★ 第一优先：<b>服务端同步的 heading</b>（叉尖应指方向）。服务端每刻按真实
        //   飞行 / 待命姿态写入，客户端直接用它 —— 不再从 x-xOld 猜速度，
        //   从根源消除「杆子飞行方向与叉头朝向相反」的反向量。
        double headX = state.headingX;
        double headY = state.headingY;
        double headZ = state.headingZ;
        double hlen = Math.sqrt(headX * headX + headY * headY + headZ * headZ);
        if (hlen > 1.0E-4D) {
            return aimFromDirection(headX / hlen, headY / hlen, headZ / hlen);
        }

        // ---------- 兜底：heading 还没同步到（刚生成）时，退回旧算法 ----------
        if (state.hasLungeTarget && speed > TRIDENT_MIN_SPEED) {
            return aimFromDirection(vx / speed, vy / speed, vz / speed);
        }
        if (state.hasLungeTarget) {
            double dx = state.lungeTargetX - state.x;
            double dy = state.lungeTargetY - state.y;
            double dz = state.lungeTargetZ - state.z;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length > 1.0E-4D) {
                return aimFromDirection(dx / length, dy / length, dz / length);
            }
        }

        // ---------- 悬停 / 环绕：跟随玩家运动的「拖曳倾斜」 ----------
        // 玩家速度：用主人（若拿不到就用实体自身速度的水平分量）
        double px = state.ownerVelocityX;
        double pz = state.ownerVelocityZ;
        double ownerSide = Math.sqrt(px * px + pz * pz);

        if (ownerSide < 1.0E-4D) {
            // 玩家不动 ⇒ 竖直向上（叉头朝上）。用 180° 让 -Y 尖翻到 +Y。
            return new float[] { 180.0F, 0.0F };
        }

        // 有运动 ⇒ 杆子朝「运动的反方向」倾，角度随速度在 0~23.5° 之间。
        // 速度按 0.2 格/刻（约 4 m/s 跑动）达到最大倾角。
        double ratio = Math.min(1.0D, ownerSide / 0.2D);
        double tilt = TRIDENT_TILT_MAX_DEGREES * ratio;
        double rad = Math.toRadians(tilt);

        // 叉头「向上偏转」：竖直方向 + 反运动方向的水平偏移
        double hx = -px / ownerSide;
        double hz = -pz / ownerSide;
        double ax = hx * Math.sin(rad);
        double ay = Math.cos(rad);
        double az = hz * Math.sin(rad);
        return aimFromDirection(ax, ay, az);
    }

    /**
     * 让叉尖指向单位方向 {@code (dx, dy, dz)} 所需的 {@code [pitch, yaw]}。
     *
     * <p>反解（数值验证误差 0）：{@code pitch = acos(-dy)}、{@code yaw = atan2(-dx, -dz)}。
     */
    private static float[] aimFromDirection(double dx, double dy, double dz) {
        double cosPitch = Math.max(-1.0D, Math.min(1.0D, -dy));
        float pitch = (float) Math.toDegrees(Math.acos(cosPitch));
        double sinPitch = Math.sqrt(Math.max(0.0D, 1.0D - cosPitch * cosPitch));
        float yaw = 0.0F;
        if (sinPitch > 1.0E-6D) {
            yaw = (float) Math.toDegrees(Math.atan2(-dx / sinPitch, -dz / sinPitch));
        }
        return new float[] { pitch, yaw };
    }

    /**
     * 从 {@code from} 朝 {@code to} 转，走最短弧，<b>每步最多转 {@code maxDeg} 度</b>。
     *
     * <p>用角度差 clamp 而不是比例逼近：无论差 5° 还是 175°，单帧转角都有上限，
     * 转向因此是一段匀速、连贯、看得见的弧线，不会「一瞬间弹过去」。
     */
    private static float turnToward(float from, float to, float maxDeg) {
        float delta = Mth.wrapDegrees(to - from);
        delta = Mth.clamp(delta, -maxDeg, maxDeg);
        return Mth.wrapDegrees(from + delta);
    }

    @Override
    public void submit(OrbitRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector,
                       CameraRenderState camera) {
        // ★ 主人隐身 / 旁观时整枚（本体 + 残影 + 描边）都不画。
        //   放在最前面：连 super.submit / submitTrident / submitGhosts 都挡住。
        if (state.hidden) {
            return;
        }
        if (!state.hasItem) {
            super.submit(state, poseStack, submitNodeCollector, camera);
            return;
        }

        if (state.trident) {
            // ★ 不再调用 super.submit：ThrownItemRenderer 里它会再画一遍物品，
            //   导致三叉戟被画两次（且多一份落在半透明层，会被水盖住）。
            this.submitTrident(state, poseStack, submitNodeCollector);
            return;
        }

        float wobble = Mth.sin(state.spinTicks * 0.35F) * 7.0F;
        float spin = state.spinTicks * SPIN_DEGREES_PER_TICK;
        float scale = DISC_SCALE;
        double[] half = halfExtents(state.ghostBox);

        // 飞盘残影：每份 quad + D97AFE 描边 + 3 层 slab。
        this.submitGhosts(state, poseStack, submitNodeCollector, wobble, spin, scale, half);

        // ★ 飞盘本体只画一次物品贴图：之前用「放大纯白 quad 垫底」做轮廓，
        //   放大后露出来的其实是一整圈实心紫，且和本体采样口径不一致，
        //   玩家截图里表现为飞盘本体变成方块 / 贴图错乱，所以这里恢复原样。
        // 飞盘本体（outline 必须传 0，不然整张平面会被填成纯色）。
        poseStack.pushPose();
        poseStack.translate(0.0F, CENTER_LIFT, 0.0F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(wobble));
        poseStack.mulPose(Axis.YP.rotationDegrees(spin));
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
        poseStack.scale(scale, scale, scale);
        state.item.submit(poseStack, submitNodeCollector, state.lightCoords, OverlayTexture.NO_OVERLAY, 0);
        poseStack.popPose();
        // ★ 同上：去掉 super.submit，避免物品被重复绘制一次。
    }

    // ==================== 第一套拖尾：飞盘残影 quad ====================

    /**
     * 沿历史位置画半透明副本 —— 每份残影先 8 方向画 D97AFE sprite 膨胀一圈当描边，
     * 再叠 3 层（前/中/后）本体贴图做厚度。浓度走 t^GHOST_FADE_POWER，尾部平滑淡到 0。
     */
    private void submitGhosts(OrbitRenderState state, PoseStack poseStack, SubmitNodeCollector collector,
                              float wobble, float spin, float scale, double[] half) {
        List<Vec3> ghosts = state.ghosts;
        if (ghosts.isEmpty()) {
            return;
        }
        RenderType type = ghostType(state.texture);
        int count = ghosts.size();
        int color = OrbitTrailClient.ORBIT_OUTLINE_COLOR;
        float outlineR = ((color >> 16) & 0xFF) / 255.0F;
        float outlineG = ((color >> 8) & 0xFF) / 255.0F;
        float outlineB = (color & 0xFF) / 255.0F;

        for (int i = 0; i < count; i++) {
            float t = count <= 1 ? 1.0F : i / (float) (count - 1);
            float alpha = GHOST_ALPHA_NEWEST * (float) Math.pow(t, GHOST_FADE_POWER);
            if (alpha <= 0.02F) {
                continue;
            }
            float sizeFactor = GHOST_SCALE_OLDEST + (1.0F - GHOST_SCALE_OLDEST) * t;
            Vec3 position = ghosts.get(i);
            Vec3 offset = position.subtract(state.x, state.y, state.z);
            // ★ 玩家要求：残影不能盖过本体。环绕轨迹上下起伏时，历史点的 y 可能比
            //   当前实体高，半透明副本就压在本体上面。这里把 y 钳到不高于本体；
            //   x/z 保持原轨迹，残影仍沿轨道铺开，只是永远在本体下方 / 同高。
            if (offset.y > 0.0D) {
                offset = new Vec3(offset.x, 0.0D, offset.z);
            }

            // ★ 修闪烁：离本体太近的残影直接跳过。
            //   buildGhostPath 会把「当前点」也算进轨迹，于是最末一份和本体世界位置几乎重合；
            //   两者都是半透明、深度又接近，每帧谁在前取决于浮点误差 ⇒ 画面跳变。
            if (offset.lengthSqr() < GHOST_MIN_SEPARATION * GHOST_MIN_SEPARATION) {
                continue;
            }

            // ★ 描边 + 三层厚度都收敛在 {@link #submitGhostQuad} 里 ——
            //   和「末影盘碰撞点残影」共用同一份实现，两处长得一模一样。
            submitGhostQuad(poseStack, collector, type, offset, half, wobble, spin,
                    scale * sizeFactor, alpha, outlineR, outlineG, outlineB);
        }
    }

    /**
     * 画<b>一份</b>飞盘残影：一张稍大的紫色 quad 垫底当轮廓，再叠 3 层本体贴图做厚度。
     *
     * <p><b>跟随盘拖尾</b>（本类）与<b>末影盘碰撞点残影</b>（{@code DiscAfterimageRenderer}）
     * 共用这一份实现 —— 玩家明确要求「残影和跟随飞盘一样的残影」，共用同一个方法是最稳的保证。
     *
     * <p>为什么紫色轮廓不是「8 方向各画一张 sprite」：8 张叠起来会把整条残影涂成
     * 一大片实心紫（玩家截图里的错误贴图）；现在只有贴图 alpha 挖空的外缘会露出紫色，
     * 才是一圈真正的轮廓。
     *
     * @param offset 相对本体的世界偏移（{@link Vec3#ZERO} = 就在本体处）
     * @param half   飞盘 quad 的半宽 / 半高（取物品模型包围盒）
     * @param scale  这一份残影的缩放（1.0 = 和本体一样大）
     * @param alpha  这一份残影的不透明度（描边会再乘 {@link #GHOST_OUTLINE_ALPHA}）
     */
    public static void submitGhostQuad(PoseStack poseStack, SubmitNodeCollector collector, RenderType type,
                                       Vec3 offset, double[] half, float wobble, float spin, float scale,
                                       float alpha, float outlineR, float outlineG, float outlineB) {
        float outlineScale = scale * (1.0F + (float) (GHOST_OUTLINE_RADIUS * 2.0D));
        emitGhost(poseStack, collector, type, offset, wobble, spin, outlineScale,
                half, 0.0F, 0.0F, (float) -GHOST_SLAB_STEP - GHOST_SLAB_BIAS,
                outlineR, outlineG, outlineB, alpha * GHOST_OUTLINE_ALPHA);

        // 本体：沿法线叠 {@link #GHOST_SLAB_LAYERS} 层，做出厚度（贴图正常覆盖在紫底之上，露出外缘一圈）。
        //   ★ 修闪烁：整体再下压 GHOST_SLAB_BIAS，让所有层都<b>不与飞盘本体同高</b>，
        //     彻底避免 z-fighting（原来中间层 dz=0，正好和本体一个平面）。
        for (int layer = 0; layer < GHOST_SLAB_LAYERS; layer++) {
            float dz = (layer - (GHOST_SLAB_LAYERS - 1) * 0.5F) * (float) GHOST_SLAB_STEP
                    - GHOST_SLAB_BIAS;
            float layerAlpha = layer == GHOST_SLAB_LAYERS / 2 ? alpha : alpha * GHOST_SLAB_SIDE_ALPHA;
            emitGhost(poseStack, collector, type, offset, wobble, spin, scale,
                    half, 0.0F, 0.0F, dz, 1.0F, 1.0F, 1.0F, layerAlpha);
        }
    }

    /** 画一份飞盘残影 quad（同一个世界位置、不同小偏移）。 */
    private static void emitGhost(PoseStack poseStack, SubmitNodeCollector collector, RenderType type, Vec3 offset,
                           float wobble, float spin, float s, double[] half, float dx, float dy, float dz,
                           float r, float g, float b, float alpha) {
        poseStack.pushPose();
        poseStack.translate(offset.x, offset.y, offset.z);
        poseStack.translate(0.0F, CENTER_LIFT, 0.0F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(wobble));
        poseStack.mulPose(Axis.YP.rotationDegrees(spin));
        poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
        poseStack.translate(dx, dy, dz);
        poseStack.scale(s, s, s);
        final float fr = r, fg = g, fb = b, fa = alpha;
        collector.submitCustomGeometry(poseStack, type,
                (pose, buffer) -> emitQuad(buffer, pose, half[0], half[1], fr, fg, fb, fa));
        poseStack.popPose();
    }

    // ==================== 三叉戟：只保留紫色外轮廓 ====================

    /**
     * <b>三叉戟本体</b>（玩家认可的「昨天那版」：有本体、无拖尾、有紫色描边）。
     *
     * <p>只画一次 3D 模型本体，<b>不画沿轨迹的残影</b> —— 拖尾已经在 11-22 单独删掉，
     * 玩家连续两次截图反馈「残影全是白色实心」，明确要求「无拖尾」。
     * 描边由 {@code SupernovaWarhammerOutlineRenderer} 的剪影管线负责，不在这里画。
     *
     * <p>⚠️ 别再加残影循环：三叉戟只需要本体 + 外轮廓。
     */
    private void submitTrident(OrbitRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        float bob = Mth.sin(state.spinTicks * TRIDENT_BOB_SPEED) * TRIDENT_BOB_AMPLITUDE;

        // 叉尖 = (0,-1,0)。★ 旋转顺序必须是「先 YP 再 XP」(代码调用序)，
        //   因为 PoseStack 是右乘：mulPose(YP); mulPose(XP) ⇒ 实际矩阵 Rx·Ry，
        //   作用到向量上是 Ry 先转、Rx 后转 = Ry(Rx(tip))。
        //   而 aimFromDirection 的解算公式 (pitch=acos(-dy), yaw=atan2(-dx,-dz))
        //   正是按 Ry(Rx(tip)) 推的 —— 只有这个顺序，yaw 才会真正绕竖轴转动叉头。
        //
        //   ★★ 之前写成「先 XP 再 YP」⇒ 实际 Rx(Ry(tip))：tip 是竖直的 (0,-1,0)，
        //      先绕 Y 转对竖直向量无效，yaw 完全失效 ⇒ 叉头只能在 YZ 平面内摆动，
        //      表现就是「叉头始终朝北/南，不跟着飞行方向转」(玩家反馈的朝北 bug)。
        //      数学验证：目标 +X，Rx(Ry) 给出 (0,0,-1)；Ry(Rx) 给出 (1,0,0) ✓。
        // ★ 只画一次模型本体。之前额外用「放大纯白模型 + 紫色 tintedColor」垫底，
        //   但 tintedColor 会直接染满整枚模型，玩家截图里就是纯色三叉戟；已移除。
        poseStack.pushPose();
        poseStack.translate(0.0F, bob, 0.0F);
        poseStack.mulPose(Axis.YP.rotationDegrees(state.aimYaw));
        poseStack.mulPose(Axis.XP.rotationDegrees(state.aimPitch));
        // ★★ 严格照抄「正常版」jar 的调用，三处都不能动：
        //   1) 传 RenderType（TRIDENT_GHOST_TYPE）而不是 Identifier；
        //   2) tintedColor 必须传 <b>0</b> —— 传 0xFFFFFFFF 会把整枚模型染成纯白
        //      （玩家截图反馈的白色叠加，11-23 多轮换贴图 / 渲染类型都没修好的真凶）；
        //   3) 其余参数照抄。
        collector.submitModel(this.tridentModel, net.minecraft.util.Unit.INSTANCE, poseStack,
                TRIDENT_GHOST_TYPE, state.lightCoords, OverlayTexture.NO_OVERLAY, 0, null);
        poseStack.popPose();
    }

    // ==================== 公共辅助 ====================

    /** 把「每刻一个点」的历史轨迹加工成又密又短的一条残影路径（旧 → 新）。 */
    private static List<Vec3> buildGhostPath(List<Vec3> history, double x, double y, double z) {
        if (history.isEmpty()) {
            return List.of();
        }
        Vec3 current = new Vec3(x, y, z);
        List<Vec3> raw = new ArrayList<>(history.size() + 1);
        raw.addAll(history.subList(0, Math.max(0, history.size() - 1)));
        raw.add(current);

        List<Vec3> dense = new ArrayList<>(raw.size() * (GHOST_SUBSTEPS + 1));
        Vec3 previous = null;
        for (Vec3 point : raw) {
            if (previous == null) {
                dense.add(point);
                previous = point;
                continue;
            }
            double segment = previous.distanceTo(point);
            if (segment <= 0.015D) {
                continue;
            }
            for (int step = 1; step <= GHOST_SUBSTEPS; step++) {
                double f = step / (double) GHOST_SUBSTEPS;
                dense.add(previous.lerp(point, f));
            }
            previous = point;
        }

        int keepFrom = dense.size() - 1;
        double travelled = 0.0D;
        while (keepFrom > 0) {
            double gap = dense.get(keepFrom).distanceTo(dense.get(keepFrom - 1));
            if (travelled + gap > GHOST_TRAIL_LENGTH) {
                break;
            }
            travelled += gap;
            keepFrom--;
        }

        List<Vec3> path = new ArrayList<>(dense.subList(keepFrom, dense.size()));
        if (path.size() < 2) {
            return List.of();
        }
        path.remove(path.size() - 1);
        if (path.size() > GHOST_MAX_COUNT) {
            path = new ArrayList<>(path.subList(path.size() - GHOST_MAX_COUNT, path.size()));
        }
        return path;
    }

    /** 在局部 XY 平面写一个带 UV 的四边形（飞盘残影 quad，单面）。 */
    private static void emitQuad(VertexConsumer buffer, PoseStack.Pose pose, double hx, double hy,
                                 float r, float g, float b, float alpha) {
        float x0 = (float) -hx;
        float x1 = (float) hx;
        float y0 = (float) -hy;
        float y1 = (float) hy;
        vertex(buffer, pose, x0, y1, 0.0F, 0.0F, 0.0F, r, g, b, alpha);
        vertex(buffer, pose, x1, y1, 0.0F, 1.0F, 0.0F, r, g, b, alpha);
        vertex(buffer, pose, x1, y0, 0.0F, 1.0F, 1.0F, r, g, b, alpha);
        vertex(buffer, pose, x0, y0, 0.0F, 0.0F, 1.0F, r, g, b, alpha);
    }

    /** entity 管线要求的完整顶点属性（overlay / light / normal）。 */
    private static void vertex(VertexConsumer buffer, PoseStack.Pose pose, float x, float y, float z,
                               float u, float v, float r, float g, float b, float alpha) {
        buffer.addVertex(pose, x, y, z)
                .setColor(r, g, b, alpha)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT_LIGHT)
                .setNormal(pose, 0.0F, 0.0F, 1.0F);
    }

    /**
     * 飞盘残影渲染类型：自发光实体管线 + <b>写深度</b>。
     *
     * <p>原来用原版 {@code entityTranslucentEmissive}：它不写深度，之后画的半透明水面
     * 会整层盖住残影，玩家看到的就是「一到流体处残影就没了」。派生管线见
     * {@link SupernovaParticlePipelines#GHOST_TRAIL_FLUID}；这里只负责把每枚飞盘的
     * 贴图绑到 Sampler0。
     */
    public static RenderType ghostType(Identifier texture) {
        return GHOST_TYPES.computeIfAbsent(texture, key -> RenderType.create(
                "full_funny_ghost_trail_fluid",
                RenderSetup.builder(SupernovaParticlePipelines.GHOST_TRAIL_FLUID)
                        .withTexture("Sampler0", key)
                        .useOverlay()
                        .sortOnUpload()
                        .createRenderSetup()));
    }

    public static Identifier spriteTexture(ItemStack stack) {
        if (stack.isEmpty()) {
            return fallbackTexture();
        }
        if (stack.getItem() == Items.TRIDENT) {
            return TRIDENT_TEXTURE;
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        Identifier candidate = Identifier.fromNamespaceAndPath(id.getNamespace(),
                "textures/item/" + id.getPath() + ".png");
        return candidate.getNamespace().equals(FullFunnyMod.MODID) ? candidate : fallbackTexture();
    }

    private static Identifier fallbackTexture() {
        return Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/item/empty_disc.png");
    }

    public static double[] halfExtents(AABB box) {
        if (degenerate(box)) {
            return new double[] { 0.5D, 0.5D };
        }
        double hx = (box.maxX - box.minX) * 0.5D;
        double hy = (box.maxY - box.minY) * 0.5D;
        return new double[] { Math.max(hx, 0.05D), Math.max(hy, 0.05D) };
    }

    private static boolean degenerate(AABB box) {
        return box == null || box.getXsize() < 1.0E-4D || box.getYsize() < 1.0E-4D;
    }

    /** 渲染状态：物品模型、自转、残影轨迹、本体贴图。 */
    public static class OrbitRenderState extends ThrownItemRenderState {
        /** 主人隐身 / 旁观 ⇒ 整枚隐藏（本体 + 残影）。 */
        private boolean hidden;
        private float spinTicks;
        private boolean trident;
        private boolean hasItem;
        private Identifier texture = TRIDENT_TEXTURE;
        private List<Vec3> ghosts = List.of();
        private AABB ghostBox;
        /** 冲刺目标的世界坐标（模型据此朝向）。 */
        private double lungeTargetX;
        private double lungeTargetY;
        private double lungeTargetZ;
        private boolean hasLungeTarget;
        /** 是否处于三叉戟冲刺阶段（角度更大、更像「戳」）。 */
        private boolean dashing;
        /** 平滑后的当前俯仰角（度）。 */
        private float aimPitch;
        /** 平滑后的当前偏航角（度）。 */
        private float aimYaw;
        /** 实体当刻速度（保留：其它逻辑可能用到）。 */
        private double velocityX;
        private double velocityY;
        private double velocityZ;
        /** 服务端同步的「叉尖应指方向」（单位向量）——朝向的权威来源。 */
        private float headingX;
        private float headingY = 1.0F;
        private float headingZ;
        /** 实体自身的俯仰 / 偏航（原版投掷三叉戟就是读这两个值）。 */
        private float entityXRot;
        private float entityYRot;
        /** 冲刺序号（每次攻击递增），用于让渲染知道「这是新的一次」。 */
        private int lungeSequence;
        /** 接触面编码：0=+X 1=-X 2=+Y 3=-Y 4=+Z 5=-Z，-1=未定。 */
        private byte contactFace = -1;
        /** 朝向保持剩余刻数（> 0 时冻结朝向，玩家要求命中后停 0.33 秒）。 */
        private int aimHoldTicks;
        /** 主人当刻的水平速度（用于悬停时的「拖曳倾斜」）。 */
        private double ownerVelocityX;
        private double ownerVelocityZ;
    }
}
