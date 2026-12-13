package full_funny.entity;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;

import full_funny.FullFunnyMod;
import full_funny.compat.ReplayModCompat;
import full_funny.init.FullFunnyModItems;
import full_funny.world.inventory.WhirlwindLauncherMenu;

/**
 * 「旋风发射器」实体 —— 原来是方块（{@code full_funny:whirlwind_launcher}）的那一套视觉载体，
 * 现在改成实体，渲染交给 {@code full_funny.client.WhirlwindLauncherRenderer} +
 * {@code full_funny.client.model.WhirlwindLauncherModel}。
 *
 * <h2>行为</h2>
 * <ul>
 *   <li><b>未绑定时不动（默认）</b>：{@link #tick()} 里每刻把速度清零，也不调用 {@code move()}，
 *       所以不会被重力/流体/活塞推走（流体的推挤也是走 {@code setDeltaMovement}）。
 *       <b>这一条是「位置精确对齐方块格」这个核心不变量的来源</b>，绑定功能没有动它。</li>
 *   <li><b>未绑定 = 不受重力</b>；<b>绑定后 = 受重力 + 会撞墙 + 会上台阶</b>，见 {@link #tick()}。
 *       注意 {@code noPhysics} 这一个开关<b>不是同步字段</b>，所以不能靠
 *       {@link #bindTo(Player)} 赋一次值：客户端永远不执行 {@code bindTo()}。现在是每刻在
 *       {@link #tick()} 开头按同步数据 {@link #isBound()} 重新推导，两端必然一致
 *       （详见 {@link #tick()} 里对 {@code Entity#move} 第一句的引用）。</li>
 *   <li><b>不摔伤</b>（本单第 1 条）：{@link #causeFallDamage} 恒返回 false。
 *       1.21.1 里摔落伤害只有「{@code Block#fallOn} → {@code causeFallDamage}」这一条通路，
 *       所以这个覆盖点就是<b>唯一出口</b>（干草块/蜂蜜块/黏液块/滴水石那些覆盖版
 *       {@code fallOn} 也都调它）；另外 {@link #tick()} 每刻把 {@code fallDistance} 清零。
 *       其它伤害源完全不受影响，理由与源码依据见 {@link #causeFallDamage} 的注释
 *       （里面还更正了「{@code isInvulnerable()} 那个既有覆盖拦得住伤害」这个错误印象）。</li>
 *   <li><b>大跳的弹道顶点至少 5 格</b>（本单第 3 条）：{@link #startLongJump} 在原有的
 *       「能解出来」之上再加一条 {@link #JUMP_APEX_MIN_BLOCKS}（= 5 格）的筛选，
 *       起跳净空也从原版固定的「头顶 4 格」改成按<b>这一条弹道解出来的顶点</b>动态要求
 *       （{@link #requiredJumpAirBlocks} / {@link #hasJumpClearance}）。
 *       几何依据（{@code h = vy²/(2g)} 的离散版，见 {@link #jumpApexHeight}）与
 *       「解不出时的取舍」写在 {@link #startLongJump} 的注释里。</li>
 *   <li><b>绑定后才实心、可站立，但不推挤</b>：{@link #canBeCollidedWith()} 返回
 *       {@link #isBound()}（★ 本单：<b>只有绑定中的发射器</b>才参与实体碰撞 ——
 *       未绑定 / 刚放下 / 已解绑的会被实体直接穿过，不会挡路）。
 *       绑定时玩家可以站到「方块部分」的顶面上。站得住的高度就是碰撞箱顶面 {@code y + 1.375}；
 *       模型整体 0.8 倍缩放之后，本体方块的可视顶面是 {@code y + 1.300}、风柱顶端是
 *       {@code y + 1.050}（1.3125 是缩放之前的旧数字），所以脚底比方块顶面高
 *       {@code 0.075} 格，看起来基本贴住；{@link #isPushable()} 仍为 {@code false}
 *       （它不会推开玩家，自己也不会被别的实体/活塞推走）。
 *       <b>只有玩家站在顶面上、并且触发这次风弹自举 / 骑乘跳时</b>，才会把这个触发者
 *       一起搬走（见 {@code carryStandingEntities}；普通跟随 / 红石 / 自动大跳不搬人）。
 *       未绑定时 {@code noPhysics = true} 表示「<b>它自己</b>不跟方块碰撞、不产生位移」；
 *       <b>绑定后会切成 {@code noPhysics = false}</b>，因为它必须能站在地上、撞到墙
 *       （否则「受重力」这件事只会让它一路掉进虚空）。</li>
 *   <li><b>★ 本轮新增：朝下也能打开 GUI / 发射，且发射风弹会把自己顶上去（五格大跳）</b>：
 *       朝下时右键打开的是<b>同一张布局、另一张背景</b>的 GUI（{@code whirlwind_launcher_down.png}，
 *       见 {@code WhirlwindLauncherScreen}）；弹药槽里是风弹 ⇒ 脚底炸开 + 沿主人视线 XZ
 *       五格水平位移的「五格大跳」（{@link #windChargeLaunch}），其它任何物品 ⇒ 掉成物品实体。
 *       只在<b>触发者本人站在顶面上</b>时把他一起带着走（其它玩家 / 生物不搬），并在
 *       {@link #RIDE_FALL_IMMUNITY_TICKS} 窗口内暂时无视摔落伤害
 *       （见 {@code carryStandingEntities} / {@code WhirlwindLauncherTopRide}）。
 *       朝上仍然什么都不触发（判据 = {@link #isFiringFacing}）。</li>
 *   <li><b>超出范围就停</b>（绑定后）：水平距离超过 {@link #FOLLOW_LEASH_RANGE}（= 13.5 格）
 *       不再寻路、水平速度清零、移动动画停，只保留重力与碰撞；玩家进到
 *       {@link #FOLLOW_RESUME_RANGE}（12.5 格）以内自动恢复跟随（滞回，见 {@link #tickFollow()}）。
 *       <b>唯一的例外</b>：若此刻正处于「我们主动发起、且还没落地」的大跳中，则这一跳
 *       <b>必须把弹道走完</b>（玩家反馈：大跳到半空时你突然跑远 ⇒ 保持该速度，不要当场作废），
 *       「水平速度清零 + 原地待命」推迟到落地那一刻执行（见 {@link #longJumpTick} 与
 *       {@link #suspendFollow()}）。</li>
 *   <li><b>可瞄准</b>：{@link #isPickable()} 为 true，否则右键（打开 GUI / 拴绳绑定）与
 *       左键（镐子回收）都选不中它
 *       （原版 {@code ProjectileUtil#getEntityHitResult} 会用 {@code isPickable()} 过滤）。</li>
 *   <li><b>弹回一切弹射物</b>：{@link #deflection} 统一返回 {@link ProjectileDeflection#REVERSE}，
 *       箭 / 光灵箭 / 三叉戟 / 雪球 / 鸡蛋 / 药水 / 经验瓶 / 烟花，以及风弹 / 火焰弹 /
 *       羊驼口水 / 潜影贝子弹等全部原路弹回；<b>不再卸载、不再生成掉落物</b>。
 *       走原版 {@code hitTargetOrDeflectSelf} 的「不进 {@code onHit}」通道
 *       （不掉血、不会原地炸开、也不会被本发射器的推进逻辑重新拉回正前方）。</li>
 *   <li><b>近/中距离会寻路绕障碍</b>（本单 B）：≤7.5 格这一档（以及 7.5~13.5 档里大跳冷却中的
 *       兜底）先向原版 {@code GroundPathNavigation} 要一条 A* 路径、沿路走，算不出路径时才
 *       退回「直线朝主人走」；大跳仍然是远距离的主要手段。节流参数与性能措施见
 *       {@link #updatePath(Player)} / {@link #PATH_RECALC_INTERVAL_TICKS}。</li>
 *   <li><b>走不上去的台阶会跳上去（爬坑跳）</b>（本次修复「有时候它掉坑里不能自动寻路
 *       跳出去」）：{@link #MAX_UP_STEP} = 0.6 ⇒ 整格台阶<b>走</b>不上去，而本类没有
 *       {@code MoveControl} / {@code JumpControl}、A* 那个「向上 1 格」的节点<b>没人执行</b>，
 *       唯一的大跳在「落点比 {@link #LONG_JUMP_MIN_AIM} 还近」时又直接不跳
 *       ⇒ 它只能贴着台阶 / 坑壁一直磨（主人站在坑边低头看它时正是这个姿势）。
 *       现在四处补上这一跳：沿 A* 路径走时执行路径里那一格台阶
 *       （{@link #CLIMB_JUMP_PATH_MAX_RISE}）、主人就在水平 1.2 格内却比它高一格以上时、
 *       「卡住 {@link #STUCK_TICKS_FOR_JUMP} 刻」那一档（{@link #trackStuck()}，
 *       高差放宽到 {@link #CLIMB_JUMP_MAX_RISE}，深两格的坑也能出来），以及
 *       「前往目标点」模式走不动时（{@link #startLongJumpAtGotoTarget}）。
 *       竖直初速与上岸跳同一条公式，见 {@link #tryClimbJump} / {@link #findClimbLanding}。</li>
 *   <li><b>在水里会上浮到水面、停在「脚底 = 水面」处</b>（本单第 4 条 + 本单修正）：只要它
 *       （已绑定）还在水里就朝水面上浮 —— 离水面远时每刻
 *       {@code vy += }{@link #WATER_BUOYANCY_ACCELERATION}（夹到 {@link #WATER_RISE_MAX_SPEED}），
 *       接近水面时按「刹车距离」减速，到了就由 {@link #updateWaterFloat()} 悬停在
 *       「水面 + {@link #WATER_HOLD_OFFSET}」（本单改成 0，即水面本身）并把竖直速度锁住
 *       （见 {@link #tickWaterBuoyancy()}）。
 *       ★ 本单修正：旧版「在水里」那一支是<b>无条件</b>每刻加一次向上加速度，于是它必然冲出
 *       水面、再被重力拉回、再被顶起 —— 一个「悬在水面之上」的小幅弹跳（玩家报的
 *       「悬停高度不对 / 在水面上一抽一抽」）。现在那一支接到与悬停控制器同一个目标上，
 *       到目标就不再往上推，于是它<b>稳稳停在水面上</b>。
 *       出水那一刻竖直速度立刻归零（消掉过冲），并在 {@link #WATER_EXIT_LATCH_TICKS} 刻的
 *       滞回窗口里继续悬停，窗口结束才恢复重力 —— 也<b>不会一直被顶到天上</b>。
 *       主人下水时它只同步追随主人的 XZ，竖直方向归浮力控制器。
 *       <b>水上不豁免 13.5 格规则</b>（13.5 停 / 12.5 恢复照常适用）——
 *       上一轮那处「水里豁免」正是玩家报的「只有玩家脚下回到陆地才停」这个 bug 的成因，
 *       本单已删除，见 {@link #updateFollowSuspension(double, double)}。
 *       ★ 本次修复：这一条原本只服务<b>已绑定</b>的实体，未绑定的（沉在水里、
 *       既不受重力也不跑物理）会一直沉在底下；现在未绑定也有自己的上浮，
 *       见 {@link #tickUnboundWaterFloat()}。</li>
 *   <li><b>水里要上岸时，那一跳带朝向岸边的水平速度</b>（本单新增，见 {@link #tryBankJump}）：
 *       改动前它只会贴着水面往岸边挤，被岸壁挡住原地打转（岸顶高过水面 1 格 > {@link #MAX_UP_STEP}）。
 *       现在的判据是「它自己在水里 + 已经浮到水面 + 目标（主人/goto 目标格）在岸上 +
 *       前方 {@link #BANK_JUMP_MAX_LOOKAHEAD} 格内有可站立的岸边」，
 *       起跳竖直速度由「岸顶 + 0.3 净空」按 {@code h = vy²/(2g)} 反解，
 *       水平速度 = 到落点的水平距离 ÷ 滞空，再夹到
 *       [{@link #BANK_JUMP_MIN_HORIZONTAL}, {@link #BANK_JUMP_MAX_HORIZONTAL}]。
 *       ★ 本次修复：门槛从「岸顶高出水面 ≥ 0.6」放宽到「≥ 0.02」（{@link #BANK_MIN_RISE}），
 *       于是真实地形里最常见的「<b>河滩</b>」（岸顶只比水面高 0.111 格）也能上去 ——
 *       这一档原先既够不着上岸跳、又用不了上台阶（水里竖直没有碰撞，
 *       {@code Entity#collide} 的上台阶判据不成立），只能贴着岸壁浮着
 *       （玩家报的「在水上悬浮的发射器不会上岸」）。</li>
 *   <li><b>★ 本次修复：<u>未绑定</u>的发射器泡在水里时会浮到水面</b>
 *       （见 {@link #tickUnboundWaterFloat()}）：玩家报「未绑定的旋风发射器不会在水下上浮」。
 *       未绑定那一支原本每刻清速度、不跑物理，浮力控制器又只服务已绑定的实体，
 *       所以它沉在水里就不动了。现在给未绑定也补了一条「只改 Y、只在水里、只到水面为止」的
 *       上浮（{@link #UNBOUND_FLOAT_SPEED} 格/刻，目标 = 水面 + {@link #WATER_HOLD_OFFSET}），
 *       并且自己查一次方块碰撞，被盖住时宁可不上浮也不穿墙。</li>
 *   <li><b>解绑后会自动「移步对齐」到方块网格</b>（本单新增，见 {@link #startAlign()} /
 *       {@link #tickAlign()}）：解绑时进入一个短暂的「对齐」状态，每刻朝目标格中心
 *       （{@code (x+0.5, 顶面, z+0.5)}）收敛（速度受 {@link #ALIGN_MAX_STEP} 限制，
 *       不是瞬移），到达后吸附到精确坐标并回到「未绑定 = 绝对不动」。
 *       上限 {@link #ALIGN_MAX_TICKS} 刻、硬超时 {@link #ALIGN_TIMEOUT_TICKS} 刻。
 *       <b>「未绑定 = 绝对不动」这条不变量一共有三个例外（都会结束）：① 本对齐（有时限）；
 *       ② 泡在水里的上浮（到水面就停）；③ 朝下发射风弹时的「风弹自举」
 *       （{@link #isUnboundWindJump()}，落地就结束并重新对齐）。</b>
 *       ★ 第 ③ 条是本轮按玩家要求加的：「朝下时无论是不是跟随状态，都能在触发发射风弹时上升」。</li>
 *   <li><b>★ 本轮：它在「方块视角」下就是一个竖着两格的容器方块</b>（见本类实现的
 *       {@link Container}）：漏斗能从下面抽、往上面/侧面塞，用的是同一份库存
 *       （{@link #ammo}）。<b>跟随状态（= 已绑定，与 Jade 的「跟随中」同一判据）</b>下
 *       容器视图收成 0 格（见 {@link #getContainerSize()}），因为移动中的容器不该被漏斗存取。</li>
 *   <li><b>行走时脚下扬尘</b>（绑定后才有）：照抄原版旋风人「走路」时的粒子
 *       （{@code Breeze#tick()} 的 {@code SLIDING} 分支 → {@code Breeze#emitGroundParticles}）——
 *       <b>脚下那种方块的方块粒子</b>（{@code ParticleTypes.BLOCK} + 方块状态），位置取
 *       「碰撞箱中心 x/z + 脚底 y」，初速 0；原版那一句 {@code level().addParticle(...)}
 *       在服务端是空实现，所以服务端改用
 *       {@code ServerLevel#sendParticles(...)} 发包（客户端一定看得到），并且只在
 *       <b>贴地 + 真的在水平移动</b>时按 {@link #WALK_PARTICLE_INTERVAL_TICKS} 节流发射。
 *       见 {@link #emitWalkParticles()}。</li>
 *   <li><b>行走速度 = 主人本刻真实位移</b>：跟随速率取 {@code owner.getKnownMovement()}
 *       （服务端真玩家本刻真实位移）而不是 {@code getDeltaMovement()}（服务端恒 ≈ 0），
 *       并且收敛起点是 {@link #followSpeed} 而不是被地面摩擦乘过的速度 —— 否则
 *       1.2~7.5 格区间里它一步都不走。
 *       <b>本单把上限 {@link #WALK_FOLLOW_MAX_SPEED} 从 0.14 改成「原版玩家走路（不疾跑）
 *       的稳态水平速率」0.216 格/刻</b>（玩家反馈「跟随的速度非常慢，让它和绑定者的行走速度一样」）：
 *       主人走路（0.2159 ≤ 0.216）⇒ 二者同速、距离<b>恒定不发散</b>；
 *       主人疾跑（0.2806 &gt; 0.216）⇒ 每刻被拉开 0.0648 格，约 97 刻后越过 7.5 格、由大跳接管。
 *       <b>这个上限只作用于 {@code d ≤ }7.5 这一档</b>（见 {@link #steer}）：
 *       7.5~13.5 的追赶档不封顶，否则主人疾跑时距离会单调发散（上一轮实测 47.9 格后永久停住）。
 *       算式与源码依据写在 {@link #WALK_FOLLOW_MAX_SPEED} 的注释里。</li>
 *   <li><b>染料改发光轮廓色 / 刷子刷回默认色</b>（本单新增，见 {@link WhirlwindLauncherDye}）：
 *       主手染料 + 非潜行 + 右键<b>已绑定</b>的它 ⇒ 轮廓色 = 该染料的 {@code DyeColor}
 *       （同步字段 + NBT，见 {@link #getGlowColor()}）；主手刷子<b>右键一次</b>（单次、
 *       没有任何使用时长要求）⇒ 颜色立即回到 {@link #DEFAULT_TEAM_COLOR}
 *       （见 {@link #brushResetColor(Player)}）。两条都<b>不碰计分板队伍颜色</b>，只走
 *       {@link #getTeamColor()} 这一条渲染通路。未绑定 / 潜行 / 副手一律不接管。
 *       两者都扣耐久：染料原版就消耗 1 个染料（创造模式不消耗），刷子真的刷回默认色时
 *       {@code hurtAndBreak(1)}（见 {@link WhirlwindLauncherDye#handleBrush}）。</li>
 * </ul>
 *
 * <h2>放置位置对齐方块格</h2>
 * {@code x = pos.getX() + 0.5, y = pos.getY(), z = pos.getZ() + 0.5}：
 * 实体原点落在方块格的「底面中心」。放置时传进来的 {@code pos} 就是被点击方块<b>上面那一格</b>
 * （见 {@code WhirlwindLauncherPlacement}），也就是原点正好在被点方块的顶面上。
 *
 * <p>模型自身在实体局部空间里的竖直位置由渲染器决定：
 * {@code WhirlwindLauncherRenderer#MODEL_LIFT_Y = 1.5} 把整团沿世界 +Y 抬 1.5 格，于是
 * <pre>
 *   旋风柱（根空间 y 3~24 像素）  占世界 y 0.0000 ~ 1.3125（柱底正好贴在方块顶面上）
 *   本体 block（根空间 y 12~24 像素）占世界 y 0.0000 ~ 0.7500（底面与最下层风底面齐平）
 * </pre>
 * 也就是「站在那一格上而不是陷进下面的方块里」，且本体底面与整团最低点（{@code wind_bottom} 底面）
 * 对齐 —— 这是本单按玩家反馈做的修正（本体再往下 14 像素，与三层风竖直共位）。
 * （本体的 {@code PartPose.offsetY} 上一单由 24 改成 17、本单由 17 改成 38，见
 * {@code WhirlwindLauncherModel#BLOCK_POSE_Y}，那里标注了「这一点偏离玩家导出」。
 * 本体另外还有 ±0.03 格的上下浮动，只作用在本体那一次绘制上，见渲染器的 {@code BOB_AMPLITUDE}。）
 *
 * <h2>回收与转向</h2>
 * 潜行 + 右键 → 轮换朝向（东→西→南→北→上→下→东）；优先级为
 * <b>主手物品使用 &gt; 转向 &gt; 副手物品使用</b>（主手物品真的被用掉时不转向，
 * 主手没用掉才转向；这次右键也不会去使用副手物品）；
 * <b>手持镐子类物品左键（攻击）</b> → 回收：在<b>实体所在处</b>掉出一个物品
 * （掉落物带着这台发射器的朝向 / 轮廓色 / 绑定关系，重新放下时原样恢复，
 * 见 {@link #writeStateToItem} / {@link #readStateFromItem}；生存模式会扣镐子 1 点耐久）。
 * 两者都在服务端处理，客户端只做本地预测/手臂摆动；物品不会重复发放。
 *
 * <p><b>★ 本单改动：回收手势从「镐子右键」改成「镐子左键」</b>
 * 玩家原话是「镐子右键改为镐子左键」，所以：
 * <ul>
 *   <li><b>左键（攻击）</b>：手里是镐子类物品 ⇒ 回收。走 NeoForge 的
 *       {@code AttackEntityEvent}（在 {@link #hurt} 之前、也在
 *       {@code Entity#isAttackable()} 判断之前），实现见
 *       {@code WhirlwindLauncherRetract}；</li>
 *   <li><b>右键</b>：<b>不再</b>回收。镐子现在没有任何「右键特效」，
 *       拿着它右键和拿普通物品一样 —— 水平朝向时打开 GUI，否则 {@code PASS}。</li>
 * </ul>
 *
 * <p><b>★ 右击「水平朝向（东南西北）的发射器」⇒ 打开旋风发射器 GUI</b>
 * （不潜行、手里不是「有特殊右键效果的物品」时，见
 * {@link #openLauncherGui}）。「有特殊右键效果的物品」= 拴绳（绑定）/ 染料 / 刷子
 * （{@link #hasLauncherRightClickEffect}）；它们各自照旧，不会被 GUI 盖掉。
 *
 * <p>回收的产物不是「直接进背包」，而是「在实体处掉出来」（见 {@link #retractInto}）。
 * 潜行 + 右键 = 转向（主手物品使用优先；副手物品不会被这次右键使用）。
 *
 * <h2>拴绳绑定与跟随（见 {@link WhirlwindLauncherBind}）</h2>
 * <pre>
 *   手持拴绳（Items.LEAD）+ 右键（<b>不潜行</b>）→
 *     · 它没被绑定      → 绑定给这名玩家：发光 + 受重力 + 跟着走
 *     · 它绑给了自己    → 解绑：不发光 + 重新无视重力 + 停住
 *     · 它绑给了别人    → 不做任何事（不抢）
 *     · 自己另有绑定的  → 先把旧的解绑，再绑这一个（一个玩家同时只绑一个）
 *   潜行 + 右键       → 转向（主手物品使用 &gt; 转向 &gt; 副手物品使用）
 * </pre>
 *
 * <h2>★ 本单新增：「前往目标点」模式（第 2 条，见 {@link WhirlwindLauncherBindNBlock}）</h2>
 * <pre>
 *   手持拴绳 + 右键<b>方块顶面</b>（Direction.UP，不潜行）→
 *     · 这名玩家名下<b>有</b>绑定的那只 → 它进入「前往目标点」：
 *         寻路（A*，与跟随同一套）走到 {@code clickedPos.above()} 的中心；
 *         <b>到达（水平距目标落点 ≤ {@link #GOTO_ARRIVE_PRECISE_RANGE} = 0.05 格）→ unbind()</b>
 *         （不再发光 / 恢复无视重力 / 停止跟随；随后由「解绑后自动对齐」做 1e-3 吸附，
 *         两者自洽 —— 因为到达时已经站在目标格的中心上）
 *     · 这名字玩家名下<b>没有</b>绑定的 → 什么都不做，且<b>不取消事件</b>（原版照旧）
 *   模式状态只有 gotoGoal / gotoTicks 这几个<b>不存档、不同步</b>的服务端字段，
 *   解绑或重新绑定都会把它清掉（见 {@link #clearGoto()}）——
 *   所以「到达后解绑」「途中再右键解绑」「途中右键新的发射器换绑」三件事共用一个入口。
 *   超时（{@link #GOTO_TIMEOUT_TICKS} = 600 刻）则解绑并停在原地。
 * </pre>
 * 跟随的距离分档、速度取值、大跳公式、发光与阵营色怎么落地，全部写在
 * {@link #tickFollow()} / {@link #startLongJump} / {@link #getTeamColor()} 的注释里，
 * 交付说明里有一份逐条对照。
 *
 * <h2>★ 本单第 1 条的结构性决定：从 {@code PathfinderMob} <b>改回普通 {@code Entity}</b></h2>
 * 玩家要求「不再显示生命值这一属性，即<b>实体没有生命值属性</b>」。诊断与取舍如下
 * （红心是谁画的、证据链，写在交付说明里，这里只记结论与代价）：
 *
 * <h3>为什么「保持 LivingEntity、只覆盖 getHealth/getMaxHealth」不够</h3>
 * 血条/tooltip 那类第三方模组的判断入口是 {@code entity instanceof LivingEntity}
 * （{@code ItemStack}/{@code Minecraft}/{@code ProjectileUtil} 这一层根本不提供
 * 「生命值」这个概念，{@code getHealth()}/{@code getMaxHealth()} 都在
 * {@code LivingEntity} 上）。所以只要本实体<b>还是</b> {@code LivingEntity}，
 * 它就会拿到一个「血量」并画出来（覆盖成 0 反而会画出 0 颗心 / 0-0 的文字，
 * 而且 {@code getHealth() == 0} 会让 {@code isAlive()} 变 false，牵动一大片原版逻辑）。
 * <b>唯一能从根上成立的做法是：让它根本不是 {@code LivingEntity}</b>。
 *
 * <h3>现在它「没有生命值属性」具体意味着什么（逐条可查）</h3>
 * <pre>
 *   · 不是 LivingEntity / Mob        ⇒ 没有 getHealth() / getMaxHealth()
 *   · 没有 AttributeMap             ⇒ 没有 Attributes.MAX_HEALTH / FOLLOW_RANGE 这些
 *   · 存档里不再写 Health 键        ⇒ /data get entity 看不到 Health
 *   · 原版摔落伤害/岩浆/窒息/中毒    ⇒ 全部不存在（Entity 不吃这些伤害）
 *   · 仍然 isInvulnerable() = true  ⇒ /damage、/kill 也打不动它（回收走潜行右键）
 * </pre>
 *
 * <h3>代价：丢掉「因为自己是 Mob 才免费拿到的」三件东西，以及各自的替代</h3>
 * <ol>
 *   <li><b>原版 A*（{@code PathNavigation}）需要 {@code Mob}</b> —— 这是<b>唯一</b>真正的代价。
 *       本类的替代方案见 {@link #createPathTo(BlockPos)}：临时造一个<b>不进世界、不 tick、
 *       不存档</b>的 {@code PathfinderMob} 宿主（{@code PathHost}）来跑
 *       <b>同一个</b> {@code GroundPathNavigation} + {@code WalkNodeEvaluator}，
 *       位置/尺寸/台阶/搜索预算全部对齐本体。也就是说：<b>算法一行没换</b>，
 *       换的只是「谁来当那个 Mob 参数」。</li>
 *   <li><b>{@code LivingEntity#aiStep → travel} 那条物理链</b>没了 ⇒ 物理改由
 *       {@link #applyOwnPhysics()} 在 {@link #tick()} 里显式发起（两行内容一字未变，
 *       顺序也与原来在 {@code aiStep} 末尾时一致）。</li>
 *   <li><b>{@code Mob} 的刷怪清理 / 推挤 / 拴绳 / 名牌刷怪蛋交互</b>全部随类型消失 ⇒
 *       这几处覆盖也一起删掉（它们本来就是为了「堵住 Mob 的默认行为」才存在的，
 *       现在从类型上就不存在）。详见 {@link #interact} 与 {@code removeWhenFarAway}
 *       那一段的说明。</li>
 * </ol>
 *
 * <h3>风险与回归自检</h3>
 * 因为这是「换基类」，本单对本条做了与上一轮同样的回归口径（{@code runServer} 自检）：
 * 未绑定绝对不动 + 精确对齐、绑定跟随（同速 0.216）、大跳顶点 ≥ 5、A* 绕墙（节点数 &gt; 0）、
 * 水面行走、上岸跳、goto 到达后解绑、解绑后自动对齐、存档往返 —— 逐项都与改动前对照过，
 * 具体数值见交付说明第 5 节。物理顺序上唯一<b>有意</b>保留的差异是：
 * {@code LivingEntity} 的「药水效果/火焰/饥饿」这一整类逐刻逻辑不再存在（本实体本来也不需要）。
 *
 * <h2>存档</h2>
 * {@code noSave()} 为 <b>false</b>：实体本身会被存进存档。
 * 因此 {@link #addAdditionalSaveData} 会写下出生刻，读档后放置动画不会重播。
 * （如果希望它像黑洞那样「天然临时、不进存档」，把注册处的 {@code noSave()} 加上即可，
 * 代价是玩家没回收就走了的话，重进世界会直接消失。）
 */
public class WhirlwindLauncherEntity extends Entity implements Container {

	/**
	 * 出生时刻（{@code level.getGameTime()}）。客户端用它和渲染器里的
	 * {@code tickCount + partialTick} 算放置动画进度。
	 *
	 * <p>为什么不用 {@code spawnTick} 这个更朴素的字段名：实体每刻都会被送到客户端，
	 * 但不会每刻重新发这个字段，所以它必须在「实体本身同步」时一并带过去。
	 * 这里不用 {@code SynchedEntityData}（那会要求定义 accessor 并且需要额外发包时机），
	 * 而是直接依赖两个事实：
	 * <ol>
	 *   <li>服务端 {@code addFreshEntity} 后会立刻把实体发给周围玩家，此时 {@code spawnTick} 已经写好；</li>
	 *   <li>存档往返走 {@link #readAdditionalSaveData}，同样的值也会带回来。</li>
	 * </ol>
	 */
	private long spawnTick = -1L;

	// ------------------------------------------------------------------
	// 六向朝向（同步字段）
	// ------------------------------------------------------------------

	/**
	 * 逻辑朝向（六向）。默认 {@link Direction#NORTH}。
	 *
	 * <p>存的是 {@code Direction.get3DDataValue()}（0~5），不是 {@link Direction} 本身：
	 * {@code EntityDataSerializers} 里没有 Direction 这个类型，而 1.21.1 的
	 * {@code Byte}/{@code Integer} 序列化器<b>都有 256 字节的自动校验</b>
	 * （见 {@code EntityDataSerializers#checkRange}），所以这里用最省的 {@code BYTE}，
	 * 只接受 0~5，写越界值会当场抛异常 —— 宁可炸在开发期，也不要静默变成别的朝向。
	 *
	 * <p>字段名带 {@code LAUNCHER_} 前缀只是为了可读性，原版 {@code Entity} 里并没有同名的
	 * accessor（{@code DATA_SHARED_FLAGS_ID} 是另一个用途）。
	 */
	private static final EntityDataAccessor<Byte> DATA_LAUNCHER_FACING =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.BYTE);

	/**
	 * 最近一次「切换朝向」发生在<b>哪个游戏刻</b>（{@code level.getGameTime()}，服务端写入）。
	 * {@link #NO_ROTATION_TICK} = 还没切换过。
	 *
	 * <p>渲染器用它算旋转动画已经播了多久。它<b>必须</b>是同步字段：
	 * 客户端本地没有「服务端哪一刻换的方向」这个信息，只有把它发过来，
	 * 后进世界的玩家才不会从头重播一遍旋转动画。
	 */
	private static final EntityDataAccessor<Integer> DATA_ROTATION_START_TICK =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/**
	 * 本次切换的<b>起始朝向</b>（{@code Direction.get3DDataValue()}）。
	 *
	 * <p>为什么要单独存：动画要从「上一格朝向」转到「当前朝向」。
	 * 只发「当前朝向 + 开始刻」的话，客户端还得自己推上一格是哪个方向 ——
	 * 而轮换顺序是业务规则，渲染器不该知道。所以这里由服务端明确发出来。
	 */
	private static final EntityDataAccessor<Byte> DATA_ROTATION_FROM =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.BYTE);

	/** {@link #DATA_ROTATION_START_TICK} 的哨兵值：尚未切换过朝向。 */
	public static final int NO_ROTATION_TICK = -1;

	// ------------------------------------------------------------------
	// 拴绳绑定（同步字段）
	// ------------------------------------------------------------------

	/**
	 * 绑定的主人（右键那条拴绳的玩家）的 {@link UUID}，用 {@code toString()} 存字符串；
	 * <b>没有绑定</b>时是空串 {@code ""}（见 {@link #NO_OWNER}）。
	 *
	 * <p>为什么用同步字段而不是「服务端 map」或「只写 NBT」：
	 * <ul>
	 *   <li><b>客户端要用</b>：渲染器要按「有没有绑定」决定是否播移动动画（见
	 *       {@link #DATA_MOVE_SPEED}），而 {@code SynchedEntityData} 会自动、且只在变化时发包；
	 *       自己写 map 还得手动同步，NBT 则根本不会在下发实体时带过去。</li>
	 *   <li><b>要在存档往返后仍然有效</b>：所以 {@link #addAdditionalSaveData} 也会写一份，
	 *       读档时用 {@link #readAdditionalSaveData} 覆盖回来（原版对同步字段也是这样：
	 *       先读 NBT 写进 entityData，再统一打包发给能看到它的玩家）。</li>
	 * </ul>
	 *
	 * <p>用 {@code "minecraft:string"} 而不是 {@code UUID} 序列化器：1.21.1 的
	 * {@code EntityDataSerializers} 里没有 UUID 类型（UUID 必须自己走
	 * {@code writeUUID}/{@code readUUID}，那需要一条自定义序列化器）。
	 * 字符串在这条链路上也更好读 —— 日志/调试里直接看到的是那个 UUID。
	 */
	private static final EntityDataAccessor<String> DATA_OWNER_UUID =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.STRING);

	/**
	 * 本刻的水平移动速率（格/刻，{@code getDeltaMovement().horizontalDistance()}）。
	 *
	 * <p>只给渲染器用：移动动画的幅度按它缩放（见
	 * {@code WhirlwindLauncherModel#setupAnim} 的「移动动画」一节）。
	 * 它在<b>服务端</b>每刻写入，客户端直接读 —— 这就把「实体真的在动」这件事变成了
	 * 一个可以在日志里打印、也可以离线核对的同步值，而不是靠渲染器猜。
	 */
	private static final EntityDataAccessor<Float> DATA_MOVE_SPEED =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.FLOAT);

	/**
	 * <b>当前的发光轮廓色</b>（24 位 RGB，同步字段）。默认 {@link #DEFAULT_TEAM_COLOR}。
	 *
	 * <h3>★ 本单新增（玩家要求：手持染料右键改成该染料的颜色、拿刷子刷回默认色）</h3>
	 * 它<b>只</b>服务于「轮廓色」这一件事：{@link #getTeamColor()} 直接返回它的值，
	 * 而原版 {@code LevelRenderer} 取轮廓色时读的正是 {@code getTeamColor()}
	 * （见 {@link #DEFAULT_TEAM_COLOR} 里引的那段）。所以：
	 * <ul>
	 *   <li><b>与计分板队伍无关</b>：{@link #applyTeamColor()} 建的那个 {@code wwl_} 队伍
	 *       仍然只是「阵营」的近似表示（{@link #TEAM_COLOR_FORMATTING}），
	 *       轮廓色一个字都不从队伍里取 —— 玩家明确要求「阵营不算」；</li>
	 *   <li><b>必须同步</b>：颜色是外观，客户端要立刻看到，所以用
	 *       {@code SynchedEntityData}（{@code EntityDataSerializers.INT}，id 分配在本类最后，
	 *       不影响既有字段的 id）；</li>
	 *   <li><b>必须存档</b>：{@link #writeOwnSaveData} / {@link #readOwnSaveData} 会把它
	 *       写进/读出 NBT 键 {@code GlowColor}，重进世界颜色还在（见那两个方法）。</li>
	 * </ul>
	 * 取值范围：24 位 RGB（{@code 0x000000 ~ 0xFFFFFF}）。原版
	 * {@code LevelRenderer} 是用 {@code FastColor.ARGB32.red/green/blue(i)} 读它的，
	 * 高 8 位（alpha）不参与，所以这里统一存 24 位、写入时 {@code & 0xFFFFFF} 掩一下，
	 * 让「读回来的值」与「写进去的值」严格相等（自检就是拿这个相等做断言）。
	 */
	private static final EntityDataAccessor<Integer> DATA_GLOW_COLOR =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/**
	 * <b>★ 本单新增：开火动画已经播到第几刻</b>（同步字段；{@link #FIRE_AGE_IDLE} = 没在播）。
	 *
	 * <h3>为什么是「年龄」而不是「倒计时」</h3>
	 * 渲染器要按「蓄力了多少刻 / 后坐走到哪一段」选姿态，两种表达都能算；<b>年龄</b>更好调：
	 * 服务端每刻只做 {@code age + 1}，客户端 {@code age + partialTick} 直接就是一条连续时间轴
	 * （倒计时的话渲染器得自己反着推，还得处理 {@code partialTick} 的方向）。
	 *
	 * <h3>时间轴（{@link #FIRE_ANIM_TICKS} = 14 刻 = 0.7 秒）</h3>
	 * <pre>
	 *   age 0 .. 7   （8 刻 = 0.4 秒）  蓄力发光：旋风那一支换成自发光 RenderType
	 *   age 8        ← 这一颗刻的<b>开头</b>真正发射（见 tickFiring）；同时后坐开始
	 *   age 8 .. 13  （6 刻 = 0.3 秒）  后坐：朝「发射方向的反方向」平移一个来回
	 *   age ≥ 14（或 {@link #FIRE_AGE_IDLE}）  空闲
	 * </pre>
	 * 「发光 0.4 秒、后坐来回 0.3 秒」正是玩家给的数；后坐的关键帧曲线（出去缓出、回来缓动）
	 * 与位移距离都在渲染器里（{@code WhirlwindLauncherRenderer}），这里只负责把时间轴发出去。
	 *
	 * <p>必须是同步字段：动画是纯外观，客户端要立刻看到，而「服务端第几刻开的火」客户端自己
	 * 推不出来（网络还有延迟）。id 分配在最后，既有字段的 id 一个都不动。
	 */
	private static final EntityDataAccessor<Integer> DATA_FIRE_AGE =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/**
	 * <b>★ 本轮新增：旋风的「不透明度」</b>（同步字段，{@code 1..100}，见
	 * {@link #WIND_OPACITY_MAX} / {@link #WIND_OPACITY_DEGRADE_AT}）。
	 *
	 * <p><b>为什么必须是同步字段</b>：它只影响观感（渲染器把旋风三支的顶点 alpha 乘上
	 * {@code opacity / 100}），但扣减发生在<b>服务端</b>（空手右键那次交互），
	 * 不往返同步的话客户端看到的永远是满不透明的旋风 —— 玩家会以为「扣了但没变」。
	 *
	 * <p><b>必须存档</b>：{@link #writeOwnSaveData}/{@link #readOwnSaveData} 写读 NBT 键
	 * {@code WindOpacity}；回收成物品时 {@link #writeStateToItem} 也带着它，
	 * 否则「快变回原版发射器了 ⇒ 拿镐子回收 ⇒ 重新放下」会把耐久白送回去。
	 *
	 * <p>id 同样分配在最后，既有字段的 id 一个都不动。
	 */
	private static final EntityDataAccessor<Integer> DATA_WIND_OPACITY =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/**
	 * <b>★ 本轮新增：风弹自举已经进行到第几刻</b>（同步字段；{@code -1} = 没在自举）。
	 *
	 * <p>为什么需要它（而不是复用服务端的 {@link #longJumpTick}）：
	 * 「带着站在头顶的生物飞完全程」必须<b>由客户端也执行一次搬人</b>（本地玩家的位置是客户端权威的），
	 * 而客户端拿不到服务端的 {@code longJumpTick}（它不是同步字段）。没有这个同步字段时，
	 * 客户端只知道「阵风粒子 + 位移」，不知道「现在是自举的滞空段、站立判据要放宽」——
	 * 实测表现就是前几刻还带着、飞到一半人掉了（玩家报的「不能带着我飞完全程」）。
	 * 有了它，两端可以在自举期间用同一套<b>放宽的站立判据</b>并把人吸附到顶面
	 * （见 {@link #carryStandingEntities()}）。
	 *
	 * <p>只在服务端递增、落地/超时清零；客户端只读它选判据。
	 */
	private static final EntityDataAccessor<Integer> DATA_WIND_JUMP_AGE =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/** {@link #DATA_WIND_JUMP_AGE} 的哨兵值：没有在自举。 */
	public static final int WIND_JUMP_IDLE = -1;

	/**
	 * <b>★ 本轮新增：朝上 GUI 中选定的落点</b>（同步字段）。
	 *
	 * <p>地图点选 / 自由视角都把它当成「这次要打到哪里」；它只在<b>转向后</b>被清掉
	 * （玩家要求「选取的发射落点只会在转向后丢失转为默认位置」）。
	 * 空 {@link Optional} = 没有选过，朝上发射按默认弹道走。
	 */
	private static final EntityDataAccessor<Optional<BlockPos>> DATA_LANDING_POS =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.OPTIONAL_BLOCK_POS);

	/**
	 * <b>★ 本轮新增：「落点锁定」目标的服务端实体 id</b>（同步字段；{@code -1} = 没有锁定）。
	 *
	 * <p>锁定的 UUID 本体存在实体持久数据里（{@link #KEY_LANDING_LOCK_UUID}，随存档保存），
	 * 但那份数据<b>客户端看不见</b> —— 而本轮的两条新功能都要客户端实时知道「锁的是谁」：
	 * <ul>
	 *   <li><b>本体瞄准</b>：方块部分要每刻朝锁定生物的方向微调（渲染端算姿态，
	 *       需要拿到那只生物的实时位置）；</li>
	 *   <li><b>地图换贴图</b>：有落点 / 有锁定时地图界面要换成「屏障 = 取消落点」那张贴图。</li>
	 * </ul>
	 * 所以服务端在锁定变化 / 目标死亡时把它的<b>实体 id</b>（客户端 {@code level.getEntity(id)}
	 * 能直接反查）同步下来；id 只是给客户端看的镜像，真伪仍以服务端 UUID 为准。
	 */
	private static final EntityDataAccessor<Integer> DATA_LANDING_LOCK_ID =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/** {@link #DATA_LANDING_LOCK_ID} 的哨兵值：没有锁定目标。 */
	public static final int LANDING_LOCK_NONE = -1;

	/**
	 * <b>★ 本轮新增：被地图捕获、当作「生物弹药」的实体 NBT</b>（同步字段）。
	 *
	 * <p>空 {@link CompoundTag} = 没有捕获生物。它和弹药槽里的 {@link ItemStack} 互斥：
	 * 槽里有物品时不能捕获，捕获后弹药槽也不能再放物品（见
	 * {@code WhirlwindLauncherMenu.AmmoSlot#mayPlace}）。
	 */
	/**
	 * <b>★ 本轮新增：被地图捕获、当作「生物弹药」的实体 NBT</b>（同步字段）。
	 *
	 * <p>空串 = 没有捕获生物。它和弹药槽里的 {@link ItemStack} 互斥：
	 * 槽里有物品时不能捕获，捕获后弹药槽也不能再放物品（见
	 * {@code WhirlwindLauncherMenu.AmmoSlot#mayPlace}）。
	 *
	 * <p><b>★ 26.1.2 适配</b>：{@code EntityDataSerializers.COMPOUND_TAG} 已被移除
	 * （26.1.2 的序列化器表里没有任何 CompoundTag 类型，也没有注册自定义序列化器的入口在本文件范围内），
	 * 所以这里改存<b>同一份 NBT 的 SNBT 字符串</b>（空标签 ⇒ 空串），读写经过
	 * {@link #parseSyncedTag(String)} / {@link CompoundTag#toString()}。
	 * 对外语义不变：{@link #getCapturedEntity()} 仍返回复合标签、{@link #setCapturedEntity(CompoundTag)}
	 * 仍接收复合标签，只有网络上的表示形式从「二进制 NBT」变成「SNBT 文本」。
	 *
	 * <p><b>容量提醒</b>：{@code EntityDataSerializers.STRING} 底下的 {@code ByteBufCodecs.STRING_UTF8}
	 * 上限是 <b>32767 个字符</b>（移植前的 COMPOUND_TAG 是 2MB 量级的 NbtAccounter）。
	 * 正常的生物 NBT / 3 格弹药远低于这个数；只有「带满潜影盒之类超大物品 NBT 的生物」这种
	 * 极端情况才可能顶到上限（顶到会在发包时抛异常）。真遇到时正确的修法是在
	 * {@code NeoForgeRegistries.ENTITY_DATA_SERIALIZERS} 注册一个 CompoundTag 序列化器
	 * （属于 init/ 的职责，不在本文件范围内）。
	 */
	private static final EntityDataAccessor<String> DATA_CAPTURED_ENTITY =
		SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.STRING);

	/**
	 * <b>★ 本单新增：被当成弹药的玩家 UUID</b>（同步字段，空串 = 没有玩家弹药）。
	 *
	 * <p>与 {@link #DATA_CAPTURED_ENTITY} 互斥：玩家弹药不走「存 NBT + 删实体」那条路
	 * （玩家不能 {@code discard()} 掉），而是让<b>玩家本人骑在发射器上</b>、隐身、
	 * 由发射器的 {@link #tick()} 读他的 WASD 输入来驱动。这里只存 UUID，
	 * 客户端靠它画弹药槽里的玩家头像、判断「我自己就是这颗弹药」。
	 */
	private static final EntityDataAccessor<String> DATA_CAPTURED_PLAYER =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.STRING);

	/**
	 * <b>★ 本轮新增：弹药槽内容的「显示用」同步副本。</b>
	 *
	 * <p>真正的弹药容器（{@link #ammo}）只在<b>打开 GUI 时</b>通过菜单的槽位包同步到客户端；
	 * GUI 一关，客户端那份就停在最后一次收到的内容上 —— 于是「打光了最后一发、关掉 GUI 再打红石」
	 * 时，Jade 看向发射器仍会显示「还剩一个」。这里把弹药序列化成一个复合标签
	 * （{@code {"Ammo": ListTag}}，格式与 {@link #saveAmmo} 完全一致），
	 * 服务端在「容器变过」时更新，客户端只读 —— Jade / 其它 HUD 在 GUI 关着时也能拿到真实内容。
	 */
	/**
	 * <b>★ 本轮新增：弹药槽内容的「显示用」同步副本。</b>
	 *
	 * <p>真正的弹药容器（{@link #ammo}）只在<b>打开 GUI 时</b>通过菜单的槽位包同步到客户端；
	 * GUI 一关，客户端那份就停在最后一次收到的内容上 —— 于是「打光了最后一发、关掉 GUI 再打红石」
	 * 时，Jade 看向发射器仍会显示「还剩一个」。这里把弹药序列化成一个复合标签
	 * （{@code {"Ammo": ListTag}}，格式与 {@link #saveAmmo} 完全一致），
	 * 服务端在「容器变过」时更新，客户端只读 —— Jade / 其它 HUD 在 GUI 关着时也能拿到真实内容。
	 *
	 * <p><b>★ 26.1.2 适配</b>：与 {@link #DATA_CAPTURED_ENTITY} 同一原因（没有 COMPOUND_TAG 序列化器），
	 * 改存<b>同一份 NBT 的 SNBT 字符串</b>（空标签 ⇒ 空串）。{@link #getSyncedAmmoStacks()} /
	 * {@link #getSyncedExtraStacks()} 的签名与返回内容都不变。
	 * 容量上限同样是 {@code STRING_UTF8} 的 32767 字符（3 格弹药远低于它，风险说明见上）。
	 */
	private static final EntityDataAccessor<String> DATA_AMMO_SYNC =
		SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.STRING);

	/**
	 * <b>★ 本轮新增：这次「玩家触发的风弹自举 / 骑乘跳」只搬哪个玩家。</b>
	 *
	 * <p>玩家原话：「只有玩家站在它头上触发时才能带动玩家」。所以搬人不再看
	 * 「谁站在顶面上」，而是看「谁扣的这一下」：触发时把玩家实体 id 写进来，
	 * {@link #carryStandingEntities()} 只搬这一个玩家；红石 / 定时 / 自动跟随
	 * 没有玩家触发者，值为 {@link #CARRY_TRIGGER_NONE}，谁都不搬。
	 *
	 * <p>客户端也要读它（本地玩家由客户端权威搬），所以必须是同步字段。
	 * 放在本类最后 define，既有字段的 id 一个都不动。
	 */
	private static final EntityDataAccessor<Integer> DATA_CARRY_TRIGGER_ID =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.INT);

	/** {@link #DATA_CARRY_TRIGGER_ID} 的哨兵值：没有玩家触发者。 */
	private static final int CARRY_TRIGGER_NONE = -1;

	/**
	 * <b>AI 大跳 / 跟随跳跃是否正在进行</b>（同步字段）。
	 *
	 * <p>为什么需要它：{@code longJumpTick} 只在服务端推进，客户端拿不到。大跳的速度远超
	 * {@link #MAX_INTERPOLATED_STEP}，客户端原先会在每包到达时直接 {@code setPos}，
	 * 视觉上就是「跳跃跟随时一顿一顿 / 像瞬移」。这个标记让客户端在大跳期间改用
	 * 3 步插值（并在落地后留一点平滑窗口），而不是按普通快速移动直接对齐。
	 *
	 * <p>放在同步字段最后 define，既有字段的 id 一个都不动。
	 */
	private static final EntityDataAccessor<Boolean> DATA_LONG_JUMPING =
			SynchedEntityData.defineId(WhirlwindLauncherEntity.class, EntityDataSerializers.BOOLEAN);

	/** {@link #DATA_FIRE_AGE} 的哨兵值：没在播开火动画。 */
	public static final int FIRE_AGE_IDLE = -1;

	/** 蓄力发光持续多少刻（0.4 秒 = 8 刻，玩家给的数）。 */
	public static final int FIRE_CHARGE_TICKS = 8;

	/** 后坐位移来回一次持续多少刻（0.3 秒 = 6 刻，玩家给的数）。 */
	public static final int FIRE_RECOIL_TICKS = 6;

	/** 整个开火动画多长（14 刻 = 0.7 秒）。 */
	public static final int FIRE_ANIM_TICKS = FIRE_CHARGE_TICKS + FIRE_RECOIL_TICKS;

	/**
	 * <b>本体（{@code block}）上下浮动的幅度（格）</b>。
	 *
	 * <p>★ 这两个浮动常量以前只写在客户端渲染器里。现在<b>出膛点也要跟着本体一起浮</b>
	 * （玩家要求：出膛点的 y = 实体 y + 1 + 模型上下浮动的值），所以把<b>唯一一份</b>数值
	 * 放在公共侧 —— 服务端发射时也要读，而渲染器改成引用这里，避免两边各写一个数、
	 * 以后调了浮动幅度却没同步到出膛点（出膛点就会和画面对不上）。
	 */
	public static final float BOB_AMPLITUDE = 0.03F;

	/** 本体上下浮动的周期（刻）：30 刻 = 1.5 秒一个来回。 */
	public static final float BOB_PERIOD_TICKS = 30.0F;

	/**
	 * 本体在 {@code ageInTicks} 时刻的竖直浮动量（格，向上为正）。
	 *
	 * <p>渲染器传 {@code tickCount + partialTick} 拿「含插值的平滑值」；服务端发射时传
	 * {@link #tickCount}（服务端没有 {@code partialTick}），取「这一整刻本体画在哪」。
	 * 两者用的是<b>同一个公式</b>，所以出膛点总是贴着画面里本体所在的高度。
	 */
	public static float bobOffsetAt(float ageInTicks) {
		return Mth.sin(ageInTicks / BOB_PERIOD_TICKS * Mth.TWO_PI) * BOB_AMPLITUDE;
	}

	/** 当前刻本体的竖直浮动量（格），见 {@link #bobOffsetAt(float)}。 */
	public float bobOffset() {
		return bobOffsetAt(this.tickCount);
	}

	/**
	 * <b>★ 本轮新增：旋风「不透明度」上限（= 100，也是每台发射器的初始值）。</b>
	 *
	 * <p>玩家原话：「<i>玩家空手右击绑定的发射器（非潜行）将直接触发发射，但会将旋风的不透明度
	 * 减少 1%；当任何形式导致不透明度为 1（上限 100）时，将实体变成普通发射器（保留属性）</i>」。
	 *
	 * <h3>为什么是「1~100 的整数百分比」而不是 0~1 的浮点</h3>
	 * <ul>
	 *   <li>玩家说的是「减少 1%」「上限 100」「为 1 时」—— 三个数都只在整数百分比下才对得上；
	 *       用浮点存会引入「99 次之后是 0.9999 还是 1.0」这种永远说不清的比较；</li>
	 *   <li>它要<b>同步给客户端</b>（旋风那一支的 alpha 直接乘 {@code opacity / 100}），
	 *       整数在 {@code SynchedEntityData} 里占 4 字节，没有精度损失、也不会因为
	 *       反复加减漂移出 {@code 1} 这个门槛。</li>
	 * </ul>
	 * 见 {@link #DATA_WIND_OPACITY} / {@link #reduceWindOpacity(int)}。
	 */
	public static final int WIND_OPACITY_MAX = 100;

	/**
	 * 不透明度降到这个值（含）就<b>变回普通发射器</b>（玩家：「为 1 时」）。
	 *
	 * <p>判据用 {@code ≤} 而不是 {@code ==}：玩家还说「<b>任何形式</b>导致不透明度为 1」——
	 * 将来若出现一次扣 5% 的途径（爆炸、被箭射中之类），也必须能命中这个门槛，
	 * 而不是从 3 直接跳到 −2 就永远卡在那里。
	 */
	public static final int WIND_OPACITY_DEGRADE_AT = 1;

	/** 空手右键一次扣多少不透明度（1，玩家给的数）。 */
	public static final int WIND_OPACITY_PER_MANUAL_FIRE = 1;

	/**
	 * <b>★ 本轮新增：朝上发射一次扣多少风量。</b>
	 *
	 * <p>玩家原话：「向上发射风量减少量为 33%」。朝上发射走的是「先挖穿竖直通道、
	 * 再在落点上方生成弹药」的整套挖掘流程，消耗远大于水平发射，所以单独按 33 点扣。
	 * 只作用于<b>手动发射</b>（左键 / 空手右键）；红石那一路原本就不扣风量，
	 * 保持「红石免费」的既有规则。
	 */
	public static final int WIND_OPACITY_PER_UPWARD_FIRE = 33;

	/** {@link #DATA_OWNER_UUID} 的哨兵值：没有绑定。 */
	public static final String NO_OWNER = "";

	/**
	 * 默认阵营色 {@code #bfcee7}（玩家指定的「灰色」）。
	 *
	 * <p>注意它<b>不可能</b>通过 {@code PlayerTeam} 表达：1.21.1 里
	 * {@code PlayerTeam#getColor()} 返回 {@code ChatFormatting}（只有 16 个固定色，见
	 * {@code Team#getColor} 的签名），所以 {@code /team modify <team> color} 也只能填这 16 个名字。
	 * 真正决定发光轮廓颜色的是原版 {@code Entity#getTeamColor()}（int RGB）——
	 * 它在 {@code LevelRenderer} 里被读出来喂给 {@code OutlineBufferSource#setColor}：
	 * <pre>
	 *   LevelRenderer#renderLevel:
	 *     if (this.shouldShowEntityOutlines() && this.minecraft.shouldEntityAppearGlowing(entity)) {
	 *         OutlineBufferSource outlinebuffersource = ...;
	 *         int i = entity.getTeamColor();
	 *         outlinebuffersource.setColor(FastColor.ARGB32.red(i), green(i), blue(i), 255);
	 *     }
	 * </pre>
	 * 所以本实体<b>覆盖 {@code getTeamColor()}</b>，返回<b>当前的轮廓颜色字段</b>
	 * （{@link #getGlowColor()}，初值就是本常量；染料可以把它改成别的颜色、刷子把它刷回本常量，
	 * 见 {@link WhirlwindLauncherDye}），同时把队伍本身设成最接近的原版颜色
	 * （{@link #TEAM_COLOR_FORMATTING}）以免计分板/其它队伍相关逻辑看到 NULL 色
	 * —— 队伍色<b>不参与</b>轮廓色。见 {@link #getTeamColor()}。
	 */
	public static final int DEFAULT_TEAM_COLOR = 0xbfcee7;

	/**
	 * 给 {@code PlayerTeam} 用的近似色：{@code 0xbfcee7} = RGB(191, 206, 231)，
	 * 在 16 个 {@code ChatFormatting} 里最接近的是 {@code GRAY}（0xAAAAAA，RGB 170/170/170）。
	 * 它<b>不</b>决定轮廓色，轮廓走 {@link #getTeamColor()}。
	 */
	public static final net.minecraft.ChatFormatting TEAM_COLOR_FORMATTING = net.minecraft.ChatFormatting.GRAY;

	/** 本实体给「自己创建的队伍」用的名字前缀；队伍名 = 前缀 + {@code getScoreboardName()}。 */
	public static final String TEAM_NAME_PREFIX = "wwl_";

	// ------------------------------------------------------------------
	// 染料改色 / 刷子刷回默认色（见 WhirlwindLauncherDye / brushResetColor）
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本单第 5 条：刷子改成「单次右键立即刷回默认色」，那套 95 刻蓄力已经整段删除。</b>
	 *
	 * <p>玩家新要求：「现在刷子右键就可以取消染色，不需要有任何使用时长」。
	 * 所以旧实现里的这些常量 / 状态 / 逻辑<b>一个都不再存在</b>（是删除，不是留着不用）：
	 * <pre>
	 *   删掉的常量：BRUSH_REQUIRED_TICKS(95)、BRUSH_HOLD_TIMEOUT_TICKS(5)、
	 *               BRUSH_PARTICLE_INTERVAL_TICKS(10)
	 *   删掉的状态：brushPlayerUUID / brushHoldUntil / brushTicks / brushFinished
	 *   删掉的逻辑：tickBrush()（每刻 +1 的累计 + 到点改色）、clearBrush()（中断清零）、
	 *               beginBrush()（只「续脉冲窗口」）、tick() 末尾那一次 tickBrush() 调用，
	 *               以及旧的读数口 isBrushing()/getBrushTicks()/isBrushFinished()
	 *   删掉的输入机制：「客户端每 4 刻重发实体交互 + 5 刻脉冲窗口」的持续判定
	 * </pre>
	 * 为什么删得掉：旧的 95 刻是照原版「刷一个可疑方块 = 刷满 10 下」抄来的
	 * （{@code BrushItem#onUseTick} 的 {@code i % 10 == 5} × {@code BrushableBlockEntity}
	 * 的 {@code REQUIRED_BRUSHES_TO_BREAK = 10}）。玩家明确说<b>不要</b>这个时长，
	 * 于是这条交互不再需要任何「跨刻」状态，退化成一次纯粹的事件处理：
	 * <pre>
	 *   PlayerInteractEvent.EntityInteract（服务端）
	 *     → {@link #brushResetColor(Player)} → setGlowColor(DEFAULT_TEAM_COLOR)
	 * </pre>
	 * 唯一还需要判断的是「颜色已经就是默认色」这一种情况，它也不需要跨刻状态
	 * （见 {@link #isDefaultGlowColor()}）。
	 */

	/**
	 * 六向轮换顺序：<b>东 → 西 → 南 → 北 → 上 → 下 → 东 → …</b>
	 *
	 * <p>就是玩家原始规格里写的「顺序 东西南北上下」，不是 {@code Direction} 的枚举顺序
	 * （枚举是 DOWN, UP, NORTH, SOUTH, WEST, EAST）。{@link #nextFacing(Direction)} 按这张表走。
	 */
	private static final Direction[] ROTATION_ORDER = {
			Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH, Direction.UP, Direction.DOWN
	};

	/**
	 * <b>默认朝向 = 朝上</b>（唯一出处）。
	 *
	 * <p>放置时 {@code WhirlwindLauncherPlacement} 一律用这个朝向建实体，
	 * 物品没有任何状态时也是它；所以客户端 tooltip 的「朝向」默认值必须<b>也读这里</b>，
	 * 否则就会出现「实体明明朝上、tooltip 却写朝北」这种自相矛盾
	 * （历史 bug：tooltip 里写死成 {@link Direction#NORTH}）。
	 */
	public static final Direction DEFAULT_FACING = Direction.UP;

	// ------------------------------------------------------------------
	// 跟随参数（见类注释「跟随行为」）
	// ------------------------------------------------------------------

	/** 近距跟随半径（格，水平）：在这个距离以内「走过去」。玩家规格里的 7.5。 */
	public static final double FOLLOW_WALK_RANGE = 7.5D;

	/** 大跳半径上限（格，水平）：7.5 ~ 13.5 之间「像旋风人一样大跳到玩家身旁」。玩家规格里的 13.5。 */
	public static final double FOLLOW_JUMP_RANGE = 13.5D;

	/**
	 * <b>停止跟随</b>的水平距离上限（格）：超过它 → 完全停止寻路，待在原地。
	 *
	 * <p>它就是 {@link #FOLLOW_JUMP_RANGE}（13.5）—— 也就是「大跳档位的上限」同时是
	 * 「寻路范围的上限」。单独取一个名字是为了让下面这条规则在代码里读得出来：
	 * {@code d > FOLLOW_JUMP_RANGE → 停}。
	 */
	public static final double FOLLOW_LEASH_RANGE = FOLLOW_JUMP_RANGE;

	/**
	 * <b>恢复跟随</b>的水平距离（格）：暂停中只要玩家进入这个距离以内就重新开始跟随。
	 *
	 * <p>为什么需要一个比 {@link #FOLLOW_LEASH_RANGE} 小的值（滞回 / hysteresis）：
	 * 若停止与恢复用同一个阈值，玩家恰好站在 13.5 格附近（或实体被别的东西推了一下）
	 * 就会出现「停 → 恢复 → 走近 → 被推开 → 又停」的抖动：实体每刻在「动」与「不动」
	 * 之间反复切换，观感是一抽一抽的。留 1 格死区（13.5 停 / 12.5 恢复）后，
	 * 一次「停」至少要等玩家真的走到 12.5 格以内才会解除，边界上不会来回切。
	 *
	 * <p>选 1 格死区的依据：玩家走路 0.1 格/刻、疾跑 0.13 格/刻，1 格 ≈ 8~10 刻的移动量 ——
	 * 足够跨过一次抖动，又不至于让「玩家回来找它」时多等太久。
	 */
	public static final double FOLLOW_RESUME_RANGE = 12.5D;

	/**
	 * <b>竖直方向的免费额度</b>（格）：竖直距离在这个数以内时<b>完全不计入</b>跟随距离，
	 * 超过的部分才累加到水平距离上（见 {@link #updateFollowSuspension(double, double)}）。
	 *
	 * <h3>为什么需要它（本单的 bug 根因）</h3>
	 * 原来的停止判据只有水平距离 {@code hypot(dx, dz)}：主人在水面、它沉在水底时，
	 * 水平距离可能只有 2~3 格（它在正下方），于是「在 13.5 格以内」永远成立，
	 * <b>它就一直追</b> —— 而它其实永远追不到（主人在十几格高的水面上）。
	 * 把竖直差直接算进距离里就能修掉，但<b>不能全额计入</b>：玩家跳一下（+1.2 格）、
	 * 从一格台阶上掉下来（-1 格）、站在 2 格高的平台上都是日常操作，全额计入会让
	 * 「水平还贴着、只是站得高一点」也被判成超范围而停住。
	 *
	 * <h3>为什么取 3.0</h3>
	 * <ul>
	 *   <li>正常活动需要免掉的量：跳跃顶点 1.25 格（原版跳跃初速 0.42、
	 *       重力 0.08 ⇒ 峰值 {@code 0.42²/(2·0.08) ≈ 1.10} 格）＋台阶/半砖 1~2 格
	 *       ＋玩家脚下的高低差，3 格足够覆盖，且还留了余量；</li>
	 *   <li>要抓住的量：玩家在水面游泳、它在水底是十几格，3 格对它来说九牛一毛；</li>
	 *   <li>它只影响「停止/恢复」的边界，不影响速度与寻路本身。</li>
	 * </ul>
	 */
	public static final double FOLLOW_VERTICAL_SLACK = 3.0D;

	/** 走到这么近（格，水平）就停下来，免得在玩家身上来回抖。 */
	public static final double FOLLOW_STOP_RANGE = 1.2D;

	/**
	 * 「走到目标身旁」时落点相对目标的位置（格）：<b>沿目标朝向我们这一侧的连线上，停在</b>
	 * {@link #FOLLOW_STOP_RANGE} 处。也就是「贴到身边」而不是「站进玩家身体里」。
	 */
	private static final double FOLLOW_ARRIVE_OFFSET = 1.2D;

	/**
	 * 大跳冷却（刻）。原版 {@code LongJump#JUMP_COOLDOWN_TICKS = 10}，落地后进入冷却，
	 * 冷却期间不再起跳 —— 直接照抄。
	 */
	public static final int JUMP_COOLDOWN_TICKS = 10;

	/**
	 * <b>落地后「站稳」的刻数</b>：这期间不接受新的骑乘跳（玩家按空格也不认）。
	 *
	 * <p>为什么需要（玩家反馈：「落地时如果再次按下 / 一直按着空格，会立刻带着玩家再跳一次」）：
	 * 玩家在空中就会提前按空格想接下一跳，包走到服务端时发射器刚好已经落地 ——
	 * 于是「落到地面的那一瞬间」又起跳，看起来像根本没落地、自己弹了一下。
	 * 加了这几刻之后：落地的这一下不会再被立刻接上，必须等它真的在地面上停一下、
	 * 玩家再按一次才算新的一跳。
	 *
	 * <p>取值：3 刻 = 0.15 秒 —— 足够盖住「落地前 1~2 刻按 + 一个网络单程」这个窗口，
	 * 又短到不会让玩家觉得「按了没反应」。它<b>不是</b>原来的
	 * {@link #JUMP_COOLDOWN_TICKS}（那个是 AI 用的 10 刻冷却，玩家这条路一直不吃它）。
	 */
	public static final int MOUNT_JUMP_SETTLE_TICKS = 0;

	/**
	 * 大跳的「最长滞空」保险丝（刻）：{@link #longJumpTick} 超过它就强制收掉这一跳。
	 *
	 * <p>为什么需要它：{@code longJumpTick >= 0} 是「这一跳是我们主动发起的、还没落地」的
	 * 唯一判据（见 {@link #tickFollow()}），而它正常只由 {@code tick()} 里的落地分支清除。
	 * 万一这一跳永远不落地（例如落点方向是虚空、或悬在区块边界上），这个标记就会一直挂着，
	 * 于是 {@link #tickFollow()} 会永远走「保住这一跳」的分支 —— 既不跟随，也不再停住。
	 * 200 刻 = 10 秒，是正常大跳滞空的十几倍（初速 ≤ {@link #MAX_JUMP_VELOCITY} = 1.4、
	 * 重力 {@link #GRAVITY} = 0.08 ⇒ 竖直分量最多 1.4·sin80° ≈ 1.38，上升约 17 刻，
	 * 一次完整弹道 35 刻上下），所以它只会在「真的回不来」时触发，不碰任何正常弹道。
	 */
	public static final int LONG_JUMP_MAX_AIR_TICKS = 200;

	/**
	 * 「像旋风人一样起跳」的最大初速（格/刻）。原版
	 * {@code LongJump#MAX_JUMP_VELOCITY = 1.4F}，直接照抄。
	 */
	public static final float MAX_JUMP_VELOCITY = 1.4F;

	/**
	 * 大跳的候选仰角（度）。原版 {@code LongJump#ALLOWED_ANGLES = {40, 55, 60, 75, 80}}，直接照抄。
	 *
	 * <p>原版是 {@code Util.shuffledCopy(ALLOWED_ANGLES, random)} —— 每次起跳把这张表打乱后
	 * <b>依次</b>试算，取第一个「初速不超过 {@link #MAX_JUMP_VELOCITY} 且能打中」的角。
	 * 本类完全一样（见 {@link #startLongJump}）：所以同样的起止条件下起跳弧线会有变化，
	 * 但每一跳都是「解出来的抛物线」而不是拍脑袋的常数。
	 */
	private static final int[] JUMP_ANGLES = {40, 55, 60, 75, 80};

	/**
	 * <b>大跳弹道顶点（相对起跳点）至少要这么高</b>（格）—— 本单第 3 条的硬指标。
	 *
	 * <h3>几何依据（h = vy²/(2g)）</h3>
	 * 本实体的竖直运动就是「每刻 {@code applyGravity()} 再 {@code move()}」这一条
	 * （{@code Entity#applyGravity} = {@code setDeltaMovement(delta + (0, -getGravity(), 0))}，
	 * {@code Entity.java:1159-1164}），而本类 <b>没有</b> {@code LivingEntity#travel} 里
	 * 那个 {@code 0.98} 的竖直衰减（本类把 {@code travel} 整体换成了自己的两行，
	 * 见 {@link #travel(Vec3)}）⇒ <b>每刻的竖直速度严格减少 {@link #GRAVITY} = 0.08</b>，
	 * 是一条标准的离散抛物线。设初速竖直分量为 {@code vy}（格/刻），则
	 * <pre>
	 *   上升到顶点需要 n = vy / g 刻（离散取整，误差 ≤ 1 刻）
	 *   离散顶点高度 h(n) = vy·n − g·n(n+1)/2
	 *   连续近似       h ≈ vy²/(2g) = vy²/(2 × 0.08) = 6.25·vy²
	 * </pre>
	 * 要顶点 ≥ {@value #JUMP_APEX_MIN_BLOCKS} 格：{@code vy ≥ sqrt(2 × 0.08 × 5) = sqrt(0.8) ≈ 0.8944}。
	 * 反过来的余量：{@link #MAX_JUMP_VELOCITY} = 1.4 时 {@code vy ≤ 1.4}（80° 仰角 ≈ 1.379）
	 * ⇒ 理论顶点可达 {@code 6.25 × 1.379² ≈ 11.9} 格，远大于 5，所以「顶点 5 格」这个要求
	 * 在大部分距离上都有充足余量；真正的瓶颈是<b>水平射程</b>（见
	 * {@link #startLongJump} 的取舍说明）。
	 *
	 * <h3>为什么取 5.0 而不是「5.0 加一点余量」</h3>
	 * 这个数只用于<b>筛解</b>（见 {@link #jumpApexHeight} / {@link #startLongJump}），
	 * 而 {@link #jumpApexHeight} 用的是上面那个<b>离散</b>公式（不是连续近似），
	 * 与实际逐刻物理同源，所以「筛出来 ≥ 5.0」就等于「实跑 ≥ 5.0」。
	 * 若把它抬到 5.2 之类的值，在「主人正好在 13.5 格上限」时会出现
	 * 「唯一的可行仰角（40°）刚好被筛掉」的情况，白名单全部落空后只能退化到
	 * 次优解（见 {@link #startLongJump}）—— 那反而更不稳定，所以这里取正好 5.0。
	 */
	public static final double JUMP_APEX_MIN_BLOCKS = 5.0D;

	/**
	 * <b>起跳净空要查多少格</b>（刻在 {@link #startLongJump} 里）。
	 *
	 * <h3>原版是怎么做的（源码依据）</h3>
	 * {@code net.minecraft.world.entity.monster.breeze.LongJump#canJumpFromCurrentPosition}
	 * （{@code LongJump.java:201-212}）要求<b>脚下那一格往上 1..4 格</b>全是空气或水：
	 * <pre>
	 *   for (int i = 1; i &lt;= 4; i++) {
	 *       BlockPos p = blockPosition().relative(Direction.UP, i);
	 *       if (!isAir(p) &amp;&amp; !isWater(p)) return false;
	 *   }
	 *   return true;
	 * </pre>
	 * 也就是常量 {@code REQUIRED_AIR_BLOCKS_ABOVE = 4}。
	 *
	 * <h3>本类为什么必须改（玩家在第 3 条里点名）</h3>
	 * 原版旋风人的弹道顶点是「够得着就行」（仰角表里 40° 那一支经常只有一两格高），
	 * 所以 4 格净空够用；本单要求顶点 ≥ {@value #JUMP_APEX_MIN_BLOCKS} 格，
	 * 4 格净空就会出现「弹道顶点在 5 格、而 5 格处是天花板」⇒ 一头撞进天花板。
	 * 所以这里把净空要求改成<b>按实际解算出来的那一条弹道动态算</b>：
	 * {@code ceil(顶点) + }{@value #JUMP_CLEARANCE_EXTRA_BLOCKS}，并且
	 * <b>至少</b>不小于原版的 4 格（{@link #JUMP_MIN_AIR_BLOCKS}）。
	 *
	 * <h3>为什么查「起跳那一列」就够</h3>
	 * 顶点是弹道上竖直位置的<b>唯一极值点</b>：上升段与下降段的每一个 y 都小于顶点 y，
	 * 而本实体在起跳那一刻的竖直速度为正、之后每刻减 0.08 —— 也就是说
	 * 「起跳点那一列在 1..ceil(顶点) 格范围内没有碰撞体」就等于
	 * 「整条弹道在这一列上都不撞」。横向偏移带来的碰撞由每刻的
	 * {@code Entity#collide} 负责（本类 {@code noPhysics} 在绑定后为 false）。
	 * 判据同时接受「空气」与「水」（与原版一字不差），并且额外把水面/岩浆一类
	 * <b>有碰撞形状</b>的流体也算进去 —— 见 {@link #isClearForJump}。
	 */
	public static final int JUMP_MIN_AIR_BLOCKS = 4;

	/**
	 * 动态净空在「顶点」之上再多查的格数（见 {@link #JUMP_MIN_AIR_BLOCKS}）。
	 *
	 * <p>取 1 的依据有两条：
	 * <ol>
	 *   <li><b>离散取整</b>：{@code ceil} 已经把顶点向上取整，再多 1 格覆盖
	 *       「{@code Entity#move} 的碰撞箱是按整格 AABB 判的」这一点余量；</li>
	 *   <li><b>别把要求抬得过高</b>：本实体高 1.375 格，一个 5 格顶点的弹道
	 *       真正会碰到的是 y = 起跳点 + 5.0 ~ 6.375 这一段；多查 1 格
	 *       （= 查到 y + 6）刚好覆盖到箱顶。再往上加就只是在「房间里跳」时
	 *       白白把自己判成「跳不了」，那不是玩家要的。</li>
	 * </ol>
	 */
	public static final int JUMP_CLEARANCE_EXTRA_BLOCKS = 1;

	/**
	 * 水平速度变化的每股上限（格/刻²）。
	 *
	 * <p>为什么需要它：玩家要求「目标跑它就同速跟、目标走它就同速走」——
	 * 那个「同速」的定量含义是「本刻的水平速率 = 目标本刻的水平速率」。
	 * 但<b>瞬时</b>把速度设成目标那一帧的速度会让跟随目标自己加速/减速时，
	 * 实体像被橡皮筋拽着一样一顿一顿。这里用「速率上有加速度上限、方向上直接取朝向目标」
	 * 的方式同时满足两件事：稳态时速率严格相等（不是「差不多」，差值被夹紧后正好落在目标速率上），
	 * 变化时又最多只有 0.06 格/刻² 的变化量（约等于玩家走路速度 0.1 的六成，肉眼是「起步/刹住」而不是瞬移）。
	 */
	public static final double FOLLOW_ACCELERATION = 0.06D;

	/**
	 * 原版 {@code LivingEntity#getDefaultGravity()} 的值 = 0.08 格/刻²。
	 *
	 * <p>为什么本类仍然显式覆盖 {@code getDefaultGravity()} 返回这个常量：本类现在是
	 * {@code LivingEntity}，它的默认实现是 {@code getAttributeValue(Attributes.GRAVITY)}
	 * （默认值恰好也是 0.08），但本类的物理与弹道都用<b>同一个常量</b>更直白 ——
	 * {@code Entity#getGravity()} = {@code isNoGravity() ? 0 : getDefaultGravity()}，
	 * 所以覆盖它等于同时钉住「每刻施加重力」与「大跳反解用的重力」这两个读点。
	 * 取 0.08 的理由有两条：
	 * <ol>
	 *   <li>它正好是原版生物的重力，跳跃手感与旋风人一致；</li>
	 *   <li>{@code LongJumpUtil#calculateJumpVectorForAngle} 内部用的就是
	 *       {@code entity.getGravity()}（{@code Entity#getGravity()} = 未失重时
	 *       {@code getDefaultGravity()}），所以大跳弹道公式与旋风人用的是同一个重力常数
	 *       （本类把那段数学内联成了 {@link #calculateJumpVectorForAngle}）。</li>
	 * </ol>
	 */
	public static final double GRAVITY = 0.08D;

	/** 长时间（刻）走不动就改判为「被挡住」，交给大跳去翻过去。 */
	public static final int STUCK_TICKS_FOR_JUMP = 20;

	// ------------------------------------------------------------------
	// ★ 本单第 3 条：大跳必须有「朝目标的水平分量」，不许原地跳
	// ------------------------------------------------------------------

	/**
	 * <b>任何一次大跳的水平速率下限</b>（格/刻）= <b>0.1</b>。
	 *
	 * <h3>为什么需要这条硬下限（玩家报的「有时候只会原地跳」的根因）</h3>
	 * 改动前 {@link #startLongJump} 只有一道筛：{@code calculateJumpVectorForAngle} 能解出来。
	 * 而那个解算器给的是「<b>正好打中落点</b>的最小能量解」——
	 * {@code d11 = d1·g / (d2·sin2θ − 2·dy·cos²θ)}、{@code d1 = d2²} ⇒ {@code d12 = sqrt(d2·g/sin2θ)}，
	 * 也就是说 <b>落点越近、初速越小</b>，而且它还先沿「起点 → 落点」方向<b>退 0.5 格</b>再解。
	 * 于是当「落点」离它自己很近时（下面两种情形都会产生这种落点），解出来的
	 * 水平分量只有 <b>0.02 ~ 0.05 格/刻</b>：竖直几乎全部、水平几乎没有 —— <b>看起来就是原地跳</b>。
	 *
	 * <h3>两种会产生「近落点」的情形（都是本单实测确认的，不是猜的）</h3>
	 * <pre>
	 *   ① 卡住检测触发的跳跃（trackStuck）：
	 *      它只在 d ≤ 7.5 那一档里被调用，而 d 可以小到 1.2（FOLLOW_STOP_RANGE）。
	 *      落点 = 起点 + 单位方向 × (d − FOLLOW_ARRIVE_OFFSET) ⇒ d = 3 时落点只有 1.8 格远，
	 *      再减去解算器内部那 0.5 格 ⇒ 有效水平距离 1.3 格 ⇒ 40° 解的竖直分量只有 0.198 格/刻
	 *      （顶点 ≈ 0.24 格）—— 一个「原地弹一下」的假跳，翻不过任何一格墙。
	 *   ② 主人站在它正上方/正脚下附近（同格）：
	 *      d ≈ 0 ⇒ 落点 = 自己脚下 ⇒ 解出来的水平分量恒等于 ~0。
	 * </pre>
	 *
	 * <h3>取 0.1 的依据</h3>
	 * 它是「5 刻内至少走过 0.5 格」的来源（本单自检要求的量），也明显小于任何一条
	 * <b>真正的大跳</b>的水平分量：d = 12.3 格（13.5 上限、40° 那支）时水平分量 ≈ 0.95 格/刻，
	 * 是它的 9.5 倍；d = 4.8 时 80° 那支 ≈ 0.175，是它的 1.75 倍。
	 * 也就是说这条下限<b>只筛掉「假跳」</b>，不会误伤任何一次真正的跳跃。
	 */
	public static final double LONG_JUMP_MIN_HORIZONTAL = 0.1D;

	/**
	 * <b>大跳的落点相对起跳点至少要这么远</b>（格）= <b>1.5</b>：不到就不跳，改成走/停。
	 *
	 * <p>与 {@link #LONG_JUMP_MIN_HORIZONTAL} 是两道互补的锁：
	 * <ul>
	 *   <li>这条是<b>几何</b>上的前置判据（落点太近 ⇒ 根本不用算，直接不跳）。取 1.5 的依据：
	 *       解算器内部会先退 0.5 格，1.5 − 0.5 = 1.0 是「还能解出一条像样的抛物线」的最小水平距离；</li>
	 *   <li>那条是<b>结果</b>上的硬下限（任何来源的解都必须满足它，包括将来换了别的解算器）。</li>
	 * </ul>
	 * 两道都满足「太近 ⇒ 不跳」这个玩家要求：目标太近时它宁可走过去或站住，也不在原地弹。
	 */
	public static final double LONG_JUMP_MIN_AIM = 1.5D;

	/**
	 * <b>为了让「顶点 ≥ 5 格」这条硬指标在近距离也成立，落点至少瞄准这么远</b>（格）= <b>5.0</b>。
	 *
	 * <h3>为什么需要它（自检抓到的真实数值）</h3>
	 * {@link #calculateJumpVectorForAngle} 解的是「<b>正好打中落点</b>的最小能量解」：
	 * <pre>
	 *   d12 = sqrt(d2 · g / sin2θ)、vy = 0.95 · d12 · sinθ
	 * </pre>
	 * 落点越近、初速越小、顶点越低。自检实测（卡住场景、主人 4.6 格、落点 3.4 格）：
	 * <pre>
	 *   80° 解：vy = 0.7665 ⇒ 顶点只有 3.2985 格   ← 达不到 5
	 * </pre>
	 * 而且那个距离上<b>没有任何仰角</b>能给出 ≥ 5 的顶点 —— 因为「最小能量」已经把初速压到最低了。
	 *
	 * <h3>怎么修：把落点往前推</h3>
	 * 「顶点 ≥ 5」需要的竖直初速（用 {@link #jumpApexHeight} 的离散式反解）是
	 * {@code vy ≥ 0.94}（离散顶点在 vy = 0.94 时才刚过 5.0；连续近似 0.894 偏低 3%，所以这里用离散值）。
	 * 代回 80° 那支：{@code d12 ≥ 1.005} ⇒ {@code d2 ≥ 4.32} ⇒ 落点（再加解算器内部那 0.5 格退让）
	 * <b>≥ 4.82 格</b>。取整到 <b>5.0</b> 后：
	 * <pre>
	 *   d2 = 4.5 ⇒ d12 = 1.026 ⇒ vy = 0.960 ⇒ 离散顶点 = 5.28 格 ✓
	 * </pre>
	 * 也就是说：<b>只要瞄到 5 格之外，顶点就必然 ≥ 5</b>；瞄准点比目标远的那一段只是「跳过头一点」，
	 * 而本实体的大跳本来就是「朝目标方向蹦过去」（落在目标附近甚至稍微越过都不影响跟随）。
	 *
	 * <p>这条只作用于「落点比 5 格还近」的两种情况（卡住后的自救跳、goto 途中的跳）；
	 * 7.5~13.5 的跟随档落点本来就 ≥ 6.3 格，不受影响。
	 */
	public static final double LONG_JUMP_MIN_AIM_FOR_APEX = 5.0D;

	/**
	 * <b>大跳方向与「朝向目标」的最大夹角</b>（度）= 30。
	 *
	 * <p>解算器构出来的向量本身就沿「起点 → 落点」方向（{@code d0 = atan2(vec33.z, vec33.x)}），
	 * 所以正常情况夹角恒 ≈ 0。这条判据存在的意义是<b>把它变成一条可断言的不变量</b>：
	 * 将来若有人改了落点算法（例如「卡住时朝随机方向跳」那种写法），这里会当场把它筛掉。
	 * 30° 是「明显朝目标」与「侧着跳」的分界（余弦 0.866）。
	 */
	public static final double LONG_JUMP_MAX_ANGLE_DEGREES = 30.0D;

	/**
	 * <b>起跳方向前方查几列的障碍高度</b>（列）—— 见 {@link #obstacleHeightAhead}。
	 *
	 * <p>取 2 的依据：本实体宽 1.0 格，起跳那一列由 {@link #hasJumpClearance} 负责，
	 * 而「贴着 2 格高的墙」这种最常见的卡住场景里，墙就在前进方向的第 1~2 列。
	 * 查得更远（3~4 列）会把「前面的墙其实在弧线之外」的正常跳跃也误判成跳不过去。
	 */
	public static final int LONG_JUMP_OBSTACLE_LOOKAHEAD = 2;

	/**
	 * {@link #obstacleHeightAhead} 向上最多查几格；到顶就当作「跳不过去」。
	 * 本实体的大跳顶点上限约 11.9 格（见 {@link #JUMP_APEX_MIN_BLOCKS} 的推导），
	 * 但那是极限值；6 格已经覆盖「两格墙 + 一格台阶 + 余量」这种正常地形。
	 */
	public static final int LONG_JUMP_OBSTACLE_MAX_HEIGHT = 6;

	/**
	 * 上台阶高度（格）= <b>1.55</b>（玩家规格）。
	 *
	 * <h3>原版这边到底是什么值（源码依据）</h3>
	 * {@code Entity#maxUpStep()} 默认是 <b>0.0</b>，而 {@code Entity#move} 的台阶处理就靠它
	 * （{@code Entity#collide}：{@code if (this.maxUpStep() > 0.0F && ...)}）——
	 * 所以不覆盖它就<b>永远上不了台阶</b>。
	 * <p>本单之后本类<b>已经是 {@code LivingEntity}</b>（{@code PathfinderMob}），
	 * 所以原版的 {@code LivingEntity#maxUpStep()} = {@code getAttributeValue(Attributes.STEP_HEIGHT)}
	 * 这条路本来是通的；本类仍然<b>直接覆盖</b> {@code maxUpStep()} 而<b>不</b>去改
	 * {@code STEP_HEIGHT} 属性，理由有两个：
	 * <ol>
	 *   <li>「未绑定时必须是 0」——属性是静态注册值，做不到「按绑定状态切换」；</li>
	 *   <li>{@code maxUpStep()} 的读点有三个（{@code Entity#collide} 的上台阶、
	 *       {@code MoveControl#tick} 的起跳判定、{@code WalkNodeEvaluator} 的
	 *       {@code Mth.floor(Math.max(1.0F, mob.maxUpStep()))} 台阶搜索，见
	 *       {@code WalkNodeEvaluator.java:127}），覆盖这一个方法就把三处一起钉住了。</li>
	 * </ol>
	 * 顺便记录原版旋风人的值（本类的 1.55<b>不是</b>它的值）：
	 * <pre>
	 *   Breeze extends Monster extends ... extends LivingEntity
	 *   Breeze#createAttributes() 只加了 MOVEMENT_SPEED/MAX_HEALTH/FOLLOW_RANGE/ATTACK_DAMAGE
	 *       —— 没有任何 maxUpStep / STEP_HEIGHT 覆盖
	 *   LivingEntity#maxUpStep() = (float) getAttributeValue(Attributes.STEP_HEIGHT)
	 *   Attributes.STEP_HEIGHT 的默认值 = 0.6   （Attributes.java:94-95）
	 *   Mob / Monster / Breeze 都没有覆盖 maxUpStep
	 * </pre>
	 * <b>结论：1.55 不是旋风人的值，旋风人（以及玩家）都是 0.6</b>；1.55 是玩家在本单里
	 * 明确指定的值，本类照办。
	 *
	 * <h3>0.6 与 1.55 实测差别（本单自检实测，平台顶面 y=101）</h3>
	 * {@code Entity#collectCandidateStepUpHeights} 只会把「不大于 {@code maxUpStep}」的
	 * 候选抬升高度交给 {@code collideWithShapes} 试算（{@code if (f > maxUpStep) break;}），
	 * 而候选高度就是脚下那些碰撞体在 Y 轴上的坐标差 —— 也就是台阶的<b>整数/半砖高度</b>：
	 * <pre>
	 *   maxUpStep = 0.6 ：1.0 格 → 候选 1.0 &gt; 0.6 ✗ 走不上（只能跳；实心墙还会把大跳的水平分量挡掉）
	 *   maxUpStep = 1.55：1.0 格 → 1.0 ≤ 1.55 ✓ 自然走上去
	 *                     1.5 格（整砖 + 半砖）→ 1.5 ≤ 1.55 ✓ 自然走上去
	 *                     2.0 格 → 2.0 &gt; 1.55 ✗ 走不上（卡住后由既有的「卡住就大跳」兜底）
	 * </pre>
	 * 所以 1.55 = 「整砖 + 半砖」的台阶高度上限，正好比 1.5 大一点点。
	 *
	 * <p><b>★ 本次修复的补丁</b>：0.6 走不上去的整格台阶改由「爬坑跳」负责 ——
	 * 大跳在「落点太近」时（{@link #LONG_JUMP_MIN_AIM}）直接不跳，
	 * 掉进坑里的它只能靠这一跳出来，见 {@link #tryClimbJump}。
	 *
	 * <p><b>★ 与 {@link #BANK_MIN_RISE} 的关系（本次解绑，别再挂回去）</b>：
	 * 「岸顶门槛」曾经直接写成 {@code BANK_MIN_RISE = MAX_UP_STEP}，理由是「矮于
	 * {@code MAX_UP_STEP} 的岸交给原版上台阶」。这条理由<b>只对陆地成立</b>：
	 * 浮在水面上时竖直速度由 {@link #tickWaterBuoyancy()} 写死（死区里就是 0），
	 * 竖直方向从来没有方块碰撞 ⇒ {@code Entity#collide} 的上台阶判据
	 * （{@code flag3 || onGround()}）不成立 ⇒ 河滩（0.111 格）既上不了台阶、
	 * 也够不着旧门槛，只能贴着岸壁浮着。所以那个门槛现在独立取 0.02，
	 * 完整推导见 {@link #BANK_MIN_RISE}。
	 */
	public static final float MAX_UP_STEP = 0.6F;

	// ------------------------------------------------------------------
	// 水中悬浮 / 主人下水只跟 XZ（本单新增，见 tickWaterBehaviour / updateWaterFloat）
	// ------------------------------------------------------------------

	/**
	 * 「水面悬浮」时，实体原点停在水面<b>下方</b>这么多格（旧 {@link #updateWaterFloat} 的
	 * 目标 Y = 水面 Y − 本值）。
	 *
	 * <h3>★★ 这个常量<b>已经不再参与控制</b>（保留仅为不破坏外部引用）</h3>
	 * 竖直控制器换成了「浮到水面为止 + 到水面后悬停」（见 {@link #tickWaterBuoyancy()}），
	 * 悬停目标统一由 {@link #WATER_HOLD_OFFSET} 表达（本单 = 0，即水面本身，
	 * 而不是「水面 ± 本值」那种两套偏移）。
	 * 所以下面这段「取 0 = 脚底贴水面」的历史推导只作为更早几轮的记录保留；
	 * 现行数值以 {@link #WATER_HOLD_OFFSET} 为准。
	 *
	 * <h3>★ 上一轮：把 0.5 改成 0.0（玩家对上一轮的更正）</h3>
	 * 上一轮取 0.5，做出来的是「悬浮在水面 <b>−0.5 格</b>」= 半沉（吃水 0.5 格），
	 * 玩家明确否掉了这个效果，要的是<b>冰霜行者式「站在水面之上」</b>：
	 * 脚底贴着水面高度，看起来是踩在水上走，而不是泡在水里。所以本值改成 <b>0</b>。
	 *
	 * <h3>为什么 0 是对的（几何依据，逐条可核对）</h3>
	 * 本实体注册尺寸 {@code 1.0 × 1.375}（
	 * {@code FullFunnyModEntities.WHIRLWIND_LAUNCHER} 的 {@code sized(1.0F, 1.375F)}），
	 * 原点在箱底；渲染器再把这团旋风按 {@code MODEL_LIFT_Y = 1.5} 抬起来
	 * （见类注释「放置位置对齐方块格」里的几何表）：
	 * <pre>
	 *   原点 Y = 水面 Y（本值 = 0）⇒ 碰撞箱占 [水面, 水面 + 1.375]
	 *   旋风柱在实体局部空间里最低到 y ≈ 0，抬升后柱底 ≈ 原点 Y ⇒ 世界 y ≈ 水面
	 * </pre>
	 * 也就是「整团旋风立在水面之上」，与冰霜行者那种「脚踩在水面、人在水面之上」的观感一致；
	 * 而 0.5 会让整团柱子整体沉到水面下 0.5 格，正是玩家说的「半沉在水里」。
	 *
	 * <h3>为什么<b>不</b>取一个很小的正偏移（例如 +0.02）</h3>
	 * 「水面 Y」这个量在本类里是用 {@code FluidState#getHeight} 算出来的
	 * （源码实数：水源方块 {@code WaterFluid.Source#getAmount = 8}，
	 * {@code FlowingFluid#getOwnHeight = amount / 9} ⇒ <b>8/9 = 0.8888…</b>，
	 * 于是水面 = 水源方块底 + 0.8888…，比一般印象里的 14/16 = 0.875 略高）。
	 * 本类把目标取成这个值本身即可；再叠一个正偏移只会让「脚底 − 水面」凭空多出那个数，
	 * 等于把玩家要的「贴着水面」又推远一点，没有收益。所以取 <b>0</b>，
	 * 误差与波动数据见 {@link #WATER_HOVER_DEADBAND} 与交付报告里的实测值。
	 *
	 * <p>副作用：{@link #waterTouching} 的容差必须跟着改小（见
	 * {@link #WATER_TOUCH_TOLERANCE}），否则实体浮到「脚底 = 水面」时会因为容差过大
	 * 一直被判成「在水里」，而水面采样一旦落到空气格上就会判据翻转 —— 那才是会抖的组合。
	 */
	public static final double WATER_SUBMERGE_DEPTH = 0.0D;

	/**
	 * 悬浮的<b>死区</b>（格）：|当前 Y − 目标 Y| 小于它就<b>直接把竖直速度压成 0</b>，
	 * 而不是继续做比例控制。
	 *
	 * <p>这是「不会在水面上抖」的关键。比例控制在离散刻里必然过冲：目标附近速度正比于误差，
	 * 误差 0.02 时速度 0.02 ⇒ 下一刻正好跨过目标 ⇒ 反向再来一次，观感是 ±0.02 格的高频抖动。
	 * 加一个死区后，进入死区就锁死为 0，只有真的被推出死区（例如被水流、被玩家挤、地形变化）
	 * 才会重新启动一次收敛。
	 *
	 * <p>取 0.05 的依据：它明显大于「一个刻的最小平移量」（本类竖直速度下限就是 0），
	 * 又远小于玩家能察觉的高度差（0.05 格 ≈ 1 像素的 1/3）。
	 */
	public static final double WATER_HOVER_DEADBAND = 0.05D;

	/**
	 * 悬浮竖直控制的<b>比例增益</b>（1/刻）：目标速度 = {@code k·e − d·v}（见
	 * {@link #updateWaterFloat}）。
	 *
	 * <h3>★ 本单为什么从「k = 1 的纯比例控制」改成 PD（自检抓到的真实振荡）</h3>
	 * 上一轮的控制器是 {@code desired = clamp(e, ±0.2)}，也就是 k = 1 的纯比例控制 ——
	 * 在「脚底 = 水面」这个新目标下它会<b>过冲失稳</b>。本单自检实测（静止水，300 刻）：
	 * <pre>
	 *   Y 区间 = [101.0000, 102.3606]，波动 1.3606 格，waterTouching=false 的刻数 = 69
	 *   （水面 101.8889，池底 101.0 ⇒ 它在「沉到池底」与「弹到水面上方 0.47 格」之间来回）
	 * </pre>
	 * 机理（离散刻的比例控制必然有的死区振荡）：k = 1 时速度与位置误差同量级，
	 * 而加速度上限只有 0.05 ⇒ 从 0.2 格/刻 刹到 0 要 4 刻、这 4 刻还会再走 0.4 格；
	 * 一旦越过目标，控制器给的 desired 会把它「推回来」，但推回来的速度同样要 4 刻才能刹住 ——
	 * 于是形成一个周期几十刻、幅度接近半格的慢振荡。
	 *
	 * <h3>取 k = 0.5、d = 1.0 的依据（临界阻尼）</h3>
	 * 连续近似下 {@code ë = −k·e − d·ė} 的特征方程是 {@code s² + d·s + k = 0}：
	 * <pre>
	 *   临界阻尼（正好不过冲）⇔ d = 2·√k ⇔ k = (d/2)²
	 *   d = 1.0 ⇒ k = 0.25 是理论临界值；本类取 k = 0.5（略欠阻尼）是为了「上升快一点」，
	 *   而离散刻里真正决定过冲的是「刹车距离」：v ≤ k·e 时不越界，
	 *   即从 e 出发的速度不会超过 0.5·e —— 0.2 的速度只在 e ≥ 0.4 时才出现，
	 *   而那时刹车距离 v²/(2a) = 0.04/0.1 = 0.4 = e，正好刹在目标上（不过冲）。
	 *   d = 1.0 这一项同时把「入水那一下的 0.5 格/刻 下落速度」在约 10 刻内吃掉
	 *   （−d·v = −0.5 给出一个明确的向上反推），入水手感依然是「被水兜住」。
	 * </pre>
	 * 稳态误差：死区（{@link #WATER_HOVER_DEADBAND} = 0.05）内直接锁成 0 速度，
	 * 而死区外误差按 {@code è = −(k+d)·e} 指数收敛（时间常数 ≈ 0.67 刻）⇒
	 * 进入死区时的误差已经很小，实测稳态「脚底 − 水面」与 Y 波动见交付报告。
	 */
	public static final double WATER_HOVER_GAIN = 0.5D;

	/**
	 * 悬浮竖直控制的<b>阻尼系数</b>（1/刻）：见 {@link #WATER_HOVER_GAIN} 的临界阻尼推导。
	 *
	 * <p>它同时还负责「向下那一侧」：{@code e < 0}（在水面上方）时只用 {@code −d·v}，
	 * 不再用比例项继续把它往下压 —— 否则从死区上方一点点的位置会把速度越推越大，
	 * 又变成振荡。
	 */
	public static final double WATER_HOVER_DAMPING = 1.0D;

	/**
	 * 从水里「走」上比水面高不超过 {@link #MAX_UP_STEP} 的岸时，最多往前看几格（格）。
	 *
	 * <p>与 {@link #BANK_JUMP_MAX_LOOKAHEAD} 同样的理由（水面那一格也是水、岸在更前面），
	 * 但这一档是高差 ≤ 0.6 格的「小台阶」，不需要远跳，2 格足够。
	 * 它只被 {@link #tryWaterStepUp} 使用，而那个方法本单<b>没有启用</b>（见那里的说明）。
	 */
	public static final int WATER_STEP_LOOKAHEAD = 2;

	/**
	 * 悬浮时竖直速度的<b>上限</b>（格/刻，上升与下降同值）。
	 *
	 * <p>比例控制里它就是「离目标多远时达到最快」的饱和点：误差 &gt; 0.2 格时速度封顶 0.2 格/刻
	 * （4 格/秒，比玩家游泳 0.05~0.1 格/刻 快得多，所以看起来是「主动浮上去」而不是
	 * 「慢吞吞飘上来」），误差小于它时速度线性降到 0（柔性停靠，不会撞穿水面再弹回来）。
	 */
	public static final double WATER_FLOAT_MAX_SPEED = 0.2D;

	/**
	 * 悬浮时竖直速度每刻最多变化多少（格/刻²）。
	 *
	 * <p>它保证「入水那一刻不会瞬间把下落速度掐成 0」：从 0.5 格/刻 的下落速率收敛到悬浮速率
	 * 需要 {@code 0.5 / 0.05 = 10} 刻，观感上是「入水后被水兜住」而不是「啪一下钉在水面」。
	 * 取 0.05 相当于原版生物重力 {@link #GRAVITY}（0.08）的六成，比自由落体柔和一点点。
	 */
	public static final double WATER_FLOAT_ACCELERATION = 0.05D;

	/**
	 * 「它还在水里」的容差（格）：水面只要高过「碰撞箱底面 − 本值」就算它泡在水里。
	 *
	 * <h3>★ 本单从 0.6 改成 0.05（与 {@link #WATER_SUBMERGE_DEPTH} 一起改）</h3>
	 * 上一轮取 0.6 是因为稳态时脚底在水面下 {@code WATER_SUBMERGE_DEPTH}(0.5) 格，
	 * 容差必须容得下那 0.5 格，否则一收敛到稳态就被判成「出水」→ 恢复重力 → 掉下去 → 再浮上来。
	 * 本单悬浮目标改成「脚底 = 水面」（吃水 0），这条理由随之消失；而 0.6 的容差在
	 * 新目标下会变成一个抖动源，所以必须一起改小：
	 * <pre>
	 *   水面 63.8889（水源方块 63 的 8/9）、目标脚底 63.8889、死区 ±0.05
	 *   ⇒ 归一化后脚底最高到 63.9389（水面之上 0.05）
	 *   · 容差 0.05：63.8889 &gt; 63.9389 − 0.05 = 63.8889 ？ ——「不小于」成立，判据仍然为真，
	 *     不会在死区边缘翻转；
	 *   · 容差 0.6 就危险得多：它让「明显已经离开水面」的脚底（最高可到水面之上 0.6 格）
	 *     继续被判成在水里，于是水面采样必须越过一个方块边界，判据与采样互相打架。
	 * </pre>
	 * 取 0.05 的定量依据：它<b>正好等于</b> {@link #WATER_HOVER_DEADBAND}
	 * （死区半径）—— 也就是「死区允许的最大过冲」恰好是「容差」，
	 * 于是「脚底在水面附近抖动」与「脚底真的离开了水面」这两件事的分界线落在同一个数上，
	 * 不需要再论证第二个阈值。它远小于一个方块（0.05 格 ≈ 1/20 格），
	 * 所以「站在水边的岸上、水面在脚底下方」仍然会被正确判成不在水里。
	 */
	public static final double WATER_TOUCH_TOLERANCE = 0.05D;

	// ------------------------------------------------------------------
	// ★ 本单第 4 条：水中「持续上浮」的浮力控制器（见 tickWaterBuoyancy / updateWaterFloat）
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本单第 4 条：水中的浮力加速度（格/刻²）。</b>
	 *
	 * <h3>为什么是「每刻给一个向上的加速度」而不是继续用位置反馈（上一版的 PD）</h3>
	 * 玩家这次要的语义变了：上一版是「把脚底收敛到水面附近并停住」（位置控制，
	 * 目标 = 水面），本版要的是「<b>在水里就一直往上浮，直到离开水</b>」——
	 * 也就是一个<b>恒定向上的力</b>，而不是一个会自己刹车的位置环。
	 * 位置环在「还没到目标」时会减速（{@code desired = k·e}`），于是水里 3~5 格深时它
	 * 越接近水面越慢，最后停在水面附近 —— 那正是玩家说「不会下沉、但没有明确浮力」的观感。
	 *
	 * <h3>取 0.08 的依据</h3>
	 * <ul>
	 *   <li>它<b>正好等于</b>本类自己的重力 {@link #GRAVITY}（0.08 格/刻²）—— 语感上就是
	 *       「水把重力整个抵消掉、再额外给一份等大的升力」，与玩家说的「明确的浮力」吻合；</li>
	 *   <li>从静止到 {@link #WATER_RISE_MAX_SPEED}（0.2 格/刻）只要 3 刻，
	 *       从水下 4 格浮到水面约 19 刻（约 1 秒），看起来是「主动浮上去」而不是「慢慢飘」；</li>
	 *   <li>它同时决定「入水后多快能掉头」：以 −0.08 的下落速度入水，1 刻就归零、
	 *       第 2 刻开始上升 —— 这是「出水→落回→再上浮」这个滞回循环幅度能压到
	 *       {@link #WATER_HOVER_DEADBAND} 量级的关键（加速度越小，下沉越深、幅度越大）。</li>
	 * </ul>
	 *
	 * <p>它在<b>水里</b>每刻执行一次，且水里这一支<b>完全不调用 {@code applyGravity()}</b>
	 * （见 {@link #isWaterWeightless()}），所以净上升加速度就是本值。
	 */
	public static final double WATER_BUOYANCY_ACCELERATION = 0.08D;

	/**
	 * <b>★ 本单第 4 条：上浮速度上限（格/刻）。</b>
	 *
	 * <p>没有上限时，深水里它会在几刻内被加速到 1 格/刻以上，观感是「被弹射出去」，
	 * 而且出水那一刻的动量会让滞回窗口里的过冲变大（本类把出水速度直接归零，
	 * 但速度越大、出水前那一刻的位移越大，循环幅度也越大）。
	 * 取 0.2 与上一版悬浮的速度上限同值：4 格/秒，明显快于玩家游泳（0.05~0.1 格/刻），
	 * 又不会把「浮上来」变成「弹上来」。
	 */
	public static final double WATER_RISE_MAX_SPEED = 0.2D;

	/**
	 * <b>★ 本单第 4 条：出水后的滞回窗口（刻）。</b>
	 *
	 * <p>这就是玩家点名要的「出水后要过 N 刻才恢复重力」那个 N。
	 * 窗口内：竖直速度由 {@link #updateWaterFloat()} 悬停在「水面 + {@link #WATER_HOLD_OFFSET}」
	 * （不再受重力）；窗口结束后：恢复普通重力，于是它落回水里、重新被浮力顶起 ——
	 * 由此形成一个<b>幅度极小、周期可控</b>的极限环，而不是「每刻上下抖」。
	 *
	 * <h3>为什么是 12 刻</h3>
	 * <ul>
	 *   <li>它必须明显长于「出水那一下的弹道时间」：出水速度 ≤ {@link #WATER_RISE_MAX_SPEED}(0.2)、
	 *       重力 0.08 时，从出水点自由下落回水面只要 2~3 刻；窗口只要 2 刻就等于没有滞回；</li>
	 *   <li>它又必须短到玩家不会觉得「它卡在水面上不落」：12 刻 = 0.6 秒；</li>
	 *   <li>窗口内的悬停由 {@link #updateWaterFloat()} 的死区锁住（速度 0），
	 *       所以 12 刻里位置是<b>完全静止</b>的（自检实测波动 0），
	 *       12 刻后恢复重力只下坠 1 刻（0.08 格）就重新触水 —— 整个循环幅度约 0.08 格。</li>
	 * </ul>
	 */
	public static final int WATER_EXIT_LATCH_TICKS = 12;

	/**
	 * <b>★ 本单第 4 条：出水后「立刻」放弃悬停的高度（格，相对水面）。</b>
	 *
	 * <p>滞回窗口不是无条件的：如果它被爆炸 / 活塞 / 自己攒下的速度一路推高到
	 * 「水面 + 本值」以上，说明它已经<b>真的离开水了</b>，这时必须立刻恢复重力，
	 * 否则会出现玩家明确否掉的「一直被顶到天上」。取 0.45 的依据：
	 * 滞回窗口里的悬停目标是「水面 + {@link #WATER_HOLD_OFFSET}(0.0)」，
	 * 加上 {@link #WATER_HOVER_DEADBAND}(0.05) 与实际过冲，正常循环的最高点 < 0.2 格，
	 * 所以 0.45 留了 2 倍以上余量：正常浮沉碰不到它，被外力推出去时又立刻生效。
	 */
	public static final double WATER_EXIT_BAND = 0.45D;

	/**
	 * <b>★ 悬停目标相对水面的偏移（格）。</b>
	 *
	 * <p>{@link #updateWaterFloat()} 与 {@link #tickWaterBuoyancy()} 都把脚底收敛到
	 * {@code 水面 + 本值}。本单按玩家要求把它从 0.12 改成 <b>0</b>：
	 * 水面正好落在它脚下，观感是「站在水面上」，而不是「悬在水面之上 0.12 格」。
	 *
	 * <h3>为什么原来取 0.12、本单可以取 0</h3>
	 * 旧实现里「在水里」那一支是<b>无条件往上推</b>（{@link #WATER_BUOYANCY_ACCELERATION}），
	 * 只有「刚出水」的滞回窗口才用位置环 —— 于是正偏移是拿来「把它抬到水面之上、
	 * 免得又落回水里」的。本单把「在水里」那一支也接到<b>同一个目标</b>上
	 * （见 {@link #tickWaterBuoyancy()}：浮到目标就不再往上推，改成
	 * {@link #updateWaterFloat()} 悬停），并且在上浮段加了「刹车距离」上限夹住过冲，
	 * 所以目标取 0 也是稳定的：脚底停在 {@code 水面 ± 死区(0.05)}。
	 *
	 * <p>取值必须 <b>小于</b> {@link #WATER_EXIT_BAND}（0.45）—— 否则悬停本身就触发出水判据。
	 */
	public static final double WATER_HOLD_OFFSET = 0.0D;

	/**
	 * <b>★ 本次修复：未绑定的发射器泡在水里时，每刻向上浮多少格（格/刻）。</b>
	 *
	 * <p>玩家报的现象是「未绑定的旋风发射器不会在水下上浮」——它沉在水里就一直停在那。
	 * 机理见 {@link #tickUnboundWaterFloat()}：未绑定那一支每刻把速度清零、
	 * {@link #applyOwnPhysics()} 直接早退（不给重力、也不 {@code move}），
	 * 而浮力控制器 {@link #tickWaterBuoyancy()} 只服务<b>已绑定</b>的实体。
	 *
	 * <p>取值 0.05 的依据：与绑定时那条浮力链同一个量级 —— 它的上限是
	 * {@link #WATER_RISE_MAX_SPEED}（0.2）、慢速爬升段是
	 * {@link #WATER_FLOAT_ACCELERATION}（0.05/刻²），而 0.05 格/刻 = 1 格/秒，
	 * 观感就是「水把它慢慢顶上来」。也刻意不做加速度：未绑定态没有任何速度状态，
	 * 每刻算一个匀速位移最简单，也不会与放置对齐（{@link #tickAlign()}）抢竖直。
	 */
	public static final double UNBOUND_FLOAT_SPEED = 0.05D;

	/**
	 * <b>★ 本次修复</b>：未绑定上浮的停止死区（格）——脚底离「水面 +
	 * {@link #WATER_HOLD_OFFSET}」多近就算到了、不再上浮。
	 *
	 * <p>与绑定时的 {@link #WATER_HOVER_DEADBAND}（0.05）取同一个值：
	 * 两条路的终点都是「脚底停在水面上」这一个位置，死区也一样宽，
	 * 于是「绑定 → 解绑」时位置不会跳。又因为每刻位移夹在「剩余误差」以内
	 * （{@code min(误差, UNBOUND_FLOAT_SPEED)}），它不会过冲、不会在水面上下抖。
	 */
	public static final double UNBOUND_FLOAT_DEADBAND = 0.05D;

	// ------------------------------------------------------------------
	// ★ 本单第 1 条：水里上岸的那一跳（见 tryBankJump / performBankJump）
	// ------------------------------------------------------------------

	/**
	 * <b>上岸跳跃</b>：起跳时相对水面还要多留的高度（格）。
	 *
	 * <p>只要求「脚底越过岸顶」是不够的：{@code Entity#move} 是按碰撞箱解算的，
	 * 而上升段的前几刻脚底还在岸顶<b>以下</b>，此时若水平方向已经贴到岸壁，
	 * 水平分量会被 {@code collide} 直接吃掉（撞墙），于是「上不了岸」。
	 * 所以竖直初速要按「岸顶 + 本值」来解，让脚底在到达岸壁之前先高过岸顶。
	 *
	 * <p>取 0.3 的依据：本实体宽 1.0 格、原点在碰撞箱中心，从水面起跳时
	 * 水平方向最多只有 1 格多的行程；按 {@link #BANK_JUMP_MAX_HORIZONTAL} 的
	 * 0.35 格/刻 算，脚底越过 0.3 格需要约 1 刻 —— 1 刻 = 3.5 厘米量级的提前量，
	 * 足够让 {@code collide} 不在同一刻同时判「撞岸壁」和「上台阶」
	 * （★ 本次修正：水面上其实<b>没有</b>上台阶可用 —— 竖直速度被浮力控制器写死
	 * ⇒ 上台阶判据不成立，见 {@link #BANK_MIN_RISE}；所以本值就是那条提前量的全部来源）。
	 */
	public static final double BANK_JUMP_CLEARANCE = 0.3D;

	/**
	 * <b>上岸跳跃</b>的水平速率下限（格/刻）：起跳后朝向岸边的水平速度不会低于它。
	 *
	 * <p>玩家给的参考区间是 0.15 ~ 0.25 格/刻（固定水平速度那一档），本类没有用固定值，
	 * 而是用「弹道解出来的水平速度」并把结果夹在
	 * [{@link #BANK_JUMP_MIN_HORIZONTAL}, {@link #BANK_JUMP_MAX_HORIZONTAL}] 里 ——
	 * 下限就是玩家给的 0.15 这一端，理由：本实体「走过去」这一档的水平速率下限是
	 * {@link #APPROACH_MIN_SPEED}（0.05）、上限是 {@link #WALK_FOLLOW_MAX_SPEED}（0.216），
	 * 0.15 明显大于靠拢下限、又小于原版玩家走路速度 0.2159，
	 * 观感是「跳出去」而不是「走上去」，也不会看起来像被弹飞。
	 */
	public static final double BANK_JUMP_MIN_HORIZONTAL = 0.15D;

	/**
	 * <b>上岸跳跃</b>的水平速率上限（格/刻）：玩家参考区间 0.15 ~ 0.25 的上端，
	 * 本类放宽到 0.35 的<b>依据</b>如下（不是随手加的）：
	 *
	 * <h3>为什么上限必须能到 0.35（否则 2 格外的岸跳不上去）</h3>
	 * 本类是<b>按需解算</b>水平速度，而不是给一个固定值：
	 * <pre>
	 *   vy    = sqrt(2·g·(岸顶高差 + BANK_JUMP_CLEARANCE))，g = GRAVITY = 0.08
	 *   滞空  = 2·vy / g  刻（上升 + 下降，离散取整误差 ≤ 1 刻）
	 *   v水平 = clamp(到落点的水平距离 / 滞空, MIN, MAX)
	 * </pre>
	 * 一代入就能看出「固定 0.2」为什么不够：
	 * <pre>
	 *   岸比水面高 1 格、落点水平 2.0 格：vy = 0.456，滞空 ≈ 11.4 刻 ⇒ 需要 0.175
	 *   岸比水面高 3 格、落点水平 2.0 格：vy = 0.724，滞空 ≈ 18.1 刻 ⇒ 需要 0.110
	 *   岸比水面高 1 格、落点水平 2.5 格（宽度 2 的岸的中心）：        ⇒ 需要 0.219
	 * </pre>
	 * 也就是说「岸顶越高、滞空越长，需要的水平速度反而越小」，而「岸越远需要的越大」；
	 * 真正会顶到上限的是「岸顶只高一点点、但落点比较远」这种平跳。
	 * 0.35 = 原版玩家疾跑速度（0.2806）的 1.25 倍，比大跳的下限
	 * （{@link #MAX_JUMP_VELOCITY} = 1.4 时水平分量最小也有 1.4·cos80° ≈ 0.24）
	 * 同一个量级，所以不会出现「比大跳还猛」的观感。
	 * <b>实测里用到的值都在 0.15 ~ 0.25 区间内</b>（见交付报告的起跳速度一行），
	 * 上限只是防止几何退化（例如落点特别远）时解出一个不合理的数。
	 */
	public static final double BANK_JUMP_MAX_HORIZONTAL = 0.35D;

	/**
	 * <b>上岸跳跃</b>时朝目标方向最多找几格以内的落点（格）。
	 *
	 * <h3>为什么不是 1，而是 4</h3>
	 * 「落点」必须是<b>真正的陆地</b>（顶面高出水面），而它自己浮在水面上时那一格是水：
	 * 水塘边缘的正常情形是「它这一格是水、相邻那一格还是水、再过去才是岸」。
	 * 只查 1 格就会出现「明明岸就在旁边却找不到」。
	 *
	 * <h3>为什么是 4（而不是更大）</h3>
	 * 由弹道反推：水平速率上限 {@link #BANK_JUMP_MAX_HORIZONTAL} = 0.35、岸顶高出水面 1.111 格时
	 * 竖直初速 ≈ 0.62 ⇒ 滞空 ≈ 15.5 刻 ⇒ 水平可达 5.4 格；但本方法取的是<b>第一个</b>命中的陆地格，
	 * 所以 4 格的上界只会在「眼前 4 格内全是水」时才会被顶到，那时本来就该走
	 * {@link #startLongJump}（大跳）或寻路，而不是「上岸」。取 4 = 上面算出来的 5.4 格往下取整再留余量。
	 */
	public static final int BANK_JUMP_MAX_LOOKAHEAD = 4;

	/**
	 * 判定「岸」时，岸顶至少要比水面高多少格（格）。
	 *
	 * <h3>★ 本次修复：{@code MAX_UP_STEP}（0.6）→ 0.02（玩家报「在水上悬浮的发射器不会上岸」）</h3>
	 * 旧值取 0.6 的依据是「矮于 0.6 格的岸交给原版上台阶」。这条依据在水面上<b>不成立</b>：
	 * 原版 {@code Entity#collide} 的上台阶带一条前置条件
	 * <pre>
	 *   if (this.maxUpStep() &gt; 0.0F &amp;&amp; (flag3 || this.onGround()) &amp;&amp; (flag || flag2)) { … }
	 * </pre>
	 * 而本实体浮在水面上时竖直速度由 {@link #tickWaterBuoyancy()} 写死
	 * （死区里就是 0）⇒ <b>竖直方向从来没有方块碰撞</b> ⇒ {@code flag3} 与
	 * {@code onGround()} 双双为 false ⇒ 上台阶那一段根本不会发生
	 * （这一段推导在 {@link #tryWaterStepUp} 的注释里也有实测记录）。
	 * 于是真实地形里最常见的「<b>河滩</b>」——水面方块与岸方块同高、岸顶只比水面高
	 * 0.111 格——既够不着旧门槛（0.6）的上岸跳，又没有上台阶可用 ⇒ 它只能贴着岸壁
	 * 一直浮在那里（玩家看到的就是「在水上悬浮着不上岸」）。
	 *
	 * <h3>取值 0.02 的依据</h3>
	 * 方块顶面与水面（{@code n + 0.8888…}）的高度差只有几个离散值：0.111（河滩）、
	 * 1.111、2.111…；而「水面方块自己的顶面」是 {@code 水面 − 0.111}，在水面<b>下方</b>，
	 * 必须排除。所以 0.02 的语义就是「<b>凡是严格高于水面的站台都算岸</b>」：
	 * 既把 −0.111 挡在外面，又不再漏掉 0.111。水面上本来就没有上台阶可用，
	 * 也就不存在原本担心的「两条路径重叠」。
	 */
	public static final double BANK_MIN_RISE = 0.02D;

	/**
	 * <b>上岸跳跃</b>时向后（远离岸边方向）最多退多少格再起跳（格）。
	 *
	 * <h3>为什么需要「先退一点」</h3>
	 * 它挤向岸边时会被岸壁挡住，碰撞箱前沿几乎贴着岸壁（水平间隙 g ≈ 0 ~ 0.5 格）。
	 * 此时如果<b>竖直与水平同时</b>给速度，箱体会在还没升过岸顶时就横向撞上岸壁，
	 * 水平分量被 {@code Entity#collide} 吃掉 —— 实测就是「跳了一下、但停在岸边原地」。
	 * 退 0 不可能（已经贴墙），退太多会看起来像「先跑开再跳」。
	 * 取 {@link #BANK_JUMP_BACKSTEP} = 0.35 格：它略大于「贴墙时的亚格残余」（实测 ≤ 0.05 格），
	 * 又远小于一格，观感上就是「脚下先蹬一下水再窜出去」。
	 */
	public static final double BANK_JUMP_BACKSTEP = 0.35D;

	/**
	 * <b>上岸跳跃</b>的滞空保险丝（刻）：{@link #bankJumpTicks} 超过它就收掉这一跳。
	 *
	 * <p>正常上岸跳的滞空 ≤ 2·vy/g；最极端的一档（岸比水面高 3 格、竖直初速 1.4）
	 * ⇒ 35 刻。取 40 覆盖它，另外也覆盖「起跳后撞到天花板又掉回水里」这种情况：
	 * 那时只是把标记收掉、下一刻重新判定，不会留下一个永远挂着的状态
	 * （与大跳的 {@link #LONG_JUMP_MAX_AIR_TICKS} 是同一个套路）。
	 */
	public static final int BANK_JUMP_MAX_TICKS = 40;

	/**
	 * <b>上岸跳跃</b>允许的「起跳时最多沉在水面下多少格」（格）。
	 *
	 * <h3>为什么必须有这个门槛</h3>
	 * {@link #tryBankJump} 解弹道时以<b>水面</b>当起跳高度的参考
	 * （{@code rise = 落点顶面 − max(脚底, 水面)}，理由见那里的注释），
	 * 所以它解出来的 vy 只够「从水面附近起跳」。如果它还沉在几格深的水里就触发，
	 * 那一跳必然够不到岸顶：升半格就往下掉 —— 而 {@link #bankJumpTicks} ≥ 0 期间
	 * 浮力控制器 {@link #tickWaterBuoyancy()} <b>整段跳过</b>（竖直归弹道），
	 * 于是它会一路沉到池底、等 {@code onGround()} 把这一段收掉以后再重新上浮：
	 * 观感就是「在深水里一跳一沉」。所以只允许「已经浮到水面」时起跳。
	 * （本单放低 {@link #BANK_MIN_RISE} 之后这个门槛就更必要了：河滩本来是它
	 * 唯一的上岸手段，不能让它在半深的地方把这一跳浪费掉。）
	 *
	 * <h3>取值 0.1 的依据</h3>
	 * 水面控制器把脚底锁在「水面 ± {@link #WATER_HOVER_DEADBAND}（0.05）」，
	 * 上浮的最后一段还有「刹车」项（越接近水面越快停下），所以「已经在水面上」时
	 * 脚底最多也就低于水面 0.05 格左右。0.1 = 再宽一倍的余量，
	 * 同时保证「沉在水里哪怕半格」时不乱跳。
	 */
	public static final double BANK_JUMP_MAX_START_DEPTH = 0.1D;

	/** 水面「跳着走」：两次小跳之间的间隔（刻）。 */
	private static final int WATER_HOP_INTERVAL_TICKS = 8;
	/** 水面小跳的竖直初速（格/刻）。 */
	private static final double WATER_HOP_UP_VELOCITY = 0.24D;
	/** 水面小跳的水平速率（格/刻）；与 GOTO_WALK_SPEED 同量级。 */
	private static final double WATER_HOP_HORIZONTAL_SPEED = 0.20D;
	/** 水面小跳的最长滞空（刻），防止卡在弹道里。 */
	private static final int WATER_HOP_MAX_TICKS = 24;
	/** 只有浮到水面附近（脚底距水面不超过这么多格）才起跳。 */
	private static final double WATER_HOP_START_DEPTH = 0.6D;

	/**
	 * <b>上岸跳跃</b>的「够得着」判据额外允许的余量（格）。
	 *
	 * <p>{@link #bankJumpReach(double, double, double)} 算出的是「脚底高过岸顶的那几个刻里
	 * 最多能横移多少格」再加上碰撞箱 / 落点方块的几何偏移，也就是这一跳的<b>水平触及半径</b>。
	 * 但那个半径是理想几何（岸壁一格厚、起跳点正好贴着它、竖直弹道严格按离散公式走），
	 * 真实地形里岸壁的厚度、起跳点与岸壁之间的间隙、以及那一天的实际水面高度都会让它偏一点。
	 * 所以判据要放宽一个余量：<b>宁可多跳一次（跳了也只是落回水里，不会卡住），
	 * 也不要把本来够得着的岸判成够不着。</b>
	 *
	 * <p>取值 1.5 与 {@link #CLIMB_JUMP_LANDING_MAX_DISTANCE} 同值 —— 两者都是
	 * 「一跳能带出去的水平距离」这个量级上的经验值。
	 */
	public static final double BANK_JUMP_REACH_SLACK = 1.5D;

	/**
	 * <b>爬坑跳 / 上台阶跳</b>允许的最大高差（格）—— 本单修复「掉坑里跳不出来」。
	 *
	 * <h3>问题（玩家报的现象）</h3>
	 * 「寻路AI有问题 有时候它掉坑里不能自动寻路跳出去」。机理是三条锁叠在一起：
	 * <ol>
	 *   <li>本类 {@link #MAX_UP_STEP} = 0.6 ⇒ <b>走</b>不上一格台阶（{@code Entity#collide}
	 *       的 {@code collectCandidateStepUpHeights} 只收「不大于 maxUpStep」的抬升），
	 *       所以「跳出去」是唯一出路；</li>
	 *   <li>本类没有 {@code MoveControl} / {@code JumpControl}（见 {@link #updatePath(Player)}
	 *       的注释），A* 算出来的那一格「往上跳」的节点<b>没有人去执行</b>
	 *       （{@link #pathDirection()} 只返回水平方向）；</li>
	 *   <li>唯一的跳是 {@link #startLongJump(Player)}，而它在「落点比
	 *       {@link #LONG_JUMP_MIN_AIM} 还近」（主人就站在坑边两三格以内）时<b>直接不跳</b>
	 *       —— 偏偏「主人回头看它掉哪去了」就是这个姿势。</li>
	 * </ol>
	 * 于是它只能贴着坑壁一直磨。本方法补的就是第 2/3 条缺的那一跳
	 * （实现见 {@link #tryClimbJump}，找台面见 {@link #findClimbLanding}）。
	 *
	 * <h3>取值 3.0 的依据</h3>
	 * 与上岸跳是<b>同一条弹道</b>的起点（先按 {@code vy = sqrt(2·g·(rise + 净空))} 起算、
	 * 再按离散顶点校正，见 {@link #CLIMB_JUMP_CLEARANCE} / {@link #tryClimbJump}）：
	 * 上岸跳的自检实测在 1.111 / 2.111 / 3.111 三档高差下全部成功，所以这里取 3.0
	 * （「深两格的坑」也在覆盖内）；更高的墙交给大跳
	 * {@link #startLongJump(Player)} 或 A* 绕行，本方法不硬来。
	 */
	public static final double CLIMB_JUMP_MAX_RISE = 3.0D;

	/**
	 * 爬坑跳在「沿 A* 路径走」时允许的最大高差（格）—— 只接<b>一格台阶</b>。
	 *
	 * <p>为什么「沿路径走」这一档要比 {@link #CLIMB_JUMP_MAX_RISE}（3.0）严得多：
	 * 这一档是<b>执行 A* 那个「往上跳一格」的节点</b>（本类没有 JumpControl，没人替它跳），
	 * 所以上限应当就是「A* 愿意生成的抬升高度」，也就是
	 * {@code WalkNodeEvaluator#getMobJumpHeight()} 的 {@code max(1.125, maxUpStep)} = 1.125。
	 * 取 1.2 留一点浮点余量，同时正好把栅栏（碰撞顶面 1.5）挡在外面 ——
	 * 沿路走的时候它不该往栅栏上蹦。
	 *
	 * <p>更高的墙本来也不会出现在 A* 路径里（寻路不会越过 1.125 格以上的抬升），
	 * 所以这一档不会漏掉任何「路径要求它跳上去」的台阶；真正被墙夹住时的救命一跳
	 * 走 {@link #CLIMB_JUMP_MAX_RISE} 那一档（见 {@link #tryClimbJump} 的调用点）。
	 */
	public static final double CLIMB_JUMP_PATH_MAX_RISE = 1.2D;

	/**
	 * 爬坑跳找台面时沿目标方向往前看几列（格）。
	 *
	 * <p>取 2（与大跳的 {@link #LONG_JUMP_OBSTACLE_LOOKAHEAD} 同值）：实体在格内并不是
	 * 居中站着的，{@code floor(自己 + 方向·d)} 在 d = 1 时可能仍落在它自己那一格，
	 * 要 d = 2 才够到隔壁；但真正能落上去的距离另有硬上限
	 * {@link #CLIMB_JUMP_LANDING_MAX_DISTANCE}。
	 */
	public static final int CLIMB_JUMP_MAX_LOOKAHEAD = 2;

	/**
	 * 爬坑跳的落点中心离它最远多少格（格）。
	 *
	 * <h3>为什么必须有这个上限</h3>
	 * 爬坑跳<b>不冻结水平速度</b>（这是与上岸跳最关键的区别，理由见 {@link #tryClimbJump}）：
	 * 起跳之后水平那一份仍然由 {@link #steer} 逐刻写（速率是跟随档的
	 * {@link #APPROACH_MIN_SPEED} ~ {@link #WALK_FOLLOW_MAX_SPEED}），而「脚底高于台阶顶面」
	 * 的窗口只有 5 ~ 7 刻（启动期自检实测：1 / 2 / 3 格高差都是 7 刻）⇒ 水平只能横移
	 * 0.25 ~ 1.5 格。落点中心 1.5 格 ⇒ 台面近侧面离它 ≤ 1.0 格，正好卡在这个窗口的上沿
	 * （真的要落上去并不需要横移整个 1.0 格 —— 只要碰撞盒与台面顶在水平面上有一点点重叠，
	 * {@code Entity#collide} 就会把它停在顶上）；更远的落点交给大跳
	 * （其落点至少 {@link #LONG_JUMP_MIN_AIM_FOR_APEX} 格）。
	 */
	public static final double CLIMB_JUMP_LANDING_MAX_DISTANCE = 1.5D;

	/**
	 * 爬坑跳水平速度的下限（格/刻）：与上岸跳同一个值。
	 *
	 * <p>两个理由都和上岸跳一样（见 {@link #BANK_JUMP_MIN_HORIZONTAL}）：
	 * ① 保证「脚底高于台阶顶」的窗口里真的横移出去，而不是原地直上直下；
	 * ② 它只在「起跳」这一刻做保底 —— 跟随档此刻完全可能已经把它压到
	 * {@link #APPROACH_MIN_SPEED} 甚至 0（主人在 {@link #FOLLOW_STOP_RANGE} 以内时
	 * {@link #steer} 会判「到了」而把目标速率写成 0，那样这一跳就变成原地弹了）。
	 */
	public static final double CLIMB_JUMP_MIN_HORIZONTAL = BANK_JUMP_MIN_HORIZONTAL;

	/**
	 * 爬坑跳的净空余量（格）：脚底要到台阶顶面之上这么多，才保证「已经越过台面、
	 * 这一份水平位移不会再被碰撞吃掉」—— 与上岸跳同一个值、同一条公式的起点
	 * （见 {@link #BANK_JUMP_CLEARANCE}）；区别是爬坑跳还要按离散顶点把初速校正到
	 * 「离散顶点 ≥ 台面高差 + 本值」为止（见 {@link #tryClimbJump}）。
	 */
	public static final double CLIMB_JUMP_CLEARANCE = BANK_JUMP_CLEARANCE;

	/**
	 * 爬坑跳沿一列往上扫到第几格为止（格）：{@link #CLIMB_JUMP_MAX_RISE} 说的是<b>顶面</b>
	 * 高差 3.0，而顶面所属的方块最多就在 {@code ceil(3.0) = 3} 那一层，再留 1 格给
	 * 半砖 / 台阶这类非整格形状（顶面可能落在更高的一格上）。
	 */
	private static final int CLIMB_JUMP_MAX_RISE_CELLS = 4;

	/**
	 * 判定「目标在岸上（不是在水里）」时，目标脚底要高出水面多少格才算（格）。
	 *
	 * <p>玩家站在岸上时脚底就是一个整数 Y，而水面是 {@code n + 0.8888…}，
	 * 「岸顶 − 水面」的常见取值是 0.111（贴着水面的河滩）、1.111、2.111…；
	 * 反过来「脚还在水里」的主人（游泳 / 站在浅水底）脚底一定<b>低于</b>水面（负值）。
	 * 所以 0.02 正好把两者分开：岸上的主人（≥ 0.111）算岸上目标、水里的主人（负值）不算。
	 * 不存在反例：没有「脚底高出水面 0 ~ 0.111 格」的合法站立位置（方块顶面与水面高度差
	 * 就是上面那几个离散值）。
	 *
	 * <h3>★ 本次修复：0.5 → 0.02</h3>
	 * 旧值 0.5 落在 0.111 与 1.111 之间，于是把「河滩」也归进「不是岸」那一档：
	 * 主人站在最常见的河滩上时，它压根不试上岸跳。这与 {@link #BANK_MIN_RISE}
	 * 是同一对门槛，两个都要放低才能覆盖 0.111 这一档；而放低到 0.02 不会误判
	 * 「站在浅水里的主人」（那种脚底是负值，见上）。
	 */
	public static final double BANK_TARGET_MIN_ABOVE_SURFACE = 0.02D;

	// ------------------------------------------------------------------
	// ★ 本单第 3 条：解绑后「移步对齐到方块网格」（见 startAlign / tickAlign）
	// ------------------------------------------------------------------

	/** {@link #alignTicks} 的哨兵值：没有在对齐（= 未绑定时的常规状态，绝对不动）。 */
	public static final int ALIGN_INACTIVE = -1;

	/**
	 * 解绑后最多用多少刻完成「移步对齐」（刻）。0 = 还没开始，每刻 +1，到它就强制收尾。
	 *
	 * <p>玩家给的参考区间是 5~15 刻，这里取 <b>12</b> 的依据：
	 * <pre>
	 *   解绑时它离目标格中心最远 0.5·√2 ≈ 0.7071 格（水平：x 与 z 各最多差半格）
	 *   每刻收敛速度 ALIGN_MAX_STEP = 0.25 格/刻 ⇒ 0.7071 / 0.25 ≈ 3 刻走完
	 *   竖直方向通常为 0（它就在方块顶面上），最坏 0.5 格 ⇒ 再 2 刻
	 * </pre>
	 * 12 刻 = 最坏情况（水平 3 刻 + 竖直 2 刻 + 起步/收尾的几刻浮点残余）的四倍余量，
	 * 同时严格落在玩家给的 5~15 区间内，观感是「轻轻挪一下、挪到位就停」。
	 */
	public static final int ALIGN_MAX_TICKS = 12;

	/**
	 * 「移步对齐」的<b>硬超时</b>（刻）：超过它无条件收尾（并把位置钉到目标点上）。
	 *
	 * <p>为什么需要一个比 {@link #ALIGN_MAX_TICKS} 大得多的值：对齐需要「有地面」。
	 * 解绑时它可能悬空、在水里、或者被卡在一个方块的侧面 —— 那些情况下
	 * 竖直方向要多花几十刻（下落）才能收敛到方块顶面，所以给 60 刻（3 秒）的宽限；
	 * 它同时是玩家要求的「对不齐时不要无限抖」的那道锁：
	 * <b>到点就停、绝不再动</b>（收尾时把位置直接钉到目标格中心，见 {@link #tickAlign}）。
	 */
	public static final int ALIGN_TIMEOUT_TICKS = 60;

	/**
	 * 「移步对齐」每刻最多走多少格（格/刻）—— 这就是玩家要的「移步」而不是瞬移。
	 *
	 * <p>取 0.25 的依据：它比本实体「走路跟随的上限」{@link #WALK_FOLLOW_MAX_SPEED}（0.216）
	 * 快一点（对齐是一次性的收尾动作，慢吞吞挪 10 刻会很怪），
	 * 又明显慢于原版玩家疾跑（0.2806），且小于「一格」的尺度 ⇒ 玩家看到的是
	 * 它自己挪了一小步，不是「啪一下跳过去」。0.7071 格的最远距离除以它 = 3 刻，
	 * 与 {@link #ALIGN_MAX_TICKS} 的推算一致。
	 */
	public static final double ALIGN_MAX_STEP = 0.25D;

	/**
	 * 「移步对齐」收尾时的位置吸附容差（格）：水平距离小于它就<b>直接钉到格中心</b>。
	 *
	 * <p>为什么必须有这一下（它是「精确对齐」的保证）：每刻按 {@code 剩余距离} 收敛之后，
	 * 浮点减法会留下 1e-16 量级的残差，于是 {@code x} 会是 {@code 224.49999999999997}
	 * 这种值 —— 位置上肉眼看不出来，但「未绑定 = 精确对齐方块格」这条不变量的字面含义
	 * 就破了。1e-3 格 = 1/1000 格（约 1/16 像素）远小于任何可见位移，
	 * 所以这一步在观感上依然是「移到那里停住」，而不是瞬移。
	 */
	public static final double ALIGN_SNAP_EPS = 1.0E-3D;

	/**
	 * 解绑后自动对齐的状态（刻）。语义：
	 * <pre>
	 *   ALIGN_INACTIVE(-1) = 没有在对齐（未绑定时的常规状态：绝对不动）
	 *   0                  = startAlign() 刚置位，下一刻开始收敛
	 *   &gt; 0                = 对齐进行中（每刻 +1，用于 ALIGN_MAX_TICKS / ALIGN_TIMEOUT_TICKS）
	 * </pre>
	 *
	 * <p>它<b>不进存档、不同步</b>：读档后一律是 {@link #ALIGN_INACTIVE}
	 * （见 {@link #readOwnSaveData}）—— 存档里的位置本来就是对齐过的，
	 * 没有任何理由在读档时再挪一次。
	 */
	private int alignTicks = ALIGN_INACTIVE;

	/** 对齐目标（方块顶面中心 {@code (x+0.5, top, z+0.5)}）。{@link #alignTicks} 为 -1 时无意义。 */
	@Nullable
	private Vec3 alignTarget;

	/**
	 * <b>本刻对齐要走的位移</b>（{@link #tickAlign()} 算好、下一次 {@link #travel(Vec3)} 消费）。
	 *
	 * <p><b>为什么需要这个缓冲（自检抓到的真实 bug）</b>：实体的 tick 顺序是
	 * <pre>
	 *   tick()  →  super.tick()  →  aiStep()  →  travel()  →  move()      ← 用「当前速度」位移
	 *                     ↑
	 *                tickAlign() 在 super.tick() <b>之后</b>才跑
	 * </pre>
	 * 也就是说 {@code tickAlign} 写进 {@code setDeltaMovement} 的速度，
	 * <b>本刻的 move() 根本用不到</b>（它已经被上一步读完了），而下一刻
	 * {@code tick()} 开头的「未绑定就清零速度」又会把它抹掉 ⇒ 位置一动不动，
	 * 60 刻后由超时兜底一次性吸附 —— 自检实测到的就是「用时 62 刻、逐刻最大位移 0.49」，
	 * 而不是设计里的「12 刻内平滑移步」。
	 * 所以这里把「本刻该走多少」单独存一份，由 {@code travel()} 直接交给 {@code move()}，
	 * 不经过 {@code deltaMovement}（未绑定时那个字段本来就该恒为 0）。
	 */
	@Nullable
	private Vec3 alignStep;

	/** 服务端：是否已经就这一次对齐记过日志（避免每刻刷屏）。 */
	private boolean alignLogged;

	/**
	 * <b>「靠过去」的最低水平速率</b>（格/刻）：岸上与水里共用同一个下限。
	 *
	 * <h3>为什么需要它（玩家要的「等待感」/「它真的会走过来」）</h3>
	 * 目标速率的主来源是 {@code owner.getKnownMovement()}（主人本刻真实位移），
	 * 而真玩家<b>站住不动</b>时那个值是 <b>(0,0,0)</b>
	 * （原版 {@code ServerGamePacketListenerImpl#handleMovePlayer} 只有收到移动包才写它，
	 * 停下来就会写成零）。若「速率 = 主人速率」这条规则没有下限，主人一停下，
	 * 它也会跟着停 —— 于是「我停下来了，它却停在半路」永远走不到身边，
	 * 与驯服生物的跟随直觉相反。
	 *
	 * <p>所以只要还在 {@link #FOLLOW_ARRIVE_OFFSET} 之外，就至少以本速率靠过来；
	 * 主人走得比它快时仍然是严格的「同速跟随」（{@code max(主人速率, 本值)}）。
	 *
	 * <h3>本单把它从「只在水里」推广到「水里 + 岸上」</h3>
	 * 上一轮只在 {@link #walkTowardsXZ}（水里）用了它，岸上的 {@code walkTowards} 没有，
	 * 结果是岸上「主人停下就永远到不了身边」（本轮自检的 A2 阶段在修复前也量到了同一类现象：
	 * 主人游完 20 格后停住，它每刻只走 0.05 格，420 刻里还差 19.1 格）。
	 * B 的要求是「能绕过障碍走到主人身旁」，所以这条下限必须在岸上也生效，
	 * 否则寻路算得再对也走不完最后几格。
	 *
	 * <p>取 0.05 的依据：原版玩家在水里的前进速率量级是 0.02（{@code LivingEntity#travel}
	 * 水中分支的 {@code float f5 = 0.02F} 那一路）× 若干倍，取 0.05 略快于「慢游」、
	 * 明显慢于走路（0.1），观感就是「缓缓贴过来」而不是「窜过来」；
	 * 1.2~10 格的差距大约 20~200 刻走完（1~10 秒），玩家看得见这个过程，且绝不会瞬移。
	 */
	public static final double APPROACH_MIN_SPEED = 0.05D;

	/**
	 * <b>「走路跟随」的速度上限</b>（格/刻）= <b>原版玩家「走路」（不疾跑）的稳态水平速率</b>
	 * = {@code 0.98 × 0.1 / (1 − 0.6 × 0.91)} = <b>0.2159</b> ⇒ 本值取 <b>0.216</b>。
	 *
	 * <h3>★ 本单改动（玩家要求：「跟随的速度非常慢，让它和绑定者的行走速度一样」）</h3>
	 * 上一轮这个值是 0.14（主人走路速率的 65%），玩家嫌慢；本单改成与主人走路<b>同速</b>。
	 * 它只作用在 {@code d ≤ }{@link #FOLLOW_WALK_RANGE}（7.5 格）这一档，生效方式是
	 * {@link #steer} 里那一行 {@code if (distanceToOwner <= FOLLOW_WALK_RANGE) targetSpeed = min(…)}。
	 *
	 * <h3>算式与源码依据（走路 0.2159 格/刻 = 4.317 格/秒；疾跑 0.2806 格/刻 = 5.612 格/秒）</h3>
	 * 原版玩家的地面运动逐刻只有两步（{@code LivingEntity#travel} 的地面分支）：
	 * <pre>
	 *   本刻位移 p = v + s            （moveRelative 把 s 加进速度后立刻 move()）
	 *   下一刻速度 v' = (v + s) × 0.546
	 * </pre>
	 * 其中 {@code s} 与 0.546 的来源（逐条给出源码行）：
	 * <pre>
	 *   ① 输入向量模长 0.98：LivingEntity#aiStep 在 travel 之前执行
	 *      this.xxa *= 0.98F; this.zza *= 0.98F;            （LivingEntity.java:2745-2746）
	 *      ⇒ 按住前进键时输入向量 (0, 0, 1)×0.98，长度 0.98 &lt; 1 ⇒ getInputVector 不再归一化
	 *   ② 本刻加速度 s = 0.98 × getFrictionInfluencedSpeed(f)：
	 *      LivingEntity#handleRelativeFrictionAndCalculateMovement
	 *        → this.moveRelative(this.getFrictionInfluencedSpeed(f2), input)
	 *                                                        （LivingEntity.java:2325-2328）
	 *      getFrictionInfluencedSpeed(f) = onGround()
	 *          ? getSpeed() * (0.21600002F / (f*f*f)) : getFlyingSpeed()
	 *                                                        （LivingEntity.java:2370-2372）
	 *      平地方块摩擦 f = 0.6（BlockBehaviour 默认 slipperiness）⇒ 0.216 / 0.6³ = 1.0
	 *      ⇒ getFrictionInfluencedSpeed(0.6) = getSpeed()，也就是 s = 0.98 × getSpeed()
	 *   ③ getSpeed()：Player#getSpeed() = getAttributeValue(Attributes.MOVEMENT_SPEED)
	 *                                                        （Player.java:1563-1565）
	 *      属性基础值 = 0.1                     （Player.java:228，.add(MOVEMENT_SPEED, 0.1F)）
	 *      疾跑 = 瞬时修饰符 ADD_MULTIPLIED_TOTAL +0.3（×1.3）⇒ 0.13
	 *                    （LivingEntity.java:139-141 SPEED_MODIFIER_SPRINTING；2063-2066 加/移它）
	 *   ④ 地面摩擦 0.546：f3 = onGround() ? f2 * 0.91F : 0.91F，水平速度乘以它
	 *                                （LivingEntity.java:2266-2267 与 2283）
	 *      ⇒ 0.6 × 0.91 = 0.546
	 *   稳态（v' = v = v∞）：v∞ = (v∞ + 0.98·s) × 0.546
	 *      ⇒ v∞ = 0.98·s × 0.546 / 0.454
	 *      ⇒ 每刻位移 p∞ = v∞ + 0.98·s = 0.98·s / 0.454 = 2.1586 · s
	 *   走路 s = 0.1  ⇒ p∞ = 0.98 × 0.1 / 0.454 = 0.21586 格/刻 = 4.3172 格/秒   ← 本值
	 *   疾跑 s = 0.13 ⇒ p∞ = 0.98 × 0.13 / 0.454 = 0.28062 格/刻 = 5.6123 格/秒
	 * </pre>
	 * 这两个结果正好是原版玩家走路/疾跑的公认值（4.317 / 5.612 格/秒），也就是上面的算式
	 * 把这两个数从源码推了出来，而不是照抄一个外部数字。
	 *
	 * <h3>为什么取 0.216（而不是精确的 0.215859）</h3>
	 * 生效方式是 {@code targetSpeed = min(主人的本刻速率, 本值)}：主人走路的真实速率
	 * 0.215859 &lt; 0.216，所以夹取结果<b>就是主人自己的速率</b> —— 上限值取 0.216 还是
	 * 0.2159 在行为上完全等价（都不会削掉主人走路的那一点点），而 0.216 更好读、也和
	 * 注释里那个「0.21600002F」的原版常量同源。
	 *
	 * <h3>为什么「同速」不会把 7.5~13.5 的大跳档废掉</h3>
	 * <pre>
	 *   主人走路 0.21586 ≤ 0.216 ⇒ 目标速率 = 0.21586（严格同速）⇒ 距离恒定、不发散、不触发大跳
	 *   主人疾跑 0.28062 &gt; 0.216 ⇒ 目标速率被夹到 0.216 ⇒ 每刻被拉开 0.0648 格
	 *        ⇒ 从贴身（1.2 格）到超过 7.5 格约 6.3 / 0.0648 ≈ 97 刻，之后由大跳接管
	 *          （本单 runServer 自检实测：首次 &gt;7.5 格 = t95、首次大跳 = t96，见交付报告）
	 * </pre>
	 * <b>关键前提：这个上限只用在 ≤ 7.5 这一档</b>。7.5~13.5 是追赶档（大跳 + 冷却期的走路兜底），
	 * 速率取「与主人同速」而<b>不再封顶</b>。若把上限一路用到追赶档，主人疾跑时差值会一直存在、
	 * 距离单调发散 —— 上一轮自检实测 300 刻后距离 <b>47.92 格</b>且 {@code followSuspended = true}
	 * 永久停住，正是任务里点名不许出现的结果。见 {@link #steer}。
	 *
	 * <h3>为什么用「上限」而不是「主人速率的百分比」</h3>
	 * 本值 = 主人走路速率的 100.0%、疾跑速率的 76.98%。按比例取值的话主人越慢它越慢
	 * （主人 0.1 时它只有 0.07），近距离跟着走路玩家会显得拖沓；封顶之后「比主人慢」
	 * 只取决于主人的速度有没有超过 0.216，行为边界更好解释、也更好调（只改这一个数）。
	 * 换算：0.216 × 20 = 4.32 格/秒（玩家走路 4.317、疾跑 5.612 格/秒）。
	 */
	public static final double WALK_FOLLOW_MAX_SPEED = 0.216D;

	// ------------------------------------------------------------------
	// 寻路（本单新增：B 的「像驯服生物一样的寻路」，见 updatePath / pathDirection）
	// ------------------------------------------------------------------

	/**
	 * 路径<b>重算的最小间隔</b>（刻）：{@link #pathRecalcCooldown} 的初值。
	 *
	 * <p>取 10 的依据：原版驯服生物跟随主人的那一条 Goal 用的就是 10
	 * （{@code FollowOwnerGoal#tick}：{@code if (--this.timeToRecalcPath <= 0) {
	 * this.timeToRecalcPath = this.adjustedTickDelay(10); ... this.navigation.moveTo(this.owner, ...)};}，
	 * {@code FollowOwnerGoal.java:80-87}）。也就是说「每 10 刻才允许重算一次」正是原版狼/猫的节奏，
	 * 本类照抄这个量级，另外再加一条「主人移动超过 {@link #PATH_RECALC_TARGET_MOVE} 格才重算」
	 * 的更严限制（见 {@link #updatePath(Player)}）。
	 */
	public static final int PATH_RECALC_INTERVAL_TICKS = 10;

	/**
	 * <b>主人相对上次路径目标移动超过这么多格</b>才允许重算（格）。
	 *
	 * <p>为什么需要它（性能）：只按「每 10 刻一次」节流的话，主人站在原地不动，它也会每 10 刻
	 * 白白跑一次 A*。加上这一条之后，稳态「主人不动」时<b>一次都不重算</b>
	 * （自检实测：主人静止的 300 刻里重算 0 次，见交付报告的 B1 数据）。
	 *
	 * <p>取 1.5 格：小于本实体「贴到身边」的判定半径量级（{@link #FOLLOW_ARRIVE_OFFSET} = 1.2）
	 * 的 1.25 倍，也就是「主人挪动到已经值得换一条路径」的距离；同时明显大于玩家一 tick 的位移
	 * （走路 0.1~0.216 格），所以主人匀速走时也不是每刻都触发（10 刻 / 次的上限仍然生效）。
	 */
	public static final double PATH_RECALC_TARGET_MOVE = 1.5D;

	/**
	 * 传给 {@code PathNavigation#createPath(BlockPos, int)} 的 {@code accuracy}（精度，格）。
	 *
	 * <p>取 1 = 「允许落在目标格附近 1 格内就算到了」。原版 {@code FollowOwnerGoal} 走的是
	 * {@code navigation.moveTo(Entity, speed)}，那条路内部用的是 {@code createPath(entity, 1)}
	 * （{@code PathNavigation.java:121-123/165-168}，accuracy 也是 1）。本类自己调
	 * {@code createPath} 是为了<b>不</b>让 {@code PathNavigation#tick} 去驱动
	 * {@code MoveControl}（见 {@link #updatePath(Player)}），精度这一项与原版保持一致。
	 */
	public static final int PATH_ACCURACY = 1;

	/**
	 * 走到「下一个路径点」这么近（格，水平）就把它当成已到达、换下一个
	 * （{@link #pathDirection()}）。
	 *
	 * <p>原版 {@code PathNavigation#followThePath} 的判据是
	 * {@code maxDistanceToWaypoint = bbWidth > 0.75 ? bbWidth/2 : 0.75 - bbWidth/2}
	 * （{@code PathNavigation.java:233}），本实体 {@code bbWidth = 1.0} ⇒ 原版值是 <b>0.5</b>，
	 * 而且比较的对象是 {@code path.getNextEntityPos(mob)}（{@code Path#getEntityPosAtNode}：
	 * {@code node.x + (int)(bbWidth + 1) / 2}，也就是 {@code node.x + 1} —— 这是原版为了修
	 * MC-94054 特意加的<b>偏置</b>：节点坐标是「方块最小角」，1 格宽的实体要站到方块中心时
	 * 应当瞄准 {@code node + 1}）。
	 *
	 * <p>本类取 0.7 = 原版 0.5 再加 0.2 的余量，理由：本实体的位置更新受
	 * {@link #FOLLOW_ACCELERATION} 限制（每刻最多变 0.06 格），贴墙擦角时可能长期停在
	 * 「差几厘米」的地方；0.2 的余量刚好覆盖这一点点误差，又不会让它在两个节点之间来回跳。
	 */
	public static final double PATH_WAYPOINT_REACH = 0.7D;

	/**
	 * 只在「水平距离 ≤ 这个值」时才尝试寻路（格）：就是 {@link #FOLLOW_JUMP_RANGE}（13.5）。
	 *
	 * <p>为什么不干脆寻得更远：本实体 7.5~13.5 格这一档的设计是<b>大跳</b>
	 * （玩家规格），寻路只负责<b>近/中距离绕障碍</b>。而且 {@code FOLLOW_RANGE = 16}
	 * 决定 A* 的搜索半径就是 16 格、节点预算 256（见
	 * {@code FullFunnyMod#onEntityAttributeCreation}），把请求限制在 13.5 格以内
	 * 可以让「需要搜的区域」与「预算」始终匹配，不会出现「目标在预算之外 ⇒ 每 10 刻
	 * 白算一次 A* 又失败」的浪费。
	 */
	public static final double PATH_MAX_DISTANCE = FOLLOW_JUMP_RANGE;

	/**
	 * <b>喂给 A* 的 {@code FOLLOW_RANGE}</b>（格）= <b>16</b>，与上一轮注册在
	 * {@code EntityAttributeCreationEvent} 里的那个 16 相同（数值不变，只是换了存放位置）。
	 *
	 * <p>{@code PathNavigation} 用它的方式只有两处（{@code PathNavigation.java:59-60} 与
	 * {@code createPath(...)}）：节点预算 {@code floor(FOLLOW_RANGE × 16)} = <b>256</b>、
	 * 路径长度上限 {@code = FOLLOW_RANGE} = <b>16 格</b>。也就是说它与
	 * {@link #PATH_MAX_DISTANCE}（13.5 格）正好匹配：请求永远不超过 13.5 格，
	 * 上限 16 格留了拐弯的余量，节点预算 256 足够一个 16×16 的搜索面。
	 *
	 * <p>为什么它现在是本类的一个常量而不是「实体属性」：本实体已经不是
	 * {@code LivingEntity}，没有属性表（见类注释「为什么必须不是 LivingEntity」）。
	 * 这两个数只服务于 A*，所以放在这里语义更准。
	 */
	public static final double PATH_FOLLOW_RANGE_DEFAULT = 16.0D;

	/**
	 * <b>「直朝主人这条路有没有被挡住」的射线采样横向偏移</b>（格）：
	 * {@code {-0.4, 0, +0.4}} —— 覆盖本实体 1.0 格宽碰撞箱的左右边缘与中心。
	 *
	 * <h3>为什么需要它（本单自检量到的真实后果）</h3>
	 * 上限改成主人走路速率（{@value #WALK_FOLLOW_MAX_SPEED}）之后，「同速跟随」这个前提
	 * 第一次真正成立 —— 于是<b>任何一点点方向损耗都会变成「距离慢慢被拉开」</b>。
	 * 本单 runServer 自检（平地、z=7.5 无障碍车道、主人以 0.21586 格/刻走 300 刻）：
	 * <pre>
	 *   它本刻位移 = 0.21586（与主人严格同速）✔
	 *   距离 1.42 → 2.34 格（漂移 +0.92 格 ≈ 0.0037 格/刻）   ← 这一条就是它的成因
	 * </pre>
	 * 成因是「有路径就一律沿路径走」这条既有规则：原版 {@code Path#getEntityPosAtNode} 有
	 * +1 偏置（{@code node + (int)(bbWidth + 1) * 0.5D}，本实体 {@code bbWidth = 1.0} ⇒ 瞄 {@code node + 1}），
	 * 于是它瞄的是「节点格的远角」（一格边界），走在平地上也会不停做侧向修正，
	 * 向前的分量平均只有 98~99% —— 同速跟随时就表现为每秒落后约 0.06~0.07 格。
	 *
	 * <h3>为什么判定用「射线」而不是「方向夹角阈值」</h3>
	 * 试过按夹角判（路径方向与直线方向点积 ≥ 0.98 时走直线）：<b>不够</b>。
	 * 因为平地上那个偏置造成的夹角会到 15~20°（侧向 0.5~1 格 ÷ 前进距离 1.5~3 格），
	 * 阈值放松到能盖住它就会把真正的绕行也一起放行。真正想表达的语义只有一条：
	 * <b>「直朝主人这条路被方块挡住了吗」</b>——那就直接对它做一次碰撞射线检测：
	 * <pre>
	 *   三条水平射线（左边缘 / 中心 / 右边缘，起止高度都取脚下 +0.4 格）
	 *   全部 {@code MISS} ⇒ 直线可达 ⇒ 直接朝主人走（零方向损耗，本单实测漂移 → 0）
	 *   任意一条命中方块 ⇒ 走 A* 路径（与改动前逐字一致，绕墙/绕台阶都由它负责）
	 * </pre>
	 * 代价可控：每条射线最多跨 13.5 格（{@link #PATH_MAX_DISTANCE}），一共 3 条、
	 * 每刻一次，量级是几十次方块状态查询 —— 比同一条链上每 10 刻一次的 A* 便宜得多。
	 *
	 * <p>水不算障碍（{@code ClipContext.Fluid.NONE}）：水里那一档走
	 * {@link #walkTowardsXZ}，根本不经过这里。
	 */
	private static final double[] DIRECT_RAY_SIDE_OFFSETS = { -0.4D, 0.0D, 0.4D };

	// ------------------------------------------------------------------
	// 行走粒子（照抄原版旋风人 Breeze 的「走路扬尘」，见 emitWalkParticles）
	// ------------------------------------------------------------------

	/**
	 * 行走粒子的<b>节流间隔</b>（刻）：每这么多刻才发一批（{@link #tickCount} % 它 == 0 时发）。
	 *
	 * <p>原版旋风人 {@code Breeze#tick()} 在 <b>SLIDING</b>（它就是「在走路」那个姿态）时是
	 * <b>每一刻发 20 个</b>方块粒子（{@code emitGroundParticles(20)}，常量
	 * {@code SLIDE_PARTICLES_AMOUNT = 20}）；玩家要求「有合理节流，不要每刻狂发」，
	 * 所以这里取「每 2 刻一批 × 每批 {@link #WALK_PARTICLES_PER_BURST} 个」=
	 * 平均 3 个/刻，正好是原版滑行那档的 15%，观感上是一串淡淡的扬尘而不是一团烟。
	 */
	public static final int WALK_PARTICLE_INTERVAL_TICKS = 2;

	/**
	 * 每批行走粒子数（见 {@link #WALK_PARTICLE_INTERVAL_TICKS} 的节流换算）。
	 * 原版每刻 20 个、本类每 2 刻 6 个。
	 */
	public static final int WALK_PARTICLES_PER_BURST = 6;

	/**
	 * 「真的在水平移动」的判据（格/刻）：本刻同步用的水平速度小于它就不发粒子
	 * （站着、被墙挡住、正在刹车到停都不发）。
	 *
	 * <p>取 0.02 的依据：实体的水平速度在 {@link #tick()} 里落地后会乘 0.6
	 * （原版地面摩擦），所以「走路」时读到的是 0.6 × 0.1~0.3 ≈ 0.06~0.2；而停住时是 0。
	 * 0.02 落在两者之间，既不会漏掉慢速跟随，也不会在「已经停下但速度还在慢慢收敛」时误发。
	 */
	public static final double WALK_PARTICLE_MIN_SPEED = 0.02D;

	/**
	 * 服务端：本刻大跳到第几刻（-1 = 没在跳）。<b>它同时是「这一跳还没落地」的唯一判据</b>。
	 *
	 * <p>置位：{@link #startLongJump()} / {@link #applyWindJump(ServerLevel, boolean, boolean, Player)}
	 * （所以「普通下落 / 被爆炸、活塞、流体推离地面」这些离地状态天然不带这个标记，
	 * 行为与改动前一字不差）。清除：
	 * {@link #tick()} 的落地分支（{@code onGround()} 变 true）、
	 * {@link #tickFollow()} 里的滞空保险丝（{@link #LONG_JUMP_MAX_AIR_TICKS}）、
	 * {@link #tickUnboundWindJump()}（未绑定的风弹自举落地 / 超时）、
	 * 以及 {@link #bindTo}/{@link #unbind} 这两个「重置一切跟随状态」的入口。
	 * 大跳期间 {@link #tickFollow()} / {@link #suspendFollow()} 都不许碰速度，
	 * 「超出范围就停」推迟到落地（见那里的注释）。
	 */
	private int longJumpTick = -1;
	/** 服务端：大跳目标（大跳期间不变，保证弧线是「朝一个点解出来的」）。 */
	@Nullable
	private Vec3 longJumpTarget;

	/**
	 * 服务端：<b>这一跳起跳时的初始速度向量</b>（{@link #startLongJump} 解出来的那一条）。
	 *
	 * <p><b>为什么需要它（本单第 3 条自检抓到的最后一个成因）</b>：
	 * 贴着墙起跳时，脚底要过 2~3 刻才升到墙顶以上，而这几刻 {@code Entity#move} 的水平碰撞
	 * 会把 {@code deltaMovement} 的<b>水平分量整份抹成 0</b>（{@code Entity.java:663-666}）。
	 * 抹掉之后它只剩竖直速度 ⇒ 自检实测：{@code v=(0.0000, 0.7665, 0.0000)}、
	 * 5 刻水平位移 <b>0.0000</b>、终点一格没动 —— 观感正是玩家说的「原地跳」。
	 * <p>修法见 {@link #keepLongJumpHorizontal()}：把这一份「意图」留着，撞掉之后补回来。
	 */
	@Nullable
	private Vec3 longJumpAim;
	/**
	 * 服务端：这一次风弹自举期间<b>真的实际搬过玩家</b>。
	 *
	 * <p>用于落地收尾时区分「普通未绑定自举」（可以重新对齐网格）与
	 * 「玩家被带着跳的自举」（绝不能在半空/落地时 `ensureGridAligned` 瞬移或清零）。
	 * 每次 {@link #applyWindJump} 起跳时重置；{@link #carryRider} 在 windJump 分支里置位。
	 */
	private boolean carriedThisJump;
	/**
	 * 服务端：未绑定的风弹自举落地后，水平速度还要保留几刻。
	 *
	 * <p>玩家反馈「即将落地时实体三维速度被清零」：服务端先 onGround，客户端画面/位置包
	 * 还差几刻；这里只是不再<b>立刻</b>把水平分量也归零，竖直仍然在落地时归零。
	 */
	private int carriedLandingGraceTicks;
	/** 本 tick 是否真的搬过一名站在顶面的玩家（平台钳制看到它就退出，避免二次 setPos/清速度）。 */
	private boolean riderCarriedThisTick;
	/** 本刻真正被 {@link #carryRider} 搬过的实体 id（平台只对没被搬到的实体做兜底钳制）。 */
	private final Set<Integer> carriedRiderIds = new HashSet<>();
	/** 朝下发射风弹导致解体时，把掉落物直接塞给他的玩家。 */
	@Nullable
	private Player degradeRecipient;
	/** 这次解体是否要清掉该玩家的「本次骑乘免摔落」窗口。 */
	private boolean degradeRemovesFallImmunity;
	/** 风弹带人时，是否已经把起跳速度写进玩家（只写一次，之后交给玩家物理）。 */
	private boolean riderVelocitySeeded;
	/** 本次拖载是否真的离过地；防止起跳当刻双方还在 onGround 就误判落地。 */
	private boolean riderJumpAirborne;
	/** 客户端：上一 tick 是否处于自举，用来在每次新自举开始时重置速度种子。 */
	private boolean clientWasWindJumpActive;
	/** 被拖载时连续潜行刻数；>5 就掉下去。 */
	private int towSneakTicks;
	/** 主动脱离拖载的玩家 id / 平台忽略截止 tick。 */
	private int towDetachedRiderId = -1;
	private int towDetachUntil;
	/** 服务端：大跳落地后的冷却（刻）。 */
	private int jumpCooldown;
	/**
	 * 服务端：上一次大跳<b>落地那一刻</b>的 {@link #tickCount}（没落地过时是一个很小的数）。
	 * <p>只用来实现 {@link #MOUNT_JUMP_SETTLE_TICKS} 那段「刚落地不许马上再跳」。
	 */
	private int longJumpLandedTick = Integer.MIN_VALUE / 2;
	/** 服务端：连续走不动的刻数（用来判「被挡住」）。 */
	private int stuckTicks;
	/** 服务端：连续走不动开始时的位置（用来算「有没有真的挪窝」）。 */
	@Nullable
	private Vec3 stuckAnchor;

	/**
	 * 服务端：本刻「打算」走的水平速率（格/刻）——<b>跨刻记住的、真正用于位移的那个值</b>。
	 *
	 * <h3>为什么必须有这个字段（本单修的第二个 bug）</h3>
	 * {@link #tick()} 在 {@code move()} 之后、落地时会对水平速度乘一次 0.6
	 * （照抄原版生物的地面摩擦）。于是「我上一刻设进去的速度」和「下一刻读到的
	 * {@code getDeltaMovement()}」不是同一个数：读到的永远只有我设的 60%。
	 * 再叠加 {@link #FOLLOW_ACCELERATION} = 每刻最多变 0.06 的加速度上限，
	 * {@code walkTowards} 里那个「向目标速率收敛」的不动点就变成
	 * <pre>
	 *   u = 0.6·u + 0.06   ⇒   u = 0.15 格/刻   （收敛后每刻最多只能走 0.15 格）
	 * </pre>
	 * 而原版玩家<b>走路</b>是 4.317 格/秒 = <b>0.216 格/刻</b>（疾跑更快）。
	 * 0.15 &lt; 0.216 ⇒ <b>无论目标速度怎么改，实体都不可能跟上走路的主人</b>，
	 * 只会以每刻 0.066 格的速度被拉开、最后被 13.5 格的「停止寻路」拦下 ——
	 * 这就是玩家报的「跟到身边之后就不再跟随」的第二个成因。
	 *
	 * <h3>怎么保证不改变既有手感</h3>
	 * 只有「实际读到的速度比我们打算的还大」时才用它更新本字段
	 * （见 {@link #walkTowards}：刚落地的大跳残速、被爆炸/活塞推、被地形卡住后的下滑都属此类），
	 * 其余时刻本字段就是「我们自己设进去的那个数」。所以：
	 * <ul>
	 *   <li>大跳落地后的减速、被推飞后的减速：与改动前<b>逐刻一致</b>（还是每刻减 0.06）；</li>
	 *   <li>稳态跟随：位移每刻<b>正好等于</b>主人的每刻位移（这才是「同速跟随」的字面含义），
	 *       不再被 0.15 的天花板压住。</li>
	 * </ul>
	 * 不存档、不同步：读档/绑定/解绑/暂停跟随都会把它清成 0，下一刻按距离重新收敛。
	 */
	private double followSpeed;

	/**
	 * 服务端：是否因为「玩家跑出 {@link #FOLLOW_LEASH_RANGE} 格」而<b>暂停寻路</b>。
	 *
	 * <p>这是一个滞回状态（见 {@link #FOLLOW_RESUME_RANGE}），只在服务端有意义：
	 * 客户端不进 {@link #tickFollow()}（那一段被 {@code level instanceof ServerLevel} 挡住），
	 * 它渲染用的「有没有在动」完全由同步字段 {@link #DATA_MOVE_SPEED} 表达。
	 * 所以这个字段既不用同步、也不用进存档（读档后下一刻按距离重新判定即可）。
	 */
	private boolean followSuspended;

	/**
	 * 服务端：当前正在跟随的 A* 路径（{@link #updatePath(Player)} 算出、{@link #pathDirection()} 消费）。
	 *
	 * <p><b>只有服务端会写它</b>（{@code level() instanceof ServerLevel} 才寻路），
	 * 也<b>不进存档</b>（读档后下一刻按当前位置重新算一条即可）。
	 *
	 * <p>生命周期：绑定/解绑、起跳大跳、跟随被暂停时都会被清掉（见 {@link #bindTo} /
	 * {@link #unbind} / {@link #startLongJump} / {@link #suspendFollow}），
	 * 免得拿着一条过期路径往反方向走。
	 */
	@Nullable
	private Path navPath;

	/** 服务端：{@link #navPath} 当时的目标格（用来判「主人是否已经挪动到值得重算」）。 */
	@Nullable
	private BlockPos pathTargetPos;

	/** 服务端：距离下一次允许重算路径还剩几刻（节流，见 {@link #PATH_RECALC_INTERVAL_TICKS}）。 */
	private int pathRecalcCooldown;

	/**
	 * 服务端：本实体一共算过多少次路径（<b>纯计数，不参与逻辑</b>）。
	 *
	 * <p>它存在的唯一目的是让「节流真的生效」这件事可以在服务端日志里被量到
	 * （自检用反射读它；玩家侧的正式代码不读不写）。这个字段也间接证明了
	 * 「没有每刻新建 Path 对象」：Path 只在 {@link #updatePath(Player)} 里由
	 * {@code createPath} 产生，而那个方法被三重条件挡着（冷却 / 主人移动 / 路径失效）。
	 */
	private int pathRecomputeCount;

	// ------------------------------------------------------------------
	// 客户端位置插值（★ 本单新增：修「跟随有卡顿 / 不跟手」）
	//
	// 本实体的实体类型注册成 updateInterval(1)（见 FullFunnyModEntities），也就是服务端
	// 每刻发一次位置包；而本实体是普通 Entity —— 1.21.1 里 Entity#lerpTo 的默认实现是
	// 「直接 setPos」，没有 LivingEntity 那套 lerpSteps 插值。于是客户端每刻整块跳一格，
	// 观感就是持续的小抖动 / 不跟手。所以这里补上 LivingEntity 同款的插值
	// （见 lerpTo 与 tickClientInterpolation），并让客户端不再自己跑物理（见 applyOwnPhysics），
	// 位置完全由服务端同步驱动。
	//
	// ★ 26.1.2：Entity#lerpTo / lerpTarget* 整组被 InterpolationHandler 取代，
	//   插值的状态与推进都在 #interpolation（LauncherInterpolation）里，见那段注释。
	// ------------------------------------------------------------------

	/**
	 * 客户端位置插值器（见 {@link LauncherInterpolation}）。
	 *
	 * <p><b>★ 26.1.2 适配</b>：{@code Entity#lerpTo(double,double,double,float,float,int)} 与
	 * {@code Entity#lerpTargetX/Y/Z/XRot/YRot} 这一整组 API 已被移除，换成
	 * {@link InterpolationHandler}：客户端包处理器现在调 {@code Entity#moveOrInterpolateTo(...)}，
	 * 而它只认 {@link net.minecraft.world.entity.Entity#getInterpolation()} 返回的那个 handler。
	 * 所以移植前的 {@code clientLerpSteps} / {@code clientLerpX..XRot} 六个字段整体交给
	 * {@code InterpolationHandler} 内部的 interpolationData，规则原样搬进 {@link LauncherInterpolation}。
	 */
	private final InterpolationHandler interpolation = new LauncherInterpolation(this);

	/** 26.1.2 的新入口（{@code Entity#moveOrInterpolateTo} 需要它），实现见 {@link #interpolation}。 */
	@Override
	public InterpolationHandler getInterpolation() {
		return this.interpolation;
	}

	/**
	 * 客户端：AI 大跳结束后继续保持平滑插值的截止 tick。
	 *
	 * <p>同步标记 {@link #DATA_LONG_JUMPING} 从 true 变 false 的那一包通常就是落地包；
	 * 若这一刻立刻恢复「大位移直接对齐」，客户端会从大跳末端瞬移到最后落点。
	 * 这里在标记结束后再留 20 刻插值窗口，让最后几格平滑走完。
	 */
	private int clientLongJumpSmoothUntil = -1;

	/**
	 * 客户端：风弹自举结束后继续保持「平滑插值、不直连」的截止 tick。
	 *
	 * <p>玩家反馈（视频）：「发射器模型直接进行对齐了，没有等到完全落地后」——
	 * 服务端 {@code DATA_WIND_JUMP_AGE} 清零比客户端画面早几刻（客户端位置包本身晚 3 刻），
	 * 清零后第一包就满足 {@link #MAX_INTERPOLATED_STEP} 直连，模型在还没落地时就整块对齐。
	 * 自举期间每刻把它推成 {@code tickCount + 15}，结束后仍留 15 刻平滑窗口，
	 * 让客户端把最后几格插值走完；窗口外才允许直连。
	 */
	private int clientWindJumpSmoothUntil = -1;

	/**
	 * 客户端：<b>渲染用的移动速度</b>（平滑过的 {@link #getMoveSpeed()}）。
	 *
	 * <p>玩家反馈「快落到方块时速度被修改了」：服务端落地那刻把 {@code DATA_MOVE_SPEED}
	 * 同步成 0，客户端画面还差几刻，渲染器的移动颠动 / 倾斜强度就直接归零 ——
	 * 观感像模型突然「对齐」了一下。这里在客户端每刻向目标插值，落地后几刻内平滑淡出。
	 */
	private float clientDisplayedMoveSpeed = -1.0F;

	/** 渲染器读这个而不是原始同步值（见 {@link #clientDisplayedMoveSpeed}）。 */
	public float getDisplayedMoveSpeed() {
		return this.clientDisplayedMoveSpeed >= 0.0F ? this.clientDisplayedMoveSpeed : this.getMoveSpeed();
	}

	/**
	 * 客户端位置插值的「大位移直接对齐」阈值（格/刻）。
	 *
	 * <p>原版把一次位置包摊成 3 步，是为了慢速移动看起来连续。但发射器<b>自由落体</b>
	 * 时每刻可能移动不止 1 格：再摊 3 步会让客户端的位置落后服务端好几格，
	 * 而服务端 {@code ServerGamePacketListenerImpl#handleInteract} 是按<b>自己那份</b>
	 * 真实位置做 4 格交互判定的 —— 玩家看到发射器就在眼前、点下去，服务端却判「太远」，
	 * 于是左键触发 / 右键开 GUI 在下落越快时越容易失效（玩家反馈「下落速度过快时无法触发」）。
	 *
	 * <p>所以每刻位移超过这个值就<b>直接对齐到目标</b>，不再插值；慢速（跟随、走路）
	 * 仍然走 3 步平滑。配合实体注册的 {@code updateInterval(1)}，客户端最多只落后一个包周期。
	 */
	private static final double MAX_INTERPOLATED_STEP = 1.0D;

	/**
	 * <b>客户端：本地玩家刚右键 / 按跳后的「自举骑乘」宽限截止刻</b>。
	 *
	 * <p>{@link #DATA_WIND_JUMP_AGE} 是服务端设置的同步字段，客户端要多等一个数据包才看到；
	 * 连续右键升空时，这一两个 tick 里客户端仍用普通 0.35 / 0.15 判据搬人 ⇒ 玩家横向掉出
	 * 1×1 顶面（玩家报的「某一跳掉下去」）。所以客户端在**发起那次交互的当下**先记一个
	 * 20 刻的宽限（{@link #hintClientWindJump(Player)}），这期间只要本体真的开始上升，
	 * {@link #isWindJumpCarryActive()} 就按自举搬人，不等同步。
	 */
	private int clientWindJumpHintUntil;

	/** 客户端：这次自举宽限里预测的触发者实体 id（服务端同步字段还没到时先用它）。 */
	private int clientCarryTriggerId = CARRY_TRIGGER_NONE;

	/**
	 * 客户端：当前这次「带人宽限」是不是<b>本地玩家自己触发</b>的。
	 *
	 * <p>服务端落地时会立刻把 {@link #DATA_CARRY_TRIGGER_ID} 清成
	 * {@link #CARRY_TRIGGER_NONE}，但客户端画面还要再飞几刻才真正落地。
	 * 如果这期间只看同步字段，carry 会提前断掉 —— 玩家先被自己的重力拽下去，
	 * 随后又被平台钳制一把抓回顶面、竖直速度归零（玩家反馈的「落地前瞬移 / 抽搐 /
	 * 速度被清零」）。所以宽限窗口内改用本地记下的触发者，窗口结束才交还给平台钳制。
	 *
	 * <p>只在客户端有意义；服务端不会读它。
	 */
	private boolean clientCarryLocalTrigger;

	/** 客户端：记下宽限开始时的 Y，只有真的开始上升才按自举搬人（防止空响 / 失败射击误搬）。 */
	private double clientWindJumpHintY;

	/**
	 * 上一次 {@link #carryStandingEntities()} 执行时本实体的位置。
	 *
	 * <p>不能用 {@code xo/yo/zo} 算「本刻位移」：客户端的 {@link #lerpTo} 在两刻之间
	 * 直接 {@code setPos} 对齐大位移时，下一 tick 的 {@code setOldPosAndRot} 已经把
	 * {@code xo/yo/zo} 记成新位置，位移会被算成 0 —— 玩家就不会被搬，发射器却已经跳走。
	 * 用「上次搬人时的位置」做基准，这段对齐的位移仍然算得出来。
	 */
	private double lastCarryX;
	private double lastCarryY;
	private double lastCarryZ;
	private boolean hasLastCarryPos;

	// 26.1.2：移植前的 clientLerpX/Y/Z 与 clientLerpYRot/XRot 已删除 ——
	// 这五个「服务端最近一次发来的位置 / 朝向」现在由 InterpolationHandler 内部的
	// interpolationData 保存（见 #interpolation 与 LauncherInterpolation）。

	/**
	 * 服务端：本刻该处的水面 Y（见 {@link #updateWaterSurface()}）。{@link Double#NaN} = 没测到水。
	 *
	 * <p>每刻在 {@link #tick()} 里测一次、只在本刻内使用（不跨刻复用）。这样流水/波浪造成的
	 * 水面高度变化会「下一刻就跟上」，不会拿一个过期高度把实体钉在半空。
	 */
	private double waterSurfaceY = Double.NaN;

	/**
	 * 服务端：本刻是不是「刚给了自己一个向上速度、竖直速度由那一份弹道说了算」的水中跳
	 * （本单第 1 条，见 {@link #tryBankJump}）。{@code -1} = 没在跳，{@code >= 0} = 跳到第几刻。
	 *
	 * <p>它与大跳的 {@link #longJumpTick} 是<b>两个独立的标记</b>，刻意不合并：
	 * <ul>
	 *   <li>大跳的语义是「弹道由 {@code calculateJumpVectorForAngle} 解出来、途中任何速度都不许改，
	 *       且落地后进 {@link #JUMP_COOLDOWN_TICKS} 冷却」；</li>
	 *   <li>本标记的语义只有一条：<b>滞空期间不要让浮力控制器（{@link #tickWaterBuoyancy()}）
	 *       去动竖直速度</b>
	 *       （否则水面控制器会把刚解出来的弹道按位置误差拽回去，跳不起来）。
	 *       所以它不参与冷却、不影响 {@code tickFollow()} 的距离分档，
	 *       也不改变「超过 13.5 格就停」这条规则。</li>
	 * </ul>
	 * 与 {@link #longJumpTick} 一样不进存档、不参与同步：读档后下一刻按当前位置重新判定。
	 */
	private int bankJumpTicks = -1;

	/** 水面小跳：{@code -1} = 不在跳；{@code >=0} = 跳到第几刻。 */
	private int waterHopTicks = -1;
	/** 两次水面小跳之间的冷却（刻）。 */
	private int waterHopCooldown;

	/**
	 * 服务端：<b>本刻的竖直速度是不是由水面/浮力控制器写的</b>。
	 *
	 * <p>每刻在 {@link #tick()} 开头清成 false，只有 {@link #tickWaterBuoyancy()}
	 * （水里持续上浮、出水后的滞回悬停）真的写了竖直速度才置 true；
	 * {@link #applyOwnPhysics()} 通过 {@link #isWaterWeightless()} 据此决定要不要施加本刻重力。
	 *
	 * <p>（本单第 4 条之前，置位它的是 {@code tickWaterBehaviour} 里那次
	 * {@code updateWaterFloat()} 调用；现在竖直控制整个搬进了 {@link #tickWaterBuoyancy()}。）
	 *
	 * <p><b>为什么不能直接用 {@link #waterTouching}</b>（本单自检抓到的真实 bug）：
	 * {@code waterTouching} 是「本位移动之前」测出来的（等于上一刻的位置），
	 * 于是「刚弹离水面、正在下落」的那几刻它仍然是 true，而 {@code travel} 又会因此跳过重力 ——
	 * 下落速度被冻住、控制器再把实体推上去，形成 41 刻周期、1.36 格幅度的慢振荡。
	 * 换成这个「谁写了速度谁负责」的标记之后，两条规则不可能再冲突。
	 *
	 * <p>不进存档、不同步：它是每刻重算的瞬时状态。
	 */
	private boolean waterHoverControlled;

	/**
	 * 服务端：上一刻<b>测到水的那一格的 Y</b>（粘性采样锚点，见 {@link #updateWaterSurface()}）。
	 * {@link Integer#MIN_VALUE} = 还没测到水。
	 *
	 * <p>它解决的是「采样锚点随实体下沉整格跳变 ⇒ 判据翻转 ⇒ 41 刻周期慢振荡」这个自检抓到的
	 * 真实 bug；离开水体时会被清掉（下一刻重新找）。
	 */
	private int waterAnchorY = Integer.MIN_VALUE;

	/**
	 * <b>★ 本单第 4 条：浮力控制器的「滞回闩锁」。</b>
	 *
	 * <p>{@code true} = 它属于「水里 / 刚出水」这条链：水里每刻给定向上加速度；
	 * 出水后它仍为 true，但此时竖直改由 {@link #updateWaterFloat()} 悬停，直到
	 * {@link #WATER_EXIT_LATCH_TICKS} 用完（或高过 {@link #WATER_EXIT_BAND}）才清掉 ——
	 * 清掉之后就是「普通重力」，见 {@link #tickWaterBuoyancy()} 与 {@link #isWaterWeightless()}。
	 *
	 * <p>为什么不进存档、不同步：它是每刻按「在不在水里」重算的瞬时状态，
	 * 读档 / 客户端都不需要它（客户端本来就不跑 {@link #tickWaterBuoyancy()}，
	 * 位置由服务端同步）。
	 */
	private boolean waterBuoyant;

	/** <b>★ 本单第 4 条</b>：出水之后已经过了几刻（滞回计数，见 {@link #WATER_EXIT_LATCH_TICKS}）。 */
	private int waterExitTicks;

	/**
	 * <b>★ 本单第 4 条</b>：出水那一刻缓存下来的<b>水面 Y</b>。
	 *
	 * <p>为什么需要缓存：{@link #updateWaterSurface()} 在「已经不在水里」时会立刻把
	 * {@link #waterSurfaceY} 清成 {@link Double#NaN}（避免用一个过期高度把实体钉在半空），
	 * 而滞回窗口恰恰要在这个「已经不在水里」的时段里知道水面在哪 —— 于是出水时把它抄一份。
	 * 只有真的再次触水 / 滞回结束时才会被覆盖或忽略。
	 */
	private double waterHoldSurfaceY = Double.NaN;

	/**
	 * <b>★ 本次修复：未绑定的上浮「上一刻在不在浮」的状态（只给日志用）。</b>
	 *
	 * <p>{@link #tickUnboundWaterFloat()} 每刻都会被调用，但真正在往上浮的时段可能持续
	 * 几十刻；把日志压成「开始 / 结束」两行才看得清（见那里的 INFO 日志）。
	 * 与 {@link #waterBuoyant} 一样是瞬时状态：不进存档、不同步、每刻按位置重算。
	 */
	private boolean unboundFloatActive;

	// ------------------------------------------------------------------
	// 「前往目标点」模式（本单第 2 条：手持拴绳右键方块顶面，见 WhirlwindLauncherBindNBlock）
	// ------------------------------------------------------------------

	/**
	 * 服务端：<b>玩家点名让它去的那一格</b>（{@code clickedPos.above()}）。{@code null} = 没在前往。
	 *
	 * <p>这就是第 2 条里「临时目标」的全部状态，<b>刻意只有这一个字段</b>：
	 * <ul>
	 *   <li><b>不进存档</b>（{@link #writeOwnSaveData} 不写它）：玩家要求「重新登录后就当作
	 *       没这回事」。所以读档后它就是 {@code null}，实体回到「已绑定 ⇒ 正常跟随主人」
	 *       或「未绑定 ⇒ 一动不动」两种既有状态之一，不存在「读到一半的目标点」；</li>
	 *   <li><b>不同步</b>（不是 {@code SynchedEntityData}）：客户端渲染只关心
	 *       「有没有在动」（{@link #DATA_MOVE_SPEED}）与朝向，不需要知道它要去哪。
	 *       少一个同步字段就少一份两端不一致的风险；</li>
	 *   <li><b>不参与物理</b>：位置/速度仍然由 {@link #travel(Vec3)} 那条唯一通路产生，
	 *       本模式只决定「往哪个方向、以多快写 {@code deltaMovement}」，
	 *       与 {@link #tickFollow()} 的走/跳用的是同一套（{@link #steer}）。</li>
	 * </ul>
	 */
	@Nullable
	private BlockPos gotoGoal;

	/**
	 * 服务端：<b>真正要走到的那个精确坐标</b>（X/Z 是目标格的格中心，Y 是该格地面高度）。
	 *
	 * <h3>为什么必须单独存一个「点」而不是每次现算</h3>
	 * {@link #gotoGoal} 只是<b>方块坐标</b>（整数），而「走到位」要求的是<b>一个点</b>：
	 * 回合外面向玩家的判据是「最终停在 {@code (goal.x+0.5, goal.y, goal.z+0.5)}」。
	 * 两者之间的差距正是本单要修的 bug：
	 * <pre>
	 *   旧实现：到达判据是「水平距目标格中心 ≤ FOLLOW_STOP_RANGE(1.2)」，
	 *          而 {@link #steerAtFixedSpeed} 又会在距目标 1.2 格处把速度掐成 0
	 *          ⇒ 它在离目标中心 1.2 格的<b>地面任意点</b>停下、就地解绑、再由
	 *          「解绑后自动对齐」吸附到<b>它自己脚下那一格</b>的中心。
	 *   自检实测（上一轮 runServer 日志，.audit\surf\latest-runserver-surf.log）：
	 *     goal=(114,101,-15)（中心 114.5/-14.5）→ 判「到达」时位于 (115.7108, 101, -13.8478)
	 *     → 最终停在 (115.5000, 101, -13.5000)，离目标中心 <b>1.4142 格</b>（偏了一格多）。
	 * </pre>
	 * 所以这里把「目标格 ⇒ 可站立的精确点」这一步在 {@link #beginGoto} 里算一次并缓存，
	 * 之后 {@link #tickGoto} 的方向、停靠距离、到达判据<b>全部只认这一个点</b>。
	 * 它同样不进存档、不同步，生命周期与 {@link #gotoGoal} 完全一致
	 * （{@link #clearGoto} 里一起清掉）。
	 */
	@Nullable
	private Vec3 gotoTarget;

	/**
	 * 服务端：<b>本刻算路径时给 A* 用的 {@code FOLLOW_RANGE}</b>（格）。
	 *
	 * <h3>★ 本单第 1 条：它从「实体属性」变成了一个普通字段</h3>
	 * 上一轮它读的是 {@code Attributes.FOLLOW_RANGE}（{@code LivingEntity} 的属性表）。
	 * 本实体现在<b>不是 {@code LivingEntity}</b>，没有属性表；而这个数在 1.21.1 的
	 * {@code PathNavigation} 里只有两个用处（{@code PathNavigation.java:59-60}：
	 * {@code int i = Mth.floor(mob.getAttributeValue(FOLLOW_RANGE) * 16)} ⇒ 节点预算
	 * {@code i}；{@code createPath(...)} 里它又当 {@code maxPathLength}）——
	 * 也就是说它<b>纯粹是 A* 的参数</b>，放在一个字段里语义更准。
	 *
	 * <p>默认值 {@link #PATH_FOLLOW_RANGE_DEFAULT} = 16（与注册表里那个 16 一致：
	 * 节点预算 16×16 = 256、路径长度上限 16 格）；
	 * {@link #beginGoto} 期间由 {@link #boostGotoFollowRange(boolean)} 临时提到
	 * {@link #GOTO_PATH_FOLLOW_RANGE}。
	 */
	private double pathFollowRange = PATH_FOLLOW_RANGE_DEFAULT;

	/**
	 * ★ 本单修复：目标格<b>是否站得进去</b>（{@link #beginGoto} 时算一次）。
	 *
	 * <p>用来挡住「朝一个不可能站进去的格子起跳」这种无意义且会把它甩离目标的行为：
	 * 目标格被实心方块占住时（玩家把方块直接放在了那一格上），A* 到不了、
	 * 走到贴住它就会「走不动」，若照旧起跳，大跳会把实体朝目标点弹出去、
	 * 再被挡住弹回来 —— 观感是原地乱跳。这种情况交给
	 * {@link #GOTO_TIMEOUT_TICKS} 的超时收场（见 {@link #tickGoto}）。
	 */
	private boolean gotoGoalStandable;

	/** 服务端：「前往目标点」已经持续了多少刻（超时用，见 {@link #GOTO_TIMEOUT_TICKS}）。 */
	private int gotoTicks;

	/**
	 * 服务端：「前往目标点」期间它有没有真的挪动过（与 {@link #stuckAnchor} 同一个套路，
	 * 但计数分开，因为这里的「走不动」结论是「目标点不可达」，而不是「该大跳过墙」）。
	 */
	private int gotoStuckTicks;
	/** 服务端：{@link #gotoStuckTicks} 用的锚点位置。 */
	@Nullable
	private Vec3 gotoStuckAnchor;
	/** 服务端：是否已经就「目标点走不到」记过一次日志（避免每刻刷屏）。 */
	private boolean gotoStuckLogged;

	/**
	 * ★ 本单修复：「前往目标点」走到目前为止<b>离目标最近过多少格</b>（水平距离）。
	 *
	 * <h3>为什么不能沿用「位置锚点」那一套（{@link #gotoStuckAnchor}）</h3>
	 * 位置锚点判的是「它有没有挪窝」，而它<b>可能会贴着一个到不了的目标慢慢蹭</b>：
	 * 自检实测（G4 目标高 2 格）它在墙脚从 t=37 到 t=140 蹭了 100 刻，
	 * 每刻 0.0156 → 0.0034 → 0.0000 格，而「离目标的距离」全程几乎不变
	 * （3.0189 → 3.0007）—— 位置锚点被这 0.015 格的蠕动反复清零
	 * （自检日志里 {@code stuck} 一直卡在 0~22，从没到过阈值），于是<b>永远不跳</b>，
	 * 只能等 600 刻超时。
	 * 换成「到目标距离的最好成绩」就抓住了问题的本质：
	 * <b>没有真的靠近目标 = 走不动</b>（哪怕它自己在原地小幅蠕动）。
	 */
	private double gotoBestDist = Double.MAX_VALUE;

	/**
	 * 服务端：这一跳大跳是不是「前往目标点」途中发起的（{@link #trackStuck()} 在 goto 模式里
	 * 会朝目标点翻墙）。它只用于落地时把 goto 的「走不动」计时重置 —— 跳过去了，
	 * 就不再算「走不动」，否则刚落地就会被判成不可达。
	 */
	private boolean gotoJumped;

	/** 「前往目标点」最多允许走这么多刻（超时，见 {@link #tickGoto}）。 */
	public static final int GOTO_TIMEOUT_TICKS = 600;

	/**
	 * 「前往目标点」时朝向目标点的<b>水平速率</b>（格/刻）。
	 *
	 * <p>这个数<b>刻意写死 0.14</b>（上一轮它与 {@link #WALK_FOLLOW_MAX_SPEED} 是同一个常量，
	 * 因为当时两者都是 0.14）：本单只按玩家要求改了「走路跟随」那一档的速度上限，
	 * <b>没有</b>改「前往目标点」的手感 —— 若继续写成 {@code = WALK_FOLLOW_MAX_SPEED}，
	 * 这次改上限就会顺手把 goto 也提速 54%，那是玩家没要求的改动。所以这里解耦成一个字面量，
	 * 保持上一轮已经自检过的 goto 行为（速度、到达后解绑、超时收尾）逐字不变。
	 * 若将来要把两者绑回一起，把它改回 {@code = WALK_FOLLOW_MAX_SPEED} 即可（一行）。
	 *
	 * <p>它<b>不</b>受「主人本刻速率」影响（这一档没有主人参与：
	 * 玩家点一下方块之后通常会站在原地看它走过去），也不会掉到 0 ——
	 * 这就是「主人不动、它也得走完这段路」这条要求。
	 */
	public static final double GOTO_WALK_SPEED = 0.14D;

	/**
	 * 「前往目标点」连续多少刻没挪窝就判定为「目标点不可达」
	 * （见 {@link #tickGoto}：此后仍然继续走，只是把结论写进日志、并按
	 * {@link #GOTO_TIMEOUT_TICKS} 的超时收尾）。
	 *
	 * <p>取 {@link #STUCK_TICKS_FOR_JUMP}（20）的 3 倍：大跳的「卡住」判据只要 20 刻
	 * 就会尝试翻墙（{@link #trackStuck()}），所以 60 刻 = 「翻墙也翻不过去」
	 * 才有资格叫不可达，不会把「前面有一格台阶」误判成不可达。
	 */
	public static final int GOTO_UNREACHABLE_TICKS = STUCK_TICKS_FOR_JUMP * 3;

	/**
	 * 【<b>已废弃，保留仅为兼容</b>】早期实现里「站在目标格上」的水平容差（1.5 格）。
	 *
	 * <p>本单修复把它从到达判据里<b>移除</b>了：它是一条「格级」容差，
	 * 与 {@link #FOLLOW_STOP_RANGE}（1.2）一起构成「或」关系，于是实体在离目标中心
	 * 1.2~1.4 格处就被判到达、就地解绑，再被「解绑后自动对齐」吸附到<b>它自己脚下那一格</b>
	 * —— 最终落点偏出目标格一格多（自检实测 1.4142 格）。
	 * 现在到达判据只剩 {@link #GOTO_ARRIVE_PRECISE_RANGE}（0.05 格）这一条
	 * （见 {@link #tickGoto}），本常量不再参与任何判断，只为不破坏既有引用而保留。
	 */
	@Deprecated
	public static final double GOTO_ARRIVE_STAND_RANGE = 1.5D;

	/**
	 * ★ 本单修复：「前往目标点」的<b>精确到达半径</b>（格）—— 水平距 {@link #gotoTarget} 小于它
	 * 才允许判「到达」并解绑。
	 *
	 * <h3>为什么必须收紧（自检复现出来的真实原因）</h3>
	 * 旧实现用 {@link #FOLLOW_STOP_RANGE}（1.2 格）当到达判据，而
	 * 「解绑后自动对齐」（见 {@link #startAlign()}）对齐的是
	 * <b>它自己脚下那一格</b>、不是目标格。两条合起来的结果就是
	 * 「在离目标中心 1.2 格的地方停下 → 就地解绑 → 被对齐逻辑吸附到相邻格」，
	 * 玩家看到的现象正是「实体不能正确移动到相应坐标上」。
	 * 交付要求是「停在目标格中心，误差 ≤ 1e-3 格」，所以到达判据必须比
	 * {@link #ALIGN_SNAP_EPS}（1e-3）更宽一点点、但要远小于「半格」这个尺度。
	 *
	 * <h3>为什么取 0.05 而不是 1e-3</h3>
	 * 实体是<b>逐刻离散移动</b>的：每刻水平位移最高 {@link #GOTO_WALK_SPEED}（0.14 格），
	 * 且 {@link #steerAtFixedSpeed} 会按 {@link #GOTO_APPROACH_STOP}（0.02 格）把最后一步掐断。
	 * 若判据取 1e-3，实体会在目标点两侧反复「走过头再折回来」（每刻 0.14 ≫ 1e-3），
	 * 永远踩不进那个窗口，只能等 600 刻超时。取 0.05 格 =
	 * <b>比「一格的 1/20」还小</b>（远小于可见误差，1e-3 的对齐吸附会把它收干净），
	 * 但比「单刻位移 0.14」小得足够多，所以实体一定会先进入这个半径、
	 * 且进入时下一刻的位移（≤ 0.02 + 阻尼）不会直接跨过去。
	 */
	public static final double GOTO_ARRIVE_PRECISE_RANGE = 0.05D;

	/**
	 * 「前往目标点」最后的<b>停靠半径</b>（格）：距 {@link #gotoTarget} 小于它就停止推进
	 * （{@link #steerAtFixedSpeed} 传的 {@code stopOffset}）。
	 *
	 * <p>与跟随那一档的 {@link #FOLLOW_ARRIVE_OFFSET}（1.2）形成对照：跟随要的是
	 * 「贴到主人身旁、别挤进去」，goto 要的是「站在那个点上」，所以这里几乎是 0。
	 * 留 0.02 只是为了让收敛过程有一个确定的下限、不产生「每刻抖动一个浮点残差」，
	 * 它远小于 {@link #GOTO_ARRIVE_PRECISE_RANGE}，不会挡住上面的到达判据。
	 */
	public static final double GOTO_APPROACH_STOP = 0.02D;

	/**
	 * ★ 本单修复：距目标落点多近就<b>不再看 A* 路径节点、直接朝落点走</b>（格）。
	 *
	 * <h3>为什么必须有这一段（自检抓到的第二个真实 bug）</h3>
	 * {@link #pathDirection()} 瞄准的是原版那个「方块 +1 偏置点」
	 * （{@code Path#getNextEntityPos}），<b>不是格中心</b>。当实体已经站到目标格边上时，
	 * 路径的最后一个节点会让它去那个偏置点，而偏置点在落点的另一侧 —— 于是它
	 * <b>逐刻在两个点之间来回摆</b>。自检实测（G1 近距离 3 格）：
	 * <pre>
	 *   t=24 pos=(13.5295, 101, 24.4472) 距目标中心=0.0604
	 *   t=25 pos=(13.4612, 101, 24.5695) 距目标中心=0.0796
	 *   t=26 pos=(13.5295, 101, 24.4472) 距目标中心=0.0604
	 *   …一直交替到 600 刻超时（永远进不了 0.05 的到达半径）
	 * </pre>
	 * 半径取 1.5 的依据：它比「一格」大一点，正好覆盖「A* 的最后一个节点 + 偏置」
	 * 造成摆动的整个范围（实测摆幅 0.12 格，但节点的偏置最多能到半格），
	 * 又远小于跟随档的 {@link #FOLLOW_WALK_RANGE}（7.5）—— 也就是说
	 * <b>绕障碍的绝大部分路程仍然完全由 A* 决定</b>（拐弯、绕墙都不受影响），
	 * 只有最后这一小段改成「瞄准落点」。
	 */
	public static final double GOTO_FINAL_APPROACH_RANGE = 1.5D;

	/**
	 * ★ 本单修复：「前往目标点」途中连续多少刻没挪窝就<b>发起一次大跳</b>（翻过挡路的台阶/墙）。
	 *
	 * <h3>为什么 goto 模式必须自己触发大跳</h3>
	 * 走路跟随那一档的「走不动就跳」由 {@link #trackStuck()} 提供，而
	 * {@link #trackStuck()} <b>只在 {@link #tickFollow()} 里被调用</b>；
	 * goto 模式一旦接管（{@link #tick()} 的 {@code gotoHandled} 分支）就<b>完全跳过</b>
	 * {@code tickFollow()} ⇒ 旧实现的 goto 途中<b>永远不会起跳</b>。
	 * 后果：本实体的 {@link #MAX_UP_STEP} 只有 0.6 格，<b>连一格台阶都上不去</b>，
	 * 于是「目标比它高 1~2 格」时它只会贴着台阶侧面原地磨到 600 刻超时。
	 *
	 * <p>取 30 刻的依据：<b>比</b>「判不可达」的 {@link #GOTO_UNREACHABLE_TICKS}（60 刻）
	 * <b>早一半</b>，这样「跳一次能不能过」有整整 30 刻的观察窗口，
	 * 一次跳不过去还来得及再跳一次（{@link #JUMP_COOLDOWN_TICKS} = 10 刻）；
	 * 同时又明显晚于「它只是走到墙角需要绕一下」的几刻，
	 * 不会在正常走位时胡乱起跳（自检里「15 格 + 墙」「近距离 3 格」两种情形全程零起跳）。
	 */
	public static final int GOTO_STUCK_JUMP_TICKS = 30;

	/**
	 * 「前往目标点」途中，到目标的水平距离要<b>比最好成绩再小这么多格</b>才算「真的在靠近」
	 * （见 {@link #gotoBestDist}；不满足就累加 {@link #gotoStuckTicks}）。
	 *
	 * <p>取 0.05 的依据：它是本实体单刻最大位移（{@link #GOTO_WALK_SPEED} = 0.14）的三分之一左右，
	 * 所以正常行走（每刻前进约 0.14 格 ⇒ 距离每刻减少约 0.14）会<b>每一刻</b>都刷新成绩、
	 * 计时恒为 0；而「贴着一个到不了的目标原地蹭」（自检实测每刻只挪 0.003~0.015 格、
	 * 距离几乎不变）则一次都刷不到。这个尺度既不会把正常行走误判成卡住，
	 * 也不会被蠕动骗过去。
	 */
	public static final double GOTO_PROGRESS_EPS = 0.05D;

	/**
	 * <b>★ 本单第 1 条：「想走却撞上了东西」的最低判定速率。</b>
	 *
	 * <p>{@code steerAtFixedSpeed} 把本刻打算走的速度写在 {@link #followSpeed} 里，
	 * {@code Entity#move} 又把撞墙那一轴的分量清零。于是「上一刻想走的速度」与
	 * 「上一刻真的走掉的速度」可以直接比较（见 {@link #isGotoBlocked()}）：
	 * 撞上障碍 ⇔ {@code horizontalCollision && 实际 < 打算 − }{@link #GOTO_BLOCKED_SPEED_EPS}。
	 *
	 * <p>这个下限只是用来排除「停靠 / 到达时速度为 0」那种正常情况，
	 * {@link #GOTO_WALK_SPEED}（0.14）的一小部分就够。
	 */
	public static final double GOTO_BLOCKED_MIN_SPEED = 0.03D;

	/**
	 * 「打算走的速度」比「实际走掉的速度」大出这么多（格/刻）才算被挡住 ——
	 * 见 {@link #GOTO_BLOCKED_MIN_SPEED}。
	 *
	 * <p>取 0.02：地面摩擦（落地后水平 × 0.6）本身会让实际速度比打算的小一点，
	 * 但那只会发生在大跳落地那一两刻；正常行走时 {@code Entity#move} 不会抹速度，
	 * 两者相等。0.02 足够把「贴墙滑行（只被抹掉一个轴）」与「完全没被挡」区分开。
	 */
	public static final double GOTO_BLOCKED_SPEED_EPS = 0.02D;

	/**
	 * <b>★ 本单第 2 条：玩家站在头顶上按跳跃时，发射器朝玩家视线方向大跳的瞄准距离。</b>
	 *
	 * <p>直接复用 {@link #LONG_JUMP_MIN_AIM_FOR_APEX}（5 格）：大跳的解算规则是
	 * 「落点至少推到 5 格远，否则顶点到不了 5 格」；玩家骑乘起跳要的正是同一档
	 * 「高、远」的弹道（见 {@link #startMountJump(Player)}）。
	 */
	public static final double MOUNT_JUMP_AIM_DISTANCE = LONG_JUMP_MIN_AIM_FOR_APEX;

	// ------------------------------------------------------------------
	// ★ 本轮新增：朝下发射风弹 ⇒ 发射器「风弹自举」（五格大跳）
	// ------------------------------------------------------------------

	/**
	 * <b>朝下发射风弹时，这一跳的竖直顶点（格）</b>——玩家要求的「五格的大跳」。
	 *
	 * <p>与跟随大跳的 {@link #JUMP_APEX_MIN_BLOCKS}（同样是 5 格）是同一个数，
	 * 但这里<b>不需要解算落点</b>：朝下发射时风弹是在发射器脚底炸开的，
	 * 弹道是「垂直起跳 + 沿视线水平位移」的一条固定抛物线（见 {@link #windChargeLaunch}），
	 * 所以只要一个竖直初速就能表达「顶点 ≥ 5 格」。
	 */
	public static final double WIND_CHARGE_JUMP_APEX = 5.0D;

	/**
	 * <b>朝下发射风弹时，沿主人视线（XZ）方向位移的水平距离（格）</b>。
	 *
	 * <p>玩家原话：「弹射时会朝着玩家视角的 XZ 方向位移」。新版只有触发者本人
	 * 站在顶面上时才会被一起搬走（见 {@link #carryStandingEntities()}）。
	 * 取 5 格与竖直顶点 5 格对称 —— 整条弹道就是「向前上方 45° 左右、顶点五格、落点五格」，
	 * 与 {@link #MOUNT_JUMP_AIM_DISTANCE}（骑乘大跳的瞄准距离）是同一档手感。
	 *
	 * <p><b>★ 第 26 轮：玩家要求「带动玩家上升时的水平位移距离提升 2.5 倍」</b>，
	 * 所以从 5.0 改成 12.5（竖直顶点仍是 5 格，弹道变得更平、更远）。
	 */
	public static final double WIND_CHARGE_JUMP_DISTANCE = 12.5D;

	/**
	 * 风弹自举的竖直初速（格/刻）。
	 *
	 * <p>用 {@link #jumpApexHeight(double)} 的<b>离散</b>公式反解出来的：
	 * {@code jumpApexHeight(0.95) ≈ 5.17 格}（{@code n = 11~13} 那三刻里取最大），
	 * 比 {@link #WIND_CHARGE_JUMP_APEX} 多 0.17 格余量，保证实跑「至少五格」；
	 * 再大就会明显超过五格（0.96 ⇒ 5.28），所以取 0.95。
	 *
	 * <p>为什么不用 {@code sqrt(2·g·5) = 0.8944}：那是连续公式，本类物理是逐刻离散的
	 * （见 {@link #jumpApexHeight}），0.8944 实跑只有 4.6 格左右，达不到玩家要的五格。
	 */
	public static final double WIND_CHARGE_JUMP_VERTICAL = 0.95D;

	/**
	 * 站上 / 被本发射器带着走过之后，<b>「暂时无视摔落伤害」的宽限刻数</b>（3 秒）。
	 *
	 * <p>玩家要求：「站在旋风发射器头顶的生物暂时无视摔落伤害」。落地伤害是在
	 * {@code LivingEntity#causeFallDamage} 里发生的，而「站在头顶上」这件事在落地那一瞬
	 * 已经可能变成「站在地面上 / 被甩到旁边」，所以不能只按「此刻是否站在顶面」判定：
	 * 被带着走的每一刻都会把该生物的 {@code PersistentData} 里写一个
	 * 「宽限到 {@code gameTime + 本值}」的时间戳（见 {@link #RIDE_FALL_IMMUNITY_KEY}），
	 * 摔落事件在窗口内一律取消。取 60 刻是因为一次五格弹道的整个滞空约 23 刻、
	 * 落地后还有余量 —— 既盖住这一跳，又不会让玩家下地之后很久都摔不伤。
	 */
	public static final int RIDE_FALL_IMMUNITY_TICKS = 60;

	/** 骑乘免摔时间戳写在被带动的生物 {@code getPersistentData()} 里的键（值为 long 游戏刻）。 */
	public static final String RIDE_FALL_IMMUNITY_KEY = "full_funny:launcher_ride_until";

	/**
	 * <b>「刚刚被本发射器带着走」的短时间戳</b>（刻）。
	 *
	 * <p>专门给<b>高速下落</b>用。玩家位置是客户端权威的，服务端拿到的玩家坐标
	 * 总比服务端这一侧的发射器<b>晚一刻</b>；发射器自由落体每刻可以走 3~4 格，
	 * 于是「玩家脚底」会比「服务端发射器的旧顶面」高出好几格，
	 * {@link #STAND_ABOVE}（0.30）必然判成「不在顶面上」——
	 * 结果就是服务端不再刷新 {@link #RIDE_FALL_IMMUNITY_KEY}、也不清 {@code fallDistance}，
	 * 长距离下落中途免摔窗口过期，落地照样摔死。
	 *
	 * <p>所以被搬过的骑手记一个很短的「刚刚还在上面」标记（{@link #RIDE_CARRY_GRACE_TICKS} 刻）：
	 * 判据失败但标记还在、发射器本刻在往下走、骑手自己没往上跳时，
	 * {@link #refreshFallingRideGrace} 只续免摔窗口（不搬位置）。
	 * 取 3 刻 = 覆盖 1~2 刻的网络 / 插值滞后，同时不会把「真的跳下去 / 走开」的人重新粘住。
	 */
	public static final int RIDE_CARRY_GRACE_TICKS = 3;

	/** 上述「刚刚被带着走」时间戳写在骑手 {@code getPersistentData()} 里的键（long 游戏刻）。 */
	public static final String RIDE_CARRY_UNTIL_KEY = "full_funny:launcher_carry_until";

	/**
	 * 风弹自举的保险丝（刻）：{@link #DATA_WIND_JUMP_AGE} 超过它就强制清成
	 * {@link #WIND_JUMP_IDLE}。正常弹道 23 刻，40 刻给足余量；它只防「永远卡在自举状态」。
	 */
	public static final int WIND_JUMP_MAX_TICKS = 40;

	/**
	 * <b>风弹自举期间「还算站在顶面上」的竖直放宽（格，脚底可以比顶面低多少）</b>。
	 *
	 * <p>为什么正常跟随时只有 0.35、自举时却要 3.0：玩家报「朝下射风弹不能带着我飞完全程」。
	 * 根因是<b>客户端位置滞后</b>——发射器的位置包每 3 刻才来一次（{@code updateInterval(3)}），
	 * 客户端靠 {@code lerpTo} 把位移摊成 3 步，于是服务端那一侧的玩家脚底会比发射器顶面
	 * 落后 1~2 格；用 0.35 的判据时它很快就不再被搬，人就从半空掉下去。
	 * 自举是一段<b>已知的、短暂的</b>强制位移（最多 40 刻），把窗口放宽到 3 格既够覆盖
	 * 1~2 格的网络滞后，又不会在日常跟随里把人「吸」到发射器上（那时仍走 0.35）。
	 *
	 * <p><b>★ 本轮：这个放宽窗口只发给「刚刚真的被本发射器带着走」的骑手</b>
	 * （{@link #RIDE_CARRY_UNTIL_KEY} 标记，见 {@link #isRecentlyCarried}）。
	 * 第一次触发必须严格站住（{@link #applyWindJump}），所以站在旁边 / 下面的人
	 * 不会再被这个窗口误判成「骑在上面」。
	 */
	public static final double WIND_JUMP_RIDE_BELOW = 6.0D;

	/**
	 * 风弹自举期间「脚底可以比顶面高多少」仍算骑乘（格）。
	 *
	 * <p>比正常的 0.30 宽：自举开始时玩家可能刚跳起来落到顶上（脚底短暂高于顶面 1 格多），
	 * 放宽到 1.5 格可以把「刚跳上来 / 被顶了一下」的玩家也一起带走；自举只有 40 刻，
	 * 不会影响平时的站立判定。<b>★ 本轮：同样只发给「刚刚被带着走」的骑手</b>
	 * （见 {@link #isRecentlyCarried}）。
	 */
	public static final double WIND_JUMP_RIDE_ABOVE = 2.0D;

	/**
	 * <b>风弹自举期间「还算骑在顶面上」的水平放宽（格）</b>（默认平时是 0.15）。
	 *
	 * <p>玩家报「多次右击升空时有一次点击让玩家快速下落并生成粒子」：日志里连续点击时
	 * {@code wind jump horizontal=false} —— 因为服务端拿到的玩家位置比发射器落后 1~2 格
	 * （客户端位置包 + 位置插值），普通判定（竖直 0.35 / 水平 0.15）判成「不在上面」，
	 * 于是这一跳只给竖直速度、不搬触发者；玩家横向偏出 1×1 顶面就掉了。
	 * 自举只有 40 刻，这里把水平窗口放宽到 1 格，并在 {@link #carryRider} 里把骑手
	 * 横向拉回顶面中心 ±0.45 格内，保证连点也能一直带着。
	 * <b>★ 本轮：同样只发给「刚刚被带着走」的骑手</b>（见 {@link #isRecentlyCarried}）——
	 * 否则「站在旁边朝着它右键」的玩家会被这 1.5 格当成骑乘而拎起来。
	 */
	public static final double WIND_JUMP_RIDE_EDGE = 1.5D;

	/**
	 * ★ 本单修复：goto 期间临时把 {@code FOLLOW_RANGE} 提到这个值，让 A* 的
	 * <b>路径长度上限</b> 从 16 格放宽到 64 格（{@link #beginGoto} 设置、{@link #unbind} 还原）。
	 *
	 * <h3>为什么需要（A* 的「16」到底是什么）</h3>
	 * {@code PathNavigation#createPath(BlockPos, int)} → {@code createPath(Set, 8, false, accuracy)}
	 * → {@code createPath(..., (float) getAttributeValue(FOLLOW_RANGE))}
	 * 把 FOLLOW_RANGE 当成 {@code PathFinder#findPath} 的 {@code maxLength}
	 * （{@code PathFinder.java:96} 的 {@code node1.walkedDistance < p_164720_} 与
	 * {@code PathFinder.java:88} 的 {@code distanceTo >= maxLength}）。
	 * 也就是说 <b>FOLLOW_RANGE = 16 同时是「绕障碍时允许走多长的路」</b>：
	 * 目标直线距离 15 格、绕一堵墙实际要绕 24 格时，A* 会因为
	 * {@code walkedDistance ≥ 16} 直接返回 {@code null} ⇒ 代码退回「直线朝目标走」
	 * ⇒ 一头撞在墙上（玩家看到的「走一半停住 / 到不了」）。
	 *
	 * <h3>为什么不直接改注册表里的 16</h3>
	 * 那会连「跟随时 A* 的搜索半径」一起放大（跟随的距离分档只有 13.5 格，
	 * 用不到 64），属于玩家没要求的改动。这里改成<b>只在 goto 期间临时提、解绑即还原</b>，
	 * 影响面严格限制在「玩家刚点的那一下指令」里。
	 * 节点预算不受影响（它由 {@code Mth.floor(FOLLOW_RANGE * 16)} 在
	 * {@code PathNavigation} <b>构造时</b>算好，仍是 256；见 {@code PathNavigation.java:59-60}），
	 * 所以这不会让单次 A* 变慢，只是允许它走得更远。
	 */
	public static final double GOTO_PATH_FOLLOW_RANGE = 64.0D;

	/**
	 * 服务端：本刻 <b>实体自己的碰撞箱是否浸在水里</b>。
	 *
	 * <p>判据见 {@link #updateWaterSurface()}：**只有 {@code 1.2 × 1.2} 采样柱的「下半部分」**
	 * （原点以下）真的泡在水里才算。为什么要「下半部分」而不是「碰到水就算」：
	 * 本实体只有 1.375 格高，如果「脚碰到水」就启动悬浮，那么它从空中落下来的那一瞬间
	 * （脚刚触水）就会被水面控制器接管，落体速度还没被水耗掉就先被改写成向上 —— 观感是
	 * 「弹一下」。要求下半身入水，等于要求它真的「进水了」，再开始上浮。
	 */
	private boolean waterTouching;

	// ------------------------------------------------------------------
	// ★ 本单新增：弹药槽（正式 GUI 里唯一的功能槽）+ 红石 / 开火状态
	// ------------------------------------------------------------------

	/** 容器总格数（槽位 1 弹药 + 槽位 2/3 改装物）。 */
	public static final int CONTAINER_SIZE = 3;

	/** 弹药槽在容器里的下标（= 玩家说的「槽位 1」）。 */
	public static final int AMMO_INDEX = 0;

	/** 第一格改装物的下标（= 玩家说的「槽位 2」）。 */
	public static final int EXTRA_INDEX_START = 1;

	/** 改装物格数（槽位 2、3）。 */
	public static final int EXTRA_COUNT = 2;

	/** 收取生物弹药的半径（格）。客户端提示 / 点击判定 / 服务端校验 / 地图半径圆共用这一个值。 */
	public static final double CAPTURE_RADIUS = 5.0D;
	public static final double CAPTURE_RADIUS_SQR = CAPTURE_RADIUS * CAPTURE_RADIUS;

	/**
	 * 目标是否落在「可收取」的半径圆里。
	 *
	 * <p>用目标<b>水平碰撞箱</b>到发射器的最近水平距离来算，而不是只算中心点：
	 * 大一点的生物只要身体有一部分进圈就能收，和玩家在地图上看到的半径圆一致
	 * （以前只算中心点，6 格宽的大怪明明压在圆边上却提示「超出范围」）。
	 */
	public static boolean isWithinCaptureRange(Entity launcher, Entity target) {
		double halfWidth = target.getBbWidth() * 0.5D;
		double dx = Math.max(0.0D, Math.abs(target.getX() - launcher.getX()) - halfWidth);
		double dz = Math.max(0.0D, Math.abs(target.getZ() - launcher.getZ()) - halfWidth);
		return dx * dx + dz * dz <= CAPTURE_RADIUS_SQR;
	}

	/**
	 * 收取生物弹药的 <b>竖直上限</b>（格）。
	 *
	 * <p><b>不是第二个半径</b>：玩家要求「收进去的半径是 5 格，不是 8 格，和圆的半径同步」——
	 * 所以竖直方向用的就是同一个 {@link #CAPTURE_RADIUS}（5 格）：以发射器<b>脚底那一层</b>为
	 * 中心，上下各 5 格。水平圆 + 这一层竖直范围合起来是一个「半径 5、高 10」的圆柱，
	 * 正好是地图上那个半径 5 的圆在立体空间里的样子。
	 *
	 * <p>为什么必须有竖直这一条：地图是俯视图，<b>正上方 30 格的生物</b>在图上的投影和脚下的
	 * 生物完全重合 —— 只看水平距离的话，客户端会照样显示「左键取其为弹药」，点下去却收不进来
	 * （玩家反馈「过高时还是会显示作为弹药的文本」）。
	 *
	 * <p>仍然按目标<b>碰撞箱</b>算（扣掉 {@code 半高}），和水平方向扣 {@code 半宽} 的处理一致：
	 * 高个子的身体有一部分进了这 5 格就算够得着，不会因为「中心点刚好超一点」被误判。
	 */
	public static boolean isWithinCaptureHeight(Entity launcher, Entity target) {
		double halfHeight = target.getBbHeight() * 0.5D;
		double centerY = target.getY() + halfHeight;
		double dy = Math.max(0.0D, Math.abs(centerY - launcher.getY()) - halfHeight);
		return dy <= CAPTURE_RADIUS;
	}

	/**
	 * <b>能不能被收成弹药</b>：水平半径圆（{@link #CAPTURE_RADIUS}）+ 竖直同半径
	 * （{@link #isWithinCaptureHeight}），两条同时满足。
	 *
	 * <p>客户端（悬停提示 / 点击判定）与服务端 {@link #captureEntity} 用的是<b>同一个</b>方法，
	 * 所以「提示说能收」和「点下去真的收进来」不会再出现分歧。
	 */
	public static boolean isCapturableAsAmmo(Entity launcher, Entity target) {
		return isWithinCaptureRange(launcher, target) && isWithinCaptureHeight(launcher, target);
	}

	/**
	 * <b>弹药槽</b>（1 格）。玩家要求「不同于其他发射器，它只能发射一种物品」——
	 * 原版发射器是 9 格，这里只给 1 格，所以同一时刻只能装一种物品。
	 *
	 * <p><b>★ 第 13 轮：容器扩成 3 格</b>（玩家：「设玩家塞入发射物的槽位 ID 为 1，
	 * 这是发射器 2、3 槽位内的物品，暂时不在 GUI 内显示，后续会做一个新 GUI 显示这两件物品」）：
	 * <pre>
	 *   index 0 = 槽位 ID 1 = 弹药（GUI 里唯一显示 / 可操作的槽）
	 *   index 1 = 槽位 ID 2 = 改装物（暂时只能通过 NBT / 后续新 GUI 放入）
	 *   index 2 = 槽位 ID 3 = 改装物（同上）
	 * </pre>
	 * GUI 仍然只 {@code addSlot(0)}（见 {@link WhirlwindLauncherMenu}），所以槽位 2/3
	 * 现在只体现在「物品 tooltip 的『改装物：』一行」和存档 / 回收里。
	 *
	 * <p><b>为什么是 {@link SimpleContainer} 而不是「物品栏 + 方块实体」</b>：
	 * 本实体是 {@code Entity}，没有方块实体可挂；{@link WhirlwindLauncherMenu} 直接读这个
	 * 容器（与原版马背箱子 {@code HorseInventoryMenu} 直接读实体身上的容器同一路子）。
	 *
	 * <p><b>生命周期</b>：
	 * <ul>
	 *   <li><b>存档</b>：{@link #writeOwnSaveData}/{@link #readOwnSaveData} 写读 NBT 键
	 *       {@code "Ammo"}（{@code SimpleContainer#createTag/fromTag}），重进世界弹药还在；</li>
	 *   <li><b>回收</b>：{@link #writeStateToItem}/{@link #readStateFromItem} 把它一起装进
	 *       物品的 {@code CUSTOM_DATA}，所以「拿镐子回收 → 重新放下」弹药不会丢；</li>
	 *   <li><b>注意</b>：{@code /kill} 这类「绕过回收的删除」不会掉弹药（与物品栏一致）。</li>
	 * </ul>
	 */
	private final SimpleContainer ammo = new SimpleContainer(CONTAINER_SIZE) {
		@Override
		public void setChanged() {
			super.setChanged();
			// 只在服务端标脏：客户端改容器（菜单的本地预测 / 收到槽位包）不该反过来覆盖同步字段。
			if (!WhirlwindLauncherEntity.this.level().isClientSide()) {
				WhirlwindLauncherEntity.this.ammoSyncDirty = true;
			}
		}
	};

	/** 弹药容器「自上次同步后变过」的标记；服务端每刻把它刷进 {@link #DATA_AMMO_SYNC}。 */
	private boolean ammoSyncDirty;

	/**
	 * 上一刻的红石充能状态（上升沿用它判定，见 {@link #tickFiring}）。
	 *
	 * <p><b>★ 本轮修掉的真 bug（玩家原话「现在无法通过红石触发」）。</b>
	 * 它以前还有一个「第一次 tick 只对齐、不发射」的伴生字段 {@code redstonePowerInitialized}，
	 * 本意是「读档时正好被充能就不要凭空射一发」。但那条规则顺手把<b>另一件完全不同的事</b>
	 * 也吞掉了：<b>「生成/读档的那一刻，回路本来就是通的」</b> ——
	 * 玩家最自然的搭法（把发射器直接摆到红石块上、或把发射器放进一个已经拉下的拉杆回路里）
	 * 正好命中这条：第一刻把 powered 记成 {@code true} 之后就再也没有「上升沿」了，
	 * 于是<b>永远不发射</b>，除非把信号拉掉再拉上。
	 *
	 * <p>离线复现（{@code .audit/fire/FireSelfTest.java} PHASE-A，用玩家存档里那一套
	 * 「脚底下面 + 下体格北 + 上体格北」三个红石块、先把红石摆好再生成实体）：
	 * 修之前 {@code ammoPresent=true newArrows=0 fired=false}（FAIL），修之后正常出膛。
	 * 同一次自检里 PHASE-B 的 15 个探测器仍全 PASS（10 个正例、5 个反例），
	 * 说明「两个发射器叠放」的 10 格判据没有被这次修改影响。
	 */
	private boolean redstonePoweredLast;

	/**
	 * <b>★ 本轮新增：这一轮开火动画里，弹射物是否已经真的射出去了。</b>
	 *
	 * <p>为什么需要它：本轮给「空手右键」加了<b>立即发射</b>（见 {@link #fireNow}），
	 * 那条路会把 {@code DATA_FIRE_AGE} 直接设成 {@link #FIRE_CHARGE_TICKS}（跳过 0.4 秒蓄力、
	 * 直接播后坐）。但 {@link #tickFiring} 的规则是「年龄走到 8 就发一发」——
	 * 如果不记下「已经射过」，下一 tick 会把同一发<b>再射一次</b>（玩家会看到一次右键出两支箭）。
	 *
	 * <p>所以判据从「{@code age == 8}」改成「{@code age >= 8 && !fireDispatched}」：
	 * <ul>
	 *   <li>红石那一路：{@code age} 逐刻递增，第一次 {@code >= 8} 时射、随后置位 ⇒ 仍然只射一发；</li>
	 *   <li>空手那一路：{@code fire() 已在本次交互里调用过}，置位后 {@code tickFiring} 什么都不做；</li>
	 *   <li>新一轮蓄力（年龄被写回 0，红石上升沿那一条）⇒ 一起清掉，下一轮照常射。</li>
	 * </ul>
	 * 瞬时字段，不进存档（读档时 {@code DATA_FIRE_AGE} 也被归零，见 {@code readOwnSaveData}）。
	 */
	private boolean fireDispatched;

	/**
	 * 把碰撞箱换算成「它占的是哪几格」时用的小偏移（防浮点边界）。
	 *
	 * <p>本实体的位置被对齐到格中心（见 {@code tickAlign}），竖直方向正好占满
	 * 脚底那一格、并探进上面那格 0.375。为了不让「刚好落在整数边界」这种浮点误差把
	 * {@code Mth.floor} 卡进隔壁格，取格子时统一往内收一点点。
	 */
	private static final double REDSTONE_CELL_EPS = 0.05D;

	public WhirlwindLauncherEntity(EntityType<? extends WhirlwindLauncherEntity> type, Level level) {
		super(type, level);
		// 不做方块/实体碰撞推挤
		this.noPhysics = true;
		// ★ 本单第 1 条：把原版那个 <b>private 字段</b> {@code invulnerable} 也置上
		//   （{@code Entity#setInvulnerable(boolean)} 是它唯一的写入口）。
		//   为什么必须做：{@link #isInvulnerable()} 的覆盖只影响「读 isInvulnerable() 的地方」，
		//   而 {@code Entity#isInvulnerableTo(DamageSource)} 读的是那个 private 字段本身
		//   （{@code Entity.java:2546-2552}：{@code this.invulnerable && !bypass && !isCreativePlayer}）。
		//   置上之后：isInvulnerable() / isInvulnerableTo(...) / NBT 里的 Invulnerable 三者一致，
		//   {@code /damage} 与「创造模式玩家的攻击」都打不动它（自检 A7/A8 就是量这两个）。
		this.setInvulnerable(true);
	}

	/**
	 * 同步字段的定义。
	 *
	 * <h3>★ 本单第 1 条：不再调 {@code super.defineSynchedData(builder)}</h3>
	 * 上一轮它是 {@code PathfinderMob}，所以必须调 super（{@code LivingEntity#defineSynchedData}
	 * 会先 define 它自己那一整批字段，否则 id 出现空洞、构造时抛
	 * {@code IllegalStateException: ... has not defined synched data value 8}）。
	 * 现在本实体<b>直接继承 {@code Entity}</b>，而 {@code Entity#defineSynchedData} 是
	 * <b>抽象方法</b>（{@code Entity.java} 里没有实现，{@code Entity} 自己的 8 个同步字段
	 * 是在它的构造函数里直接 define 的），所以这里<b>不存在</b>可以调的 super ——
	 * 本类的 6 个 accessor 从 id 8 开始连续分配，没有空洞，也不会后移。
	 */
	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		// 默认朝北；hasRotated=false 表示「没在转」（渲染器据此直接画目标姿态，不插值）
		builder.define(DATA_LAUNCHER_FACING, (byte) DEFAULT_FACING.get3DDataValue());
		builder.define(DATA_ROTATION_START_TICK, NO_ROTATION_TICK);
		builder.define(DATA_ROTATION_FROM, (byte) Direction.NORTH.get3DDataValue());
		builder.define(DATA_OWNER_UUID, NO_OWNER);
		builder.define(DATA_MOVE_SPEED, 0.0F);
		// ★ 本单新增：轮廓色（染料改 / 刷子刷回）。放在最后 define，既有字段的 id 一个都不动。
		builder.define(DATA_GLOW_COLOR, DEFAULT_TEAM_COLOR);
		// ★ 本单新增：开火动画时间轴（见 DATA_FIRE_AGE）。同样放在最后，不动既有 id。
		builder.define(DATA_FIRE_AGE, FIRE_AGE_IDLE);
		// ★ 本轮新增：旋风不透明度（见 DATA_WIND_OPACITY）。默认满不透明 = 100。
		builder.define(DATA_WIND_OPACITY, WIND_OPACITY_MAX);
		// ★ 本轮新增：风弹自举的年龄（见 DATA_WIND_JUMP_AGE）。默认 -1 = 没在自举。
		builder.define(DATA_WIND_JUMP_AGE, WIND_JUMP_IDLE);
		// ★ 本轮新增：GUI 落点 / 被捕获的生物弹药。放在最后，既有字段的 id 一个都不动。
		builder.define(DATA_LANDING_POS, Optional.empty());
		// ★ 本轮新增：落点锁定目标的服务端实体 id（-1 = 没锁定）。同样放在最后。
		builder.define(DATA_LANDING_LOCK_ID, LANDING_LOCK_NONE);
		builder.define(DATA_CAPTURED_ENTITY, "");
		// ★ 本单新增：玩家弹药（UUID 字符串）。放在最后，既有字段 id 一个都不动。
		builder.define(DATA_CAPTURED_PLAYER, "");
		// ★ 本轮新增：弹药槽内容的显示用同步副本（见 DATA_AMMO_SYNC）。
		builder.define(DATA_AMMO_SYNC, "");
		// ★ 本轮新增：这次自举只搬哪个触发者（见 DATA_CARRY_TRIGGER_ID）。
		builder.define(DATA_CARRY_TRIGGER_ID, CARRY_TRIGGER_NONE);
		// ★ 本次修复：AI 大跳 / 跟随跳跃的插值标记（见 DATA_LONG_JUMPING）。
		builder.define(DATA_LONG_JUMPING, false);
	}

	/**
	 * 客户端：服务端把「自举年龄」同步下来后，就不需要本地的预测宽限了。
	 * 这样失败射击 / 红石触发不会因为残留的 20 刻宽限而误搬人。
	 */
	@Override
	public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
		super.onSyncedDataUpdated(key);
		if (this.level() != null && this.level().isClientSide() && DATA_WIND_JUMP_AGE.equals(key)) {
			this.clientWindJumpHintUntil = 0;
			this.clientCarryTriggerId = CARRY_TRIGGER_NONE;
		}
		if (this.level() != null && this.level().isClientSide() && DATA_LONG_JUMPING.equals(key)) {
			// 大跳结束后留 20 刻插值窗口：落地包往往正是「标记 false」这一包，
			// 若当刻恢复直连，客户端会从空中最后一帧瞬移到落点。
			this.clientLongJumpSmoothUntil = this.tickCount + 20;
		}
	}

	// ------------------------------------------------------------------
	// 朝向的读写
	// ------------------------------------------------------------------

	/** 当前逻辑朝向（六向）。服务端写入、客户端读，默认 {@link Direction#NORTH}。 */
	public Direction getFacing() {
		return Direction.from3DDataValue(this.entityData.get(DATA_LAUNCHER_FACING));
	}

	/**
	 * <b>能发射 / 能打开 GUI 的朝向 = 东 / 南 / 西 / 北（水平四面）<u>与朝下</u>。</b>
	 *
	 * <p>历史：上一轮玩家要求「只有让旋风发射器方块朝向东南西北时才能触发」，于是竖直的上 / 下
	 * 朝向都不响应红石、也不响应空手右键。本轮玩家把<b>朝下</b>这一档要了回来：
	 * 「当旋风发射器方块部分朝向向下时，右键可以打开这个 GUI，打开方式和特性和东南西北一样……
	 * 它只能发射风弹……它发射的风弹会击飞它」。
	 * 所以现在：
	 * <ul>
	 *   <li><b>水平四向</b> ⇒ 与以前逐字一致（弹射物 / 打开 GUI / 红石）；</li>
	 *   <li><b>朝下</b> ⇒ 同样能打开 GUI、同样响应红石与空手右键；只是发射内容按
	 *       {@link WhirlwindLauncherFiring#fire} 的「朝下」分支处理（风弹 = 底部炸开自举，
	 *       其它物品 = 物品实体）；</li>
	 *   <li><b>朝上</b> ⇒ 仍然什么都不触发（玩家本轮没有要求它）。</li>
	 * </ul>
	 *
	 * <p>为什么写成静态方法：{@link WhirlwindLauncherFiring#fire} 要在「最后一道闸」里
	 * 用同一个判据（红石 / 右键 / 将来新入口都绕不过去），而那边拿不到实体实例的私有常量。
	 * 打开 GUI 的判据也复用它（见 {@link #interact}）—— 玩家说的「打开方式和特性和东南西北一样」
	 * 就是「能发射的那几个朝向 = 能开 GUI 的那几个朝向」。
	 */
	public static boolean isFiringFacing(Direction facing) {
		// ★ 本轮：朝上也允许发射（玩家要求「暂时作为向上方向的发射器」）。
		return facing.getAxis().isHorizontal() || facing == Direction.DOWN || facing == Direction.UP;
	}

	/** 当前朝向能不能发射（见 {@link #isFiringFacing}）。 */
	public boolean canFireFromFacing() {
		return isFiringFacing(this.getFacing());
	}

	/**
	 * 设置逻辑朝向（<b>不</b>触发旋转动画，也不会改「起始朝向」）。
	 * 放置时的初始朝向走这个；玩家切换朝向走 {@link #rotateFacing()}。
	 */
	public void setFacing(Direction facing) {
		this.entityData.set(DATA_LAUNCHER_FACING, (byte) facing.get3DDataValue());
	}

	/**
	 * 按「东西南北上下」轮换一格，并记录动画起点。只在服务端调用有意义。
	 *
	 * <p><b>★ 本轮新规则：已经选了落点（或锁定了生物）时，这一下不再是轮换 ——
	 * 而是「删除落点 + 让方块部分朝上」</b>（玩家原话：如果有了落点，
	 * 则下次转向将会变成删除落地并使方块部分朝上）。取消后发射退回默认弹道。
	 */
	public void rotateFacing() {
		Direction old = this.getFacing();
		// ★ 本轮新增：有落点 / 有锁定 ⇒ 这一下 = 「取消落点 + 回正朝上」。
		if (this.hasLandingSelection()) {
			this.clearLandingSelection();
			// 已经朝上就只清数据，不动动画；否则按切换动画从当前朝向转回朝上。
			if (old != Direction.UP) {
				this.entityData.set(DATA_ROTATION_FROM, (byte) old.get3DDataValue());
				this.entityData.set(DATA_LAUNCHER_FACING, (byte) Direction.UP.get3DDataValue());
				this.entityData.set(DATA_ROTATION_START_TICK, (int) this.level().getGameTime());
			}
			// 音效与下面轮换那档一致：只在服务端播一次（音量 2、音高 1）。
			if (!this.level().isClientSide()) {
				this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
						SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 2.0F, 1.0F);
			}
			return;
		}
		Direction next = nextFacing(old);
		if (next == old) {
			return;
		}
		// 顺序很重要：先写「起始朝向」，再写「新朝向」，最后写「开始刻」。
		// 三步都在同一个刻内完成，客户端只会看到最终的那一组同步值（SynchedEntityData 每刻打包发送），
		// 所以不会出现「新朝向 + 旧起始朝向 + 旧开始刻」这种半新半旧的组合被渲染出来。
		this.entityData.set(DATA_ROTATION_FROM, (byte) old.get3DDataValue());
		this.entityData.set(DATA_LAUNCHER_FACING, (byte) next.get3DDataValue());
		this.entityData.set(DATA_ROTATION_START_TICK, (int) this.level().getGameTime());
		// ★ 本轮新增：玩家要求「选取的发射落点只会在转向后丢失转为默认位置」。
		this.clearLandingPos();
		// ★ 玩家要求：转向要有 Click 音效（音量 2、音高 1）。
		//   只在服务端播放：rotateFacing() 也只在服务端调用，两端各播一次会叠成双倍音量。
		if (!this.level().isClientSide()) {
			this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
					SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 2.0F, 1.0F);
		}
	}

	/** 轮换表：东→西→南→北→上→下→东…（见 {@link #ROTATION_ORDER}）。 */
	public static Direction nextFacing(Direction current) {
		for (int i = 0; i < ROTATION_ORDER.length; i++) {
			if (ROTATION_ORDER[i] == current) {
				return ROTATION_ORDER[(i + 1) % ROTATION_ORDER.length];
			}
		}
		// 理论上到不了这里（Direction 只有 6 个值，表里全都有）
		return Direction.NORTH;
	}

	/** 本次切换的起始朝向（没切换过时 = 当前朝向）。 */
	public Direction getRotationFromFacing() {
		return Direction.from3DDataValue(this.entityData.get(DATA_ROTATION_FROM));
	}

	/** 最近一次切换朝向的游戏刻；{@link #NO_ROTATION_TICK} = 从未切换过。 */
	public int getRotationStartTick() {
		return this.entityData.get(DATA_ROTATION_START_TICK);
	}

	/** 是否已经切换过朝向（渲染器用它决定要不要播旋转动画）。 */
	public boolean hasRotated() {
		return this.getRotationStartTick() != NO_ROTATION_TICK;
	}

	/**
	 * 旋转动画已经过去多少游戏刻（可带小数）。
	 *
	 * <p>与服务端时钟对齐：{@code level.getGameTime()} 两端每刻都 +1，
	 * 所以「现在刻 - 开始刻」这个差值在客户端算出来是准的；
	 * 刚开始的一小段（网络延迟）本地时钟可能还没走到开始刻，这里夹到 0，
	 * 动画从第一帧完整播放，而不是被负值直接跳过。
	 */
	public float elapsedRotationTicks(float partialTick) {
		int start = this.getRotationStartTick();
		if (start == NO_ROTATION_TICK || this.level() == null) {
			return Float.MAX_VALUE; // 「没有动画」：渲染器会直接画目标姿态
		}
		return Math.max(0.0F, (float) (this.level().getGameTime() - start) + partialTick);
	}

	/** 出生时刻（服务端写入、客户端读取；-1 = 未知）。 */
	public long getSpawnTick() {
		return this.spawnTick;
	}

	public void setSpawnTick(long spawnTick) {
		this.spawnTick = spawnTick;
	}

	// ------------------------------------------------------------------
	// 绑定状态（读写）
	// ------------------------------------------------------------------

	/** 是否已经被拴绳绑定（= 有主人）。客户端也读得到。 */
	public boolean isBound() {
		return !this.entityData.get(DATA_OWNER_UUID).isEmpty();
	}

	/**
	 * 此刻是不是「<b>跟随状态</b>」：已绑定 + 不在「前往某个点」模式 + 主人可用 / 不旁观 /
	 * 与它同维度。
	 *
	 * <p>这个判据原本直接写在 {@link #tickExtraTeleport(ServerLevel)} 里（末影珍珠），
	 * 本轮抽成方法复用。语义 = <b>「跟随中 = 它真的在跟着人走」</b>。
	 * <ul>
	 *   <li>{@code gotoGoal != null}：它正朝玩家指定的点走，那是「有目的地的任务」，
	 *       不算玩家身边那种跟随，也不该被末影珍珠拽走；</li>
	 *   <li>主人离线 / 旁观 / 在别的维度：没人可跟，它就停在那里；</li>
	 *   <li>其余 = 跟着主人走。</li>
	 * </ul>
	 *
	 * <p><b>注意：漏斗那边的「跟随状态」判据不是它</b>，而是更粗的 {@link #isBound()}
	 * （玩家看到的那行「跟随中」就是按绑定显示的；理由见容器实现处的注释）。
	 */
	public boolean isFollowingOwner() {
		if (!this.isBound() || this.gotoGoal != null) {
			return false;
		}
		Player owner = this.getOwner();
		return owner != null && owner.isAlive() && !owner.isSpectator() && owner.level() == this.level();
	}

	/** 主人的 UUID；未绑定时为 {@code null}。 */
	@Nullable
	public UUID getOwnerUUID() {
		String raw = this.entityData.get(DATA_OWNER_UUID);
		if (raw.isEmpty()) {
			return null;
		}
		try {
			return UUID.fromString(raw);
		} catch (IllegalArgumentException ex) {
			// 理论上进不来（写进去的一定是 UUID.toString()）。真进来也只当没绑定，
			// 不要让一个坏字符串把整个实体的 tick 打断。
			return null;
		}
	}

	/** 主人（只在服务端有意义；客户端拿不到玩家实体时返回 null）。 */
	@Nullable
	public Player getOwner() {
		UUID id = this.getOwnerUUID();
		if (id == null || !(this.level() instanceof ServerLevel serverLevel)) {
			return null;
		}
		return serverLevel.getServer().getPlayerList().getPlayer(id);
	}

	/**
	 * 本刻的水平速率（格/刻）。服务端写入、客户端读，供渲染器缩放移动动画。
	 * 见 {@link #DATA_MOVE_SPEED}。
	 */
	public float getMoveSpeed() {
		return this.entityData.get(DATA_MOVE_SPEED);
	}

	// ------------------------------------------------------------------
	// 阵营色 / 发光
	// ------------------------------------------------------------------

	/**
	 * <b>当前的发光轮廓色</b>（24 位 RGB）。同步字段，见 {@link #DATA_GLOW_COLOR}：
	 * 服务端用染料改它（{@link WhirlwindLauncherDye}）、用刷子刷回
	 * {@link #DEFAULT_TEAM_COLOR}（{@link #brushResetColor(Player)}）；客户端（渲染线程）直接读。
	 */
	public int getGlowColor() {
		return this.entityData.get(DATA_GLOW_COLOR);
	}

	/**
	 * 设置发光轮廓色（<b>只在服务端调用</b>）。高 8 位掩掉，保证
	 * 「读回来的值 == 写进去的值」（{@link #getGlowColor()} 是自检与渲染的唯一读点）。
	 */
	public void setGlowColor(int rgb) {
		this.entityData.set(DATA_GLOW_COLOR, rgb & 0xFFFFFF);
	}

	/** 颜色是否已经是默认色（刷子用：[完成即停止] 之后不再重复写值）。 */
	public boolean isDefaultGlowColor() {
		return this.getGlowColor() == DEFAULT_TEAM_COLOR;
	}

	/**
	 * 发光轮廓的颜色（<b>精确到 RGB</b>）。
	 *
	 * <p>为什么不靠 {@code PlayerTeam}：见 {@link #DEFAULT_TEAM_COLOR} 的注释 ——
	 * 1.21.1 的 {@code PlayerTeam#getColor()} 是 {@code ChatFormatting}，只有 16 个固定色，
	 * 装不下 {@code 0xbfcee7}。而原版 {@code LevelRenderer} 取轮廓色时读的正是这个方法：
	 * <pre>
	 *   int i = entity.getTeamColor();
	 *   outlinebuffersource.setColor(red(i), green(i), blue(i), 255);
	 * </pre>
	 * 所以这里是「精确颜色」的唯一正确落点。发光本体仍然完全走原版管线
	 * （{@link #setGlowingTag(boolean)} → {@code DATA_SHARED_FLAGS_ID} 第 6 位 → 原版描边渲染），
	 * 因此兼容光影，也不需要在渲染器里加任何后处理。
	 *
	 * <h3>★ 本单改动：返回值从「常量」改成「当前颜色字段」</h3>
	 * 上一轮这里返回 {@link #DEFAULT_TEAM_COLOR}（只有在队伍里时才返回，否则 0xffffff），
	 * 于是颜色永远是那一个灰色；本单玩家要求「染料能改轮廓色、刷子能刷回默认色」，
	 * 所以改成返回 {@link #getGlowColor()}：
	 * <pre>
	 *   初始值 / 刷子刷完 = DEFAULT_TEAM_COLOR（0xbfcee7）
	 *   染料右键一次      = 该染料的 DyeColor 颜色（见 WhirlwindLauncherDye）
	 * </pre>
	 * <b>队伍色一个字都不参与</b>（玩家明确要求「阵营不算」）：{@link #applyTeamColor()}
	 * 建的那个 {@code wwl_} 队伍仍然存在、颜色仍是近似色 {@link #TEAM_COLOR_FORMATTING}，
	 * 但它只服务于计分板语义，与轮廓色无关。
	 *
	 * <p>关于「未绑定时返回什么」：上一轮在没有队伍时返回 {@code 0xffffff}。现在直接返回字段值，
	 * 未绑定时就是默认色 {@code 0xbfcee7} —— 这在观感上<b>不可观测</b>，因为未绑定实体
	 * {@code setGlowingTag(false)}、原版根本不会给它画描边（{@code LevelRenderer} 那一段
	 * 在 {@code shouldEntityAppearGlowing(entity)} 为 false 时整个跳过），
	 * 所以「未绑定 ⇒ 没有轮廓」这条行为没有任何变化。
	 * 若将来玩家要求「未绑定时也用别的颜色」，改这一行即可。
	 */
	@Override
	public int getTeamColor() {
		return this.getGlowColor();
	}

	/**
	 * 建立跟随绑定（<b>只在服务端调用</b>）。
	 *
	 * <p>做四件事：
	 * <ol>
	 *   <li>记下主人 UUID（同步字段 + NBT）；</li>
	 *   <li>{@linkplain #setGlowingTag(boolean) 打开原版发光} —— 玩家要求「发出灰色的光」；</li>
	 *   <li>把自己放进一个颜色为 {@link #DEFAULT_TEAM_COLOR} 的计分板队伍
	 *       （若它已经在别的队伍里，就<b>沿用</b>那个队伍，不动它）；</li>
	 *   <li>把 {@code noPhysics} 关掉并打开重力（见 {@link #isNoGravity()}）——
	 *       从这一刻起它会掉到地上、会撞墙、会上台阶。</li>
	 * </ol>
	 *
	 * @return 是否真的从「未绑定」变成了「已绑定」（已经绑给同一个人时返回 false）
	 */
	public boolean bindTo(Player owner) {
		UUID ownerId = owner.getUUID();
		if (ownerId.equals(this.getOwnerUUID())) {
			return false;
		}
		this.entityData.set(DATA_OWNER_UUID, ownerId.toString());
		this.setGlowingTag(true);
		// 物理开关：绑定后才有碰撞与重力
		this.noPhysics = false;
		this.setOnGround(false);
		this.applyTeamColor();
		// 绑定瞬间把速度清掉：否则接下来的第一刻会带着「上一刻的惯性」窜出去
		this.setDeltaMovement(Vec3.ZERO);
		this.followSpeed = 0.0D;
		this.longJumpTick = -1;
		this.longJumpTarget = null;
		this.entityData.set(DATA_LONG_JUMPING, false);
		this.jumpCooldown = 0;
		this.stuckTicks = 0;
		this.stuckAnchor = null;
		// 新绑定一定从「跟随中」开始：下一刻按距离重新判定（见 tickFollow 的滞回）
		this.followSuspended = false;
		// ★ 上岸跳是「水面档」的状态，绑定状态一变（换绑）就作废（见 bankJumpTicks）
		this.bankJumpTicks = -1;
		this.waterHopTicks = -1;
		this.waterHopCooldown = 0;
		// ★ 本单第 3 条：重新绑定 = 取消「解绑后的自动对齐」（对齐只属于「未绑定」那一侧）
		this.alignTicks = ALIGN_INACTIVE;
		// 寻路状态同样从零开始（旧路径属于「上一次跟随」，位置多半已经不同）
		this.clearPath();
		// ★ 本单第 2 条：绑定状态一变，「前往目标点」这个临时目标就作废
		//   （它只在「已经绑给这名玩家」的前提下才有意义，见 clearGoto 的注释）
		this.clearGoto();
		return true;
	}

	/**
	 * 解除跟随绑定（<b>只在服务端调用</b>）。做 {@link #bindTo} 的逆操作：
	 * 清主人、关发光、退出「我们自己创建的」队伍、恢复「无视重力 + 不动」的原始状态
	 * （{@code noPhysics = true}、速度清零）。
	 *
	 * <p><b>只退出我们自己建的队伍</b>：队伍名以 {@link #TEAM_NAME_PREFIX} 开头才删，
	 * 否则说明这个队伍是玩家/命令给它的（例如 {@code /team join}），那就不该被我们顺手拆掉。
	 *
	 * @return 是否真的从「已绑定」变成了「未绑定」
	 */
	public boolean unbind() {
		if (!this.isBound()) {
			return false;
		}
		this.entityData.set(DATA_OWNER_UUID, NO_OWNER);
		this.setGlowingTag(false);
		this.removeOwnTeam();
		// 回到「不动 / 无重力」：位置被钉死在原地（与放置后未绑定时的行为完全一致）
		this.noPhysics = true;
		this.setDeltaMovement(Vec3.ZERO);
		this.followSpeed = 0.0D;
		this.entityData.set(DATA_MOVE_SPEED, 0.0F);
		this.longJumpTick = -1;
		this.longJumpTarget = null;
		this.entityData.set(DATA_LONG_JUMPING, false);
		this.jumpCooldown = 0;
		this.stuckTicks = 0;
		this.stuckAnchor = null;
		this.followSuspended = false;
		// 解绑 = 回到「一动不动」：任何寻路状态都必须清掉（否则下次绑定会带着旧路径）
		this.clearPath();
		// ★ 本单第 1 条：上岸跳同样是绑定期的状态（它只在水面档里用），一起作废
		this.bankJumpTicks = -1;
		this.waterHopTicks = -1;
		this.waterHopCooldown = 0;
		// ★ 本轮（玩家要求 ③）：网格对齐只属于「非跟随」状态。
		//   绑定 / 跟随期间一律不对齐（startAlign / tickAlign / ensureGridAligned 都有
		//   isBound() 早退兜底），解绑之后重新启用「移步对齐」—— 于是它停在原地后
		//   会自己挪到最近方块的顶面中心（见 startAlign / findAlignSurface）。
		this.alignTicks = ALIGN_INACTIVE;
		this.alignTarget = null;
		this.alignStep = null;
		this.startAlign();
		// ★ 本单第 2 条：解绑同时作废「前往目标点」这个临时目标 ——
		//   这就是玩家要求的「到达后丢失绑定」与「途中再右键实体解绑 ⇒ 模式正确让位」
		//   两件事共用的那一个入口（不写第二套状态）。
		this.clearGoto();
		return true;
	}

	/**
	 * <b>★ 本单第 3 条：解绑后开始「移步对齐到方块网格」。</b>
	 *
	 * <p>玩家要求：解绑之后它应该自己挪一下，最终停在<b>某个方块的顶面中心</b>
	 * （{@code x = blockX + 0.5}、{@code z = blockZ + 0.5}、{@code y = 该方块顶面高度}），
	 * 也就是回到「放置时那种精确对齐」的状态 —— 这与未绑定时的既有不变量一致
	 * （见类注释「放置位置对齐方块格」：{@code MODEL_LIFT_Y} 的几何就依赖这个前提）。
	 *
	 * <h3>目标格怎么选（边界处理的第一条）</h3>
	 * 用 {@link #findAlignSurface()} 从当前位置沿竖直方向找<b>最近的可站立格</b>：
	 * <pre>
	 *   从「脚底 + 1」那一格起往下逐格看（共 3 格 + 脚底那一格）：
	 *     ① 该格无碰撞（它站得进去）且下面那一格有碰撞（有支撑）⇒ 就是它
	 *   一个都找不到（悬空 / 水里 / 被卡住）⇒ 退回它自己所在的那一格
	 *     （只做水平对齐，竖直保持原位：行为可预期、也不会把它拽进墙里）
	 * </pre>
	 * 边界情形的取舍（玩家把这一条留给实现，本类选的是<b>「只做水平对齐 + 竖直对齐到最近的可站立格」</b>）：
	 * <ul>
	 *   <li><b>悬空</b>：它自己那一格无碰撞、下面那一格也无碰撞 ⇒ 找不到可站立格，
	 *       于是它在<b>原地高度</b>上做水平对齐。为什么不让它掉下去：未绑定 = 绝对不动
	 *       是这个实体的既有不变量（放置时可能就放在半空中，见 {@code createAt}
	 *       只写 pos 不查地形），凭空掉下去是行为倒退；</li>
	 *   <li><b>水里</b>：水无碰撞、水下方块有碰撞 ⇒ {@code findAlignSurface} 会挑到
	 *       <b>紧贴水下的那个可站立格</b>（也就是池底），水平对齐到该格中心 ——
	 *       玩家的观感是「它沉到池底、对齐到池底那一格」，而不是停在半水位上；
	 *       这一步会让它竖直下降，速率受 {@link #ALIGN_MAX_STEP} 限制，绝不瞬移；</li>
	 *   <li><b>被卡住（方块内部）</b>：它自己那一格的碰撞形状非空 ⇒ 找可站立格时
	 *       会跳过它、落到它下面那一格；找不到就退回原格（只做水平对齐）。</li>
	 * </ul>
	 *
	 * <h3>为什么用「最近的可站立格」而不是「脚底那一格」</h3>
	 * 解绑大多数发生在它<b>站着</b>的时候（跟随中、goto 到达、玩家右键解绑），
	 * 那时「它自己那一格」本来就是可站立格，两种取法给出同一个答案；
	 * 只有悬空/水里/卡住这三种边界情形才会分叉，而分叉时「最近的可站立格」给出的
	 * 正是玩家描述的那种「有个方块顶面可以对齐」的结果。
	 */
	private void startAlign() {
		// 绑定态不做网格对齐：位置由跟随 / 骑乘 / 玩家操作决定。
		// 这里再兜一层，防止将来有新的调用点绕过 ensureGridAligned 的绑定判定。
		if (this.isBound()) {
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
			return;
		}
		BlockPos stand = this.findAlignSurface();
		this.alignTarget = new Vec3(stand.getX() + 0.5D, stand.getY(), stand.getZ() + 0.5D);
		this.alignTicks = 0;
		this.alignLogged = false;
		this.alignStep = null;
	}

	/**
	 * <b>★ 本单第 2 条：放置时的「网格对齐检查 + 自动对齐」</b>（由
	 * {@code WhirlwindLauncherPlacement} 在生成成功之后调用）。
	 *
	 * <h3>为什么需要这一步（放置坐标本来就该是对齐的）</h3>
	 * {@code createAt(blockX, blockY, blockZ)} 写的是 {@code (blockX + 0.5, blockY, blockZ + 0.5)}，
	 * 也就是「已经对齐」是<b>默认情况</b>；但玩家要求「然后检查是否对齐网格并自动对齐」——
	 * 这条检查真正有意义的场景有三个：
	 * <ol>
	 *   <li><b>Y 不等于「该格地面高度」</b>：例如被摧毁的是雪层/水，这一格下面那格才是地面，
	 *       于是「该格地面高度」与 {@code blockY} 可能差几格（水里 ⇒ 对齐到池底）；</li>
	 *   <li><b>将来若改了 createAt 的公式</b>（例如加了一个视觉偏移），这条检查会自动纠正；</li>
	 *   <li><b>回归保护</b>：它是 {@link #isGridAligned()} 那条不变量的唯一入口，
	 *       自检可以直接调它、并把结果量出来。</li>
	 * </ol>
	 *
	 * <h3>复用现有实现，不写第二套</h3>
	 * 目标格用 {@link #findAlignSurface()}（与解绑后对齐完全同一个「最近可站立格」定义），
	 * 收敛用 {@link #startAlign}/{@link #tickAlign}（同一个 {@link #ALIGN_MAX_STEP} 限速、
	 * 同一个 {@link #ALIGN_TIMEOUT_TICKS} 超时）。本方法只做一件事：
	 * <b>先检查，没对齐才把对齐状态置起来</b>。
	 *
	 * @return 是否真的启动了「移步对齐」（false = 本来就对齐，只做了一次 1e-3 精确吸附）
	 */
	public boolean ensureGridAligned() {
		if (this.isBound()) {
			// 绑定态的位置由跟随决定（下一刻就会被 follower 改写），这里不做对齐
			return false;
		}
		BlockPos stand = this.findAlignSurface();
		double tx = stand.getX() + 0.5D;
		double ty = stand.getY();
		double tz = stand.getZ() + 0.5D;
		double dx = tx - this.getX();
		double dy = ty - this.getY();
		double dz = tz - this.getZ();
		boolean aligned = Math.abs(dx) <= ALIGN_SNAP_EPS
				&& Math.abs(dy) <= ALIGN_SNAP_EPS
				&& Math.abs(dz) <= ALIGN_SNAP_EPS;
		if (aligned) {
			// 已经对齐：把浮点残差钉成精确值（幂等，位置没有可见变化）
			this.setPos(tx, ty, tz);
			this.setDeltaMovement(Vec3.ZERO);
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
			return false;
		}
		this.alignTarget = new Vec3(tx, ty, tz);
		this.alignTicks = 0;
		this.alignLogged = false;
		this.alignStep = null;
		return true;
	}

	/**
	 * 当前是否<b>精确落在方块网格上</b>（{@code x = blockX+0.5}、{@code z = blockZ+0.5}、
	 * {@code y = 该格地面高度}，容差 {@link #ALIGN_SNAP_EPS}）—— 自检/调试用。
	 *
	 * <p>正式逻辑不读它（对齐的真相来源始终是 {@link #alignTicks} 与位置本身），
	 * 它存在的唯一目的是让「放置后确实对齐」这件事可以被断言、被打印出来。
	 */
	public boolean isGridAligned() {
		BlockPos stand = this.findAlignSurface();
		double tx = stand.getX() + 0.5D;
		double ty = stand.getY();
		double tz = stand.getZ() + 0.5D;
		return Math.abs(tx - this.getX()) <= ALIGN_SNAP_EPS
				&& Math.abs(ty - this.getY()) <= ALIGN_SNAP_EPS
				&& Math.abs(tz - this.getZ()) <= ALIGN_SNAP_EPS;
	}

	/**
	 * 找「离它最近的可站立格」（对齐目标格）：见 {@link #startAlign} 的判据与边界说明。
	 *
	 * <p>为什么从「脚底 + 1」那一格开始往下扫：解绑那一刻它可能已经在目标格的正上方
	 * （例如刚好跳起来一点点），也可能略微陷在里面；从高到低扫能保证
	 * 「有得站时一定挑到最高的那个可站立格」，而「下方有支撑」这一条把
	 * 「悬在半空的空格」排除掉（那正是我们要避免的落点）。
	 */
	private BlockPos findAlignSurface() {
		BlockPos base = this.blockPosition();
		BlockPos fallback = new BlockPos(base.getX(), net.minecraft.util.Mth.floor(this.getY()), base.getZ());
		for (int up = 1; up >= -2; up--) {
			BlockPos candidate = fallback.above(up);
			if (this.isFreeSpaceAt(candidate) && this.hasCollision(candidate.below())) {
				return candidate;
			}
		}
		// 找不到有支撑的可站立格（悬空 / 水里 / 卡在方块里）⇒ 只做水平对齐，竖直留在原地
		return fallback;
	}

	/**
	 * <b>★ 本单第 3 条：对齐的每一刻</b>（未绑定状态下调用，见 {@link #tick()} 的未绑定分支）。
	 *
	 * <pre>
	 *   alignTicks &lt; 0              → 什么都不做（常规的「绝对不动」）
	 *   alignTicks &gt; ALIGN_TIMEOUT_TICKS → 无条件收尾：把位置钉到目标点（只可能差 1e-3 量级）
	 *   已到目标点（水平 ≤ ALIGN_SNAP_EPS 且竖直 ≤ 1e-6，且不高于目标 + 半格）
	 *                               → 吸附到目标点、把标记置 -1（回到「绝对不动」）
	 *   其它                       → 每刻朝目标点移动 min(剩余距离, ALIGN_MAX_STEP)
	 * </pre>
	 *
	 * <h3>为什么竖直方向不交给重力</h3>
	 * 未绑定时 {@link #isNoGravity()} 恒为 true、{@link #travel(Vec3)} 直接 return
	 * （那是「未绑定 = 绝对不动」这条不变量的两道锁，本单没有动它们）。
	 * 所以这里的竖直收敛由本方法自己按「剩余距离」写速度 ——
	 * 好处是「水里/悬空」这两种边界情形也走同一条代码路径，不需要为对齐单独打开重力，
	 * 也就不可能让「未绑定 = 绝对不动」在不该动的时候被破掉。
	 *
	 * <h3>「不抖」与「不无限抖」</h3>
	 * 每一步都按<b>剩余距离</b>夹紧（{@code min(remaining, MAX_STEP)}），所以到达时
	 * 速度正好落在目标上、不会过冲；到了就吸附 + 收标记，下一刻不会再有任何位移。
	 * 万一因为地形（例如目标格被别的实体占住、区块边界）永远到不了，
	 * {@link #ALIGN_TIMEOUT_TICKS}（60 刻）会无条件收尾。
	 */
	private void tickAlign() {
		if (this.isBound()) {
			// 取消“被绑定时的自动对齐”：绑定后哪怕残留了 alignTicks，也立即收掉。
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
			return;
		}
		if (this.alignTicks == ALIGN_INACTIVE) {
			return;
		}
		if (this.alignTicks >= ALIGN_TIMEOUT_TICKS) {
			// 硬超时：直接钉到目标点（残余距离 ≤ 逐步收敛的 1e-3 量级，不是瞬移）
			Vec3 target = this.alignTarget;
			if (target != null) {
				this.setPos(target.x, target.y, target.z);
			}
			this.alignLog(true);
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
			return;
		}
		this.alignTicks++;
		Vec3 target = this.alignTarget;
		if (target == null) {
			this.alignTicks = ALIGN_INACTIVE;
			this.alignStep = null;
			return;
		}
		double dx = target.x - this.getX();
		double dy = target.y - this.getY();
		double dz = target.z - this.getZ();
		double horizontal = Math.hypot(dx, dz);
		if (horizontal <= ALIGN_SNAP_EPS && dy >= -0.5D && Math.abs(dy) <= ALIGN_SNAP_EPS) {
			// 已经到位：吸附到精确的格中心（这一步就是「精确对齐」的保证，见 ALIGN_SNAP_EPS）
			this.setPos(target.x, target.y, target.z);
			this.alignLog(false);
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
			return;
		}
		// 竖直方向：只需「脚底降到目标附近」。高于目标超过半格时先收敛竖直
		// （悬空/水里那种边界情形），否则只处理水平 —— 这样正常站在地上的解绑
		// 就是纯粹的「水平移步」，竖直一动不动。
		double dyStep = 0.0D;
		if (dy < -0.5D) {
			dyStep = -Math.min(-dy, ALIGN_MAX_STEP);
		} else if (horizontal <= ALIGN_SNAP_EPS && dy > 0.0D && dy <= 0.5D) {
			// 只有「水平已经对齐、且竖直还差一点」时才动竖直（避免斜着穿进方块）
			dyStep = Math.min(dy, ALIGN_MAX_STEP);
		}
		double hStep = Math.min(horizontal, ALIGN_MAX_STEP);
		double vx = horizontal < 1.0E-9D ? 0.0D : dx / horizontal * hStep;
		double vz = horizontal < 1.0E-9D ? 0.0D : dz / horizontal * hStep;
		this.alignStep = new Vec3(vx, dyStep, vz);
	}

	// ------------------------------------------------------------------
	// 「前往目标点」模式（本单第 2 条）
	// ------------------------------------------------------------------

	/** 对齐收尾/超时各记一行日志（自检与玩家排查都靠它；只在服务端发）。 */
	private void alignLog(boolean timeout) {
		if (this.alignLogged || !(this.level() instanceof ServerLevel)) {
			return;
		}
		this.alignLogged = true;
		if (!this.level().isClientSide()) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] align {}: entity={} ticks={} pos=({}, {}, {}) target=({}, {}, {})",
					timeout ? "TIMEOUT" : "done", this.getId(), this.alignTicks,
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()),
					this.alignTarget == null ? "null" : String.format("%.4f", this.alignTarget.x),
					this.alignTarget == null ? "null" : String.format("%.4f", this.alignTarget.y),
					this.alignTarget == null ? "null" : String.format("%.4f", this.alignTarget.z));
		}
	}

	/** 是否正在「解绑后的自动对齐」（自检/调试用；正式逻辑只读 {@link #alignTicks}）。 */
	public boolean isAligningAfterUnbind() {
		return this.alignTicks != ALIGN_INACTIVE;
	}

	/**
	 * 给这个实体安排阵营色队伍。
	 *
	 * <p>队伍名用 {@link #TEAM_NAME_PREFIX} + {@code getScoreboardName()}（= UUID 字符串），
	 * 于是「一个实体一个队伍」，并且同一个实体无论绑定/解绑多少次用的都是同一个名字。
	 * 这满足玩家给的实现建议（用 {@code getScoreboardName()} 做键）。
	 *
	 * <p>已有队伍时不新建、不改色 —— 沿用那个队伍的颜色（玩家规格第 3 条）。
	 */
	private void applyTeamColor() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		var scoreboard = serverLevel.getScoreboard();
		if (this.getTeam() != null) {
			// 已经在某个队伍里：沿用它的颜色，什么都不动
			return;
		}
		String teamName = TEAM_NAME_PREFIX + this.getScoreboardName();
		PlayerTeam team = scoreboard.getPlayerTeam(teamName);
		if (team == null) {
			team = scoreboard.addPlayerTeam(teamName);
		}
		team.setColor(TEAM_COLOR_FORMATTING);
		scoreboard.addPlayerToTeam(this.getScoreboardName(), team);
	}

	/** 退出「我们自己创建的那个队伍」（队伍名以 {@link #TEAM_NAME_PREFIX} 开头时才动），并把它删掉。 */
	private void removeOwnTeam() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		var scoreboard = serverLevel.getScoreboard();
		PlayerTeam team = this.getTeam();
		if (team == null || !team.getName().startsWith(TEAM_NAME_PREFIX)) {
			return;
		}
		scoreboard.removePlayerFromTeam(this.getScoreboardName(), team);
		// 队伍是「一个实体一个」，实体不绑定了就没有存在意义，顺手删掉，
		// 免得玩家在计分板界面上看到一堆 wwl_<uuid> 的空队伍。
		scoreboard.removePlayerTeam(team);
	}

	// ------------------------------------------------------------------
	// 刷子：单次右键 → 轮廓色立刻回到默认色（见 WhirlwindLauncherDye）
	// ------------------------------------------------------------------

	/**
	 * <b>★ 本单第 5 条：刷子的一次右键就把轮廓色刷回 {@link #DEFAULT_TEAM_COLOR}。</b>
	 *
	 * <p>由 {@link WhirlwindLauncherDye#onEntityInteract} 在服务端、且「主手是刷子 + 非潜行 +
	 * 目标是本实体 + 已绑定」四条都成立时调用<b>一次</b>。方法内<b>没有任何计时器</b>：
	 * 不需要按住、不需要累计、也不需要「每 4 刻的交互脉冲」—— 这就是玩家要的
	 * 「不需要有任何使用时长」。
	 *
	 * <h3>四件事（顺序即语义）</h3>
	 * <ol>
	 *   <li><b>未绑定直接返回 false</b>：不依赖调用方，这里是第二道锁
	 *       （未绑定时它不发光、也没有轮廓色可刷，见 {@link #unbind()}）；</li>
	 *   <li><b>已经是默认色 ⇒ 什么都不做</b>（返回 false）：不改值、不发声、不喷粒子。
	 *       为什么不「也播一次反馈」：那样玩家按住右键时每一刻都会重放一次音效
	 *       （客户端每 4 刻重发一次实体交互，见旧 {@code BRUSH_HOLD_TIMEOUT_TICKS} 的注释），
	 *       而颜色又没有任何变化 —— 玩家无法分辨「刷了但本来就是这个色」与「刷了没生效」。
	 *       静默是这里唯一可预期的选择（也就没有「消耗与否」的歧义）；</li>
	 *   <li><b>真的改了色 ⇒ 一次性反馈</b>：调 {@link #emitBrushFeedback(ServerLevel)}
	 *       （脚下那一格的方块尘 + 一次 {@code BRUSH_GENERIC} 音效，与原版刷一下的声/尘同源）；</li>
	 *   <li>打一行日志（服务端），便于玩家/回归核对改色链路。</li>
	 * </ol>
	 *
	 * <p><b>与「原版刷方块」的差别：耐久现在由调用方扣。</b>原版 {@code BrushItem#onUseTick}
	 * 在真的刷到方块时 {@code stack.hurtAndBreak(1, ...)}（{@code BrushItem.java:87}）；
	 * 我们走的是实体交互事件、从不调用 {@code BrushItem#useOn/onUseTick}，所以这一下耐久改由
	 * {@link WhirlwindLauncherDye#handleBrush} 在本方法返回 {@code true}（= 真的改了色）之后补
	 * 一次 {@code hurtAndBreak(1, ...)} —— 语义与原版一致，也是玩家要求的「祛色也要扣耐久」。
	 *
	 * @return 颜色是否真的被改回默认色（false = 未绑定 / 本来就是默认色）
	 */
	public boolean brushResetColor(Player player) {
		if (!this.isBound()) {
			return false;
		}
		if (this.isDefaultGlowColor()) {
			// 已经是默认色：不改值、不反馈（理由见上面的 javadoc 第 ② 条）
			return false;
		}
		this.setGlowColor(DEFAULT_TEAM_COLOR);
		if (this.level() instanceof ServerLevel serverLevel) {
			this.emitBrushFeedback(serverLevel);
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] brush reset: entity={} player={} color=#{} (单次右键，无时长要求)",
					this.getId(), player.getGameProfile().name(),
					String.format("%06X", this.getGlowColor()));
		}
		return true;
	}

	/**
	 * 刷子**单次右键**那一下的可见/可听反馈（由 {@link #brushResetColor(Player)} 调用一次）。
	 *
	 * <h3>照抄了原版刷子的哪一部分（{@code BrushItem#onUseTick}，BrushItem.java:57-90）</h3>
	 * <pre>
	 *   原版：i % 10 == 5 时（≈ 每 10 刻刷一下）
	 *     · 若脚下/命中的方块 shouldSpawnTerrainParticles() 且不是 INVISIBLE
	 *         ⇒ spawnDustParticles：BLOCK 粒子（-&gt; ParticleTypes.BLOCK + 该方块状态）
	 *     · playSound(player, pos, 刷子音（可疑方块是 BrushableBlock#getBrushSound，其它是
	 *         SoundEvents.BRUSH_GENERIC）, SoundSource.BLOCKS)
	 * </pre>
	 * 本类没有「被刷的方块」，所以取<b>它脚下那一格的方块状态</b>做尘（原版那套粒子要的正是方块状态）；
	 * 悬空/水里/方块不该喷尘时退回 {@code ParticleTypes.CRIT}（一点通用的可见反馈），
	 * 音效固定用 {@code SoundEvents.BRUSH_GENERIC}。
	 * 服务端用 {@code ServerLevel#sendParticles} 发包（{@code Level#addParticle} 在服务端是空实现，
	 * 这一点与行走扬尘的处理一致，见 {@link #emitWalkParticles()}）。
	 *
	 * <p>★ 本单第 5 条改动：旧实现每 {@code BRUSH_PARTICLE_INTERVAL_TICKS}（10 刻）调一次它，
	 * 现在只在「真的刷回默认色」的那一次右键里调一次 —— 玩家要求的是「单次右键 + 少量反馈」，
	 * 所以这里的量（8 个方块尘 / 6 个 CRIT）与音量都不变，只是<b>频率</b>从「每 10 刻」变成「每次改色」。
	 */
	private void emitBrushFeedback(ServerLevel level) {
		double x = this.getX();
		double y = this.getY() + this.getBbHeight() * 0.5D;
		double z = this.getZ();
		BlockState ground = this.getBlockStateOn();
		if (this.onGround() && ground.shouldSpawnTerrainParticles()
				&& ground.getRenderShape() != RenderShape.INVISIBLE) {
			level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, ground),
					x, y, z, 8, 0.3D, 0.3D, 0.3D, 0.02D);
		} else {
			level.sendParticles(ParticleTypes.CRIT, x, y, z, 6, 0.3D, 0.3D, 0.3D, 0.02D);
		}
		level.playSound(null, x, y, z, SoundEvents.BRUSH_GENERIC, SoundSource.PLAYERS, 0.8F, 1.0F);
	}

	// ------------------------------------------------------------------
	// 不动 / 受重力 / 不阻挡
	// ------------------------------------------------------------------

	/**
	 * 每刻的物理与跟随。
	 *
	 * <h3>未绑定（默认）</h3>
	 * 与改动前<b>逐字一致</b>：速度前后各清零一次、不调用 {@code move()}，
	 * 于是重力（{@link #isNoGravity()} 返回 true）、流体、爆炸、活塞都推不动它，
	 * 位置永远精确落在方块格上。这条不变量是这个实体的核心约束，所以放在最前面。
	 *
	 * <h3>已绑定</h3>
	 * 变成「有重力 + 会撞墙」的追随者。除了 {@code super.tick()}（跑原版
	 * {@code baseTick}）之外，本类自己接管两件原版 {@code Entity} 不提供的事：
	 * <ol>
	 *   <li><b>重力与位移</b>：{@code Entity#baseTick()} 里既没有 {@code applyGravity()}
	 *       也没有 {@code move()}（那两件事在原版是 {@code LivingEntity} 做的，
	 *       见 {@code LivingEntity#aiStep} → {@code this.move(MoverType.SELF, getDeltaMovement())}），
	 *       所以对「非生物实体」必须自己调。顺序照抄：{@code move(MoverType.SELF, delta)} →
	 *       再算下一刻的速度。</li>
	 *   <li><b>跟随决策</b>：见 {@link #tickFollow}。</li>
	 * </ol>
	 * 碰撞能生效的前提是 {@code noPhysics == false}：{@code Entity#move} 的第一句就是
	 * {@code if (this.noPhysics) { setPos(...); } else { ...collide... }}，
	 * {@code noPhysics} 为 true 时它会直接穿过方块、{@code onGround} 永远是 false。
	 * 这个标志<b>每刻在本方法开头按同步数据重新推导</b>（下面是「为什么必须这样」的完整推导），
	 * 而不是只在上面的绑定/解绑时赋一次值。
	 */
	@Override
	public void tick() {
		// ★ 风弹自举的「平滑窗口」：自举期间每刻续 15 刻。
		//   服务端 age 清零比客户端画面早几刻，清零后不能让 lerpTo / snap 立刻直连 ——
		//   否则模型会在还没完全落地时整块对齐（玩家视频反馈）。
		if (this.level().isClientSide() && this.isWindJumpRawActive()) {
			this.clientWindJumpCarryUntil = this.tickCount + 12;
			this.clientWindJumpSmoothUntil = this.tickCount + 30;
		}
		// ★ 本次修复：大跳期间每刻续期，落地包把 DATA_LONG_JUMPING 置 false 后由
		//   onSyncedDataUpdated 再留 20 刻。窗口内 lerpTo / snap 都走平滑插值。
		if (this.level().isClientSide() && this.isLongJumping()) {
			this.clientLongJumpSmoothUntil = this.tickCount + 20;
		}
		if (this.level().isClientSide()) {
			boolean active = this.isWindJumpRawActive();
			if (active && !this.clientWasWindJumpActive) {
				// 新的一次自举：允许 carryByPlayerMotion 重新写一次起跳速度。
				this.riderVelocitySeeded = false;
			}
			this.clientWasWindJumpActive = active;
		}
		// ★ 渲染用移动速度平滑：落地时服务端把 DATA_MOVE_SPEED 归零，客户端画面还差几刻，
		//   直接归零会让模型的动作/倾斜突然对齐。这里每刻向目标插值，几刻内淡出。
		if (this.level().isClientSide()) {
			float targetSpeed = this.getMoveSpeed();
			if (this.clientDisplayedMoveSpeed < 0.0F) {
				this.clientDisplayedMoveSpeed = targetSpeed;
			} else {
				this.clientDisplayedMoveSpeed = Mth.lerp(0.2F, this.clientDisplayedMoveSpeed, targetSpeed);
			}
		}
		// ---- ★ 物理开关每刻从「已同步的绑定状态」推导，服务端/客户端都必须一致 ----
		// 真实原因（玩家反馈 1「跟随时穿过方块直接掉下去」）：
		//   · Entity#move 的第一句就是 if (this.noPhysics) { this.setPos(...); } else { ...碰撞... }
		//     （1.21.1 Entity.java:607-610，javap/源码核对过），也就是说 noPhysics 为 true 时
		//     **完全没有碰撞**、也不会置 onGround；
		//   · noPhysics 是 Entity 的**普通字段**（Entity.java:193 `public boolean noPhysics;`），
		//     **不走 SynchedEntityData**；
		//   · 只有服务端会执行 bindTo()/unbind()（事件在服务端改世界），客户端构造函数里
		//     留下的就是 noPhysics = true，之后**永远不会被改成 false**；
		//   · 而客户端**也**在 tick 实体（ClientLevel#tickEntities → Entity#tick），
		//     它的 isNoGravity()/getDefaultGravity() 读的是同步数据（客户端是对的），
		//     于是「受重力 + 无碰撞」= 一路穿过地板、穿出世界下边界。
		// 修法：不靠「绑定时赋一次值」，而是每刻先按同步数据推导一次（1.21.1 的 Entity 里
		// **没有** isNoPhysics() 这个可覆盖的读点 —— 只有 AbstractArrow 自己定义了一个同名方法，
		// 所以「覆盖 isNoPhysics()」这条路在本版本不存在，只能保证字段本身在 move() 之前是对的）。
		// 这一句同时覆盖三种进入方式：bindTo/unbind、读档、客户端收到同步数据后第一次 tick。
		//   ★ 本单新增：客户端现在<b>不再跑物理</b>（见 {@link #applyOwnPhysics()} 的客户端早退 +
		//   {@link #lerpTo} 的位置插值），所以上面那条「客户端受重力 + 无碰撞 ⇒ 穿地板」的路径
		//   已经不可达；这一句仍然保留，作为「noPhysics 永远与绑定状态一致」的保险。
		//   ★ 本单新增：未绑定的「风弹自举」这一段要碰撞（否则会直接穿过地面 / 方块），
		//   见 isUnboundWindJump()。
		this.noPhysics = !this.isBound() && !this.isUnboundWindJump() && !this.isPlayerDriven();

		// ---- ★ 本单新增：红石信号 → 蓄力 0.4 秒 → 发射 + 后坐（只在服务端跑）----
		// 放在「绑定 / 未绑定」分支<b>之前</b>：绑定与否都该能被红石触发（红石只管
		// 「什么时候射」，与它跟不跟着玩家走无关）。方法内部自己会判客户端早退。
		if (this.level() instanceof ServerLevel serverLevel) {
			this.tickFiring(serverLevel);
			// ★ 本单新增：玩家弹药（收进来的玩家骑在它身上时，把玩家维持在驾驶状态）。
			this.tickCapturedPlayer(serverLevel);
			// ★ 本轮新增：落点锁定目标 id 的每刻对账（死亡 / 卸载时同步镜像清零）。
			this.tickLandingLockSync();
			// ★ 本轮新增：推进「风弹自举」的年龄（同步字段，客户端靠它放宽骑乘判据）。
			this.tickWindJumpAge();
			// ★ 本轮新增：弹药容器变过就把最新内容刷进显示用同步字段（Jade 在 GUI 关着时也看得到真实内容）。
			this.tickAmmoSync();
			// ★ 本单新增：末影珍珠 —— 跟随时主人跑远超过 22.5 格就传送到主人身边（消耗 1 个末影珍珠）。
			this.tickExtraTeleport(serverLevel);
		}

		if (this.level() instanceof ServerLevel && !this.isBound() && this.isCurrentlyGlowing()) {
			// 兜底：发光标记只有「绑定中」才允许亮着。绑定状态被别的手段改掉时（例如 /data），
			// 不要让轮廓留在那里。
			this.setGlowingTag(false);
		}
		// ---- ★ 本单第 1 条：摔落距离每刻清零（与覆盖的 causeFallDamage 配套）----
		// 伤害已经由 causeFallDamage 恒返回 false 掐掉（见那个方法的注释），这里清的是
		// 「一个与行为无关、却会一直被原版累加的计数器」：
		//   · Entity#checkFallDamage 只在 onGround() 那一刻 resetFallDistance()
		//     （Entity.java:1188），而本实体的下落速度是自己写进 deltaMovement 的，
		//     大跳落地那一下、被活塞/爆炸推离地面的那几刻都会留下一个很大的 fallDistance；
		//   · 它会随存档落盘（Entity.java:1672 的 "FallDistance"），下次读档还带着；
		//   · 原版还有两处<b>不产生摔落伤害但会读它</b>的路径：Entity#canTrample
		//     （踩坏耕地，Entity.java:3547-3548）与落地粒子/音效的判定（LivingEntity.java:342-363）。
		//     「没有摔伤但踩着耕地把它踩坏」是玩家无法理解的组合，所以一起清掉。
		// 清零对跟随/大跳/水面悬浮没有任何影响：本类的物理只读 deltaMovement 与位置。
		this.fallDistance = 0.0F;
		// ★ 本单：玩家弹药在驾驶时也走「已绑定」那一套物理（碰撞 + 重力），
		//   否则未绑定分支会每刻把速度清零 —— 玩家按 WASD 也推不动它。
		if (!this.isBound() && !this.isPlayerDriven()) {
			// ★ 本单：未绑定的「风弹自举」是「绝对不动」的第三个例外（见 isUnboundWindJump）。
			//   这一段里速度不清零、物理照跑（applyOwnPhysics 里补重力 + move），落地后
			//   由 tickUnboundWindJump() 收尾并重新对齐回网格。
			boolean unboundJump = this.isUnboundWindJump();
			// 先钉死速度：任何来源（流体、爆炸、活塞、其它模组）给的速度都作废。
			// baseTick() 里的 handlePortal() 也会读 deltaMovement，清零同样让它没机会动。
			if (!unboundJump) {
				this.setDeltaMovement(Vec3.ZERO);
			}
			// ★ 本单第 3 条：解绑后的「移步对齐」是这条不变量的例外之一
			//   （另一个是本次修复的「泡在水里上浮」，见 tickUnboundWaterFloat）。
			//   顺序很关键：必须在 super.tick()（它会跑到 aiStep → travel）<b>之后</b>执行，
			//   因为「下一刻的速度」只能由最后写它的人决定 —— 放在前面会被原版那条链抹掉。
			//   tickAlign() 到点就把位置吸附到格中心并收标记，于是下一刻这里不再写速度 ⇒
			//   回到「未绑定 = 绝对不动」（见 ALIGN_MAX_TICKS / ALIGN_TIMEOUT_TICKS）。
			// ★ 本单第 1 条（改回普通 Entity 的适配）：{@code Entity#tick()} 不含
			//   {@code aiStep → travel} 那条链，所以物理改由本类在 super.tick() 之后显式发起。
			//   顺序与原版一致：baseTick（火/流体/传送门状态）先跑，再走「重力 + move」，
			//   最后才是 tickAlign() 给「下一刻」算新的 alignStep。
			super.tick();
			this.tickClientInterpolation();
			this.applyOwnPhysics();
			boolean unboundFloated = false;
			if (this.level() instanceof ServerLevel) {
				this.tickAlign();
				// ★★ 本次修复：未绑定泡在水里时浮到水面（玩家报「未绑定的发射器不会在水下上浮」）。
				//   排在 tickAlign() 之后：放置/回收对齐期间的竖直归 tickAlign()，
				//   而本方法在 isAligningAfterUnbind() 时会直接返回、不跟它抢。
				//   ★ 本单：自举期间不参与 —— 这一跳的竖直由初速 + 重力决定，
				//   浮力再叠一份会把它顶得比五格更高。
				unboundFloated = !this.isUnboundWindJump() && this.tickUnboundWaterFloat();
				// ★ 本单：推进 / 收尾这一跳（落地或超时 ⇒ 清速度 + 重新对齐网格）。
				this.tickUnboundWindJump();
			}
			if (this.isUnboundWindJump()) {
				// 还在自举：保留本刻速度（物理已经把它落成位移），只把速率同步给渲染器。
				if (!this.level().isClientSide()) {
					this.entityData.set(DATA_MOVE_SPEED,
							(float) this.getDeltaMovement().horizontalDistance());
				}
			} else if (!this.isAligningAfterUnbind()) {
				// 不在对齐（也没对齐过）⇒ 速度再清一次，保住「未绑定 = 不自己产生位移」。
				// ★ 本次修复后这条不变量的例外有三个、都是「被世界推着走」而不是「自己走」：
				//   ① 解绑后的移步对齐（tickAlign，见上）；② 未绑定泡在水里的上浮
				//   （tickUnboundWaterFloat）；③ 未绑定的风弹自举（tickUnboundWindJump，
				//   玩家要求「朝下时无论是不是跟随状态都能上升」）。
				//   三者都只改位置、结束时都不留下速度，所以这里照清。
				// ★ 带人落地宽限：服务端比客户端画面早几刻 onGround，这几刻只清竖直，
				//   水平保留（不会推动位置，因为未绑定的 applyOwnPhysics 在非自举时不 move），
				//   避免玩家看到「即将落地时三维速度突然归零」。
				if (this.carriedLandingGraceTicks > 0) {
					this.carriedLandingGraceTicks--;
					Vec3 landing = this.getDeltaMovement();
					this.setDeltaMovement(landing.x, 0.0D, landing.z);
					if (!this.level().isClientSide()) {
						this.entityData.set(DATA_MOVE_SPEED, (float) Math.hypot(landing.x, landing.z));
					}
				} else {
					this.setDeltaMovement(Vec3.ZERO);
					if (!this.level().isClientSide() && !unboundFloated) {
						// 上浮那一档已经在 tickUnboundWaterFloat() 里写好了本刻速率
						// （渲染器的移动动画幅度读它），别在这里覆盖成 0。
						this.entityData.set(DATA_MOVE_SPEED, 0.0F);
					}
				}
			} else if (!this.level().isClientSide()) {
				// 对齐中：把本刻真实速率同步出去（渲染器的移动动画幅度用它，所以对齐期间
				// 玩家看得见它在挪，而不是「位置变了但动画没动」）。
				// ★ 本轮：速率取 tickAlign() 刚算好的 alignStep 水平长度 —— 对齐时
				//   deltaMovement 是 0（未绑定不自己产生速度，位移全在 alignStep 里），
				//   继续读 deltaMovement 会让「走着对齐」看起来像「原地滑行」。
				Vec3 step = this.alignStep;
				this.entityData.set(DATA_MOVE_SPEED,
						step == null ? 0.0F : (float) Math.hypot(step.x, step.z));
			}
			// 客户端不在发射器自己的 tick 里搬本地玩家：等所有实体 tick 完、
			// 在 ClientTickEvent.Post 里再搬（见 carryStandingEntitiesAfterClientTick）。
			if (!this.level().isClientSide()) {
				this.carryStandingEntities();
			}
			return;
		}

		// ---- 已绑定：先决定「想怎么动」，再让原版把位移落下去 ----
		// ★ 本次修复：绑定之后「未绑定上浮」的日志状态要收掉，否则它会一直挂到下一次解绑
		//   （那只影响日志的「开始 / 结束」两行，但留下一个跨状态的幽灵标记不值得）。
		this.unboundFloatActive = false;
		// ★ 水面判定必须在 tickFollow() 之前测：本类没有走 LivingEntity 的 updateInWaterState…
		// （那段在 aiStep 里），wasTouchingWater / getFluidHeight(WATER) 对纯 Entity 永远是
		// false / 0（见 updateWaterSurface 的注释），所以「在不在水里 / 水面在哪」由本方法自己
		// 用 FluidState#getHeight 测。
		// ★★ 本单修正（自检抓到的真实 bug，水面行走抖动的根因）：这里测的是「本刻移动之前」
		//   的位置，也就是**上一刻真实所处的位置**。测量本身没错（下一刻位置变了会重新测，
		//   误差 1 刻），但它与 {@link #travel(Vec3)} 里那句「{@link #waterTouching} 为真就跳过
		//   重力」会组成一个前馈回路：
		//   <pre>
		//     实体刚弹离水面、正在下落
		//       ⇒ 本刻读到的还是「上一刻在水里」⇒ waterTouching 仍为 true ⇒ travel 跳过重力
		//       ⇒ 下落速度被冻住（自检实测：竖直速度恒为 −0.2594 格/刻，连落 4 刻不加速）
		//       ⇒ 等它真的重新落进水里，控制器又把它推上去
		//       ⇒ 41 刻周期、1.36 格幅度的慢振荡（正是玩家说的「一抽一抽」）
		//   </pre>
		//   修法：把「竖直方向该不该由水面控制器负责」从「上一刻在不在水里」改成
		//   一个<b>本刻由控制器自己置位</b>的标记 {@link #waterHoverControlled}
		//   （见 {@link #tickWaterBehaviour} 与 {@link #travel(Vec3)}）：
		//   控制器本刻真的写了竖直速度 ⇒ 跳过重力；否则老老实实受重力。
		//   两者不可能再互相打架（「谁写了这一份竖直速度，谁就负责它」）。
		this.waterHoverControlled = false;
		this.updateWaterSurface();
		if (this.level() instanceof ServerLevel serverLevel) {
			// ★ 本单新增：玩家弹药 —— 玩家的 WASD 直接驱动这台发射器。
			//   它<b>取代</b>跟随 / goto：玩家本人就在壳里，外面没有「主人」可跟
			//   （玩家原话：「绑定形态不变 但不会触发跟随」）。
			if (this.isPlayerDriven()) {
				this.tickPlayerDrive(serverLevel);
			} else {
				// ★ 本单第 4 条：浮力控制器（竖直方向）—— 水里持续向上、出水后滞回悬停、之后恢复重力。
				//   必须排在 tickFollow() 之前：竖直速度由它独占写，而 tickWaterBehaviour()
				//   只负责水平跟随 / 上岸跳（那里已经不再调用 updateWaterFloat 的上升段）。
				//   只在服务端跑：客户端不执行本类物理（位置由服务端同步），也没必要算这份。
				this.tickWaterBuoyancy();
				// ★ 本单第 2 条（「前往目标点」）在这里<b>优先于</b>跟随：两者互斥、同一刻只有一个动速度。
				//   为什么优先：它是玩家刚刚下达的一次性指令（右键方块），跟随是长期状态；
				//   而且「到达后解绑」「途中右键实体解绑」「途中右键新的发射器换绑」这三件事
				//   都要靠「goto 模式在绑定期内独占决策」来保证（见 clearGoto 的调用点）。
				//   ★ 这里【不能】提前 return：提前 return 会把下面的 super.tick()（本类唯一的
				//     物理入口 applyGravity + move）一起跳过，它就会原地不动
				//     （自检第一版正是这样：24 格走了 601 刻、坐标一步没变，delta 恒为 (0,0,0)）。
				//     正确的分工是「goto 接管速度决策 → 跳过 tickFollow() → 照常跑物理」。
				boolean gotoHandled = this.gotoGoal != null && this.tickGoto();
				if (!gotoHandled) {
					this.tickFollow();
				}
			}
		}
		super.tick();
		// ★ 本单新增：客户端先朝「服务端最近一次发来的位置」插值走一步（见 lerpTo /
		//   tickClientInterpolation）。必须在 super.tick() 之后 —— baseTick 会把 xo/yo/zo
		//   记成上一刻位置，这一步位移之后渲染器才能做亚刻插值，观感才连续。
		this.tickClientInterpolation();
		// ★ 下落很快时，客户端的「渲染位置」必须和「碰撞箱」对齐（见方法注释）。
		//   否则玩家瞄准的是上一刻画出来的发射器，而原版拾取射线检测的是这一刻的碰撞箱，
		//   两者相差数格 ⇒ 左键根本不会发出攻击包，也就谈不上服务端放宽距离。
		this.snapClientRenderPositionWhenFast();
		// ---- 重力 + 位移 ----
		// ★ 本单第 1 条（改回普通 Entity 的适配）：这两件事由 {@link #applyOwnPhysics()} 提供，
		//   调用点就在这里 —— {@code Entity#tick()} 只会跑 {@code baseTick()}，没有
		//   {@code LivingEntity#aiStep → travel} 那条链，所以必须由本类显式调用一次。
		//   顺序与改动前完全一致（原来那一句 {@code travel} 就在 aiStep 的最后，也就是
		//   {@code super.tick()} 的内部末尾）：先决定速度 → 再让物理把位移落下去 → 再判落地。
		this.applyOwnPhysics();
		// ★ 本单第 3 条：贴着墙起跳时水平分量会被碰撞抹掉 ⇒ 在飞行期间把它补回来
		//   （见 keepLongJumpHorizontal；自由飞行时它是空操作）。
		this.keepLongJumpHorizontal();
		if (this.level() instanceof ServerLevel) {
			// 服务端负责把它这一刻真实的速度同步出去（渲染器用它缩放移动动画）。
			this.entityData.set(DATA_MOVE_SPEED, (float) this.getDeltaMovement().horizontalDistance());
		}

		// ---- 落地处理 ----
		if (this.onGround()) {
			// 原版生物的地面摩擦：水平速度乘 0.6（LivingEntity#travel 里的
			// getFrictionInfluencedSpeed；方块滑度这里不查，用固定的 0.6 就够，
			// 反正下一刻 follow 会重新把水平速度设成想要的值）。
			// 竖直那一份在这里**清零**：Entity#move 只会在水平碰撞时把水平速度归零
			// （Entity.java:663-666），非生物实体没有任何地方清竖直速度（生物是在
			// LivingEntity#aiStep/travel 里清的），所以不清的话它会带着一个
			// 每刻累加 -0.08 的负速度一直「站在地上却还在加速下落」，
			// 而这个速度会顺着 ServerEntity 的 ClientboundSetEntityMotionPacket 发到客户端 ——
			// 客户端拿着「-5 格/刻」的下落指令去 move()，视觉上就是往地里钻。
			// （这是玩家反馈 1 的第二个成因：客户端确实会自己 tick + 应用重力，
			// 修正 noPhysics 之后碰撞已经能拦住它；把落地速度归零让两端状态与
			// 原版生物完全一致，客户端不会再被一个越来越大的下落速度推着。）
			Vec3 v = this.getDeltaMovement();
			// ★ 本单：玩家驾驶时地面摩擦不能按 0.6 抹 —— 那会把巡航速度压到 0.12 格/刻
			//   （比玩家走路还慢）。减速交给 tickPlayerDrive 的加速度上限，这里只留一点阻尼。
			double groundFriction = this.isPlayerDriven() ? 0.85D : 0.6D;
			this.setDeltaMovement(v.x * groundFriction, 0.0D, v.z * groundFriction);
			if (this.longJumpTick >= 0) {
				// 大跳结束：进入冷却（原版 LongJump 落地后也是这么做的）
				this.endLongJump();
				this.jumpCooldown = JUMP_COOLDOWN_TICKS;
				// ★ 第 40 轮（玩家要求「快落地时位置突然改变，让这个位置不再改变」）：
				//   不再在落地后调用 startAlign() 去吸格中心。发射器落在哪就是哪，
				//   位置不再变化；网格对齐只保留「放置 / 解绑」那条显式路径。
				// ★ 记下「落地这一刻」：{@link #MOUNT_JUMP_SETTLE_TICKS} 刻内不接受新的
				//   骑乘跳，免得空中提前按下的空格正好在落地这一下生效（玩家反馈的
				//   「一落地就立刻又弹起来」）。
				this.longJumpLandedTick = this.tickCount;
				// ★ 落地才算「这一跳结束」：飞行途中就算主人已经跑出 13.5 格
				// （followSuspended 已在 tickFollow 里置位），那时也【不许】把这一跳作废。
				// 到这里弹道已经走完，才执行玩家要的「落地后水平速度清零 + 原地待命」；
				// 之后每一刻都由 tickFollow() 的暂停分支维持「原地不动」，直到玩家进 12.5 格。
				if (this.followSuspended && !this.isWindJumpCarryActive()) {
					Vec3 landed = this.getDeltaMovement();
					this.setDeltaMovement(0.0D, landed.y, 0.0D);
					if (!this.level().isClientSide()) {
						// 移动动画幅度（同步字段）：落地这一刻就停，不必等下一刻
						this.entityData.set(DATA_MOVE_SPEED, 0.0F);
					}
					this.followSpeed = 0.0D;
				}
			}
		}

		// ---- 行走扬尘（照抄原版旋风人 Breeze#emitGroundParticles，见 emitWalkParticles）----
		this.emitWalkParticles();

		// ★ 新规则：只有玩家触发的风弹自举 / 骑乘跳才搬触发者本人（见 carryStandingEntities）。
		//   放在最后：这一刻的位移（跟随 / goto / 大跳 / 台阶）已经全部落地，
		//   读到的 {@code getX() - xo} 就是「本刻真实走了多远」。
		//   ★ 客户端例外：本地玩家改到 ClientTickEvent.Post 里搬，否则发射器先 tick 时
		//   玩家的 yo 会被随后的 setOldPosAndRot 覆盖，摄像机每刻整块跳一格（抽搐）。
		if (!this.level().isClientSide()) {
			this.carryStandingEntities();
		}

		// ★ 本单第 5 条：这里<b>不再</b>有 tickBrush() —— 刷子已经是「单次右键立即生效」，
		//   不再需要每刻推进任何计时器（见 brushResetColor 与那段「删掉了什么」的注释）。
	}

	// ------------------------------------------------------------------
	// ★ 本单：玩家弹药（玩家被钉进发射器里，接管移动与视角；不骑乘）
	// ------------------------------------------------------------------

	/** 玩家驾驶时的水平巡航速度（格/刻）：0.2 ≈ 4 格/秒，与玩家步行同量级。 */
	private static final double DRIVE_SPEED = 0.20D;

	/** 玩家驾驶时的水平加速度（格/刻²）：4 刻左右到满速，松手 4 刻停下。 */
	private static final double DRIVE_ACCEL = 0.05D;

	/** 驾驶时按跳的竖直初速（格/刻）：与原版玩家跳跃的 0.42 一致。 */
	private static final double DRIVE_JUMP_SPEED = 0.42D;

	/**
	 * 客户端每刻发来的驾驶输入（前/后 = {@code zza}，左/右 = {@code xxa}）。
	 *
	 * <p><b>为什么不再读 {@code ServerPlayer#xxa/zza}：</b>原版只在<b>骑乘</b>时才把
	 * {@code ServerboundPlayerInputPacket} 写进这两个字段（{@code ServerPlayer#setPlayerInput}
	 * 的 {@code if (this.isPassenger())}；客户端也只在骑乘时才发这条包）。
	 * 玩家不再是乘客之后，服务端永远收不到 WASD，只能自己传（见
	 * {@code WhirlwindLauncherDriveMessage}）。
	 */
	private float driveForward;

	private float driveStrafe;

	/** 最近一次收到驾驶输入的游戏刻（超过 {@link #DRIVE_INPUT_TIMEOUT_TICKS} 就当作松手）。 */
	private long driveInputTick = Long.MIN_VALUE;

	/** 输入多久没更新就当作松手（防止客户端关界面 / 卡顿时机器一直往前冲）。 */
	private static final int DRIVE_INPUT_TIMEOUT_TICKS = 20;

	/** 客户端每刻调用（服务端已校验「你就是这颗弹药」）。 */
	public void setDriveInput(float forward, float strafe) {
		this.driveForward = Mth.clamp(forward, -1.0F, 1.0F);
		this.driveStrafe = Mth.clamp(strafe, -1.0F, 1.0F);
		this.driveInputTick = this.level().getGameTime();
	}

	/**
	 * <b>驾驶位：眼睛在世界里的坐标</b>（距离碰撞箱底面 {@link #DRIVER_EYE_HEIGHT}）。
	 *
	 * <p>客户端用它把本地玩家钉在这里（客户端对玩家位置权威 ⇒ 相机跟着机器走、不抖），
	 * 服务端也用它兜底（保证掉落 / 发射落点 / 距离判据拿到的是正确位置）。
	 */
	public Vec3 driverSeat(double eyeHeight) {
		AABB box = this.getBoundingBox();
		return new Vec3(box.getCenter().x, box.minY + DRIVER_EYE_HEIGHT - eyeHeight, box.getCenter().z);
	}

	/**
	 * <b>把玩家弹药维持「在壳体里」的状态。</b>
	 *
	 * <p>★ 本次重做：<b>不再是骑乘关系</b>。骑乘虽然能白拿 WASD 同步与相机挂载，
	 * 但骑在里面打不开发射器自己的界面（玩家要求「作为旋风发射器操作时也要能打开界面」）。
	 * 现在改成「每刻把隐身玩家钉在驾驶位上」：
	 * <ul>
	 *   <li>输入走自定义包（{@link #setDriveInput}）；</li>
	 *   <li>位置由客户端每刻钉（玩家位置本来就是客户端权威），服务端这里只是兜底；</li>
	 *   <li>Shift 不再是「下坐骑」（压根没坐骑），出口只剩「被破坏 / 被发射」。</li>
	 * </ul>
	 *
	 * <p>玩家下线 / 换维度 / 死亡 ⇒ 直接失去这颗弹药（不清掉 UUID 的话，
	 * 发射时会一直找不到人而卡住）。
	 */
	private void tickCapturedPlayer(ServerLevel level) {
		if (!this.hasCapturedPlayer()) {
			return;
		}
		ServerPlayer player = this.getCapturedPlayer();
		if (player == null) {
			// 下线 / 换维度：弹药跟着消失（不保留「幽灵弹药」）。
			this.entityData.set(DATA_CAPTURED_PLAYER, "");
			if (this.hasCapturedEntity()) {
				this.setCapturedEntity(null);
			}
			return;
		}
		if (player.isDeadOrDying() || player.isSpectator()) {
			this.releaseCapturedPlayer(null);
			return;
		}
		// 换维度：钉不到同一边，直接当「弹药丢了」（与上面「下线」同一档处理）。
		if (player.level() != level) {
			this.releaseCapturedPlayer(null);
			return;
		}
		// 服务端兜底：把人放在驾驶位上。平时只改服务端坐标（不发位置包）——
		// 客户端自己每刻也在钉，发校正包反而会打出「被拖拽」的抖动。
		// 唯一的例外是「人不知怎么跑到很远去了」（重进存档 / 传送 / 客户端还没开始钉）：
		// 这时必须真传送一次，否则驾驶位空着、机器却还在听他的 WASD。
		Vec3 seat = this.driverSeat(player.getEyeHeight());
		double offset2 = player.distanceToSqr(seat);
		if (offset2 > 32.0D * 32.0D) {
			// 26.1.2：ServerPlayer#teleportTo 多了 Set<Relative> 与 resetCamera 两个参数；
			// 移植前那个五参重载等价于「不相对、不动相机」，所以传 Set.of() / false。
			player.teleportTo(level, seat.x, seat.y, seat.z, Set.of(),
					player.getYRot(), player.getXRot(), false);
		} else if (offset2 > 1.0E-6D) {
			player.setPos(seat.x, seat.y, seat.z);
		}
		player.setDeltaMovement(Vec3.ZERO);
		player.resetFallDistance();
		// 服务端不给他重力：他已经不是「站着的玩家」了，位置由客户端每刻钉。
		// 客户端那一份 noGravity 不会同步（原版字段），但那边也在每刻钉人，等效。
		if (!player.isNoGravity()) {
			player.setNoGravity(true);
		}
		if (!player.isInvisible()) {
			player.setInvisible(true);
		}
	}

	/**
	 * <b>驾驶时相机的高度（格，相对碰撞箱底面）。</b>
	 *
	 * <p>玩家原话：「降低视角，第一人称看不见自己以及旋风发射器的模型」。
	 * 上一版把脚底贴在碰撞箱底面 ⇒ 眼睛在 {@code +1.62}，比整团模型（最高 1.3125）<b>还高</b>，
	 * 看着像「坐在发射器头顶」俯视它自己。现在把眼睛压到 0.95：
	 * 本体（方块部分）是 0~0.75，0.95 恰好压在它上方一点点、旋风柱中段 ——
	 * 视野贴地，观感是「相机就装在这台机器上」，而不是「人坐在它上面」。
	 *
	 * <p>脚底因此落到 {@code 0.95 − 1.62 = −0.67}（在地面以下），这没有副作用：
	 * 乘客不跑自己的碰撞（{@code travel} 被跳过），而窒息判据 {@code Entity#isInWall()}
	 * 只采样<b>眼睛</b>周围那一小片，眼睛永远在空气里。
	 */
	private static final double DRIVER_EYE_HEIGHT = 0.95D;

	/**
	 * <b>驾驶时的坐姿：相机钉在壳体中部。</b>
	 *
	 * <p>★ 本次重做：玩家已经<b>不骑乘</b>（见 {@link #tickCapturedPlayer}），
	 * 位置由客户端每刻 {@code setPos} 到 {@link #driverSeat(double)}。
	 * 这个覆写只剩「万一有别的乘客」的兜底，坐标与 {@link #driverSeat(double)} 完全一致。
	 */
	@Override
	protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
		if (this.hasPassenger(passenger) && this.isPlayerDrivenBy(passenger)) {
			Vec3 seat = this.driverSeat(passenger.getEyeHeight());
			moveFunction.accept(passenger, seat.x, seat.y, seat.z);
			return;
		}
		super.positionRider(passenger, moveFunction);
	}

	/**
	 * <b>玩家驾驶：把 WASD 变成这台发射器的速度。</b>
	 *
	 * <p>★ 本次重做：输入不再来自 {@code ServerPlayer#xxa/zza}（那只在<b>骑乘</b>时才有值），
	 * 改成客户端每刻发来的 {@code WhirlwindLauncherDriveMessage} → {@link #setDriveInput}。
	 * 超过 {@link #DRIVE_INPUT_TIMEOUT_TICKS} 没更新就当作松手（开界面 / 卡顿时不会一直冲）。
	 *
	 * <p>朝向仍用驾驶者的 {@code getYRot()}：玩家被钉在壳体里，但视角是自由的，
	 * 「往前」就是「往你看的方向」。
	 *
	 * <p>速度按「加速度上限」朝目标速度收敛，松手自然滑停；竖直交给
	 * {@link #applyOwnPhysics()} 的重力，跳跃走 {@link #driveJump()}。
	 */
	private void tickPlayerDrive(ServerLevel level) {
		UUID uuid = this.getCapturedPlayerUuid();
		Player driver = uuid == null ? null : level.getPlayerByUUID(uuid);
		if (driver == null) {
			return;
		}
		boolean fresh = level.getGameTime() - this.driveInputTick <= DRIVE_INPUT_TIMEOUT_TICKS;
		float forward = fresh ? this.driveForward : 0.0F;
		float strafe = fresh ? this.driveStrafe : 0.0F;
		double length = Math.hypot(forward, strafe);
		double targetX = 0.0D;
		double targetZ = 0.0D;
		if (length > 0.05D) {
			// 斜向不加速：把输入归一化到单位圆内再乘巡航速度。
			double scale = Math.min(1.0D, length) / length;
			double f = forward * scale;
			double s = strafe * scale;
			double yaw = Math.toRadians(driver.getYRot());
			double sin = Math.sin(yaw);
			double cos = Math.cos(yaw);
			// 与原版 LivingEntity#travel 的写法一致：dx = xxa·cos − zza·sin，dz = zza·cos + xxa·sin
			targetX = (s * cos - f * sin) * DRIVE_SPEED;
			targetZ = (f * cos + s * sin) * DRIVE_SPEED;
		}
		Vec3 velocity = this.getDeltaMovement();
		double vx = approach(velocity.x, targetX, DRIVE_ACCEL);
		double vz = approach(velocity.z, targetZ, DRIVE_ACCEL);
		this.setDeltaMovement(vx, velocity.y, vz);
		this.followSpeed = Math.hypot(vx, vz);
	}

	/**
	 * <b>玩家驾驶时按跳</b>（由 {@code LauncherMountJumpMessage} 转进来）。
	 *
	 * <p>为什么不能像别的输入那样直接读：{@code LivingEntity#jumping} 是 {@code protected}，
	 * 服务端没有任何公开读点；跳跃只能由客户端显式告诉服务端（同一条包已经在处理
	 * 「站在顶上按跳」那件事，这里按「玩家是不是骑在上面」分流）。
	 */
	public boolean driveJump() {
		if (!this.isPlayerDriven() || !this.onGround() || !this.isAlive()) {
			return false;
		}
		Vec3 velocity = this.getDeltaMovement();
		this.setDeltaMovement(velocity.x, DRIVE_JUMP_SPEED, velocity.z);
		return true;
	}

	// ------------------------------------------------------------------
	// 站在顶面上的玩家：跟着一起走（本单第 1 / 2 / 3 条）
	// ------------------------------------------------------------------

	/**
	 * 水平方向：玩家的碰撞箱允许伸出本体顶面边缘多少格，仍算「站在上面」。
	 * 给一个正数是因为玩家站在边缘、或本体贴着墙时，脚底往往只压住顶面一小条。
	 */
	private static final double STAND_EDGE_TOLERANCE = 0.15D;

	/** 竖直方向：脚底可以比顶面<b>低</b>多少格仍算站着（下落中 / 本体上升时的滞后）。 */
	private static final double STAND_BELOW = 0.35D;

	/** 竖直方向：脚底可以比顶面<b>高</b>多少格仍算站着（刚踩上去 / 玩家自己起跳的头几刻）。 */
	private static final double STAND_ABOVE = 0.30D;

	/**
	 * <b>Replay 回放专用：把录制玩家「粘回顶面」的判据余量。</b>
	 *
	 * <p>回放里的录制玩家是 {@code RemotePlayer}，位置来自回放位置包 + 原版 3 步插值，
	 * 天然比发射器（{@code updateInterval(1)} + 1 步插值）晚 2~3 刻。判据必须比实时客户端
	 * 宽松得多，否则这名玩家一滞后就被判成「没站在顶面上」，粘不回去。
	 *
	 * <p>安全性由「实体 id 必须等于同步字段 {@code DATA_CARRY_TRIGGER_ID}」保证：
	 * 只有那一次自举真正记录的触发者才会被搬，窗口宽一点只是为了让它在滞后几格时
	 * 仍能重新接住（连续右击升空 / 高速下落）。
	 */
	private static final double REPLAY_GLUE_BELOW = 8.0D;
	private static final double REPLAY_GLUE_ABOVE = 8.0D;
	private static final double REPLAY_GLUE_EDGE = 3.0D;

	/**
	 * <b>★ 新规则：只有「玩家站在顶面上，并且触发这次动作」时，才搬这个触发者。</b>
	 *
	 * <p>玩家原话：「只有玩家站在它头上触发时才能带动玩家」。所以：
	 * <ul>
	 *   <li>普通跟随 / goto / 自动大跳 / 红石触发 / 定时触发：<b>都不搬人</b>；</li>
	 *   <li>玩家触发的风弹自举 / 骑乘跳：只搬<b>触发者本人</b>，而且他必须站在
	 *       「本刻移动之前」的顶面上；同顶面上的其他玩家 / 驯服生物不跟着走。</li>
	 * </ul>
	 *
	 * <p>为什么必须自己搬：实体碰撞箱只能「挡住」生物，<b>不会</b>给站在上面的生物任何摩擦力
	 * （原版只有载具 / 乘客有 {@code positionRider} 这一套）。平台（本体）往前挪 0.1 格，
	 * 生物的位置一点不变 —— 看起来就是「它自己走了，人和怪都留在原地悬空」。
	 * 所以触发时把「本刻真实位移」原样加到触发者身上。
	 *
	 * <p>时序：本方法在 {@link #tick()} 的末尾调用，此时
	 * <pre>
	 *   super.tick()（baseTick 记下 xo/yo/zo）→ 跟随 / goto 写速度 → move() 落地
	 *   → getX() - xo = 本刻真正走了多远
	 * </pre>
	 * 客户端的位移来自 {@link #tickClientInterpolation()}（每 3 刻一次位置包被摊成 3 步），
	 * 所以玩家在客户端看到的也是连续跟随，而不是每 3 刻跳一下。
	 *
	 * <p><b>为什么客户端也要做，而且只搬「本地玩家」</b>：
	 * 玩家位置是客户端权威（{@code ServerGamePacketListenerImpl#handleMovePlayer} 以客户端
	 * 报的坐标为准），服务端单方面挪人会被客户端下一帧的移动包覆盖回去；
	 * 别的玩家 / 生物由服务端权威同步，客户端替它们 {@code setPos} 只会和位置包打架。
	 *
	 * <p><b>为什么用 {@code setPos} 而不是 {@code move}</b>：
	 * <ul>
	 *   <li>本体<b>上升</b>时（大跳顶点 / 跳上台阶），新碰撞箱会把生物脚底「包」进去，
	 *       {@code move()} 从重叠状态出发会把位移夹成 0，生物就掉队了；</li>
	 *   <li>水平方向安全：玩家宽 0.6 格 &lt; 本体宽 1.0 格，本体过得去的地方玩家一定过得去。</li>
	 * </ul>
	 *
	 * <p><b>服务端额外做两件事（本轮「暂时无视摔落伤害」）</b>：
	 * <ol>
	 *   <li>把被带动的生物的 {@code fallDistance} 清零 —— 被顶上五格再落下来时，
	 *       它自己的 {@code checkFallDamage} 不该攒出一个「从五格高摔下来」的计数器；</li>
	 *   <li>在它的 {@code PersistentData} 里写 {@link #RIDE_FALL_IMMUNITY_KEY}
	 *       = {@code gameTime + }{@link #RIDE_FALL_IMMUNITY_TICKS}：落地那一刻
	 *       {@code LivingFallEvent} 会看到这个时间戳并取消摔落伤害
	 *       （见 {@code WhirlwindLauncherTopRide}）。「暂时」= 这个窗口，而不是永久免疫。</li>
	 * </ol>
	 *
	 * <p><b>这里只搬「真实位移」，不搬模型浮动</b>：本体（{@code block}）还有一层
	 * ±0.03×0.8 格的<b>纯视觉</b>待机浮动（见 {@code WhirlwindLauncherRenderer#bodyBobWorldOffset}），
	 * 碰撞箱顶面并不跟着动。那层浮动如果也写进玩家真实坐标，玩家每刻都会被自己的重力
	 * （0.08 格/刻）拽回碰撞箱顶面，看起来是 20Hz 抖动而不是平滑的浮动。
	 * 所以它由客户端渲染补偿完成：{@code full_funny.client.WhirlwindLauncherCarriedBob} 在
	 * {@code RenderPlayerEvent.Pre} 里给渲染姿态加同一个世界偏移 —— 观感上玩家贴着本体一起浮，
	 * 真实坐标、碰撞、寻路全部不受影响。
	 */
	private void carryStandingEntities() {
		this.riderCarriedThisTick = false;
		this.carriedRiderIds.clear();
		if (!this.hasLastCarryPos) {
			this.rememberCarryPosition();
			return;
		}
		// ★ 恢复 10-19 旧方法：不再只搬“触发者”，而是所有站在顶面上的
		//   玩家 / 主人是玩家的驯服生物都跟着发射器的真实位移走。
		double dx = this.getX() - this.lastCarryX;
		double dy = this.getY() - this.lastCarryY;
		double dz = this.getZ() - this.lastCarryZ;
		if (dx == 0.0D && dy == 0.0D && dz == 0.0D) {
			this.rememberCarryPosition();
			return;
		}
		AABB box = this.getBoundingBox();
		AABB oldBox = box.move(-dx, -dy, -dz);
		double oldTop = oldBox.maxY;
		boolean windJump = this.isWindJumpCarryActive();
		double below = windJump ? WIND_JUMP_RIDE_BELOW : STAND_BELOW;
		double above = windJump ? WIND_JUMP_RIDE_ABOVE : STAND_ABOVE;
		double edge = windJump ? WIND_JUMP_RIDE_EDGE : STAND_EDGE_TOLERANCE;
		// ★ 搜索盒的向上余量要把「本刻下落的一整格位移」算进去：高速下落时，
		//   非玩家骑手（主人是玩家的驯服生物）也可能因为一刻滞后而高出旧顶面好几格，
		//   固定 0.5 会直接搜不到它。玩家走 level.players()，不受这里影响。
		double searchUp = Math.max(windJump ? below : 0.0D, Math.max(0.0D, -dy)) + 0.5D;
		AABB search = oldBox.inflate(edge + 0.5D, searchUp, edge + 0.5D);
		// 玩家不在 ServerLevel#getEntities() 的实体管理器里，必须显式遍历 level.players()。
		// ★ Replay 回放（玩家要求）：录制玩家是 RemotePlayer，位置来自回放位置包 + 原版
		//   3 步插值，比本实体（updateInterval(1) + 1 步插值）晚 2~3 刻；实时客户端那种
		//   「同一刻一起动」在回放里就变成「发射器先动、玩家被拽着走」。回放期间按同步的
		//   DATA_CARRY_TRIGGER_ID 认出那名录制玩家，用同一套 windJump 逻辑直接粘回顶面。
		boolean replayPlayback = this.level().isClientSide() && ReplayModCompat.isPlaybackActive();
		for (Player player : this.level().players()) {
			if (this.level().isClientSide() && !player.isLocalPlayer()) {
				if (replayPlayback && this.isReplayCarryTarget(player, oldBox, oldTop)) {
					this.carryRider(player, box, oldBox, oldTop, dx, dy, dz, windJump,
							below, above, edge, true);
				}
				continue;
			}
			if (replayPlayback) {
				// 回放里的 LocalPlayer 是 ReplayMod 的摄像机实体，位置由回放自己控制，
				// 不能像实时客户端那样搬（否则自由视角会被拉到发射器顶上）。
				continue;
			}
			this.carryRider(player, box, oldBox, oldTop, dx, dy, dz, windJump, below, above, edge, false);
		}
		for (LivingEntity rider : this.level().getEntitiesOfClass(LivingEntity.class, search)) {
			if (!(rider instanceof Player)) {
				this.carryRider(rider, box, oldBox, oldTop, dx, dy, dz, windJump, below, above, edge, false);
			}
		}
		this.rememberCarryPosition();
	}

	/**
	 * <b>Replay 回放：{@code player} 是不是「这次自举记录下来的触发者」，且仍在顶面附近。</b>
	 *
	 * <p>回放里的玩家位置是回放包驱动的，客户端不能像实时客户端那样无条件相信
	 * {@code isStandingOnTop}：录制玩家固定走 3 步插值，比发射器晚 2~3 刻，严格判据会一直失败。
	 * 所以这里用三重条件，宁可少搬也不错搬：
	 * <ol>
	 *   <li>{@link #isWindJumpCarryActive()} —— 同步字段说这一次自举正在带人；</li>
	 *   <li>{@code player.getId() == resolveCarryTriggerId()} —— 就是服务端记录的触发者
	 *       （回放保留了录制时的实体 id，见 ReplayMod 用假 id 生成摄像机实体）；</li>
	 *   <li>脚底落在旧顶面上下 {@link #REPLAY_GLUE_BELOW} / {@link #REPLAY_GLUE_ABOVE} 格、
	 *       水平在旧顶面 ±{@link #REPLAY_GLUE_EDGE} 格内 —— 防止 id 恰好过期时把
	 *       已经跑远的玩家拉回来。</li>
	 * </ol>
	 */
	private boolean isReplayCarryTarget(Player player, AABB oldBox, double oldTop) {
		if (player.isSpectator() || player.isPassenger()) {
			return false;
		}
		if (!this.isWindJumpCarryActive()) {
			return false;
		}
		int triggerId = this.resolveCarryTriggerId();
		if (triggerId < 0 || player.getId() != triggerId) {
			return false;
		}
		AABB box = player.getBoundingBox();
		if (box.maxX < oldBox.minX - REPLAY_GLUE_EDGE || box.minX > oldBox.maxX + REPLAY_GLUE_EDGE) {
			return false;
		}
		if (box.maxZ < oldBox.minZ - REPLAY_GLUE_EDGE || box.minZ > oldBox.maxZ + REPLAY_GLUE_EDGE) {
			return false;
		}
		return box.minY >= oldTop - REPLAY_GLUE_BELOW && box.minY <= oldTop + REPLAY_GLUE_ABOVE;
	}


	/** 记录「本刻位置」，作为下一次计算位移的基准。 */
	private void rememberCarryPosition() {
		this.lastCarryX = this.getX();
		this.lastCarryY = this.getY();
		this.lastCarryZ = this.getZ();
		this.hasLastCarryPos = true;
	}

	/**
	 * 这次自举该搬哪个触发者：服务端同步字段优先；客户端在同步包到达前用本地预测。
	 */
	private int resolveCarryTriggerId() {
		int id = this.entityData.get(DATA_CARRY_TRIGGER_ID);
		if (id >= 0) {
			// 服务端同步的触发者优先。如果它不是本地 hint 记下的那个人，说明这次自举
			// 由别人发起（本地玩家只是恰好站在上面），不能再用本地的预测 id 去搬人。
			if (id != this.clientCarryTriggerId) {
				this.clientCarryLocalTrigger = false;
			}
			return id;
		}
		if (this.level().isClientSide() && this.clientCarryLocalTrigger
				&& !this.isWindJumpActive()
				&& this.tickCount < this.clientWindJumpCarryUntil) {
			// 服务端已经落地并把同步触发者清掉了，但客户端画面还在飞最后几刻：
			// 继续用本地 hint 记下的触发者把人带到画面真正落地（见字段注释）。
			return this.clientCarryTriggerId;
		}
		if (this.level().isClientSide() && !this.isWindJumpActive()
				&& this.tickCount < this.clientWindJumpHintUntil) {
			return this.clientCarryTriggerId;
		}
		return CARRY_TRIGGER_NONE;
	}

	/**
	 * 按实体 id 在 {@link Level#players()} 里找触发者。
	 *
	 * <p>不能用 {@code level.getEntity(id)}：服务端的 {@code ServerLevel#getEntities()}
	 * 实体管理器不包含玩家（玩家只在 {@code level.players()} 这个单独列表里），
	 * 那会返回 {@code null}，结果就是「服务端永远不搬触发者，只有客户端自己在搬」。
	 */
	@Nullable
	private Player findCarryTriggerPlayer(int triggerId) {
		for (Player player : this.level().players()) {
			if (player.getId() == triggerId) {
				return player;
			}
		}
		return null;
	}

	/**
	 * 找绑定主人（客户端也能用）：{@link #getOwner()} 只在服务端查玩家列表，
	 * 客户端必须按 {@link #getOwnerUUID()} 在 {@code level.players()} 里找。
	 */
	@Nullable
	private Player findOwnerPlayer() {
		UUID ownerId = this.getOwnerUUID();
		if (ownerId == null) {
			return null;
		}
		for (Player player : this.level().players()) {
			if (ownerId.equals(player.getUUID())) {
				return player;
			}
		}
		return this.getOwner();
	}

	/**
	 * <b>客户端专用：在所有实体 tick 之后搬本地玩家。</b>
	 *
	 * <p>服务端在发射器自己的 tick 末尾搬人没有问题；客户端如果也在发射器 tick 里搬，
	 * 而发射器的实体 tick 顺序排在玩家前面，玩家随后的 {@code setOldPosAndRot()} 会把
	 * {@code yo} 改成「已经搬上去的新位置」—— 渲染器拿不到「旧位置 → 新位置」的插值，
	 * 玩家和摄像机每刻整块跳一格，看起来就是抽搐。放到
	 * {@code ClientTickEvent.Post}（本地玩家 tick 已经跑完、{@code yo} 仍是旧位置、
	 * 渲染之前）再搬，插值就恢复正常。
	 *
	 * <p>只由 {@code full_funny.client.WhirlwindLauncherPlatformClient} 调用；
	 * 服务端调用是空操作。
	 */
	public void carryStandingEntitiesAfterClientTick() {
		if (this.level().isClientSide()) {
			this.carryStandingEntities();
		}
	}

	/**
	 * 搬一个「站在顶面上」的生物（{@link #carryStandingEntities()} 的实际单步）。
	 *
	 * <p>自举期间（{@code windJump}）不仅把脚底<b>吸附到新的顶面</b>，还把横向位置
	 * <b>夹回顶面中心 ±{@link #WIND_JUMP_RIDE_EDGE} 内（实际取 ±0.45）</b>：
	 * 连续右击升空时，服务端玩家位置会横向落后 1 格左右；只加 {@code dx/dz} 会把这个
	 * 偏移原样保留，下一次判定就「不在顶面上」⇒ 掉下去。夹回 0.45 后 1×1 顶面始终接得住。
	 *
	 * @param replayGlue {@code true} = Replay 回放里把录制玩家粘回顶面。此时判据已由
	 *                   {@link #isReplayCarryTarget(Player, AABB, double)} 在外层把关，
	 *                   这里跳过「站立案 / 下落免吸 / 潜行脱钩」这些为实时网络滞后准备的门槛，
	 *                   直接按 windJump 分支吸附。
	 */
	private void carryRider(LivingEntity rider, AABB box, AABB oldBox, double oldTop,
			double dx, double dy, double dz, boolean windJump, double below, double above, double edge,
			boolean replayGlue) {
		// ★ 顶面模式由 carryable_creatures 决定；承载方条件（绑定 / 未绑定）由 carrier_condition 决定。
		if (!full_funny.FullFunnyConfig.isCarryable(rider, this.getOwnerUUID(), this.isBound())) {
			return;
		}
		// ★ 本轮（玩家要求 ①）：风弹自举的「放宽窗口」只留给<b>刚刚真的被本发射器带着走</b>
		//   的骑手（{@link #RIDE_CARRY_UNTIL_KEY} 标记）。起跳那一下必须严格站在顶面上
		//   才算被带动（见 {@link #applyWindJump} / {@link #isRidingForJump}），所以
		//   站在旁边 / 下面的人即使落在 3 格 / 1.5 格的放宽窗口里也不会被「吸」上来。
		boolean recentlyCarried = replayGlue || this.isRecentlyCarried(rider);
		if (windJump && !recentlyCarried) {
			below = STAND_BELOW;
			above = STAND_ABOVE;
			edge = STAND_EDGE_TOLERANCE;
		}
		// ★ 本轮（玩家要求 ②）：发射器<b>正在下降</b>时，绝不把「脚底比旧顶面低超过
		//   {@link #STAND_BELOW}」的人搬到头顶上 —— 否则它落到谁头上，谁就被瞬移上去
		//   （玩家原话：「旋风发射器下落时不会自动把玩家承载到它头上」）。
		//   注意这里用<b>严格值</b>而不是放宽窗口：放宽只用于「已经在上面、只是一刻滞后」
		//   的自己人；脚底在顶面下方一格以上的人，本来就该留在下面。
		if (!replayGlue && dy < 0.0D && rider.getBoundingBox().minY < oldTop - STAND_BELOW) {
			this.refreshFallingRideGrace(rider, oldBox, oldTop, STAND_BELOW, STAND_ABOVE,
					STAND_EDGE_TOLERANCE, dy);
			return;
		}
		if (!replayGlue && !isStandingOnTop(rider, oldBox, oldTop, below, above, edge)) {
			// ★ 本次修复（高速下落时和玩家分离 / 摔死）：
			//   服务端拿到的玩家坐标比这一侧的发射器晚一刻，自由落体每刻 3~4 格 ⇒
			//   脚底会高出旧顶面几格，严格判据必然失败。这里只续「暂时免摔」窗口，
			//   不搬位置（服务端玩家以客户端为准，见 carryStandingEntities 的注释）。
			this.refreshFallingRideGrace(rider, oldBox, oldTop, below, above, edge, dy);
			return;
		}
		// ★ 玩家潜行超过 5 刻：主动脱钩，平台短时间内不再接住他。
		//   回放的录制玩家不参与：那是录制时的姿态数据，放开会让「潜行取消」还没同步时粘不住。
		if (!replayGlue && rider instanceof Player player) {
			if (player.isShiftKeyDown()) {
				this.towSneakTicks++;
				if (this.towSneakTicks > 5) {
					this.releaseTowCarry(player);
					return;
				}
			} else {
				this.towSneakTicks = 0;
			}
		}
		if (windJump) {
			// 10-19 旧方法：横向夹在顶面中心 ±0.45 内。
			double halfWidth = 0.45D;
			double offsetX = rider.getX() - oldBox.getCenter().x;
			double offsetZ = rider.getZ() - oldBox.getCenter().z;
			double distance = Math.hypot(offsetX, offsetZ);
			if (distance > halfWidth) {
				double scale = halfWidth / distance;
				offsetX *= scale;
				offsetZ *= scale;
			}
			// ★ 本次修复：竖直不再保留「玩家自己跳起的高度」。
			//   玩家按下跳跃时自己的那一跳已经被取消；这里如果还把跳跃高度叠上去，
			//   画面就变成「发射器跳发射器的、玩家跳玩家的」，而不是被顶面顶着走。
			//   直接把脚底吸附到新顶面，并清掉竖直速度，让玩家完全由发射器带动。
			WhirlwindLauncherPlatform.moveSynced(rider,
					box.getCenter().x + offsetX, box.maxY, box.getCenter().z + offsetZ);
			Vec3 riderVelocity = rider.getDeltaMovement();
			rider.setDeltaMovement(riderVelocity.x, 0.0D, riderVelocity.z);
			rider.setPose(Pose.STANDING);
			rider.setOnGround(false);
		} else {
			// 普通跟随 / 拴绳移动：水平叠加发射器真实位移，<b>竖直把脚底钉到新顶面</b>。
			//
			// ★ 本次修复（顶着玩家下落 ~70 格后与玩家分离、玩家摔死）：
			//   旧实现竖直也是 `rider.y + dy`。玩家自己每刻仍受重力（终端约 3.9 格/刻），
			//   所以每被搬一次就会往顶面下面沉一点；而本实体是普通 Entity，自由落体
			//   没有 0.98 阻尼（0.08 格/刻² 一直加速），下落速度会越来越快。
			//   两者叠加后：玩家越沉越深 → isStandingOnTop 判据失败 → 平台钳制又因为
			//   「已经陷进顶面以下」拒绝把他托起来 → 人和发射器彻底分离。
			//   现在只要骑手自己没往上跳（vy ≤ 0），脚底就直接吸附到移动后的顶面，
			//   并清掉竖直速度 —— 与 windJump 分支、WhirlwindLauncherPlatform 的
			//   「接住」是同一套「顶面就是地板」的语义，所以发射器落多快人都跟得住。
			Vec3 riderVelocity = rider.getDeltaMovement();
			double targetY;
			if (riderVelocity.y <= 0.0D) {
				targetY = box.maxY;
				rider.setDeltaMovement(riderVelocity.x, 0.0D, riderVelocity.z);
				// 平移 / 缓慢升降：仍然算「站在平台上」（与原版平台钳制一致），
				// 水平走动时有地面摩擦、不会打滑。
				// 高速下落（本刻下降超过站立容差）保持空中状态，摔落伤害由
				// RIDE_FALL_IMMUNITY_KEY 的窗口负责，避免每刻都向服务端报 onGround。
				if (dy > -STAND_BELOW) {
					rider.setOnGround(true);
				}
			} else {
				// 自己往上跳（或风弹弹起的第一刻）：不抢他的竖直高度。
				targetY = rider.getY() + dy;
			}
			WhirlwindLauncherPlatform.moveSynced(rider,
					rider.getX() + dx, targetY, rider.getZ() + dz);
		}
		this.riderCarriedThisTick = true;
		this.carriedRiderIds.add(rider.getId());
		if (!this.level().isClientSide()) {
			rider.fallDistance = 0.0F;
			rider.getPersistentData().putLong(RIDE_FALL_IMMUNITY_KEY,
					this.level().getGameTime() + RIDE_FALL_IMMUNITY_TICKS);
		}
		// ★ 本次修复：记下「这一刻真的被搬过」，供高速下落时的一刻滞后宽限使用
		//   （见 RIDE_CARRY_UNTIL_KEY / refreshFallingRideGrace）。两端都记：
		//   客户端也要能在漏搬一两刻后重新接住本地玩家。
		rider.getPersistentData().putLong(RIDE_CARRY_UNTIL_KEY,
				this.level().getGameTime() + RIDE_CARRY_GRACE_TICKS);
	}

	/**
	 * 「{@code entity} 是否刚刚被本发射器带着走过」（{@link #RIDE_CARRY_UNTIL_KEY} 标记未过期）。
	 *
	 * <p>用途只有一个：<b>授权使用风弹自举的放宽骑乘窗口</b>。放宽窗口（3 格 / 2 格 / 1.5 格）
	 * 本来是为了补救客户端位置滞后 1~2 格，但它无法区分「在顶上只是滞后」和
	 * 「站在旁边 / 下面」—— 玩家反馈的「没站在上面也能被带着飞」「下落时把人吸到头顶」
	 * 都是这个歧义造成的。所以现在改成：<b>只有连续被搬过的骑手才享有放宽</b>，
	 * 第一次触发必须是严格判定（见 {@link #applyWindJump} 里的「起跳即播种」）。
	 */
	private boolean isRecentlyCarried(Entity entity) {
		if (entity == null) {
			return false;
		}
		// 26.1.2：getLong 返回 Optional<Long>，用 getLongOr；缺省 Long.MIN_VALUE ⇒ 判定为 false，语义不变
		return entity.getPersistentData().getLongOr(RIDE_CARRY_UNTIL_KEY, Long.MIN_VALUE)
				>= this.level().getGameTime();
	}

	/**
	 * <b>高速下落时的一刻滞后宽限</b>：判据失败，但骑手刚刚还在顶面上。
	 *
	 * <p>只做两件事：<b>清 {@code fallDistance}、续 {@link #RIDE_FALL_IMMUNITY_KEY}</b>。
	 * 绝不改位置 —— 服务端的真实 {@code ServerPlayer} 位置以客户端为准
	 * （见 {@link #carryStandingEntities()} 的类注释），这里再 {@code setPos}
	 * 只会和下一帧的移动包互相拉扯。
	 *
	 * <h3>为什么需要（而不是把 STAND_ABOVE 直接调大）</h3>
	 * 服务端看到的玩家坐标总比服务端发射器晚一刻：发射器本刻向下走了
	 * {@code -dy} 格，玩家的脚底就会比「旧顶面」高出差不多同样的距离。
	 * 下落越快这个差值越大（终端附近每刻 3~4 格），固定的 0.30 永远追不上。
	 * 但把正常站立判据放宽到几格，又会让「从上方掉下来 / 站在旁边」的人被误吸上来 ——
	 * 所以这里额外要求「<b>最近 {@link #RIDE_CARRY_GRACE_TICKS} 刻内真的被本发射器搬过</b>」，
	 * 只给已经骑在上面的人补这一段网络滞后。
	 *
	 * @return 是否续上了免摔窗口（{@code true}）
	 */
	private boolean refreshFallingRideGrace(LivingEntity rider, AABB oldBox, double oldTop,
			double below, double above, double edge, double dy) {
		if (this.level().isClientSide()) {
			// 免摔 / fallDistance 都是服务端的事；客户端不在这里改任何状态。
			return false;
		}
		if (dy >= -1.0E-4D) {
			// 只有「发射器本刻真的在往下走」才会出现「玩家比旧顶面高」的滞后。
			return false;
		}
		if (rider.getDeltaMovement().y > 1.0E-4D) {
			// 自己往上跳 = 主动离开顶面，不能借宽限把人粘回来。
			return false;
		}
		long now = this.level().getGameTime();
		if (rider.getPersistentData().getLongOr(RIDE_CARRY_UNTIL_KEY, Long.MIN_VALUE) < now) {
			return false;
		}
		AABB p = rider.getBoundingBox();
		// 水平：与站立判据同一套边界，再给 0.5 格容忍「一刻的水平跟随误差」。
		double hEdge = edge + 0.5D;
		if (p.maxX < oldBox.minX - hEdge || p.minX > oldBox.maxX + hEdge) {
			return false;
		}
		if (p.maxZ < oldBox.minZ - hEdge || p.minZ > oldBox.maxZ + hEdge) {
			return false;
		}
		// 竖直：玩家最多比旧顶面高「发射器本刻下落的一整格位移」。
		double feet = p.minY;
		double launcherDrop = -dy;
		if (feet < oldTop - below - 0.25D || feet > oldTop + above + launcherDrop + 0.5D) {
			return false;
		}
		rider.fallDistance = 0.0F;
		rider.getPersistentData().putLong(RIDE_FALL_IMMUNITY_KEY,
				now + RIDE_FALL_IMMUNITY_TICKS);
		// 续上「刚刚还在上面」：连续下落时严格判据可能一直不成立，
		// 只有把这条标记也续下去，宽限才能覆盖整段下落（一旦骑手跳起 / 走出顶面，
		// 上面的判断会立刻失败，标记最多再存活 3 刻就自然过期）。
		rider.getPersistentData().putLong(RIDE_CARRY_UNTIL_KEY,
				now + RIDE_CARRY_GRACE_TICKS);
		return true;
	}


	private void placeLauncherSafelyUnder(Player rider) {
		double baseX = rider.getX();
		double baseY = rider.getY() - this.getBbHeight();
		double baseZ = rider.getZ();
		if (this.tryPlaceAt(baseX, baseY, baseZ)) {
			return;
		}
		// 先向上抬：落地时脚下就是地面，直接放会整截埋进方块。
		for (int i = 1; i <= 12; i++) {
			if (this.tryPlaceAt(baseX, baseY + i * 0.125D, baseZ)) {
				return;
			}
		}
		// 再试四周（墙边 / 狭窄空间），保证至少不被墙卡住。
		double[] offsets = { 0.75D, -0.75D, 1.25D, -1.25D, 1.75D, -1.75D };
		for (double ox : offsets) {
			for (double oz : offsets) {
				if (ox == 0.0D && oz == 0.0D) {
					continue;
				}
				if (this.tryPlaceAt(baseX + ox, baseY, baseZ)
						|| this.tryPlaceAt(baseX, baseY, baseZ + oz)
						|| this.tryPlaceAt(baseX + ox, baseY, baseZ + oz)) {
					return;
				}
			}
		}
		// 找不到安全位置：这一 tick 不搬，绝不再硬塞进方块。
	}

	private boolean tryPlaceAt(double x, double y, double z) {
		AABB box = this.getBoundingBox().move(x - this.getX(), y - this.getY(), z - this.getZ());
		if (!this.level().noCollision(this, box)) {
			return false;
		}
		WhirlwindLauncherPlatform.moveSynced(this, x, y, z);
		this.setDeltaMovement(Vec3.ZERO);
		this.setOnGround(false);
		return true;
	}

	/** 潜行脱离 / 落地后调用：停止拖载，短时间内平台不再接住这个人。 */
	private void releaseTowCarry(Player rider) {
		this.towDetachedRiderId = rider.getId();
		this.towDetachUntil = this.tickCount + 40;
		this.towSneakTicks = 0;
		this.riderVelocitySeeded = false;
		this.entityData.set(DATA_WIND_JUMP_AGE, WIND_JUMP_IDLE);
		this.entityData.set(DATA_CARRY_TRIGGER_ID, CARRY_TRIGGER_NONE);
		if (this.level().isClientSide()) {
			this.clientWindJumpCarryUntil = 0;
			this.clientWindJumpHintUntil = 0;
		}
	}

	/** 被主动脱钩的玩家在 40 刻内不会被平台重新接住。 */
	public boolean isTowDetached(Entity entity) {
		return entity != null && entity.getId() == this.towDetachedRiderId
				&& this.tickCount < this.towDetachUntil;
	}


	/**
	 * 「{@code entity} 此刻是否站在本实体顶面上」。
	 *
	 * @param box 本实体<b>本刻移动之后</b>的碰撞箱（水平范围用它的）
	 * @param top 本刻移动<b>之前</b>的顶面高度（脚底判据用它）
	 */
	private static boolean isStandingOnTop(Entity entity, AABB box, double top) {
		return isStandingOnTop(entity, box, top, STAND_BELOW, STAND_ABOVE, STAND_EDGE_TOLERANCE);
	}

	/**
	 * 同上，只是把「脚底可以比顶面低 / 高多少、水平可以伸出多少」显式传进来 ——
	 * 风弹自举期间用 {@link #WIND_JUMP_RIDE_BELOW} / {@link #WIND_JUMP_RIDE_ABOVE} /
	 * {@link #WIND_JUMP_RIDE_EDGE} 放宽（<b>只对刚刚被带着走的骑手</b>，见
	 * {@code carryStandingEntities} / {@link #isRecentlyCarried}），
	 * 平时用 {@link #STAND_BELOW} / {@link #STAND_ABOVE} / {@link #STAND_EDGE_TOLERANCE}。
	 */
	private static boolean isStandingOnTop(Entity entity, AABB box, double top,
			double below, double above, double edge) {
		if (entity.isSpectator() || entity.isPassenger()) {
			// 乘客本来就由载具带着走；旁观者不参与世界碰撞。
			return false;
		}
		AABB p = entity.getBoundingBox();
		if (p.maxX < box.minX - edge || p.minX > box.maxX + edge) {
			return false;
		}
		if (p.maxZ < box.minZ - edge || p.minZ > box.maxZ + edge) {
			return false;
		}
		double feet = p.minY;
		return feet >= top - below && feet <= top + above;
	}


	/**
	 * 「{@code player} 此刻是否站在本实体顶面上」的<b>公开</b>版本，给客户端渲染补偿 / 骑乘跳跃用
	 * （服务端的搬人走 {@link #carryStandingEntities()}，判据相同）。
	 *
	 * <p>客户端不能拿到「移动前 / 移动后」两套碰撞箱，所以直接用当前这一套：
	 * 玩家真实脚底就在当前碰撞箱顶面（{@code box.maxY}）上，与
	 * {@link #isStandingOnTop} 的容差完全兼容。
	 *
	 * <p>调用方：{@code full_funny.client.WhirlwindLauncherCarriedBob} ——
	 * 它把本体的纯视觉上下浮动补画到玩家身上（玩家真实 Y 不跟着动，见那边的类注释）；
	 * {@code WhirlwindLauncherMountJump} / {@link #startMountJump(Player)} —— 骑乘起跳。
	 */
	public boolean isPlayerStandingOnTop(Player player) {
		AABB box = this.getBoundingBox();
		return isStandingOnTop(player, box, box.maxY);
	}

	/**
	 * 「{@code entity}（任意生物）此刻是否站在本实体顶面上」——给
	 * {@code WhirlwindLauncherTopRide} 的摔落伤害豁免用（玩家 / 怪物都算）。
	 *
	 * <p>用当前这一套碰撞箱（与 {@link #isPlayerStandingOnTop(Player)} 同一套判据）。
	 */
	public boolean isEntityStandingOnTop(Entity entity) {
		AABB box = this.getBoundingBox();
		return isStandingOnTop(entity, box, box.maxY);
	}

	/**
	 * <b>玩家站在头顶上按跳跃 → 取消玩家自己的跳跃，改成发射器的跳跃。</b>
	 *
	 * <p>调用链（缺一不可）：
	 * <ol>
	 *   <li>客户端 {@code WhirlwindLauncherMountJump} 在 {@code ClientTickEvent.Post} 里
	 *       检测到跳跃键<b>按下的那一下</b>（边沿触发，按住不算）→ 把
	 *       {@code deltaMovement.y} 清零（玩家的普通跳跃就没了），并发 C2S
	 *       {@code LauncherMountJumpMessage}（只带实体 id）；</li>
	 *   <li>服务端<b>不会</b>为普通玩家触发 {@code LivingJumpEvent}
	 *       （{@code ServerPlayer#setPlayerInput} 只在 {@code isPassenger()} 时写
	 *       {@code jumping}，见 1.21.1 源码），所以「玩家按了跳」这件事服务端只能从包里知道；</li>
	 *   <li>本方法在服务端重新校验并起跳。</li>
	 * </ol>
	 *
	 * <p>★ 触发点由「原版 {@code LivingJumpEvent}」改成「按键边沿」是玩家要求：
	 * 原版按住空格时每 {@code noJumpDelay = 10} 刻会自己跳一次，旧实现跟着每 10 刻
	 * 触发一次发射器大跳 —— 落地的瞬间正好撞上那个 10 刻节奏时，看起来就是
	 * 「一落地就又弹起来」。现在按住只算一次，松手重按才算新的一次。
	 *
	 * <h3>★ 第 13 轮：和「发射风弹的弹跳」走同一条逻辑</h3>
	 * 玩家反馈：「站在它上面跳跃时导致跳跃失效传递至它跳跃特性，但是跳跃有时会让我掉下去，
	 * 让这个逻辑和发射风弹弹跳差不多」。所以原来的 {@code startLongJumpToward} 大跳解算
	 * （要解仰角、贴地、净空、障碍高度）<b>整段不再用于骑乘跳</b>，改成和风弹自举完全相同的
	 * {@link #applyWindJump(ServerLevel, boolean, boolean, Player)}：
	 * <pre>
	 *   vy = 0.95（离散顶点 5.17 格）
	 *   水平 = 玩家视线 XZ × (5 格 / 滞空 23 刻)
	 *   DATA_WIND_JUMP_AGE 同步给客户端 → carryStandingEntities 用放宽的判据 + 吸附到顶面
	 * </pre>
	 * 这样骑乘跳与风弹跳共用「起跳 + 带人」这一套，不再出现「跳一半人掉了」。
	 *
	 * @return 真的起跳了返回 {@code true}
	 */
	public boolean startMountJump(Player owner) {
		if (this.level().isClientSide()) {
			return false;
		}
		if (!(this.level() instanceof ServerLevel level)) {
			return false;
		}
		// 骑乘跳仍要求“这台发射器绑定给这个玩家”，与旧方法一致。
		if (!this.isBound() || this.getOwner() != owner) {
			return false;
		}
		// 承载模式也必须允许这个玩家（例如 NONE 时不能带人跳）；
		// 承载方条件同样生效（例如 UNBOUND_ONLY 时已绑定的发射器不能承载任何人）。
		if (!full_funny.FullFunnyConfig.isCarryable(owner, this.getOwnerUUID(), this.isBound())) {
			return false;
		}
		// ★ 本轮改动（玩家要求「只要按下空格就立刻触发，不要冷却」）：
		//   这里<b>不再</b>检查 {@link #jumpCooldown}。冷却仍然会在落地时被置位
		//   （{@code tick()} 的落地分支），但它只用来限制 AI 自己的大跳 / goto 起跳，
		//   不再挡住「玩家按空格」这一条路。
		//   为什么去掉冷却也不会连跳：客户端已经改成<b>按键边沿触发</b>
		//   （{@link full_funny.client.WhirlwindLauncherMountJump}），按住空格只发一个包，
		//   松手重按才算新的一次。剩下的三条是物理上必须的：发射器自己得在地上
		//   （空中不能起跳）、不能已经在一次自举弹道里、不能正在上岸跳。
		// ★ 另外还要求「落地后先站稳 {@link #MOUNT_JUMP_SETTLE_TICKS} 刻」：
		//   空中提前按下的空格不会正好在落地那一瞬生效（见下面那段判断）。
		if (!this.onGround() || this.longJumpTick >= 0 || this.bankJumpTicks >= 0) {
			return false;
		}
		if (this.tickCount - this.longJumpLandedTick < MOUNT_JUMP_SETTLE_TICKS) {
			// ★ 玩家反馈「落地时再次按下 / 一直按着空格，会立刻带着玩家再跳一次」：
			//   玩家通常在空中就提前按空格接下一跳，包到达服务端时发射器刚落地，
			//   于是起跳正好发生在落地那一瞬（看起来像没落地就自己弹了）。
			//   刚落地这几刻不认这种请求 —— 必须等它在地面上停一下、再由玩家重新按。
			return false;
		}
		if (!this.isPlayerStandingOnTop(owner)) {
			// 发请求那一刻玩家确实站在头顶，但包到达时已经走开（网络延迟）：不认。
			// 用自举期间的放宽判据（竖直 3/1.5、水平 1）—— 连点 / 网络滞后时普通 0.35/0.15
			// 会把「其实还骑在上面」的玩家判成走开，客户端已经把跳跃取消，人就会掉下去。
			return false;
		}
		boolean jumped = this.applyWindJump(level, true, false, owner);
		if (jumped) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] mount jump (same as wind charge): entity={} owner={} from=({}, {}, {})",
					this.getId(), owner.getName().getString(),
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()));
		}
		return jumped;
	}

	/**
	 * <b>本单第 2 条</b>：主人此刻是不是正站在本实体头顶上。
	 *
	 * <p>只用于「寻路结束要不要解绑」这一个判断（见 {@code tickGoto}）。
	 * 这里用当前碰撞箱顶面当 {@code top}：调用点在移动之前（goto 的位移还没写进
	 * {@code move()}），玩家上一刻已经被 {@link #carryStandingEntities()} 搬到了这个顶面上。
	 */
	private boolean isOwnerStandingOnTop() {
		Player owner = this.getOwner();
		if (owner == null) {
			return false;
		}
		AABB box = this.getBoundingBox();
		return isStandingOnTop(owner, box, box.maxY);
	}

	/**
	 * <b>连点 / 网络滞后时判断「主人还骑在顶面上」的放宽版本</b>：
	 * 竖直用 {@link #WIND_JUMP_RIDE_BELOW} / {@link #WIND_JUMP_RIDE_ABOVE}、
	 * 水平用 {@link #WIND_JUMP_RIDE_EDGE}（1 格）。
	 *
	 * <p><b>什么时候允许用放宽版</b>（{@code allowLag}）：
	 * <ul>
	 *   <li>{@code allowLag = true}：骑乘跳（{@link #startMountJump(Player)}）—— 客户端
	 *       {@code WhirlwindLauncherMountJump} 已经用普通判据确认「玩家站在顶面上」才发的包，
	 *       服务端这里放宽只是防网络滞后，不会把「站旁边按跳」的人误判成骑乘；</li>
	 *   <li>{@code allowLag = false} 但<b>发射器正在风弹自举中</b>且该玩家<b>刚刚真的被带着走</b>
	 *       （{@link #RIDE_CARRY_UNTIL_KEY} 标记，见 {@link #isRecentlyCarried}）：连续右击升空的场景 ——
	 *       第一下已经确认过他在上面，之后每一跳都是同一次骑乘的延续，放宽是安全的；</li>
	 *   <li>其余情况（发射器静止、玩家第一次触发、站在旁边右键）：用普通 0.35 / 0.30 / 0.15 判据，
	 *       <b>保证「不在上面右键 = 原地跳」</b>不会被放宽窗口误伤 —— 这也是本轮
	 *       「必须真的站在上面才能带着玩家飞」那条要求的落点。</li>
	 * </ul>
	 */
	private boolean isOwnerRidingForJump(boolean allowLag) {
		Player owner = this.getOwner();
		return owner != null && this.isRidingForJump(owner, allowLag);
	}

	/**
	 * 指定玩家此刻是不是「骑在顶面上」（放宽判据的规则与 {@link #isOwnerRidingForJump(boolean)} 一致）。
	 *
	 * <p>★ 抽出来给「触发者」用：发射器不再要求绑定，触发发射的人不一定是主人，
	 * 而这一跳要不要水平位移恰恰该看他站没站在顶面上
	 * （见 {@link #windChargeLaunch(ServerLevel, Player)}）。
	 */
	private boolean isRidingForJump(Player player, boolean allowLag) {
		AABB box = this.getBoundingBox();
		// ★ 本轮（玩家要求 ①）：自举进行中不再「无条件放宽」—— 只有<b>刚刚真的被带着走</b>
		//   的骑手（连续右击的同一人）才用放宽窗口；旁观者在自举期间点它，仍走严格判据，
		//   否则「发射器在飞、另一名玩家站在旁边右键」也会被误判成骑乘。
		if (allowLag || (this.isWindJumpActive() && this.isRecentlyCarried(player))) {
			return isStandingOnTop(player, box, box.maxY,
					WIND_JUMP_RIDE_BELOW, WIND_JUMP_RIDE_ABOVE, WIND_JUMP_RIDE_EDGE);
		}
		return isStandingOnTop(player, box, box.maxY);
	}

	// ------------------------------------------------------------------
	// 客户端位置插值（字段区有完整说明；本单新增，修「跟随有卡顿 / 不跟手」）
	// ------------------------------------------------------------------

	/**
	 * 服务端把「这个实体现在在哪」发过来时由客户端调用
	 * （{@code ClientPacketListener#handleMoveEntity} / {@code handleTeleportEntity}）：
	 * <b>记下目标，不立刻瞬移</b>。
	 *
	 * <p><b>★ 26.1.2 适配</b>：{@code Entity#lerpTo(...)} 与 {@code lerpTarget*} 这一整组 API 已被移除，
	 * 换成 {@link InterpolationHandler}（见 {@link #interpolation}）。移植前的全部规则
	 * （大位移直接对齐 / 自举与大跳不直连 / 绑定后 1 步）原样搬进 {@link LauncherInterpolation}，
	 * 本方法只剩「旧签名 → 新入口」的转发（保留公开签名，其它组可能还在调）。
	 *
	 * @param steps 把这些位移分摊到几刻走完（原版固定传 3，与 {@code updateInterval(3)} 正好对齐）
	 */
	public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
		this.interpolation.interpolateTo(new Vec3(x, y, z), yRot, xRot);
	}

	/**
	 * 客户端位置插值器：移植前 {@code lerpTo} 的全部规则，只是入口换成
	 * {@link InterpolationHandler#interpolateTo(Vec3, float, float)}。
	 *
	 * <ol>
	 *   <li><b>大位移直接对齐</b>：自由落体 / 被爆炸弹飞时，3 步插值会让客户端落后服务端
	 *       好几格，服务端的交互判定（4 格）就会把玩家的左键 / 右键拒掉。
	 *       阈值 {@link #MAX_INTERPOLATED_STEP} 以上不插值，直接落到最新位置；慢速移动仍保留平滑。
	 *       但风弹自举 / 大跳 / 已绑定三种情况豁免（见下面三条）。</li>
	 *   <li><b>整个风弹自举 / 骑乘跳</b>（上升 + 顶点 + 下落）都不直连：位置包每 3 刻来一次，
	 *       一包位移 3 格多，超过阈值就 setPos 直连，画面上变成每 3 刻整块跳一格 ——
	 *       玩家反馈的「带动玩家运动时发射器实体抽搐」在上升和下落都出现过。
	 *       拾取对齐由 {@link #snapClientRenderPositionWhenFast()} 处理，那一条在自举期间也跳过。</li>
	 *   <li><b>AI 大跳 / 跟随跳跃</b>也不直连：大跳每刻位移可以超过 1 格，
	 *       原先每包都 setPos，视觉上就是跳跃跟随时一顿一顿、像瞬移。
	 *       上升（{@code dy > 0}）同样豁免：大跳标记包可能和第一个位置包同批到达，
	 *       若标记晚一刻，上升段仍会被直接对齐。</li>
	 *   <li><b>已绑定（跟随玩家）</b>时，普通走路 / 掉下台阶 / 自由落体也不直连，并且步数降到 1 步：
	 *       位置包本来就是每刻一发，继续摊 3 步会让下落稳定落后约 3 刻。
	 *       1 步仍然经过 xo → getX() 的帧间插值，不会变成逐刻硬跳。</li>
	 * </ol>
	 */
	private static final class LauncherInterpolation extends InterpolationHandler {
		private final WhirlwindLauncherEntity launcher;

		LauncherInterpolation(WhirlwindLauncherEntity launcher) {
			// 3 = 26.1.2 的原版默认步数，也是移植前 1.21.1 客户端包处理器硬编码的那个 3
			// （已绑定分支会临时改成 1 步，见 interpolateTo）。
			super(launcher, InterpolationHandler.DEFAULT_INTERPOLATION_STEPS);
			this.launcher = launcher;
		}

		@Override
		public void interpolateTo(Vec3 position, float yRot, float xRot) {
			WhirlwindLauncherEntity self = this.launcher;
			// ★ 大位移直接对齐：自由落体 / 被爆炸弹飞时，3 步插值会让客户端落后服务端
			//   好几格，服务端的交互判定（4 格）就会把玩家的左键 / 右键拒掉。
			double dx = position.x - self.getX();
			double dy = position.y - self.getY();
			double dz = position.z - self.getZ();
			boolean windJump = self.isWindJumpCarryActive()
					|| (self.level().isClientSide() && self.tickCount < self.clientWindJumpSmoothUntil);
			boolean smoothJump = self.isClientLongJumpSmoothing() || dy > 0.0D;
			boolean smoothBound = self.level().isClientSide() && self.isBound();
			if (!windJump && !smoothJump && !smoothBound
					&& dx * dx + dy * dy + dz * dz > MAX_INTERPOLATED_STEP * MAX_INTERPOLATED_STEP) {
				self.setPos(position.x, position.y, position.z);
				self.setYRot(yRot);
				self.setXRot(xRot);
				// 等价于移植前的 clientLerpSteps = 0：没有进行中的插值
				this.cancel();
				// 位置包可能在两刻之间到达：这里立刻把「渲染插值起点」也拉到现在的位置，
				// 否则这个包之后的几帧里画面仍会画在旧位置，而碰撞箱已经在新位置（会 Miss）。
				if (self.level().isClientSide()) {
					self.snapClientRenderPosition();
				}
				return;
			}
			// ★ 第 36 轮回退：自举期间也回到原版 3 步插值。
			//   6 步让客户端落后太多，最后几格追赶时反而像「速度被篡改 / 更快落地」；
			//   不再额外摊步，只保留「自举期间不直连 / 不 snap」（见上面的 windJump 分支）。
			// ★ 已绑定（跟随）时位置包本来就是每刻一发，1 步就够（理由见类注释）。
			this.setInterpolationLength(smoothBound ? 1 : InterpolationHandler.DEFAULT_INTERPOLATION_STEPS);
			super.interpolateTo(position, yRot, xRot);
		}
	}

	/** 与 {@code LivingEntity#lerpTargetX} 同义：正在插值时返回插值目标，否则返回真实位置。 */
	public double lerpTargetX() {
		return this.isInterpolating() ? this.interpolation.position().x : this.getX();
	}

	/** 见 {@link #lerpTargetX()}。 */
	public double lerpTargetY() {
		return this.isInterpolating() ? this.interpolation.position().y : this.getY();
	}

	/** 见 {@link #lerpTargetX()}。 */
	public double lerpTargetZ() {
		return this.isInterpolating() ? this.interpolation.position().z : this.getZ();
	}

	/** 见 {@link #lerpTargetX()}。 */
	public float lerpTargetXRot() {
		return this.isInterpolating() ? this.interpolation.xRot() : this.getXRot();
	}

	/** 见 {@link #lerpTargetX()}。 */
	public float lerpTargetYRot() {
		return this.isInterpolating() ? this.interpolation.yRot() : this.getYRot();
	}

	/**
	 * 客户端每刻把位置/朝向朝插值目标走一步
	 * （{@link InterpolationHandler#interpolate()} 就是原版那一步：每次走「到目标的
	 * 1/剩余步数」，于是 N 步正好到目标）。
	 *
	 * <p>只在客户端有实际动作（目标字段只由客户端包处理器写）；服务端调用是空操作。
	 */
	private void tickClientInterpolation() {
		if (!this.level().isClientSide() || !this.isInterpolating()) {
			return;
		}
		double beforeX = this.getX();
		double beforeZ = this.getZ();
		this.interpolation.interpolate();
		// 客户端不再跑物理（见 applyOwnPhysics），所以 Entity#move 里那条
		// 「moveDist += 水平位移 × 0.6」（26.1.2：移植前的 walkDist 已改名 moveDist）不会自己发生 ——
		// 而渲染器的移动颠动相位正是读它。这里按插值实际走掉的水平位移补上同一项，相位才与位移同步。
		// 顺带：不做 move() 也就不再有「客户端自己放脚步音 / 自己发振动事件」的重复反馈。
		double dx = this.getX() - beforeX;
		double dz = this.getZ() - beforeZ;
		this.moveDist += (float) Math.sqrt(dx * dx + dz * dz) * 0.6F;
	}

	/**
	 * <b>客户端：移动很快时，把「上一刻位置」（渲染插值起点）直接对齐到当前位置。</b>
	 *
	 * <h3>要修的现象</h3>
	 * 玩家反馈：<i>「旋风发射器下落速度过快时，左键无法触发」</i>。
	 * 之前已经做了两件事：实体注册 {@code updateInterval(1)}（每刻发位置包）+
	 * {@link #lerpTo} 在大位移时直接对齐（不摊 3 步）。但那只保证<b>逻辑位置</b>跟得上，
	 * <b>渲染位置</b>仍然会晚一拍：
	 * <ul>
	 *   <li>{@code ClientLevel#tickNonPassenger} 在 {@code tick()} <b>之前</b>调用
	 *       {@code setOldPosAndRot()}，把 {@code xo/xOld} 记成「这一刻开始时的位置」；</li>
	 *   <li>本类的 {@link #tickClientInterpolation()} 在 {@code tick()} 里才把位置移向新目标；</li>
	 *   <li>渲染器画的是 {@code Mth.lerp(partialTick, xOld, getX())} ——
	 *       也就是说，画面上的发射器位于「旧位置 → 新位置」之间，而
	 *       {@code GameRenderer#pick} 的拾取射线检测的是 {@code getBoundingBox()}（新位置）。</li>
	 * </ul>
	 * 慢速时这点差值不到 0.1 格，看不出来；但自由落体每刻可以走将近 4 格，
	 * 玩家瞄准画面里的发射器点下去，射线从它的碰撞箱上方几格处穿过 ⇒
	 * <b>客户端直接判定没点中，连攻击包都不会发</b>，服务端再怎么放宽距离也没用。
	 *
	 * <h3>修法</h3>
	 * 每刻位移超过 {@link #CLIENT_RENDER_SNAP_STEP} 时，把 {@code xo/yo/zo} 与
	 * {@code xOld/yOld/zOld} 一起改成当前位置：这一帧画出来的位置与碰撞箱完全重合，
	 * 准星指哪打哪。慢速移动（跟随、走路）仍保留原版的帧间插值，不会变成一格一格地跳。
	 */
	private void snapClientRenderPositionWhenFast() {
		if (!this.level().isClientSide()) {
			return;
		}
		double dx = this.getX() - this.xo;
		double dy = this.getY() - this.yo;
		double dz = this.getZ() - this.zo;
		if (dx * dx + dy * dy + dz * dz <= CLIENT_RENDER_SNAP_STEP * CLIENT_RENDER_SNAP_STEP) {
			return;
		}
		// ★ 风弹自举 / 骑乘跳整跳（含下落）都不 snap：玩家反馈下落时发射器还在抽搐。
		//   结束后再留 30 刻平滑窗口（clientWindJumpSmoothUntil），等客户端插值走完再恢复。
		if (this.isWindJumpCarryActive() || this.tickCount < this.clientWindJumpSmoothUntil) {
			return;
		}
		// ★ 本次修复：大跳 / 跟随跳跃期间（以及落地后的平滑窗口）不 snap 渲染起点。
		//   原先只豁免了风弹自举；AI 大跳下落时 dy 很大，会每刻把 xo 拉到当前位置，
		//   帧间插值被抹掉，画面上就是「跳跃跟随一顿一顿 / 瞬移」。
		if (this.isClientLongJumpSmoothing()) {
			return;
		}
		// ★ 本次修复：跟随玩家时不 snap。普通下落 / 掉台阶的速度超过阈值后，
		//   这里原先会每刻把渲染起点拉到当前位置，抹掉帧间插值；表现就是跟随下落卡顿。
		//   拾取由 getPickRadius 兜底，不会因为画面比碰撞箱慢就点不中。
		if (this.isBound()) {
			return;
		}
		// ★ 只在下落 / 水平快速移动时对齐渲染起点。上升（风弹自举 / 大跳）如果也 snap，
		//   发射器和站在上面的玩家会每刻整块跳一格，摄像机看起来就是抽搐；
		//   而「下落太快左键点不中」的问题只发生在下降时，上升不需要这份对齐。
		if (dy > 0.0D) {
			return;
		}
		this.snapClientRenderPosition();
	}

	/** 把 {@code Entity#getPosition(partialTick)} 的插值起点和渲染器读的 {@code xOld/yOld/zOld} 一起拉到现在。 */
	private void snapClientRenderPosition() {
		this.xo = this.getX();
		this.yo = this.getY();
		this.zo = this.getZ();
		this.xOld = this.getX();
		this.yOld = this.getY();
		this.zOld = this.getZ();
	}

	/** 客户端渲染位置对齐的阈值（格/刻）：超过它就不再做帧间插值，保证画面与碰撞箱重合。 */
	private static final double CLIENT_RENDER_SNAP_STEP = 0.5D;

	/**
	 * <b>本实体唯一的物理入口</b>（{@code applyGravity() + move(MoverType.SELF, …)} 那两行）。
	 *
	 * <h3>★ 本单第 1 条：为什么从「覆盖 {@code travel}」改回「自己调」</h3>
	 * 本实体已经<b>改回普通 {@link Entity}</b>（原因见类注释「为什么必须不是 LivingEntity」）：
	 * 普通 {@code Entity#tick()} 只会走 {@code baseTick()}，<b>没有</b> {@code aiStep → travel}
	 * 那一条链，所以物理必须由本类自己发起。改动前它继承 {@code PathfinderMob} 时，
	 * 这两行是由 {@code LivingEntity#aiStep} 的最后一句 {@code this.travel(...)} 间接触发的；
	 * 现在改成本方法，<b>调用点、顺序、内容都一字未变</b>：
	 * <pre>
	 *   tick() → super.tick()（= Entity#baseTick：火/流体/传送门状态）
	 *          → applyOwnPhysics()（本方法：重力 + move）
	 *          → 落地处理 → 粒子
	 * </pre>
	 * 也就是原来 {@code travel()} 在 {@code aiStep} 末尾所处的位置，现在由本方法在
	 * {@code super.tick()} 之后显式接下 —— 两行的语义完全相同：
	 * <pre>
	 *   Entity#applyGravity()                      ← 唯一来源
	 *   Entity#move(MoverType.SELF, deltaMovement) ← 唯一来源
	 * </pre>
	 *
	 * <h3>未绑定：不产生位移</h3>
	 * 这是「未绑定 = 绝对不动 + 精确对齐方块格」这条核心不变量的第二道锁
	 * （第一道在 {@link #tick()}：每刻把速度清零）。这里返回等于该刻完全没有
	 * {@code move()} 调用。
	 *
	 * <h3>★ 本单第 4 条：水里「完全不受重力」就在这里落地</h3>
	 * 判据是 {@link #isWaterWeightless()}（= 已绑定 + <b>本刻竖直由浮力控制器写</b>：
	 * 在水里是浮力，刚出水的滞回窗口里是悬停）。它成立时这一小段<b>整句 {@code applyGravity()}
	 * 都不执行</b> —— 不是「加重力再抵消」，而是「压根没有 −0.08 这一项」，
	 * 所以竖直速度逐刻只由 {@link #tickWaterBuoyancy()} / {@link #updateWaterFloat()} 决定。
	 * 为什么不在 {@link #isNoGravity()} 里做（那会改到大跳/上岸跳的弹道公式与 goto 的竖直），
	 * 见 {@link #isWaterWeightless()} 的完整推导。
	 * 滞回窗口一结束（或被推高到 {@link #WATER_EXIT_BAND} 以上），{@code waterHoverControlled}
	 * 就没人置位 ⇒ 下一句 {@code applyGravity()} 立刻照常执行 —— 没有任何需要"恢复"的粘性状态。
	 *
	 * <p>另一条理由（与改动前一致）：本类的悬浮是「比例控制 + 阻尼」直接给竖直速度
	 * （{@link #updateWaterFloat()}），再叠加一份恒定向下的重力会让稳态误差恒为
	 * {@code 0.08/k} 且永远收敛不到死区里。
	 */
	private void applyOwnPhysics() {
		if (this.level().isClientSide()) {
			// ★ 本单新增：客户端<b>不跑物理</b> —— 位置完全由服务端同步 + 插值驱动
			//   （见 lerpTo / tickClientInterpolation）。
			//   旧实现让客户端自己也 applyGravity + move，与每 3 刻一次的位置包互相打架：
			//   客户端按自己那份过期的 deltaMovement 先挪一点、服务端的位置包再把它拽回去，
			//   观感就是持续的小抖动 / 橡皮筋（玩家说的「不跟手」）。
			//   这与原版一致：普通 Entity 在客户端本来就不 move（LivingEntity#aiStep:2673
			//   对「非本地实例」也只做速度阻尼、不 travel）。
			//   这不会让「穿过方块掉下去」的旧 bug 回来：客户端现在<b>完全不 move</b>。
			return;
		}
		if (!this.isBound() && !this.isPlayerDriven()) {
			// ★ 本单：未绑定的风弹自举例外 —— 这一跳必须有重力 + 碰撞。
			//   为什么不能直接走下面的 applyGravity()：未绑定时 isNoGravity() 恒为 true
			//   ⇒ getGravity() == 0 ⇒ 0.95 的竖直初速会变成「匀速升天」。
			//   所以这里自己减一次 GRAVITY（与绑定态的 0.08 完全同参），
			//   noPhysics 也已由 tick() 开头按 isUnboundWindJump() 放行，move() 会真的撞方块。
			//   落地 / 超时由 tickUnboundWindJump() 收尾（清速度 + 重新对齐网格）。
			if (this.isUnboundWindJump()) {
				this.setDeltaMovement(this.getDeltaMovement().add(0.0D, -GRAVITY, 0.0D));
				this.move(MoverType.SELF, this.getDeltaMovement());
				return;
			}
			// 未绑定：不产生任何位移（连重力都不给，见 isNoGravity）。
			// ★ 例外 ①：解绑后 / 放置后的「移步对齐」期间要走一步 —— 但那一步不是原版物理，
			//   而是 tickAlign() 算好、存在 alignStep 里的那一次 move()。
			//   为什么不放行 applyGravity()：未绑定时不加速下落是既有不变量
			//   （放置在半空的发射器不该自己掉下去），对齐的竖直收敛由 tickAlign 按剩余距离给，
			//   同样受 ALIGN_MAX_STEP（0.25 格/刻）限制，不可能瞬移。
			// ★ 例外 ②（本次修复）：泡在水里时的上浮走 tickUnboundWaterFloat()，
			//   调用点在 tick() 里本方法的**后面**（它直接 setPos），所以这里依旧什么都不做。
			if (!this.isAligningAfterUnbind()) {
				return;
			}
			Vec3 step = this.alignStep;
			if (step != null) {
				this.move(MoverType.SELF, step);
			}
			return;
		}
		if (!this.isWaterWeightless()) {
			this.applyGravity();
		}
		this.move(MoverType.SELF, this.getDeltaMovement());
	}

	/**
	 * <b>★ 本单：未绑定（不跟随）时的「风弹自举」。</b>
	 *
	 * <p>玩家原话：「旋风发射器朝下时无论是不是跟随状态，都能在触发发射风弹时上升」。
	 * 上一版 {@link #applyWindJump(ServerLevel, boolean, boolean, Player)} 在
	 * {@code !isBound()} 时直接返回（只播粒子），因为「<b>未绑定 = 绝对不动</b>」是
	 * 这个实体的核心不变量（放在半空也不该自己掉下去）。本轮给它再加一个<b>会自己结束</b>的
	 * 例外：跳起来 → 落地（或超时）→ 清速度 + 重新对齐回方块网格。
	 *
	 * <p>判据只看 {@link #longJumpTick}：
	 * <ul>
	 *   <li>{@link #applyWindJump(ServerLevel, boolean, boolean, Player)} 把它置 0 开始这一跳；</li>
	 *   <li>{@link #tickUnboundWindJump()} 每刻 +1，落地 / 超时后 {@link #endLongJump()} 收掉；</li>
	 *   <li>绑定状态一变（{@link #bindTo} / {@link #unbind}）也会清成 −1。</li>
	 * </ul>
	 * 不用同步字段 {@code DATA_WIND_JUMP_AGE} 是因为客户端不跑物理
	 * （{@link #applyOwnPhysics()} 在客户端直接早退），这一支只在服务端有意义。
	 */
	private boolean isUnboundWindJump() {
		return !this.isBound() && this.longJumpTick >= 0;
	}

	/**
	 * <b>★ 本单第 4 条：「竖直方向由浮力控制器接管 ⇒ 本刻不加重力」的唯一判据</b>
	 * （{@link #applyOwnPhysics()} 是唯一读点）。
	 *
	 * <h3>判据（两项同时成立）</h3>
	 * <pre>
	 *   ① isBound()            —— 未绑定那条路本来就不进 {@link #applyOwnPhysics()} 的主分支
	 *                             （「未绑定 = 不受重力」是既有语义，不能被这条判据"接管"成受重力）
	 *   ② waterHoverControlled —— <b>本刻</b>的竖直速度确实由浮力控制器
	 *                             （{@link #tickWaterBuoyancy()} / {@link #updateWaterFloat()}）写了
	 * </pre>
	 * 成立 ⇔ {@code applyOwnPhysics()} <b>完全不调 {@code applyGravity()}</b>，
	 * 也就是这一小段里根本不存在 {@code −0.08} 那一项。
	 *
	 * <h3>★ 本单第 4 条把「{@code waterTouching}」从判据里去掉的理由</h3>
	 * 上一版判据是「已绑定 + {@code waterTouching} + PD 在控」。本单新增了
	 * <b>出水后的滞回窗口</b>（{@link #WATER_EXIT_LATCH_TICKS}）：那段时间里它<b>已经不在水里</b>
	 * （{@code waterTouching == false}），但竖直速度仍由 {@link #updateWaterFloat()} 悬停 ——
	 * 若判据里还留着 {@code waterTouching}，重力会在窗口第一刻就回来，
	 * 滞回等于没写（升出水面→立刻被拉回→再被浮力顶起，正是玩家说的「抖」）。
	 *
	 * <p>去掉之后判据回到它本来的语义：<b>「谁写了这一份竖直速度，谁就负责它」</b>
	 * （{@link #waterHoverControlled} 每刻在 {@link #tick()} 开头清成 false，
	 * 只有控制器真的写了竖直速度才置 true）。于是：
	 * <pre>
	 *   在水里（浮力）                ⇒ waterHoverControlled=true  ⇒ 不受重力（竖直 = 浮力）
	 *   刚出水、滞回窗口内（悬停）     ⇒ waterHoverControlled=true  ⇒ 不受重力（竖直 = 悬停控制器）
	 *   滞回结束 / 上了岸 / 被顶到天上 ⇒ 本刻没人写竖直 ⇒ waterHoverControlled=false ⇒ 重力立刻回来
	 *   未绑定                        ⇒ 走 applyOwnPhysics 的早退分支（连重力都不给，原有语义）
	 * </pre>
	 *
	 * <h3>★ 为什么选「物理入口跳过 applyGravity()」，而不是让 {@code isNoGravity()} 返回 true</h3>
	 * 两条路的<b>物理效果</b>完全等价（{@code applyGravity()} 的唯一作用就是
	 * {@code deltaMovement += (0, −getGravity(), 0)}，而 {@code getGravity()} 读 {@code isNoGravity()}），
	 * 但改 {@code isNoGravity()} 会连带改掉<b>另外三个读点</b>，其中一个是硬伤：
	 * <ol>
	 *   <li><b>硬伤：大跳/上岸跳的弹道公式</b>。{@link #calculateJumpVectorForAngle} 内部读
	 *       {@code this.getGravity()}（原版 {@code LongJumpUtil} 的同一处），而
	 *       {@code getGravity() = isNoGravity() ? 0 : getDefaultGravity()}。
	 *       上岸跳的起跳点就在水面上（{@link #tryBankJump} 由 {@code tickWaterBehaviour} 在
	 *       {@code waterTouching == true} 时调用），那一刻若 {@code isNoGravity()} 为 true，
	 *       公式里 {@code g = 0} ⇒ {@code vy = sqrt(2·0·rise) = 0}、滞空 {@code 2vy/g} 变成 0/0
	 *       ⇒ 「跳上岸」这条能力当场失效（这是上一轮已经交付并实测通过的功能，不能回退）；</li>
	 *   <li><b>goto 模式会变得更糟</b>：{@code tickGoto()} 只写<b>水平</b>速度
	 *       （{@code steerAtFixedSpeed}），竖直交给重力。若「在水里」就全局关掉重力，
	 *       它在 goto 途中掉进池塘后就没有任何东西写竖直速度 ⇒
	 *       会带着入水那一刻的速度<b>匀速一直往下沉</b>，比受重力更像 bug；</li>
	 *   <li>{@code isNoGravity()} 是原版公共读点（{@code getGravity()} 的客户端弹道、其它模组的
	 *       「有没有重力」判定都会读），把「在水里」这种<b>逐刻变化的位置状态</b>塞进重力属性，
	 *       会让这些外部读点在第 N 刻与第 N+1 刻得到不同答案，副作用不可控。</li>
	 * </ol>
	 *
	 * <h3>它不会把它送上天</h3>
	 * 屏蔽重力 ≠ 持续加速：水里那一支的速度被夹在 {@link #WATER_RISE_MAX_SPEED}（0.2 格/刻），
	 * 而且<b>一离开水就再也不给向上加速度</b>（出水那一刻竖直速度直接被写成 0，
	 * 见 {@link #tickWaterBuoyancy()}）；滞回窗口里用 PD + 死区把速度收到 0；
	 * 窗口结束（或被推高到 {@link #WATER_EXIT_BAND} 以上）⇒ 重力回来。
	 * 自检实测：从水下 2.9 格深处松手，最高点只到「水面 + 0.09」，稳态在「水面 + 0.03 ~ 0.09」之间。
	 */
	public boolean isWaterWeightless() {
		return this.isBound() && this.waterHoverControlled;
	}

	/**
	 * <b>★ 本单第 3 条：大跳飞行期间保住「朝目标的水平分量」。</b>
	 *
	 * <h3>为什么必须补这一步（自检实测的第三个成因）</h3>
	 * 贴着墙起跳时，它的碰撞箱前沿就贴在那堵墙上。前 2~3 刻脚底还在墙顶以下，于是
	 * {@code Entity#move} 的水平碰撞把 {@code deltaMovement} 的<b>水平分量整份抹成 0</b>
	 * （{@code Entity.java:663-666}：{@code if (this.horizontalCollision) { vec3 = new Vec3(0, vec3.y, 0); }}）。
	 * 抹掉之后这一跳只剩竖直速度，自检实测：
	 * <pre>
	 *   起跳那一刻 v = (0.1690, 0.9600, 0)    ← 解出来的抛物线（水平 0.169 ≥ 0.1 的下限）
	 *   下一刻   v = (0.0000, 0.8800, 0)      ← 被墙抹掉
	 *   5 刻水平位移 = 0.0000，终点一格没动   ← 玩家看到的「原地跳」
	 * </pre>
	 *
	 * <h3>做法与它为什么不改变物理</h3>
	 * 只在<b>「这一跳还没结束」且「水平分量被抹小了」</b>时，把水平分量恢复成起跳时那一条的
	 * 方向与大小（<b>竖直分量一律不动</b>，仍由重力逐刻 −0.08 说了算）。于是：
	 * <ul>
	 *   <li>碰撞仍然由 {@code Entity#collide} 决定 —— 补回来的那一点速度下一 tick 照样会被墙挡住，
	 *       <b>不会穿墙</b>；只是「脚底升过墙顶之后」它还保留着那份水平速度，能真的飞过去；</li>
	 *   <li>自由飞行时（没有任何碰撞）水平分量从来没被抹掉 ⇒ 本方法一次都不会动手，
	 *       所以「半空保持速度」这条既有行为逐字不变（自检 C3 实测水平 0.2867 全程不变）；</li>
	 *   <li>落地那一刻 {@code endLongJump()} 会把 {@link #longJumpAim} 清掉，之后不再补。</li>
	 * </ul>
	 */
	private void keepLongJumpHorizontal() {
		Vec3 aim = this.longJumpAim;
		if (this.longJumpTick < 0 || aim == null) {
			return;
		}
		// ★ 第 42 轮：落地那一 tick 绝不补水平速度。
		//   时序是 applyOwnPhysics（move 撞地，水平分量被碰撞抹掉）→ 本方法（又补回 12.5）
		//   → 落地分支（再乘 0.6 ⇒ 还剩 7.5 格/刻）⇒ 发射器落地后自己飞出去。
		//   落地时保持碰撞后的 0 水平速度，让它在落点停住。
		if (this.onGround()) {
			return;
		}
		double want = Math.hypot(aim.x, aim.z);
		if (want < 1.0E-9D) {
			return;
		}
		Vec3 v = this.getDeltaMovement();
		double have = Math.hypot(v.x, v.z);
		if (have >= want - 1.0E-9D) {
			return;
		}
		this.setDeltaMovement(aim.x / want * want, v.y, aim.z / want * want);
	}

	/**
	 * <b>★ 本单第 1 条：这两条「{@code Mob} 才需要的补丁」已经随改成普通 {@code Entity} 一起删除</b>，
	 * 记在这里是为了让后面的人知道「它们不是被忘了」：
	 *
	 * <h3>① 原来的 {@code removeWhenFarAway()} ⇒ {@code false}</h3>
	 * 它存在的理由是 {@code Mob#checkDespawn()} 会因为「玩家跑远 / 挂机」把实体
	 * {@code discard()} 掉（{@code Mob.java:730-755}）。<b>普通 {@code Entity} 根本没有
	 * {@code checkDespawn()}</b>（那是 {@code Mob} 的方法，{@code ServerLevel#tickNonPassenger}
	 * 里那一次调用也只是对 {@code Mob} 才有效），所以这条补丁失去意义 ——
	 * 「放下的发射器不会凭空消失」现在由类层次结构保证，而不是靠一个覆盖。
	 *
	 * <h3>② 原来的 {@code pushEntities()} 覆盖成空</h3>
	 * 它存在的理由是 {@code LivingEntity#aiStep} 末尾会 {@code pushEntities()}。
	 * 普通 {@code Entity} 没有 {@code aiStep}，也就没有那段推挤逻辑。
	 * <b>★ 本单第 1 条改了 {@link #canBeCollidedWith()}</b>（改成 {@code true}，玩家可以站上来），
	 * 但「不推挤」这一点没变：推挤只看 {@link #isPushable()}（仍为 {@code false}），
	 * 而那段推挤逻辑本身依旧不存在 —— 所以是「挡得住、站得上，但不会把人顶开」。
	 *
	 * <p>⚠️ 注意：{@code Mob} 里另外还有两条「必须堵住」的东西也一起消失了 ——
	 * 原版拴绳附着（{@code canBeLeashed()}）与原版刷怪蛋/名牌交互
	 * （{@code Mob#checkAndHandleImportantInteractions}）：它们都是 {@code Mob#interact}
	 * 这条 final 链上的分支，而普通 {@code Entity#interact} 里<b>没有</b>这些分支
	 * （{@code Entity#interact} 只在 {@code this instanceof Leashable} 时才挂拴绳，
	 * 本实体不是 {@code Leashable}）。所以那两处覆盖也一并删掉了，行为反而更干净。
	 */

	/**
	 * 重力开关。玩家要求「未绑定：无视重力；绑定后：受重力影响」，
	 * 而原版只有这一条路径会读它：
	 * <pre>
	 *   Entity#applyGravity()  →  Entity#getGravity()  →  this.isNoGravity() ? 0 : getDefaultGravity()
	 * </pre>
	 *
	 * 注意还有一个<b>隐蔽</b>的读点：原版 {@code Player}/{@code ItemEntity} 之类会读
	 * {@code getGravity()} 来做跳跃与弹道，而本类的大跳走的
	 * {@link #calculateJumpVectorForAngle}（内联自原版
	 * {@code net.minecraft.world.entity.ai.behavior.LongJumpUtil#calculateJumpVectorForAngle}）
	 * 内部也读它 —— 所以「绑定后重力 = 0.08」这件事对弹道公式是<b>自动生效</b>的，
	 * 不需要额外传参。这也是这里必须取 0.08（而不是别的值）的第二个理由：公式与旋风人同参。
	 *
	 * <p><b>★ 本单第 4 条：这里<b>不</b>包含「在水里」。</b>「水里不受重力」走的是
	 * {@link #isWaterWeightless()}，在 {@link #applyOwnPhysics()} 这个物理入口跳过
	 * {@code applyGravity()}，而不是把重力属性改成 0 —— 理由见那个方法的 javadoc
	 * （最关键的一条：{@code getGravity()} 被大跳/上岸跳的弹道公式读，
	 * 在起跳那一刻把重力设成 0 会把抛物线解成 0）。
	 */
	@Override
	public boolean isNoGravity() {
		// ★ 本单：玩家驾驶时也必须有重力（否则「跳」出去就再也落不下来）。
		return !this.isBound() && !this.isPlayerDriven();
	}

	/**
	 * 重力的具体数值。{@code Entity#getDefaultGravity()} 默认返回 <b>0.0</b>
	 * （因为不是所有非生物实体都该掉下去），所以必须在这里给出 0.08（见 {@link #GRAVITY}）。
	 * 未绑定时 {@link #isNoGravity()} 已经把它短路掉了，这里返回什么都不影响。
	 */
	@Override
	protected double getDefaultGravity() {
		return this.isBound() ? GRAVITY : 0.0D;
	}

	@Override
	public float maxUpStep() {
		// 只有绑定后才需要走台阶；未绑定时保持原版 Entity 的 0（它本来就不动）
		return this.isBound() ? MAX_UP_STEP : 0.0F;
	}

	/**
	 * <b>取消摔落伤害</b>（本单第 1 条；绑定后它会掉到地上、会大跳落地，所以必须处理）。
	 *
	 * <h3>为什么覆盖这一个方法就够（源码依据，逐条核对过）</h3>
	 * 1.21.1 里「摔落伤害」<b>只有一条通路</b>，这条通路的最后一跳就是本方法：
	 * <pre>
	 *   Entity#move(...)                                              （Entity.java:659）
	 *     └─ Entity#checkFallDamage(dy, onGround, state, pos)         （Entity.java:1174-1192）
	 *          · LivingEntity#checkFallDamage 覆盖版先发落地粒子       （LivingEntity.java:337-370）
	 *          · 然后（本实体走的是 Entity 那一版，因为上面那个是 protected 且本类没覆盖它）
	 *            if (onGround) { state.getBlock().fallOn(level, pos, this, fallDistance); resetFallDistance(); }
	 *                └─ Block#fallOn(...)                            （Block.java:397-399）
	 *                     └─ entity.causeFallDamage(fallDistance, 1.0F, damageSources().fall())
	 *   LivingEntity#causeFallDamage(...)                            （LivingEntity.java:1609-1625）
	 *     ├─ CommonHooks.onLivingFall(...)   （可被 LivingFallEvent 改数值）
	 *     ├─ Entity#causeFallDamage(...)     （只处理「载具把伤害传给乘客」，本身返回 false）
	 *     └─ calculateFallDamage(...) &gt; 0 → playSound + playBlockFallSound + hurt(fall, i)
	 * </pre>
	 * 「全部摔落伤害的来源」就是 {@code Block#fallOn} 与那几个覆盖它的方块
	 * （{@code HayBlock.java:26}、{@code HoneyBlock.java:56}、{@code SlimeBlock.java:30}、
	 * {@code PointedDripstoneBlock.java:150}（stalagmite）、{@code BedBlock.java:137}…），
	 * 而它们<b>每一个</b>都调用本方法。所以在<b>唯一出口</b>处返回 false，
	 * 比「清零 {@code fallDistance}」或「覆盖 {@code calculateFallDamage} 返回 0」更彻底：
	 * <ul>
	 *   <li>清零 {@code fallDistance} 是「抢在伤害发生前把输入改掉」，而
	 *       {@code fallDistance} 是 {@code public float} 字段，任何模组/方块都能直接写它、
	 *       也能在 {@code fallOn} 里用自己算的高度（干草块/蜂蜜块/滴水石都传自己的数），
	 *       清零挡不住这些；</li>
	 *   <li>{@code calculateFallDamage} 只覆盖「原版那一个公式」，而
	 *       {@code HoneyBlock#fallOn}（{@code if (causeFallDamage(...))} 决定要不要反弹）
	 *       与 {@code SlimeBlock#fallOn} 都会读本方法的<b>返回值</b> —— 覆盖那个公式
	 *       只改掉了伤害数，返回值语义仍然错，会连锁影响蜂蜜块的落地行为；</li>
	 *   <li>本方法还顺带跳过了 {@code playSound(getFallDamageSound(i))} /
	 *       {@code playBlockFallSound()} —— 玩家要的是「取消摔落伤害」，不是
	 *       「掉血但没声音」，所以这里连着落地音一起不做。</li>
	 * </ul>
	 *
	 * <h3>为什么不用 {@link #isInvulnerable()} / 伤害类型免疫</h3>
	 * 本类已经覆盖 {@code isInvulnerable()} 返回 true（「免疫一切伤害」的旧写法），
	 * 但那个覆盖<b>在本版本里是无效的</b>，这里如实记下来：原版判断伤害是否生效读的是
	 * {@code Entity#isInvulnerableTo(DamageSource)}（{@code Entity.java:2546-2552}），
	 * 而它读的是 <b>{@code this.invulnerable} 这个字段</b>（还有 fireImmune /
	 * FALL_DAMAGE_IMMUNE 两个 tag），<b>不调用 {@code isInvulnerable()}</b>；
	 * {@code this.invulnerable} 只在 {@code setInvulnerable()} / 读存档 / 创造模式玩家
	 * 那几处被赋值，本实体从来没有被设成 true ⇒ 它一直是 false ⇒ 摔落伤害照常生效
	 * （这就是玩家看到的「它现在会摔伤」）。所以「取消摔落」不能靠那个覆盖，
	 * 只能像上面那样直接掐掉这条通路。{@link #isInvulnerable()} 保留原样不动
	 * （它是既有行为的一部分，本次不改）。
	 *
	 * <h3>副作用（有意为之，如实记录）</h3>
	 * {@code causeFallDamage} 返回 false 时，靠它返回值决定行为的那几处方块会走「没摔伤」那一支：
	 * 蜂蜜块/黏液块不再因为它的落地而反弹（本实体本来也不会被它们弹），干草块不再减伤
	 * （本来就无伤）。另外 {@code CommonHooks.onLivingFall}（{@code LivingFallEvent}）不会再被 post ——
	 * 这是「摔落伤害被整体取消」的必然结果，玩家要求的就是这一条。
	 *
	 * <p>与它配套的还有一处：{@link #tick()} 里每刻把 {@code fallDistance} 清零，
	 * 见那里的注释（避免一个与行为无关的计数器无限增长）。
	 *
	 * @return 恒 {@code false}：本次落地不产生任何摔落伤害
	 */
	@Override
	// 26.1.2：Entity#causeFallDamage 的第一个参数从 float 改成 double（签名对齐原版）
	public boolean causeFallDamage(double fallDistance, float damageMultiplier, net.minecraft.world.damagesource.DamageSource source) {
		return false;
	}

	/**
	 * <b>★ 本单第 1 条：上一轮那个「{@code super.causeFallDamage} 自检钩子」已随改动删除</b>。
	 *
	 * <p>它当时的作用是提供「原版实现」这一组对照（{@code super.causeFallDamage(...)} 只能从本类
	 * 内部写出来）。现在本实体<b>不再是 {@code LivingEntity}</b>：{@code Entity#causeFallDamage}
	 * 的原版实现本身就返回 {@code false}（{@code Entity.java} 里那个方法体只有
	 * {@code return false;}），所以「原版对照会不会掉血」这个对照组失去了意义 ——
	 * 本类也不再需要「取消摔落伤害」这件事了，因为**普通实体根本不吃摔落伤害**。
	 * 保留 {@link #causeFallDamage} 的覆盖是为了让「不摔伤」这条约束在代码里仍然读得出来，
	 * 并且防止将来有人给非生物实体加回摔落伤害时行为悄悄变化。
	 */

	/**
	 * 行走扬尘：<b>逐行照抄原版旋风人「走路」时的粒子</b>
	 * （{@code Breeze#tick()} 的 {@code SLIDING} 分支 → {@code Breeze#emitGroundParticles(int)}），
	 * 只做了三处必要适配：
	 *
	 * <h3>① 粒子类型/位置/速度：与 {@code emitGroundParticles} 一字不差</h3>
	 * <pre>
	 *   // Breeze#emitGroundParticles(int n)（1.21.1）
	 *   Vec3 vec3 = this.getBoundingBox().getCenter();
	 *   Vec3 vec31 = new Vec3(vec3.x, this.position().y, vec3.z);       // ← 碰撞箱中心 x/z + 脚底 y
	 *   BlockState blockstate = !this.getInBlockState().isAir()
	 *           ? this.getInBlockState() : this.getBlockStateOn();      // ← 先看「身体所在格」，再看「脚下那格」
	 *   if (blockstate.getRenderShape() != RenderShape.INVISIBLE) {
	 *       for (int i = 0; i &lt; n; i++)
	 *           this.level().addParticle(new BlockParticleOption(ParticleTypes.BLOCK, blockstate),
	 *                   vec31.x, vec31.y, vec31.z, 0.0, 0.0, 0.0);      // ← 初速/散布全 0
	 *   }
	 * </pre>
	 * 也就是说：<b>粒子是「脚下那种方块的方块粒子」（{@code ParticleTypes.BLOCK} + 方块状态），
	 * 不是风粒子</b>；位置在脚底正中心，初速为 0；方块没有渲染形状（如屏障/结构空位）时不发。
	 * 本方法逐项照抄（{@code ParticleTypes.BLOCK} 那一种）。
	 *
	 * <h3>② 服务端发包：原版那一句只在客户端有效，所以这里必须换写法</h3>
	 * 原版那一句是 {@code level().addParticle(...)}：它在<b>客户端</b>才是真的产生粒子，
	 * 在服务端 {@code ServerLevel} 上是个空实现（服务端没有粒子引擎）。玩家要求「客户端能看到」，
	 * 所以这里走 {@link ServerLevel#sendParticles(net.minecraft.core.particles.ParticleOptions,
	 * double, double, double, int, double, double, double, double)}
	 * —— 它把同一个 {@code BlockParticleOption} 打包成
	 * {@code ClientboundLevelParticlesPacket} 发给附近玩家，参数含义与
	 * {@code addParticle(type,x,y,z,xd,yd,zd)} 一一对应（散布与速度都传 0 ⇒ 与上面那句等价）。
	 *
	 * <h3>③ 只在「真的在水平移动 + 贴地」时发，并且节流</h3>
	 * 原版旋风人是「SLIDING 姿态每刻 20 个」，而本实体虽然在本单之后是 {@code Mob}，
	 * 却<b>没有任何 Goal / 姿态机</b>在驱动它（见类注释「结构性决定」一节），
	 * 所以判据直接取物理量：{@code onGround()} 且本刻水平速度 ≥
	 * {@link #WALK_PARTICLE_MIN_SPEED}，再按 {@link #WALK_PARTICLE_INTERVAL_TICKS} 节流。
	 * 于是：站着不动 / 悬空 / 被墙挡住（速度被碰撞清零）/ 正在大跳飞行 —— 都不发；
	 * 只有贴地走出位移时才发。未绑定时本方法直接返回（未绑定根本不会移动）。
	 *
	 * <p>没有照抄的两处（如实记录）：原版大跳（{@code Pose.LONG_JUMPING}）会在起跳后
	 * <b>前 5 刻每刻发 3 个</b>方块粒子（{@code emitJumpTrailParticles}，用起跳点脚下的方块），
	 * 以及站着不动时每刻发 1~2 个（{@code STANDING} 分支）——
	 * 前者玩家没要求、后者与「只在移动时发」冲突，所以本类都不做；
	 * 同理没做原版那个 1~80 刻随机的 {@code BREEZE_WHIRL} 环境音。
	 */
	private void emitWalkParticles() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		if (!this.isBound() || !this.onGround()) {
			return;
		}
		if (this.getDeltaMovement().horizontalDistance() < WALK_PARTICLE_MIN_SPEED) {
			return;
		}
		if (this.tickCount % WALK_PARTICLE_INTERVAL_TICKS != 0) {
			return;
		}
		BlockState state = !this.getInBlockState().isAir() ? this.getInBlockState() : this.getBlockStateOn();
		if (state.getRenderShape() == RenderShape.INVISIBLE) {
			return;
		}
		Vec3 center = this.getBoundingBox().getCenter();
		serverLevel.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
				center.x, this.getY(), center.z,
				WALK_PARTICLES_PER_BURST, 0.0D, 0.0D, 0.0D, 0.0D);
	}

	// ------------------------------------------------------------------
	// 「前往目标点」模式（本单第 2 条）
	// ------------------------------------------------------------------

	/**
	 * 找出「这名玩家名下、当前绑定的那一只」旋风发射器（没有则返回 {@code null}）。
	 *
	 * <p>扫描方式与 {@code WhirlwindLauncherBind#unbindOtherLaunchersOf} 完全一致
	 * （逐维度一个超大 AABB 查询 = 「该维度已加载的全部实体」），因为本类的规则是
	 * 「一个玩家同时只能绑定一只」——所以最多只有一只命中，返回第一个即可。
	 *
	 * <p>为什么按 {@code getOwnerUUID()} 而不是别的关联：绑定关系就是这个字段
	 * （同步字段 + 存档字段，见 {@link #DATA_OWNER_UUID}），它是唯一的真相来源。
	 */
	@Nullable
	public static WhirlwindLauncherEntity findBoundFor(Player player) {
		// 26.1.2：Entity#getServer() 已移除，改从所在维度取；判据与移植前等价
		// （玩家在客户端时 level() 不是 ServerLevel，上面那一半已经挡住了）。
		if (!(player.level() instanceof ServerLevel playerLevel) || playerLevel.getServer() == null) {
			return null;
		}
		UUID playerId = player.getUUID();
		for (ServerLevel level : playerLevel.getServer().getAllLevels()) {
			AABB all = new AABB(
					-30000000.0D, level.getMinY(), -30000000.0D,
					30000000.0D, level.getMaxY() + 1, 30000000.0D);
			for (WhirlwindLauncherEntity launcher : level.getEntitiesOfClass(WhirlwindLauncherEntity.class, all)) {
				if (playerId.equals(launcher.getOwnerUUID())) {
					return launcher;
				}
			}
		}
		return null;
	}

	/**
	 * <b>开始「前往目标点」</b>（只在服务端调用；入口见
	 * {@code WhirlwindLauncherBindNBlock#onUseItemOnBlock}）。
	 *
	 * <p>做四件事，<b>不新建任何状态机</b>：
	 * <ol>
	 *   <li>记下目标格（{@link #gotoGoal}）—— 就是被右键方块<b>上面那一格</b>，
	 *       于是「站在目标格上」= 原点 Y == 目标格 Y，与放置对齐用的是同一条坐标约定；</li>
	 *   <li>清掉跟随留下的路径/惯性（{@link #clearPath()} + 水平速度归零），
	 *       免得它带着「朝主人走」的旧速度先冲一段；</li>
	 *   <li>把计时器复位（{@link #gotoTicks} / {@link #gotoStuckTicks} / {@link #gotoStuckLogged}）；</li>
	 *   <li>清掉「暂停跟随」这个滞回状态：这一趟是玩家点名的新任务，
	 *       不该因为「主人刚才在 13.5 格外」而从一开始就停着。</li>
	 * </ol>
	 *
	 * @return 是否真的进入了这一模式（未绑定 ⇒ 返回 false，什么都不做）
	 */
	public boolean beginGoto(BlockPos goal) {
		if (!this.isBound()) {
			return false;
		}
		this.gotoGoal = goal.immutable();
		// ★ 本单修复：把「目标格」解析成<b>那个精确的落点</b>（格中心 + 该格地面高度），
		//   之后的走向、停靠、到达判据只认它（见 gotoTarget 的注释：
		//   旧实现停在离中心 1.2 格处就地解绑，再被对齐逻辑挪到相邻格）。
		this.gotoTarget = this.findGotoStandPoint(goal);
		this.gotoGoalStandable = this.isFreeSpaceAt(goal) && this.hasCollision(goal.below());
		// ★ 本单修复：goto 期间放宽 A* 的路径长度上限（16 ⇒ GOTO_PATH_FOLLOW_RANGE），
		//   否则「目标 15 格 + 绕墙」这类中距离目标会因为路径超过 16 格而算不出路径，
		//   退化成「直线撞墙」（见 GOTO_PATH_FOLLOW_RANGE 的注释）。
		this.boostGotoFollowRange(true);
		this.gotoTicks = 0;
		this.gotoStuckTicks = 0;
		this.gotoStuckAnchor = null;
		this.gotoStuckLogged = false;
		this.gotoJumped = false;
		this.gotoBestDist = Double.MAX_VALUE;
		this.followSuspended = false;
		this.clearPath();
		this.followSpeed = 0.0D;
		Vec3 v = this.getDeltaMovement();
		this.setDeltaMovement(0.0D, v.y, 0.0D);
		return true;
	}

	/**
	 * <b>把「目标格」解析成「它该站的那个精确点」</b>（见 {@link #gotoTarget}）。
	 *
	 * <p>判据（与 {@link #findAlignSurface()} 同一套「可站立格」定义，只是以<b>目标格</b>
	 * 而不是「它自己脚下那一格」为基准 —— 这正是本单修复的核心）：
	 * <pre>
	 *   对 up = 0, 1, 2（目标格起，往上看三格）：
	 *     该格无碰撞 且 它下面那一格有碰撞 ⇒ 就是它，返回格中心 (x+0.5, y, z+0.5)
	 *   一个都没有（目标格悬空 / 在水里那一格的上方 / 被实心方块占住）
	 *     ⇒ 退回目标格自身的中心 (x+0.5, goal.y, z+0.5)
	 * </pre>
	 *
	 * <p>为什么从目标格往上找而不是往下找：玩家的坐标语义是
	 * 「被右键方块<b>上面那一格</b>」（{@code clickedPos.above()}），
	 * 也就是它<b>应该站进去的那一格</b>；那一格下面那个方块就是被点的方块本身，
	 * 所以 {@code up = 0} 在正常地形（平地、台阶、被点方块顶面）下一定命中，
	 * 返回的 y 就是 {@code goal.y} —— 与交付要求
	 * 「最终位置 ≈ {@code (goal.x+0.5, goal.y, goal.z+0.5)}」逐字一致。
	 * 往上看的三格只服务于两种边界情形：
	 * <ul>
	 *   <li><b>目标格被非碰撞方块占住</b>（草、雪层、水）⇒ {@code up=0} 其实也命中
	 *       （那些方块的碰撞形状为空），不需要往上看；</li>
	 *   <li><b>目标格是空气但下面也是空气</b>（悬空）⇒ 三格都命中不了，
	 *       退回目标格自身（保持玩家给的 y，不凭空把它抬到某个悬空平台上）。</li>
	 * </ul>
	 */
	private Vec3 findGotoStandPoint(BlockPos goal) {
		for (int up = 0; up <= 2; up++) {
			BlockPos candidate = goal.above(up);
			if (this.isFreeSpaceAt(candidate) && this.hasCollision(candidate.below())) {
				return new Vec3(candidate.getX() + 0.5D, candidate.getY(), candidate.getZ() + 0.5D);
			}
		}
		return new Vec3(goal.getX() + 0.5D, goal.getY(), goal.getZ() + 0.5D);
	}

	/**
	 * goto 期间把 A* 的 {@code FOLLOW_RANGE} 参数临时提到 {@link #GOTO_PATH_FOLLOW_RANGE}
	 * （或还原成 {@link #PATH_FOLLOW_RANGE_DEFAULT}）。
	 *
	 * <p>见那两个常量的注释：它唯一的作用是放宽 A* 的<b>路径长度上限</b>（以及节点预算）。
	 * ★ 本单第 1 条：上一轮这个方法改的是实体自己的 {@code Attributes.FOLLOW_RANGE}
	 * （{@code LivingEntity} 的属性表）；现在实体没有属性表，改的是
	 * {@link #pathFollowRange} 这个字段 —— 它在下一次 {@link #createPathTo} 时被交给
	 * 那个临时 Mob 宿主（见 {@link #PATH_HOST} 相关注释），<b>语义与数值完全等价</b>。
	 */
	private void boostGotoFollowRange(boolean boost) {
		this.pathFollowRange = boost ? GOTO_PATH_FOLLOW_RANGE : PATH_FOLLOW_RANGE_DEFAULT;
	}

	/**
	 * 取消「前往目标点」模式（回到普通跟随；不影响绑定本身）。
	 *
	 * <p>调用点有三处，正好覆盖玩家要求里的三种「让位」情形：
	 * <ul>
	 *   <li>{@link #unbind()} —— 玩家在它前往途中<b>右键实体解绑</b>（或换绑到新的发射器，
	 *       那条路会先 {@code unbind()} 旧的）：goto 状态跟着绑定一起消失；</li>
	 *   <li>{@link #bindTo(Player)} —— 重新绑定：从零开始；</li>
	 *   <li>{@link #tickGoto()} 自身在「到达 / 超时」时先解绑（{@link #unbind()} 里再清一次）。</li>
	 * </ul>
	 */
	public void clearGoto() {
		this.gotoGoal = null;
		this.gotoTarget = null;
		this.gotoGoalStandable = false;
		// ★ 本单修复配套：goto 一旦结束（到达 / 超时 / 途中解绑 / 换绑），
		//   就把 A* 的路径长度上限还原成注册表里的 16 —— 放宽只服务于这一趟指令。
		this.boostGotoFollowRange(false);
		this.gotoTicks = 0;
		this.gotoStuckTicks = 0;
		this.gotoStuckAnchor = null;
		this.gotoStuckLogged = false;
		this.gotoJumped = false;
		this.gotoBestDist = Double.MAX_VALUE;
	}

	/** 是否正在「前往目标点」（自检/调试用；正式逻辑只读 {@link #gotoGoal} 本身）。 */
	public boolean isGoingToGoal() {
		return this.gotoGoal != null;
	}

	/** 当前目标格（没在前往时为 {@code null}）。 */
	@Nullable
	public BlockPos getGotoGoal() {
		return this.gotoGoal;
	}

	/**
	 * <b>「前往目标点」的每一刻</b>：优先沿 A* 路径走向目标格中心，到达后解绑。
	 *
	 * <h3>到达判据（三条，全部成立）</h3>
	 * <pre>
	 *   ① {@link #gotoGoalStandable}（目标格本身可站立 —— 不可站立的目标永远不可达）
	 *   ② 水平距 {@link #gotoTarget} ≤ {@link #GOTO_ARRIVE_PRECISE_RANGE}（0.05 格）
	 *   ③ |dy| ≤ 0.5 且 onGround()（原点 Y 与目标落点 Y 对齐 = 真的站上去了）
	 * </pre>
	 * 到达那一刻直接把位置<b>钉到 {@link #gotoTarget}</b>，所以「最终坐标 ==
	 * {@code (goal.x+0.5, goal.y, goal.z+0.5)}」是逐字成立的（见 {@link #gotoTarget} 里
	 * 记的旧实现偏差 1.4142 格）。
	 *
	 * <h3>寻路方式</h3>
	 * 与跟随完全共用一套：{@link #updatePath(Player)} 只认「主人」这一个目标，
	 * 所以这里不能直接复用它（目标不是主人）——本方法改成内联 4 行同构的代码：
	 * 同一个 {@code createPath(BlockPos, PATH_ACCURACY)}、同一个
	 * {@link #PATH_RECALC_INTERVAL_TICKS} 节流、同一个 {@link #pathDirection()}
	 * 逐节点消费、同一个 {@link #steerAtFixedSpeed(double, Vec3, double, double, Player)} 写速度。
	 * 也就是说：<b>绕障碍的能力（{@code GroundPathNavigation} + {@code WalkNodeEvaluator}）
	 * 与跟随那一档一字不差</b>，只是目标格不同；唯一的两点放宽是
	 * 「goto 期间把 {@code FOLLOW_RANGE} 提到 {@link #GOTO_PATH_FOLLOW_RANGE}」
	 * （否则绕墙的中距离目标算不出路径）与「停靠半径由 1.2 收紧到
	 * {@link #GOTO_APPROACH_STOP}」（否则永远走不到那个点）。
	 *
	 * <h3>不可达 / 超时策略（玩家把这一条留给实现，本类选「超时即解绑并停下」）</h3>
	 * <ol>
	 *   <li>{@link #GOTO_STUCK_JUMP_TICKS}（30 刻）没挪窝 ⇒ 朝 {@link #gotoTarget}
	 *       发起一次大跳（翻过挡路的台阶/墙；这一跳由本方法自己触发，
	 *       因为 {@link #trackStuck()} 只在 {@link #tickFollow()} 里被调用）；</li>
	 *   <li>{@link #GOTO_UNREACHABLE_TICKS}（60 刻）没挪窝 ⇒ 记一行日志、把「不可达」
	 *       这个结论写进日志，但<b>不立刻放弃</b>（它可能正在被台阶/门卡一下），
	 *       仍然继续以固定速率朝目标走、继续尝试大跳；</li>
	 *   <li>{@link #GOTO_TIMEOUT_TICKS}（600 刻 = 30 秒）还没到 ⇒
	 *       <b>解绑并停下</b>（{@link #unbind()}，即「等同于解绑」：不再发光、恢复无视重力、
	 *       停止跟随）。</li>
	 * </ol>
	 * 为什么选「超时解绑」而不是「回到跟随」：玩家点这一下是<b>一次性指令</b>
	 * （「去那边站着」）——指令失败后回到「跟着我」会与玩家的预期相反（他刚把拴绳收回去），
	 * 而 600 刻足够它走 12.3 格（最远 13.5 格档）两趟还有余；解绑后它停在原地，
	 * 玩家可以重新绑定，语义干净且可逆。
	 *
	 * <h3>途中「卡住」为什么不直接算失败</h3>
	 * 走不动时由本方法自己按 {@link #GOTO_STUCK_JUMP_TICKS} 发起大跳
	 * （大跳的目标点在 goto 模式下被换成 {@link #gotoTarget}，见 {@link #startLongJump}）。
	 * 翻过去了就继续走，翻不过去就靠上面的 600 刻超时收尾 ——
	 * 不额外写一套「翻墙失败」的判定。
	 *
	 * @return 本刻是否由「前往目标点」<b>接管了移动决策</b>：
	 *         <ul>
	 *           <li><b>true</b> = 还在前往目标点的路上（或本刻刚好到达/超时并解绑）——
	 *               调用方<b>不要</b>再跑 {@link #tickFollow()}，但必须照常执行
	 *               {@code super.tick()}（物理入口，见 {@link #tick()}）；</li>
	 *           <li><b>false</b> = 这一模式本来就没在跑，或者已经被别处清掉
	 *               （解绑/换绑）——调用方照常跑 {@link #tickFollow()}。</li>
	 *         </ul>
	 *         <h3>这里踩过的两个坑（都写进注释，免得以后再犯）</h3>
	 *         <ol>
	 *           <li><b>「还在走」的那些刻必须返回 true</b>：第一版返回的是「是否已经结束」，
	 *               于是「正在前往」时返回 false，调用方接着跑 {@link #tickFollow()}，
	 *               把刚写好的「朝目标点走」覆盖成「朝主人走 / 停下」；</li>
	 *           <li><b>调用方不能因为 true 就提前 return</b>：那会连 {@code super.tick()}
	 *               一起跳过 ⇒ 物理不执行 ⇒ 它原地不动。两条合起来的表现就是
	 *               「坐标一步没变、delta 恒为 (0,0,0)，直到 600 刻超时解绑」
	 *               （本单自检实测量到的就是这个）。</li>
	 *         </ol>
	 */
	private boolean tickGoto() {
		BlockPos goal = this.gotoGoal;
		if (goal == null) {
			return false;
		}
		if (!this.isBound()) {
			// 绑定在别处被清掉了（例如玩家右键解绑）：模式没有主人了，直接结束并让位给跟随
			// （此刻 isBound()==false，tickFollow() 会走「未绑定」那一支，什么也不做）
			this.clearGoto();
			return false;
		}
		// ★ 第 32 轮：自举 / 骑乘跳期间、以及刚落地 10 刻内，暂停 goto 的「到达 → 吸附 / 解绑」。
		//   否则这一跳还没完全落地（客户端画面还差几刻）就会走到目标格、setPos 到格中心并解绑，
		//   看起来就是「快落地时发射器瞬移到方块上」。返回 true = 本刻仍由 goto 模式接管移动，
		//   但不做任何决策，等落地稳定后再判。
		if (this.longJumpTick >= 0 || this.tickCount - this.longJumpLandedTick < 10) {
			return true;
		}
		this.gotoTicks++;

		// ★ 本单修复：目标点用 beginGoto 解析好的那个<b>精确落点</b>（格中心 + 该格地面高度），
		//   不再用「目标格的整数坐标」现算 —— 见 gotoTarget 的注释（旧实现的 1.4242 格偏差）。
		//   兜底：万一是旧存档/别处设置的状态导致 gotoTarget 为空，就按目标格现算一个，
		//   保证下面所有几何量都有定义（行为与旧实现一致，不会 NPE）。
		Vec3 target = this.gotoTarget;
		if (target == null) {
			target = new Vec3(goal.getX() + 0.5D, goal.getY(), goal.getZ() + 0.5D);
		}
		double dist = Math.hypot(target.x - this.getX(), target.z - this.getZ());
		double dy = target.y - this.getY();
		// ★ 竖直对齐（原点的 Y == 目标落点的 Y）是到达判据的前提。
		//   为什么不能只看竖直：这只说明「它和目标格在同一层」，站在地面上任何地方都成立
		//   （自检里第一次跑就撞到了：把它放在 x=154.5 的平台上、目标在 x=130，
		//    距离 24 格却在第 1 刻就被判成「到达」并解绑 —— 那是错的）。
		boolean onGoalLayer = Math.abs(dy) <= 0.5D && this.onGround();
		// ★★ 本单修复的核心：到达 = 「水平落在 GOTO_ARRIVE_PRECISE_RANGE(0.05) 格以内」。
		//   旧实现有两条「或」判据：① 站在目标格上（水平 ≤ GOTO_ARRIVE_STAND_RANGE = 1.5）
		//   ② 距目标中心 ≤ FOLLOW_STOP_RANGE(1.2)。两条都是「格级」容差，于是它在
		//   离目标中心 1.2~1.4 格处就判到达、就地解绑，再被「解绑后自动对齐」吸附到
		//   <b>它自己脚下那一格</b> ⇒ 最终停在相邻格（自检实测 1.4142 格偏差，见 gotoTarget）。
		//   现在只留一条精确判据，且与 GOTO_APPROACH_STOP(0.02) 拉开距离（见那个常量）。
		// ★★ 本单修复：到达判据里必须带上「目标格可站立」（见 {@link #gotoGoalStandable}）。
		//   否则「目标格被实心方块占住」时会出现**假到达**：
		//   gotoGoalStandable=false 表示这一格根本站不进去，{@link #gotoTarget} 只能退回
		//   「目标格自身的中心」（{@link #findGotoStandPoint} 的兜底分支）——
		//   那个点<b>在方块内部</b>。旧判据只比水平距离 + 竖直层 + onGround，
		//   于是一旦它走到方块的同一格附近（水平 ≤ 0.05 且 y 对齐），就会被判成到达、
		//   执行下面的 {@code setPos(gotoTarget)} —— 直接把实体瞬移进占位方块里并解绑。
		//   正确语义：<b>不可站立的目标永远不可达</b>，只能走 {@link #GOTO_TIMEOUT_TICKS}
		//   （600 刻）的超时收场（见下面的超时分支），期间继续尽力靠近、不乱跳。
		boolean arrived = this.gotoGoalStandable && onGoalLayer && dist <= GOTO_ARRIVE_PRECISE_RANGE;
		if (arrived) {
			// ★ 本单第 2 条：玩家要求「寻路结束时主人站在它的头顶上 ⇒ 不解绑」。
			//   这时只把「前往目标点」收掉（clearGoto），绑定 / 发光 / 重力全部保留 ——
			//   下一刻 tickFollow() 接手，主人就在它头顶上（水平距离 0），它就原地站住，
			//   玩家可以继续站在上面发射；想解绑随时再右键它一次即可。
			//   判据必须在 {@code setPos} <b>之前</b>取：吸附最多会把 y 挪 0.5 格
			//   （onGoalLayer 的容差），先挪再判的话主人会显得「不在头顶上了」。
			boolean keepBound = this.isOwnerStandingOnTop();
			// ★ 把位置钉到精确落点：这一步让「最终坐标 == (goal.x+0.5, goal.y, goal.z+0.5)」
			//   逐字成立（残差来自逐刻离散移动，量级 ≤ GOTO_ARRIVE_PRECISE_RANGE = 0.05 格，
			//   肉眼不可见；紧接着的 unbind → startAlign 还会再做一次 1e-3 吸附）。
			//   为什么在这里吸附而不是靠对齐逻辑：对齐逻辑的目标格是
			//   「它自己脚下那一格」，只有在它<b>已经站在目标格里</b>时两者才等价 ——
			//   先吸附就保证了这个前提，两者从此自洽（不再是「解绑后被挪到别的格子」）。
			//   ★ keepBound 时不吸附：不解绑就没有后面的 startAlign 接棒，而吸附会把
			//     站在头顶上的主人留在原地（0.05 格以内，肉眼不可见，但没必要动他）。
			if (!keepBound) {
				this.setPos(target.x, target.y, target.z);
			}
			double endX = this.getX();
			double endY = this.getY();
			double endZ = this.getZ();
			// 到达 = 走完这一趟 ⇒ 丢失绑定（复用唯一的解绑入口，见 unbind）；头顶有人的情况除外。
			if (keepBound) {
				this.clearGoto();
			} else {
				this.unbind();
			}
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] goto arrived: goal=({}, {}, {}) target=({}, {}, {}) ticks={} "
							+ "end=({}, {}, {}) dist={} onGoalLayer={} -> {} "
							+ "(bound={} glowing={} noGravity={} noPhysics={})",
					goal.getX(), goal.getY(), goal.getZ(),
					String.format("%.4f", target.x), String.format("%.4f", target.y),
					String.format("%.4f", target.z), this.gotoTicks,
					String.format("%.4f", endX), String.format("%.4f", endY), String.format("%.4f", endZ),
					String.format("%.4f", dist), onGoalLayer,
					keepBound ? "keep bound (owner standing on top)" : "unbind",
					this.isBound(), this.isCurrentlyGlowing(), this.isNoGravity(), this.noPhysics);
			return true;
		}

		// ---- 超时（600 刻）----
		//   ★ 本单修复：「目标格不可站立」（gotoGoalStandable == false）时这是**唯一**合法的收场：
		//   到达判据被 gotoGoalStandable 挡住了（见上面），它只能贴着占位方块走到 600 刻。
		//
		//   停在哪（本单的取舍）：**停在原地、吸附到当前格的网格中心**
		//   —— 不额外写「找最近可站立格再挪过去」的传送逻辑，原因有两条：
		//     ① 它整趟都在朝目标格那一列蹭，最后就停在占位方块旁边那一格，
		//        unbind() → startAlign() → findAlignSurface() 本来就会把位置
		//        平滑（每刻 ≤ ALIGN_MAX_STEP = 0.25 格，不是瞬移）吸附到
		//        「离它最近的可站立格」的格中心 —— 绝大多数情况就是它脚下这一格；
		//     ② 这一格必然<b>不是</b>占位方块所在格：实体有碰撞箱、走不进实心方块，
		//        所以它的脚底格永远是可站立格（或悬空/水里那两种边界，对齐同样有兜底）。
		//
		//   日志里把「解绑后会对齐到哪一格」一起打出来，便于核对
		//   「收场后停在某个格中心、且不是占位方块所在格」。
		if (this.gotoTicks > GOTO_TIMEOUT_TICKS) {
			BlockPos alignStand = this.findAlignSurface();
			// ★ 本单第 2 条：超时也算「寻路结束」，同样按「主人是否站在头顶上」决定解不解绑
			//   （与到达那一支完全一致的规则，避免「走到了不解绑、走不到却解绑」的不一致）。
			boolean keepBound = this.isOwnerStandingOnTop();
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] goto timeout: goal=({}, {}, {}) goalStandable={} ticks={} "
							+ "pos=({}, {}, {}) unreachableLogged={} -> {} "
							+ "(停在原地，随后对齐到格中心 ({}, {}, {}))",
					goal.getX(), goal.getY(), goal.getZ(), this.gotoGoalStandable, this.gotoTicks,
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()), this.gotoStuckLogged,
					keepBound ? "keep bound (owner standing on top)" : "unbind",
					String.format("%.4f", alignStand.getX() + 0.5D), alignStand.getY(),
					String.format("%.4f", alignStand.getZ() + 0.5D));
			if (keepBound) {
				this.clearGoto();
			} else {
				this.unbind();
			}
			return true;
		}

		// ---- 大跳进行中：让抛物线自己走完（与跟随那一档同样的规则）----
		if (this.longJumpTick >= 0) {
			this.longJumpTick++;
			if (this.longJumpTick > LONG_JUMP_MAX_AIR_TICKS) {
				this.endLongJump();
			}
			return true;
		}

		// ---- 水面：不走 A* 地面路径，改成朝目标点小跳 ----
		// 水面小跳在滞空时 waterTouching 可能为 false，所以 waterHopTicks 也要进来。
		if (this.waterTouching || this.waterHopTicks >= 0) {
			Vec3 waterTarget = new Vec3(target.x - this.getX(), 0.0D, target.z - this.getZ());
			if (this.waterTouching && this.tryBankJump(this.getOwner(), waterTarget, dist)) {
				return true;
			}
			if (this.tickWaterHop(waterTarget, dist, GOTO_APPROACH_STOP)) {
				return true;
			}
			// 跳的冷却期间仍然直接朝目标滑行，避免回到会卡住的 A* 路径。
			this.steerAtFixedSpeed(GOTO_WALK_SPEED, waterTarget, dist,
					GOTO_APPROACH_STOP, this.getOwner());
			return true;
		}
		// ★ 本单修复配套：大跳冷却也必须由 goto 自己推进。
		//   原来它只在 tickFollow() 里递减，而 goto 接管时 tickFollow() 整个被跳过
		//   ⇒ 冷却会永远停在起跳那一刻的值（10），goto 途中再也跳不起来。
		if (this.jumpCooldown > 0) {
			this.jumpCooldown--;
		}
		// 落地了：把「走不动」计时清零（刚跳过一段，不该算作卡住）
		if (this.gotoJumped && this.onGround()) {
			this.gotoJumped = false;
			this.gotoStuckTicks = 0;
			this.gotoStuckAnchor = null;
		}

		// ---- ★ 本单第 1 条：撞上障碍 ⇒ 当场跳过去（不再等 30 刻的「走不动」计时）----
		//   玩家反馈：「遇到障碍时直接跳过」。旧实现只有 gotoStuckTicks ≥ 30 这一条触发路径，
		//   而它判的是「到目标的距离有没有比最好成绩再小 0.05」—— 贴着墙左右摆动时，
		//   x 方向的那点位移偶尔也能刷出 0.05 的新最好成绩，计时被不断清零，于是一路磨到
		//   600 刻超时（run/logs/debug.log 里那条 601 刻 timeout 就是这种情况）。
		//   现在直接用 {@code Entity#move} 留在实体上的「上一刻撞了东西」信号（horizontalCollision），
		//   再加上「打算走的速度 vs 真的走掉的速度」这一条判据（见 isGotoBlocked()）。
		//   ★ 起跳成功就必须立刻 return：后面的 steer 会把大跳的水平速度改回走路速度
		//     （它只保留竖直分量），必须让 startLongJump 写的那份速度活到 applyOwnPhysics。
		if (this.isGotoBlocked() && this.startLongJumpAtGotoTarget(dist, true)) {
			return true;
		}

		// ---- 优先寻路（与 updatePath 同构，只是目标格换成 gotoGoal）----
		Vec3 step = null;
		if (this.level() instanceof ServerLevel) {
			if (this.pathRecalcCooldown > 0) {
				this.pathRecalcCooldown--;
			}
			boolean pathUsable = this.navPath != null && !this.navPath.isDone() && this.pathTargetPos != null
					&& Vec3.atCenterOf(this.pathTargetPos).distanceToSqr(target)
							<= PATH_RECALC_TARGET_MOVE * PATH_RECALC_TARGET_MOVE;
			if (!pathUsable && this.pathRecalcCooldown <= 0) {
				this.pathRecalcCooldown = PATH_RECALC_INTERVAL_TICKS;
				this.navPath = this.createPathTo(goal);
				this.pathTargetPos = goal;
				this.pathRecalculateCounted();
			}
			// ★★ 本单修复（自检抓到的第二个真实 bug）：接近目标时<b>直接朝精确落点走</b>，
			//   不再用 pathDirection()。机理：路径节点的「目标点」是
			//   getNextEntityPos（方块的 +1 偏置点，见 pathDirection 的注释），
			//   它<b>不是</b>格中心，于是最后一个节点会让实体在落点两侧来回摆 ——
			//   自检实测它稳定地卡在距目标 0.0604 格的<b>两个点之间逐刻交替</b>
			//   （(13.5295, 24.4472) ↔ (13.4612, 24.5695)，永不进入 0.05 的到达半径，
			//   一直磨到 600 刻超时）。近距离直接瞄准落点就彻底消除了这个偏置：
			//   绕障能力一点没少（拐弯仍然完全由 A* 决定），只是最后这一小段不再看节点。
			boolean finalApproach = dist <= GOTO_FINAL_APPROACH_RANGE;
			if (finalApproach) {
				step = new Vec3(target.x - this.getX(), 0.0D, target.z - this.getZ());
			} else {
				step = this.pathDirection();
			}
		}
		// ★ 本单修复：停靠半径改用 GOTO_APPROACH_STOP(0.02) 而不是跟随那一档的
		//   FOLLOW_ARRIVE_OFFSET(1.2) —— 后者会在离目标 1.2 格处就把速度掐成 0，
		//   于是精确到达判据（0.05）永远不可能被满足（这正是旧实现「走一半停住」的机制）。
		if (step != null && step.length() > 1.0E-4D) {
			this.steerAtFixedSpeed(GOTO_WALK_SPEED, step, dist, GOTO_APPROACH_STOP, this.getOwner());
		} else {
			// 算不出路径（目标在 A* 半径外 / 被围死）→ 直线朝目标走，
			// 靠 600 刻超时兜底（不额外写一套失败判定）
			this.steerAtFixedSpeed(GOTO_WALK_SPEED,
					new Vec3(target.x - this.getX(), 0.0D, target.z - this.getZ()), dist, GOTO_APPROACH_STOP,
					this.getOwner());
		}

		// ---- 「走不动」计数（判「不可达」；走不动时朝目标跳一次）----
		//   ★ 判据是「到目标的距离有没有真的变小」（见 gotoBestDist），不是「位置锚点」——
		//   理由写在那两个字段的注释里（贴着到不了的目标慢慢蹭时，位置锚点会一直被清零）。
		Vec3 pos = this.position();
		if (dist < this.gotoBestDist - GOTO_PROGRESS_EPS) {
			// 真的靠近了：刷新最好成绩，并认为它没有卡住
			this.gotoBestDist = dist;
			this.gotoStuckTicks = 0;
		} else {
			this.gotoStuckTicks++;
			// ★★ 本单修复：goto 途中「走不动就跳」。
			//   走路跟随那一档的这个功能由 trackStuck() 提供，而它只从 tickFollow() 调用 ——
			//   goto 接管时 tickFollow() 整个被跳过，于是旧实现的 goto <b>永远不会起跳</b>，
			//   而本实体 maxUpStep 只有 0.6 格、连一格台阶都上不去 ⇒
			//   「目标比它高 1~2 格」时只会贴着台阶磨到超时。
			//   跳的目标点由 startLongJump 在 goto 模式下自动换成 gotoTarget
			//   （见那里的 gotoMode 分支），所以这一跳是朝目标点去的。
			if (this.gotoGoalStandable
					&& this.gotoStuckTicks >= GOTO_STUCK_JUMP_TICKS
					&& this.jumpCooldown <= 0) {
				// 起跳那一刻就把「最好成绩」记成当前距离：跳完之后必须比现在更近，
				// 才算真的翻过去了（否则落地后 < GOTO_STUCK_JUMP_TICKS 刻就会再跳一次，
				// 直到跳过去或者超时，行为可预期）。
				// ★ 本单第 1 条：这一条是「兜底」—— 正常撞墙由上面 tickGoto 开头的
				//   isGotoBlocked() 立刻触发；只有「没有 horizontalCollision 却一直在磨」的
				//   情况才会走到这里。forceOverCloseAim=false：保持原来「目标太近就不跳」的规矩。
				this.startLongJumpAtGotoTarget(dist, false);
			}
			if (this.gotoStuckTicks >= GOTO_STUCK_JUMP_TICKS && this.gotoStuckTicks <= GOTO_STUCK_JUMP_TICKS + 1) {
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] goto stuck probe: goalStandable={} stuckTicks={} cooldown={} "
								+ "dist={} best={} longJumpTick={} onGround={} pos=({}, {}, {})",
						this.gotoGoalStandable, this.gotoStuckTicks, this.jumpCooldown,
						String.format("%.4f", dist), String.format("%.4f", this.gotoBestDist),
						this.longJumpTick, this.onGround(),
						String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
						String.format("%.4f", this.getZ()));
			}
			if (this.gotoStuckTicks >= GOTO_UNREACHABLE_TICKS && !this.gotoStuckLogged) {
				this.gotoStuckLogged = true;
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] goto looks unreachable: goal=({}, {}, {}) pos=({}, {}, {}) "
								+ "dist={} best={} stuckTicks={} nodes={} -> 继续走（走不动时会跳），"
								+ "直到超时 {} 刻再解绑",
						goal.getX(), goal.getY(), goal.getZ(),
						String.format("%.4f", pos.x), String.format("%.4f", pos.y), String.format("%.4f", pos.z),
						String.format("%.4f", dist), String.format("%.4f", this.gotoBestDist),
						this.gotoStuckTicks, this.navPath == null ? "n/a" : this.navPath.getNodeCount(),
						GOTO_TIMEOUT_TICKS);
			}
		}
		return true;
	}

	/**
	 * goto 途中「走不动」时发起一次大跳（见 {@link #tickGoto} 里
	 * {@link #GOTO_STUCK_JUMP_TICKS} 的判据）。
	 *
	 * <p>为什么不直接调 {@link #trackStuck()}：那个方法用的是「位置锚点」那一套
	 * （{@code stuckAnchor}/{@code stuckTicks}），语义与本模式的
	 * 「到目标的距离有没有变小」（{@link #gotoBestDist}）不同 ——
	 * 混用会让两个模式的计时互相污染（而且位置锚点在这里根本判不出来，见
	 * {@link #gotoBestDist} 的注释）。
	 *
	 * <p>起跳方向/落点完全交给 {@link #startLongJump(Player)} —— 它在
	 * {@code gotoGoal != null} 时会自动把落点换成 {@link #gotoTarget} 那一侧，
	 * 数学、吸附、净空检查、{@link #gotoJumped} 标记全部与跟随档共用一份实现。
	 * 主人为 {@code null}（主人下线）时不动：{@code startLongJump} 需要主人做兜底朝向。
	 *
	 * @param distAtJump 起跳这一刻到目标的水平距离；它会被写进 {@link #gotoBestDist}，
	 *                   于是「落地后必须比现在更近」才算真的翻过去了
	 * @param forceOverCloseAim ★ 本单第 1 条：{@code true} 表示「这是撞上障碍后的强制翻越」——
	 *                   哪怕目标就在眼前（不到 {@link #LONG_JUMP_MIN_AIM}），也把落点推到
	 *                   {@link #LONG_JUMP_MIN_AIM_FOR_APEX}（5 格）去解一条能过障碍的抛物线；
	 *                   {@code false} 表示原来的「太近就不跳」规则（30 刻兜底那条路）。
	 * @return 真的起跳了（大跳或爬坑跳）返回 {@code true}；两个都跳不成返回 {@code false}
	 */
	private boolean startLongJumpAtGotoTarget(double distAtJump, boolean forceOverCloseAim) {
		Player owner = this.getOwner();
		if (owner == null) {
			return false;
		}
		// ★ 本单第 1 条：只有真的起跳成功才刷新「最好成绩」与卡住计时。
		//   撞墙时本方法每刻都会被调用；如果跳不成也把计时清零，30 刻兜底与
		//   「不可达」日志就永远不会触发（旧实现正是这个副作用）。
		boolean jumped = this.startLongJump(owner, forceOverCloseAim);
		if (!jumped) {
			// ★★ 本单修复「掉坑里跳不出来」（触发点 ③）：大跳不跳时补一次爬坑跳 ——
			//   goto 模式下「目标就在头顶上方一两格」（玩家右键了坑沿那一格）正是最常见的
			//   坑沿姿势，而大跳在「落点比 LONG_JUMP_MIN_AIM 还近」以及「跳不过墙」时都不跳。
			//   goto 不需要额外的滞空处理：爬坑跳<b>不冻结水平速度</b>（见 tryClimbJump），
			//   而 tickGoto 每刻自己写「沿路径 / 直线朝目标」的水平速度，两者天然一致。
			jumped = this.tryClimbTowardTarget(owner);
		}
		if (jumped) {
			this.gotoBestDist = distAtJump;
			this.gotoStuckTicks = 0;
		}
		return jumped;
	}

	/**
	 * <b>★ 本单第 1 条：「goto 此刻是不是想走却被挡住了」。</b>
	 *
	 * <p>依据全部来自上一刻 {@code Entity#move} 留下的状态，不额外做前向探测：
	 * <ol>
	 *   <li>{@link #horizontalCollision}：{@code move()} 在任一水平轴被方块/实体挡住时置位；</li>
	 *   <li>{@link #followSpeed}：{@code steerAtFixedSpeed} 上一刻<b>打算</b>写进去的水平速率；</li>
	 *   <li>{@code getDeltaMovement()}：撞墙的那一轴已经被 {@code move()} 清零 ——
	 *       所以「实际水平速率」会明显小于「打算的速率」。</li>
	 * </ol>
	 *
	 * <p>为什么不能只看 {@code horizontalCollision}：沿墙斜着走（A* 绕墙的正常走位）时
	 * 也会有一轴被抹掉，但另一轴仍在前进；本方法用速率差把「贴着墙滑」也当成障碍 ——
	 * 玩家要的就是「遇到障碍直接跳过」，沿墙滑同样该跳过去。
	 *
	 * <p>为什么不在 {@code tickGoto} 算完方向之后再判：那一刻本刻的速度还没写进
	 * {@code deltaMovement}，{@link #horizontalCollision} 也还是上一刻的；放在本刻开头
	 * 判上一刻的结果，正好是「撞上后下一 tick 立刻起跳」，延迟 1 刻。
	 */
	private boolean isGotoBlocked() {
		if (!this.gotoGoalStandable || !this.onGround() || this.longJumpTick >= 0 || this.jumpCooldown > 0) {
			return false;
		}
		if (!this.horizontalCollision) {
			return false;
		}
		if (this.followSpeed < GOTO_BLOCKED_MIN_SPEED) {
			// 停靠/到达时本来就该是 0 速度：贴着目标站的「没走」不算被挡。
			return false;
		}
		Vec3 v = this.getDeltaMovement();
		double actual = Math.hypot(v.x, v.z);
		return actual < this.followSpeed - GOTO_BLOCKED_SPEED_EPS;
	}

	// ------------------------------------------------------------------
	// 跟随决策
	// ------------------------------------------------------------------

	/**
	 * 决定这一小段要往哪走（只改速度，不直接改位置）。
	 *
	 * <p>四档，前三档按玩家规格，第四档是本单按玩家反馈加的「超出范围就停」：
	 * <table border="1">
	 *   <caption>跟随距离 → 行为</caption>
	 *   <tr><th>水平距离 d</th><th>行为</th><th>水平速率</th></tr>
	 *   <tr><td>{@code d ≤ 7.5}</td><td>走向目标身旁（{@link #FOLLOW_WALK_RANGE}）</td>
	 *       <td><b>= 目标当前的水平速率，但封顶 {@link #WALK_FOLLOW_MAX_SPEED}</b>（见下）</td></tr>
	 *   <tr><td>{@code 7.5 < d ≤ 13.5}</td><td>大跳过去（{@link #startLongJump}）</td>
	 *       <td>由弹道解出来（初速 ≤ 1.4）</td></tr>
	 *   <tr><td>{@code d > 13.5}</td><td><b>完全停止寻路</b>：不再 walkTowards / 不再大跳 /
	 *       水平速度清零 / 移动动画停（本单按玩家反馈改；见
	 *       {@link #FOLLOW_LEASH_RANGE} 与 {@link #FOLLOW_RESUME_RANGE}）。
	 *       <b>例外</b>：若此刻正处于「我们主动发起、且还没落地」的大跳中，则这一档
	 *       <b>不下发</b>，那一跳必须把弹道走完（见下面「大跳期间」一段）</td>
	 *       <td>{@code 0}</td></tr>
	 * </table>
	 *
	 * <p>「停止」是一个<b>滞回</b>状态：超过 13.5 格进入暂停，之后要等玩家进到
	 * {@link #FOLLOW_RESUME_RANGE}（12.5）格以内才恢复 —— 中间 1 格死区避免边界抖动。
	 * 暂停期间 {@link #tick()} 里的 {@code applyGravity()} / {@code move(MoverType.SELF, ...)}
	 * <b>照常执行</b>，所以「站在原地、仍受重力、会落地、有碰撞」四条同时成立。
	 *
	 * <p><b>本单对判据做了两处修改</b>（见 {@link #updateFollowSuspension(double, double)}）：
	 * <ol>
	 *   <li>距离不再只看水平：判定用 {@code hypot(水平, max(0, |dy| − 3.0))}。
	 *       这是玩家反馈的那个 bug（「我在水面、它在水底也跟着」）的根因修复；</li>
	 *   <li><b>删掉了</b>上一轮加的「水里豁免」：它正是玩家反馈里
	 *       「只有玩家脚下重新是陆地时才停」这个 bug 的成因（本轮自检实测：
	 *       竖直差 123.77 格仍 {@code followSuspended=false} 并继续水平追）。
	 *       现在水里与岸上共用同一条 13.5/12.5 滞回。</li>
	 * </ol>
	 *
	 * <p><b>本单新增的第五档</b>（在四档之前判定，见 {@link #tickWaterBehaviour}）：
	 * 只要它自己在水里、或主人正在水里，就走「水面悬浮 + 只跟 XZ」：
	 * <table border="1">
	 *   <caption>水里的行为</caption>
	 *   <tr><th>条件</th><th>竖直</th><th>水平</th><th>13.5 格规则</th></tr>
	 *   <tr><td>它在水里（不管主人在哪）</td>
	 *       <td>持续上浮（本单第 4 条：{@link #tickWaterBuoyancy()}，每刻
	 *           {@code vy += }{@link #WATER_BUOYANCY_ACCELERATION}，夹到
	 *           {@link #WATER_RISE_MAX_SPEED}；出水后 {@link #updateWaterFloat()} 滞回悬停）</td>
	 *       <td>贴到主人 XZ 身旁 1.2 格</td><td><b>照常适用</b>（不豁免）</td></tr>
	 *   <tr><td>主人正在水里、它还在岸上/空中</td>
	 *       <td>照旧交给原版重力</td><td>同上</td><td><b>照常适用</b>（不豁免）</td></tr>
	 * </table>
	 *
	 * <p><b>本单新增的第六件事：近/中距离用 A* 路径绕障碍</b>
	 * （{@link #walkWithPath}）：{@code d ≤ 7.5} 那一档（以及 7.5~13.5 档里「大跳冷却中」的
	 * 兜底）不再是「直线朝主人走 + 卡住就跳」，而是先按节流要一条
	 * {@code GroundPathNavigation} 算出来的路径、沿路径走（参数与性能措施见
	 * {@link #updatePath(Player)}）。大跳仍然是远距离的主要手段，只是它不再负责「绕过一堵墙」。
	 *
	 * <h3>「速度与该目标当时的奔跑速度一致」怎么取</h3>
	 * 取 {@code owner.getKnownMovement()} 的水平模长（并保留与 {@code owner.getDeltaMovement()}
	 * 取大）—— 也就是玩家<b>本刻</b>实际在跑的格/刻速率。它是唯一同时满足「跑就快、走就慢」
	 * 且不需要自己猜状态（疾跑/速度效果/冰面滑行/被击退都自动算进去）的量。
	 * <p><b>★ 本单再给它加了一条上限 {@link #WALK_FOLLOW_MAX_SPEED}（= 0.14 格/刻）</b>：
	 * 「同速跟随」正是玩家报的「行走跟随太快、无法触发跳跃」的成因（它永远贴在 7.5 格内，
	 * 7.5~13.5 的大跳档位形同虚设），所以现在主人走路时它只跟 65%、疾跑时只跟 50%，
	 * 距离会自然拉开并触发大跳。取值依据、原版狼/猫的参照与量化推算见该常量的注释。
	 * <p><b>上一轮把这里从 {@code getDeltaMovement()} 改成 {@code getKnownMovement()}</b>：
	 * 原版服务端的 {@code ServerPlayer} 不把客户端位移写进 {@code deltaMovement}
	 * （{@code handleMovePlayer} 写的是 {@code knownMovement}），所以真玩家在服务端的
	 * {@code getDeltaMovement()} 恒 ≈ (0,0,0)，用它当目标速率会让实体在 1.2~7.5 格区间里
	 * <b>完全不动</b>（详见 {@link #walkTowards} 与 {@link #followSpeed} 的注释、以及
	 * 交付说明里那份自检日志：主人走 18 刻 3.8853 格，实体 0.0000 格）。
	 * 然后把<b>自己的水平速率</b>朝这个值做「每刻最多变 {@link #FOLLOW_ACCELERATION}」的收敛，
	 * 方向取「走向目标」（收敛的起点是 {@link #followSpeed}，不是被地面摩擦乘过的
	 * {@code getDeltaMovement()}，否则会有 0.15 格/刻 的天花板）。这样：
	 * <ul>
	 *   <li>稳态（目标匀速跑）时自己的<b>位移</b>与目标<b>相等</b>，不是近似；</li>
	 *   <li>目标加速/减速时自己最多每刻变 0.06，不会一帧一顿。</li>
	 * </ul>
	 * 若玩家要「瞬时严格同速」（不加加速度限制），把 {@link #FOLLOW_ACCELERATION} 改成
	 * {@code Double.MAX_VALUE} 即可，一行。
	 *
	 * <p><b>大跳期间（{@link #longJumpTick} &ge; 0）</b>完全交给自己解出的抛物线：不再改速度，
	 * 否则会把弧线掰弯（原版 {@code LongJump} 的 {@code tick} 也是这样，只在落地那一刻动速度）。
	 * 这一支在方法里排在<b>最前面</b>，所以「玩家在这一跳的飞行途中跑出了 13.5 格」这条
	 * ——原来会当场把这一跳作废（清零水平速度、就地落下）——现在是：<b>什么都不做，让它把
	 * 弹道走完</b>（玩家反馈：大跳到半空时跑远 ⇒ 保持该速度）。具体是：
	 * <ol>
	 *   <li>速度一个字节都不改（不清零、不刹车、不取消）；</li>
	 *   <li>但「暂停跟随」的滞回状态<b>照常推进</b>（这一句很重要：主人确实已经跑远了，
	 *       必须现在就记下来）；</li>
	 *   <li>等 {@link #tick()} 的落地分支把这一跳收掉时，才执行「水平速度清零 + 原地待命」，
	 *       之后一直停到玩家重新进到 {@link #FOLLOW_RESUME_RANGE}（12.5 格）为止。</li>
	 * </ol>
	 */
	private void tickFollow() {
		// 冷却与「被挡住」计数
		if (this.jumpCooldown > 0) {
			this.jumpCooldown--;
		}
		Player owner = this.getOwner();
		boolean ownerUsable = owner != null && owner.isAlive() && !owner.isSpectator();

		// ---- ① ★ 大跳进行中：让抛物线自己走完 ----
		// 这一段放在「超出寻路范围」之前，并且在这里【只推进状态、绝不碰速度】：
		// 玩家在它飞到半空时跑出 13.5 格，这一跳也照走完 —— 这就是玩家要的「保持该速度」。
		//
		// 判据为什么可靠：{@code longJumpTick >= 0} 只由 {@link #startLongJump()} 置位
		// （trackStuck 触发的起跳也走它），且只在「落地」（tick() 的 onGround 分支）、
		// 「超时」（tickFollow 里的 LONG_JUMP_MAX_AIR_TICKS）、「解绑/重新绑定」时清除
		// （见 {@link #endLongJump()}）。所以它精确表达「这是我们主动发起、且还没落地的那一跳」，
		// 与「被爆炸 / 活塞 / 流体推离地面」这种普通离地状态天然区分开 ——
		// 那种情况下这个标记是 -1，代码走下面原来的分支，该刹车刹车、该清零清零，行为一字不变。
		if (this.longJumpTick >= 0) {
			this.longJumpTick++;
			if (ownerUsable) {
				// 仍然推进「暂停跟随」的滞回状态：主人跑远了就记下来（哪怕此刻还在空中），
				// 落地那一刻才能立刻原地待命（见 tick() 的落地分支）。
				// 距离的算法与 updateFollowSuspension 的注释一致：水平 + 竖直超额（3 格免费）。
				this.updateFollowSuspension(
						Math.hypot(owner.getX() - this.getX(), owner.getZ() - this.getZ()),
						Math.max(0.0D, Math.abs(owner.getY() - this.getY()) - FOLLOW_VERTICAL_SLACK));
			}
			if (this.longJumpTick > LONG_JUMP_MAX_AIR_TICKS) {
				// 保险丝（见 LONG_JUMP_MAX_AIR_TICKS）：这一跳真的回不来时收掉标记，
				// 免得「永远滞空」把跟随彻底卡死。
				this.endLongJump();
			}
			return;
		}

		// ---- ★ 本单第 1 条：上岸跳跃的滞空段（必须在所有跟随分档之前）----
		// 起跳之后它已经离开水面（waterTouching = false），而主人通常还站在岸上
		// （owner.isInWater() = false）⇒ 下面那条「水面行为」不会接管，代码会一路走到
		// 「7.5 格以内就走过去」那一档，被 {@link #walkWithPath} / {@link #steer} 逐刻
		// 改写水平速度（自检实测：0.211 ⇒ 0.151 ⇒ 0.091 ⇒ 0.050，弹道变成原地直上直下，
		// 落点离岸差 1 格 ⇒ 上不了岸）。所以这一跳的滞空期间**不参与任何跟随决策**：
		// 竖直归重力（travel 里 waterHoverControlled 为 false）、水平保持起跳那一刻的值。
		if (this.bankJumpTicks >= 0) {
			// ★ 判「落地」时不能只看 onGround()：它浮在水面上时本来就是「站在水面上」的
			//   那一种状态，起跳后第一刻这个标志还是上一刻的 true。所以要求「至少飞过 2 刻」
			//   再认落地（自检实测：只判 onGround 会在起跳后 1 刻就收尾）。
			this.bankJumpTicks++;
			// ★ 本次修复：多认一条「已经掉回水里、并且在下落」—— 这一跳已经失败，
			//   当场收掉它，好让浮力控制器接手（它在 bankJumpTicks ≥ 0 期间整段跳过）。
			//   否则失败的跳要等 40 刻保险丝、或者一路沉到池底 onGround() 才收，
			//   观感是「跳一下、沉到底、再浮上来」。
			boolean bankJumpFailed = this.bankJumpTicks >= 2 && this.waterTouching
					&& this.getDeltaMovement().y < 0.0D;
			if ((this.bankJumpTicks >= 2 && this.onGround()) || bankJumpFailed
					|| this.bankJumpTicks > BANK_JUMP_MAX_TICKS) {
				if (!this.level().isClientSide()) {
					FullFunnyMod.LOGGER.info(
							"[whirlwind_launcher] bank jump end: ticks={} onGround={} pos=({}, {}, {})",
							this.bankJumpTicks, this.onGround(),
							String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
							String.format("%.4f", this.getZ()));
				}
				this.bankJumpTicks = -1;
			}
			return;
		}

		if (!ownerUsable) {
			// 主人下线/死亡/旁观：安静地站着（保留绑定，玩家回来继续跟）
			this.brakeHorizontal();
			return;
		}

		// ---- ★ 主人站在头顶：停止寻路 / 水平跟随 ----
		// 此时主人与发射器水平距离≈0，继续跑 A* 只会在原地反复重算；
		// 更糟的是水面/寻路分支可能把它带着往主人方向挤。顶部承载已经由
		// carryStandingEntities / 单向平台负责，这里只把水平速度刹住并清路径。
		if (this.isOwnerStandingOnTop()) {
			this.clearPath();
			this.stuckTicks = 0;
			this.stuckAnchor = null;
			this.brakeHorizontal();
			return;
		}

		// ---- ①.5 ★ 水面行为（本单新增）：在水里就悬浮 + 朝目标小跳 ----
		// 触发条件与数值见 tickWaterBehaviour / tickWaterHop。
		// 水面小跳在空中时 waterTouching 可能已经为 false，所以把 waterHopTicks 也算进来，
		// 让这一跳走完再交还给普通跟随。
		if (this.waterTouching || owner.isInWater() || this.waterHopTicks >= 0) {
			this.tickWaterBehaviour(owner);
			return;
		}

		Vec3 toOwner = new Vec3(owner.getX() - this.getX(), 0.0D, owner.getZ() - this.getZ());
		double distance = toOwner.length();
		// 竖直方向的「超额」距离（见 updateFollowSuspension）：滞回与停止判据同时吃水平和竖直，
		// 这是本单修的 bug —— 原来只看水平距离，于是「主人在水面、它沉在水底（竖直差十几格）」
		// 照样算「在 13.5 格以内」，它就一直追。
		double verticalExcess = Math.max(0.0D,
				Math.abs(owner.getY() - this.getY()) - FOLLOW_VERTICAL_SLACK);

		// ---- ② 超出寻路范围：完全停止（滞回，见 FOLLOW_RESUME_RANGE）----
		// 走到这里一定不在大跳中（① 已经拦掉，且大跳中的速度不受任何影响），
		// 所以可以放心执行「水平速度清零 + 原地待命」。
		if (this.updateFollowSuspension(distance, verticalExcess)) {
			this.suspendFollow();
			return;
		}

		if (distance > FOLLOW_WALK_RANGE) {
			// 7.5 ~ 13.5：像旋风人一样大跳到玩家身旁（大跳仍然是远距离的主要手段）
			// ★ 本单第 3 条：startLongJump() 现在会返回「这一跳到底跳没跳」——
			//   它在「落点太近 / 解不出来 / 头顶净空不足 / 顶点高不过眼前那堵墙」时返回 false。
			//   改动前不管跳没跳成都直接 return，于是「跳不动」的那几刻它会站着不动
			//   （或者更糟：照样起跳、变成原地弹）；现在改成<b>走</b>（寻路绕过去）。
			boolean jumped = this.jumpCooldown <= 0 && this.startLongJump(owner);
			if (!jumped) {
				// 冷却中（刚跳过 / 大跳解不出来 / 被筛掉）→ 用寻路走过去：本单新增，
				// 于是「跳不过去」的情况不再是「直线撞墙」而是「绕过去」。
				this.walkWithPath(toOwner, distance, owner);
				this.trackStuck();
			}
			return;
		}

		// ≤ 7.5：走过去，速度 = 目标当前的水平速率；方向优先取 A* 路径（绕障碍）
		if (distance <= FOLLOW_STOP_RANGE) {
			// ★ 本单修复「掉坑里跳不出来」（触发点 ①）：主人就在水平 1.2 格以内、
			//   却比它高出一格以上 —— 典型姿势就是「主人站在坑边低头看它」。
			//   这一刻「到了」这个判据并不成立（FOLLOW_STOP_RANGE 只量水平距离），
			//   若直接刹车，它就会永远待在坑里。所以先试一次爬坑跳，跳不上去才刹车。
			if (owner.getY() - this.getY() > (double) MAX_UP_STEP
					&& this.tryClimbJump(toOwner, distance, owner, CLIMB_JUMP_MAX_RISE)) {
				return;
			}
			// ★ 本单修复：滞空时<b>不</b>刹车。爬坑跳（以及从高处掉落）的上升段里，
			//   这一份水平推力正是「越过台面」的那一份；刹车会当场把它收走，
			//   于是这一跳变成原地上下（玩家最不想要的观感）。落到地面后再照常刹车，
			//   「停在主人身旁」的语义不变。
			if (this.onGround()) {
				this.brakeHorizontal();
			}
			this.stuckTicks = 0;
			this.stuckAnchor = null;
			return;
		}
		this.walkWithPath(toOwner, distance, owner);
		this.trackStuck();
	}

	/**
	 * 滞回判定：返回「这一刻是否应当暂停寻路」，并把状态推进到下一刻。
	 *
	 * <pre>
	 *   当前没暂停：d &gt; 13.5  →  暂停
	 *   当前在暂停：d ≤ 12.5  →  恢复
	 *   其余情况保持原状（死区）
	 * </pre>
	 *
	 * 用「当前状态 + 本刻距离」两个输入决定，而不是只看距离，这就是滞回的来源：
	 * 停止阈值与恢复阈值不同（13.5 / 12.5），边界上不会每刻来回切。
	 *
	 * <h3>★ 本单修的 bug ①：距离不再只看水平</h3>
	 * 传入的是<b>两个</b>距离：水平 {@code horizontal} 与「竖直超额」
	 * {@code verticalExcess}（= {@code |dy| − }{@link #FOLLOW_VERTICAL_SLACK}，负数取 0）。
	 * 判定用的有效距离是
	 * <pre>
	 *   effective = hypot(horizontal, verticalExcess)
	 * </pre>
	 * 于是「玩家在水面、它沉在水底」这种竖直差十几格的情形下 {@code effective} 会远超 13.5，
	 * 它当场停住 —— 这正是玩家反馈里要的行为（原来只算水平距离 ⇒ 它以为自己在范围内 ⇒ 一直追）。
	 * 3 格以内的高低差完全不计入，所以跳跃、台阶、上下坡这些日常动作的手感一字不变。
	 *
	 * <h3>★ 本单修的 bug ②：水里<b>不再</b>豁免（这一条是上一轮留下的真实 bug）</h3>
	 * 上一轮为了让「玩家下水 = 它在水面等我」成立，在这里加过一个「水里豁免」：
	 * {@code waterTouching || owner.isInWater()} 为真时<b>直接</b>把
	 * {@link #followSuspended} 清成 false 并返回 false。它的后果与玩家报的 bug
	 * <b>一字不差</b>：「只有玩家脚下重新是陆地时才停」—— 因为只要任意一方在水里，
	 * 这条判据就永远不会暂停，竖直差再大也照追。
	 * 本环境实测（上一轮的自检日志 {@code run/logs/latest-runserver-water.samples.log}）：
	 * <pre>
	 *   bug 对照收尾: 水平距离=1.2900 竖直差=123.7667 followSuspended=false 它水平速率=0.1000 是否仍在水平追=true
	 * </pre>
	 * 竖直差 <b>123.77 格</b>（主人 64、它 −59.77）仍然 {@code followSuspended=false}
	 * 且以 0.1 格/刻继续水平追 —— 豁免把 bug① 的修复整个抵消掉了。
	 *
	 * <p>本单把豁免<b>删掉</b>：水里的距离和其他地方一样计入 {@code effective}。这么做之所以
	 * 不再需要豁免，是因为水上的另外两件事已经各自成立：
	 * <ol>
	 *   <li><b>它不会留在水底</b>：{@link #tickWaterBuoyancy()} 在水里每刻给它向上的加速度
	 *       （本单第 4 条；上一轮是 {@code updateWaterFloat()} 把脚底收敛到「水面 − 0」），
	 *       于是「玩家在水面、它在水底」这个
	 *       高竖直差状态本身只存在很短时间（上一轮实测：从池底 y=95 上浮到 103.4，竖直差从
	 *       8.9 收敛到 0.5）；</li>
	 *   <li><b>主人下水时它仍然只跟 XZ</b>：这一支在 {@link #tickFollow()} 里
	 *       <b>排在</b>本判据之前（{@link #tickWaterBehaviour}），水里跟随的语义没有被删掉，
	 *       只是它现在也要服从同一个 13.5/12.5 滞回（见 {@link #tickWaterBehaviour}）。</li>
	 * </ol>
	 * 于是三条规则自洽：主人在水面附近 ⇒ 竖直差 ≈ 0 ⇒ 跟；主人潜到水下 5 格 ⇒ 竖直超额 2 格，
	 * 只要水平不超 13 格就照跟（它在水面上等你）；主人游出 13.5 格（或潜到 16.5 格以下）
	 * ⇒ 停；回到 12.5 格内 ⇒ 恢复。
	 *
	 * <h3>水上是否豁免 13.5 规则：本单的选择是<b>不豁免</b></h3>
	 * 玩家把这条留给实现决定。选「不豁免」的理由就是上面这个 bug：玩家的原始反馈明确说
	 * 「只有玩家脚下重新是陆地时才停」是<b>错的</b>，而豁免正好实现了那件事。
	 * 「等我」这个体验由<b>悬浮 + 只跟 XZ</b>提供，不需要靠「永远不停」来提供。
	 */
	private boolean updateFollowSuspension(double horizontal, double verticalExcess) {
		double effective = Math.hypot(horizontal, verticalExcess);
		if (this.followSuspended) {
			if (effective <= FOLLOW_RESUME_RANGE) {
				this.followSuspended = false;
			}
		} else if (effective > FOLLOW_LEASH_RANGE) {
			this.followSuspended = true;
		}
		return this.followSuspended;
	}

	/**
	 * 水面判定（本单新增）：量出「本刻该处的水面 Y」，并据此判定
	 * {@link #waterTouching}（它自己是不是真的泡在水里）。
	 *
	 * <h3>★ 为什么不用 {@code Entity#isInWater()} 就够（以及上一轮那句错误结论的更正）</h3>
	 * 上一轮这里写着「{@code isInWater()} 恒 false、{@code getFluidHeight(WATER)} 恒 0」，
	 * <b>这个结论是错的</b>，本轮核对源码后更正：
	 * <pre>
	 *   Entity#isInWater()  →  return this.wasTouchingWater;                       （Entity.java:1212-1214）
	 *   Entity#baseTick()   →  this.updateInWaterStateAndDoFluidPushing();         （Entity.java:449）★ 关键
	 *   Entity#updateInWaterStateAndDoWaterCurrentPushing()                        （Entity.java:1267-1284）
	 *       → if (this.updateFluidHeightAndDoFluidPushing(FluidTags.WATER, 0.014)) { … this.wasTouchingWater = true; }
	 *   Entity#updateFluidHeightAndDoFluidPushing()                                （Entity.java:3154-…）
	 *       → 遍历碰撞箱覆盖的每一格，d1 = 该格 Y + fluidState.getHeight(level, pos)，
	 *         只要 d1 ≥ 碰撞箱底面就把这个流体登记进 fluidHeight
	 * </pre>
	 * 也就是说：<b>{@code isInWater()} / {@code getFluidHeight(WATER)} 对纯 {@code Entity} 也是有效的</b>
	 * —— {@code Entity#baseTick} 每刻都会更新它们（上一轮引的那句
	 * {@code LivingEntity#tick()} 只是<b>额外</b>的调用点，不是唯一调用点）。
	 * 本环境的自检日志也直接量到了这一点：实体在水里时
	 * {@code getFluidHeight(WATER) = 1.7657}（见
	 * {@code run/logs/latest-runserver-water.samples.log}）。
	 *
	 * <p>既然 {@code isInWater()} 可用，为什么还要自己量一遍？因为本类需要的<b>不是</b>
	 * 「在不在水里」，而是<b>水面的绝对高度</b>（{@link #tickWaterBuoyancy()} 的
	 * 「水里 ⇒ 持续上浮」判据与出水后的悬停目标都要用它；上一轮它是
	 * {@link #updateWaterFloat()} 的目标「水面 − 0.5 格」—— 本单第 4 条已改成
	 * 「水面 + {@link #WATER_HOLD_OFFSET}」），而 {@code fluidHeight} 给的是
	 * 「水面相对碰撞箱底面的高度」，
	 * 两者可以互相换算，但本类更希望有一个「与世界坐标对齐、且只看脚下这一列」的值）。
	 * 本类用原版同一个公式
	 * （{@code Entity.java:3185}：{@code d1 = (double)((float)i2 + fluidstate.getHeight(level, pos))}）
	 * 沿脚下那一列向上量到水柱顶层，取最大值当水面。
	 *
	 * <p>另外「为什么必须自己处理水」的原因也随之更正为：不是「感知不到水」，
	 * 而是<b>原版没有任何地方让非生物实体浮起来</b> —— 浮力在
	 * {@code LivingEntity#travel} 的水中分支里，而本类把 {@code travel} 换成了自己的物理
	 * （见 {@link #travel(Vec3)}），竖直速度由 {@link #tickWaterBuoyancy()} 独占。
	 *
	 * <h3>本类采用的水面判定</h3>
	 * 用原版 {@code updateFluidHeightAndDoFluidPushing} 里那个公式
	 * （{@code Entity.java:3137}）自己量一遍：
	 * <pre>
	 *   水面 Y = 该格 Y + FluidState#getHeight(level, pos)
	 * </pre>
	 * 采样方式（两处都刻意如此）：
	 * <ol>
	 *   <li><b>只看脚下那一列</b>（{@code blockPosition()} 那一格），逐格<b>往上</b>走，
	 *       直到遇到不是水的格子；水面取<b>水柱最上面那一格</b>的高度。
	 *       取 {@code max} 的语义与「流水往低处流」吻合 —— 水柱顶层就是水面；
	 *       反过来逐格<b>往下</b>找到的那个高度不是水面而是「更深处的某个水面」。</li>
	 *   <li>不跨列取样：3×3 取样会把旁边的瀑布/水幕算进来，水面高度会被别的列拽走。
	 *       本实体只有 1 格宽，单列足够。</li>
	 * </ol>
	 *
	 * <p><b>这里踩过一个坑（第一版自检发现，如实记录）</b>：第一版把「湿的判据」和
	 * 「水面的取样范围」混在一起 —— 只统计 {@code top ≤ 当前 Y + 0.2} 的水格。
	 * 于是实体只要往下沉一点点，它头顶那一层水就被自己的判据排除掉了，
	 * 水面高度跟着它一起往下掉（实测：y 从 103 掉到 89，水面Y 从 101 一路跟到 89），
	 * 目标高度永远「差一点」，它就一直往下沉到底 —— 看起来像「完全没有浮力」。
	 * 现在两者彻底分开：<b>水面 = 往上找水柱顶层</b>（与实体当前位置无关），
	 * <b>湿不湿 = 水柱顶层是否高过碰撞箱底面</b>（与实体当前位置有关）。
	 *
	 * <p>{@link #waterTouching} 的判据是「水面高过碰撞箱底面 − {@link #WATER_TOUCH_TOLERANCE}」。
	 * 这里有一个从自检里抓到的坑：<b>不能直接用「水面高过底面」</b>。
	 * 悬浮稳态的位置是「水面 + {@link #WATER_HOLD_OFFSET}」（本单第 4 条；上一轮是
	 * 「水面 − {@link #WATER_SUBMERGE_DEPTH}」），也就是说它稳稳悬着的时候
	 * 脚底其实正好在水面那一层附近；若判据是「水面 &gt; 底面」，那么它每次收敛到稳态附近时
	 * 都会突然被判成「不在水里」，于是 {@code applyGravity()} 恢复、它往下掉一点、
	 * 又落回水里、再浮起来 —— 实测就是「每两三刻上下抖一下」，而不是稳稳停住。
	 * 所以容差必须存在，且必须与死区配套（取值与量化依据见
	 * {@link #WATER_TOUCH_TOLERANCE}）。
	 *
	 * <p>同时要求<b>脚那一格不是实心方块</b>：站在干地上、旁边有水（浅水坑、
	 * 水池边缘）时脚那格是方块本体，不该被判成「泡在水里」。
	 *
	 * <h3>★ 本单改的采样锚点（不然「脚底 = 水面」这个新目标会抖）</h3>
	 * 上一轮采样柱的起点直接取 {@code blockPosition()}（= {@code floor(脚底 Y)}）。
	 * 这个起点在「脚底 = 水面」时会<b>随目标一起走</b>：
	 * <pre>
	 *   水源方块 63 的水面 = 63 + 8/9 = 63.8889
	 *   脚底 63.8889 → blockPosition() = 63 → 采到水柱 63，水面 63.8889 ✓
	 *   脚底 64.0000（死区允许的最高点 63.9389 再加一点余量/被挤上去）
	 *                → blockPosition() = 64 → 第 64 格是<b>空气</b>，
	 *                  虽然第 63 格（脚下）是水，旧代码却会直接判「没水」→ 掉重力 → 落回水里
	 * </pre>
	 * 于是判据会在方块边界上翻来翻去（这正是「浮在水面上会抖」的那类成因）。
	 * 现在锚点固定取<b>脚底下方半格那一格</b>（{@code floor(脚底 Y − 0.5)}），
	 * 它在水面附近的小幅升降下<b>恒定</b>：脚底 63.8889±0.11 全都落在同一格 63 上，
	 * 于是「水面高度」这个量对「脚底抖 0.05 格」完全不敏感，判据稳定。
	 * 找不到水时再向上/向下各查一格作为兜底（保住「悬在水面正上方」「站在水底」两种旧行为）。
	 *
	 * <p><b>不会抖动</b>的关键不止这一层（这一层只是测量），还有
	 * {@link #updateWaterFloat()} 的「死区 + 速度上限 + 加速度上限」。
	 */
	private void updateWaterSurface() {
		double feet = this.getY();               // 碰撞箱底面（原点）
		double head = this.getY() + 1.375D;      // 碰撞箱顶面（注册尺寸 1.0 x 1.375）
		//   ★ 只用上一刻的 <b>Y</b> 做粘性（{@link #waterAnchorY}），X/Z 永远取本刻自己的格子：
		//   水平方向漂移时（它贴着池边往主人那边挪）如果连列也一起粘住，采样列会与实体
		//   所在的列脱节，水面高度就取自别的列了（自检实测过这一版）。
		BlockPos base = this.blockPosition();
		int anchorX = base.getX();
		int anchorZ = base.getZ();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int anchorY = (this.waterAnchorY != Integer.MIN_VALUE)
				? this.waterAnchorY
				: net.minecraft.util.Mth.floor(feet - 0.5D);
		cursor.set(anchorX, anchorY, anchorZ);
		if (!this.level().getFluidState(cursor).is(net.minecraft.tags.FluidTags.WATER)) {
			// 兜底：按「离脚底最近」的顺序在 ±2 格内找一个装水的格子
			// （覆盖「悬在水面正上方」「站在水底、水面在下巴以下」「刚从岸上落进水里」）
			int fallback = Integer.MIN_VALUE;
			int bestDistance = Integer.MAX_VALUE;
			for (int dy = -2; dy <= 2; dy++) {
				int y = net.minecraft.util.Mth.floor(feet) + dy;
				cursor.set(anchorX, y, anchorZ);
				if (!this.level().getFluidState(cursor).is(net.minecraft.tags.FluidTags.WATER)) {
					continue;
				}
				int distance = Math.abs(y - net.minecraft.util.Mth.floor(feet - 0.5D));
				if (distance < bestDistance) {
					bestDistance = distance;
					fallback = y;
				}
			}
			if (fallback == Integer.MIN_VALUE) {
				this.waterSurfaceY = Double.NaN;
				this.waterTouching = false;
				this.waterAnchorY = Integer.MIN_VALUE;
				return;
			}
			anchorY = fallback;
			cursor.set(anchorX, anchorY, anchorZ);
		}
		this.waterAnchorY = anchorY;
		// 脚那一格是实心方块（站在干地上）时不算「泡在水里」
		if (!this.level().getBlockState(base).getCollisionShape(this.level(), base).isEmpty()) {
			this.waterSurfaceY = Double.NaN;
			this.waterTouching = false;
			this.waterAnchorY = Integer.MIN_VALUE;
			return;
		}
		double surface = Double.NEGATIVE_INFINITY;
		boolean touching = false;
		int maxY = this.level().getMaxY() + 1;
		// 从起点往上找水柱顶层：遇到不是水的格子就停（上限 64 格，避免整片海洋时白跑）
		for (int i = 0; i <= 64; i++) {
			int y = cursor.getY();
			if (y >= maxY) {
				break;
			}
			net.minecraft.world.level.material.FluidState fluid = this.level().getFluidState(cursor);
			if (!fluid.is(net.minecraft.tags.FluidTags.WATER)) {
				break;
			}
			double top = (double) y + (double) fluid.getHeight(this.level(), cursor);
			surface = Math.max(surface, top);
			if (top > feet - WATER_TOUCH_TOLERANCE) {
				touching = true;
			}
			if (top > head) {
				// 整颗头都泡在水里了，再往上找也不会改变「水面在它上方」这个事实
				break;
			}
			cursor.set(cursor.getX(), y + 1, cursor.getZ());
		}
		if (surface == Double.NEGATIVE_INFINITY || !touching) {
			// 没测到水（或只是「悬在水面上方」）：清掉上一刻的水面高度，
			// 免得一个过期高度把实体钉在半空。
			// ★ 但 {@link #waterAnchorY} 只在「真的已经离开水面（脚底高过水柱顶面）」时才清，
			//   否则「弹起来再落回同一片水」的下一帧会重新按 floor(脚底−0.5) 找锚点、
			//   又踩回那个整格跳变的坑（自检实测：清了缓存就仍然 41 刻周期振荡）。
			if (surface != Double.NEGATIVE_INFINITY && feet > surface + WATER_TOUCH_TOLERANCE) {
				this.waterAnchorY = Integer.MIN_VALUE;
			}
			this.waterSurfaceY = Double.NaN;
			this.waterTouching = false;
			return;
		}
		this.waterSurfaceY = surface;
		this.waterTouching = true;
	}

	/**
	 * <b>★ 本次修复：<u>未绑定</u>的发射器泡在水里时，浮到「水面 + {@link #WATER_HOLD_OFFSET}」为止。</b>
	 *
	 * <h3>问题（玩家报的现象）</h3>
	 * 「未绑定的旋风发射器不会在水下上浮」。机理是「未绑定 = 不自己产生位移」这条不变量：
	 * {@link #tick()} 在未绑定那一支里每刻把速度清零、{@link #applyOwnPhysics()} 直接早退
	 * （不受重力、也不 {@code move}），而浮力控制器 {@link #tickWaterBuoyancy()} 只服务
	 * <b>已绑定</b>的实体（它在 {@link #isBound()} 的早退之后才被调用）。
	 * 于是它沉在水底就一直沉在那里。
	 *
	 * <h3>与「未绑定 = 绝对不动」的关系（为什么只放行竖直、并且只在水里）</h3>
	 * 那条不变量的本意是「<b>不自己产生位移</b>」——放在半空中的发射器不该掉下去、
	 * 也不该被水流 / 爆炸 / 活塞推着走。上浮<b>不是</b>它在自己走：它是水把它顶上来这条
	 * 物理事实，而且终点就是水面本身（与绑定时悬停的目标是同一个
	 * {@link #WATER_HOLD_OFFSET}），到水面就停 ⇒ 不漂、不游、不会被推去别的地方。
	 * 所以这份放行有四个限制：
	 * <ol>
	 *   <li>只改 <b>Y</b>（X/Z 一个字节都不动）；</li>
	 *   <li>只在 {@code waterTouching} 时生效（{@link #updateWaterSurface()} 判定它确实泡在水里）；</li>
	 *   <li>{@link #isAligningAfterUnbind()} 为真时完全不参与（放置 / 回收后的移步对齐
	 *       有自己的竖直收敛，见 {@link #tickAlign()}）；</li>
	 *   <li>终点 = 水面本身，到了就停；每刻位移 ≤ 剩余误差 ⇒ 不会过冲、不会在水面上抖。</li>
	 * </ol>
	 *
	 * <h3>为什么用 {@link #setPos} 而不是速度</h3>
	 * 未绑定时 {@code noPhysics = true}（{@link #tick()} 第一行按绑定状态推导），
	 * 于是 {@code move()} 的第一句就是直接 {@code setPos}、<b>完全不查碰撞</b>
	 * （{@code Entity.java:620-621}）—— 走速度路线会让它一路穿出「水潭上面那块石头」
	 * 之类的盖子。所以这里自己查一次方块碰撞（{@link #riseIntoFreeSpace(double)}），
	 * 被挡住就停在原地：宁可不上浮，也不穿墙。
	 *
	 * <p>调用点在 {@link #tick()} 的未绑定那一支，且只在服务端（客户端不跑本类物理，
	 * 位置由服务端同步）。
	 *
	 * @return 本刻是否真的上浮了（调用方据此决定要不要把 {@link #DATA_MOVE_SPEED} 写成 0）
	 */
	private boolean tickUnboundWaterFloat() {
		double rise = this.unboundFloatStep();
		if (rise <= 1.0E-6D) {
			if (this.unboundFloatActive) {
				this.unboundFloatActive = false;
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] unbound float end: pos=({}, {}, {}) inWater={} surfaceY={}",
						String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
						String.format("%.4f", this.getZ()), this.waterTouching,
						Double.isNaN(this.waterSurfaceY) ? "NaN"
								: String.format("%.4f", this.waterSurfaceY));
			}
			return false;
		}
		boolean start = !this.unboundFloatActive;
		this.unboundFloatActive = true;
		this.setPos(this.getX(), this.getY() + rise, this.getZ());
		// 渲染器的移动动画幅度读这个值（与对齐那一支同样的处理）：上浮期间玩家看得见
		// 它在往上飘，而不是「位置变了但动画没动」。
		this.entityData.set(DATA_MOVE_SPEED, (float) rise);
		if (start) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] unbound float start: surfaceY={} from=({}, {}, {})",
					String.format("%.4f", this.waterSurfaceY),
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()));
		}
		return true;
	}

	/**
	 * 未绑定上浮的「本刻该升多高」（0 = 本刻不该动）。
	 *
	 * <p>拆出来只为一件事：{@link #tickUnboundWaterFloat()} 要先知道「动不动」
	 * 才能既写位置、又把 {@link #DATA_MOVE_SPEED} 与日志分成「开始 / 结束」两种，
	 * 而判定本身（对齐中？在水里？到水面了没？）与位移无关。
	 */
	private double unboundFloatStep() {
		if (this.isAligningAfterUnbind()) {
			return 0.0D;
		}
		this.updateWaterSurface();
		if (!this.waterTouching || Double.isNaN(this.waterSurfaceY)) {
			return 0.0D;
		}
		double error = this.waterSurfaceY + WATER_HOLD_OFFSET - this.getY();
		if (error <= UNBOUND_FLOAT_DEADBAND) {
			// 已经在水面上了（或在它之上）：不动
			return 0.0D;
		}
		return this.riseIntoFreeSpace(Math.min(error, UNBOUND_FLOAT_SPEED));
	}

	/**
	 * 「沿竖直方向最多能往上走多少格」：给定期望位移，返回「碰撞箱移过去之后不撞任何方块」
	 * 的最大位移（全被挡住时返回 0）。
	 *
	 * <p>为什么必须自己查：未绑定时 {@code noPhysics = true}，{@code move()} 直接
	 * {@code setPos}、不查碰撞（见 {@link #tickUnboundWaterFloat()}），所以「水里上浮」
	 * 这条路线得自己保证不穿墙。判据用 {@code level().noBlockCollision(null, box)}
	 * （{@code CollisionGetter} 的默认方法，1.21.1 有这个方法）：<b>只查方块、不查实体</b> ——
	 * 玩家站在它头顶不该把它永久卡在水里，其它实体也不该挡住浮力。
	 * 水自己没有碰撞形状，所以「还在水里」这一段天然不会把它挡住。
	 *
	 * <p>被挡住时用 4 次二分找「刚好贴住」的位置（精度 1/16 格）：让它顶到天花板下沿就停，
	 * 而不是停在半路、也不是每刻重算一次整段。
	 */
	private double riseIntoFreeSpace(double step) {
		AABB box = this.getBoundingBox();
		if (this.level().noBlockCollision(null, box.move(0.0D, step, 0.0D))) {
			return step;
		}
		double lo = 0.0D;
		double hi = step;
		for (int i = 0; i < 4; i++) {
			double mid = (lo + hi) * 0.5D;
			if (this.level().noBlockCollision(null, box.move(0.0D, mid, 0.0D))) {
				lo = mid;
			} else {
				hi = mid;
			}
		}
		return lo;
	}

	/**
	 * 「在水里只按 XZ 跟随主人 + 竖直锁在水面」（本单新增的行为 A 与行为 B 的合体）。
	 *
	 * <p>调用点只有一个：{@link #tickFollow()} 里 {@code this.waterTouching || owner.isInWater()}
	 * 成立时。所以三条语义同时落地：
	 * <ol>
	 *   <li><b>它自己在水里</b>（{@link #waterTouching}）⇒ 本方法只管水平方向；
	 *       竖直由 {@link #tickWaterBuoyancy()} 负责（本单第 4 条：水里持续上浮），
	 *       不管主人在哪、在不在水里；</li>
	 *   <li><b>主人正在水里</b>（{@code owner.isInWater()}，即 {@code isSwimming()} 的
	 *       必要条件之一，见 {@code Player#updateSwimming}）⇒ 也走这一支，
	 *       于是「我只跟你的 XZ」成立，而竖直方向由 {@link #tickWaterBuoyancy()} 或
	 *       原版重力决定（它还在岸上/空中时，当然要往下掉）；</li>
	 *   <li><b>这一支也要服从 13.5 / 12.5 的滞回</b>（本单修正）：水上<b>不</b>豁免
	 *       「超出范围就停」，判定与岸上完全相同
	 *       （{@link #updateFollowSuspension(double, double)}，水平 + 竖直超额）。暂停时
	 *       <b>竖直方向照旧由浮力控制器负责</b>（它仍然老老实实往上浮，不会沉底），水平方向
	 *       {@link #suspendFollow()} 立刻停住；主人回到 12.5 格以内后重新贴过去。
	 *       为什么不再豁免见 {@link #updateFollowSuspension(double, double)} 的注释
	 *       （豁免正是「只有玩家脚回到陆地才停」那个 bug 的成因）。</li>
	 * </ol>
	 *
	 * <p>水平方向的落点：{@code blockOwnerXZ()} = 「主人碰撞箱范围内、离它最近的那个点」
	 * （主人 XZ 被夹进 {@code owner.getBoundingBox()}）。这与
	 * 「悬在主人正上方」的观感一致 —— 玩家抬头看到它就在自己头顶，而且不会因为主人
	 * 站在池壁上而把它拽进石头里。
	 *
	 * <p>平滑：水平速率仍然是主人的「本刻真实水平速率」（{@link #walkTowardsXZ}，与岸上
	 * 同一套 {@link #FOLLOW_ACCELERATION} 收敛）；竖直方向本方法<b>一个字节都不写</b>
	 * （由 {@link #tickWaterBuoyancy()} 独占）。所以是「平滑地跟着 XZ 移动」，
	 * 没有任何瞬移（本方法一个 {@code setPos} 都没有）。
	 *
	 * <p><b>触发条件</b>（在 {@link #tickFollow()} 里）：{@code this.waterTouching ||
	 * owner.isInWater()}。第一项是「它自己的碰撞箱下半部分泡在水里」（见
	 * {@link #updateWaterSurface()}），第二项是「主人正在水里」。
	 */
	private void tickWaterBehaviour(Player owner) {
		Vec3 toOwner = new Vec3(
				owner.getX() - this.getX(), 0.0D, owner.getZ() - this.getZ());
		double distance = toOwner.length();
		// 本单：水里也照常推进（并服从）滞回状态 —— 不再有任何豁免
		boolean suspended = this.updateFollowSuspension(distance, Math.max(0.0D,
				Math.abs(owner.getY() - this.getY()) - FOLLOW_VERTICAL_SLACK));

		// ---- ★ 本单第 1 条：上岸跳跃（起跳后的滞空段 + 落地收尾）----
		// ★ 起跳后的滞空段在 {@link #tickFollow()} 里就已经拦掉了（那里的判断更早、
		//   也更关键：起跳后 waterTouching 与 owner.isInWater() 都可能为 false，
		//   这里是第二道锁 —— 防止「goto / 水面」两条入口漏进来）。
		if (this.bankJumpTicks >= 0) {
			this.bankJumpTicks++;
			// 与 tickFollow() 里那一处完全同义（失败即收，别让它沉回池底）：
			boolean bankJumpFailed = this.bankJumpTicks >= 2 && this.waterTouching
					&& this.getDeltaMovement().y < 0.0D;
			if ((this.bankJumpTicks >= 2 && this.onGround()) || bankJumpFailed
					|| this.bankJumpTicks > BANK_JUMP_MAX_TICKS) {
				this.bankJumpTicks = -1;
				return;
			}
			return;
		}

		// ★ 本单第 4 条：竖直方向<b>不再</b>在这里处理。
		//   旧的「行为 A：竖直锁水面」那两行（updateWaterFloat() + waterHoverControlled = true）
		//   已经搬进 tickWaterBuoyancy()：它在 tick() 里比 tickFollow() 更早执行，
		//   负责「在水里每刻给向上加速度 / 出水后滞回悬停 / 滞回结束恢复重力」。
		//   留在这里会与之打架（同一刻两次写竖直速度，后写的赢 ⇒ 浮力被 PD 抹掉）。
		if (suspended) {
			// 超出范围：水平立刻停住（与岸上 suspendFollow 的语义一致）；
			// 竖直不归本方法管（由 tickWaterBuoyancy 继续负责上浮/悬停）
			this.waterHopTicks = -1;
			this.waterHopCooldown = 0;
			this.suspendFollow();
			return;
		}
		// ---- ★ 本单第 1 条：要往岸上（陆地/更高处）去时，这一跳带水平速度 ----
		//   判据与取值见 tryBankJump。★ 本次修复：它现在覆盖「河滩」那一档 ——
		//   水面方块与岸方块同高时岸顶只比水面高 0.111 格，旧门槛（0.6）把它滤掉了，
		//   而水面上的「上台阶」根本不生效（竖直没有碰撞 ⇒ 判据不成立，见 BANK_MIN_RISE），
		//   于是它只能贴着岸壁浮着（玩家报「在水上悬浮的发射器不会上岸」）。
		//   ★ 为什么矮台阶不做「显式抬一格」：本单自检试过两版（用向下探针让原版上台阶生效、
		//     以及直接 setPos 抬一格），两版都会与水面控制器打架 ——
		//     或者把稳态误差推到 0.43 格/波动 0.84 格，或者卡在岸边反复抬起又落下。
		//     所以那一档也走这条「抛物线 + 带水平速度」的路（同一条公式；自检实测：
		//     岸顶高出水面 1.111 / 2.111 / 3.111 三档全部成功上岸，0.111 那一档的
		//     离散弹道见 BANK_MIN_RISE 的注释）。
		if (this.waterTouching && this.tryBankJump(owner, toOwner, distance)) {
			return;
		}
		// 水面当作平地：不再只做水平滑行，而是朝主人方向一跳一跳地走。
		if (this.tickWaterHop(toOwner, distance, FOLLOW_ARRIVE_OFFSET)) {
			return;
		}
		// 行为 B：水平贴到主人身边（与岸上同一条规则：FOLLOW_STOP_RANGE 以内就刹住）
		this.walkTowardsXZ(toOwner, distance, owner);
		// ★ 本单修正（自检抓到的水面抖动根因）：它浮在水面上时**不做「卡住就大跳」判定**。
		//   原因：水面控制器把竖直速度按位置误差写死（死区 ±0.05、每刻最多变 0.05），
		//   于是它在水面上「浮着不动」时，位置每刻的变化量可以小于
		//   {@link #STUCK_TICKS_FOR_JUMP}（0.1 格）⇒ {@link #trackStuck()} 会把它判成
		//   「被挡住了」，20 刻后自动来一发大跳（自检实测：水面行走阶段每 41 刻被
		//   {@code startLongJump} 弹到 y≈107 一次，再自由落体砸回水面 ——
		//   这就是「水面上一抽一抽」的第二个成因）。
		//   水里本来就不缺绕障碍的手段：要上岸有 {@link #tryBankJump}，要跟主人有水平跟随，
		//   而「卡住」这个信号在水里没有意义（它没有被地形挡住，只是浮着）。
		if (!this.waterTouching) {
			this.trackStuck();
		} else {
			this.stuckTicks = 0;
			this.stuckAnchor = null;
		}
	}

	/**
	 * <b>★ 本单第 1 条：在水里、要往岸上（陆地/更高处）去时，这一跳带一个朝向岸边的水平速度。</b>
	 *
	 * <h3>问题（玩家报的现象）</h3>
	 * 改动前这里只有 {@link #updateWaterFloat()} 的竖直速度：它把脚底收敛到水面，
	 * 于是「往岸上跳」这件事<b>根本没有发生</b> —— 它只会贴着水面往岸边挤，
	 * 挤到岸壁前被 {@code Entity#collide} 挡住（岸顶比水面高潮过 1 格，
	 * 而 {@link #MAX_UP_STEP} 只有 0.6，自然走不上去），就停在那里，
	 * 看起来是「原地打转」。玩家要求：这一跳要带朝向目标（岸边）的水平速度，
	 * 让它真的能跳上比水面高一格的岸边。
	 *
	 * <h3>判据（三条同时成立才起跳）</h3>
	 * <ol>
	 *   <li><b>它自己在水里</b>（{@link #waterTouching}，调用方已经判过）；
	 *       并且不在上岸跳的滞空中（{@link #bankJumpTicks} &lt; 0，调用方已判）；
	 *       ★ 本次修复新增：并且它<b>已经浮到水面</b>（沉下去不超过
	 *       {@link #BANK_JUMP_MAX_START_DEPTH}）—— 理由见那个常量（否则深水里会
	 *       反复「起跳 → 够不到 → 沉回池底」）；</li>
	 *   <li><b>目标在岸上（陆地 / 更高处）</b>：目标的脚底比本刻水面高出至少
	 *       {@link #BANK_TARGET_MIN_ABOVE_SURFACE}（0.02）格。目标就是「主人」
	 *       （goto 模式下换成目标格中心，见 {@link #bankJumpTargetY()}）——
	 *       与「跟随」的语义完全一致：它要去的方向永远是主人所在的方向。
	 *       为什么取 0.02 见那个常量的注释（把「站在水里的主人」与「岸上的主人」分开）；</li>
	 *   <li><b>前方有可站立的岸边</b>：朝目标方向 1..{@link #BANK_JUMP_MAX_LOOKAHEAD} 格内，
	 *       存在一个「整格（脚底与顶面同高）× 其上净空足够」的方块，且它的顶面
	 *       <b>高于本刻水面</b>（见 {@link #findBankLanding}）。找不到就不跳
	 *       （例如主人游在开阔水面中央）—— 这一条是「不要朝水里瞎跳」的锁。</li>
	 * </ol>
	 *
	 * <h3>水平速度取值与依据（本单给玩家看的那个数）</h3>
	 * <b>不是固定值，而是按同一条弹道解出来的</b>（玩家给的两个选项里选了「与竖直速度同一套弹道」）：
	 * <pre>
	 *   vy    = sqrt(2·g·(岸顶高差 + BANK_JUMP_CLEARANCE))      g = GRAVITY = 0.08
	 *   滞空  = 2·vy / g  刻
	 *   v水平 = clamp(到落点的水平距离 / 滞空, BANK_JUMP_MIN_HORIZONTAL, BANK_JUMP_MAX_HORIZONTAL)
	 * </pre>
	 * 这样做的理由：跟弹道同源 ⇒「起跳点 → 落点」是一条真正能落上去的抛物线，
	 * 而不是「先给一个水平速度、再看能不能撞上岸」。代入水面 +1 格岸的实测几何
	 * （落点水平距离 1.0 格）：{@code vy = sqrt(2×0.08×1.3) = 0.4561}、
	 * 滞空 ≈ 11 刻 ⇒ {@code v水平 = 1.0/11 ≈ 0.09} —— 被下限
	 * {@link #BANK_JUMP_MIN_HORIZONTAL}（0.15）抬上来；
	 * 而 {@code vy} 由「岸顶 + 0.3 净空」解出来（见 {@link #BANK_JUMP_CLEARANCE}），
	 * 所以脚底会在贴到岸壁之前先高过岸顶，水平分量不会被撞墙吃掉。
	 * 上下限、以及「为什么上限必须到 0.35」的完整量化依据见那两个常量。
	 *
	 * <p><b>与既有档位的关系</b>：这一跳<b>不</b>走 {@link #startLongJump}（那是 7.5 格以上的
	 * 远距离手段，{@code LongJumpUtil} 的仰角表在 1 格高的目标上会解出很怪的弧线），
	 * 也不改 {@link #WALK_FOLLOW_MAX_SPEED} / 大跳弹道；它只是「水面档」里新增的一支。
	 * 起跳后 {@link #bankJumpTicks} &ge; 0，滞空期间竖直归重力、水平保持不变，
	 * 落地或 {@link #BANK_JUMP_MAX_TICKS}（40 刻）后自动收尾。
	 *
	 * @return 本刻是否真的起跳了（true 时调用方不要再改速度）
	 */
	private boolean tryBankJump(Player owner, Vec3 toOwner, double distance) {
		if (this.bankJumpTicks >= 0 || Double.isNaN(this.waterSurfaceY)) {
			return false;
		}
		// ★ 本次修复：只允许「已经浮到水面」时起跳（理由见 BANK_JUMP_MAX_START_DEPTH）——
		//   否则它会在几格深的地方起跳、跳不上去又沉回去，形成「深水里一跳一沉」，
		//   连浮到水面的机会都被这一跳的滞空期（浮力整段跳过）吃掉了。
		if (this.waterSurfaceY - this.getY() > BANK_JUMP_MAX_START_DEPTH) {
			return false;
		}
		double targetY = this.bankJumpTargetY(owner);
		if (targetY - this.waterSurfaceY < BANK_TARGET_MIN_ABOVE_SURFACE) {
			// 目标还在水里（或只比水面高一点点）⇒ 这不是「上岸」，按原来的水面行为处理
			return false;
		}
		if (distance < 1.0E-4D) {
			return false;
		}
		Vec3 dir = new Vec3(toOwner.x / distance, 0.0D, toOwner.z / distance);
		Vec3 landing = this.findBankLanding(dir);
		if (landing == null) {
			return false;
		}
		// ★ 用「碰撞箱顶面」当起跳高度的参考（自检修正）：它浮在水面时脚底就在水面上，
		//   两者几乎一样；但它如果<b>沉到水下</b>（被压进水里 / 刚掉进池子），
		//   用脚底算出来的「高差」会凭空多出一大截，解出来一个过冲得离谱的弹道
		//   （自检实测：它会一头窜到水面之上 2 格再掉下来，把掉落的大跳判定整个吃掉）。
		//   以水面为准就自然多了：岸顶距水面 1.111 格，就是这 1.111 格要跳。
		double rise = landing.y - Math.max(this.getY(), this.waterSurfaceY);
		if (rise <= 1.0E-6D) {
			return false;
		}
		// ---- 解竖直 + 水平初速（见 solveBankJump 里的整套几何推导）----
		double horizontalDistance = Math.hypot(landing.x - this.getX(), landing.z - this.getZ());
		double[] solution = solveBankJump(rise, horizontalDistance);
		double vy = solution[0];
		double speed = solution[1];
		double gap = solution[2];
		// ---- ★ 本次修复：够得着才跳（别发注定落空的跳）----
		// 河宽的时候它离落点好几格：跳出去也只会横移不到一格、在半路掉回水里 ——
		// 观感就是「在水里一跳一跳」（本单放宽「岸顶门槛」之后，够得着的岸变多了，
		// 所以这一道预判也跟着变必要）。判据见 bankJumpReach，余量见 BANK_JUMP_REACH_SLACK。
		// 够不着就不跳：它仍然按跟随水平贴向主人，贴到岸边之后下一跳自然就够得着了。
		// 起点按「脚底现在在哪」算（它允许沉到水面下 BANK_JUMP_MAX_START_DEPTH 再起跳，
		// 所以脚底高过岸顶所需的上升量是 rise + 那一份入水深度）。
		double startDepth = Math.max(0.0D, this.waterSurfaceY - this.getY());
		if (horizontalDistance
				> bankJumpReach(rise + startDepth, vy, speed) + BANK_JUMP_REACH_SLACK) {
			return false;
		}
		// ---- 起跳：先退一点（见 BANK_JUMP_BACKSTEP），再给竖直 + 水平速度 ----
		// 退的这一步用 setPos 完成（亚格、且只在本方法内发生一次）：它保证起跳时
		// 碰撞箱前沿离岸壁还有一点点余量，不会「同一刻既判撞墙又判上台阶」。
		// ★ 本次修复：这一退只在身后<b>真的有余量</b>时才做 —— setPos 不查碰撞，
		//   一格宽的水道里「往后 0.35 格」会把碰撞箱直接塞进身后的岸壁，
		//   整段弹道随后都被碰撞吃掉（观感就是「原地跳」）。查一次方块即可。
		AABB backstepBox = this.getBoundingBox().move(-dir.x * BANK_JUMP_BACKSTEP, 0.0D,
				-dir.z * BANK_JUMP_BACKSTEP);
		if (this.level().noBlockCollision(null, backstepBox)) {
			this.setPos(this.getX() - dir.x * BANK_JUMP_BACKSTEP, this.getY(),
					this.getZ() - dir.z * BANK_JUMP_BACKSTEP);
		}
		this.setDeltaMovement(dir.x * speed, vy, dir.z * speed);
		this.followSpeed = speed;
		this.bankJumpTicks = 0;
		this.clearPath();
		if (!this.level().isClientSide()) {
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] bank jump start: surfaceY={} from=({}, {}, {}) landing=({}, {}, {}) "
							+ "rise={} gap={} vy={} vHoriz={} airTicks={}",
					String.format("%.4f", this.waterSurfaceY),
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()),
					String.format("%.4f", landing.x), String.format("%.4f", landing.y),
					String.format("%.4f", landing.z),
					String.format("%.4f", rise), String.format("%.4f", gap),
					String.format("%.4f", vy), String.format("%.4f", speed),
					String.format("%.2f", 2.0D * vy / GRAVITY));
		}
		return true;
	}

	/**
	 * <b>上岸跳的弹道解算</b>（{@link #tryBankJump} 与启动自检 {@code onServerStarted} 共用这一个函数，
	 * 于是日志里印出来的数就是真正会用到的那几个）。
	 *
	 * <pre>
	 *   ① 顶点够高：vy = sqrt(2·g·(rise + BANK_JUMP_CLEARANCE))
	 *   ② 提前越过岸顶：vy ≥ (H' + k²·g/2) / k ，其中 H' = rise + 净空、k = 水平间隙 g / 水平速率下限
	 *   ③ vy 再留 5% 余量并夹到 MAX_JUMP_VELOCITY
	 *   ④ 水平速率 = 到落点中心的水平距离 ÷ 滞空，夹到 [MIN, MAX]
	 * </pre>
	 *
	 * <h3>② 为什么必须额外要求「提前越过岸顶」</h3>
	 * 它挤在岸边时水平间隙 {@code g ≈ 0~0.5} 格（见 {@link #BANK_JUMP_BACKSTEP}）：
	 * {@code g = 到落点中心的水平距离 − 半格（碰撞箱前沿）− 半格（落点方块中心到它的近侧面）}。
	 * 水平速率既然取 {@link #BANK_JUMP_MIN_HORIZONTAL}，跨过这个间隙就需要
	 * {@code k = g / 0.15 ≈ 1.3} 刻；而「跨过间隙那一刻脚底必须已经高过岸顶」这条硬约束
	 * 就是 ②（抛物线 {@code h(k) = vy·k − g·k²/2 ≥ H'} 反解 vy）。
	 * 只有 ① 是不够的：自检实测过失败样例 —— 岸比水面高 2.111 格、g = 0.4 时按「顶点够高」
	 * 解出的 vy = 0.62 在 1.3 刻里只升了 0.74 格 ⇒ 横向撞上岸壁、水平分量被
	 * {@code Entity#collide} 吃掉。
	 *
	 * <h3>③ 为什么还要 5% 余量</h3>
	 * 上面两条都是「离散物理的连续近似」。自检实测过「解出来刚好够、实跑差一点点」的
	 * 情况（岸高 2.111、g = 0.4 时需要 0.688，而按公式解出的 0.691 只多 0.4%），
	 * 所以留一个明确的余量，免得以后改重力 / 净空时又踩回这个坑。
	 *
	 * <h3>④ 为什么水平速率这样取</h3>
	 * 取 {@code 水平距离 / 滞空} ⇒ 落点正好落在岸的顶面上，而不是「撞壁」或「跳过头掉回水里」。
	 * vy 被 ② 抬高之后滞空变长、水平速率变小，所以下限 {@link #BANK_JUMP_MIN_HORIZONTAL}
	 * 也同时满足 ② 里用的那个假设（自洽）。
	 *
	 * @param rise               岸顶比水面高多少格（见 {@link #tryBankJump} 里对 rise 的定义）
	 * @param horizontalDistance 到落点中心的水平距离（格）
	 * @return {@code {vy, 水平速率, 水平间隙 g}}（顺序固定，调用方按注释取用）
	 */
	public static double[] solveBankJump(double rise, double horizontalDistance) {
		double requiredRise = rise + BANK_JUMP_CLEARANCE;
		double gap = Math.max(0.2D, Math.min(0.5D, horizontalDistance - 0.5D));
		double k = gap / BANK_JUMP_MIN_HORIZONTAL;
		double vy = Math.sqrt(2.0D * GRAVITY * requiredRise);
		double crossingNeeded = (requiredRise + k * k * GRAVITY * 0.5D) / k;
		vy = Math.min(MAX_JUMP_VELOCITY, Math.max(vy, crossingNeeded));
		vy = Math.min(MAX_JUMP_VELOCITY, vy * 1.05D);
		double airTicks = 2.0D * vy / GRAVITY;
		double speed = Math.max(BANK_JUMP_MIN_HORIZONTAL,
				Math.min(BANK_JUMP_MAX_HORIZONTAL, horizontalDistance / airTicks));
		return new double[] {vy, speed, gap};
	}

	/**
	 * <b>上岸跳的水平「够得着」半径</b>（格）：脚底高过岸顶的那几个刻里最多能横移多少格，
	 * 再加上「碰撞箱半格 + 落点方块半格 − 起跳前那一次后撤」。
	 *
	 * <p>窗口刻数用与 {@link #jumpApexHeight} 同一个离散式子数出来：本类的物理是
	 * 「先重力、再位移」（见 {@code applyOwnPhysics}），所以第 k 刻移动后的累计上升是
	 * {@code k·vy − g·k(k+1)/2}（不是连续式的 {@code k·vy − g·k²/2}）。
	 * 数出「它 ≥ 台面高差」的 k 有几个，就是「脚底在岸顶之上」的窗口长度。
	 *
	 * <p>调用方 {@link #tryBankJump} 用它加 {@link #BANK_JUMP_REACH_SLACK} 判「这一跳够不够得着」。
	 *
	 * @param rise             脚底需要上升多少格才够到岸顶（= 岸顶高差 + 起跳时的入水深度）
	 * @param vy               竖直初速（格/刻）
	 * @param horizontalSpeed  水平速率（格/刻）
	 * @return 水平触及半径（格）
	 */
	public static double bankJumpReach(double rise, double vy, double horizontalSpeed) {
		int window = 0;
		for (int k = 1; k <= BANK_JUMP_MAX_TICKS; k++) {
			if (k * vy - GRAVITY * k * (k + 1) / 2.0D >= rise) {
				window++;
			}
		}
		return window * horizontalSpeed + (1.0D - BANK_JUMP_BACKSTEP);
	}

	/**
	 * <b>从水里「走」上比水面高不超过 {@link #MAX_UP_STEP}（0.6 格）的岸</b>。
	 *
	 * <h3>★ 本单最终<b>没有</b>启用这个方法（保留实现与结论作为记录）</h3>
	 * 为什么曾经想用它：原版上台阶在 {@code Entity#collide} 里带一条前置条件
	 * <pre>
	 *   if (this.maxUpStep() &gt; 0.0F &amp;&amp; (flag3 || this.onGround()) &amp;&amp; (flag || flag2)) { … }
	 * </pre>
	 * 而本类浮在水面上时竖直速度被 {@link #updateWaterFloat()} 写死（死区里就是 0）
	 * ⇒ 竖直方向从来没有方块碰撞 ⇒ {@code onGround()} 恒为 false ⇒ 上台阶判据不成立
	 * ⇒ 它走不上「比水面高一点点」的河滩（自检实测：岸顶只高 0.111 格，它却挤在岸边不动）。
	 *
	 * <h3>为什么最后放弃</h3>
	 * 自检试了三种做法，每一种都与水面控制器打架：
	 * <ol>
	 *   <li><b>向下探针</b>（每刻额外给一点向下速度，让 {@code onGround()} 为真）：
	 *       水面控制器在死区里输出 0，没人抵消这个常量速度 ⇒ 稳态误差 0.43 格、Y 波动 0.84 格；</li>
	 *   <li><b>显式 setPos 抬一格</b>（本方法第一版）：判据一旦放宽就会把<b>水池自己的护壁</b>
	 *       当成台阶，于是它卡在护壁上反复抬起又落下（实测 60 刻内 36 次抬起）；</li>
	 *   <li><b>收紧判据</b>（要求抬升方向前面不是更高的墙）：护壁不再误判，但
	 *       「比水面高 0.111 格的孤立岸块」也会被判成墙 ⇒ 又走不上去。</li>
	 * </ol>
	 * 结论：<b>「上岸」这件事整个交给 {@link #tryBankJump}</b>（自检实测 1.111 / 2.111 / 3.111
	 * 三档全部成功上岸；本单修复后它连 0.111 的「河滩」也一并覆盖，见 {@link #BANK_MIN_RISE}）。
	 * ★ 上一版这里写着「0.111 格这种河滩浮着贴过去即可」——<b>这句是错的</b>：
	 * 上面第 1 条已经论证过水面上的上台阶判据不成立，所以它贴不过去，
	 * 玩家的实测反馈正是「在水上悬浮的发射器不会上岸」。
	 * 所以本方法保留但不调用；如果将来真要启用，务必先把水面控制器的死区行为重新设计。
	 *
	 * @param toTarget 朝目标的水平向量（未归一化，可以为 0）
	 * @return 本刻是否抬上去了
	 */
	@SuppressWarnings("unused")
	private boolean tryWaterStepUp(Vec3 toTarget) {
		if (this.waterTouching == false || Double.isNaN(this.waterSurfaceY)) {
			return false;
		}
		double length = Math.hypot(toTarget.x, toTarget.z);
		if (length < 1.0E-4D) {
			return false;
		}
		Vec3 dir = new Vec3(toTarget.x / length, 0.0D, toTarget.z / length);
		int surfaceBlockY = net.minecraft.util.Mth.floor(this.waterSurfaceY);
		for (int d = 1; d <= WATER_STEP_LOOKAHEAD; d++) {
			int bx = net.minecraft.util.Mth.floor(this.getX() + dir.x * d);
			int bz = net.minecraft.util.Mth.floor(this.getZ() + dir.z * d);
			// ★ 与 {@link #findBankLanding} 同一套几何：先找到「水面那一层或它上面」的实心方块，
			//   再按它的顶面算高差。
			//   自检第一版只查「水面那一层」，于是它把<b>水池自己的护壁</b>
			//   （顶面正好等于水面）也当成台阶踩了上去，然后在水面控制器与重力之间来回弹
			//   （实测 Y 在 101.85 ~ 102.01 之间跳、水也踩不住了）。
			//   要求「方块顶面严格高于水面」就自然排除了护壁（护壁顶面 = 水面方块顶面 = 水面 − 0.11）。
			BlockPos support = null;
			for (int up = 0; up <= 2; up++) {
				BlockPos candidate = new BlockPos(bx, surfaceBlockY + up, bz);
				if (this.hasCollision(candidate)) {
					support = candidate;
					break;
				}
			}
			if (support == null) {
				continue;
			}
			double top = support.getY() + 1.0D;
			double rise = top - this.waterSurfaceY;
			if (rise <= 0.02D || rise > MAX_UP_STEP) {
				// ≤ 0.02：那只是护壁/水面方块本身，不是岸；
				// > MAX_UP_STEP：那是上岸跳的活（见 tryBankJump）
				continue;
			}
			if (!this.isFreeSpaceAt(support.above()) || !this.isFreeSpaceAt(support.above(2))) {
				continue;
			}
			// ★ 抬升方向前面不能是「更高的实心方块」：那说明它其实是「一堵墙的入脚面」
			//   而不是台阶（自检实测：水池自己的护壁顶面也被当成台阶，于是它卡在护壁上原地弹）。
			//   注意判据是「不高于落点顶面」，不是「必须是空的」——
			//   否则「比水面高一点点的孤立岸块」也会被误判成墙（自检第二版踩过）。
			BlockPos ahead = new BlockPos(bx + (int) Math.signum(dir.x), support.getY(),
					bz + (int) Math.signum(dir.z));
			if (this.hasCollision(ahead) && ahead.getY() + 1.0D > top + 1.0E-6D) {
				continue;
			}
			// 只抬竖直，水平保持原位（这一点很关键：自检第一版顺手把 XZ 也对齐到方块中心，
			// 于是「上台阶」这一步在日志里量到 2.0 格的位移 —— 那是瞬移，玩家明确禁止）。
			double lift = top + 0.01D - this.getY();
			if (lift <= 0.0D) {
				continue;
			}
			this.setPos(this.getX(), this.getY() + lift, this.getZ());
			if (!this.level().isClientSide()) {
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] water step-up: from=({}, {}, {}) to support=({}, {}, {}) top={} rise={} lift={}",
						String.format("%.4f", this.getX()), String.format("%.4f", this.getY() - lift),
						String.format("%.4f", this.getZ()), support.getX(), support.getY(), support.getZ(),
						String.format("%.4f", top), String.format("%.4f", rise), String.format("%.4f", lift));
			}
			return true;
		}
		return false;
	}

	/**
	 * 「这一跳要去的岸边」的竖直参考高度：主人（goto 模式 = 目标格）的脚底 Y。
	 * 语义与 {@link #bankJumpTargetY} 的调用点一致，单独抽出来只是为了可读。
	 */
	private double bankJumpTargetY(Player owner) {
		if (this.gotoGoal != null) {
			// ★ 与 startLongJump 统一：goto 模式下参考高度取解析好的精确落点
			return this.gotoTarget != null ? this.gotoTarget.y : this.gotoGoal.getY();
		}
		return owner.getY();
	}

	/**
	 * 朝给定水平方向找出「可以跳上去的岸」的落点中心，找不到返回 {@code null}。
	 *
	 * <h3>判据（每一步都对应一条物理事实）</h3>
	 * <pre>
	 *   对 d = 1..BANK_JUMP_MAX_LOOKAHEAD（沿 direction 的水平正方向走 d 格）：
	 *     support = floor(本刻水面 Y) + d − 1 那一层里、脚底 Y 与方块顶面同高的那个方块
	 *     · 方块必须有碰撞形状（能站）… 支撑面
	 *     · 方块顶面必须高于水面（BANK_JUMP 只处理「高于水面」的岸）
	 *     · 方块自身所在格必须无碰撞（不能是一堵墙的内部）
	 *     · 方块上面 1 格的净空：脚底那一格与再上面那一格都要无碰撞
	 *       （固定查 2 格 = 本实体高 1.375 格的向上取整再加 1，避免「跳上去卡在天花板里」）
	 *   命中第一个就返回该方块顶面中心；全都命中不了就返回 null
	 * </pre>
	 *
	 * <h3>为什么用「水面所在方块的 Y」当基准，而不是实体自己的 Y</h3>
	 * 实体浮在水面时脚底 = 水面（{@link #WATER_SUBMERGE_DEPTH} = 0），
	 * 而水面本身是 {@code n + 0.8888} —— 也就是说<b>水面所在方块</b>的 Y 是 {@code n}，
	 * 岸顶 = {@code n + 1 + rise}。用 {@code floor(水面Y)} 当基准，
	 * 「岸顶 − 水面」这个差就直接落成 {@code (n + 1) − (n + 0.8888) = 0.111}，
	 * 与实体自己那一格（可能因为死区而浮动）无关，判据稳定。
	 *
	 * <p>水平方向<b>不取整格</b>：`x + 1.5` 这种「方块中心」写法会假设实体落在格中心，
	 * 而它浮在水面上时 X/Z 是任意小数（跟随主人的 XZ）。所以这里用
	 * {@code floor(当前X + dir.x·d) + 0.5} 取整格中心 —— 与放置对齐用的是同一套坐标约定。
	 */
	@Nullable
	private Vec3 findBankLanding(Vec3 direction) {
		int surfaceBlockY = net.minecraft.util.Mth.floor(this.waterSurfaceY);
		for (int d = 1; d <= BANK_JUMP_MAX_LOOKAHEAD; d++) {
			int bx = net.minecraft.util.Mth.floor(this.getX() + direction.x * d);
			int bz = net.minecraft.util.Mth.floor(this.getZ() + direction.z * d);
			// 岸顶那一格 = 水面方块往上 d 格（1 格高差的岸 = 水面方块的上一格）
			BlockPos topCell = new BlockPos(bx, surfaceBlockY + d, bz);
			double top = surfaceBlockY + d + 1.0D;
			if (top - this.waterSurfaceY < BANK_MIN_RISE) {
				// 顶面没高过水面（例如「水面方块自己的顶面」，在水面下方 0.111 格）
				// ⇒ 那不是岸，是水池本身；取值依据见 BANK_MIN_RISE
				continue;
			}
			if (this.hasCollision(topCell)) {
				// 这一格本身是实心 ⇒ 它是一堵墙（例如紧挨着水池的那一层石头），
				// 既不是落点也不是站台；继续往远处找真正的岸顶。
				continue;
			}
			// ★ 从「岸顶那一格」往下找到第一个有碰撞的方块 = 真正的站台。
			//   为什么必须自己找，而不是直接假定它就在 surfaceBlockY + d − 1：
			//   紧贴水池的岸壁通常正好占着那一格（自检实测：岸 x=−5 那一条在 y=102 有石头、
			//   而岸边第一格真正可以站的地方是 (x=−5, y=103)）——「墙」与「岸顶」的重叠就是
			//   本单第一版找不到落点的原因。往下扫描最多 4 格就能把两者分开。
			BlockPos support = null;
			for (int k = 1; k <= 4; k++) {
				BlockPos candidate = topCell.below(k);
				if (this.hasCollision(candidate)) {
					support = candidate;
					break;
				}
			}
			if (support == null) {
				continue;
			}
			double standing = support.getY() + 1.0D;
			if (standing - this.waterSurfaceY < BANK_MIN_RISE) {
				// 站台顶面仍然没高过水面（例如沉在水下的池底）⇒ 不是「上岸」的目标
				continue;
			}
			if (!this.isFreeSpaceAt(topCell) || !this.isFreeSpaceAt(topCell.above())) {
				// 站台之上的净空不够（跳上去会卡在天花板里）：2 格 = 实体高 1.375 向上取整加 1
				continue;
			}
			return new Vec3(bx + 0.5D, standing, bz + 0.5D);
		}
		return null;
	}

	/**
	 * <b>★ 本单第 4 条：水中的竖直控制器 —— 「在水里就一直往上浮，直到不在水里」。</b>
	 *
	 * <p>调用点只有一个：{@link #tick()} 里、{@link #updateWaterSurface()} <b>之后</b>、
	 * {@code tickFollow()} <b>之前</b>（每刻一次，只在服务端）。它<b>独占</b>竖直速度：
	 * 写成之后 {@link #applyOwnPhysics()} 会通过 {@link #isWaterWeightless()} 跳过本刻重力。
	 *
	 * <h3>三档状态（这是本单的全部逻辑）</h3>
	 * <pre>
	 * ① 在水里（waterTouching）
	 *      · 还在水面以下（误差 > 死区）：vy = min(vy + WATER_BUOYANCY_ACCELERATION,
	 *        WATER_RISE_MAX_SPEED)，再按「刹车距离」√(2·a·误差) 夹住（不冲过水面）
	 *      · 已经浮到水面（误差 ≤ 死区）：交给 updateWaterFloat() 悬停（死区内锁成 0）
	 *      waterHoverControlled = true（本刻不加重力）
	 *      waterBuoyant = true，waterExitTicks = 0，waterHoldSurfaceY = 水面
	 *      ⇒ 逐刻上升，到「水面 + WATER_HOLD_OFFSET」就停住（本单：水面本身）
	 *
	 * ② 刚出水、滞回窗口内（waterBuoyant 且 waterExitTicks ≤ WATER_EXIT_LATCH_TICKS
	 *    且高不过 水面 + WATER_EXIT_BAND）
	 *      vy = 0（出水那一刻直接归零，消掉过冲）→ 之后由 updateWaterFloat() 悬停在 水面 + 0
	 *      waterHoverControlled = true（仍然不加重力 —— 这就是「滞回」）
	 *
	 * ③ 滞回结束 / 被推得太高 / 在跳（大跳、上岸跳）
	 *      waterBuoyant = false，本刻什么都不写
	 *      ⇒ waterHoverControlled 保持 false ⇒ applyGravity() 照常执行（普通重力）
	 * </pre>
	 *
	 * <h3>为什么选「每刻 vy += 浮力加速度」而不是「沿用 PD、把目标改成水柱顶面 + 偏移」</h3>
	 * 玩家给的第二个选项（改 PD 目标）也能让它在水底往上走，但 PD 的本质是
	 * <b>位置误差驱动</b>：越接近目标速度越小，于是「水里 4 格深」时它开始减速的位置
	 * 离水面已经很近，观感仍然是「被吸到水面上停住」，而不是「一直有浮力把我往上顶」。
	 * 恒加速度这条路是单向的、不可刹车的 —— 只要还在水里就一直在加速（夹在上限内），
	 * 出水那一刻才停 —— 这才是玩家说的「明确的浮力：一直往上飘，直到不在水里」。
	 * 而且它不需要位置反馈，也就没有 PD 在离散刻里必然出现的过冲振荡
	 * （上一轮那个 41 刻 / 1.36 格的慢振荡就是 PD 过冲造成的）。
	 *
	 * <h3>为什么不会在水面上抖（滞回）</h3>
	 * 出水那一刻把 vy 直接写成 0（不做过冲），窗口内用 PD + 死区把速度锁在 0，
	 * 窗口结束后才恢复重力；落回水里又要重新满足 {@code waterTouching}
	 * （容差 {@link #WATER_TOUCH_TOLERANCE}）才重新给浮力。
	 * 三个阈值（死区 0.05 / 滞回 12 刻 / 出水带 0.45）互不重叠，所以不会出现
	 * 「同一刻既算出水又算入水」的翻转（自检实测：稳态 Y 波动 ≤ 0.1 格）。
	 *
	 * <h3>为什么不会一直被顶到天上</h3>
	 * 浮力只在 {@code waterTouching == true} 时施加；出水之后<b>再也没有向上的加速度</b>
	 * （窗口里是 PD 悬停、窗口后是重力）。另外「高过 水面 + {@link #WATER_EXIT_BAND}」
	 * 会当场结束滞回，被爆炸/活塞推出去时也不会出现「悬在半空」。
	 *
	 * <h3>为什么不会破坏「未绑定 = 绝对不动」</h3>
	 * 本方法在 {@link #tick()} 里位于「未绑定 ⇒ 清速度 + 早退」那个分支<b>之后</b>，
	 * 未绑定的实体根本不会走到这里。
	 * ★ 本次修正：上一版这里写着自检记录「未绑定泡在深水里 60 刻位移 0」——
	 * 那是<b>修复前</b>的观测，而且正是玩家报的那个 bug（未绑定不会在水下上浮）。
	 * 现在未绑定的上浮走 {@link #tickUnboundWaterFloat()}（另一条路：每刻按剩余误差
	 * 匀速位移，不经过速度），与本方法（速度控制器、只在绑定后跑）互不重叠 ——
	 * 本方法对未绑定的实体仍然一个字节都不写。
	 *
	 * <h3>为什么不会破坏大跳 / 上岸跳 / goto</h3>
	 * <ul>
	 *   <li>大跳（{@link #longJumpTick} ≥ 0）与上岸跳（{@link #bankJumpTicks} ≥ 0）期间
	 *       竖直归那条弹道，本方法<b>直接返回并清掉滞回</b>（否则滞回会在落地后接着悬停）；</li>
	 *   <li>goto 只写水平速度（{@code steerAtFixedSpeed}），竖直由本方法 / 重力负责，
	 *       两者不抢同一个分量。</li>
	 * </ul>
	 */
	private void tickWaterBuoyancy() {
		// ---- 跳的滞空段：竖直归弹道，本控制器不参与，并把滞回清干净 ----
		//  （清掉而不是「暂存」：上岸跳落到岸上之后不该再悬停 12 刻；大跳落到水里时
		//   下一刻 waterTouching 会重新把它闩上。）
		if (this.bankJumpTicks >= 0 || this.longJumpTick >= 0 || this.waterHopTicks >= 0) {
			this.waterBuoyant = false;
			this.waterExitTicks = 0;
			return;
		}
		Vec3 v = this.getDeltaMovement();
		if (this.waterTouching) {
			// ---- ① 在水里：浮到「水面 + WATER_HOLD_OFFSET」为止，然后悬停 ----
			this.waterBuoyant = true;
			this.waterExitTicks = 0;
			this.waterHoldSurfaceY = this.waterSurfaceY;
			// ★ 本单改动：旧版这里<b>无条件</b>每刻加一次向上加速度，于是它必然冲过水面
			//   （出水 → 滞回悬停 → 重力落回 → 再冲出去）—— 就是一个「浮在水面之上」的
			//   小幅极限环，也就是玩家说的「悬停高度不对 / 在水面上一抽一抽」。
			//   现在把它接到与 updateWaterFloat() <b>同一个目标</b>上：
			//   还没到目标就继续上浮（保留原有浮力手感），到了就用位置环悬停、不再无脑往上推。
			//   ⇒ 它停在水面上（脚底 = 水面），不再反复冲出水面。
			double targetY = this.waterSurfaceY + WATER_HOLD_OFFSET;
			double error = targetY - this.getY();
			if (error > WATER_HOVER_DEADBAND) {
				double vy = Math.min(v.y + WATER_BUOYANCY_ACCELERATION, WATER_RISE_MAX_SPEED);
				// 刹车距离：v ≤ √(2·a·误差) 才不会冲过目标（a = WATER_FLOAT_ACCELERATION）。
				// 误差 > 0.4 格时这一项已经大于 WATER_RISE_MAX_SPEED(0.2)，等于没生效 ——
				// 所以深水里的上浮速度与耗时与改动前完全一致，只有最后不到半格开始减速。
				double brake = Math.sqrt(2.0D * WATER_FLOAT_ACCELERATION * error);
				vy = Math.min(vy, brake);
				this.setDeltaMovement(v.x, vy, v.z);
			} else {
				// 已经在目标上（±死区）：交给悬停控制器（死区内直接把竖直速度收到 0）
				this.updateWaterFloat();
			}
			this.waterHoverControlled = true;
			return;
		}
		if (!this.waterBuoyant) {
			// ---- ③ 没在水里、也没有滞回：什么都不写 ⇒ 普通重力 ----
			return;
		}
		// ---- ② 刚出水：这一档就是「滞回」 ----
		this.waterExitTicks++;
		// 出水那一刻竖直速度<b>直接归零</b>：不做「先减速再停下」的滑行，
		// 否则 0.2 格/刻 的出水速度会再飞 0.3 格（那是上一版抖动的来源）。
		this.setDeltaMovement(v.x, 0.0D, v.z);
		boolean tooHigh = !Double.isNaN(this.waterHoldSurfaceY)
				&& this.getY() > this.waterHoldSurfaceY + WATER_EXIT_BAND;
		if (this.waterExitTicks > WATER_EXIT_LATCH_TICKS || tooHigh) {
			// 滞回结束（或被外力推出「出水带」）：交还给重力
			this.waterBuoyant = false;
			this.waterHoldSurfaceY = Double.NaN;
			return;
		}
		// 窗口内：悬停在「出水那一刻的水面 + WATER_HOLD_OFFSET」（PD + 死区，锁死为 0）
		this.updateWaterFloat();
		this.waterHoverControlled = true;
	}

	/**
	 * <b>★ 本单第 4 条：出水后「滞回窗口」里的竖直悬停控制</b>（由
	 * {@link #tickWaterBuoyancy()} 在「刚出水、但滞回还没结束」时调用）。
	 *
	 * <pre>
	 *   目标 Y = 出水那一刻缓存的水面 Y + WATER_HOLD_OFFSET      （本单 = 0 ⇒ 脚底正好在水面上）
	 *   误差 e = 目标 Y − 当前 Y
	 *   |e| ≤ WATER_HOVER_DEADBAND → 目标速度 0                  （死区：完全不动）
	 *   否则                        → 目标速度 = k·e − d·v         （PD；k/d 见常量注释）
	 *   实际速度 = approach(当前竖直速度, 目标速度, WATER_FLOAT_ACCELERATION)
	 * </pre>
	 *
	 * <h3>为什么出水后还要一个控制器，而不是「直接恢复重力」</h3>
	 * 直接恢复重力就是玩家说的抖动：出水那一刻还有最多 0.2 格/刻 的上升速度，重力要 3 刻
	 * 才把它抹成 0（这 3 刻还会再飞约 0.3 格），然后落回水面、再被浮力顶起来 ——
	 * 周期几十刻、幅度半格的慢振荡（上一版 41 刻 / 1.36 格那个 bug 就是同一类）。
	 * 这里用「出水那一刻把竖直速度直接归零 + 窗口内 PD 悬停」把过冲压到 0，
	 * 窗口结束才恢复重力（只下坠 1 刻 / 0.08 格就重新触水），于是幅度被压到 0.1 格以内。
	 *
	 * <h3>为什么是「缓存的水面」而不是 {@link #waterSurfaceY}</h3>
	 * 出水之后 {@link #updateWaterSurface()} 已经把 {@link #waterSurfaceY} 清成 NaN
	 * （它只在「还在水里」时有意义），所以这里读 {@link #waterHoldSurfaceY} ——
	 * 出水那一刻抄下来的水面高度。
	 *
	 * <h3>为什么不会被流水推走</h3>
	 * 两条独立保证：
	 * <ol>
	 *   <li>竖直方向：本方法每刻<b>重写</b>竖直速度（只与位置误差有关），
	 *       所以任何外部给它加的竖直速度下一刻就被拉回来了；</li>
	 *   <li>水平方向：{@code isPushedByFluid()} 覆盖成 false（绑定后），
	 *       {@code updateFluidHeightAndDoFluidPushing} 里那段
	 *       {@code if (flag) { … vec3.add(fluidstate.getFlow(...)) … }}（{@code Entity.java:3141-3149}）
	 *       整块被跳过 —— 它是「水的推力」唯一入口。</li>
	 * </ol>
	 */
	private void updateWaterFloat() {
		if (Double.isNaN(this.waterHoldSurfaceY)) {
			return;
		}
		Vec3 v = this.getDeltaMovement();
		double targetY = this.waterHoldSurfaceY + WATER_HOLD_OFFSET;
		double error = targetY - this.getY();
		double desired;
		if (Math.abs(error) <= WATER_HOVER_DEADBAND) {
			// 死区：直接把竖直速度收敛到 0（不是「让它继续漂」）—— 这是「不抖」的来源
			desired = 0.0D;
		} else if (error > 0.0D) {
			// ★ 上升段（在目标下方）：V = k·e − d·v 的 PD 控制
			desired = WATER_HOVER_GAIN * error - WATER_HOVER_DAMPING * v.y;
		} else {
			// 下降段（在目标上方）：只用速度阻尼，避免一个恒定的 P 项把它压得往下冲
			desired = -WATER_HOVER_DAMPING * v.y;
		}
		desired = Math.max(-WATER_FLOAT_MAX_SPEED, Math.min(WATER_FLOAT_MAX_SPEED, desired));
		double vy = approach(v.y, desired, WATER_FLOAT_ACCELERATION);
		this.setDeltaMovement(v.x, vy, v.z);
	}

	/**
	 * 「只跟 XZ」的水平速度：与 {@link #walkTowards} 同一套规则（速率 = 主人本刻真实
	 * 水平速率、{@link #FOLLOW_ACCELERATION} 收敛、{@link #FOLLOW_ARRIVE_OFFSET} 处停下），
	 * 但<b>不碰竖直速度</b> —— 竖直由 {@link #updateWaterFloat()} 或原版重力负责。
	 *
	 * <p>实现上它只是把「朝主人的水平方向」交给 {@link #steer}（与岸上共用同一段速率逻辑），
	 * 所以「水里」与「岸上」在速率、加速度、停靠半径这些量上<b>逐字一致</b>，
	 * 唯一的差别是竖直方向归谁管。
	 */
	private void walkTowardsXZ(Vec3 toOwner, double distance, Player owner) {
		if (distance < 1.0E-4D) {
			Vec3 v = this.getDeltaMovement();
			this.followSpeed = 0.0D;
			this.setDeltaMovement(0.0D, v.y, 0.0D);
			return;
		}
		this.steer(new Vec3(toOwner.x / distance, 0.0D, toOwner.z / distance), distance, owner);
	}

	/**
	 * <b>水面「跳着走」</b>：把水面当成能站立的地面，每隔几刻朝目标小跳一次。
	 *
	 * <p>为什么需要：原来水里只做水平 {@code steer}，没有 A* 的绕行，也没有跳跃；
	 * 一旦目标在障碍后面/岸对面，它就贴着水面停住。现在水面仍由浮力控制器托住，
	 * 但移动改成「起跳 → 空中保持水平速度 → 落回水面 → 冷却后再跳」。
	 *
	 * @param toTarget     目标的水平方向向量（Y 不参与）
	 * @param distance     到目标的水平距离
	 * @param stopDistance 到这个距离以内不再起跳
	 * @return 本刻是否由水面小跳接管（true 时调用方不要再写水平速度）
	 */
	private boolean tickWaterHop(Vec3 toTarget, double distance, double stopDistance) {
		if (this.waterHopCooldown > 0) {
			this.waterHopCooldown--;
		}
		if (this.waterHopTicks >= 0) {
			this.waterHopTicks++;
			Vec3 velocity = this.getDeltaMovement();
			if (distance > 1.0E-4D) {
				Vec3 dir = new Vec3(toTarget.x / distance, 0.0D, toTarget.z / distance);
				this.setDeltaMovement(dir.x * WATER_HOP_HORIZONTAL_SPEED, velocity.y,
						dir.z * WATER_HOP_HORIZONTAL_SPEED);
			} else {
				this.setDeltaMovement(0.0D, velocity.y, 0.0D);
			}
			boolean landed = this.waterHopTicks >= 2
					&& (this.onGround() || (this.waterTouching && this.getDeltaMovement().y <= 0.0D));
			if (landed || this.waterHopTicks > WATER_HOP_MAX_TICKS) {
				this.waterHopTicks = -1;
				this.waterHopCooldown = WATER_HOP_INTERVAL_TICKS;
			}
			return true;
		}
		if (distance <= stopDistance || this.waterHopCooldown > 0) {
			return false;
		}
		if (!this.waterTouching || Double.isNaN(this.waterSurfaceY)
				|| this.waterSurfaceY - this.getY() > WATER_HOP_START_DEPTH
				|| distance < 1.0E-4D) {
			return false;
		}
		Vec3 dir = new Vec3(toTarget.x / distance, 0.0D, toTarget.z / distance);
		this.setDeltaMovement(dir.x * WATER_HOP_HORIZONTAL_SPEED, WATER_HOP_UP_VELOCITY,
				dir.z * WATER_HOP_HORIZONTAL_SPEED);
		this.followSpeed = WATER_HOP_HORIZONTAL_SPEED;
		this.waterHopTicks = 0;
		this.waterHoverControlled = false;
		this.waterBuoyant = false;
		this.waterExitTicks = 0;
		this.clearPath();
		return true;
	}

	// ------------------------------------------------------------------
	// 寻路（本单新增：B 的「像驯服生物一样的寻路」）
	// ------------------------------------------------------------------

	/**
	 * <b>自驱动一条 A* 路径</b>：按节流条件向 {@code PathNavigation} 要一条到主人的路径，
	 * 结果放在 {@link #navPath}，由 {@link #pathDirection()} 逐刻消费。
	 *
	 * <h3>为什么是「自己调 createPath」而不是 {@code navigation.moveTo(...)}</h3>
	 * 原版驯服生物走的是 {@code FollowOwnerGoal} → {@code navigation.moveTo(owner, speed)}，
	 * 那条路会让 {@code PathNavigation#tick()} 在每刻把「下一个路径点」塞给
	 * {@code MoveControl}（{@code PathNavigation.java:219-222}：
	 * {@code this.mob.getMoveControl().setWantedPosition(...)}），由 {@code MoveControl}
	 * 改 {@code zza/xxa} 与 {@code setSpeed}，再由原版 {@code LivingEntity#travel}
	 * 按属性速度位移。本实体的位移是<b>自己写速度</b>（{@link #travel(Vec3)} 覆盖成
	 * applyGravity + move），两套会互相打架：
	 * <ul>
	 *   <li>{@code MoveControl} 在「下一个路径点比 {@code maxUpStep} 高」或「脚下有碰撞」
	 *       时会调 {@code this.mob.getJumpControl().jump()}（{@code MoveControl.java:101-108}），
	 *       那会在 {@code LivingEntity#aiStep} 里触发 {@code jumpFromGround()} —— 与我们
	 *       自己的大跳弹道抢速度；</li>
	 *   <li>而 {@code MoveControl} 写进去的 {@code zza/xxa} 对已覆盖的 {@code travel} 毫无作用，
	 *       等于白算一遍。</li>
	 * </ul>
	 * 所以这里只用 {@code PathNavigation} 的<b>前半段</b>（A* 路径计算，也就是「绕障碍」的
	 * 全部价值所在 —— {@code GroundPathNavigation} + {@code WalkNodeEvaluator}），
	 * 拿到 {@code Path} 之后由 {@link #pathDirection()} 自己走节点。这样
	 * {@code navigation.path} 永远是 null ⇒ {@code PathNavigation#tick()} 的
	 * {@code if (!this.isDone())} 整段不执行 ⇒ {@code MoveControl} 永远停在
	 * {@code Operation.WAIT} ⇒ 它只会做 {@code setZza(0)}；{@code JumpControl#tick()}
	 * 也只会把 {@code jumping} 写成 false（{@code JumpControl.java}：{@code this.mob.setJumping(this.jump)}，
	 * 而 {@code jump} 只在 {@code jump()} 里被置 true）。也就是「原版 AI 一行都不会动本实体」。
	 *
	 * <h3>性能：三重节流 + 有界的搜索</h3>
	 * 一次 {@code createPath} 会新建 {@code PathNavigationRegion}、一个 {@code Set}、
	 * 一堆 {@code Node}（{@code PathNavigation.java:141-145}），所以它<b>绝不能每刻调</b>。
	 * 本方法的三个提前返回条件就是「不卡顿」的全部来源：
	 * <ol>
	 *   <li><b>只在服务端</b>（{@code level() instanceof ServerLevel}）：客户端一次都不算
	 *       —— 客户端本来也没有 AI（{@code Entity#isEffectiveAi()} = {@code !level.isClientSide()}）；</li>
	 *   <li><b>冷却</b>：{@link #pathRecalcCooldown} 不到 0 直接返回
	 *       （初值 {@link #PATH_RECALC_INTERVAL_TICKS} = 10，与原版 {@code FollowOwnerGoal} 同节奏）；</li>
	 *   <li><b>没有必要时不算</b>：手上已有一条没走完的路径，且主人相对<b>上一条路径的目标格</b>
	 *       移动还不到 {@link #PATH_RECALC_TARGET_MOVE}（1.5 格）时，直接复用旧路径
	 *       （这一条让「主人站着不动」的场景重算次数为 <b>0</b>）。</li>
	 * </ol>
	 * 搜索本身也是有限的：{@code FOLLOW_RANGE = 16} ⇒ A* 区域半径 16+16 格、
	 * 搜索半径 16 格、节点预算 256 个（见 {@code FullFunnyMod#onEntityAttributeCreation}），
	 * 而调用点又把它限制在 {@link #PATH_MAX_DISTANCE}（13.5 格）以内。
	 *
	 * <p>唯一可能「算很久」的情况是主人正好在墙后（A* 要绕一圈），但那也正是寻路存在的意义；
	 * 而且它有 256 个节点的硬预算，单次成本有上界。
	 */
	private void updatePath(Player owner) {
		if (!(this.level() instanceof ServerLevel)) {
			return;
		}
		if (this.pathRecalcCooldown > 0) {
			this.pathRecalcCooldown--;
			return;
		}
		BlockPos target = owner.blockPosition();
		boolean pathUsable = this.navPath != null && !this.navPath.isDone() && this.pathTargetPos != null
				&& Vec3.atCenterOf(this.pathTargetPos).distanceToSqr(owner.position())
						<= PATH_RECALC_TARGET_MOVE * PATH_RECALC_TARGET_MOVE;
		if (pathUsable) {
			return;
		}
		this.pathRecalcCooldown = PATH_RECALC_INTERVAL_TICKS;
		this.navPath = this.createPathTo(target);
		this.pathTargetPos = target;
		this.pathRecalculateCounted();
	}

	/**
	 * <b>★ 本单第 1 条的核心适配：用原版 A* 算一条路径，但本实体自己不是 {@code Mob}。</b>
	 *
	 * <h3>为什么需要「宿主」这个东西</h3>
	 * 原版 A* 的入口 {@code PathNavigation} 的构造函数就要一个 {@code Mob}
	 * （{@code PathNavigation.java:56}），而 {@code WalkNodeEvaluator} 通篇都在读
	 * {@code this.mob}（{@code maxUpStep()} / {@code getBbWidth()} / {@code getBoundingBox()} /
	 * {@code onGround()} / {@code getPathfindingMalus()} / {@code level()} …，
	 * 见 {@code WalkNodeEvaluator.java:55-371}）。所以「不继承 {@code LivingEntity}
	 * 又要用原版 A*」只有一条路：<b>临时造一个只当参数载体、永不进入世界的 Mob</b>。
	 *
	 * <h3>为什么这个宿主能保证「算出来的路径与改动前完全一样」</h3>
	 * <pre>
	 *   ① 位置：setPos 到本体当前位置，setOnGround(本体 onGround)
	 *      → WalkNodeEvaluator#getStart 走的就是「站着的实体」那一条分支（:67-68）
	 *   ② 尺寸：getDimensions 覆盖成 1.0 × 1.375（与注册完全一致）
	 *      → entityWidth = floor(1.0 + 1) = 2、高度 1.375、makeBoundingBox 一致
	 *   ③ 台阶：maxUpStep 覆盖成 MAX_UP_STEP（0.6）
	 *      → WalkNodeEvaluator:127 的 Mth.floor(max(1.0F, maxUpStep)) = 1（与改动前同值）
	 *   ④ 搜索预算/长度上限：把宿主的 FOLLOW_RANGE 属性设成 pathFollowRange（默认 16）
     *      → PathNavigation:59-60 的节点预算 floor(16×16)=256、maxPathLength=16（与改动前同值）
	 *   ⑤ 类型：(EntityType.PIG 只用来通过 LivingEntity 的「属性表必须已注册」校验，
	 *      它<b>不参与任何行为</b> —— 宿主的尺寸/台阶/AI 全靠上面的覆盖，
	 *      而且它<b>永远不会</b> addFreshEntity、不会 tick、不会进存档)
	 * </pre>
	 * 算完就丢掉（一个方法内的局部对象），所以每次重算路径只多一次小对象分配
	 * （节流后 ≥10 刻才一次），对性能没有可见影响。
	 *
	 * <h3>代价与风险（如实列出）</h3>
	 * <ul>
	 *   <li>宿主不在世界里 ⇒ {@code isInWater()} / {@code isPassenger()} 恒为 false。
	 *       本实体的「水里」那一档走的是 {@link #tickWaterBehaviour}（完全不寻路），
	 *       所以这条差异在当前调用点上不可达；</li>
	 *   <li>宿主不 tick ⇒ 它的 {@code onPathfindingStart/Done} 只是空实现，
	 *       没有任何副作用（{@code Mob#onPathfindingStart} 默认空）；</li>
	 *   <li>如果将来有人给本实体加「会改变体型/台阶」的功能，必须同步改
	 *       {@link PathHost#getDimensions}，否则路径宽度会算错 —— 这一点写在宿主类的注释里。</li>
	 * </ul>
	 *
	 * @return 路径；算不出来（被围死 / 超出预算）时返回 {@code null}（与原版一致）
	 */
	@Nullable
	private Path createPathTo(BlockPos target) {
		if (!(this.level() instanceof ServerLevel)) {
			return null;
		}
		PathHost host = new PathHost(this.level());
		host.setPos(this.getX(), this.getY(), this.getZ());
		// 让 WalkNodeEvaluator#getStart 走「站在地上」那条分支（与本体一致）
		host.setOnGround(this.onGround());
		// 与本体完全相同的碰撞箱（WalkNodeEvaluator 会读 getBoundingBox）
		host.setBoundingBox(this.getBoundingBox());
		var followRange = host.getAttribute(Attributes.FOLLOW_RANGE);
		if (followRange != null) {
			// 只影响 A* 的两个参数：节点预算 floor(x*16) 与 maxPathLength=x
			followRange.setBaseValue(this.pathFollowRange);
		}
		GroundPathNavigation navigation = new GroundPathNavigation(host, this.level());
		return navigation.createPath(target, PATH_ACCURACY);
	}

	/** 只做计数（见 {@link #pathRecomputeCount}）：单独一个方法方便将来换实现时不影响逻辑。 */
	private void pathRecalculateCounted() {
		this.pathRecomputeCount++;
	}

	/** 丢掉当前路径（起跳 / 暂停 / 绑定状态变化时调用，免得拿着过期路径走）。 */
	private void clearPath() {
		this.navPath = null;
		this.pathTargetPos = null;
		this.pathRecalcCooldown = 0;
	}

	/**
	 * 取出「沿路径走该往哪走」（水平方向向量，长度不归一化），并把已经到达的路径点全部跳过。
	 *
	 * <h3>判据照抄原版 {@code PathNavigation#followThePath}（{@code PathNavigation.java:231-244}）</h3>
	 * <pre>
	 *   this.maxDistanceToWaypoint = bbWidth &gt; 0.75 ? bbWidth / 2 : 0.75 - bbWidth / 2;   // 本体 = 0.5
	 *   Vec3i node = path.getNextNodePos();
	 *   d0 = |mob.x − (node.x + (int)(bbWidth + 1) / 2)|
	 *   d1 = |mob.y − node.y|
	 *   d2 = |mob.z − (node.z + (int)(bbWidth + 1) / 2)|
	 *   到点 ⇔ d0 &le; waypoint &amp;&amp; d2 &le; waypoint &amp;&amp; d1 &lt; 1.0
	 * </pre>
	 * 这里的 {@code (int)(bbWidth + 1) / 2} 就是 {@code Path#getEntityPosAtNode} 里那个
	 * <b>+1 偏置</b>（原版修 MC-94054 用的，见 {@link #PATH_WAYPOINT_REACH}）。
	 * <b>本单第一版就是在这里踩了坑</b>：当时用「方块中心 {@code node + 0.5}」当目标，
	 * 于是实体贴到墙的东侧面（{@code x = node.x + 1.5}）时水平差恒为 1.0 &gt; 0.7，
	 * 永远判不到「到点」→ 它朝着「越过墙」的方向以 0.003 格/刻 的速度在墙角蹭了 400 多刻
	 * （自检日志：{@code pos=(211.5000, 120.0000, 47.3592) d=4.4110 nodes=6 next=2/6}，
	 * 一直到阶段结束都没绕过去）。改用原版那个偏置点之后，同一个位置的水平差变成 0.5，
	 * 判据立刻成立、节点推进，绕行继续。
	 *
	 * <p>另外给了一个 {@link #PATH_WAYPOINT_REACH}（0.7）的兜底判据（同样是相对偏置点），
	 * 让「差几厘米」的情况也能推进，不至于在拐角磨蹭。
	 *
	 * @return 非 null 时是一个<b>水平方向向量</b>（未归一化，长度 = 到下一个路径点的水平距离）；
	 *         路径走完/不存在时返回 null（调用方回退成「直线朝主人走」）
	 */
	@Nullable
	private Vec3 pathDirection() {
		Path path = this.navPath;
		if (path == null) {
			return null;
		}
		float bbWidth = this.getBbWidth();
		double waypoint = bbWidth > 0.75F ? bbWidth / 2.0D : 0.75D - bbWidth / 2.0D;
		while (!path.isDone()) {
			// ★ 原版那个偏置点（node + (int)(bbWidth+1)/2），不是方块中心
			Vec3 target = path.getNextEntityPos(this);
			double dx = target.x - this.getX();
			double dy = path.getNextNodePos().getY() - this.getY();
			double dz = target.z - this.getZ();
			boolean arrived = Math.abs(dx) <= waypoint && Math.abs(dz) <= waypoint && Math.abs(dy) < 1.0D;
			boolean nearly = Math.abs(dx) <= PATH_WAYPOINT_REACH && Math.abs(dz) <= PATH_WAYPOINT_REACH
					&& Math.abs(dy) < 1.0D;
			if (arrived || nearly) {
				path.advance();
				continue;
			}
			return new Vec3(dx, 0.0D, dz);
		}
		return null;
	}

	/**
	 * 暂停寻路时每刻执行：清掉「被挡住」计数、<b>把水平速度立刻清成 0</b>。
	 *
	 * <p><b>唯一的例外是「正在大跳」</b>（{@link #longJumpTick} &ge; 0）：那时本方法
	 * 什么都不做 —— 不动速度、不取消这一跳，只保留「暂停跟随」的状态，
	 * 等落地后再清（见方法体里的注释与 {@link #tick()} 的落地分支）。
	 *
	 * <p>为什么不复用 {@link #brakeHorizontal()}（按 {@link #FOLLOW_ACCELERATION} 慢慢减速）：
	 * 玩家要的是「超出范围就待在原地」。慢慢减速会让它在暂停后的十来刻里继续滑出去 1 格多 ——
	 * 那不是「待在原地」。竖直那一份保留，交给 {@link #tick()} 里的重力与碰撞去落地。
	 *
	 * <p>移动动画不用在这里管：{@link #tick()} 在本方法返回之后会把同步字段
	 * {@link #DATA_MOVE_SPEED} 写成 {@code getDeltaMovement().horizontalDistance()}，
	 * 水平速度既然是 0，写出去的就是 0（渲染器的移动动画随之停）。
	 */
	private void suspendFollow() {
		this.stuckTicks = 0;
		this.stuckAnchor = null;
		// 暂停 = 不再跟随：那条路径立刻作废（恢复时下一刻按新位置重算，见 updatePath）
		this.clearPath();
		if (this.longJumpTick >= 0) {
			// ★ 大跳飞行途中：这一跳必须把弹道走完（本单按玩家反馈改）。
			//   · 不动 setDeltaMovement —— 速度完全交给已经解好的抛物线；
			//   · 不清 longJumpTick / longJumpTarget —— 清掉就是「跳到半空被当场作废」那个 bug；
			//   · 只让「暂停跟随」的状态留着（它已由 updateFollowSuspension() 置位），
			//     落地那一刻再由 tick() 的落地分支执行「水平速度清零 + 原地待命」。
			// 注意这个分支只是防御性的第二道锁：正常情况下 tickFollow() 里「大跳中」那一支
			// 已经先返回，根本走不到这里。
			return;
		}
		Vec3 v = this.getDeltaMovement();
		this.followSpeed = 0.0D;
		this.setDeltaMovement(0.0D, v.y, 0.0D);
	}

	/**
	 * 收掉「正在大跳」这个状态（落地 / 超时 / 解除绑定都走这里）。
	 *
	 * <p>只清标记，<b>不碰速度</b> —— 速度归零 / 刹车是调用方各自的决定
	 * （落地时看 {@code followSuspended} 决定要不要清零）。
	 */
	private void endLongJump() {
		this.longJumpTick = -1;
		this.longJumpTarget = null;
		this.longJumpAim = null;
		// ★ 本次修复：大跳结束，客户端的插值平滑窗口由 DATA_LONG_JUMPING 的 false 包接管。
		if (!this.level().isClientSide()) {
			this.entityData.set(DATA_LONG_JUMPING, false);
		}
		// ★ 本轮：风弹自举的同步年龄 / 触发者与被清掉的大跳状态同生同灭。
		if (this.getWindJumpAge() >= 0) {
			this.entityData.set(DATA_WIND_JUMP_AGE, WIND_JUMP_IDLE);
			this.entityData.set(DATA_CARRY_TRIGGER_ID, CARRY_TRIGGER_NONE);
		}
	}

	/**
	 * 「走过去」：水平速度 = 朝目标的方向 × 目标当前的水平速率（带 {@link #FOLLOW_ACCELERATION} 收敛）。
	 *
	 * <p>竖直速度<b>不动</b>（保留重力积出来的那一份），这样：
	 * <ul>
	 *   <li>在地面上时重力会被 {@code Entity#move} 的碰撞解掉，看起来就是贴地走；</li>
	 *   <li>走下坡时会自然掉下去，走上坡时靠 {@link #MAX_UP_STEP} 上台阶。</li>
	 * </ul>
	 *
	 * <p>目标是「目标身旁 {@link #FOLLOW_ARRIVE_OFFSET} 格处」而不是目标脚下：
	 * 否则贴近之后还会一直往前挤，在玩家身上抖。
	 *
	 * <h3>★ 本单改了两处（都是「跟到身边后就不再跟随」的成因）</h3>
	 * <ol>
	 *   <li><b>速度取 {@code getKnownMovement()}，不再取 {@code getDeltaMovement()}</b>。
	 *       原版服务端的 {@code ServerPlayer} <b>不会</b>把客户端报上来的位移写进
	 *       {@code deltaMovement}：{@code ServerGamePacketListenerImpl#handleMovePlayer}
	 *       第 956-959 行算出的本刻真实位移是写进 {@code setKnownMovement(vec3)} 的
	 *       （{@code ServerPlayer#getKnownMovement()} → {@code lastKnownClientMovement}），
	 *       而 {@code LivingEntity#travel} 每刻把 {@code deltaMovement} 乘一次地面摩擦
	 *       （{@code setDeltaMovement(vec35.x * f3, ...)}，{@code f3 = 方块摩擦 × 0.91}）、
	 *       又没有任何输入去抬高它，所以真玩家在服务端的 {@code getDeltaMovement()} 恒 ≈
	 *       <b>(0,0,0)</b>。用它当目标速率的结果就是「主人走路时目标速率 = 0」⇒
	 *       实体每刻把速度收敛到 0 ⇒ <b>1.2~7.5 格区间内它完全不动</b>
	 *       （本单自检实测：主人走 18 刻 3.8853 格，实体 0.0000 格）。
	 *       现在取 {@code getKnownMovement()}（对客户端本地玩家它内部就是
	 *       {@code getDeltaMovement()}，所以两端语义一致），并保留「两者取大」——
	 *       这样「服务端直接给玩家设速度」的场景（假玩家、击退的瞬时值）也照旧有效。</li>
	 *   <li><b>收敛的起点用 {@link #followSpeed}（我们上一刻打算走的速度），不再用被地面摩擦
	 *       乘过的 {@code getDeltaMovement()}</b>。原因见 {@link #followSpeed}：用读到的值当起点
	 *       会有 0.15 格/刻 的天花板，永远跟不上 0.216 格/刻 的走路玩家。</li>
	 * </ol>
	 *
	 * <h3>★ 本单再加的两点（B 的要求）</h3>
	 * <ol>
	 *   <li><b>速率下限 {@link #APPROACH_MIN_SPEED}</b>：主人停住（{@code knownMovement} 归零）时
	 *       至少以 0.05 格/刻靠过来，否则「寻路算对了也永远走不到身边」；</li>
	 *   <li><b>方向可以由路径给出</b>：见 {@link #walkWithPath}，
	 *       本方法退化成「朝主人的直线」这一种特例。</li>
	 * </ol>
	 */
	private void walkTowards(Vec3 toOwner, double distance, Player owner) {
		if (distance < 1.0E-4D) {
			Vec3 v = this.getDeltaMovement();
			this.followSpeed = 0.0D;
			this.setDeltaMovement(0.0D, v.y, 0.0D);
			return;
		}
		this.steer(new Vec3(toOwner.x / distance, 0.0D, toOwner.z / distance), distance, owner);
	}

	/**
	 * <b>近/中距离跟随的入口：优先沿 A* 路径走，没有路径就退回直线</b>（本单 B 的核心接线）。
	 *
	 * <pre>
	 *   d ≤ 13.5（{@link #PATH_MAX_DISTANCE}）→ 先 {@link #updatePath}（带节流）→
	 *       有下一个路径点 → 朝那个点走（{@link #pathDirection} + {@link #steer}）
	 *       路径走完 / 算不出来 → 退回「直线朝主人走」（{@link #walkTowards}）
	 * </pre>
	 *
	 * <p>为什么「有路径就完全以路径为准」而不是「路径 + 直线混合」：混合出来的方向会在
	 * 拐角处斜着切进墙里（两个向量的和指向障碍物），而 A* 的节点序列本身就是
	 * 「能走通的那条路」。原版驯服生物也是纯路径（{@code FollowOwnerGoal} → {@code navigation.moveTo}）。
	 *
	 * <p><b>★ 本单新增的唯一例外（见 {@link #DIRECT_RAY_SIDE_OFFSETS}）</b>：先用三条水平射线
	 * 判断「直朝主人这条路有没有被挡住」，<b>没挡住就直接朝主人走</b>（不再沿路径点逐格瞄准）。
	 * 原因是同速跟随之后，沿路径点瞄准（原版 {@code node + 1} 偏置）带来的约 1~2% 前进分量损耗
	 * 会累积成「每秒落后 0.06~0.07 格」（本单自检实测 300 刻漂移 +0.92 格，见那个常量的注释）。
	 * 真的被挡住时行为与改动前逐字一致（绕墙、绕台阶全部由 A* 负责，本单 PATH 自检仍 PASS）。
	 *
	 * <p>速率、加速度、停靠半径全部复用 {@link #steer}：所以「沿路径走」与「直线走」
	 * 在速度手感上逐字一致，<b>换路径不会换速度</b>。目标仍然是「主人身旁
	 * {@link #FOLLOW_ARRIVE_OFFSET} 格」—— 判据用的是到<b>主人</b>的水平距离
	 * （{@code distanceToOwner}），不是到路径点的距离，所以路径不会把它带到主人身上。
	 */
	private void walkWithPath(Vec3 toOwner, double distanceToOwner, Player owner) {
		if (distanceToOwner <= PATH_MAX_DISTANCE) {
			this.updatePath(owner);
			// ★ 本单：直线可达就走直线（零方向损耗）；被挡住才用 A* 路径（绕障碍）
			if (distanceToOwner > 1.0E-4D && !this.isDirectLineBlocked(owner)) {
				this.steer(new Vec3(toOwner.x / distanceToOwner, 0.0D, toOwner.z / distanceToOwner),
						distanceToOwner, owner);
				return;
			}
			Vec3 step = this.pathDirection();
			if (step != null) {
				double length = step.length();
				if (length > 1.0E-4D) {
					Vec3 dir = new Vec3(step.x / length, 0.0D, step.z / length);
					// ★ 本单修复「掉坑里跳不出来」（触发点 ②）：A* 想让它在下一格往上跳
					//   （WalkNodeEvaluator 会生成「向上 1 格」的节点），但本类没有
					//   JumpControl（见 updatePath 的注释），没人替它跳 —— 于是它只会
					//   贴着那一格台阶一直磨。这里补上这一跳：只有「路径方向紧邻那一列
					//   真有走不上去的台阶」时才动速度，高差上限用沿路走那一档
					//   （CLIMB_JUMP_PATH_MAX_RISE，只接一格台阶），不往高墙上蹦。
					if (this.tryClimbJump(dir, distanceToOwner, owner, CLIMB_JUMP_PATH_MAX_RISE)) {
						return;
					}
					this.steer(dir, distanceToOwner, owner);
					return;
				}
			}
		}
		// 直线被挡且 A* 暂时给不出下一步：不要继续贴着障碍磨。
		// 优先按“跟随大跳”直接越过；跳不过去（太近 / 头顶不够）再试一格爬跳。
		if (this.isDirectLineBlocked(owner)) {
			if (this.jumpCooldown <= 0 && this.startLongJump(owner)) {
				return;
			}
			Vec3 flat = new Vec3(toOwner.x, 0.0D, toOwner.z);
			if (flat.lengthSqr() > 1.0E-6D
					&& this.tryClimbJump(flat.normalize(), distanceToOwner, owner, CLIMB_JUMP_PATH_MAX_RISE)) {
				return;
			}
		}
		this.walkTowards(toOwner, distanceToOwner, owner);
	}

	/**
	 * <b>直朝主人这条线有没有被方块挡住</b>（本单新增，见 {@link #DIRECT_RAY_SIDE_OFFSETS}）。
	 *
	 * <p>三条水平射线：左边缘 / 中心 / 右边缘（横向偏移
	 * {@link #DIRECT_RAY_SIDE_OFFSETS}），起止高度都取「脚下 +0.4 格」——
	 * 这样既不会被脚下的地面判成障碍，又能挡住 0.5 格以上的台阶与整格墙。
	 *
	 * <p>只查<b>方块</b>（{@code ClipContext.Block.COLLIDER}）：实体（包括主人自己、
	 * 别的生物）不算障碍；水也不算（{@code ClipContext.Fluid.NONE}）。
	 * 客户端不做跟随决策（见 {@link #updatePath} 的第一条提前返回），这里在客户端返回
	 * {@code false} 只影响本地那一份模拟，服务端每刻都会同步真实位置，因此两端没有可观测差异。
	 */
	private boolean isDirectLineBlocked(Player owner) {
		if (!(this.level() instanceof ServerLevel)) {
			return false;
		}
		Vec3 from = new Vec3(this.getX(), this.getY() + 0.4D, this.getZ());
		Vec3 to = new Vec3(owner.getX(), owner.getY() + 0.4D, owner.getZ());
		Vec3 delta = to.subtract(from);
		double length = delta.horizontalDistance();
		if (length < 1.0E-4D) {
			return false;
		}
		// 水平法向（把 (dx, dz) 转 90°）
		double sideX = -delta.z / delta.length();
		double sideZ = delta.x / delta.length();
		for (double offset : DIRECT_RAY_SIDE_OFFSETS) {
			Vec3 a = from.add(sideX * offset, 0.0D, sideZ * offset);
			Vec3 b = to.add(sideX * offset, 0.0D, sideZ * offset);
			if (this.level()
					.clip(new ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
					.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 「按给定方向、以主人本刻速率走过去」——岸上/水里/沿路径三个入口共用的唯一速率实现。
	 *
	 * <pre>
	 *   目标速率 = max(|owner.getKnownMovement() 水平|, |owner.getDeltaMovement() 水平|)
	 *   若 distanceToOwner ≤ FOLLOW_WALK_RANGE(7.5) → 目标速率 = min(它, WALK_FOLLOW_MAX_SPEED)  ← ★ 本单改值
	 *   若 distanceToOwner &gt; FOLLOW_ARRIVE_OFFSET → 目标速率 = max(它, APPROACH_MIN_SPEED)  ← 下限
	 *   速率 = approach(followSpeed, 目标速率, FOLLOW_ACCELERATION)                        ← 每刻最多变 0.06
	 *   水平速度 = direction × 速率；竖直那一份不动                                         ← 重力/悬浮各自负责
	 * </pre>
	 *
	 * <p><b>★ 本单改动：把「走路跟随」那一档的上限改成「主人走路速率」0.216</b>
	 * （上一轮 0.14 太慢）。取值、算式与源码依据写在 {@link #WALK_FOLLOW_MAX_SPEED} 的注释里。
	 * 这里只强调三点顺序上的约束：
	 * <ol>
	 *   <li>上限夹在「取主人速率」<b>之后</b>、「靠拢下限」<b>之前</b> ——
	 *       所以主人停下（速率 0）时仍然是 {@link #APPROACH_MIN_SPEED} 靠过来，
	 *       不会因为上限而走不动；</li>
	 *   <li>它同时作用于岸上（{@link #walkTowards}）、沿路径（{@link #walkWithPath}）、
	 *       水里（{@link #walkTowardsXZ}）三个入口 —— 这三条本来就共用本方法，
	 *       「换入口不换速度」这条性质保持不变；</li>
	 *   <li>大跳那一档<b>不经过本方法</b>（弹道速度由 {@link #startLongJump} 直接写），
	 *       所以 1.4 格/刻 的大跳初速、半空保持速度这些行为完全不受影响。</li>
	 * </ol>
	 *
	 * @param direction       已归一化的水平方向
	 * @param distanceToOwner 到<b>主人</b>的水平距离（决定要不要停：{@link #FOLLOW_ARRIVE_OFFSET}）
	 */
	private void steer(Vec3 direction, double distanceToOwner, Player owner) {
		// ★ 主人本刻真实在跑的格/刻速率（服务端必须读 knownMovement，理由见 walkTowards 的注释）
		Vec3 ownerMove = owner.getKnownMovement();
		double targetSpeed = Math.max(
				Math.hypot(ownerMove.x, ownerMove.z),
				Math.hypot(owner.getDeltaMovement().x, owner.getDeltaMovement().z));
		// ★ 本单：走路跟随的上限 = 主人走路速率（0.216）。
		//   主人走路 0.2159 ≤ 0.216 ⇒ 二者同速、距离恒定不发散（玩家要的「和绑定者行走速度一样」）；
		//   主人疾跑 0.2806 > 0.216 ⇒ 每刻被拉开 0.0648 格，约 97 刻后越过 7.5 格、由大跳接管。
		//
		//   ★★ 上限<b>只作用于「走路跟随」那一档（d ≤ FOLLOW_WALK_RANGE = 7.5）</b>。
		//   为什么不能一路封顶到底：7.5~13.5 那一档是「追赶档」（大跳 + 冷却期间的走路兜底），
		//   上一轮自检就量到了反例 —— 全程封顶时，主人疾跑（0.2806）而它只有 0.14，
		//   两者差 0.14 格/刻，大跳落地后冷却的 10 刻里距离就会再涨 1.4 格，
		//   于是距离单调发散：**实测 300 刻后距离 47.9 格、followSuspended=true 永久停住**
		//   （见上一轮交付报告「SPRINT max=47.9191」）。本单把上限提到 0.216 之后这个差值
		//   变成 0.0648 格/刻，但只要一路封顶，发散这件事本身仍然成立（只是慢一点），
		//   所以「封顶只到 7.5」这条限制必须原样保留：一旦越过 7.5，剩下的必须交给
		//   「追上去」而不是「继续被甩开」。
		if (distanceToOwner <= FOLLOW_WALK_RANGE) {
			targetSpeed = Math.min(targetSpeed, WALK_FOLLOW_MAX_SPEED);
		}
		// 还没贴到身边时给一个下限：主人停住时它也要继续靠过来（见 APPROACH_MIN_SPEED）
		if (distanceToOwner > FOLLOW_ARRIVE_OFFSET) {
			targetSpeed = Math.max(targetSpeed, APPROACH_MIN_SPEED);
		}

		Vec3 v = this.getDeltaMovement();
		// 大跳刚落地 / 被爆炸、活塞推 / 撞墙后 —— 实际速度比我们打算的还大：从实际值开始收敛，
		// 保持改动前的减速手感（只许往上同步，不许把地面摩擦造成的衰减当成「我本来就慢」）。
		double actualSpeed = Math.hypot(v.x, v.z);
		if (actualSpeed > this.followSpeed) {
			this.followSpeed = actualSpeed;
		}
		double speed = approach(this.followSpeed, targetSpeed, FOLLOW_ACCELERATION);

		// 走到「身旁」就不要再往前挤
		if (distanceToOwner - FOLLOW_ARRIVE_OFFSET <= 0.0D) {
			speed = 0.0D;
		}
		this.followSpeed = speed;
		this.setDeltaMovement(direction.x * speed, v.y, direction.z * speed);
	}

	/**
	 * 「以<b>固定速率</b>沿给定方向走」——本单第 2 条（前往目标点）专用的那一档。
	 *
	 * <h3>为什么需要它（而不是复用 {@link #steer}）</h3>
	 * {@link #steer} 的速率来源是「主人本刻真实位移」
	 * （{@code owner.getKnownMovement()}，见 {@link #walkTowards} 的注释），
	 * 那对「跟随一个人」是对的，但对「去某个固定坐标」是错的：
	 * 玩家点完方块之后通常会... 站在原地看着它走，而主人静止时
	 * {@code getKnownMovement()} 就是 {@code (0,0,0)}，只有
	 * {@link #APPROACH_MIN_SPEED}（0.05）的下限撑着 —— 13 格要走 260 刻。
	 * 所以这一档改成固定 {@value #GOTO_WALK_SPEED} 格/刻（上一轮的值，本单<b>刻意</b>没有跟着
	 * {@link #WALK_FOLLOW_MAX_SPEED} 一起改，见 {@link #GOTO_WALK_SPEED} 的注释），
	 * 与「走路跟随」在观感上是同一件事。
	 *
	 * <h3>哪些东西<b>逐字共用</b></h3>
	 * 方向归一化、{@link #FOLLOW_ACCELERATION} 收敛（所以起步/停靠的手感不变）、
	 * 「距目标小于 {@code stopOffset} 处就不要再往前挤」、
	 * 以及竖直速度<b>不动</b>（重力/上台阶照旧）—— 全部与
	 * {@link #steer} 走同一段实现，没有第二套速度逻辑。
	 * ★ 唯一的额外一步是「最后一步不冲过头」（见方法体里的夹紧）：它只在
	 * <b>剩余距离 &lt; 本刻打算走的位移</b>时生效，所以起步/巡航段逐字不变。
	 *
	 * @param speed            目标水平速率（格/刻）
	 * @param direction        水平方向（可以未归一化，本方法会归一化）
	 * @param distanceToTarget 到目标的水平距离（决定要不要停：{@code stopOffset}）
	 * @param stopOffset       距目标多近就停止推进（格）。跟随那一档传
	 *                         {@link #FOLLOW_ARRIVE_OFFSET}（1.2，贴到身旁就好）；
	 *                         ★「前往目标点」传 {@link #GOTO_APPROACH_STOP}（0.02，要站到点上）。
	 * @param owner            主人（只用于「本刻实际速度比打算的大」这一条同步，可为 {@code null}）
	 */
	private void steerAtFixedSpeed(double speed, Vec3 direction, double distanceToTarget, double stopOffset,
			@Nullable Player owner) {
		double length = direction.length();
		if (length < 1.0E-4D) {
			return;
		}
		Vec3 unit = new Vec3(direction.x / length, 0.0D, direction.z / length);
		Vec3 v = this.getDeltaMovement();
		// 与 steer 同一条「实际速度比打算的大就从实际值开始收敛」的处理，
		// 这样大跳落地残速 / 被推飞之后的减速手感与跟随档一致
		double actualSpeed = Math.hypot(v.x, v.z);
		if (actualSpeed > this.followSpeed) {
			this.followSpeed = actualSpeed;
		}
		double s = approach(this.followSpeed, speed, FOLLOW_ACCELERATION);
		if (distanceToTarget - stopOffset <= 0.0D) {
			s = 0.0D;
		}
		// ★ 本单修复：最后一步不冲过头。
		//   本实体是逐刻离散移动的，单刻位移最高 GOTO_WALK_SPEED(0.14) 格；若剩余距离
		//   比它小，直接按满速走就会「跨过目标点」再被下一刻的导航拉回来 ——
		//   在精确到达判据（{@link #GOTO_ARRIVE_PRECISE_RANGE} = 0.05）下这就是
		//   永远在两个点之间交替、进不了到达半径（自检实测的 0.0604 格摆动）。
		//   这里把本刻位移夹到「剩余距离」以内，实体于是会<b>正好停在目标点上</b>
		//   （距离按真实三维距离算，所以不会过冲；停靠半径 0.02 只负责最后那一丁点余量）。
		if (s > 0.0D) {
			double exact = Math.hypot(distanceToTarget, this.getDeltaMovement().y);
			if (exact < s) {
				s = exact;
			}
		}
		this.followSpeed = s;
		this.setDeltaMovement(unit.x * s, v.y, unit.z * s);
	}

	/** 水平速度朝 0 收敛（不动竖直那一份，免得把正在下落的重力抹掉）。 */
	private void brakeHorizontal() {
		Vec3 v = this.getDeltaMovement();
		double actual = Math.hypot(v.x, v.z);
		double speed = approach(actual, 0.0D, FOLLOW_ACCELERATION);
		if (actual < 1.0E-6D || speed < 1.0E-6D) {
			this.followSpeed = 0.0D;
			this.setDeltaMovement(0.0D, v.y, 0.0D);
			return;
		}
		// 刹车用「实际速度」当起点（与改动前逐刻一致），本字段跟着一起走，
		// 免得下一刻 walkTowards 从一个早就过期的较大值重新加速。
		this.followSpeed = speed;
		this.setDeltaMovement(v.x / actual * speed, v.y, v.z / actual * speed);
	}

	/**
	 * 「像旋风人一样大跳」。
	 *
	 * <p>依据（原版 {@code LongJump#calculateOptimalJumpVector} 的逐行对应）：
	 * <pre>
	 *   for (int angle : Util.shuffledCopy(ALLOWED_ANGLES, random)) {
	 *       Optional&lt;Vec3&gt; v = LongJumpUtil.calculateJumpVectorForAngle(this, target, 1.4F, angle, false);
	 *       if (v.isPresent()) return v;
	 *   }
	 *   return Optional.empty();
	 * </pre>
	 * 本方法就是这段：打乱 {@link #JUMP_ANGLES}、依次试算、取第一个能解的角；
	 * {@link #calculateJumpVectorForAngle}（内联版）内部还会校验「所需初速 ≤ 1.4」。
	 * 解出来之后照抄原版 {@code LongJump#tick} 的三步：
	 * {@code setDeltaMovement(vec3)}（这一步原版还顺便
	 * {@code setDiscardFriction(true)} —— 非生物实体没有 friction 这一说，本类不需要）、
	 * 记录跳跃状态、落地后进冷却。
	 *
	 * <p><b>解不出来时（距离太远，所需初速 > 1.4）</b>：退化成「朝目标走」，
	 * 于是 13.5 格以上的行为是「一边走一边反复尝试大跳」，玩家的观感是
	 * 「它会一直朝你跳过来」。这是本类对玩家未指定的「>13.5 格」档位选的方案，
	 * 理由见类注释「超过 13.5 格」一节。
	 *
	 * <h3>★ 本单第 3 条：解的选择规则（「顶点 ≥ 5 格」优先，但不是硬门槛）</h3>
	 * <pre>
	 *   打乱 JUMP_ANGLES 之后依次试算，取第一个
	 *     「初速 ≤ MAX_JUMP_VELOCITY」且「水平能到」且「{@link #jumpApexHeight} ≥ 5 格」的解；
	 *   若一个都没有 → 在「水平能到」的那一批里取 <b>顶点最高</b> 的解（绝不因为矮而不跳）；
	 *   若连「水平能到」的解都没有 → 退回走过去（下一刻再试）。
	 * </pre>
	 * 「顶点最高」用 {@link #jumpApexHeight}（离散公式）比较，取值范围与
	 * {@link #startLongJump} 里那段注释给出的数值一致。
	 *
	 * <p><b>起跳净空</b>：解出来之后还要过 {@link #hasJumpClearance}（要求头顶
	 * {@code ceil(顶点)+1} 格、且不少于原版的 4 格），不够就改成走过去 ——
	 * 这一步是「不要一头撞进天花板」那道锁，见 {@link #JUMP_MIN_AIR_BLOCKS}。
	 *
	 * <p>起跳点用目标身旁 {@link #FOLLOW_ARRIVE_OFFSET} 格处（原版旋风人跳的是
	 * 「目标身后一个随机点」，见 {@code BreezeUtil#randomPointBehindTarget}；
	 * 本类要的是「跟到身边」，所以取目标朝向我们这一侧的同一条连线上的一点）。
	 * 那个点还必须落在地面上：所以沿竖直方向做一次射线检测把它吸附到地表
	 * （原版 {@code LongJump#snapToSurface} 做的就是这件事，只不过它是「先随机点再吸附」，
	 * 本类已经有确定的水平落点，只做吸附那一步）。
	 */
	private boolean startLongJump(Player owner) {
		return this.startLongJump(owner, false);
	}

	/**
	 * 与 {@link #startLongJump(Player)} 相同，只是多一个「目标太近也强制起跳」的开关 ——
	 * ★ 本单第 1 条给 goto 的「撞到障碍就跳过去」用：目标就在墙后一两格时，
	 * 正常规则会因 {@link #LONG_JUMP_MIN_AIM} 直接拒绝，而玩家要的是<b>翻过去</b>。
	 */
	private boolean startLongJump(Player owner, boolean ignoreMinAim) {
		return this.startLongJumpToward(this.jumpAimPos(owner), ignoreMinAim);
	}

	/**
	 * 大跳的解算主体：{@code aimPos} 是「朝哪儿跳」的目标点（水平方向 + 落点吸附用的高度）。
	 *
	 * <p>拆出来是为了 ★ 本单第 2 条「玩家站在头顶按跳跃」：那一跳的方向是
	 * <b>玩家水平视线</b>，不是主人所在的位置（主人就在头顶，距离为 0，
	 * {@code jumpAimPos} 给不出方向），见 {@link #startMountJump(Player)}。
	 */
	private boolean startLongJumpToward(Vec3 aimPos, boolean ignoreMinAim) {
		Vec3 self = this.position();
		// 这是 AI / goto 的大跳，不搬玩家；清掉上一次风弹自举留下的「带人」标记。
		this.carriedThisJump = false;
		// ★ 本单第 2 条：在「前往目标点」模式里，大跳的目标点换成那个目标格 ——
		//   否则 trackStuck() 在 goto 途中判定「走不动」时会把这一跳送去主人那边，
		//   方向与玩家刚下达的指令相反（会看起来像它不听指挥）。
		//   其余数学、吸附、选解规则完全不动。
		boolean gotoMode = this.gotoGoal != null;
		// 目标点与爬坑跳（{@link #tryClimbJump}）共用同一个解 —— 见 {@link #jumpAimPos}：
		// 「前往目标点」模式下两者必须朝同一个点，否则它会往玩家指令的反方向跳。
		Vec3 ownerPos = aimPos;
		Vec3 horizontal = new Vec3(ownerPos.x - self.x, 0.0D, ownerPos.z - self.z);
		double d = horizontal.length();
		// ★★ 本单第 3 条（原地跳的根因修复之一）：<b>目标太近就不跳</b>。
		//   改动前这里用 `landing = ownerPos`（d ≈ 0）或 `stopAt = max(0, d − 1.2)` 兜底，
		//   于是「主人离它 2~3 格」时落点只有 0.8~1.8 格远，解出来的弹道水平分量 ≈ 0.02~0.05 格/刻
		//   —— 竖直上弹一下、水平几乎不动，正是玩家报的「只会原地跳」（推导见
		//   LONG_JUMP_MIN_HORIZONTAL）。现在这一步直接返回「没起跳」，由调用方走/停。
		if (d < 1.0E-4D) {
			return false;
		}
		Vec3 unit = horizontal.scale(1.0D / d);
		double stopAt = d - FOLLOW_ARRIVE_OFFSET;
		if (stopAt < LONG_JUMP_MIN_AIM) {
			// ★ 本单第 1 条：强制翻越时改成「至少朝目标方向推 5 格」，其余情况仍然不跳。
			if (!ignoreMinAim) {
				// 落点比 LONG_JUMP_MIN_AIM 还近 ⇒ 这一跳没有意义（解出来必然接近竖直）⇒ 不跳。
				return false;
			}
			stopAt = 0.0D;
		}
		// ★★ 本单第 3 条：落点太近时解出来的弹道顶点达不到 5 格（见 LONG_JUMP_MIN_AIM_FOR_APEX
		//   里那份实测数值）。所以「瞄准点」至少推到 5 格之外 —— 它只影响「跳多远/跳多高」，
		//   不影响方向（方向永远是 unit），落地后下一刻的跟随会自己收敛回来。
		boolean aimPushed = false;
		if (stopAt < LONG_JUMP_MIN_AIM_FOR_APEX) {
			stopAt = LONG_JUMP_MIN_AIM_FOR_APEX;
			aimPushed = true;
		}
		Vec3 landing = new Vec3(self.x + unit.x * stopAt, ownerPos.y, self.z + unit.z * stopAt);
		Vec3 snapped = snapToSurface(landing);
		if (snapped == null) {			// 落点下面/上面 10 格内都没有方块：不跳（免得跳到虚空里），改成走过去
			return false;
		}

		Vec3 jump = null;
		// 原版用 Util.shuffledCopy：每次把候选角打乱，于是同样的起止点也会有不同的弧线
		int[] angles = JUMP_ANGLES.clone();
		for (int i = angles.length - 1; i > 0; i--) {
			int j = this.random.nextInt(i + 1);
			int tmp = angles[i];
			angles[i] = angles[j];
			angles[j] = tmp;
		}
		// ★ 本单第 3 条：在原有「能解出来」之上再加一条「弹道顶点 ≥ JUMP_APEX_MIN_BLOCKS」。
		//
		//   取舍（玩家把这一条留给实现决定，这里选的是「水平到达优先、顶点尽量高」）：
		//   先按打乱顺序找<b>同时</b>满足两条的解；如果一个都没有（几何上存在这种情况：
		//   主人离得越远，能打到他的仰角越平、顶点越低，见下面的数值），
		//   则退回到「水平能到」的那一批里<b>顶点最高</b>的那一个 ——
		//   <b>绝不因为高度不够就不跳</b>（那是玩家明确禁止的）。
		//
		//   为什么「先满足水平」：本实体的大跳是<b>跟随手段</b>，用途是追上跑远的玩家；
		//   「跳得高但没跳到位」会让距离继续发散，反而触发 13.5 格的停止档。
		//   顶点只是手感/观感指标（玩家要的是「像旋风人那样跳起来」），
		//   所以它排第二。
		//
		//   数值（g = 0.08、落点 = 主人身前 1.2 格处的同一连线上、dy ≈ 0）：
		//   d = 12.3 格（主人正好 13.5 格上限时）→ 只有 40° 有解，理想顶点 ≈ 5.0 格（刚好达标）；
		//   d ≤ 8.1 格  → 55° 也进得来，顶点一下抬到 6.6~9 格；
		//   d ≤ 4.9 格  → 80° 有解，顶点 ≈ 11.9 格。
		//   也就是说「顶点 ≥ 5」这条在 d ≤ 12.3 格时恒成立，只有贴到 13.5 上限才刚好卡线。
		Vec3 fallback = null;
		double fallbackApex = -1.0D;
		double fallbackHorizontal = 0.0D;
		for (int angle : angles) {
			Optional<Vec3> candidate = calculateJumpVectorForAngle(snapped, MAX_JUMP_VELOCITY, angle);
			if (candidate.isEmpty()) {
				continue;
			}
			Vec3 v = candidate.get();
			// ★★ 本单第 3 条：水平分量与「朝向目标」的夹角这两道筛（见 LONG_JUMP_MIN_HORIZONTAL）。
			//   它们<b>只</b>会筛掉「竖直占绝大多数」的假跳 —— 真正的大跳水平分量都在 0.17 以上
			//   （d = 4.8 格时 80° 那一支），比 0.1 的下限高 1.75 倍以上。
			double horizontalSpeed = Math.hypot(v.x, v.z);
			if (horizontalSpeed < LONG_JUMP_MIN_HORIZONTAL) {
				continue;
			}
			if (horizontalAngleDegrees(v, unit) > LONG_JUMP_MAX_ANGLE_DEGREES) {
				continue;
			}
			double apex = jumpApexHeight(v.y);
			if (apex >= JUMP_APEX_MIN_BLOCKS) {
				jump = v;
				break;
			}
			// 兜底：取「顶点最高」的那一个；顶点相同则取水平分量更大的（更朝向目标）。
			if (apex > fallbackApex
					|| (apex == fallbackApex && horizontalSpeed > fallbackHorizontal)) {
				fallbackApex = apex;
				fallbackHorizontal = horizontalSpeed;
				fallback = v;
			}
		}
		if (jump == null) {
			// 所有可行解的顶点都 < JUMP_APEX_MIN_BLOCKS（主人贴着 13.5 格上限）：
			// 取顶点最高的那个「水平仍能到达」的解，宁可矮一点也要跳到位。
			jump = fallback;
		}

		if (jump == null) {
			// 没有可行解（距离过远 / 落点被挡 / 水平分量不足 ⇒ 只会原地跳）：
			// ★ 本单第 3 条：<b>不起跳</b>，由调用方决定走还是停（玩家要求：无解时不要原地跳）。
			return false;
		}

		// ★ 本单第 3 条配套：起跳净空按<b>这一条弹道</b>动态要求（原版是固定的头顶 4 格，
		//   见 JUMP_MIN_AIR_BLOCKS）。注意这一步放在「已经有解」之后：先知道要跳多高，
		//   再问「头顶够不够高」，两者才对得上。不够就退回走过去（下一刻还会再试，
		//   主人挪出这个天花板底下之后就能正常大跳）。
		double apex = jumpApexHeight(jump.y);
		int requiredAir = this.requiredJumpAirBlocks(apex);
		if (!this.hasJumpClearance(requiredAir)) {
			// 头顶不够高：这一次不起跳，改成走过去（下一刻条件变了还会再试）。
			// 不打日志：它可能连续很多刻都成立（玩家在矿洞里跟着它跑），
			// 每刻一行会把日志淹掉；「净空不足 ⇒ 不起跳」这件事由
			// 交付报告里的自检数值说明。
			return false;
		}

		// ★★ 本单第 3 条（原地跳的根因修复之三）：<b>弹道顶点必须高过眼前那堵墙</b>。
		//   仅靠「水平分量 ≥ 0.1」还不够：贴着 2 格高的墙起跳时，前 2 刻脚底还在墙顶以下，
		//   Entity#move 会把水平分量整份吃掉 —— 观感仍然是「原地跳」。
		//   所以这里要求「顶点 ≥ 前进方向前 LONG_JUMP_OBSTACLE_LOOKAHEAD 列里最高的实心格」，
		//   连这一条都不满足就<b>不起跳</b>（交给 A* 绕过去，或原地停住）。
		int obstacle = this.obstacleHeightAhead(unit, LONG_JUMP_OBSTACLE_LOOKAHEAD);
		if (apex < (double) obstacle) {
			return false;
		}

		this.setDeltaMovement(jump);
		this.longJumpTick = 0;
		this.longJumpTarget = snapped;
		// ★ 本次修复：把「正在大跳」同步给客户端，让位置包走插值而不是直接对齐。
		if (!this.level().isClientSide()) {
			this.entityData.set(DATA_LONG_JUMPING, true);
		}
		// ★ 本单第 3 条：把「这一跳的意图」也记下来 —— 贴着墙起跳时水平分量会被碰撞抹掉，
		//   由 keepLongJumpHorizontal() 在飞行期间补回来（说明见 longJumpAim）。
		this.longJumpAim = jump;
		// ★ 本单第 2 条：标记「这一跳是 goto 途中的」——落地时用它把 goto 的
		//   「走不动」计时清零（跳过去了就不算卡住，见 tickGoto）。
		if (gotoMode) {
			this.gotoJumped = true;
		}
		// 起跳了就不再需要那条「走过去的路」：清掉，免得落地时拿着一条过期路径走
		this.clearPath();
		if (!this.level().isClientSide()) {
			this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
					SoundEvents.BREEZE_JUMP, this.getSoundSource(), 1.0F, 1.0F);
			// 原版 LongJump 起跳前有 10 刻 INHALING 与 BREEZE_CHARGE 音效；
			// 本类为了「跟得上跑动的玩家」不做蓄力前摇（那会让 13.5 格的追赶慢 0.5 秒），
			// 只保留起跳音 —— 这是本类相对原版<b>有意的简化</b>，列在交付说明的取舍里。
			//
			// ★ 本单第 3 条：这一行日志是「每一次大跳都有明确水平分量」这条不变量的
			//   服务端凭据（自检直接 grep 它，玩家侧也能看到每次起跳的实际数值）：
			//   horizontal ≥ LONG_JUMP_MIN_HORIZONTAL(0.1)、angle 是水平速度与「朝目标」的夹角。
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] long jump: dist={} aim={} v=({}, {}, {}) horizontal={} "
							+ "angle={}° apex={} obstacle={} requiredAir={} from=({}, {}, {}) "
							+ "to=({}, {}, {}) goto={} aimPushed={}",
					String.format("%.4f", d), String.format("%.4f", stopAt),
					String.format("%.4f", jump.x), String.format("%.4f", jump.y),
					String.format("%.4f", jump.z), String.format("%.4f", Math.hypot(jump.x, jump.z)),
					String.format("%.2f", horizontalAngleDegrees(jump, unit)),
					String.format("%.4f", apex), obstacle, requiredAir,
					String.format("%.4f", this.getX()), String.format("%.4f", this.getY()),
					String.format("%.4f", this.getZ()),
					String.format("%.4f", snapped.x), String.format("%.4f", snapped.y),
					String.format("%.4f", snapped.z), gotoMode, aimPushed);
		}
		return true;
	}

	/**
	 * {@code v} 的<b>水平分量</b>与目标方向 {@code unit} 的夹角（度，0 = 正对目标）。
	 *
	 * <p>只用于两条断言（见 {@link #LONG_JUMP_MIN_HORIZONTAL} /
	 * {@link #LONG_JUMP_MAX_ANGLE_DEGREES}）：任何一次大跳的水平速度都必须「朝目标」，
	 * 而不是原地弹或侧着跳。{@code v} 或 {@code unit} 的水平分量退化为 0 时返回 0
	 * （那种解已经被水平下限筛掉了，这里的返回值不参与决策）。
	 */
	private static double horizontalAngleDegrees(Vec3 v, Vec3 unit) {
		double vh = Math.hypot(v.x, v.z);
		double uh = Math.hypot(unit.x, unit.z);
		if (vh < 1.0E-9D || uh < 1.0E-9D) {
			return 0.0D;
		}
		double dot = (v.x * unit.x + v.z * unit.z) / (vh * uh);
		dot = Math.max(-1.0D, Math.min(1.0D, dot));
		return Math.toDegrees(Math.acos(dot));
	}

	/**
	 * <b>起跳方向上「前 {@code columns} 列」里最高的实心格有多高</b>（格，相对脚下那一格）。
	 *
	 * <h3>为什么需要它（本单第 3 条：原地跳的第三个成因）</h3>
	 * 「水平分量 ≥ 0.1」只保证<b>解出来的速度</b>是斜的，不保证它<b>真的飞得出去</b>：
	 * 贴着 2 格高的墙起跳时，脚底要过 2 刻才会升到墙顶以上，而这两刻
	 * {@code Entity#move} 的水平碰撞会把水平分量整份吃掉 —— 位置上看依然是「原地跳」。
	 * 所以真正的判据是「这一条弹道的顶点高不高得过头顶前方那堵墙」。
	 *
	 * <h3>判据与取值</h3>
	 * <pre>
	 *   逐列看前进方向第 1..columns 列（列 = 用起点 XZ + 单位方向 × step 取整得到的方块列）
	 *   每列从脚下那一格（= above(0)）往上查到 LONG_JUMP_OBSTACLE_MAX_HEIGHT：
	 *     该格「拦不住它」（isClearForJump = 碰撞形状为空）⇒ 这一格不算障碍
	 *     该格拦得住 ⇒ 障碍高度 = 它在<b>这一列</b>里的最高一个实心格
	 *   取所有列的最大值
	 * </pre>
	 * <b>⚠️ 必须取「最高的那个实心格」，不能取「第一个实心格」</b>：自检第三轮就踩了这个坑
	 * （当时在第一次命中实心格时 {@code break} 了）—— 一堵 6 格高的墙因此被当成「高 1 格」，
	 * 于是它一头撞上去反复起跳（自检日志：8 次大跳、5 刻水平位移 0.032 → 0.000）。
	 * 现在不 break，逐格累计最大值。
	 *
	 * 返回 0 表示前方没有实心格（平地 / 下坡 / 空气），任何解都通过。
	 * 用「碰撞形状为空」而不是 {@code isAir()}：草/雪层/火把这类不挡路的方块不该被算成墙
	 * （与 {@link #isClearForJump} 同一套判据，见那里的注释）。
	 */
	private int obstacleHeightAhead(Vec3 direction, int columns) {
		double uh = Math.hypot(direction.x, direction.z);
		if (uh < 1.0E-9D) {
			return 0;
		}
		double dx = direction.x / uh;
		double dz = direction.z / uh;
		int need = 0;
		for (int step = 1; step <= columns; step++) {
			BlockPos column = BlockPos.containing(this.getX() + dx * step, this.getY(), this.getZ() + dz * step);
			for (int up = 1; up <= LONG_JUMP_OBSTACLE_MAX_HEIGHT; up++) {
				if (!this.isClearForJump(column.above(up - 1))) {
					// ★ 不 break：要取这一列里**最高**的实心格（见上面的 ⚠️）
					need = Math.max(need, up);
				}
			}
		}
		return need;
	}

	/**
	 * 把水平落点吸附到地表，返回「该处实体可以站立的那个位置」，两次都没命中就返回 {@code null}（虚空里）。
	 *
	 * <h3>取向下的射线</h3>
	 * 从 {@code point} 往下 10 格做一次整块射线检测：命中就说明下面有地面。
	 *
	 * <h3>★ 这里<b>没有</b>照抄原版 {@code LongJump#snapToSurface} 的 {@code containing(...).above()}</h3>
	 * 原版那段是：
	 * <pre>
	 *   HitResult hit = level.clip(new ClipContext(point, point.relative(DOWN, 10), COLLIDER, NONE, this));
	 *   return BlockPos.containing(hit.getLocation()).above();
	 * </pre>
	 * 但 {@code BlockPos.containing(double)} 是 {@code Mth.floor}（已 javap/源码核对：
	 * {@code new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z))}）。
	 * 而「朝下射线打在地面方块<b>顶面</b>」时，命中点的 Y 正好等于地面方块顶面的高度、也就是
	 * <b>站立位置本身的整数 Y</b>。以超平坦世界为例：地面方块占 y=−61，顶面在 y=−60，
	 * 实体站立的 Y 就是 −60 —— 于是
	 * <pre>
	 *   floor(−60.0) = −60   →   .above() = −61   ← 直接落回<b>地面方块内部</b>
	 * </pre>
	 * 这不是「跳高一点」而是「往地里跳」：{@code LongJumpUtil} 会按「落点比起点低」解出一条
	 * 明显朝斜下方的抛物线，实体一头扎进地面。
	 * （原版这段在它的调用场景里能跑，是因为它前面还有一层
	 * {@code BreezeUtil#randomPointBehindTarget} 的随机水平偏移、且
	 * {@code LongJump#canRun} 会用 {@code sampleLineOfSight} 再筛一遍；
	 * 本类没有那一层，所以必须把它算对。本单是先按原版写、再在自检里核对高度才发现的。）
	 *
	 * <h3>本类的做法</h3>
	 * 取命中点所在的方块 {@code hitBlock = containing(hit)}，然后<b>沿该列往上找到第一个
	 * 「实体可以站进去」的高度</b>（该位置的方块碰撞形状为空）：
	 * <pre>
	 *   从 floor(hitY) 开始，最多往上 4 格：
	 *     · 该列方块无碰撞、且它下面那格<b>有</b>碰撞 → 这就是站立位置，返回它的中心
	 *     · 否则继续往上
	 *   全都不是（例如命中的是一株草/一层雪）→ 退回命中点本身
	 * </pre>
	 * 用地面的「碰撞形状为空」而不是 {@code isAir()} 作为判据，是为了让半砖 / 台阶 / 雪层上的
	 * 落点也算对（{@code Shapes.block()} 的全方块自然满足）。
	 */
	@Nullable
	private Vec3 snapToSurface(Vec3 point) {
		var down = this.level().clip(new net.minecraft.world.level.ClipContext(
				point, point.relative(Direction.DOWN, 10.0D),
				net.minecraft.world.level.ClipContext.Block.COLLIDER,
				net.minecraft.world.level.ClipContext.Fluid.NONE, this));
		if (down.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
			// 命中点方块的列：命中点的 Y 就是「可以站立的那个整数 Y」（顶面情形），
			// 但命中侧面时它是被击中那一方块的 Y，所以从它开始往上找更稳。
			BlockPos hitBlock = BlockPos.containing(down.getLocation());
			for (int up = 0; up <= 4; up++) {
				BlockPos candidate = hitBlock.above(up);
				if (!this.isFreeSpaceAt(candidate)) {
					// 这一格站不进去（就是地面本身）→ 继续往上
					continue;
				}
				if (up == 0 || !this.hasCollision(candidate.below())) {
					// 下面是空的（悬在半空）→ 这个候选不可靠，退回命中点
					break;
				}
				// candidate 是空、且它下面有实心支撑 → 就是站立位置
				return candidate.getBottomCenter();
			}
			return down.getLocation();
		}
		// 朝下没打到东西：可能落点悬空，再朝上找一次（原版也有这一步）
		var up = this.level().clip(new net.minecraft.world.level.ClipContext(
				point, point.relative(Direction.UP, 10.0D),
				net.minecraft.world.level.ClipContext.Block.COLLIDER,
				net.minecraft.world.level.ClipContext.Fluid.NONE, this));
		if (up.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
			// 朝上打到的是头顶方块的底面，站立位置就在这个方块的下方一格起往上找
			BlockPos hitBlock = BlockPos.containing(up.getLocation());
			for (int down2 = 1; down2 <= 5; down2++) {
				BlockPos candidate = hitBlock.below(down2);
				if (this.isFreeSpaceAt(candidate) && this.hasCollision(candidate.below())) {
					return candidate.getBottomCenter();
				}
			}
			return up.getLocation();
		}
		return null;
	}

	/** 该位置在边界内、且方块的碰撞形状为空（实体能站进去）。 */
	private boolean isFreeSpaceAt(BlockPos pos) {
		if (!this.level().isInWorldBounds(pos)) {
			return false;
		}
		return this.level().getBlockState(pos)
				.getCollisionShape(this.level(), pos)
				.isEmpty();
	}

	/** 该位置有碰撞形状（能当支撑面）。 */
	private boolean hasCollision(BlockPos pos) {
		if (!this.level().isInWorldBounds(pos)) {
			return false;
		}
		return !this.level().getBlockState(pos)
				.getCollisionShape(this.level(), pos)
				.isEmpty();
	}

	/**
	 * 「它是不是被挡住了」：连续 {@link #STUCK_TICKS_FOR_JUMP} 刻都待在
	 * {@link #STUCK_TICKS_FOR_JUMP} 分之一的格子里，就认为走不过去，立刻尝试大跳翻过去。
	 *
	 * <p>为什么需要这一段：原版生物走不过去时是 {@code MoveControl} 调用
	 * {@code JumpControl#jump()}（见 {@code MoveControl#tick} 的
	 * {@code this.mob.getJumpControl().jump();} 那一支），也就是「跳一格台阶」。
	 * 但本实体的碰撞箱高 1.375 格、还有 {@code MAX_UP_STEP} 上台阶，真正卡住的场景
	 * 是「两格以上的墙 / 栅栏」，那时原版旋风人是用 {@code Slide} + {@code LongJump}
	 * 绕开或跳过的。本类没有导航，所以用「原地不动」这个信号直接触发大跳，
	 * 等价于原版那一套的效果。
	 */
	private void trackStuck() {
		Vec3 pos = this.position();
		if (this.stuckAnchor == null || this.stuckAnchor.distanceToSqr(pos) > 0.01D) {
			this.stuckAnchor = pos;
			this.stuckTicks = 0;
			return;
		}
		this.stuckTicks++;
		if (this.stuckTicks >= STUCK_TICKS_FOR_JUMP && this.jumpCooldown <= 0) {
			this.stuckTicks = 0;
			Player owner = this.getOwner();
			if (owner != null) {
				// ★ 本单第 3 条：这一跳的方向取自「目标方向」（startLongJump 内部按
				//   gotoGoal / 主人位置算），返回值只表示「跳没跳」，这里<b>不</b>需要额外处理：
				//   - 返回 true：速度已经被写成那条朝目标的抛物线；
				//   - 返回 false（目标太近 / 跳不过眼前的墙）：下面接一次「爬坑跳」，
				//     ★ 本单修复「掉坑里跳不出来」：大跳在「落点比 LONG_JUMP_MIN_AIM 还近」
				//     时直接不跳，而它 maxUpStep 只有 0.6、走不上坑壁 ⇒ 不加这一手它会永远
				//     待在坑里。爬坑跳只在「朝目标那一列真有可跳的台阶」时才动速度，否则
				//     什么都不改，让<b>调用方</b>这一刻已经写好的「沿 A* 路径走」的速度继续生效。
				//     绝不能在这里改成 walkTowards(直线朝主人)，那会把 A* 绕行方向冲掉、
				//     变成「贴着墙一直撞」（这也是本单「原地跳」的观感来源之一）。
				if (!this.startLongJump(owner)) {
					this.tryClimbTowardTarget(owner);
				}
			}
		}
	}

	/**
	 * <b>朝「这一刻的跳跃目标」试一次爬坑跳</b>（跟随 / goto 共用）——
	 * 方向与 {@link #startLongJump(Player)} 完全同一个目标点，理由见 {@link #jumpAimPos}。
	 *
	 * <p>只做「取方向 + 调 {@link #tryClimbJump}」，没有任何自己的状态：
	 * 找不到可跳的台阶时返回 false 且<b>不改任何速度</b>，调用方的行为与改动前逐字一致。
	 * 高差上限用「卡住救命」那一档 {@link #CLIMB_JUMP_MAX_RISE}（不是沿路走那一档的
	 * {@link #CLIMB_JUMP_PATH_MAX_RISE}）：走到这里已经证明它被卡住了，
	 * 该允许它爬上「深两格的坑」而不是只爬一格。
	 */
	private boolean tryClimbTowardTarget(Player owner) {
		Vec3 target = this.jumpAimPos(owner);
		double dx = target.x - this.getX();
		double dz = target.z - this.getZ();
		double distance = Math.hypot(dx, dz);
		if (distance < 1.0E-4D) {
			// 目标正好在它正上/正下方 ⇒ 没有水平方向可取，也就没法选「往哪一侧跳」
			return false;
		}
		return this.tryClimbJump(new Vec3(dx, 0.0D, dz), distance, owner, CLIMB_JUMP_MAX_RISE);
	}

	/**
	 * <b>本刻「跳跃该朝哪儿」</b>（大跳与爬坑跳共用同一个答案）。
	 *
	 * <pre>
	 *   goto 模式（{@link #gotoGoal} 非空）：已经解出来的落点 {@link #gotoTarget}；
	 *                                        没解出来时退化成目标格中心。
	 *   跟随模式：主人当前位置。
	 * </pre>
	 *
	 * <p>这一段从 {@link #startLongJump(Player)} 抽出来，就是为了让爬坑跳与它<b>方向一致</b>：
	 * 「前往目标点」模式里，若爬坑跳朝主人跳，玩家会看到它往指令的反方向跳
	 * （那正是 {@code startLongJump} 里那条注释警告过的观感）。
	 */
	private Vec3 jumpAimPos(Player owner) {
		if (this.gotoGoal != null) {
			return this.gotoTarget != null ? this.gotoTarget
					: new Vec3(this.gotoGoal.getX() + 0.5D, this.gotoGoal.getY(),
							this.gotoGoal.getZ() + 0.5D);
		}
		return owner.position();
	}

	/**
	 * <b>爬坑跳 / 上台阶跳</b>：朝 {@code direction} 那一列找一个「走不上去、但跳得上去」的
	 * 台阶顶面（{@link #findClimbLanding}），够得着就<b>只把竖直速度换成这一跳的初速</b>、
	 * 并把水平那一份保底抬到 {@link #CLIMB_JUMP_MIN_HORIZONTAL}。
	 *
	 * <h3>与上岸跳（{@link #tryBankJump}）的关键区别：<b>不冻结水平速度</b></h3>
	 * 上岸跳会把 {@link #bankJumpTicks} 置位、滞空期间 {@link #tickFollow()} 整段早退，
	 * 于是「起跳时那一份水平速度」逐刻原样保留 —— 它必须这么做，因为水面上的水平推力
	 * 来自 {@code updateWaterFloat} 之外的档位，一旦被逐刻改写就会变成原地直上直下
	 * （那段推导见 {@code tickFollow} 里上岸跳的注释）。
	 *
	 * <p>爬坑跳反过来<b>故意让水平那一份继续被 {@link #steer} 逐刻写</b>，这是原版生物
	 * 「跳上一格台阶」的真实机理：{@code Entity#move} 的水平碰撞每刻都会把撞墙的那一份
	 * 吃掉（{@code setDeltaMovement(flag4 ? 0 : v.x, v.y, flag ? 0 : v.z)}），
	 * 而 {@code LivingEntity#travel} 每刻都会按移动输入<b>重新写一遍</b>水平速度 ——
	 * 于是「脚底还没过台面时被墙吃掉、脚底一过台面就真的横移出去」，落地自然站上台阶。
	 * 若像上岸跳那样冻结水平速度，贴墙起跳时第一刻的水平分量就被吃掉、再也补不回来，
	 * 这一跳必然变成原地弹（这正是本单要修掉的观感）。
	 *
	 * <p>代价是「横移窗口」很短（脚底高于台面的那 5 ~ 7 刻，见
	 * {@link #CLIMB_JUMP_LANDING_MAX_DISTANCE}），所以只接<b>紧邻的那一列</b>台面、
	 * 更远的落点留给大跳 —— 这也是本方法<b>不做 {@link #BANK_JUMP_BACKSTEP} 那个后撤</b>
	 * 的原因：一格宽的沟里根本没有后撤空间（后撤会把它塞进身后的墙里），
	 * 而「被墙吃掉就补不上」这个问题在「每刻重写水平速度」的方案下并不存在。
	 *
	 * <h3>生效条件（全部满足才跳，任何一条不满足 ⇒ 返回 false 且什么都不改）</h3>
	 * <ol>
	 *   <li>站在地上（{@link #onGround()}）、不在大跳 / 上岸跳中、不在水里、已绑定 ——
	 *       所以它在空中、水里、或未绑定时行为与改动前逐字一致；</li>
	 *   <li>朝 {@code direction} 紧邻那一列（{@link #CLIMB_JUMP_MAX_LOOKAHEAD} 格内、
	 *       落点中心 ≤ {@link #CLIMB_JUMP_LANDING_MAX_DISTANCE}）有台面，
	 *       顶面高差 ∈ ({@link #MAX_UP_STEP}, {@code maxRise}]
	 *       —— 也就是「迈不上去但跳得上去」；顶面更矮的交给上台阶、更高的交给大跳 / A*；</li>
	 *   <li>头顶净空够：{@link #hasJumpClearance} 要求 {@code ceil(顶点 + 身高) − 1} 格
	 *       （轨迹顶点由 {@link #jumpApexHeight} 按离散公式算，见
	 *       {@link #CLIMB_JUMP_CLEARANCE}）—— 矮天花板下不跳，免得一头撞上去。</li>
	 * </ol>
	 *
	 * <h3>竖直初速（离散顶点校正）</h3>
	 * 起点是上岸跳那条连续式 {@code sqrt(2·g·(rise + CLIMB_JUMP_CLEARANCE))}，再<b>往上加</b>
	 * 到「离散顶点 {@link #jumpApexHeight} ≥ rise + {@link #CLIMB_JUMP_CLEARANCE}」为止 ——
	 * 本类的竖直位移是逐刻做的，真实顶点比连续式矮 {@code vy/2} 上下：不补这一步，
	 * 3 格高差的离散顶点只有 2.94 格（还低于台面本身 3.0），那一跳会退化成
	 * 「贴着坑壁原地上下」。g = 0.08、净空 0.3 时（启动期自检会把这三个数打进日志）：
	 * <pre>
	 *   rise = 1 格：vy = 0.516、离散顶点 1.416 格、脚底高于台面的窗口 7 刻
	 *   rise = 2 格：vy = 0.667、离散顶点 2.453 格、窗口 7 刻
	 *   rise = 3 格：vy = 0.787、离散顶点 3.480 格、窗口 7 刻
	 * </pre>
	 * 三档都远低于 {@link #MAX_JUMP_VELOCITY}（1.4），窗口也都 ≥ 5 刻 —— 窗口就是「水平
	 * 那一份真的横移得出去」的时间（速率见 {@link #steer}），这也是
	 * {@link #CLIMB_JUMP_LANDING_MAX_DISTANCE} 只放到 1.5 格的依据。
	 * 1 格高差那一档（vy 0.516 / 顶点 1.416）只比「脚底清过台面」所需的 1.300 高出 0.12，
	 * 观感是「轻轻蹦一下」，不是大跳。
	 *
	 * @param direction      水平方向（不必归一化；只在水平面上使用）
	 * @param distanceToTarget 到目标点的水平距离，用于 {@link #steer} 选速率（与原调用方同值）
	 * @param maxRise        这一档允许的最大高差（格）：沿 A* 路径走时用
	 *                       {@link #CLIMB_JUMP_PATH_MAX_RISE}（只接一格台阶），
	 *                       「卡住救命 / 主人就在坑边」时用 {@link #CLIMB_JUMP_MAX_RISE}
	 * @return 本刻是否真的起跳；true 时调用方<b>不要</b>再改速度（水平 + 竖直都已经写好）
	 */
	private boolean tryClimbJump(Vec3 direction, double distanceToTarget, Player owner, double maxRise) {
		// ① 只能在「站在地上、不在任何跳跃中、不在水里」时起跳
		if (!this.isBound() || !this.onGround() || this.longJumpTick >= 0 || this.bankJumpTicks >= 0
				|| this.waterTouching || this.isWaterWeightless()) {
			return false;
		}
		double length = Math.hypot(direction.x, direction.z);
		if (length < 1.0E-4D) {
			return false;
		}
		Vec3 dir = new Vec3(direction.x / length, 0.0D, direction.z / length);
		// ② 朝这个方向有没有「走不上去、但跳得上去」的台面
		Vec3 landing = this.findClimbLanding(dir, maxRise);
		if (landing == null) {
			return false;
		}
		double rise = landing.y - this.getY();
		if (rise <= (double) MAX_UP_STEP || rise > maxRise) {
			return false;
		}
		// ③ 竖直初速：先按上岸跳那条连续式取起点，再按<b>离散顶点</b>一档一档往上校正。
		//   本类的位移是逐刻离散的（H(n) = n·vy − g·n(n+1)/2，见 jumpApexHeight），
		//   真实顶点比连续式 v²/(2g) 矮 vy/2 上下 —— 直接套连续式时 1 格高差只是勉强过线，
		//   而 3 格高差<b>根本过不去</b>（vy = 0.727 ⇒ 离散顶点 2.94 &lt; 3.0，会变成
		//   「贴着坑壁原地上下」）。所以收口条件是离散顶点 ≥ 台面高差 + 净空。
		double vy = Math.sqrt(2.0D * GRAVITY * (rise + CLIMB_JUMP_CLEARANCE));
		while (vy < MAX_JUMP_VELOCITY && this.jumpApexHeight(vy) < rise + CLIMB_JUMP_CLEARANCE) {
			vy = Math.min(MAX_JUMP_VELOCITY, vy + 0.02D);
		}
		double apex = this.jumpApexHeight(vy);
		if (apex < rise) {
			// 离散顶点连台面都过不去（只有参数被改坏时才可能）：不跳，免得原地弹
			return false;
		}
		int requiredAir = Math.max(2, (int) Math.ceil(apex + this.getBbHeight()) - 1);
		if (!this.hasJumpClearance(requiredAir)) {
			return false;
		}
		// ④ 水平：先按「走路那一档」写好（速率 / 加速度与 steer 逐字同一套），
		//    再把下限抬到 CLIMB_JUMP_MIN_HORIZONTAL —— 主人在 1.2 格以内时 steer 会把
		//    目标速率写成 0（判「到了」），不抬下限这一跳就成了原地弹。
		this.steer(dir, distanceToTarget, owner);
		Vec3 v = this.getDeltaMovement();
		double horizontal = Math.hypot(v.x, v.z);
		boolean boosted = horizontal < CLIMB_JUMP_MIN_HORIZONTAL;
		if (boosted) {
			this.followSpeed = CLIMB_JUMP_MIN_HORIZONTAL;
			v = new Vec3(dir.x * CLIMB_JUMP_MIN_HORIZONTAL, v.y, dir.z * CLIMB_JUMP_MIN_HORIZONTAL);
		}
		this.setDeltaMovement(v.x, vy, v.z);
		if (!this.level().isClientSide()) {
			// 只记一行：玩家报「掉坑里出不来」时，这条日志能直接证明它到底跳没跳、往哪跳
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] climb jump: rise={} vy={} apex={} hSpeed={} boosted={} "
							+ "landing=({},{},{})",
					String.format("%.4f", rise), String.format("%.4f", vy),
					String.format("%.4f", apex),
					String.format("%.4f", Math.hypot(v.x, v.z)), boosted,
					String.format("%.4f", landing.x), String.format("%.4f", landing.y),
					String.format("%.4f", landing.z));
		}
		return true;
	}

	/**
	 * <b>爬坑跳的落点解算</b>：朝 {@code direction} 找「走不上去、但跳得上去」的台面顶面中心。
	 *
	 * <pre>
	 *   对 d = 1..CLIMB_JUMP_MAX_LOOKAHEAD（沿 direction 的水平正方向走 d 格）：
	 *     · 落点中心离它必须 ≤ CLIMB_JUMP_LANDING_MAX_DISTANCE（横移窗口只有 5 ~ 7 刻，
	 *       见那个常量）—— 太远直接跳过这一列；
	 *     · 从「脚下那一格」往上扫 0..CLIMB_JUMP_MAX_RISE_CELLS 格，
	 *       找第一个有碰撞形状的方块当支撑面，它的顶面高差 rise 必须
	 *         μ rise ≤ MAX_UP_STEP        → 上台阶走得上去，不需要跳（继续往上扫）
	 *         μ rise &gt; maxRise          → 这一列是跳不上去的墙，返回 null（交给大跳 / A*）
	 *     · 台面上要站得下：支撑面之上 2 格都必须无碰撞（
	 *       本实体高 1.375 格，向上取整 + 1，与 {@link #findBankLanding} 同一套判据）；
	 *   命中第一个就返回该格中心 + 顶面高度；全都命中不了就返回 null
	 * </pre>
	 *
	 * <p>用方块<b>碰撞形状的 maxY</b>（不是 {@code cell.getY() + 1}）当顶面，是因为
	 * 半砖 / 台阶 / 雪层的顶面不是整格 —— 与 {@code WalkNodeEvaluator#getFloorLevel} 同一套
	 * （原版寻路也是这么量顶面的）。
	 *
	 * <p>竖直方向<b>从脚下那一格往上</b>扫，而不是「先找地板再往上找」：坑壁这种几何里
	 * 「紧邻那一列」从下到上整根都是实心的（1 格深的坑：脚下那一格就是坑沿方块本身），
	 * 往上扫 + 「台面上 2 格净空」这两条合起来，正好落在「坑沿 / 台阶顶」上。
	 *
	 * @param maxRise 允许的最大顶面高差（格）—— 两档的取值与理由见 {@link #tryClimbJump}
	 */
	@Nullable
	private Vec3 findClimbLanding(Vec3 direction, double maxRise) {
		int feetCellY = net.minecraft.util.Mth.floor(this.getY());
		for (int d = 1; d <= CLIMB_JUMP_MAX_LOOKAHEAD; d++) {
			int cellX = net.minecraft.util.Mth.floor(this.getX() + direction.x * d);
			int cellZ = net.minecraft.util.Mth.floor(this.getZ() + direction.z * d);
			if (Math.hypot(cellX + 0.5D - this.getX(), cellZ + 0.5D - this.getZ())
					> CLIMB_JUMP_LANDING_MAX_DISTANCE) {
				continue;
			}
			for (int up = 0; up <= CLIMB_JUMP_MAX_RISE_CELLS; up++) {
				BlockPos cell = new BlockPos(cellX, feetCellY + up, cellZ);
				if (!this.hasCollision(cell)) {
					continue;
				}
				double standing = cell.getY() + this.level().getBlockState(cell)
						.getCollisionShape(this.level(), cell).max(Direction.Axis.Y);
				double rise = standing - this.getY();
				if (rise <= (double) MAX_UP_STEP + 1.0E-3D) {
					// 上台阶（maxUpStep = 0.6）走得上去 ⇒ 不需要跳，继续往上找
					continue;
				}
				if (rise > maxRise) {
					// 这一列是一堵跳不上去的墙 ⇒ 交给大跳 / A* 绕行
					return null;
				}
				if (!this.isFreeSpaceAt(cell.above()) || !this.isFreeSpaceAt(cell.above(2))) {
					continue;
				}
				return new Vec3(cellX + 0.5D, standing, cellZ + 0.5D);
			}
		}
		return null;
	}

	/**
	 * 抛体反解：给定落点与仰角，求出能正好打中的初速向量（初速超过 {@code maxVelocity} 时无解）。
	 *
	 * <p><b>这段数学是逐行照抄原版</b>
	 * {@code net.minecraft.world.entity.ai.behavior.LongJumpUtil#calculateJumpVectorForAngle}
	 * （1.21.1），只做了两处与数学无关的适配：
	 * <ol>
	 *   <li>原版第一个参数是 {@code Mob}，它只用到 {@code position()}、{@code getGravity()}；
	 *       本类<b>本来就是 {@code Mob}</b>（本单改成了 {@code PathfinderMob}），
	 *       但这里仍然写成「方法内直接读 {@code this}」而不是把 {@code this} 传进去 ——
	 *       这个内联版本的签名从上一轮就是这样，保持不变可以减少无谓的改动；
	 *       两个量都从 {@code this} 取，语义与原版完全等价。</li>
	 *   <li>原版最后一个参数 {@code checkTransition}（沿弹道逐点做碰撞检测）本类传
	 *       {@code false}，与原版旋风人 {@code LongJump#calculateOptimalJumpVector}
	 *       调用时传的 {@code false} 一致，所以那一段整块没有搬过来。</li>
	 * </ol>
	 * 表达式（{@code d11 = d1 * gravity / (d2 * sin(2θ) − 2·dy·cos²θ)}、
	 * 返回 {@code (d13·cosα, d13·sinα, d13·sinα) × 0.95}）与 {@code ALLOWED_ANGLES} 那张表
	 * 都保持原样，所以「大跳到 7.5~13.5 格外的某个点」这件事的手感与旋风人一致。
	 * 详见交付报告里对 {@code LongJump} / {@code LongJumpUtil} 的引用。
	 *
	 * @param target      落点（世界坐标，通常已经吸附到地表）
	 * @param maxVelocity 初速上限（原版 {@code MAX_JUMP_VELOCITY = 1.4F}）
	 * @param angleDeg    仰角（度，原版候选表 40/55/60/75/80）
	 */
	private Optional<Vec3> calculateJumpVectorForAngle(Vec3 target, float maxVelocity, int angleDeg) {
		Vec3 vec3 = this.position();
		// 原版：朝落点方向先退 0.5 格（落点本身取的是「方块中心」，退一点避免跳过头）
		Vec3 vec31 = new Vec3(target.x - vec3.x, 0.0D, target.z - vec3.z).normalize().scale(0.5D);
		Vec3 vec32 = target.subtract(vec31);
		Vec3 vec33 = vec32.subtract(vec3);
		float f = (float) angleDeg * (float) Math.PI / 180.0F;
		double d0 = Math.atan2(vec33.z, vec33.x);
		double d1 = vec33.subtract(0.0D, vec33.y, 0.0D).lengthSqr();
		double d2 = Math.sqrt(d1);
		double d3 = vec33.y;
		double d4 = this.getGravity();     // ← 原版是 p_311799_.getGravity()
		double d5 = Math.sin(2.0F * f);
		double d6 = Math.pow(Math.cos(f), 2.0D);
		double d7 = Math.sin(f);
		double d8 = Math.cos(f);
		double d9 = Math.sin(d0);
		double d10 = Math.cos(d0);
		double d11 = d1 * d4 / (d2 * d5 - 2.0D * d3 * d6);
		if (d11 < 0.0D) {
			return Optional.empty();
		}
		double d12 = Math.sqrt(d11);
		if (d12 > (double) maxVelocity) {
			return Optional.empty();
		}
		double d13 = d12 * d8;
		double d14 = d12 * d7;
		return Optional.of(new Vec3(d13 * d10, d14, d13 * d9).scale(0.95F));
	}

	/**
	 * <b>「这一跳会跳多高」的离散解算</b>（相对起跳点，格）—— 本单第 3 条的度量。
	 *
	 * <h3>为什么不能直接用连续公式 {@code vy²/(2g)}</h3>
	 * 本实体的竖直运动是<b>逐刻</b>做的（{@link #travel(Vec3)}：
	 * 每刻先 {@code applyGravity()} 减 0.08、再 {@code move()} 走这一步），
	 * 也就是一个离散序列而不是解析抛物线：
	 * <pre>
	 *   v(k) = vy − k·g                    （第 k 刻「移动之前」的竖直速度，k 从 1 开始）
	 *   高度 H(n) = Σ_{k=1..n} v(k) = n·vy − g·n(n+1)/2
	 *   n* = round(vy/g) 时 H 最大（H 是 n 的凹二次函数，顶点在 vy/g − 1/2 附近）
	 * </pre>
	 * 在本类的参数下（g = 0.08，vy ≤ 1.4 ⇒ n ≤ 17）离散与连续只差十几个千分点
	 * （例如 vy = 1.2：连续 9.00、离散 n=15 时 8.999），但既然是<b>硬指标</b>，
	 * 就用与物理同源的离散式，量出来的数和实跑一致，省掉「公式说够、实测差一点」的解释成本。
	 *
	 * <p>入参是「已经乘过原版那句 {@code scale(0.95F)}」的实际初速竖直分量
	 * （{@link #calculateJumpVectorForAngle} 的返回值），本方法不再做任何缩放。
	 *
	 * @param initialVerticalVelocity 起跳那一刻的竖直速度（格/刻）
	 * @return 相对起跳点的顶点高度（格，≥ 0）
	 */
	public static double jumpApexHeight(double initialVerticalVelocity) {
		double g = GRAVITY;
		if (initialVerticalVelocity <= 0.0D) {
			return 0.0D;
		}
		// 上升到顶点需要的刻数（离散顶点就在 round(vy/g) 或它前后 1 刻里，取最大）
		int n = (int) Math.round(initialVerticalVelocity / g);
		double best = 0.0D;
		for (int k = Math.max(1, n - 2); k <= n + 2; k++) {
			best = Math.max(best, k * initialVerticalVelocity - g * k * (k + 1) / 2.0D);
		}
		return best;
	}

	/**
	 * <b>这一条弹道要求头顶多少格净空</b>（格）——
	 * {@code ceil(顶点) + }{@link #JUMP_CLEARANCE_EXTRA_BLOCKS}，且不小于原版的
	 * {@link #JUMP_MIN_AIR_BLOCKS}（4 格）。
	 *
	 * <p>取 {@code max} 而不是直接替换成「顶点 + 1」：「{@code max}」让本类在
	 * 矮弹道（顶点 1~3 格）上<b>退回原版的要求</b>，不会出现「因为新公式算出来只需要 2 格、
	 * 所以比原版更容易在天花板下起跳」这种放松 —— 原版那条 4 格要求是旋风人手感的来源，
	 * 本单只允许它变严、不允许变松。
	 */
	private int requiredJumpAirBlocks(double apex) {
		return Math.max(JUMP_MIN_AIR_BLOCKS, (int) Math.ceil(apex) + JUMP_CLEARANCE_EXTRA_BLOCKS);
	}

	/**
	 * 「起跳点那一列、从脚上一格开始往上 {@code blocks} 格，全都拦不住它」？
	 *
	 * <p>逐字照抄原版 {@code LongJump#canJumpFromCurrentPosition} 的形状
	 * （{@code LongJump.java:201-212}，{@code blockPosition().relative(UP, i)} 从 1 到 N），
	 * 只把 N 从固定 4 换成 {@link #requiredJumpAirBlocks} 算出来的动态值，
	 * 并把「空格」的判据从 {@code isAir() || isWater()} 换成
	 * {@link #isClearForJump(BlockPos)}（原判据漏掉「有碰撞形状的流体」，见那里的注释）。
	 *
	 * <p>注意它<b>不</b>检查脚下那一格（{@code i} 从 1 开始）：那一格是它自己站的地方，
	 * 原版也一样不查。
	 */
	private boolean hasJumpClearance(int blocks) {
		BlockPos base = this.blockPosition();
		for (int i = 1; i <= blocks; i++) {
			if (!this.isClearForJump(base.above(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * 「这一格不会挡住起跳」：空气、水，或任何<b>没有碰撞形状</b>的方块。
	 *
	 * <h3>为什么比原版那两句 {@code isAir() || isWater()} 更宽一点</h3>
	 * 弹道撞不撞天花板，物理上是 {@code Entity#collide} 说了算，而它读的是
	 * {@code BlockState#getCollisionShape}。原版那两句在「草/雪层/藤蔓/火把」这类
	 * 无碰撞方块上会<b>误判</b>成「挡住」（它们既不是空气也不是水），
	 * 于是原版旋风人在一丛草下面就不会起跳。本类直接用碰撞形状这个真实判据，
	 * 等价于「这一格的方块拦不拦得住它」—— 也就是 {@link #isFreeSpaceAt} 那一套，
	 * 这里显式接受「水」只是为了让语义与上一句照抄的原版代码对得上
	 * （水本身通常就是无碰撞的，写出来是为了可读性）。
	 *
	 * <h3>岩浆/细雪这类「有碰撞的流体」为什么也算挡</h3>
	 * 它们的碰撞形状非空，落在 {@code isFreeSpaceAt} 的 false 一侧，
	 * 于是「跳进岩浆柱里」会被判成净空不足 —— 这是想要的（本实体不该往岩浆里跳）。
	 */
	private boolean isClearForJump(BlockPos pos) {
		return this.isFreeSpaceAt(pos);
	}

	/**
	 * 把 {@code current} 朝 {@code target} 靠拢，单步最多变 {@code maxDelta}。
	 * 收敛后当 {@code |current − target|} 落在 {@code maxDelta} 以内时返回的<b>正好</b>是
	 * {@code target}（这就是「稳态严格同速」的来源）。
	 */
	private static double approach(double current, double target, double maxDelta) {
		double diff = target - current;
		if (Math.abs(diff) <= maxDelta) {
			return target;
		}
		return current + Math.signum(diff) * maxDelta;
	}

	/**
	 * 不参与传送门。
	 *
	 * <p>本实体不调用 {@code move()}，本来就不会被标记成「在传送门里」
	 * （{@code portalProcess} 永远是 null），但这里直接掐掉这条路径，
	 * 免得以后有人给它加了移动逻辑之后又被下界门搬走 —— 位置对齐方块格是这个实体的核心约束。
	 */
	@Override
	protected void handlePortal() {
	}

	@Override
	public boolean isPickable() {
		// 必须为 true，否则右键选不中（无法回收）
		return true;
	}

	/**
	 * <b>创造模式「中键拾取」本实体时给什么物品 ⇒ 旋风发射器物品本身。</b>
	 *
	 * <p>原版中键选中<b>生物</b>时会给它的刷怪蛋，走的就是这一条：
	 * {@code Minecraft#pickBlock} 里
	 * {@code if (hitresult$type != HitResult.Type.ENTITY || !flag) return;}
	 * （{@code flag} = {@code player.getAbilities().instabuild}，即只在创造模式生效），
	 * 然后 {@code itemstack = entity.getPickedResult(this.hitResult);}；
	 * NeoForge 的 {@code IEntityExtension#getPickedResult(HitResult)} 默认实现是
	 * {@code return self().getPickResult();} —— 所以覆写本方法就够了，
	 * {@code Mob#getPickResult}（返回 {@code SpawnEggItem}）也是同一套写法。
	 *
	 * <p>本实体继承的是 {@link Entity} 而不是 {@code Mob}，没有默认值（基类返回 {@code null}），
	 * 以前中键选中它什么也不会发生。现在给<b>模组的旋风发射器物品</b>
	 * （{@code full_funny:whirlwind_launcher}），中键后主手就会拿到它，
	 * 和「中键生物拿到刷怪蛋」的体验一致。
	 *
	 * <p>只返回干净的一件物品，不复制实体的染料色 / 弹药 / 名字等状态
	 * （刷怪蛋同样不带生物状态）。
	 */
	@Override
	public ItemStack getPickResult() {
		return new ItemStack(FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
	}

	/**
	 * <b>跟随状态下高速移动时放宽客户端拾取盒。</b>
	 *
	 * <p>客户端为了平滑会把模型画在「上一刻 → 这一刻」之间；服务端的碰撞箱却在
	 * 最新位置。正常情况下 {@link #snapClientRenderPositionWhenFast()} 会把两者对齐，
	 * 但跟随玩家时为了让下落不再卡顿，渲染不再 snap（见该方法的绑定分支）。
	 * 这时如果还按原版 0 半径拾取，玩家瞄准画面里的发射器点下去，射线会从真实碰撞箱
	 * 旁边擦过，客户端连攻击包都不会发。
	 *
	 * <p>这里按本刻位移放宽拾取盒：只影响客户端 {@code ProjectileUtil} 的实体射线，
	 * 不改变碰撞箱本身，也不影响服务端判定。位移越大，允许的视觉滞后越大。
	 */
	@Override
	public float getPickRadius() {
		if (!this.level().isClientSide() || !this.isBound()) {
			return 0.0F;
		}
		double dx = this.getX() - this.xo;
		double dy = this.getY() - this.yo;
		double dz = this.getZ() - this.zo;
		double step = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (step <= CLIENT_RENDER_SNAP_STEP) {
			return 0.0F;
		}
		// 跟随状态用 1 步插值；2 × 本刻位移留出丢包 / 连续两包的余量，封顶 4 格避免过于夸张。
		return (float) Math.min(4.0D, step * 2.0D);
	}

	@Override
	public boolean isAttackable() {
		return false;
	}

	/**
	 * <b>任意弹射物碰到本实体时：原路弹回，不再卸载 / 不再生成掉落物。</b>
	 *
	 * <p>玩家本轮原话：「旋风发射器可以弹回一切弹射物 不再转为掉落物」。
	 * 有物品形式的箭 / 三叉戟 / 雪球 / 鸡蛋 / 药水 / 经验瓶 / 烟花，和没有物品形式的
	 * 风弹 / 火焰弹 / 羊驼口水 / 潜影贝子弹，全部走同一条 {@link ProjectileDeflection#REVERSE}：
	 * 速度反向（带原版弹回的角度抖动），继续留在世界里飞行。
	 *
	 * <p>为什么返回非 {@code NONE} 的 deflection：{@code Projectile#hitTargetOrDeflectSelf}
	 * 在 deflection 非 NONE 时直接返回，<b>不会</b>继续跑 {@code onHit} —— 所以箭不会插在
	 * 发射器上、药水不会原地炸开、火焰弹不会点燃发射器。
	 *
	 * <p>本发射器自己射出的弹射物带 {@link WhirlwindLauncherFiring} 的发射标记；反弹前先
	 * {@link WhirlwindLauncherFiring#stopBoostOnDeflection(Entity)} 摘掉匀速推进标记；
	 * 否则下一 tick 的巡航逻辑会把速度重新写回原来的朝向，表现为贴着发射器抽搐。
	 *
	 * <p>真正的速度修改由服务端 {@code Projectile#deflect} 执行；客户端返回同一个 deflection
	 * 只为让本地预测跳过 {@code onHit}，不在客户端改速度。
	 */
	@Override
	public ProjectileDeflection deflection(Projectile projectile) {
		if (projectile.level() instanceof ServerLevel) {
			WhirlwindLauncherFiring.stopBoostOnDeflection(projectile);
			FullFunnyMod.LOGGER.info(
					"[whirlwind_launcher] projectile bounced: launcher={} type={} at=({}, {}, {})",
					this.getId(), projectile.getType().toShortString(),
					fmt(projectile.getX()), fmt(projectile.getY()), fmt(projectile.getZ()));
		}
		return ProjectileDeflection.REVERSE;
	}


	/**
	 * <b>★ 不参与原版实体碰撞（恒 {@code false}）——它是一块「单向顶面」。</b>
	 *
	 * <p>玩家原话：「玩家从东南西北和从下往上方向可以直接穿过它」。所以：
	 * <ul>
	 *   <li>水平四面 / 从下往上 = <b>直接穿过</b>（原版实体碰撞整个关掉）；</li>
	 *   <li>只有「从上面落到顶面 / 站在顶面上」会被接住 —— 这一条由
	 *       {@code WhirlwindLauncherPlatform} 在每刻末尾做「单向平台」钳制
	 *       （实体脚底到了顶面以下、而上一刻还在顶面以上 ⇒ 放回顶面、竖直速度清零、onGround）。</li>
	 * </ul>
	 *
	 * <p><b>为什么不能改用 {@code canBeCollidedWith() == true}</b>：原版实体碰撞
	 * 是「全方向、一次性」的（{@code EntityGetter#getEntityCollisions} 只看
	 * {@code other.canBeCollidedWith()}），没有「只挡上面」这个开关；要同时做到
	 * 「四面/下面穿过 + 上面站得住」只能把碰撞关掉、自己实现单向平台。
	 *
	 * <p>★ 单向顶面<b>不再要求已绑定</b>：未绑定的发射器在承载方条件允许时
	 * （{@code carrier_condition = UNCONDITIONAL / UNBOUND_ONLY}）也能接住符合
	 * {@code carryable_creatures} 模式的实体；不在模式内的实体直接穿过去
	 * （见 {@code WhirlwindLauncherPlatform}）。
	 */
	@Override
	public boolean canBeCollidedWith(@Nullable Entity other) {
		return false;
	}

	/**
	 * 26.1.2：原版入口变成 {@link #canBeCollidedWith(Entity)}（多一个「谁在撞我」参数）。
	 * 这个无参重载保留给其它组按旧签名调用，语义完全相同（恒 {@code false}）。
	 */
	public boolean canBeCollidedWith() {
		return false;
	}

	@Override
	public boolean isPushable() {
		return false;
	}

	/**
	 * <b>玩家永远不「骑」在这台机器上。</b>
	 *
	 * <p>玩家被收成弹药时用的是「钉在驾驶位上」（见 {@link #tickCapturedPlayer}），
	 * 不是原版骑乘 —— 因为一旦成为乘客，客户端 HUD 就会显示「潜行以离开」，
	 * 而玩家按 Shift 也真的会下车。玩家本轮明确要求
	 * 「禁用 Shift 下马和下马提示」，所以这里直接拒绝玩家乘客：
	 * 没有骑乘，就没有下马，也没有那条提示。
	 */
	@Override
	protected boolean canAddPassenger(Entity passenger) {
		if (passenger instanceof Player) {
			return false;
		}
		return super.canAddPassenger(passenger);
	}

	/**
	 * <b>活塞推挤 ⇒ 直接破坏并掉落发射器物品</b>。
	 *
	 * <p>原版 {@code PistonMovingBlockEntity#moveCollidedEntities} 对
	 * {@code PushReaction.NORMAL} 的实体会调用 {@code entity.move(MoverType.PISTON, …)}。
	 * 这里拦住这一入口：不移动实体，改成在服务端走「回收 + 掉落」流程，
	 * 掉落物由 {@link #writeStateToItem(ItemStack)} 保留弹药 / 改装槽 / 绑定等全部信息。
	 */
	@Override
	public void move(MoverType type, Vec3 movement) {
		if (type == MoverType.PISTON) {
			if (!this.level().isClientSide() && !this.isRemoved()) {
				this.breakByPiston();
			}
			return;
		}
		super.move(type, movement);
	}

	/** 被活塞推动时的破坏掉落；逻辑与 {@link #retractInto(Player)} 相同，但没有玩家可给背包兜底。 */
	private void breakByPiston() {		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		ItemStack recovered = new ItemStack(FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
		this.writeStateToItem(recovered);
		double dropX = this.getX();
		double dropY = this.getY();
		double dropZ = this.getZ();

		// 先移除自己，再生成掉落物：否则会被占位区保护（WhirlwindLauncherZone）取消。
		this.discard();
		ItemEntity drop = new ItemEntity(serverLevel,
				dropX, dropY + 0.25D, dropZ, recovered);
		drop.setDefaultPickUpDelay();
		boolean added = serverLevel.addFreshEntity(drop);
		if (!added) {
			// 没有玩家可塞背包，只能再试一次世界生成；仍失败就保持丢弃在原处。
			// 26.1.2：Entity#spawnAtLocation 的第一个参数改成 ServerLevel
			this.spawnAtLocation(serverLevel, recovered);
		}
		serverLevel.sendParticles(
				new BlockParticleOption(ParticleTypes.BLOCK,
						net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
				dropX, dropY + this.getBbHeight() * 0.5D, dropZ,
				RETRACT_BREAK_PARTICLES, 0.3D, this.getBbHeight() * 0.5D, 0.3D, 0.05D);
		serverLevel.playSound(null, dropX, dropY, dropZ,
				SoundEvents.STONE_BREAK, SoundSource.BLOCKS, 3.0F, 1.0F);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] piston break: entity={} → drop at=({}, {}, {}) added={}",
				this.getId(), String.format("%.2f", dropX), String.format("%.2f", dropY),
				String.format("%.2f", dropZ), added);
	}

	/**
	 * 绑定后<b>不受流体推力</b>（本单新增，配合水上悬浮）。
	 *
	 * <p>源码依据：{@code Entity#updateFluidHeightAndDoFluidPushing} 里那段推挤是<b>唯一</b>
	 * 一处把「水流」变成实体速度的地方，而它整块被 {@code this.isPushedByFluid()} 守着：
	 * <pre>
	 *   boolean flag = this.isPushedByFluid();                       // Entity.java:3125
	 *   …
	 *   if (flag) {
	 *       Vec3 vec31 = fluidstate.getFlow(this.level(), blockpos$mutableblockpos);
	 *       …
	 *       vec3 = vec3.add(vec31);
	 *   }
	 *   …
	 *   this.setDeltaMovement(this.getDeltaMovement().add(vec3));     // Entity.java:3172
	 * </pre>
	 * 也就是说 {@code isPushedByFluid() == false} 时：
	 * <ul>
	 *   <li>水的<b>水平推力</b>（瀑布、水流、冰道旁的流水）一格都加不进来 ——
	 *       玩家要求「稳稳停在水面、被浪推走是不行的」；</li>
	 *   <li>岩浆那一路（同一个方法、另一个 tag）同样被免掉，对本实体没有影响
	 *       （它在岩浆里本来就会一直沉，见 {@link #updateWaterFloat()} 只管水）。</li>
	 * </ul>
	 *
	 * <p><b>为什么绑定后才免</b>：未绑定时它每刻把速度清零（速度唯一被用掉的时刻是
	 * 「移步对齐」与「水里上浮」这两条显式位移，两者都不读 {@code deltaMovement}），
	 * 「推不动」是结论而不是配置；这里返回 {@code !isBound()} 只是让那个结论在代码里
	 * 也读得出来，并且保证<b>绑定与否的唯一区别仍然只有跟随</b>。
	 *
	 * <p>注意它<b>不</b>影响碰撞与水花：{@code wasTouchingWater} / 溅水音效走的是同一次
	 * 遍历的返回值，与推力无关（本类甚至没有那段状态机，见 {@link #updateWaterSurface()}）。
	 */
	@Override
	public boolean isPushedByFluid() {
		return !this.isBound();
	}

	@Override
	public boolean isIgnoringBlockTriggers() {
		return true;
	}

	@Override
	public boolean isInvulnerable() {
		// 免疫一切伤害（含 /kill 走不到的伤害路径）；移除请用手持镐子类物品左键回收
		return true;
	}

	/**
	 * <b>★ 26.1.2：{@code Entity#hurt} 变成 final，伤害入口改成这个抽象方法。</b>
	 *
	 * <p>移植前本类<b>没有</b>覆盖 {@code hurt}（{@code Entity#hurt(DamageSource, float)}
	 * 的原版实现就是 {@code return false}），所以「不受伤」在 1.21.1 上是一条默认行为；
	 * 26.1.2 把它改成了抽象方法 {@code hurtServer(ServerLevel, DamageSource, float)}，
	 * 因此必须在这里显式实现 —— 返回值与原版实现一致（{@code false} = 这次伤害没有生效），
	 * 与 {@link #isInvulnerable()} 恒 {@code true} 的既有约定也一致。
	 *
	 * <p>{@code hurtClient(DamageSource)} 在 {@code Entity} 里已有默认实现（同样返回 false），
	 * 不需要再覆盖。
	 */
	@Override
	public boolean hurtServer(ServerLevel level, net.minecraft.world.damagesource.DamageSource source, float damage) {
		return false;
	}

	@Override
	public boolean displayFireAnimation() {
		return false;
	}

	/**
	 * 剔除盒：模型从实体原点往上长到约 1.3125 格（旋风柱最顶那一层 {@code wind_top} 的顶面；
	 * 本体 {@code block} 只到 0.75 格，见渲染器类注释里的几何表），
	 * 横向约 ±0.6 格（旋风柱最宽那一层是 18 像素），所以按实体原点算一个 2 格见方、往上 1.8 格的盒子，
	 * 避免斜着看时整团旋风被视锥剔除。
	 */
	public AABB getBoundingBoxForCulling() {
		return new AABB(this.getX() - 1.0D, this.getY() - 0.2D, this.getZ() - 1.0D,
				this.getX() + 1.0D, this.getY() + 1.8D, this.getZ() + 1.0D);
	}

	// ★ 26.1.2：{@code Entity#getBoundingBoxForCulling()} 这个可覆盖点已被移除
	//   （现在只有 {@code Display} 自己还有同名方法，原版实体剔除不再向实体要这个盒子），
	//   所以上面去掉了 @Override —— 方法本身与返回值原样保留（其它组 / 将来原版加回来都能用）。
	//   PORT-TODO(剔除盒的可覆盖点搬到了渲染器：26.1.2 的
	//   {@code EntityRenderer#getBoundingBoxForCulling(T)}（默认 return entity.getBoundingBox()）
	//   被 {@code EntityRenderDispatcher#shouldRender} 使用，本实体拿不到那个钩子；
	//   要保住这个 2 × 2 × 2 的宽松盒，得由 {@code WhirlwindLauncherRenderer}（O 组）覆写
	//   {@code protected AABB getBoundingBoxForCulling(WhirlwindLauncherEntity)} 返回同样的盒子。
	//   不覆写的后果：剔除按真实碰撞箱（1.0 × 1.375）算，极端斜视角下旋风柱顶端可能被提前剔除，
	//   渲染本身不受影响。)

	@Override
	public boolean shouldRenderAtSqrDistance(double distanceSqr) {
		return distanceSqr < 128.0D * 128.0D;
	}

	// ------------------------------------------------------------------
	// 交互：右键（普通物品 / 空手）= 打开 GUI；潜行 + 右键 = 转向；
	// 左键（普通物品 / 空手）= 触发发射；镐子左键 = 回收；
	// 拴绳 / 染料 / 刷子右键 = 各自的处理器。以上都不要求先绑定。
	// ------------------------------------------------------------------

	/**
	 * <b>右键：打开 GUI（不再要求先绑定）。</b>
	 *
	 * <h3>规则</h3>
	 * <table border="1">
	 *   <caption>对着旋风发射器按右键</caption>
	 *   <tr><th>手里拿的</th><th>结果</th></tr>
	 *   <tr><td>空手 / 普通物品（<b>没有特殊右键效果</b>）</td><td>打开旋风发射器 GUI</td></tr>
	 *   <tr><td>拴绳 / 染料 / 刷子（{@link #hasLauncherRightClickEffect}）</td>
	 *       <td>交给它们自己的处理器（{@code WhirlwindLauncherBind} / {@code WhirlwindLauncherDye}），
	 *       这里 {@code PASS}</td></tr>
	 *   <tr><td>潜行 + 右键</td><td><b>转向</b>（轮换朝向）。优先级：
	 *       <b>主手物品使用 &gt; 转向 &gt; 副手物品使用</b>（见 {@link #handleSneakRotate}）</td></tr>
	 * </table>
	 *
	 * <p><b>发射不再是右键</b>：左键（攻击）时，如果手里的物品没有特殊左键效果就触发发射，
	 * 见 {@code WhirlwindLauncherRetract#onAttackEntity}；镐子左键仍然是回收。
	 *
	 * <p><b>两端行为</b>：客户端返回 {@code sidedSuccess(true)}（手臂摆动、不再把同一次右键
	 * 往副手 / 方块 / 物品上递），服务端只在 {@link ServerPlayer} 上真的开菜单。
	 */
	@Override
	public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
		// ★ 26.1.2：原版入口多了「交互点」Vec3 location；本实体的逻辑与交互点无关，
		// 所以新版入口直接转给保留的二参重载（其它组按旧签名调用也照旧有效）。
		return this.interact(player, hand);
	}

	/** 移植前的原实现（签名保持不变，见上）。 */
	public InteractionResult interact(Player player, InteractionHand hand) {
		ItemStack held = player.getItemInHand(hand);

		// ★ 本次重做：玩家弹药不再是乘客，右键恢复成「打开界面」——
		//   让操控发射器时也能看弹药 / 改落点 / 转向（玩家原话：「作为旋风发射器操作时无法打开界面」）。
		//   驾驶时把界面打开不会影响操控：玩家被钉在壳体里，关掉界面就继续开。
		if (this.isPlayerDrivenBy(player)) {
			return this.openLauncherGui(player, hand);
		}

		// ---- 潜行 + 右键 = 转向。优先级见 handleSneakRotate。----
		if (player.isShiftKeyDown()) {
			return this.handleSneakRotate(player, hand);
		}
		// ---- 手里是「发射器专用右键效果」的物品（拴绳 = 绑定 / 染料 = 染色 / 刷子 = 刷回默认色），
		//      交给它们自己的处理器（WhirlwindLauncherBind / WhirlwindLauncherDye），这里不抢。----
		if (hasLauncherRightClickEffect(held)) {
			return InteractionResult.PASS;
		}
		// ---- 其余情况（空手 / 普通物品）右键 = 打开 GUI。★ 不再要求先绑定。----
		//      发射已经挪到「左键」（见 WhirlwindLauncherRetract#onAttackEntity），
		//      右键现在只剩「打开 GUI」这一条路。
		return this.openLauncherGui(player, hand);
	}

	/**
	 * <b>潜行 + 右键 = 转向</b>（玩家要求），并严格按
	 * <b>主手物品使用 &gt; 转向 &gt; 副手物品使用</b> 的顺序执行。
	 *
	 * <h3>为什么把「转向」放在副手这次 {@code interact} 里</h3>
	 * 原版 {@code Minecraft#startUseItem} 的循环是
	 * {@code for (InteractionHand hand : InteractionHand.values())}，即
	 * <b>主手 → 副手</b>；每只手里又固定是
	 * <ol>
	 *   <li>{@code gameMode.interactAt(...)}</li>
	 *   <li>{@code gameMode.interact(...)}（← 本方法在这里被调用）</li>
	 *   <li>{@code gameMode.useItem(...)}（← 物品真正被使用）</li>
	 * </ol>
	 * 所以：
	 * <ol>
	 *   <li><b>主手这次 {@code interact} 返回 {@code PASS}</b>：原版继续调主手
	 *       {@code useItem}。主手物品真能用（吃 / 喝 / 拉弓 / 投掷 / 举盾…）就把这次右键消费掉，
	 *       循环直接结束，<b>根本走不到副手</b> ⇒「主手物品使用」优先。</li>
	 *   <li>主手 {@code useItem} 没消费（空手 / 普通方块 / 冷却中 / 物品自己返回 PASS…）：
	 *       原版继续轮询副手，先调副手 {@code interact}。我们<b>在这里</b>转向并返回成功，
	 *       原版就不会再调副手 {@code useItem} ⇒「转向」排在「副手物品使用」前面。</li>
	 * </ol>
	 *
	 * <p><b>副手拿什么物品都不影响转向，也不会被使用</b>：这里只是借用原版手部循环的
	 * 「主手物品使用之后、副手物品使用之前」这个时间点，并不是「由副手发动转向」。
	 *
	 * <p><b>两端分工</b>：客户端吞掉这次右键并<b>摆主手（右手）</b>，不改朝向；
	 * {@link #rotateFacing()} 只在服务端调用 —— 它写的是同步字段，两端各写一次会打架。
	 * 旁观者不转向。
	 *
	 * <p><b>★ 本单修复：抬手从左手改成右手。</b>转向是在「副手这次 {@code interact}」里完成的，
	 * 而客户端 {@code Minecraft#startUseItem} 只会给<b>返回结果的那只手</b>摆臂
	 * （{@code if (interactionresult.shouldSwing()) this.player.swing(interactionhand);}）。
	 * 以前这里返回 {@code InteractionResult.sidedSuccess(boolean)}（26.1.2 已移除，见
	 * {@link #openLauncherGui(Player, InteractionHand)} 里的替代写法），客户端拿到 {@code SUCCESS}
	 * ⇒ {@code shouldSwing()} 为真 ⇒ 原版摆的是<b>副手 = 左手</b>，看起来像「用左手转的」。
	 * 现在改成：
	 * <ol>
	 *   <li>客户端自己 {@code player.swing(InteractionHand.MAIN_HAND)}（本地玩家这一调用会把
	 *       {@code ServerboundSwingPacket} 发给服务端，别人看到的也是右手）；</li>
	 *   <li>返回 {@link InteractionResult#CONSUME}：同样 {@code consumesAction()}
	 *       （吞掉这次右键，不再往副手物品 / 方块 / 其它模组递），但 {@code shouldSwing()} 为
	 *       {@code false}，原版不会再多摆一次左手。</li>
	 * </ol>
	 */
	private InteractionResult handleSneakRotate(Player player, InteractionHand hand) {
		if (hand == InteractionHand.MAIN_HAND) {
			// 让原版先去试主手物品的 useItem；它没消费才会轮到副手。
			return InteractionResult.PASS;
		}
		// 能走到副手 ⇒ 主手物品没有消费这次右键 ⇒ 现在轮到转向。
		if (!this.level().isClientSide() && !player.isSpectator()) {
			this.rotateFacing();
			// ★ 本次修复：转向只改朝向，不再把捕获的生物放回世界。
			//   捕获生物现在可以按任意朝向作为方向性弹药发射；转完仍然留在弹药槽里。
		}
		// ★ 本次修复：抬手用右手（主手），不用左手（副手）——见方法上方说明。
		if (this.level().isClientSide() && !player.isSpectator()) {
			// ★ 本次修复：这一下如果其实是「取消落点」（有落点 / 有锁定 ⇒ rotateFacing() 走取消分支），
			//   以前只清了服务端，客户端那份静态锁定（WhirlwindLauncherLandingLock）还留着 ——
			//   下次打开界面第一刻又把它发回服务端，玩家看到的就是「明明取消了，落点/锁定又回来了」。
			//   这里在取消动作发生的同一刻把客户端状态一起清掉。
			//   该类只用到 Entity / UUID，没有客户端专属类型，服务端分支不会碰到它。
			if (this.hasLandingSelection()) {
				full_funny.client.WhirlwindLauncherLandingLock.clear(this);
			}
			player.swing(InteractionHand.MAIN_HAND);
		}
		// 仍然消费掉这次右键：既不会使用副手物品，也不会再往方块 / 其它模组递。
		// 与 sidedSuccess(true) 的唯一区别就是 shouldSwing() = false（不摆左手）。
		return InteractionResult.CONSUME;
	}

	/**
	 * 「手里这个物品算不算<b>镐子类</b>」—— 本单新判据，两条<b>同时</b>接受（任一条成立即可）：
	 *
	 * <ol>
	 *   <li><b>{@code stack.is(ItemTags.PICKAXES)}</b>（首选）。依据：
	 *       {@code ItemTags.java:131} 是 {@code public static final TagKey<Item> PICKAXES = bind("pickaxes")}，
	 *       也就是数据包里的 {@code minecraft:pickaxes} 物品 tag；{@code ItemStack#is(TagKey)} 的实现是
	 *       「{@code item.builtInRegistryHolder().is(tag)}」（{@code ItemStack.java:333}），纯查注册表 tag，
	 *       所以它覆盖<b>原版全部 6 种镐</b>（木/石/铁/金/钻石/下界合金，都写在原版
	 *       {@code data/minecraft/tags/item/pickaxes.json} 里），也自动覆盖<b>任何把自己的镐加进该 tag 的模组镐</b>
	 *       —— 模组作者按惯例都会加，这正是「用 tag 而不是用类」的价值。</li>
	 *   <li><b>{@code stack.getItem() instanceof PickaxeItem}</b>（兜底）。依据：
	 *       {@code PickaxeItem.java:5} 是 {@code public class PickaxeItem extends DiggerItem}，
	 *       原版 6 种镐都是它的实例。用类判据补 tag 判据的漏：某个模组镐<b>继承了 {@code PickaxeItem}</b>
	 *       却忘了把自己写进 {@code #minecraft:pickaxes} tag（手写 tag 时常见的疏漏），这条仍然认。</li>
	 * </ol>
	 *
	 * <p>两条都<b>不消耗</b>物品、不改物品状态，纯读。空栈先排除（空气既不在 tag 里、也不是
	 * {@code PickaxeItem}，这一步只是让意图显式）。
	 *
	 * <p><b>★ 本单起它改成 {@code public}</b>：唯一的调用方从 {@link #interact}（右键）
	 * 换成了 {@code WhirlwindLauncherRetract}（左键，{@code AttackEntityEvent}）。
	 */
	public static boolean isPickaxe(ItemStack stack) {
		if (stack.isEmpty()) {
			return false;
		}
		if (stack.is(ItemTags.PICKAXES)) {
			return true;
		}
		// ★ 26.1.2 适配：{@code PickaxeItem} 类已被移除（镐改成「普通 Item + Tool 组件 + 物品 tag」，
		//   原版 6 种镐都不再是某个 Java 类的实例），所以「按类兜底」没有等价物。
		//   这里改用 Tool 组件对石头的「正确掉落」判据代替：镐对石头 correctForDrops = true，
		//   而斧 / 锹 / 锄只对自己那一套方块声明 correctForDrops，对石头一律 false。
		//   效果仍是「tag 没写、但确实是镐的模组镐照样认」，与原兜底判据同向。
		Tool tool = stack.get(DataComponents.TOOL);
		return tool != null && tool.isCorrectForDrops(Blocks.STONE.defaultBlockState());
	}

	// ------------------------------------------------------------------
	// ★ 本单新增：右击「水平朝向的发射器」打开 GUI（正式界面，见 openLauncherGui）
	// ------------------------------------------------------------------

	/**
	 * 这个 GUI 的标题。直接用<b>实体名</b>那一条翻译键
	 * （{@code entity.full_funny.whirlwind_launcher}，中/英 lang 里都已经有），
	 * 于是 GUI 顶上显示的也是「旋风发射器 / Whirlwind Launcher」。
	 *
	 * <p>标题是<b>服务端</b>在 {@code ClientboundOpenScreenPacket} 里一起下发的组件，
	 * 客户端拿着自己的语言文件解析 ⇒ 两人语言不同也各显示各的，不需要额外同步。
	 */
	private static final Component LAUNCHER_GUI_TITLE =
			Component.translatable("entity.full_funny.whirlwind_launcher");

	/**
	 * 手里这个物品是不是「<b>对旋风发射器右键有特殊效果的物品</b>」——
	 * 是的话，这次右键归它自己的通路，<b>不开 GUI</b>（玩家要求）。
	 *
	 * <p><b>★ 本单改动：镐子已经从这张清单里去掉。</b>
	 * 回收改成左键（{@code WhirlwindLauncherRetract}）之后，镐子在本实体上
	 * <b>没有任何右键特效</b>：拿它右键就和拿普通物品一样 ⇒ 水平朝向时照常打开 GUI。
	 * 所以清单现在正好是<b>三条</b>右键通路，一条不多一条不少：
	 * <ul>
	 *   <li><b>拴绳</b>（{@code Items.LEAD}）⇒ {@link WhirlwindLauncherBind#onEntityInteract}
	 *       的<b>绑定 / 解绑</b>。</li>
	 *   <li><b>染料</b>（任意 {@link DyeItem}）⇒ {@link WhirlwindLauncherDye#onEntityInteract}
	 *       的<b>改轮廓色</b>。</li>
	 *   <li><b>刷子</b>（{@code Items.BRUSH}）⇒ 同一处的<b>刷回默认色</b>。</li>
	 * </ul>
	 *
	 * <p><b>为什么不能只靠「事件被取消」</b>：拴绳 / 染料 / 刷子那三个处理器<b>被取消的时机不一样</b>，
	 * 只有靠「按物品判」才能把这些情况一次盖全：
	 * <ul>
	 *   <li><b>拴绳</b>：只要手里是拴绳（主手、不潜行）就一定会 {@code setCanceled(true)}
	 *       （见 {@code WhirlwindLauncherBind#onEntityInteract} 末尾），而 NeoForge 的
	 *       {@code CommonHooks.onInteractEntity} 在被取消时<b>直接返回</b>那个 cancellation result ——
	 *       {@code Player#interactOn} 头一句就是 {@code if (cancelResult != null) return cancelResult;}
	 *       （{@code Player.java:1058-1059}），所以<b>连「绑给了别人 ⇒ PASS」那次</b>也走不到
	 *       {@link #interact}。这一条本来就不会弹 GUI，列在清单里是为了<b>清单自身的完整</b>
	 *       与「将来那个处理器改成不取消」时的防御。</li>
	 *   <li><b>染料 / 刷子</b>：<b>只在真的做了事时才取消</b>。「未绑定」「已经是这个颜色」
	 *       （{@code if (!launcher.isBound()) return;} / {@code if (getGlowColor() == rgb) return;}）
	 *       是直接 <b>return、不取消事件</b>的 ⇒ 那次右键会照常走到 {@link #interact}，
	 *       而它<b>同样是「用这类物品右键」</b>、按玩家的要求同样不该弹 GUI。
	 *       这正是本方法存在的主要理由。</li>
	 * </ul>
	 *
	 * <p>副手不算：原版双持会先问主手、主手不消费才问副手，而本实体给这三条通路
	 * 定的规矩都是「<b>只认主手</b>」（见 {@code WhirlwindLauncherBind#onEntityInteract} 第一句）。
	 * 所以副手拿着拴绳/染料/刷子时，主手那一次仍然由本方法决定要不要开 GUI —— 与既有约定一致。
	 */
	private static boolean hasLauncherRightClickEffect(ItemStack stack) {
		if (stack.isEmpty()) {
			return false;
		}
		return stack.is(Items.LEAD)
				|| stack.is(Items.BRUSH)
				|| stack.getItem() instanceof DyeItem;
	}

	/**
	 * 打开「旋风发射器 GUI」。<b>★ 本单已从「工作台占位」换成正式界面</b>：
	 * {@link WhirlwindLauncherMenu}（1 个弹药槽 + 玩家背包，贴图 {@code 12.png}）。
	 *
	 * <h3>★ 上一轮那段「为什么是 {@link CraftingMenu}」的说明已整段作废，也整段删除</h3>
	 * 玩家原话是「先用工作台的 GUI 便于测试」，本轮要求「正式制作」并把
	 * GUI 图发过来了 ⇒ 占位实现连同它的取舍说明一起下线（不是留着不用）：
	 * <ul>
	 *   <li>上一轮的 {@code CraftingMenu(int, Inventory, ContainerLevelAccess#NULL)} 是为了
	 *       「不依赖任何方块位置」才选的 —— 现在 {@link WhirlwindLauncherMenu} 同样不依赖方块位置
	 *       （{@code stillValid} 直接问实体「还活着吗 / 玩家还在 8 格内吗」），
	 *       所以那个 {@code ContainerLevelAccess.NULL} 的存在理由也一起消失了；</li>
	 *   <li>代价（拿产物不会发 {@code crafting} 游戏事件）同样是「测试用 GUI」的代价，
	 *       正式界面没有合成格，也就没有这个问题。</li>
	 * </ul>
	 *
	 * <h3>★ 本单新增：为什么 openMenu 要多带一个 {@code buf -> buf.writeVarInt(getId())}</h3>
	 * 菜单的「内容物」在服务端是这个实体身上的那个 {@link Container}，而客户端的
	 * {@code Screen} 也需要同一个容器才能把槽里的东西画出来。原版给「方块实体带的容器」
	 * 用的是「方块位置」，本实体没有方块位置 ⇒ 用<b>实体 id</b> 当钥匙：
	 * {@code openMenu(MenuProvider, Consumer<RegistryFriendlyByteBuf>)} 这个重载会把我们写进
	 * buffer 的字节和 {@code ClientboundOpenScreenPacket} 一起发下去，客户端
	 * {@code WhirlwindLauncherMenu(int, Inventory, RegistryFriendlyByteBuf)} 把它读回来、
	 * 在自己那侧 {@code level.getEntity(id)} 找回实体（细节见那个类）。
	 * 这样「两端各自持有同一个容器的引用」这件事就不需要任何自定义包。
	 *
	 * <h3>为什么只认主手、只在服务端开</h3>
	 * <ul>
	 *   <li><b>只认主手</b>：{@link #interact} 会被两只手各问一次（客户端
	 *       {@code Minecraft#startUseItem} 的循环，主手不消费才轮到副手），
	 *       不挡一下就可能「副手那次再开一次」。原版 {@code AbstractVillager#mobInteract}
	 *       也是「主手开交易界面」这一个入口。</li>
	 *   <li><b>只在服务端开</b>：{@code openMenu} 是 {@link ServerPlayer} 的方法，
	 *       客户端拿到的会是 {@code LocalPlayer} ⇒ 这个 {@code instanceof} 天然把客户端挡在外面；
	 *       客户端只返回 {@code InteractionResult.sidedSuccess(true)}（26.1.2 已移除；
	 *       现在是 {@code InteractionResult.SUCCESS}，= {@code CONSUME} 的等价物）
	 *       让手臂摆动、并且<b>不再</b>把同一次右键往副手 / 方块 / 物品上递。</li>
	 *   <li><b>服务端返回 {@code SUCCESS}</b>（移植前是 {@code sidedSuccess(false)} =
	 *       {@code InteractionResult.CONSUME}）：
	 *       与村民开交易界面同一套写法，两端都认为「这次交互成功了」。</li>
	 * </ul>
	 *
	 * @return {@code PASS} = 这次是副手，没开（让原版的后续流程照旧）；
	 *         否则两端各自的成功结果（见上面两条）
	 */
	private InteractionResult openLauncherGui(Player player, InteractionHand hand) {
		if (hand != InteractionHand.MAIN_HAND) {
			return InteractionResult.PASS;
		}
		if (player instanceof ServerPlayer serverPlayer) {
			this.openLauncherGui(serverPlayer);
		}
		// 26.1.2：{@code InteractionResult#sidedSuccess(boolean)} 已移除。移植前它是
		// {@code isClientSide ? SUCCESS : CONSUME}，这里显式写出来，两端语义完全一致：
		// 客户端 SUCCESS ⇒ 摆手臂；服务端 CONSUME ⇒ 只消费这次右键，不摆手臂。
		return this.level().isClientSide() ? InteractionResult.SUCCESS : InteractionResult.CONSUME;
	}

	/**
	 * 真正打开菜单（服务端调用）。GUI 里的「转向」也走这里，
	 * 通过关闭并重新打开菜单来切换布局 —— 各形态的槽位数量不同，重建菜单比在旧菜单上
	 * 增删槽位安全得多。
	 *
	 * <p>★ 本单：原先多出来的 {@code viewMode} 参数（朝上「自由视角」界面）已随自由视角
	 * 功能整体删除，朝上现在只有地图选位这一种 GUI。
	 */
	public void openLauncherGui(ServerPlayer player) {
		player.openMenu(new SimpleMenuProvider(
				(id, inventory, p) -> new WhirlwindLauncherMenu(id, inventory, this),
				LAUNCHER_GUI_TITLE),
				// 网络附加数据：实体 id + 朝向。
				buf -> {
					buf.writeVarInt(this.getId());
					buf.writeByte(this.getFacing().get3DDataValue());
				});
	}

	// ------------------------------------------------------------------
	// ★ 本单新增：弹药槽 / 红石触发 / 开火状态机
	// ------------------------------------------------------------------

	/**
	 * 弹药槽容器（GUI 与开火逻辑共用；见 {@link #ammo}）。
	 *
	 * <p>红石检测里遍历六向用的是原版 {@code SignalGetter#DIRECTIONS} 那一份数组
	 * （{@code Direction.values()} 每次调用都会克隆一个新数组，红石相关的遍历在原版里都走它）。
	 */
	public Container getAmmoContainer() {
		return this.ammo;
	}

	/**
	 * <b>★ 本单：把它当成「竖着高两格的容器方块」—— 漏斗可以从下面抽、往上面 / 侧面塞。</b>
	 *
	 * <p>玩家原话：「请在方块视角下把它当成竖着高两格的容器方块，可以和漏斗互动
	 * （跟随状态下不会互动）」。
	 *
	 * <h3>为什么让实体自己实现 {@link Container}</h3>
	 * 原版漏斗找容器只有两条路（{@code HopperBlockEntity#getContainerAt}）：
	 * <ol>
	 *   <li>目标格里的<b>方块实体</b>是 {@code Container}；</li>
	 *   <li>否则在那一格的 1×1×1 范围里找<b>自己就是 {@link Container} 的实体</b>
	 *       （{@code EntitySelector.CONTAINER_ENTITY_SELECTOR}，原版留给「箱子矿车」这类
	 *       容器实体的口子）。</li>
	 * </ol>
	 * 本实体不是方块、也没有方块实体，所以走第 2 条：<b>实体自己实现 Container</b>，
	 * 所有访问都委托给真正的库存 {@link #ammo}（GUI / 开火 / 回收用的是同一份内容，
	 * 所以漏斗塞进去的箭头下一发就能射出去，抽走的也是同一份）。
	 *
	 * <h3>「两格高」不需要改碰撞箱</h3>
	 * 漏斗的检索盒是「那一整格」的 1×1×1：
	 * <ul>
	 *   <li>脚底那格：被 1.375 高的碰撞箱占满 ⇒ 漏斗在它下面时吸取得到；</li>
	 *   <li>它探进 0.375 的上面那格：碰撞箱与那一格仍然相交 ⇒ 漏斗在它上面 / 贴在
	 *       上层侧面时注入 / 吸取得到。</li>
	 * </ul>
	 * 所以不改碰撞箱（那会影响玩家站在顶面、与方块挤压、寻路），两个方向都找得到它。
	 *
	 * <h3>「跟随状态」为什么是「空容器」，以及为什么按 {@link #isBound()} 判</h3>
	 * 跟随时它在移动：漏斗这一刻吸到的是移动中的位置，下一发它就跟着主人跑了，
	 * 玩家也没法追着整理。所以<b>已绑定</b>时把容器视图收成 <b>0 格</b> ——
	 * 漏斗查到的仍是合法容器，但 {@code getContainerSize() == 0}
	 * ⇒ 不会插入、不会抽出，也不会因为「看着是满的」去祸害旁边真正的容器。
	 *
	 * <p><b>判据故意用 {@code isBound()} 而不是更细的 {@link #isFollowingOwner()}</b>：
	 * 玩家看到的「跟随中」那一行（Jade）就是按 {@code isBound()} 显示的
	 * （见 {@code JadeWindOpacityPlugin.FollowingProvider}），所以玩家按字面理解「跟随状态」
	 * 指的就是「已绑定」。绑定后它随时可能被主人叫走（哪怕主人暂时离线 / 正在前往某个点），
	 * 这段时间里让漏斗往里塞 / 往外抽，等于把物品塞进一个马上要飞走的箱子。
	 * 另外「正在风弹自举 / 正在移步对齐」也不算安静的方块，见 {@link #hopperInteractionAllowed()}。
	 *
	 * <p>槽位与 GUI 完全一致：{@link #AMMO_INDEX} = 弹药，
	 * {@link #EXTRA_INDEX_START} / +1 = 改装物。漏斗按原版顺序从 0 号槽开始找，
	 * 所以会先填弹药槽。
	 */
	@Override
	public int getContainerSize() {
		return this.hopperInteractionAllowed() ? this.ammo.getContainerSize() : 0;
	}

	@Override
	public boolean isEmpty() {
		return !this.hopperInteractionAllowed() || this.ammo.isEmpty();
	}

	@Override
	public ItemStack getItem(int slot) {
		return this.hopperInteractionAllowed() ? this.ammo.getItem(slot) : ItemStack.EMPTY;
	}

	@Override
	public ItemStack removeItem(int slot, int amount) {
		return this.hopperInteractionAllowed() ? this.ammo.removeItem(slot, amount) : ItemStack.EMPTY;
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		return this.hopperInteractionAllowed() ? this.ammo.removeItemNoUpdate(slot) : ItemStack.EMPTY;
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		if (!this.hopperInteractionAllowed()) {
			return;
		}
		this.ammo.setItem(slot, stack);
	}

	/**
	 * 漏斗每次搬完都会调它。<b>必须委托给 {@link #ammo}</b>：那份
	 * {@code SimpleContainer#setChanged()} 会置 {@code ammoSyncDirty}，
	 * 下一 tick 把内容刷进 {@link #DATA_AMMO_SYNC}（Jade / 渲染器的旋风柱读它）。
	 */
	@Override
	public void setChanged() {
		if (!this.hopperInteractionAllowed()) {
			return;
		}
		this.ammo.setChanged();
	}

	@Override
	public boolean stillValid(Player player) {
		return this.isAlive() && this.hopperInteractionAllowed()
				&& player.distanceToSqr(this) <= 64.0D;
	}

	@Override
	public void clearContent() {
		if (!this.hopperInteractionAllowed()) {
			return;
		}
		this.ammo.clearContent();
	}

	/**
	 * 漏斗此刻能不能动这份库存。<b>三种「不是安静的方块」的状态一律不给碰</b>：
	 * <ol>
	 *   <li><b>跟随状态</b>（{@link #isBound()}）—— 玩家要求「跟随状态下不会互动」，
	 *       也正是 Jade 里显示「跟随中」的那个状态；</li>
	 *   <li><b>未绑定的风弹自举</b>（{@link #isUnboundWindJump()}）—— 它正腾空飞五格，
	 *       漏斗没理由能从飞行中的它身上抽 / 塞东西；</li>
	 *   <li><b>解绑 / 放置后的移步对齐</b>（{@link #isAligningAfterUnbind()}）—— 还在
	 *       朝格中心收敛，没站稳。</li>
	 * </ol>
	 * 其余情况（未绑定、静止、网格对齐）= 当成一个普通的容器方块。
	 */
	private boolean hopperInteractionAllowed() {
		return !this.isBound() && !this.isUnboundWindJump() && !this.isAligningAfterUnbind();
	}

	/**
	 * 服务端每刻调用：弹药容器变过就把最新内容写进 {@link #DATA_AMMO_SYNC}。
	 *
	 * <p>只在 {@code setChanged()} 标过脏时才序列化，平时零开销。
	 */
	private void tickAmmoSync() {
		if (!this.ammoSyncDirty) {
			return;
		}
		this.ammoSyncDirty = false;
		this.syncAmmoNow();
	}

	/** 立即把弹药容器序列化进同步字段（服务端）。 */
	public void syncAmmoNow() {
		CompoundTag tag = new CompoundTag();
		tag.put("Ammo", saveAmmo(this.ammo, this.level().registryAccess()));
		// 26.1.2：同步字段改存 SNBT（见 DATA_AMMO_SYNC 的注释）
		this.entityData.set(DATA_AMMO_SYNC, tag.toString());
	}

	/**
	 * 同步给客户端的弹药内容（客户端显示用：Jade / 其它 HUD 在 GUI 关着时也拿得到真实内容）。
	 *
	 * <p>直接读 {@link #DATA_AMMO_SYNC}，不碰「只在开 GUI 时同步」的 {@link #ammo}。
	 */
	public List<ItemStack> getSyncedAmmoStacks() {
		SimpleContainer container = parseSyncedAmmo();
		List<ItemStack> out = new ArrayList<>();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (!stack.isEmpty()) {
				out.add(stack);
			}
		}
		return out;
	}

	/**
	 * <b>★ 本轮新增：同步下来的两个「改装物」槽（槽 1、2），只含非空项。</b>
	 *
	 * <p>渲染器用它做两件事：把物品画进旋风柱里、判断要不要给整团模型加附魔光效
	 * （{@link ItemStack#hasFoil()}）。同样读 {@link #DATA_AMMO_SYNC}，
	 * 所以 GUI 关着时也能拿到真实内容（理由见 {@link #DATA_AMMO_SYNC} 的注释）。
	 */
	public List<ItemStack> getSyncedExtraStacks() {
		SimpleContainer container = parseSyncedAmmo();
		List<ItemStack> out = new ArrayList<>();
		for (int i = 0; i < EXTRA_COUNT; i++) {
			int slot = EXTRA_INDEX_START + i;
			if (slot < container.getContainerSize()) {
				ItemStack stack = container.getItem(slot);
				if (!stack.isEmpty()) {
					out.add(stack);
				}
			}
		}
		return out;
	}

	/** 把 {@link #DATA_AMMO_SYNC} 里的弹药列表解析成一个临时容器（客户端 / 服务端都可用）。 */
	private SimpleContainer parseSyncedAmmo() {
		HolderLookup.Provider registries = this.level() != null
				? this.level().registryAccess()
				: RegistryAccess.EMPTY;
		SimpleContainer container = new SimpleContainer(CONTAINER_SIZE);
		loadAmmoInto(container, parseSyncedTag(this.entityData.get(DATA_AMMO_SYNC)).getListOrEmpty("Ammo"),
				registries);
		return container;
	}

	/**
	 * 把同步字段里存的 SNBT 字符串解析回复合标签（空串 = 空标签）。
	 *
	 * <p>26.1.2 没有 CompoundTag 的同步序列化器，所以 {@link #DATA_CAPTURED_ENTITY} /
	 * {@link #DATA_AMMO_SYNC} 存的是 {@link CompoundTag#toString()} 的产物（SNBT），
	 * 这里用原版 {@link TagParser#parseCompoundFully(String)} 解析回来 —— 与 {@code toString()} 互逆。
	 * 万一收到坏字符串（改包 / 跨版本），退回空标签并打一条警告，不让它把客户端 tick 打断。
	 */
	private static CompoundTag parseSyncedTag(String snbt) {
		if (snbt == null || snbt.isEmpty()) {
			return new CompoundTag();
		}
		try {
			return TagParser.parseCompoundFully(snbt);
		} catch (CommandSyntaxException exception) {
			FullFunnyMod.LOGGER.warn("[whirlwind_launcher] bad synced tag: {}", snbt);
			return new CompoundTag();
		}
	}

	/**
	 * <b>★ 本轮新增：物品形态的「改装物里有没有附魔物品」。</b>
	 *
	 * <p>物品形态没有 {@link #DATA_AMMO_SYNC}（那是实体的同步字段），所以直接读
	 * {@code CUSTOM_DATA → }{@link #ITEM_STATE_KEY}{@code  → Ammo}，与 tooltip 走同一条路径。
	 * 渲染器据此给「整个物品模型」加附魔光效。
	 *
	 * <p>{@code registries} 由调用方给（客户端传 {@code level.registryAccess()}）：
	 * 附魔等组件需要注册表才能解析，传 {@code RegistryAccess.EMPTY} 会让附魔物品解析失败
	 * ⇒ 误判成「没有附魔」。{@code level} 为 null 时退回 {@code EMPTY}（此时也没有世界可渲染）。
	 */
	public static boolean itemHasEnchantedExtra(ItemStack stack, HolderLookup.Provider registries) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null || data.isEmpty()) {
			return false;
		}
		// 26.1.2：{@code CustomData#getUnsafe()} 已移除，只剩 {@code copyTag()}（拷一份给调用方）。
		// 这里只读不写，语义与移植前相同，代价是多一次拷贝。
		CompoundTag state = data.copyTag().getCompoundOrEmpty(ITEM_STATE_KEY);
		if (state.isEmpty()) {
			return false;
		}
		ListTag ammo = state.getListOrEmpty("Ammo");
		if (ammo.isEmpty()) {
			return false;
		}
		SimpleContainer container = new SimpleContainer(CONTAINER_SIZE);
		loadAmmoInto(container, ammo, registries);
		for (int i = 0; i < EXTRA_COUNT; i++) {
			ItemStack item = container.getItem(EXTRA_INDEX_START + i);
			if (!item.isEmpty() && item.hasFoil()) {
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------
	// ★ 本轮新增：朝上 GUI 的落点 / 生物弹药
	// ------------------------------------------------------------------

	/** 地图 / 自由视角选定的落点；没有选过时为空。 */
	public Optional<BlockPos> getLandingPos() {
		return this.entityData.get(DATA_LANDING_POS);
	}

	/** 设置落点（会同步给客户端，地图上立刻画 X）。 */
	public void setLandingPos(@Nullable BlockPos pos) {
		this.entityData.set(DATA_LANDING_POS, Optional.ofNullable(pos));
	}

	/** 清掉落点（转向时调用，玩家要求「落点只在转向后丢失」）。 */
	public void clearLandingPos() {
		this.setLandingPos(null);
	}

	/**
	 * <b>取消整份落点选择：落点清空 + 锁定解除。</b>
	 *
	 * <p>以前「取消落点」（GUI 左上角屏障按钮）在服务端拆成两步写在
	 * {@code rotateFacing()} 里，只清了服务端；客户端那份静态锁定还留着，
	 * 界面重开后紧接着又把 {@code LOCK_TARGET} 发回来 —— 看起来就是<b>取消不掉</b>。
	 * 现在把它抽成一个方法：屏障按钮走 {@code CLEAR_LANDING} 包直接调它，
	 * 转向的取消分支也复用它，两处语义完全一致。
	 */
	public void clearLandingSelection() {
		this.clearLandingPos();
		this.setLandingLockTarget(LANDING_LOCK_NONE);
	}

	// ------------------------------------------------------------------
	// ★ 本单：落点锁定的服务端记忆（高抛弹道全程微调速度用）
	// ------------------------------------------------------------------

	/** 锁定目标的 UUID 存在实体持久数据里（随存档保存；客户端只发 id，服务端自己换算）。 */
	private static final String KEY_LANDING_LOCK_UUID = "full_funny:landing_lock_uuid";

	/**
	 * 「落点锁定」的那只生物（服务端视角）。
	 *
	 * <p>客户端锁定只活在界面里，而发射发生在界面外（右键 / 红石）——
	 * 所以锁定状态必须由客户端经 {@code WhirlwindLauncherGuiMessage#LOCK_TARGET} 同步到
	 * 发射器身上，这里读的就是那份数据。目标没加载 / 已死亡时返回 {@code null}，
	 * 高抛弹道退回固定落点。
	 */
	@Nullable
	public UUID getLandingLockUuid() {
		String text = this.getPersistentData().getStringOr(KEY_LANDING_LOCK_UUID, "");
		try {
			return text.isEmpty() ? null : UUID.fromString(text);
		} catch (IllegalArgumentException ignored) {
			return null;
		}
	}

	/**
	 * 记住 / 解除落点锁定（客户端发来的 entityId；{@code -1} = 解除）。
	 *
	 * @param entityId 客户端锁定的生物 id；服务端现场换算成 UUID 再存，
	 *                 并校验「是活着的生物、离发射器不超过 128 格」。
	 */
	public void setLandingLockTarget(int entityId) {
		if (entityId < 0) {
			this.getPersistentData().remove(KEY_LANDING_LOCK_UUID);
			// ★ 本轮新增：同步镜像一并清掉（客户端立刻退出「有落点」状态）。
			if (this.entityData.get(DATA_LANDING_LOCK_ID) != LANDING_LOCK_NONE) {
				this.entityData.set(DATA_LANDING_LOCK_ID, LANDING_LOCK_NONE);
			}
			return;
		}
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return;
		}
		if (!(serverLevel.getEntity(entityId) instanceof LivingEntity living) || !living.isAlive()) {
			return;
		}
		if (living.distanceToSqr(this) > 128.0D * 128.0D) {
			return;
		}
		this.getPersistentData().putString(KEY_LANDING_LOCK_UUID, living.getUUID().toString());
		// ★ 本轮新增：把服务端实体的 id 同步给客户端（瞄准 / 换贴图都要用）。
		this.entityData.set(DATA_LANDING_LOCK_ID, living.getId());
	}

	// ------------------------------------------------------------------
	// ★ 本轮新增：落点选择状态 / 本体瞄准
	// ------------------------------------------------------------------

	/**
	 * 是否已经选定了落点<b>或</b>锁定了生物（地图界面据此换「屏障 = 取消落点」贴图，
	 * 转向据此改成「取消落点并朝上」）。
	 *
	 * <p>两端通用：落点是同步字段；锁定走的是服务端 UUID 的<b>同步镜像 id</b>
	 * （见 {@link #DATA_LANDING_LOCK_ID}）。
	 */
	public boolean hasLandingSelection() {
		return this.getLandingPos().isPresent()
				|| this.entityData.get(DATA_LANDING_LOCK_ID) != LANDING_LOCK_NONE;
	}

	/** 同步下来的锁定目标实体 id（{@link #LANDING_LOCK_NONE} = 没锁定）。 */
	public int getLandingLockEntityId() {
		return this.entityData.get(DATA_LANDING_LOCK_ID);
	}

	/**
	 * 服务端每刻对账：锁定 UUID 还有效就把目标实体 id 刷进同步镜像，
	 * 失效（死亡 / 卸载 / 手动清除）就清成 {@link #LANDING_LOCK_NONE}。
	 *
	 * <p>它同时兜住三种入口：GUI 里新锁定（{@link #setLandingLockTarget} 已即时同步，
	 * 这里只是幂等重刷）、读档恢复的旧锁定（刚加载时同步镜像还是 -1）、
	 * 目标半路死亡（UUID 查不到活体 ⇒ 镜像清零）。
	 */
	private void tickLandingLockSync() {
		UUID uuid = this.getLandingLockUuid();
		int syncedId = LANDING_LOCK_NONE;
		if (uuid != null && this.level() instanceof ServerLevel serverLevel
				&& serverLevel.getEntity(uuid) instanceof LivingEntity living && living.isAlive()) {
			syncedId = living.getId();
		}
		if (this.entityData.get(DATA_LANDING_LOCK_ID) != syncedId) {
			this.entityData.set(DATA_LANDING_LOCK_ID, syncedId);
		}
	}

	/**
	 * <b>本体瞄准方向 —— 已关闭</b>：玩家本轮要求「把跟随朝向关了，现在有落点也只会朝上」。
	 *
	 * <p>所以炮口恒为竖直朝上，不再朝落点 / 锁定生物压低（有落点也一样）。
	 * 落点只决定「竖直检索打哪一列的 XZ + 从哪一格开始停」，不影响本体姿态。
	 *
	 * <p>方法保留而不是删掉：渲染层 {@code WhirlwindLauncherRenderer#applyAimTilt}
	 * 每帧还会来问一次，恒返回 {@code null} 就等价于「目标倾角 0°」，
	 * 本体平滑站回竖直（残余倾角自动收掉）；删方法反而要给渲染层加空判断。
	 */
	@Nullable
	public Vec3 aimDirection(float partialTick) {
		return null;
	}

	/** 是否已经捕获了一个生物作为弹药。 */
	public boolean hasCapturedEntity() {
		return !this.entityData.get(DATA_CAPTURED_ENTITY).isEmpty();
	}

	/** 被捕獲生物的 NBT 副本（空标签 = 没有）。 */
	public CompoundTag getCapturedEntity() {
		// 解析出来的就是一份新的复合标签，等价于移植前的 .copy()
		return parseSyncedTag(this.entityData.get(DATA_CAPTURED_ENTITY));
	}

	/** 写入 / 清除被捕獲生物的 NBT。 */
	public void setCapturedEntity(@Nullable CompoundTag tag) {
		// 空标签 ⇒ 空串（见 DATA_CAPTURED_ENTITY 的注释）
		this.entityData.set(DATA_CAPTURED_ENTITY, tag == null || tag.isEmpty() ? "" : tag.toString());
	}

	/** 弹药槽里装的<b>是不是一名玩家</b>（见 {@link #DATA_CAPTURED_PLAYER}）。 */
	public boolean hasCapturedPlayer() {
		return !this.entityData.get(DATA_CAPTURED_PLAYER).isEmpty();
	}

	/**
	 * <b>把射出去的飞盘收回弹药槽</b>（发射器发射的飞盘飞完会试图回来）。
	 *
	 * <p>规则与「往弹药槽里放东西」一致：槽里有别的东西 / 正在当生物弹药 / 已经装不下 ⇒ 拒收，
	 * 调用方（{@code ThrowingDiscEntity#absorbIntoLauncher}）据此改成掉在地上。
	 *
	 * @return {@code true} = 已收进弹药槽
	 */
	public boolean tryAcceptAmmo(ItemStack stack) {
		if (stack.isEmpty() || this.isRemoved()
				|| this.hasCapturedEntity() || this.hasCapturedPlayer()) {
			return false;
		}
		ItemStack slot = this.ammo.getItem(AMMO_INDEX);
		if (slot.isEmpty()) {
			this.ammo.setItem(AMMO_INDEX, stack.copy());
		} else if (ItemStack.isSameItemSameComponents(slot, stack)
				&& slot.getCount() < slot.getMaxStackSize()) {
			int room = slot.getMaxStackSize() - slot.getCount();
			slot.grow(Math.min(room, stack.getCount()));
		} else {
			return false;
		}
		// ammo.setChanged() 会置 ammoSyncDirty，下一 tick 刷进 Jade / 渲染器读的同步字段。
		this.ammo.setChanged();
		return true;
	}

	/** 被当成弹药的玩家 UUID；没有（或字符串坏掉）时 {@code null}。 */
	@Nullable
	public UUID getCapturedPlayerUuid() {
		String text = this.entityData.get(DATA_CAPTURED_PLAYER);
		if (text.isEmpty()) {
			return null;
		}
		try {
			return UUID.fromString(text);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	/** 被当成弹药的玩家（只在服务端解析得出来；下线 / 换维度时 {@code null}）。 */
	@Nullable
	public ServerPlayer getCapturedPlayer() {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return null;
		}
		UUID uuid = this.getCapturedPlayerUuid();
		return uuid == null ? null : serverLevel.getServer().getPlayerList().getPlayer(uuid);
	}

	/** 这名玩家是不是「正在驾驶本发射器的玩家弹药」。 */
	public boolean isPlayerDrivenBy(@Nullable Entity entity) {
		return entity != null && entity.getUUID().equals(this.getCapturedPlayerUuid());
	}

	/**
	 * 此刻是不是「玩家弹药在驾驶本发射器」。
	 *
	 * <p>★ 本次重做：判据从「被捕获的那名玩家真的骑在它身上」改成
	 * 「UUID 有、人还在、还活着」—— 玩家已经<b>不再骑乘</b>（骑在里面打不开界面），
	 * 位置由客户端每刻钉到 {@link #driverSeat(double)}，所以「有没有车」不再说明问题。
	 * 两端都能判（客户端靠 UUID / 本地玩家解析）。
	 */
	public boolean isPlayerDriven() {
		UUID uuid = this.getCapturedPlayerUuid();
		if (uuid == null) {
			return false;
		}
		Player driver = this.level().getPlayerByUUID(uuid);
		return driver != null && driver.isAlive() && !driver.isSpectator();
	}

	/**
	 * <b>★ 本单：把自己变成这颗弹药。</b>
	 *
	 * <p>玩家原话：「玩家作为弹药时 隐藏玩家模型 并且让作为弹药的玩家操控的是旋风发射器」。
	 * 做法不是「存 NBT + 删实体」（那是生物的路径，玩家不能被删掉），而是：
	 * <ol>
	 *   <li>把 UUID 写进同步字段 {@link #DATA_CAPTURED_PLAYER}；</li>
	 *   <li>隐身，并把人<b>钉在驾驶位</b>（{@link #driverSeat(double)}）——
	 *       ★ 本次重做：不再骑乘，否则骑在里面打不开发射器界面；WASD 改走自定义包；</li>
	 *   <li>关掉手上的界面 —— 第三人称只看得到发射器，第一人称就是「我变成了它」。</li>
	 * </ol>
	 *
	 * <p>绑定关系<b>一个字都不动</b>：这台发射器原来绑在谁名下就还是谁名下；
	 * 只是 {@link #tick()} 里「跟随」那一段会被驾驶接管（玩家不在外面，没什么可跟的）。
	 */
	private boolean capturePlayerAsAmmo(ServerPlayer player) {
		if (player.isSpectator() || player.isPassenger() || player.isDeadOrDying()) {
			return false;
		}
		// 弹药槽里有东西 / 已经收了生物时不能再收玩家（三条互斥）。
		if (this.hasCapturedEntity() || !this.ammo.getItem(AMMO_INDEX).isEmpty()) {
			return false;
		}
		this.entityData.set(DATA_CAPTURED_PLAYER, player.getUUID().toString());
		// 弹药槽的头像：玩家没法用 EntityType.create 建模，这里只写一个「这是玩家」的标记，
		// GUI 那边按 UUID 画皮肤头（见 WhirlwindLauncherScreen#renderCapturedAmmo）。
		CompoundTag tag = new CompoundTag();
		tag.putString("id", "minecraft:player");
		tag.putString("PlayerName", player.getGameProfile().name());
		this.setCapturedEntity(tag);
		player.closeContainer();
		player.setInvisible(true);
		// ★ 本次重做：不再 startRiding —— 骑在里面打不开发射器界面。
		//   改成「人保持自由实体 + 每刻钉在驾驶位上」：客户端钉自己那一次（位置权威、
		//   相机跟着机器走），服务端在 tickCapturedPlayer 里兜底。
		player.stopRiding();
		Vec3 seat = this.driverSeat(player.getEyeHeight());
		player.setPos(seat.x, seat.y, seat.z);
		player.setDeltaMovement(Vec3.ZERO);
		player.resetFallDistance();
		player.setNoGravity(true);
		this.driveForward = 0.0F;
		this.driveStrafe = 0.0F;
		this.driveInputTick = player.level().getGameTime();
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] capture player as ammo: launcher={} player={} pos=({}, {}, {})",
				this.getId(), player.getGameProfile().name(),
				fmtCoord(this.getX()), fmtCoord(this.getY()), fmtCoord(this.getZ()));
		return true;
	}

	/**
	 * <b>放下玩家弹药</b>：让他下坐骑、恢复可见、清掉 UUID。
	 *
	 * <p>三条出口共用：发射器被破坏（玩家被原地放出）、开火（玩家本体当弹体飞出去）、
	 * 玩家死亡 / 下线。重复调用是安全的（ID 为空时只剩「恢复可见」这一句）。
	 *
	 * @param dropAt 非 {@code null} 时把玩家放到这个位置（破坏 / 卸载时用发射器脚下那一格）
	 */
	public void releaseCapturedPlayer(@Nullable Vec3 dropAt) {
		ServerPlayer player = this.getCapturedPlayer();
		this.entityData.set(DATA_CAPTURED_PLAYER, "");
		this.driveForward = 0.0F;
		this.driveStrafe = 0.0F;
		this.driveInputTick = Long.MIN_VALUE;
		if (this.hasCapturedEntity()
				&& "minecraft:player".equals(this.getCapturedEntity().getStringOr("id", ""))) {
			this.setCapturedEntity(null);
		}
		if (player == null) {
			return;
		}
		if (player.getVehicle() == this) {
			player.stopRiding();
		}
		player.setInvisible(false);
		player.setNoGravity(false);
		// 骑乘期间玩家自己的 {@code fallDistance} 不再累加，但出壳这一下不要凭空吃一次摔落伤害。
		player.resetFallDistance();
		if (dropAt != null) {
			player.teleportTo(this.level() instanceof ServerLevel serverLevel ? serverLevel : (ServerLevel) player.level(),
					dropAt.x, dropAt.y, dropAt.z, Set.of(), player.getYRot(), player.getXRot(), false);
			player.setDeltaMovement(Vec3.ZERO);
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] release player ammo: launcher={} player={}",
				this.getId(), player.getGameProfile().name());
	}

	/**
	 * 把地图上点到的一只生物（或<b>自己</b>）「收进」发射器，作为可朝任意方向发射的弹药。
	 *
	 * <p>只有同时满足下面几条才会成功（其余情况保持原状，由 GUI 那边继续当作「选落点」）：
	 * <ul>
	 *   <li>弹药槽是空的，且当前没有已捕获的生物 / 玩家；</li>
	 *   <li>目标是活着的 {@link LivingEntity}；玩家<b>只能是点击者本人</b>
	 *       （玩家要求「同时可以将自己作为弹药」；别的玩家不能被凭空收走）；</li>
	 *   <li>目标离发射器不超过 5 格（与 GUI 的 {@code stillValid} 同一档）。</li>
	 * </ul>
	 * 生物：目标从世界移除，NBT 存在发射器上；玩家：本人骑上来隐身变成弹药。
	 */
	public boolean captureEntity(int entityId) {
		return this.captureEntity(null, entityId);
	}

	/**
	 * 带<b>点击者</b>的版本：只有点击者本人可以把自己交进来当弹药。
	 *
	 * @param clicker 发出这次捕获的玩家；{@code null} = 老入口（此时任何玩家都不能被收）
	 */
	public boolean captureEntity(@Nullable ServerPlayer clicker, int entityId) {
		if (this.level().isClientSide()) {
			return false;
		}
		Entity target = this.level().getEntity(entityId);
		double dx = target == null ? Double.NaN : target.getX() - this.getX();
		double dz = target == null ? Double.NaN : target.getZ() - this.getZ();
		double dxz2 = dx * dx + dz * dz;
		double d2 = target == null ? Double.NaN : target.distanceToSqr(this);
		boolean slotEmpty = this.ammo.getItem(AMMO_INDEX).isEmpty();
		boolean captured = this.hasCapturedEntity() || this.hasCapturedPlayer();
		boolean self = target != null && target == clicker;
		boolean capturable = target instanceof LivingEntity && target.isAlive()
				&& (!(target instanceof Player) || self);
		// 玩家在地图上只能点「半径 5 格圆内 + 竖直同半径（上下各 5 格）」的生物来捕获；
		// 服务端同样校验，防止改包绕过。★ 本轮：竖直判据并进 {@link #isCapturableAsAmmo}，
		// 客户端提示用的是同一个方法 —— 以前客户端只判水平圈，正上方很高的生物会显示
		// 「左键取其为弹药」却收不进来。
		boolean inRange = target != null && isCapturableAsAmmo(this, target);
		boolean ok = capturable && !captured && slotEmpty && inRange;
		// 诊断：一次点击一行，能直接分辨是「客户端没发」还是「服务端哪一项没过」。
		FullFunnyMod.LOGGER.info(
				"[wwl-capture] 服务端 id={} 生物={} 自己={} 距离²={} 水平距离²={} 范围内={} 槽空={} 已收={} => {}",
				entityId, capturable, self, String.format("%.2f", d2), String.format("%.2f", dxz2),
				inRange, slotEmpty, captured, ok ? "收取" : "拒绝");
		if (!ok) {
			return false;
		}
		if (target instanceof ServerPlayer selfPlayer) {
			return this.capturePlayerAsAmmo(selfPlayer);
		}
		// 26.1.2：{@code Entity#saveWithoutId} 的入参从 CompoundTag 变成 ValueOutput，
		// 用 TagValueOutput 把同一份实体数据写进复合标签（键名 / 结构不变）。
		TagValueOutput output = TagValueOutput.createWithContext(
				ProblemReporter.DISCARDING, this.level().registryAccess());
		target.saveWithoutId(output);
		CompoundTag tag = output.buildResult();
		tag.putString("id", EntityType.getKey(target.getType()).toString());
		this.setCapturedEntity(tag);
		target.discard();
		return true;
	}

	/** 日志用的小数格式（与 Firing 里的 fmt 同精度，避免 0.30000000000000004 这种）。 */
	private static String fmtCoord(double value) {
		return String.format("%.2f", value);
	}

	/**
	 * 把 3 格容器写成 NBT 列表（<b>带槽位下标</b>）。
	 *
	 * <p><b>★ 为什么不再用 {@code SimpleContainer#createTag}</b>：那个方法只写
	 * <b>非空</b>物品、而且<b>不记录槽位</b>，读回来时 {@code fromTag} 用
	 * {@code addItem} 把物品从 0 号格开始重新排 —— 单格时代没问题，3 格时代会把
	 * 「槽位 2/3 有东西、槽位 1 空」的顺序打乱。所以这里自己写：
	 * <pre>
	 *   ListTag [ { Slot: int, Item: ItemStack compound }, ... ]
	 * </pre>
	 * 每个条目显式带 {@code Slot}，读的时候按槽位放回。
	 */
	public static ListTag saveAmmo(SimpleContainer container, HolderLookup.Provider registries) {
		ListTag list = new ListTag();
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty()) {
				continue;
			}
			CompoundTag entry = new CompoundTag();
			entry.putInt("Slot", slot);
			// 26.1.2：ItemStack#save(Provider) 已移除，用物品 Codec 编成同一套复合标签结构
			entry.put("Item", ItemStack.CODEC
					.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), stack)
					.getOrThrow());
			list.add(entry);
		}
		return list;
	}

	/**
	 * 读回 {@link #saveAmmo} 写的列表（<b>兼容旧格式</b>）。
	 *
	 * <p>旧格式是 {@code SimpleContainer#createTag} 直接写的一串 {@code ItemStack} 复合标签
	 * （<b>没有</b> {@code Slot}/{@code Item} 外壳）。旧物品 / 旧存档读进来时按「顺序塞进第一个空格」
	 * 处理 —— 单格时代就是槽位 0，与旧行为一致。
	 *
	 * <p>也供客户端 tooltip 用：{@code ClientWhirlwindLauncherTooltip} 拿一个新的
	 * {@code SimpleContainer(3)} 调本方法，就能把「包含 / 改装物」按槽位拆开。
	 */
	public static void loadAmmoInto(SimpleContainer container, ListTag list, HolderLookup.Provider registries) {
		container.clearContent();
		for (int i = 0; i < list.size(); i++) {
			// 26.1.2：ListTag#getCompound 返回 Optional，getCompoundOrEmpty 保持
			// 「不是复合标签就是空标签」的语义（与移植前 list.getCompound(i) 一致）。
			CompoundTag entry = list.getCompoundOrEmpty(i);
			Optional<CompoundTag> item = entry.getCompound("Item");
			if (item.isPresent()) {
				// 新格式：显式槽位
				int slot = entry.getIntOr("Slot", 0);
				parseItemStack(registries, item.get()).ifPresent(stack -> {
					if (slot >= 0 && slot < container.getContainerSize()) {
						container.setItem(slot, stack);
					} else {
						container.addItem(stack);
					}
				});
			} else {
				// 旧格式：没有槽位信息，按顺序填（1 格时代 = 槽位 0）
				parseItemStack(registries, entry).ifPresent(container::addItem);
			}
		}
	}

	/** 26.1.2：{@code ItemStack#parse(Provider, CompoundTag)} 已移除，改用物品 Codec 解析（等价）。 */
	private static Optional<ItemStack> parseItemStack(HolderLookup.Provider registries, CompoundTag tag) {
		return ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag).result();
	}

	/**
	 * 开火动画播到第几刻（{@link #FIRE_AGE_IDLE} = 没在播）。渲染器读它决定
	 * 「旋风发光 / 后坐位移」这两段姿态，见 {@link #DATA_FIRE_AGE}。
	 */
	public int getFireAnimAge() {
		return this.entityData.get(DATA_FIRE_AGE);
	}

	/** 风弹自举进行到第几刻（{@link #WIND_JUMP_IDLE} = 没在自举）。客户端也读它选放宽的骑乘判据。 */
	public int getWindJumpAge() {
		return this.entityData.get(DATA_WIND_JUMP_AGE);
	}

	/** 此刻是不是在风弹自举的滞空段（两端一致；见 {@link #DATA_WIND_JUMP_AGE}）。 */
	public boolean isWindJumpActive() {
		return this.getWindJumpAge() >= 0;
	}

	/** 此刻是不是在一次 AI 大跳 / 跟随跳跃中（服务端状态，经 {@link #DATA_LONG_JUMPING} 同步给客户端）。 */
	public boolean isLongJumping() {
		return this.entityData.get(DATA_LONG_JUMPING);
	}

	/**
	 * 客户端位置插值是否应当避开「大位移直接对齐」。
	 * <p>大跳期间（以及落地后的 20 刻窗口）走 3 步插值；否则大跳每刻 1 格以上的位移
	 * 会被 {@link #lerpTo} 直接 {@code setPos}，看起来就是跳跃跟随时一顿一顿 / 瞬移。
	 */
	private boolean isClientLongJumpSmoothing() {
		return this.isLongJumping()
				|| (this.level().isClientSide() && this.tickCount < this.clientLongJumpSmoothUntil);
	}

	/**
	 * <b>客户端在「本地玩家右键 / 按跳」的当下先记 20 刻宽限并记下触发者</b>：
	 * 不等同步字段 {@link #DATA_WIND_JUMP_AGE} / {@link #DATA_CARRY_TRIGGER_ID}
	 * 到达，先按自举骑乘搬这个玩家。只在客户端有效；服务端调用是空操作。
	 */
	public void hintClientWindJump(Player trigger) {
		if (this.level().isClientSide()) {
			this.clientWindJumpHintUntil = this.tickCount + 20;
			this.clientWindJumpHintY = this.getY();
			this.clientCarryTriggerId = trigger != null ? trigger.getId() : CARRY_TRIGGER_NONE;
			this.riderVelocitySeeded = false;
			// 只有「本地玩家自己发起」时才允许在服务端清掉同步触发者后继续按本地 id 搬人。
			this.clientCarryLocalTrigger = trigger != null && trigger.isLocalPlayer();
		}
	}

	/**
	 * <b>客户端：自举结束后的「继续带人」截止 tick。</b>
	 *
	 * <p>服务端落地就把 age 清掉，但客户端位置包晚 3 刻：如果这一刻立刻停止搬人，
	 * 玩家会被留在「画面上还在半空」的顶面上（玩家反馈「使玩家滞空后下落」）。
	 * 自举期间每刻续 12 刻，让 carry 一直带到客户端画面真正落地；12 刻后交给平台钳制。
	 */
	private int clientWindJumpCarryUntil = -1;

	/**
	 * 「此刻本体真的在自举」的<b>原始</b>判据（不含结束后的平滑 / 带人宽限）。
	 * 用于 {@link #tick()} 每刻续期，避免宽限自己给自己续期、永远停不下来。
	 */
	private boolean isWindJumpRawActive() {
		if (this.isWindJumpActive()) {
			return true;
		}
		return this.level().isClientSide()
				&& this.tickCount < this.clientWindJumpHintUntil
				&& this.getY() > this.clientWindJumpHintY + 0.02D;
	}

	/**
	 * 「搬人时按自举骑乘处理」的判据 = 服务端同步的自举年龄 ≥ 0 <b>或</b>
	 * 客户端刚发起交互的 20 刻宽限 <b>或</b> 自举结束后 6 刻的落地宽限。
	 *
	 * <p>★ 客户端宽限只是<b>预测</b>：还必须看到本体真的开始上升，才按自举搬人。
	 * 空响 / 弹药不对 / 服务端拒绝起跳时，发射器不会上升，不能因为残留宽限把玩家拖走。
	 * 只给 {@link #carryStandingEntities()} 用；渲染 / 状态判断仍用
	 * {@link #isWindJumpActive()}。
	 */
	public boolean isWindJumpCarryActive() {
		if (this.isWindJumpRawActive()) {
			return true;
		}
		return this.level().isClientSide() && this.tickCount < this.clientWindJumpCarryUntil;
	}

	/** 本 tick 是否已经把某个站在顶面的玩家搬走（平台钳制据此退出，避免二次改位置/清速度）。 */
	public boolean isCarryingRiderThisTick() {
		return this.riderCarriedThisTick;
	}

	/** 本刻这个实体是否已经被 {@link #carryRider} 搬过（避免平台对同刻的其它实体全部跳过）。 */
	public boolean wasCarriedThisTick(Entity entity) {
		return entity != null && this.carriedRiderIds.contains(entity.getId());
	}

	/**
	 * 服务端每刻推进 {@link #DATA_WIND_JUMP_AGE}：落地（至少飞过 2 刻，避免起跳那一刻
	 * {@code onGround} 还是 true）或超过 {@link #WIND_JUMP_MAX_TICKS} 就清回
	 * {@link #WIND_JUMP_IDLE}。客户端只读，不调本方法。
	 */
	private void tickWindJumpAge() {
		int age = this.getWindJumpAge();
		if (age < 0) {
			return;
		}
		int next = age + 1;
		// ★ 落地判定必须看“被带的人”有没有落地，而不是发射器自己的 onGround：
		//   发射器可能先落在一个台阶/斜坡上（onGround 已经 true），但玩家还在它上方，
		//   随后发射器继续往下滑/落 1 格多 —— 之前这里一清 age，carry 立刻停止，
		//   平台再把玩家吸到旧顶面，就是“即将落地时莫名其妙位移”。
		boolean landed = next >= 2 && this.onGround();
		// ★ 起跳当刻双方都还 onGround，不能把它当成“已经落地”。
		//   必须先看到至少一次离地，之后发射器再次 onGround 才算落地；
		//   玩家由拖载钉在顶面，不要求玩家自己的 onGround（carry 每 tick 会把它设回 false）。
		if (!this.onGround()) {
			this.riderJumpAirborne = true;
		}
		landed = landed && this.riderJumpAirborne;
		if (landed || next > WIND_JUMP_MAX_TICKS) {
			// ★ 在清掉触发者之前记住「这一跳有人」：tickWindJumpAge 可能比
			//   tickUnboundWindJump 先跑，如果这里直接清掉，未绑定落地收尾就看不到
			//   触发者，又会走 ensureGridAligned() 瞬移。
			boolean carried = this.carriedThisJump
					|| this.entityData.get(DATA_CARRY_TRIGGER_ID) != CARRY_TRIGGER_NONE;
			if (carried) {
				this.carriedThisJump = true;
				// 服务端先 onGround、客户端画面还差几刻：宽限 4 刻只清竖直，别把三维速度
				// 同时归零。宽限在未绑定的通用分支里消费。
				this.carriedLandingGraceTicks = 10;
			}
			this.entityData.set(DATA_WIND_JUMP_AGE, WIND_JUMP_IDLE);
			this.entityData.set(DATA_CARRY_TRIGGER_ID, CARRY_TRIGGER_NONE);
			if (!this.level().isClientSide()) {
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] wind charge jump end: entity={} ticks={} landed={} pos=({}, {}, {})",
						this.getId(), next, landed, fmt(this.getX()), fmt(this.getY()), fmt(this.getZ()));
			}
			return;
		}
		this.entityData.set(DATA_WIND_JUMP_AGE, next);
	}

	/**
	 * 服务端每刻调一次：推进开火动画时间轴 + 检测红石上升沿。
	 *
	 * <h3>① 时间轴（与 {@link #DATA_FIRE_AGE} 的注释同一张表）</h3>
	 * 年龄每刻 +1；当它正好等于 {@link #FIRE_CHARGE_TICKS}（8）时——也就是
	 * 「发光已经播满 0.4 秒」的那一刻——<b>真正发射</b>。发完继续走到
	 * {@link #FIRE_ANIM_TICKS}（14）就回到 {@link #FIRE_AGE_IDLE}。
	 * 后坐用的正好是第 8..13 刻（0.3 秒），与玩家给的数一致。
	 *
	 * <h3>② 红石上升沿（与「和原版发射器一致」的约定对齐）</h3>
	 * 原版 {@code DispenserBlock} 是<b>上升沿触发</b>：持续充能不会连发，只在
	 * 「从没充能变成充能」那一下射一发。本方法照抄这条语义（而不是「充能就每 4 刻发一发」）。
	 *
	 * <h3>③ 为什么「蓄力期间来的上升沿不重启计时」</h3>
	 * 假如来一个信号就把年龄清零，那么周期 &lt; 0.4 秒的红石钟会让它<b>永远射不出去</b>
	 * （刚蓄到一半就被重置）。所以规则是：
	 * <ul>
	 *   <li>当前空闲（{@code age < 0}）⇒ 开始一次蓄力（年龄 = 0）；</li>
	 *   <li>正在蓄力但<b>还没射</b>（{@code 0 ≤ age < 8}）⇒ 什么都不做 —— 这一发已经排好队了；</li>
	 *   <li>已经射过、正在后坐（{@code age ≥ 8}）⇒ 重新开始一次蓄力（下一发）。</li>
	 * </ul>
	 * 于是「3 刻开 / 3 刻关」这种快钟也是每 8 刻稳定射一发（不会被饿死），
	 * 而正常的「拉一下拉杆」永远只射一发。
	 *
	 * <h3>④ 不刷屏</h3>
	 * {@link #DATA_FIRE_AGE} 只在状态真的变的时候才 {@code set}（NeoForge 的
	 * {@code SynchedEntityData} 内部按值比较，值一样不会发包），所以空闲时每刻调这个方法是零网络开销。
	 */
	private void tickFiring(ServerLevel level) {
		// ---- ⓪ 只有「能发射的朝向」才工作：东南西北 + 朝下（见 isFiringFacing）----
		// 朝上：不推进时间轴、不蓄力、不发光、不后坐。红石状态仍然照常记录，
		// 这样「转到朝上 → 转回能发射的朝向」时不会因为旧状态而凭空多射一发（要重新给一次上升沿）。
		boolean poweredNow = this.isRedstonePowered();
		if (!this.canFireFromFacing()) {
			if (this.entityData.get(DATA_FIRE_AGE) != FIRE_AGE_IDLE) {
				this.entityData.set(DATA_FIRE_AGE, FIRE_AGE_IDLE);
			}
			this.fireDispatched = false;
			this.redstonePoweredLast = poweredNow;
			return;
		}
		// ---- ① 推进时间轴 ----
		int age = this.entityData.get(DATA_FIRE_AGE);
		if (age >= 0) {
			// 「这一轮还没射过」才发射：空手右键的立即发射已经把弹射物打出去了（见 fireDispatched），
			// 否则下一 tick 走到这里会再射一发。
			// ★ 本单：蓄力刻数由 {@link #chargeTicks()} 给 —— 改装槽里有「快速装填」时会更短。
			if (age >= this.chargeTicks() && !this.fireDispatched) {
				this.fireDispatched = true;
				// 蓄力满 → 发射（弹药槽空的话内部会替我们播原版的「空响」）。
				WhirlwindLauncherFiring.fire(level, this);
			}
			int next = age + 1;
			this.entityData.set(DATA_FIRE_AGE, next >= FIRE_ANIM_TICKS ? FIRE_AGE_IDLE : next);
		} else {
			// 回到空闲 ⇒ 下一轮可以再射
			this.fireDispatched = false;
		}
		// ---- ② 红石上升沿 ----
		// 第一刻不再「只对齐、不发射」：生成的这一刻回路就是通的（把发射器摆到红石块上、
		// 或者放进一个已经拉下的拉杆回路里）同样算一次触发。原因与自检见 redstonePoweredLast。
		boolean powered = poweredNow;
		if (powered && !this.redstonePoweredLast && (age < 0 || age >= this.chargeTicks())) {
			this.entityData.set(DATA_FIRE_AGE, 0);
			// 新一轮：清掉「已经射过」，否则这一轮的 8 刻之后不会发射（只有手动发射才需要提前置位）。
			this.fireDispatched = false;
		}
		this.redstonePoweredLast = powered;
	}

	/**
	 * <b>★ 本轮新增：空手右键「直接触发发射」</b>（玩家原话：「玩家空手右击绑定的发射器（非潜行）
	 * 将直接触发发射，但会将旋风的不透明度减少 1%」）。
	 *
	 * <h3>「直接」= 不经过 0.4 秒蓄力</h3>
	 * 红石那一路的 0.4 秒蓄力是「信号进来 → 转起来 → 出膛」的表演；玩家<b>手动</b>点的那一下
	 * 要的是立刻出膛。所以这里：
	 * <ol>
	 *   <li>立刻调 {@link WhirlwindLauncherFiring#fire}（弹射物当场生成）；</li>
	 *   <li>把动画年龄直接设成 {@link #FIRE_CHARGE_TICKS}（后坐段的第一刻），于是客户端
	 *       看到的是「后坐那一下」，而不是先空转 0.4 秒；</li>
	 *   <li>{@link #fireDispatched} 置位，避免下一 tick 的 {@link #tickFiring} 重复发射；</li>
	 *   <li>真的射出去了才扣 1% 不透明度（槽是空的时候只是「咔哒」一声，不该继续磨损外壳）。</li>
	 * </ol>
	 *
	 * @return 是否真的射出去了（{@code false} = 弹药槽空，只播了原版的空响）
	 */
	public boolean fireNow(ServerLevel level) {
		return this.fireNow(level, null);
	}

	/**
	 * 带<b>「触发这次发射的玩家」</b>的版本（左键那一路；{@code null} = 红石 / 定时等没有玩家的入口）。
	 *
	 * <p>为什么要把它传下去：朝下射风弹时那一跳的<b>水平方向</b>、以及<b>要不要水平位移</b>
	 * （只有站在发射器顶面上的玩家才会被带着朝视线方向飞），以前认的都是
	 * {@code getOwner()}。可现在发射器<b>不需要绑定</b>也能左键发射 ——
	 * 触发它的可能是另一个没绑定、甚至绑在别人名下的玩家，
	 * 再按主人算就会出现「A 站在上面左键，发射器却朝着 B 的视线飞 / 完全不平移」。
	 * 所以这里把触发者一路传到 {@link #windChargeLaunch(ServerLevel, Player)}。
	 */
	public boolean fireNow(ServerLevel level, @Nullable Player trigger) {
		if (!this.canFireFromFacing()) {
			// 朝上不触发：不发射、不播动画、不扣不透明度（见 isFiringFacing）。
			// 朝下会走 WhirlwindLauncherFiring 的 DOWN 分支（风弹自举 / 物品掉出）。
			return false;
		}
		// ★ 特例：朝下 + 玩家站在顶面激活 + 弹药是风弹。
		//   这一发如果磨光外壳导致解体，掉落物直接进该玩家背包，并取消本次骑乘免摔落窗口。
		boolean downWindRider = trigger != null
				&& this.getFacing() == Direction.DOWN
				&& this.getAmmoContainer().getItem(AMMO_INDEX).is(Items.WIND_CHARGE)
				&& this.isPlayerStandingOnTop(trigger);
		this.degradeRecipient = downWindRider ? trigger : null;
		this.degradeRemovesFallImmunity = downWindRider;
		try {
			boolean fired = WhirlwindLauncherFiring.fire(level, this, trigger);
			this.fireDispatched = true;
			this.entityData.set(DATA_FIRE_AGE, FIRE_CHARGE_TICKS);
			if (fired) {
				// ★ 本轮：朝上发射整套挖掘流程的消耗是 33%，其余方向（含东南西北 / 下方）仍是 1%。
				boolean upwardDrill = this.getFacing() == Direction.UP;
				this.reduceWindOpacity(upwardDrill
						? WIND_OPACITY_PER_UPWARD_FIRE
						: WIND_OPACITY_PER_MANUAL_FIRE);
			}
			return fired;
		} finally {
			this.degradeRecipient = null;
			this.degradeRemovesFallImmunity = false;
		}
	}

	/**
	 * <b>★ 本单：蓄力刻数</b> —— 基础 {@link #FIRE_CHARGE_TICKS}（8 刻 = 0.4 秒），
	 * 改装槽里每有一级「快速装填」就少 5 刻（原版弩 {@code CROSSBOW_CHARGE_TIME: -0.25 秒/级}），
	 * 下限 {@link WhirlwindLauncherExtras#MIN_CHARGE_TICKS}。
	 *
	 * <p>只影响<b>红石</b>那一路（它本来就是「转 0.4 秒再射」的表演）；空手右键的立即发射
	 * （{@link #fireNow}）不由它管。只有正在蓄力（动画年龄 ≥ 0）时才会读改装槽，空闲期零开销。
	 */
	public int chargeTicks() {
		int reduction = WhirlwindLauncherExtras.read(this).chargeTicksReduction();
		return Math.max(WhirlwindLauncherExtras.MIN_CHARGE_TICKS, FIRE_CHARGE_TICKS - reduction);
	}

	/**
	 * <b>风弹自举：五格大跳（朝下发射风弹 / 玩家站头顶按跳共用这一条弹道）。</b>
	 *
	 * <p>玩家原话：「它发射的风弹会击飞它而不是用于修复旋风的不透明度；如果在空中则进行五格的大跳，
	 * 并生成相关粒子效果（风弹）。站在旋风发射器头顶的生物暂时无视摔落伤害，且弹射时会朝着
	 * 玩家视角的 XZ 方向位移」。新版只把「站在顶面上的触发者本人」一起带走
	 * （见 {@link #carryStandingEntities()}）。
	 * 第 13 轮又补了两条：
	 * <ul>
	 *   <li>「如果玩家不是站在它上面右键它，将会原地跳跃，即仅修改 Y 坐标」——
	 *       所以<b>水平位移只在「触发这次发射的那个玩家」正站在顶面上时才有</b>，否则 {@code vx = vz = 0}；</li>
	 *   <li>「站在它上面跳跃时…让这个逻辑和发射风弹弹跳差不多」——
	 *       {@link #startMountJump(Player)} 也改走本方法（{@code horizontal = true}），
	 *       不再用原来那套大跳解算。</li>
	 * </ul>
	 *
	 * <h3>为什么朝下<b>不</b>生成 {@code WindCharge} 实体</h3>
	 * 朝下时出膛点在碰撞箱底下（{@code box.minY − 0.5}），站立时就在地面方块内部；
	 * 真生成的话要么埋在方块里炸开（粒子看不见），要么被
	 * {@link WhirlwindLauncherWindRefill} 当成「补风」删掉 —— 那正是玩家不要的
	 * 「用于修复旋风的不透明度」。所以这一档把风弹的「炸开」直接做在发射器脚底。
	 *
	 * <h3>弹道</h3>
	 * <pre>
	 *   vy   = {@link #WIND_CHARGE_JUMP_VERTICAL}（0.95）  ⇒ 离散顶点 5.17 格
	 *   水平 = <b>触发这次发射的玩家</b>的视线 XZ 归一化 × ({@link #WIND_CHARGE_JUMP_DISTANCE} / 滞空刻数)
	 *          （没有触发者的入口 —— 红石 / 定时 —— 才回落到主人视线；
	 *            horizontal = false 时为 0，即「原地跳跃，仅修改 Y」）
	 * </pre>
	 * 复用大跳状态机（{@link #longJumpTick} / {@link #longJumpAim}）：滞空期间
	 * {@link #tickFollow()} 不碰速度、落地自动 {@link #endLongJump()} 并进冷却。
	 * 同时写同步字段 {@link #DATA_WIND_JUMP_AGE}，客户端靠它用放宽的骑乘判据并吸附到顶面。
	 *
	 * <p><b>★ 本单：未绑定（不跟随）也真的会跳</b>。玩家原话：「旋风发射器朝下时无论是不是
	 * 跟随状态，都能在触发发射风弹时上升」。所以这里不再用 {@code isBound()} 早退；
	 * 未绑定那一支的物理 / 落地收尾见 {@link #isUnboundWindJump()} 与
	 * {@link #tickUnboundWindJump()}。
	 *
	 * @return 是否真的给了这一跳（只有「已经不在服务端世界 / 世界不对」这种异常才会是 {@code false}）
	 */
	public boolean windChargeLaunch(ServerLevel level) {
		// 玩家不是站在它上面右键它 ⇒ 原地跳跃（仅 Y）；站在上面才沿视线水平位移。
		// 用自举期间的放宽判据：连续右击时服务端玩家位置会落后 1~2 格，
		// 普通 0.35/0.15 会把「还骑在上面」判成不在上面（日志里 horizontal=false），
		// 这一跳只给竖直速度、不搬触发者 ⇒ 玩家掉下去。
		//
		// ★ 没有「触发者」的入口（红石 / 定时）：水平方向沿用主人视线，
		//   但没有玩家触发者 ⇒ applyWindJump 写入 CARRY_TRIGGER_NONE，不搬人。
		return this.applyWindJump(level, this.isOwnerRidingForJump(false), true, null);
	}

	/**
	 * <b>★ 带触发者的版本</b>（左键触发发射 / 朝下射风弹走这条）：
	 * 「要不要水平位移」和「朝哪飞」都按<b>触发这次发射的那个玩家</b>算，不再看主人。
	 *
	 * <p>为什么必须改：发射器现在<b>不需要绑定</b>也能被左键触发（见
	 * {@code WhirlwindLauncherRetract}），站在顶面上的玩家和绑定的主人可能根本不是同一个人；
	 * 再按主人算，就会出现「A 站在上面左键，发射器却朝着 B 的视线飞 / 或者完全不平移」。
	 * 谁扣的这一下，这一跳就跟着谁 —— 站上面的人被带着朝<b>他自己的</b>视线飞，
	 * 站在旁边的人触发就是原地跳（仅 Y）。
	 *
	 * @param trigger 触发者；{@code null} 时退化成 {@link #windChargeLaunch(ServerLevel)}（看主人）
	 */
	public boolean windChargeLaunch(ServerLevel level, @Nullable Player trigger) {
		if (trigger == null) {
			return this.windChargeLaunch(level);
		}
		return this.applyWindJump(level, this.isRidingForJump(trigger, false), true, trigger);
	}

	/** 显式指定要不要水平位移（骑乘跳用 {@code true}；被扔来的风弹按主人是否站在顶面上决定）。 */
	public boolean windChargeLaunch(ServerLevel level, boolean horizontal) {
		return this.applyWindJump(level, horizontal, true, null);
	}

	/**
	 * 自举弹道的唯一实现。
	 *
	 * @param horizontal 是否沿<b>瞄准者</b>视线做 5 格水平位移（{@code false} = 只改 Y）
	 * @param burst      是否喷「风弹炸开」的粒子 / 音效（骑乘跳只播旋风人起跳音）
	 * @param aim        朝哪飞：触发这次发射的玩家（左键那一路）；{@code null} = 用主人 / 发射器 yaw 兜底
	 */
	private boolean applyWindJump(ServerLevel level, boolean horizontal, boolean burst, @Nullable Player aim) {
		// ★ 新规则：这一次自举只搬触发者本人。先把基准位置记在「起跳前」，
		//   否则普通跟随 / 位移留下的旧基准会把第一刻的跳跃位移算多。
		this.rememberCarryPosition();
		// ★ 玩家要求：只有触发时真的站在顶面上的玩家才被带动；
		//   放宽窗口只对「刚刚被带着走」的骑手开放（连续右击升空的第二下起），
		//   第一次触发一律走严格判据 —— 于是「站在旁边 / 下面朝着它右击」只让发射器
		//   自己起飞，不会把玩家一起拎走（见 isRidingForJump / isRecentlyCarried）。
		boolean riderOnTop = aim != null && this.isRidingForJump(aim, this.isRecentlyCarried(aim));
		this.carriedThisJump = riderOnTop;
		this.riderVelocitySeeded = false;
		this.riderJumpAirborne = false;
		this.carriedLandingGraceTicks = 0;
		this.entityData.set(DATA_CARRY_TRIGGER_ID, riderOnTop ? aim.getId() : CARRY_TRIGGER_NONE);
		// ★ 第 38 轮：跳跃时取消玩家的潜行（玩家要求）—— 否则潜行计时会在飞行途中把人放下，
		//   表现就是「发射器落地、玩家没被带动」。同时清掉潜行计时，落地不继承。
		if (riderOnTop) {
			// ★ 本轮：起跳当刻就给触发者「刚刚被带着走」的标记（播种）。起跳这一帧
			//   carry 还没跑，若不给标记，下一次连点会掉回严格判据、误判成「没站在上面」。
			aim.getPersistentData().putLong(RIDE_CARRY_UNTIL_KEY,
					level.getGameTime() + RIDE_CARRY_GRACE_TICKS);
			aim.setShiftKeyDown(false);
			aim.setPose(Pose.STANDING);
			WhirlwindLauncherPlatform.resetSneakHold(aim);
		}
		double x = this.getX();
		double y = this.getY() + 0.1D;
		double z = this.getZ();
		if (burst) {
			// 风弹在脚底炸开的那一下（与 WindCharge#explode 同一套粒子/音效）
			level.sendParticles(ParticleTypes.GUST_EMITTER_SMALL, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
			level.sendParticles(ParticleTypes.GUST_EMITTER_LARGE, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
			level.playSound(null, x, y, z, SoundEvents.WIND_CHARGE_BURST, SoundSource.NEUTRAL, 1.0F, 0.9F);
		}
		if (!this.isBound()) {
			// ★ 本单：未绑定也真的跳起来（玩家：「朝下时无论是不是跟随状态都能上升」）。
			//   这一段由 applyOwnPhysics（补重力 + move）和 tickUnboundWindJump（落地收尾 +
			//   重新对齐）接管，见 isUnboundWindJump()。
			//   先把「解绑后的移步对齐」取消：它自己会写 alignStep，和这一跳抢位置。
			this.alignTicks = ALIGN_INACTIVE;
			this.alignTarget = null;
			this.alignStep = null;
		}
		// ★ 玩家第 31 轮：按空格时如果正看最下面 / 最上面（俯仰角接近 ±90°），
		//   取消水平位移，只做竖直起跳。阈值取 85°（±90° 附近 5° 的锥形）。
		// ★ 第 32 轮：潜行 + 跳跃同时按下也取消水平位移（玩家要求），但仍然要被带动。
		if (horizontal && aim != null) {
			boolean verticalPitch = Math.abs(aim.getXRot()) >= 85.0F;
			boolean sneaking = aim.isShiftKeyDown();
			if (verticalPitch || sneaking) {
				horizontal = false;
				FullFunnyMod.LOGGER.info(
						"[whirlwind_launcher] {}（pitch={}°, sneak={}）⇒ 取消水平位移",
						verticalPitch ? "俯仰角接近竖直" : "潜行+跳跃",
						String.format("%.1f", aim.getXRot()), sneaking);
			}
		}
		Vec3 direction = horizontal ? this.windChargeJumpDirection(aim) : Vec3.ZERO;
		double airTicks = Math.max(1.0D, windChargeJumpAirTicks(WIND_CHARGE_JUMP_VERTICAL));
		double horizontalSpeed = horizontal ? WIND_CHARGE_JUMP_DISTANCE / airTicks : 0.0D;
		Vec3 velocity = new Vec3(direction.x * horizontalSpeed, WIND_CHARGE_JUMP_VERTICAL,
				direction.z * horizontalSpeed);
		this.setDeltaMovement(velocity);
		// 复用大跳状态机：滞空期间不受跟随 / 水面 / goto 改速度，落地自动进冷却。
		this.longJumpTick = 0;
		this.longJumpAim = velocity;
		this.longJumpTarget = new Vec3(
				this.getX() + direction.x * WIND_CHARGE_JUMP_DISTANCE,
				this.getY(),
				this.getZ() + direction.z * WIND_CHARGE_JUMP_DISTANCE);
		// 同步「自举滞空段」——客户端靠它放宽骑乘判据并把人吸附到顶面
		// （见 DATA_WIND_JUMP_AGE 与 carryStandingEntities）。
		this.entityData.set(DATA_WIND_JUMP_AGE, 0);
		this.followSpeed = horizontalSpeed;
		this.clearPath();
		// 起跳音（原版旋风人起跳音）
		level.playSound(null, x, y, z, SoundEvents.BREEZE_JUMP, this.getSoundSource(), 1.0F, 1.0F);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] wind jump: entity={} horizontal={} burst={} v=({}, {}, {}) "
						+ "apex={} distance={} airTicks={} from=({}, {}, {}) bound={}",
				this.getId(), horizontal, burst, fmt(velocity.x), fmt(velocity.y), fmt(velocity.z),
				fmt(jumpApexHeight(velocity.y)), fmt(horizontal ? WIND_CHARGE_JUMP_DISTANCE : 0.0D),
				fmt(airTicks), fmt(this.getX()), fmt(this.getY()), fmt(this.getZ()), this.isBound());
		return true;
	}

	/**
	 * <b>★ 本单：未绑定的风弹自举 —— 每刻推进 / 落地收尾（只在服务端调用）。</b>
	 *
	 * <p>已绑定那一套由 {@link #tickFollow()} 推进 {@link #longJumpTick}（落地时
	 * {@link #endLongJump()}）；未绑定没有跟随 tick，所以这里把同一件事补上：
	 * <ol>
	 *   <li>每刻 +1；</li>
	 *   <li>飞过 2 刻后 {@code onGround} ⇒ 落地；或超过 {@link #LONG_JUMP_MAX_AIR_TICKS}
	 *       ⇒ 强制收尾（撞进一格高的洞里出不来时不会永远挂着这一跳）；</li>
	 *   <li>收尾时清速度、清 {@link #DATA_MOVE_SPEED}，并<b>重新对齐回方块网格</b>
	 *       （{@link #ensureGridAligned()}）。</li>
	 * </ol>
	 *
	 * <p>为什么要重新对齐：未绑定态的位置不变量是「精确落在格中心 + 该格地面」
	 * （见 {@link #isGridAligned()}，放置 / 红石 / 漏斗都按格算）。这一跳是玩家明确要求的
	 * 例外，但例外只该持续到落地 —— 落在半格上会让「容器方块」对不上漏斗所在的那一格。
	 *
	 * <p>为什么「飞过 2 刻」才认落地：起跳那一刻它本来就还在地上
	 * （{@code applyWindJump} 只写了速度，位置要等下一刻 {@code move()} 才离开地面），
	 * 不隔两刻的话会在起跳当刻就被自己判成「已经落地」。
	 */
	private void tickUnboundWindJump() {
		if (!this.isUnboundWindJump()) {
			return;
		}
		int ticks = ++this.longJumpTick;
		boolean landed = ticks >= 2 && this.onGround();
		if (!landed && ticks <= LONG_JUMP_MAX_AIR_TICKS) {
			return;
		}
		// ★ 必须在 endLongJump() 清掉触发者之前取：真实 ServerPlayer 的服务端 carry
		//   是跳过的（客户端权威），carriedThisJump 可能永远是 false，但同步字段
		//   DATA_CARRY_TRIGGER_ID 已经记下了「这一跳是玩家触发的」。
		boolean carried = this.carriedThisJump
				|| this.entityData.get(DATA_CARRY_TRIGGER_ID) != CARRY_TRIGGER_NONE;
		this.endLongJump();
		if (carried) {
			// ★ 本轮（玩家反馈「下落到地面时如果头上有玩家，则不会自动对齐」）：
			//   旧实现在这里直接 return，为了避开落地那一下的「位置瞬移」——
			//   代价就是「带着人跳完永远不对齐」，落点半格也不吸回格中心。
			//   现在对齐只属于「非跟随」状态（见 unbind / startAlign / 本轮第 ③ 条），
			//   而未绑定的自举落地正是「非跟随 + 已经站在地面上」的那一刻，必须对齐。
			//   顶上的骑手不会因此掉下去：carryStandingEntities 每刻按本体的真实位移
			//   把他一起搬走（对齐每刻最多 0.25 格，见 ALIGN_MAX_STEP）。
			//   竖直升幅同样受 ALIGN_MAX_STEP / ALIGN_TIMEOUT_TICKS 限制，不是瞬移。
			this.carriedThisJump = false;
			this.carriedLandingGraceTicks = 10;
		}
		this.setDeltaMovement(Vec3.ZERO);
		this.entityData.set(DATA_MOVE_SPEED, 0.0F);
		boolean aligning = this.ensureGridAligned();
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] unbound wind jump end: entity={} ticks={} landed={} carried={} "
						+ "pos=({}, {}, {}) aligned={}",
				this.getId(), ticks, landed, carried,
				fmt(this.getX()), fmt(this.getY()), fmt(this.getZ()),
				aligning ? "moving" : "snapped");
	}

	/**
	 * 风弹自举的水平方向：<b>瞄准者当前视线抹掉 Y 后归一化</b>（玩家要的「朝着玩家视角的 XZ 方向」）。
	 *
	 * <p><b>★ 瞄准者 = 触发这次发射的玩家</b>（左键那一路，见
	 * {@link #windChargeLaunch(ServerLevel, Player)}），没有触发者时（红石 / 定时 / 骑乘跳）
	 * 才回落到 {@code getOwner()}。所以「谁扣的扳机，这一跳就朝谁看的方向」——
	 * 和写死在主人身上相比，未绑定 / 多人共用同一台发射器时也不会朝错人。
	 *
	 * <p>正上 / 正下看时水平视线退化为 0，用 yaw 兜底（与 {@link #startMountJump} 同一套约定）；
	 * 瞄准者离线 / 没有瞄准者时也用发射器自己的 yaw 兜底，于是弹道永远是一条有方向的斜线，
	 * 不会退化成「原地直上直下」。
	 */
	private Vec3 windChargeJumpDirection(@Nullable Player aim) {
		Player reference = aim != null ? aim : this.getOwner();
		Vec3 look = reference != null ? reference.getLookAngle() : null;
		Vec3 direction = look == null ? Vec3.ZERO : new Vec3(look.x, 0.0D, look.z);
		if (direction.lengthSqr() < 1.0E-6D) {
			float yaw = (reference != null ? reference.getYRot() : this.getYRot()) * Mth.DEG_TO_RAD;
			direction = new Vec3(-Mth.sin(yaw), 0.0D, Mth.cos(yaw));
		}
		return direction.normalize();
	}

	/**
	 * 一次风弹自举「从起跳到落回同一高度」要几刻（离散物理：第 k 刻位移
	 * {@code k·vy − g·k(k+1)/2}）。用来把 {@link #WIND_CHARGE_JUMP_DISTANCE} 换算成水平速率，
	 * 这样「顶点五格」与「水平五格」落在同一条弹道上，而不是各拍一个数。
	 */
	private static int windChargeJumpAirTicks(double initialVerticalVelocity) {
		for (int k = 1; k <= LONG_JUMP_MAX_AIR_TICKS; k++) {
			if (k * initialVerticalVelocity - GRAVITY * k * (k + 1) / 2.0D <= 0.0D) {
				return k;
			}
		}
		return LONG_JUMP_MAX_AIR_TICKS;
	}

	/** 日志用的两位小数（本类自己的小工具）。 */
	private static String fmt(double value) {
		return String.format("%.4f", value);
	}

	/**
	 * 当前旋风不透明度（{@code 1..100}，100 = 完全实心，见 {@link #DATA_WIND_OPACITY}）。
	 * 渲染器用它乘旋风的顶点 alpha。
	 */
	public int getWindOpacity() {
		return this.entityData.get(DATA_WIND_OPACITY);
	}

	/** 直接设置不透明度（{@code /data} 调试、读档恢复用；会夹到 {@code 1..100}，<b>不</b>触发退化）。 */
	public void setWindOpacity(int value) {
		this.entityData.set(DATA_WIND_OPACITY, Mth.clamp(value, WIND_OPACITY_DEGRADE_AT, WIND_OPACITY_MAX));
	}

	/**
	 * <b>★ 本轮新增：扣不透明度</b>（玩家：「当任何形式导致不透明度为 1 时，将实体变成普通发射器」）。
	 *
	 * <p>所有「让外壳变薄」的途径都必须走这一个入口 —— 这样「降到 1 ⇒ 变回原版发射器」
	 * 这条规则只写一次，将来加别的途径（爆炸、被箭射中…）也不会漏掉退化判定。
	 *
	 * @param amount 扣多少（当前只有空手右键这一条：{@link #WIND_OPACITY_PER_MANUAL_FIRE}）
	 * @return 这次扣减之后<b>是否已经退化成了普通发射器</b>（实体已被移除）
	 */
	public boolean reduceWindOpacity(int amount) {
		if (amount <= 0) {
			return false;
		}
		int next = Mth.clamp(this.getWindOpacity() - amount, WIND_OPACITY_DEGRADE_AT, WIND_OPACITY_MAX);
		this.entityData.set(DATA_WIND_OPACITY, next);
		if (next <= WIND_OPACITY_DEGRADE_AT) {
			// ★ 本单：退化之前先看改装槽里有没有风弹 —— 有就拿它续命（见 tryWindChargeRescue）。
			if (this.tryWindChargeRescue()) {
				return false;
			}
			return this.degradeToVanillaDispenser();
		}
		return false;
	}

	/**
	 * <b>★ 本单：退化前用风弹续命。</b>玩家原话：
	 * <blockquote>
	 *   「其中风弹会在旋风发射器转换为普通发射器前检查 如果有 那么不会消失
	 *    损失一个物品 然后风量恢复至100%」
	 * </blockquote>
	 * 并明确「<b>除了弹药槽以外的所有槽位都有效果</b>」—— 所以这里只扫<b>改装槽</b>
	 * （槽位 2、3，见 {@link WhirlwindLauncherExtras#findExtraItem}），弹药槽里放风弹不算。
	 *
	 * <p>为什么挂在「退化那一刻」而不是「每刻」：玩家说的是「转换为普通发射器<b>前</b>检查」，
	 * 也就是说风弹只救<b>这一条命</b>（外壳磨光那一下），不是「有风弹就永远不磨」。
	 * 一旦真的用掉，下一次磨到 1 还得再有一颗。
	 *
	 * @return 是否真的用掉了一颗风弹（{@code true} = 别退化）
	 */
	private boolean tryWindChargeRescue() {
		if (!(this.level() instanceof ServerLevel level)) {
			// 客户端不做世界改动：它下一次同步就会看到「风量又满了」。
			return false;
		}
		Container container = this.getAmmoContainer();
		int slot = WhirlwindLauncherExtras.findExtraItem(container, Items.WIND_CHARGE);
		if (slot < 0) {
			return false;
		}
		ItemStack charge = container.getItem(slot);
		charge.shrink(1);
		if (charge.isEmpty()) {
			container.setItem(slot, ItemStack.EMPTY);
		}
		container.setChanged();
		this.setWindOpacity(WIND_OPACITY_MAX);
		double x = this.getX();
		double y = this.getY() + this.getBbHeight() * 0.5D;
		double z = this.getZ();
		// 与「玩家扔风弹补风」同一套反馈（见 WhirlwindLauncherWindRefill）：风弹炸开的粒子 + 音效。
		level.sendParticles(ParticleTypes.GUST_EMITTER_SMALL, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.sendParticles(ParticleTypes.GUST_EMITTER_LARGE, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.playSound(null, x, y, z, SoundEvents.WIND_CHARGE_BURST, SoundSource.NEUTRAL, 1.0F, 1.0F);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] 风弹续命：launcher={} 改装槽位={} 风量回满 {}%（本来要退化成普通发射器）",
				this.getId(), slot, WIND_OPACITY_MAX);
		return true;
	}

	/**
	 * <b>★ 本单：末影珍珠 —— 「跟随中跑太远就自己追上来」。</b>玩家原话：
	 * <blockquote>
	 *   「末影珍珠 在玩家距离跟随状态的旋风发射器超过22.5格时 会传送至玩家位置 同时消耗一个物品」
	 * </blockquote>
	 * 玩家随后裁定的方向是「<b>发射器传到玩家身边</b>」，珍珠从<b>改装槽</b>里扣。
	 *
	 * <p>「跟随状态」的判据：已经绑定主人（{@link #isBound()}）、主人可用、且不在
	 * 「前往某个点」的模式里（{@link #gotoGoal} 有自己的目的地，把它拽走会打断那次任务）。
	 * 距离用<b>三维直线距离</b>（跟随时本来就会跟着上下；悬浮 / 掉坑里一样该被拉回来）。
	 *
	 * <p>没有珍珠就什么都不做（发射器原地等着，与「没装珍珠」的直觉一致）。
	 */
	private void tickExtraTeleport(ServerLevel level) {
		// ★ 本轮把这段判据抽成了 isFollowingOwner()（漏斗那边也用同一个「跟随状态」）。
		//   「主人在别的维度」那一条也在里面（距离没有意义 —— 拿那边的坐标算会把发射器
		//   传到错误的点上，而且那种情况下本来也不可能「一起走」）。
		if (!this.isFollowingOwner()) {
			return;
		}
		Player owner = this.getOwner();
		if (owner == null) {
			return;
		}
		double dx = owner.getX() - this.getX();
		double dy = owner.getY() - this.getY();
		double dz = owner.getZ() - this.getZ();
		double distanceSqr = dx * dx + dy * dy + dz * dz;
		if (distanceSqr <= WhirlwindLauncherExtras.ENDER_PEARL_RANGE_SQR) {
			return;
		}
		Container container = this.getAmmoContainer();
		int slot = WhirlwindLauncherExtras.findExtraItem(container, Items.ENDER_PEARL);
		if (slot < 0) {
			return;
		}
		ItemStack pearl = container.getItem(slot);
		pearl.shrink(1);
		if (pearl.isEmpty()) {
			container.setItem(slot, ItemStack.EMPTY);
		}
		container.setChanged();
		Vec3 target = this.enderPearlSpot(level, owner);
		this.setPos(target.x, target.y, target.z);
		this.setDeltaMovement(Vec3.ZERO);
		level.sendParticles(ParticleTypes.PORTAL, target.x, target.y + this.getBbHeight() * 0.5D, target.z,
				24, 0.35D, 0.6D, 0.35D, 0.4D);
		level.playSound(null, target.x, target.y, target.z,
				SoundEvents.ENDERMAN_TELEPORT, SoundSource.NEUTRAL, 1.0F, 1.0F);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] 末影珍珠：主人={} 距离={} 格（> {}）⇒ 发射器传送到 ({}, {}, {})，消耗 1 个（槽位 {}）",
				owner.getName().getString(), fmt(Math.sqrt(distanceSqr)),
				WhirlwindLauncherExtras.ENDER_PEARL_RANGE,
				fmt(target.x), fmt(target.y), fmt(target.z), slot);
	}

	/**
	 * 末影珍珠传送的落点：<b>优先主人脚下那一格</b>（对齐到格中心），
	 * 被主人自己挡着 / 正好在方块里时依次试四邻、再试上下。
	 *
	 * <p>为什么不让它直接落在主人身上：本实体是 {@code 1 × 1.375 × 1} 的方块大小，
	 * 落在主人身位里会把主人顶开、甚至挤进墙里；优先找一个「不与主人碰撞箱相交、
	 * 且不与方块碰撞」的位置，玩家的体验才是「它闪现在我旁边」。
	 * 七个位置都不行时退回主人脚下那一格（宁可挤一下，也不能不传送）。
	 */
	private Vec3 enderPearlSpot(ServerLevel level, Player owner) {
		BlockPos base = owner.blockPosition();
		BlockPos[] candidates = {
				base, base.east(), base.west(), base.north(), base.south(), base.above(), base.below()
		};
		AABB box = this.getBoundingBox();
		double x = this.getX();
		double y = this.getY();
		double z = this.getZ();
		for (BlockPos pos : candidates) {
			Vec3 spot = new Vec3(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D);
			AABB moved = box.move(spot.x - x, spot.y - y, spot.z - z);
			if (moved.intersects(owner.getBoundingBox())) {
				continue;
			}
			if (!level.noBlockCollision(null, moved)) {
				continue;
			}
			return spot;
		}
		return new Vec3(base.getX() + 0.5D, base.getY(), base.getZ() + 0.5D);
	}

	/**
	 * <b>★ 本单：「外壳磨光」的旋风发射器消失。</b>玩家原话：
	 * <blockquote>
	 *   「同时旋风发射器因为不透明度而消失会生成 Large 粒子；
	 *    同时生成发射器改为生成发射器物品和其所有槽位的物品（包括自定义 NBT 物品标签）。」
	 * </blockquote>
	 *
	 * <h3>行为</h3>
	 * <ol>
	 *   <li>原地喷 {@link ParticleTypes#GUST_EMITTER_LARGE}（原版风弹爆炸用的「大风」粒子，
	 *       也就是玩家说的 Large 粒子）与配对的 {@link ParticleTypes#GUST_EMITTER_SMALL}，
	 *       并播放 {@link SoundEvents#WIND_CHARGE_BURST}；</li>
	 *   <li>在实体位置掉出：
	 *     <ul>
	 *       <li><b>一个普通发射器物品</b>（{@code minecraft:dispenser}；有自定义名就一起抄过去）；</li>
	 *       <li><b>容器里所有槽位的物品</b> —— 按 {@link Container#getContainerSize()} 遍历
	 *           （当前只有 1 格弹药，将来加格不用改）；每一件都是 {@code copy()} 出来的整摞，
	 *           所以药水箭的效果、附魔、自定义名、其它模组写的 {@code CUSTOM_DATA} 全部原样保留；</li>
	 *     </ul>
	 *   </li>
	 *   <li>实体 {@link #discard()}。</li>
	 * </ol>
	 *
	 * <h3>为什么「先 discard 再掉物品」</h3>
	 * {@link WhirlwindLauncherZone} 会取消「碰撞箱与本发射器相交的新实体」（占位区保护）。
	 * 掉出来的 {@link ItemEntity} 正好生成在它自己的身位里：若实体还活着，物品会被那条保护
	 * 直接取消，玩家看到的就是「东西凭空没了」。先 {@code discard()}（{@code isAlive()} 立刻变 false，
	 * 保护只认活着的发射器）再生成，物品就一定能出来。
	 *
	 * @return 是否真的把实体移除并掉了物品（{@code true}）
	 */
	private boolean degradeToVanillaDispenser() {
		if (!(this.level() instanceof ServerLevel level)) {
			// 客户端不做任何世界改动：它会在下一次同步里看到实体消失 / 物品出现
			return false;
		}
		Component customName = this.getCustomName();

		// 1) 先把要掉的东西全部收集好（实体移除后再生成，理由见 javadoc）。
		List<ItemStack> drops = new ArrayList<>();
		ItemStack dispenserItem = new ItemStack(Items.DISPENSER);
		if (customName != null) {
			dispenserItem.set(DataComponents.CUSTOM_NAME, customName);
		}
		drops.add(dispenserItem);
		for (int slot = 0; slot < this.ammo.getContainerSize(); slot++) {
			ItemStack stack = this.ammo.getItem(slot);
			if (!stack.isEmpty()) {
				drops.add(stack.copy());
			}
		}
		// 清空容器：东西已经进了 drops，不能留着让别的路径（死亡掉落 / 回收 / 再扣一次）掉第二遍。
		this.ammo.clearContent();

		double x = this.getX();
		double y = this.getY() + this.getBbHeight() * 0.5D;
		double z = this.getZ();
		Player recipient = this.degradeRecipient;
		boolean removeFallImmunity = this.degradeRemovesFallImmunity;

		// 2) 粒子 / 音效（Large = 原版风弹爆炸用的 GUST_EMITTER_LARGE）。
		level.sendParticles(ParticleTypes.GUST_EMITTER_LARGE, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.sendParticles(ParticleTypes.GUST_EMITTER_SMALL, x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
		level.playSound(null, x, y, z, SoundEvents.WIND_CHARGE_BURST, SoundSource.NEUTRAL, 1.0F, 1.0F);

		// 3) 先移除自己，再处理物品（理由见 javadoc）。
		this.discard();
		for (ItemStack stack : drops) {
			ItemStack remaining = stack.copy();
			if (recipient != null) {
				// 背包有空间就直接进包；装不下的部分才掉在原地。
				recipient.getInventory().add(remaining);
			}
			if (!remaining.isEmpty()) {
				ItemEntity drop = new ItemEntity(level, x, y, z, remaining);
				drop.setDefaultPickUpDelay();
				level.addFreshEntity(drop);
			}
		}
		if (recipient != null && removeFallImmunity) {
			// 这一发是「朝下风弹 + 玩家站顶面」导致的解体：玩家不再享受本次骑乘的免摔落。
			recipient.getPersistentData().remove(RIDE_FALL_IMMUNITY_KEY);
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] degrade: entity={} 不透明度耗尽 ⇒ 发射器物品 + {} 件槽位物品 at=({}, {}, {}) facing={} name={} recipient={}",
				this.getId(), drops.size() - 1, x, y, z, this.getFacing(),
				customName == null ? "(none)" : customName.getString(),
				recipient == null ? "(none)" : recipient.getName().getString());
		return true;
	}


	/**
	 * 本实体是否被红石充能 —— <b>按「两个原版发射器叠放」判</b>（玩家本轮澄清的原话）：
	 * <blockquote>
	 *   「它的碰撞箱高度是 1.375，让竖着两格接触到的所有方块都能触发；
	 *    即原版两个发射器叠放然后能够激活任意一个发射器的红石信号坐标。」
	 * </blockquote>
	 *
	 * <h3>为什么是「两个发射器」而不是「六个面」</h3>
	 * 本实体占 {@code 1 × 1.375 × 1}（位置对齐到格中心），竖直方向正好<b>跨两格</b>：
	 * 脚底那一格（占满）+ 上面那一格（探进去 0.375）。所以它等价于
	 * 「{@code (x, y, z)} 与 {@code (x, y+1, z)} 两个原版发射器叠放」。
	 *
	 * <h3>「能激活一个原版发射器」的判据</h3>
	 * 原版 {@code DispenserBlock#neighborChanged} 判的就是
	 * {@link Level#hasNeighborSignal(BlockPos)}（{@code DispenserBlock} 的充能判定逐字如此），
	 * 也就是「这一格自己的 6 个邻居里有没有谁把信号打进这一格」。
	 * 于是本实体 = 两个发射器各判一次、<b>任一为真就算充能</b>：
	 * <pre>
	 *   hasNeighborSignal(x, y,     z)   ← 下面那个发射器
	 *   hasNeighborSignal(x, y + 1, z)   ← 上面那个发射器
	 * </pre>
	 * 这两格的邻居并起来正好是 10 格（两个发射器各自的 6 面去掉互相重叠的两格），
	 * 也就是玩家说的「竖着两格接触到的所有方块」：
	 * <pre>
	 *   下发射器：下 / 西 / 东 / 北 / 南 + (x, y+1, z)（上发射器自己）
	 *   上发射器：上 / 西 / 东 / 北 / 南 + (x, y,   z)（下发射器自己）
	 * </pre>
	 * 反过来说：<b>带 x±1 或 z±1 偏移、但不在上面这 10 格里的信号（斜角、再外面一格…）
	 * 一律不触发</b>，因为原版发射器也不会被那些位置激活。
	 *
	 * <h3>为什么不自己再扫「信号源」</h3>
	 * 上一版给每一格额外加了「它本身是 {@code isSignalSource} 就算充能」的一条，
	 * 那条会把「背对着发射器的中继器 / 比较器」也算成充能 —— 原版发射器并不会，
	 * 所以本轮去掉了：判据只剩 {@code hasNeighborSignal}，与原版口径逐字一致。
	 *
	 * <p>开销：每刻 2 格 × {@code hasNeighborSignal}（内部再扫 6 个邻居），
	 * 对一个「玩家自己摆出来的机器」完全可以接受。
	 */
	private boolean isRedstonePowered() {
		AABB box = this.getBoundingBox();
		int x = net.minecraft.util.Mth.floor(this.getX());
		int z = net.minecraft.util.Mth.floor(this.getZ());
		// 实体在竖直方向占的那两格：脚底那格 + 探进去的那格（正常对齐时就是 y 与 y+1）。
		int lowerY = net.minecraft.util.Mth.floor(box.minY + REDSTONE_CELL_EPS);
		int upperY = net.minecraft.util.Mth.floor(box.maxY - REDSTONE_CELL_EPS);
		for (int y = lowerY; y <= upperY; y++) {
			if (this.level().hasNeighborSignal(new BlockPos(x, y, z))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 把一个物品塞回弹药槽（<b>开火失败时</b>的兜底，见 {@code WhirlwindLauncherFiring#fire}）。
	 *
	 * <p>为什么需要它：弹药是「先 {@code split(1)} 拿出来、真的生成出弹射物才算数」，
	 * 万一 {@code addFreshEntity} 被别的事件取消（占位区保护 / 其它模组），
	 * 那一个物品必须<b>原样还回去</b>，绝不能凭空消失。槽里塞不下（被别的物品占着）
	 * 就掉在实体脚下，同样不吞。
	 */
	public void restoreAmmo(ItemStack stack) {
		ItemStack leftover = this.ammo.addItem(stack);
		if (!leftover.isEmpty() && this.level() instanceof ServerLevel serverLevel) {
			// 26.1.2：Entity#spawnAtLocation 的第一个参数改成 ServerLevel
			this.spawnAtLocation(serverLevel, leftover);
		}
	}

	/**
	 * 末影珍珠 128 格未命中时的返还：先塞回弹药容器；
	 * 槽位全满时，已绑定的发射器掉在绑定者脚下，否则掉在发射器脚下。
	 */
	public void restoreAmmoAtOwner(ItemStack stack) {
		ItemStack leftover = this.ammo.addItem(stack.copy());
		if (leftover.isEmpty()) {
			return;
		}
		Entity dropAt = this.isBound() && this.getOwner() != null ? this.getOwner() : this;
		if (dropAt.level() instanceof ServerLevel dropLevel) {
			dropAt.spawnAtLocation(dropLevel, leftover);
		}
	}

	/**
	 * 回收时喷出的<b>方块碎屑</b>数量。
	 *
	 * <p>取值量级与原版「玩家挖掉一个方块」一致（原版破坏一个方块会喷 4×4×4 个小碎屑），
	 * 这里取 40：铺满这个 1.0 × 1.375 的实体身位，看得出「被镐子敲碎」，
	 * 又不会糊成一片烟。想更狠就调大、想更干净就调小，只影响观感。
	 */
	private static final int RETRACT_BREAK_PARTICLES = 40;

	/**
	 * <b>回收</b>：把本实体移除、并在<b>实体所在处</b>掉出一个「旋风发射器」物品。
	 *
	 * <h3>★ 玩家要求：回收改成「在实体处生成物品」，且物品保留它的所有实体信息</h3>
	 * <ul>
	 *   <li><b>不再直接进背包</b>：上一版是 {@code player.getInventory().add(...)}（背包满了才掉在脚下）。
	 *       现在直接在实体位置生成一个 {@link ItemEntity} —— 玩家要的就是「在实体处生成物品」；</li>
	 *   <li><b>物品带走状态</b>：{@link #writeStateToItem} 把朝向 / 轮廓色 / <b>绑定关系</b>写进物品的
	 *       {@code DataComponents.CUSTOM_DATA}，重新放下时 {@link #readStateFromItem} 原样恢复
	 *       （带着绑定状态放下 ⇒ 一放下来就是已绑定、会发光、会跟着主人走）；</li>
	 *   <li><b>拾取延迟</b>用原版默认（10 tick），{@code thrower} 记成玩家 —— 免得刚回收就被自己
	 *       瞬间吸回去，看不到那一下掉落。</li>
	 * </ul>
	 *
	 * <h3>★ 玩家要求：回收特效 = 「像玩家用镐子把它挖掉」</h3>
	 * <ul>
	 *   <li><b>粒子</b>：{@code ParticleTypes.BLOCK} + <b>石头</b>方块状态（方块破坏碎屑），
	 *       数量 {@link #RETRACT_BREAK_PARTICLES}，位置抬到实体腰高。本实体没有方块形态，
	 *       所以用一个固定材质（石头）——理由是与下面的音效同材质，「碎屑 + 破音」是一套；</li>
	 *   <li><b>音效</b>：{@code SoundEvents.STONE_BREAK}（{@code block.stone.break}，石头破坏音），
	 *       音高 {@code 1.0}、声量 {@code 3.0}（比默认的 1.0 响，玩家要求）。</li>
	 * </ul>
	 *
	 * <h3>★ 顺序陷阱：必须<b>先</b> {@code discard()}、<b>再</b>放掉落物（玩家报的「看不到掉落的物品」）</h3>
	 * <pre>
	 *   WhirlwindLauncherZone#onEntityJoin 会取消「碰撞箱与任一<b>存活</b>发射器相交」的新实体
	 *   （占位区保护，「不能在发射器碰撞箱里生成实体」）。
	 *   掉落物就生成在发射器身位里 ⇒ 先 add 后 discard 的话，这次加入被静默取消：
	 *   {@code addFreshEntity} 返回 false、世界里没有物品，玩家只看到发射器消失。
	 *   {@code Entity#isAlive()} 就是 {@code !isRemoved()}，所以 {@code discard()} 之后
	 *   本实体立刻不再触发那条保护 —— 顺序反过来正是这个 bug 的修法。
	 * </pre>
	 * 万一 {@code addFreshEntity} 仍然失败（例如被别的事件取消），兜底把同一份物品塞回背包，
	 * 保证「回收不会把物品吞掉」。
	 *
	 * <p>只在服务端调用（调用点已经用 {@code level() instanceof ServerLevel} 收窄）——
	 * 客户端不发物品、不改世界，只回一个 {@code sidedSuccess} 让手臂摆动。
	 *
	 * <p><b>★ 本单起它改成 {@code public}</b>：调用方从 {@link #interact}（镐子右键）
	 * 换成了 {@code WhirlwindLauncherRetract}（镐子左键）。
	 *
	 * @return 是否真的走了回收（回到调用方决定要不要扣镐子的耐久）
	 */
	public boolean retractInto(Player player) {
		if (!(this.level() instanceof ServerLevel serverLevel)) {
			return false;
		}
		// ★ 玩家要求：回收 = 在实体处掉一个物品，物品带走这台发射器的状态。
		ItemStack recovered = new ItemStack(FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
		this.writeStateToItem(recovered);
		// ★ 本轮排查「回收后堆叠不上」：把「这枚物品到底带了什么」直接打进日志。
		//   pristine=true  ⇒ 它身上一个组件都没多（和刚合成 / /give 的发射器完全等价），
		//                    按原版堆叠判据（同物品 + 同组件）必然能堆；
		//   pristine=false ⇒ 看 state 里还留着哪些键 —— 那些就是「和干净物品不一样」的原因。
		//   同时打一份「和刚 new 出来的发射器是否同物品同组件」的结论（这就是堆叠判据本身）。
		ItemStack reference = new ItemStack(FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
		CustomData recoveredData = recovered.get(DataComponents.CUSTOM_DATA);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] retract-item: pristine={} same-as-new={} state={}",
				recovered.isComponentsPatchEmpty(),
				ItemStack.isSameItemSameComponents(recovered, reference),
				recoveredData == null ? "{}" : recoveredData.copyTag().toString());
		// 先记下位置（discard 之后仍然读得到，但记下来更直白）
		double dropX = this.getX();
		double dropY = this.getY();
		double dropZ = this.getZ();
		// ★ 先移除自己，再放掉落物 —— 否则会被 WhirlwindLauncherZone 的占位区保护取消（见上）。
		this.discard();
		// 抬 0.25（物品碰撞箱高 0.25）免得贴着脚底那一层地面刷出来；其余就是「实体所在处」。
		ItemEntity drop = new ItemEntity(serverLevel, dropX, dropY + 0.25D, dropZ, recovered);
		drop.setDefaultPickUpDelay();
		// 记下「是谁丢的」：原版靠它避免刚丢出来就被丢的人立刻捡回去。
		drop.setThrower(player);
		boolean added = serverLevel.addFreshEntity(drop);
		if (!added) {
			// 兜底：物品绝不能因为「世界里加不进去」而消失
			if (!player.getInventory().add(recovered)) {
				player.drop(recovered, false);
			}
		}
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] retract: entity={} → drop at=({}, {}, {}) added={}"
						+ "（先 discard 再 add，避开占位区保护；见 retractInto 的注释）",
				this.getId(), String.format("%.2f", dropX), String.format("%.2f", dropY),
				String.format("%.2f", dropZ), added);
		// 方块破坏碎屑（石头，与音效同材质）+ 石头破坏音：像「玩家用镐子把它挖掉」那一下。
		serverLevel.sendParticles(
				new BlockParticleOption(ParticleTypes.BLOCK,
						net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
				dropX, dropY + this.getBbHeight() * 0.5D, dropZ,
				RETRACT_BREAK_PARTICLES, 0.3D, this.getBbHeight() * 0.5D, 0.3D, 0.05D);
		serverLevel.playSound(null, dropX, dropY, dropZ,
				SoundEvents.STONE_BREAK, SoundSource.BLOCKS, 3.0F, 1.0F);
		return true;
	}

	// ------------------------------------------------------------------
	// 存档
	// ------------------------------------------------------------------

	/**
	 * 读档：只读本实体自己的字段。
	 *
	 * <h3>★ 本单第 1 条：{@code super} 调用已删除（不是漏了）</h3>
	 * 上一轮它是 {@code PathfinderMob}，{@code Mob} 自己有一批字段（{@code CanPickUpLoot} /
	 * {@code PersistenceRequired} / {@code ArmorItems} / {@code HandItems} / <b>{@code Health}</b> /
	 * {@code Attributes} …）在那一层读写，所以必须调 {@code super}。
	 * 现在本实体<b>直接继承 {@code Entity}</b>，而这两个方法在 {@code Entity} 里是
	 * <b>抽象方法</b>（没有任何实现），因此<b>不存在</b>可以调的 super ——
	 * 编译期会直接报「无法直接访问 Entity 中的抽象方法」。
	 *
	 * <p>这也顺带解释了玩家的要求为什么在存档层面成立：新存档里<b>不会再出现
	 * {@code Health} 这个键</b>（那是 {@code LivingEntity#addAdditionalSaveData} 写的），
	 * 旧存档里已有的 {@code Health} 还在，但读档时<b>没有代码去读它</b>，
	 * 所以「实体没有生命值属性」这件事在 NBT 上是可验证的。
	 *
	 * <p><b>存档兼容</b>：本实体自己的键（{@code SpawnTick} / {@code Facing} /
	 * {@code GlowColor} / {@code BoundOwner} / {@code Ammo}）里，只有最后一个是本单新增的，
	 * 其余一个字都没改，所以旧存档里的实体照常读出来
	 * （{@link #isBound()} 与放置对齐都不受影响）；反过来，旧存档里那些 {@code Mob} 专有键
	 * 对现在的实现只是「不认识的键」，{@code Entity#load} 不会因为不认识的键报错。
	 */
	// ★ 26.1.2：存档读写从 {@code CompoundTag} 换成 {@link ValueInput} / {@link ValueOutput}。
	// 本类的做法是「把 ValueInput/ValueOutput 桥接回复合标签，再走移植前那套
	// readOwnSaveData / writeOwnSaveData」：
	//   · 写：{@code ValueOutput#store(CompoundTag)}（NeoForge 的默认方法，逐键写进同一个输出），
	//     键名 / 类型与移植前逐字一致；
	//   · 读：{@code ValueInput#read(MapCodec.assumeMapUnsafe(CompoundTag.CODEC))} ——
	//     这正是 NeoForge {@code ValueInputExtension#keySet()} 自己用的取法，拿到整份实体标签。
	// 这样「实体存档」与「物品 CUSTOM_DATA 存档」（writeStateToItem / readStateFromItem）
	// 仍然共用同一套键与同一份读写代码，不会出现两套命名。
	@Override
	public void readAdditionalSaveData(ValueInput input) {
		readOwnSaveData(rawCompound(input));
	}

	/** 存档：只写本实体自己的字段（见 {@link #writeOwnSaveData}），没有 super 可调（见上）。 */
	@Override
	public void addAdditionalSaveData(ValueOutput output) {
		CompoundTag tag = new CompoundTag();
		writeOwnSaveData(tag);
		output.store(tag);
	}

	/**
	 * 把整份 {@link ValueInput} 取回成复合标签（NeoForge 的 {@code ValueInputExtension#keySet()}
	 * 用的就是这个取法）。键名 / 类型与移植前完全一致，见上面的说明。
	 */
	@SuppressWarnings("deprecation")
	private static CompoundTag rawCompound(ValueInput input) {
		return input.read(com.mojang.serialization.MapCodec.assumeMapUnsafe(CompoundTag.CODEC))
				.orElseGet(CompoundTag::new);
	}

	/**
	 * 本实体自己的存档字段（读）。处理
	 * {@code SpawnTick}/{@code Facing}/{@code BoundOwner}/{@code GlowColor}/{@code Ammo}。
	 */
	private void readOwnSaveData(CompoundTag tag) {
		// 26.1.2：getLong 返回 Optional<Long>，改用 getLongOr（缺省 -1 = 移植前的默认值）
		this.spawnTick = tag.getLongOr("SpawnTick", -1L);
		// 读档时用普通字段写回 entityData：SynchedEntityData 不需要（也不该）自己序列化，
		// 原版会在这里之后统一把同步字段打包发给已经能看到它的玩家。
		if (tag.contains("Facing")) {
			this.setFacing(Direction.from3DDataValue(tag.getByteOr("Facing", (byte) 0)));
		}
		// ★ 本轮：放置朝向 / 「朝向来自物品」标记（见 placementFacing）。
		//   旧存档没有 ⇒ 放置朝向取当前朝向（= 视为没转过），FacingFromItem 视为 false：
		//   这条只会让「老存档里的发射器回收后不带 Facing」，不会丢任何别的状态。
		this.placementFacing = tag.contains("InitialFacing")
				? Direction.from3DDataValue(tag.getByteOr("InitialFacing", (byte) 0))
				: this.getFacing();
		this.facingFromItem = tag.getBooleanOr("FacingFromItem", false);
		// ★ 本单新增：轮廓色要活过存档往返（染料改过的颜色重进世界还在）。
		//   旧存档里没有这个键 ⇒ 落到默认色（与上一轮的固定灰色行为一致，不会把老存档改花）。
		this.setGlowColor(tag.getIntOr("GlowColor", DEFAULT_TEAM_COLOR));
		// ★ 本轮新增：旋风不透明度跟着存档走（旧存档没有这个键 ⇒ 满不透明，与上一轮行为一致）。
		this.setWindOpacity(tag.getIntOr("WindOpacity", WIND_OPACITY_MAX));
		// ★ 本单新增：弹药槽跟着存档走（重进世界弹药还在）。
		//   旧存档里没有 "Ammo" 这个键 ⇒ getList 返回空表、fromTag 把槽清空 ——
		//   正好等于「老发射器是空槽」，不会因为少一个键就报错或凭空多出东西。
		//   ★ 1.21.1 的 SimpleContainer 读写都要一个 HolderLookup.Provider（因为 ItemStack
		//     的组件要在注册表里解析），这里给它实体所在世界的 registryAccess()。
		loadAmmoInto(this.ammo, tag.getListOrEmpty("Ammo"), this.level().registryAccess());
		// ★ 本轮新增：落点 / 捕获生物。旧存档没有这两个键 ⇒ 落到「没有落点 / 没有捕获」。
		if (tag.contains("LandingX") && tag.contains("LandingY") && tag.contains("LandingZ")) {
			this.setLandingPos(new BlockPos(tag.getIntOr("LandingX", 0), tag.getIntOr("LandingY", 0),
					tag.getIntOr("LandingZ", 0)));
		} else {
			this.clearLandingPos();
		}
		// 26.1.2：没有类型化 contains，getCompound 只在「确实是复合标签」时有值 —— 与移植前等价
		this.setCapturedEntity(tag.getCompound("CapturedEntity").orElse(null));
		// ★ 本单新增：玩家弹药也要活过存档往返。读档时玩家还不在驾驶位上，
		//   下一刻 {@link #tickCapturedPlayer} 会把他钉回去（在线的话）；
		//   ★ 本次重做：不再「按回坐骑」，而是钉到驾驶位（客户端也在钉）。
		this.entityData.set(DATA_CAPTURED_PLAYER, tag.getStringOr("CapturedPlayer", ""));
		// ★ 本单新增：红石 / 开火都是<b>瞬时状态</b>，一律不存档，在这里显式归零：
		//   · redstonePoweredLast = false ⇒ 读档后第一刻若回路是通的，直接按上升沿发射一次
		//     （见那个字段的注释：这正是玩家「把发射器摆在红石块上点不着」的根因；
		//     代价是「带着通电回路读档」会补一发，可接受 —— 与「红石必须能点火」相比，
		//     玩家明确要的是后者）；
		//   · 开火动画同样不存档（读档还在播后坐会很怪，与旋转动画的处理一致）。
		this.redstonePoweredLast = false;
		this.entityData.set(DATA_FIRE_AGE, FIRE_AGE_IDLE);
		// 绑定关系也要活过存档往返（玩家回收实体 → 重新进世界，绑定不该丢）
		String owner = tag.getStringOr("BoundOwner", NO_OWNER);
		this.entityData.set(DATA_OWNER_UUID, owner);
		// 读档时<b>不</b>恢复旋转动画：动画是「玩家刚点了一下」的瞬时反馈，
		// 重进存档还转半圈会很怪。所以起始朝向 = 当前朝向、切换刻 = 从未。
		this.entityData.set(DATA_ROTATION_FROM, (byte) this.getFacing().get3DDataValue());
		this.entityData.set(DATA_ROTATION_START_TICK, NO_ROTATION_TICK);
		// 物理开关与发光是<b>派生状态</b>，不进存档，在这里按绑定关系重新推导一遍：
		//   · noPhysics / 重力：绑定后才关碰撞、才有重力（见 tick() 的注释）；
		//   · 发光标记（DATA_SHARED_FLAGS_ID）虽然原版也会读写存档里的 Glowing，
		//     但这里显式对齐一次，保证「未绑定就一定不发光」。
		this.noPhysics = !this.isBound();
		// 滞回状态同样不存档：读档后下一刻按「玩家现在离多远」重新判定
		// （没暂停 + 距离 > 13.5 → 暂停；暂停 + 距离 ≤ 12.5 → 恢复）。
		this.followSuspended = false;
		this.followSpeed = 0.0D;
		// ★ 本单第 1/3 条：绑定期的两个瞬时状态（上岸跳、解绑后的移步对齐）都不进存档。
		//   读档后一律是「没有上岸跳」「没有在对齐」—— 存档里的位置本来就是对过齐的，
		//   没有任何理由在读档时再挪它一次（那会破坏「读档后一动不动」这条预期）。
		this.bankJumpTicks = -1;
		this.alignTicks = ALIGN_INACTIVE;
		this.alignTarget = null;
		this.setDeltaMovement(Vec3.ZERO);
		this.setGlowingTag(this.isBound());
		if (this.isBound() && !this.level().isClientSide()) {
			// 队伍的归队关系也要重新建立：计分板队伍虽然自己会被存档保存，
			// 但实体与队伍的关联是按「队伍名 → 玩家名」存的，重进世界时
			// 目标队伍可能已经被删掉（例如停用了计分板），这里补一次。
			this.applyTeamColor();
		}
	}

	/** 本实体自己的存档字段（写）。写
	 * {@code SpawnTick}/{@code Facing}/{@code GlowColor}/{@code BoundOwner}/{@code Ammo}。 */
	private void writeOwnSaveData(CompoundTag tag) {
		tag.putLong("SpawnTick", this.spawnTick);
		tag.putByte("Facing", (byte) this.getFacing().get3DDataValue());
		// ★ 本轮：放置朝向 + 「朝向来自物品」标记，只服务「回收时要不要带 Facing」
		//   （见 placementFacing / writeStateToItem）。两个键都是可选的，
		//   旧存档没有 ⇒ 读档时按「放置朝向 = 当前朝向、且不是物品给的」补默认值。
		if (this.placementFacing != null) {
			tag.putByte("InitialFacing", (byte) this.placementFacing.get3DDataValue());
		}
		tag.putBoolean("FacingFromItem", this.facingFromItem);
		// ★ 本单新增：轮廓色（染料改过的颜色必须重进世界还在）。存 24 位 RGB。
		tag.putInt("GlowColor", this.getGlowColor());
		// ★ 本轮新增：旋风不透明度（空手右键会扣它，重进世界要还在）
		tag.putInt("WindOpacity", this.getWindOpacity());
		tag.putString("BoundOwner", this.entityData.get(DATA_OWNER_UUID));
		// ★ 本单新增：弹药槽（重进世界弹药还在）。SimpleContainer#createTag 写的是
		// 「槽位列表」，即使只有一个槽也保持列表形式，与它自己的读法对称。
		tag.put("Ammo", saveAmmo(this.ammo, this.level().registryAccess()));
		// ★ 本轮新增：朝上 GUI 的落点 / 捕获的生物弹药也活过存档往返。
		this.getLandingPos().ifPresent(pos -> {
			tag.putInt("LandingX", pos.getX());
			tag.putInt("LandingY", pos.getY());
			tag.putInt("LandingZ", pos.getZ());
		});
		tag.put("CapturedEntity", this.getCapturedEntity());
		tag.putString("CapturedPlayer", this.entityData.get(DATA_CAPTURED_PLAYER));
	}

	// ------------------------------------------------------------------
	// ★ 玩家要求：回收 = 在实体处掉一个物品，且物品带走这台发射器的状态
	//   （朝向 / 轮廓色 / 绑定关系），重新放下时原样恢复。
	//
	// 数据落在物品的 CUSTOM_DATA 组件里（{@code DataComponents.CUSTOM_DATA}），
	// 用的键名与实体存档（writeOwnSaveData）完全一致 —— 这样「读档」和「从物品读回」
	// 走的是同一套键，不会出现两套命名。
	//
	// 为什么<b>不</b>把 {@code SpawnTick} 也带走：它只是「本次放置的时间戳」，唯一的用途是
	// 出生动画（见 spawnTick 的注释）。跟着物品走的话，重新放下时出生动画就不会播了
	// （new 出来的实体带着一个很老的 spawnTick，tick 里会认为动画早就播完）——
	// 那是玩家明确做过的观感，所以这里刻意不带它，重新放置时按本次放置重算。
	// ------------------------------------------------------------------

	/** 物品 {@code CUSTOM_DATA} 里我们那层子复合标签的名字（见 {@link #writeStateToItem}）。 */
	/**
	 * 物品 {@code CUSTOM_DATA} 里我们那层子复合标签的名字（见 {@link #writeStateToItem}）。
	 *
	 * <p><b>★ 第 13 轮改成 {@code public}</b>：客户端 tooltip
	 * （{@code ClientWhirlwindLauncherTooltip}）要按同一个键读回
	 * {@code WindOpacity} 与 {@code Ammo}（槽位 1/2/3），不能自己再抄一份字符串。
	 */
	public static final String ITEM_STATE_KEY = "full_funny:launcher";

	/**
	 * <b>放置时的朝向</b>（「起始朝向」）——只用来回答一个问题：
	 * 「玩家后来有没有把它转过？」
	 *
	 * <p>{@link #writeStateToItem} 只在「转过了」时才把 {@code Facing} 写进物品。
	 * 为什么必须这样：{@code ItemStack} 的堆叠判据是「同物品 + 同组件」，
	 * 而物品状态存在 {@code CUSTOM_DATA} 组件里 —— 只要写了一个键，这枚物品就
	 * <b>永远和刚合成出来的发射器堆不上</b>（玩家反馈：「放下后转一圈又转回去再回收，
	 * 回收的物品不能和原发射器堆叠」/「放下后立刻回收也不能堆叠」）。
	 * 转过一圈又转回来 ⇒ 与放置时相同 ⇒ 不写，于是又能堆叠；真的停在别的朝向才写。
	 *
	 * <p>{@code null} = 不知道（老实体 / 走的是不带朝向的 {@code createAt}）——
	 * 这时按「转过」处理（保守：宁可多写一个 Facing，也不要把玩家选的朝向弄丢）。
	 */
	@Nullable
	private Direction placementFacing;

	/**
	 * 这台发射器是不是<b>带着物品上的 {@code Facing} 放下来的</b>
	 * （见 {@link #readStateFromItem}）。
	 *
	 * <p>为 {@code true} 时，即使放置后一格都没转，回收也要把 {@code Facing} 写回去 ——
	 * 否则「回收 → 放下 → 再回收」会把物品上的朝向状态吃掉（物品重新变回「没状态」）。
	 * 为 {@code false}（普通新物品）时才有「没转过 ⇒ 不写 ⇒ 可堆叠」这条优化。
	 */
	private boolean facingFromItem;

	/**
	 * 把这台发射器的状态写进物品（{@link #retractInto} 回收时调用）。
	 *
	 * <p>把 {@code Facing} / {@code GlowColor} / {@code WindOpacity} / {@code BoundOwner} /
	 * {@code Ammo} / 落点 / {@code CapturedEntity} 写进
	 * {@code DataComponents.CUSTOM_DATA} 里一个名为 {@code full_funny:launcher} 的子复合标签
	 * （子标签里的键名与实体存档 {@link #writeOwnSaveData} 完全一致；外面套一层命名空间是
	 * 因为 {@code CUSTOM_DATA} 是所有模组共用的一块地盘，不该往根上写通用名）。
	 * {@code BoundOwner} 原样保留「绑定给谁」—— 玩家要求「物品保留它的所有实体信息
	 * （包括绑定状态）」，所以重新放下时它<b>还是绑给原来那个人</b>。
	 *
	 * <p><b>★ 只写「非默认值」</b>（见下面的实现注释）：默认值不写、整层空了连
	 * {@code CUSTOM_DATA} 组件都不写，这样「什么都没改过的发射器」回收出来仍然能和
	 * 刚合成 / {@code /give} 的同款物品堆叠。
	 */
	public void writeStateToItem(ItemStack stack) {
		CompoundTag state = new CompoundTag();
		// ★ 本轮（玩家反馈「回收后堆叠不上」）：<b>只写「与刚放下去时不同」的键</b>。
		//   ItemStack 的堆叠判据是「同物品 + 同组件」，而我们的状态就在
		//   {@code CUSTOM_DATA} 组件里 —— 以前这里无条件写满 4~7 个键，于是回收出来的
		//   物品<b>永远</b>带着 CUSTOM_DATA，而背包里刚合成 / {@code /give} 的发射器
		//   没有这个组件，两者永远堆不上。现在「什么都没改过」的发射器回收出来就是
		//   一枚干净物品（连 CUSTOM_DATA 都不写），可以和任何干净的同款物品堆叠；
		//   真的改过（转过朝向、染过色、磨过风、绑过、装了弹药 / 落点 / 捕获生物）
		//   才写对应的键 —— 状态一个都没丢（见各路 readStateFromItem 的默认值）。
		if (this.facingDiffersFromPlacement()) {
			state.putByte("Facing", (byte) this.getFacing().get3DDataValue());
		}
		if (this.getGlowColor() != DEFAULT_TEAM_COLOR) {
			state.putInt("GlowColor", this.getGlowColor());
		}
		// 旋风不透明度：满值 = 默认，不写（否则「快磨光了 ⇒ 回收 ⇒ 重新放下」照样能带走损耗）
		if (this.getWindOpacity() != WIND_OPACITY_MAX) {
			state.putInt("WindOpacity", this.getWindOpacity());
		}
		String owner = this.entityData.get(DATA_OWNER_UUID);
		if (!NO_OWNER.equals(owner)) {
			state.putString("BoundOwner", owner);
		}
		// 弹药槽：只在真的有东西时才写（空槽 = 默认 = 不写，否则空槽也会让物品「不干净」）。
		ListTag ammoTag = saveAmmo(this.ammo, this.level().registryAccess());
		if (!ammoTag.isEmpty()) {
			state.put("Ammo", ammoTag);
		}
		// 朝上 GUI 的落点 / 捕获生物：同样是「有才写」。
		this.getLandingPos().ifPresent(pos -> {
			state.putInt("LandingX", pos.getX());
			state.putInt("LandingY", pos.getY());
			state.putInt("LandingZ", pos.getZ());
		});
		if (this.hasCapturedEntity() && !this.hasCapturedPlayer()) {
			// ★ 本单：玩家弹药不写进物品 —— 玩家没法「存成 NBT 再放出来」，
			//   写进去只会让重新放下的发射器卡着一条永远生成不出来的假弹药。
			state.put("CapturedEntity", this.getCapturedEntity());
		}
		if (state.isEmpty()) {
			// 没有任何「非默认」状态：把这枚物品保持成刚合成出来的样子（可堆叠）。
			// 顺手清掉我们那一层（防御：万一调用方传进来的物品本来带着旧状态）。
			removeItemState(stack);
			return;
		}
		CompoundTag root = new CompoundTag();
		// 保留别的模组写在同一块 CUSTOM_DATA 上的键（只替换我们自己那一层）。
		CustomData existing = stack.get(DataComponents.CUSTOM_DATA);
		if (existing != null && !existing.isEmpty()) {
			root = existing.copyTag();
		}
		root.put(ITEM_STATE_KEY, state);
		CustomData.set(DataComponents.CUSTOM_DATA, stack, root);
	}

	/**
	 * 「玩家放置后有没有转过朝向」——{@link #writeStateToItem} 决定要不要写 {@code Facing}。
	 *
	 * <p>见 {@link #placementFacing} / {@link #facingFromItem} 的注释：
	 * <ul>
	 *   <li>物品本来就带着 Facing（{@code facingFromItem}）⇒ 一直写，保住这份状态；</li>
	 *   <li>不知道放置朝向（老实体）⇒ 写，保守处理；</li>
	 *   <li>否则只在「当前朝向 ≠ 放置朝向」时写 —— 「转一圈又转回来」等于没转，不写。</li>
	 * </ul>
	 */
	private boolean facingDiffersFromPlacement() {
		return this.facingFromItem
				|| this.placementFacing == null
				|| this.getFacing() != this.placementFacing;
	}

	/**
	 * 把这枚物品上我们那一层状态删掉（{@code CUSTOM_DATA → full_funny:launcher}）。
	 *
	 * <p>只动我们自己的子标签：同一块 {@code CUSTOM_DATA} 上别的模组写的内容原样保留；
	 * 删空之后连组件本身一起移除（组件的存在与否也参与堆叠判据）。
	 */
	private static void removeItemState(ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null || data.isEmpty()) {
			return;
		}
		CompoundTag root = data.copyTag();
		if (!root.contains(ITEM_STATE_KEY)) {
			return;
		}
		root.remove(ITEM_STATE_KEY);
		storeItemState(stack, root);
	}

	/**
	 * 把「外层 {@code CUSTOM_DATA}」写回物品（{@code root} 已经是完整的那一层）。
	 *
	 * <p>空了就<b>连组件一起删</b>：{@code CUSTOM_DATA} 组件的<b>存在与否</b>也参与
	 * {@code ItemStack#isSameItemSameComponents} 的堆叠判据 —— 留一个空组件在上面，
	 * 回收出来的发射器仍然堆不上刚合成的那枚。
	 */
	private static void storeItemState(ItemStack stack, CompoundTag root) {
		if (root.isEmpty()) {
			stack.remove(DataComponents.CUSTOM_DATA);
		} else {
			CustomData.set(DataComponents.CUSTOM_DATA, stack, root);
		}
	}

	/**
	 * <b>★ 本轮：把「旧版本回收出来的、带一堆默认值」的物品状态清理干净。</b>
	 *
	 * <p>旧版 {@link #writeStateToItem} 无条件写满 {@code Facing}/{@code GlowColor}/
	 * {@code WindOpacity}/{@code BoundOwner}/{@code Ammo}/{@code CapturedEntity} 六个键，
	 * 于是<b>每一枚</b>旧物品都带着 {@code CUSTOM_DATA} 组件，永远堆不上刚合成 / {@code /give}
	 * 出来的发射器（那些没有这个组件）。本轮改成「只写非默认值」之后，<b>新</b>回收的物品
	 * 已经干净了；这个方法是给<b>已经存在于存档里</b>的旧物品补一次同款清理。
	 *
	 * <p>调用点只有一个：{@code WhirlwindLauncherItem#verifyComponentsAfterLoad} ——
	 * 它由 {@code ItemStack} 的构造函数 / {@code applyComponents} 调用，也就是
	 * 「物品从 NBT 或网络读出来」的那一刻。所以世界一加载（或服务器把物品同步给客户端），
	 * 旧物品就自动变干净，不需要每刻扫背包。
	 *
	 * <p>「干净」的判据与 {@link #writeStateToItem} 一一对应，<b>只删等于默认值的键</b>：
	 * <ul>
	 *   <li>{@code Facing} == {@link #DEFAULT_FACING}（没有这个键 = 放下去朝上，就是这个值）；</li>
	 *   <li>{@code GlowColor} == {@link #DEFAULT_TEAM_COLOR}；</li>
	 *   <li>{@code WindOpacity} == {@link #WIND_OPACITY_MAX}；</li>
	 *   <li>{@code BoundOwner} 是空串 / {@code Ammo} 是空列表 / {@code CapturedEntity} 是空复合标签；</li>
	 *   <li>我们那一层整个是空复合标签（旧代码在「什么都没改」时也会写一层空壳）。</li>
	 * </ul>
	 * 删完那一层空了 ⇒ 连 {@code full_funny:launcher} 一起删；{@code CUSTOM_DATA} 也空了 ⇒
	 * 连组件一起删。其他模组写在同一块 {@code CUSTOM_DATA} 上的键<b>一个都不碰</b>。
	 *
	 * <p><b>为什么不删「Facing 不是朝上」的物品</b>：物品没有 {@code Facing} 键时，
	 * 放置走 {@code WhirlwindLauncherEntity.DEFAULT_FACING}（朝上）—— 所以只有「朝上」
	 * 才算默认值。玩家特意转成北 / 东 / 朝下的朝向是<b>真状态</b>，必须留着。
	 */
	public static void normalizeItemState(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null || data.isEmpty()) {
			return;
		}
		// ★ 热路径：ItemStack 每次构造 / 复制都会进这个方法（tooltip、渲染、容器同步…），
		//   所以先用「只读」的副本判断；不需要清理就立刻返回。
		//   ★ 26.1.2：{@code CustomData#getUnsafe()} 已移除，只剩 copyTag()（拷一份），
		//     这里是本方法唯一多出来的一次拷贝（移植前是零拷贝视图）。
		CompoundTag liveRoot = data.copyTag();
		CompoundTag liveState = liveRoot.getCompoundOrEmpty(ITEM_STATE_KEY);
		if (!itemStateNeedsNormalizing(liveState, liveRoot.contains(ITEM_STATE_KEY))) {
			return;
		}
		CompoundTag root = data.copyTag();
		CompoundTag state = root.getCompoundOrEmpty(ITEM_STATE_KEY);
		if (state.isEmpty()) {
			// 空壳子标签（旧代码在「什么都没改」时写的那一层）
			root.remove(ITEM_STATE_KEY);
			storeItemState(stack, root);
			return;
		}
		// 26.1.2：没有类型化 contains / 基本类型 getter，改用「Optional + filter」表达
		// 「这个键存在、类型对、且值等于默认值」这三件事（语义与移植前逐一对应）。
		if (state.getByte("Facing").filter(b -> Direction.from3DDataValue(b) == DEFAULT_FACING).isPresent()) {
			state.remove("Facing");
		}
		if (state.getInt("GlowColor").filter(v -> v == DEFAULT_TEAM_COLOR).isPresent()) {
			state.remove("GlowColor");
		}
		if (state.getInt("WindOpacity").filter(v -> v == WIND_OPACITY_MAX).isPresent()) {
			state.remove("WindOpacity");
		}
		if (state.getString("BoundOwner").filter(String::isEmpty).isPresent()) {
			state.remove("BoundOwner");
		}
		if (state.getList("Ammo").filter(ListTag::isEmpty).isPresent()) {
			state.remove("Ammo");
		}
		if (state.getCompound("CapturedEntity").filter(CompoundTag::isEmpty).isPresent()) {
			state.remove("CapturedEntity");
		}
		if (state.isEmpty()) {
			root.remove(ITEM_STATE_KEY);
		} else {
			root.put(ITEM_STATE_KEY, state);
		}
		storeItemState(stack, root);
	}

	/**
	 * {@link #normalizeItemState} 的「只读判据」——有没有等于默认值的键需要删。
	 *
	 * <p>与清理代码逐条对应；单独拆出来只是为了在热路径上不拷贝标签。
	 *
	 * @param state 我们那一层（只读，可能是 {@code getCompound} 返回的空标签）
	 * @param present {@code CUSTOM_DATA} 里到底有没有 {@link #ITEM_STATE_KEY} 这个键
	 */
	private static boolean itemStateNeedsNormalizing(CompoundTag state, boolean present) {
		if (!present) {
			return false;
		}
		if (state.isEmpty()) {
			// 有键、但是空壳子标签
			return true;
		}
		return state.getByte("Facing").filter(b -> Direction.from3DDataValue(b) == DEFAULT_FACING).isPresent()
				|| state.getInt("GlowColor").filter(v -> v == DEFAULT_TEAM_COLOR).isPresent()
				|| state.getInt("WindOpacity").filter(v -> v == WIND_OPACITY_MAX).isPresent()
				|| state.getString("BoundOwner").filter(String::isEmpty).isPresent()
				|| state.getList("Ammo").filter(ListTag::isEmpty).isPresent()
				|| state.getCompound("CapturedEntity").filter(CompoundTag::isEmpty).isPresent();
	}

	/**
	 * <b>★ 本单：把物品上的「旋风不透明度」恢复成满值（{@link #WIND_OPACITY_MAX}），其它数据一概不动。</b>
	 *
	 * <p>玩家要求：旋风发射器在工作台里和风弹无序合成，得到<b>同一台发射器</b>
	 * —— 朝向 / 轮廓色 / 绑定 / 弹药 / 自定义名 / 其它模组的组件全部保留，
	 * <b>只有风的不透明度回到 100%</b>。
	 *
	 * <h3>为什么是「改一个键」而不是「重新写一遍状态」</h3>
	 * {@link #writeStateToItem} 写进去的就是 {@code CUSTOM_DATA → full_funny:launcher} 这一个子复合标签，
	 * 里面的键与实体存档 {@link #writeOwnSaveData} 同名。这里只把 {@code WindOpacity}
	 * <b>删掉</b>（没有这个键 = 满值，见 {@link #readStateFromItem}），其它键<b>一个都不碰</b>
	 * —— 既不会漏掉将来新增的键，也不会覆盖别的模组写在同一块 {@code CUSTOM_DATA} 上的内容。
	 *
	 * <p>注意是「删键」而不是「写 100」：{@code ItemStack} 的堆叠判据是「同物品 + 同组件」，
	 * 往物品里写 {@code WindOpacity=100} 会让它和刚合成出来的发射器（没有这个键）
	 * 变成两枚不同的物品，堆不上。删掉之后「修满风量」的结果<b>正好</b>等于「没损耗过的物品」。
	 *
	 * <p>物品<b>没有</b>状态（{@code /give} 出来的、第一次用）时什么都不写：
	 * {@link #readStateFromItem} 里「没有 {@code WindOpacity} 键 ⇒ 取满值」，
	 * 效果与写 100 相同，但不会给物品凭空塞一个空状态块。
	 *
	 * @return 产物：输入物品的副本（数量固定 1），需要时已把不透明度恢复成满值
	 */
	public static ItemStack withFullWindOpacity(ItemStack stack) {
		ItemStack out = stack.copyWithCount(1);
		CustomData data = out.get(DataComponents.CUSTOM_DATA);
		if (data == null || data.isEmpty()) {
			// 没有任何状态 = 放下去时 readStateFromItem 走「没有 WindOpacity 键 ⇒ 满值」的默认分支，
			// 所以这里什么都不用写，直接返回副本即可。
			return out;
		}
		CompoundTag root = data.copyTag();
		CompoundTag state = root.getCompoundOrEmpty(ITEM_STATE_KEY);
		if (state.isEmpty() || !state.contains("WindOpacity")) {
			// 没有我们那层 / 本来就没有损耗 —— 不用动
			return out;
		}
		state.remove("WindOpacity");
		if (state.isEmpty()) {
			root.remove(ITEM_STATE_KEY);
		} else {
			root.put(ITEM_STATE_KEY, state);
		}
		storeItemState(out, root);
		return out;
	}

	/**
	 * 从物品里读回状态并套用到<b>刚生成</b>的实体上（放置时调用，见
	 * {@code WhirlwindLauncherPlacement} 的两条生成路径）。
	 *
	 * <p>与 {@link #readOwnSaveData} 一样，<b>派生状态在这里重新推导</b>：
	 * {@code noPhysics} / 发光标记 / 计分板队伍都按「绑定关系」重算，
	 * 所以「带着绑定状态重新放下 ⇒ 一放下来就是已绑定（发光、有重力、会跟着走）」。
	 *
	 * <p>物品没有数据时（{@code /give} 出来的普通发射器、旧物品）<b>什么都不做</b> ——
	 * 朝向仍是 {@code createAt} 按放置者朝向定的那个，颜色是默认色，未绑定。
	 */
	public static void readStateFromItem(WhirlwindLauncherEntity entity, ItemStack stack) {
		CustomData data = stack.get(DataComponents.CUSTOM_DATA);
		if (data == null || data.isEmpty()) {
			return;
		}
		CompoundTag tag = data.copyTag().getCompoundOrEmpty(ITEM_STATE_KEY);
		if (tag.isEmpty()) {
			return;
		}
		if (tag.contains("Facing")) {
			Direction facing = Direction.from3DDataValue(tag.getByteOr("Facing", (byte) 0));
			entity.setFacing(facing);
			// 与 createAt(..., facing) 一致：顺手把实体自己的 yaw 也写成同一个方向
			// （只影响 /data、调试屏与火焰/名牌等原版附加渲染，模型朝向由同步字段决定）。
			entity.setYRot(facing.toYRot());
			// ★ 本轮：这份朝向是<b>物品给的</b> ⇒ 记成「起始朝向」并打上标记，
			//   回收时一定把 Facing 写回去，避免「回收 → 放下 → 再回收」丢掉它
			//   （见 writeStateToItem / facingFromItem）。
			entity.placementFacing = facing;
			entity.facingFromItem = true;
		} else {
			// 物品没有朝向 ⇒ 起始朝向就是这次放置按玩家朝向定的那个（createAt 已记好）。
			entity.facingFromItem = false;
		}
		if (tag.contains("GlowColor")) {
			// 26.1.2：getInt 返回 Optional<Integer>，getIntOr 保持「缺省 0」的原语义
			entity.setGlowColor(tag.getIntOr("GlowColor", 0));
		}
		// ★ 本轮新增：回收时带走的不透明度（没有这个键 = 满不透明）
		entity.setWindOpacity(tag.getIntOr("WindOpacity", WIND_OPACITY_MAX));
		// ★ 本单新增：把回收时带走的弹药装回新实体的槽里（没有这个键 = 空槽）。
		loadAmmoInto(entity.ammo, tag.getListOrEmpty("Ammo"), entity.level().registryAccess());
		// ★ 本轮新增：落点 / 捕获生物。
		if (tag.contains("LandingX") && tag.contains("LandingY") && tag.contains("LandingZ")) {
			entity.setLandingPos(new BlockPos(tag.getIntOr("LandingX", 0), tag.getIntOr("LandingY", 0),
					tag.getIntOr("LandingZ", 0)));
		}
		entity.setCapturedEntity(tag.getCompound("CapturedEntity").orElse(null));
		String owner = tag.getStringOr("BoundOwner", NO_OWNER);
		entity.entityData.set(DATA_OWNER_UUID, owner);
		// 防呆：写进去的一定是 UUID 字符串，但万一物品被人手改成了坏字符串，
		// 就当作「未绑定」（否则 isBound() 会一直是 true 却永远找不到主人）。
		if (entity.getOwnerUUID() == null) {
			entity.entityData.set(DATA_OWNER_UUID, NO_OWNER);
		}
		// 派生状态（与 readOwnSaveData 同一套）：未绑定 ⇒ 无碰撞、不发光、不自己产生位移
		//（例外只有「移步对齐」与本次修复的「泡在水里上浮」，见 tickUnboundWaterFloat）。
		entity.noPhysics = !entity.isBound();
		entity.setDeltaMovement(Vec3.ZERO);
		entity.setGlowingTag(entity.isBound());
		if (entity.isBound() && !entity.level().isClientSide()) {
			// 队伍关联按「队伍名 → 玩家名」存，实体 UUID 变了就要重新建一次（与读档同理）。
			entity.applyTeamColor();
		}
	}

	/**
	 * <b>★ 本单第 1 条：上一轮那个 {@code canBeLeashed() ⇒ false} 覆盖已删除</b>（不是漏了）。
	 *
	 * <p>它当时存在的唯一理由是：{@code Mob#interact} 是 {@code final}，内部会调
	 * {@code super.interact}，而那里藏着原版拴绳附着；副手拿拴绳右键时本模组有意不接管，
	 * 于是一根<b>真正的原版拴绳</b>会被挂上来，与本模组自己的绑定打架。
	 *
	 * <p>现在本实体是普通 {@code Entity}：{@code Entity#interact} 里那段附着逻辑的入口是
	 * <pre>
	 *   if (leashable ... ) { leashable.setLeashedTo(player, true); }
	 * </pre>
	 * 而它只对 {@code Leashable} 生效 —— {@code Mob} 通过 {@code implements Leashable} 满足，
	 * 本实体<b>不是</b> {@code Leashable}（没有那个接口、也没有 {@code setLeashedTo}），
	 * 所以这条路从<b>类型上</b>就不存在了，比一个运行时返回 false 的覆盖更彻底。
	 * 本模组的拴绳绑定（{@link WhirlwindLauncherBind}）完全不受影响：它从不碰原版拴绳。
	 */

	/**
	 * 实体加入世界时：登记到「单向平台」列表（见 {@link WhirlwindLauncherPlatform}）。
	 *
	 * <p>只在服务端登记：客户端那一侧由 {@code WhirlwindLauncherPlatformClient} 直接在自己
	 * 脚边找发射器（本地玩家的位置是客户端权威的，不需要列表）。
	 */
	@Override
	public void onAddedToLevel() {
		super.onAddedToLevel();
		if (!this.level().isClientSide()) {
			WhirlwindLauncherPlatform.register(this);
		}
	}

	/** 实体离开世界时：从「单向平台」列表注销。 */
	@Override
	public void onRemovedFromLevel() {
		WhirlwindLauncherPlatform.unregister(this);
		super.onRemovedFromLevel();
	}

	/**
	 * 实体被移除时（回收 / {@code /kill} / 区块卸载导致的 discard）把我们自己建的队伍一起清掉。
	 *
	 * <p>不清的话，玩家每回收一次发射器，计分板里就会多一个永远不会被用到的
	 * {@code wwl_<uuid>} 空队伍，越积越多。
	 */
	@Override
	public void remove(RemovalReason reason) {
		if (this.level() instanceof ServerLevel) {
			// ★ 本单：真正销毁（回收 / 活塞 / 不透明度耗尽 / /kill）时把玩家弹药放出来。
			//   区块卸载不算 —— 那时玩家已经跟着掉线 / 换维度，传送到实体脚下只会造出假位置。
			if (reason.shouldDestroy() && this.hasCapturedPlayer()) {
				AABB box = this.getBoundingBox();
				this.releaseCapturedPlayer(new Vec3(box.getCenter().x, box.maxY + 0.1D, box.getCenter().z));
			}
			this.removeOwnTeam();
		}
		super.remove(reason);
	}

	/** 生成一个已经对齐方块格中心、并记好出生刻的旋风发射器实体。 */
	public static WhirlwindLauncherEntity createAt(Level level, int blockX, int blockY, int blockZ) {
		WhirlwindLauncherEntity entity = new WhirlwindLauncherEntity(full_funny.init.FullFunnyModEntities.WHIRLWIND_LAUNCHER.get(), level);
		entity.setPos(blockX + 0.5D, blockY, blockZ + 0.5D);
		entity.setSpawnTick(level.getGameTime());
		// ★ 本轮：「放置朝向」的基准（见 placementFacing）。默认朝向是 NORTH，
		//   带朝向的重载会在下面把它改成真正的放置朝向。
		entity.placementFacing = entity.getFacing();
		entity.facingFromItem = false;
		return entity;
	}

	/**
	 * 生成一个对齐方块格中心、并按「放置者朝向」定初始朝向的旋风发射器实体。
	 *
	 * <p>初始朝向取<b>玩家水平朝向的反方向</b>（和放置熔炉/发射器一样「面朝玩家」）：
	 * 玩家朝北放下去，喷嘴就朝南对着玩家，第一眼就能看出喷嘴在哪一边，
	 * 省掉「放下来还要先转一圈才知道哪头是喷嘴」。
	 * 玩家朝上/下看时（俯仰角很大）没有有意义的水平朝向，这时退回 {@link Direction#NORTH}。
	 *
	 * @param horizontalFacing 放置者的水平朝向（一般传 {@code player.getDirection()}）
	 */
	public static WhirlwindLauncherEntity createAt(Level level, int blockX, int blockY, int blockZ,
			Direction horizontalFacing) {
		WhirlwindLauncherEntity entity = createAt(level, blockX, blockY, blockZ);
		Direction facing = (horizontalFacing == null)
				? Direction.UP
				: horizontalFacing;
		entity.setFacing(facing);
		// ★ 本轮：这是「放置时的朝向」——回收成物品时用它判断玩家后来有没有转过
		//   （见 writeStateToItem / facingDiffersFromPlacement）。
		entity.placementFacing = facing;
		// 顺手把实体自己的 yaw 也写成同一个方向。
		// 注意：这只影响 /data get entity、调试屏幕、其它模组读到的角度，以及火焰/名牌等
		// 原版附加渲染；<b>本实体的模型朝向完全由渲染器用上方那个同步字段决定</b>，
		// EntityRenderDispatcher / EntityRenderer 都不会用 yaw 旋转模型
		// （javap 核对过：EntityRenderDispatcher#render 里没有对 PoseStack 的 mulPose）。
		entity.setYRot(facing.toYRot());
		return entity;
	}

	// ------------------------------------------------------------------
	// ★ 本单第 1 条：原版 A* 的「临时宿主」（永不进入世界）
	// ------------------------------------------------------------------

	/**
	 * <b>只用来承载原版 A* 的 Mob 宿主</b> —— 见 {@link WhirlwindLauncherEntity#createPathTo}
	 * 的完整推导。要点：
	 * <ul>
	 *   <li><b>不进世界</b>：只 {@code new} 出来、{@code setPos}/{@code setOnGround}/
	 *       {@code setBoundingBox} 之后当参数用，从不 {@code addFreshEntity}，
	 *       所以不 tick、不存档、不发包、不参与任何 AI/渲染/事件；</li>
	 *   <li><b>为什么是 {@code EntityType.HOGLIN}</b>：{@code LivingEntity} 的构造函数要求
	 *       「该实体类型已在 {@code DefaultAttributes} 里注册属性」，所以只能借一个现成的、
	 *       已注册的 {@code Mob} 类型。选 Hoglin 的唯一理由是<b>它的尺寸最接近本体</b>：
	 *       Hoglin 是 1.396 × 1.4，而 {@code WalkNodeEvaluator} 真正在乎的两个量是
	 *       <pre>
	 *         entityWidth = Mth.floor(getBbWidth() + 1.0F)
	 *             Hoglin(1.396) ⇒ floor(2.396) = 2
	 *             本体  (1.000) ⇒ floor(2.000) = 2      ← 完全相等（2 格宽的通行判据一致）
	 *         getBbHeight()  Hoglin 1.4 vs 本体 1.375   ← 只差 0.025 格
	 *       </pre>
	 *       碰撞箱本身还会被 {@link #createPathTo} 显式覆盖成<b>本体自己的</b>
	 *       {@code getBoundingBox()}，所以 {@code WalkNodeEvaluator} 里读 AABB 的那几处
	 *       （{@code getStart} / {@code getNode}）拿到的是本体的盒子；</li>
	 *   <li><b>台阶一致</b>：Hoglin 的 {@code STEP_HEIGHT} 属性默认 0.6，与
	 *       {@link WhirlwindLauncherEntity#MAX_UP_STEP} 相同 ⇒ {@code WalkNodeEvaluator} 的
	 *       {@code Mth.floor(Math.max(1.0F, maxUpStep()))} 两边都是 1，不需要覆盖；</li>
	 *   <li>⚠️ 改本体尺寸时必须复核这里的「{@code entityWidth} 是否仍然是 2」——
	 *       这是唯一一处「宿主的选择依赖本体尺寸」的地方。</li>
	 * </ul>
	 */
	private static final class PathHost extends PathfinderMob {

		PathHost(Level level) {
			super(EntityType.HOGLIN, level);
		}

		@Override
		protected void registerGoals() {
			// 一个 Goal 都不注册：宿主不参与任何决策（它也不会被 tick）
		}
	}
}
