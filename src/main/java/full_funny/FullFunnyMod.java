package full_funny;

import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;

import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import net.neoforged.fml.common.Mod;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.IEventBus;

import net.minecraft.server.TickTask;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.Queue;
import java.util.PriorityQueue;
import java.util.Map;
import java.util.HashMap;
import java.util.Comparator;

import it.unimi.dsi.fastutil.ints.IntObjectPair;
import it.unimi.dsi.fastutil.ints.IntObjectImmutablePair;

import full_funny.network.FullFunnyModVariables;

import full_funny.init.*;

@Mod("full_funny")
public class FullFunnyMod {
	public static final Logger LOGGER = LogManager.getLogger(FullFunnyMod.class);
	public static final String MODID = "full_funny";

	public FullFunnyMod(IEventBus modEventBus, net.neoforged.fml.ModContainer modContainer) {
		// Start of user code block mod constructor
		// ★ 通用配置（full_funny-common.toml）—— 旋风发射器顶面能承载哪些生物。
		modContainer.registerConfig(
				net.neoforged.fml.config.ModConfig.Type.COMMON, FullFunnyConfig.COMMON_SPEC);
		// ★ 玩家反馈「改了配置文件，效果没变」：配置加载 / 热重载时把真正生效的值打进日志。
		//   如果这里显示的值和文件里写的不一样，就说明 NeoForge 加载时把它当成非法值
		//   纠正回默认了（原文件会留在 full_funny-common-N.toml.bak）。判定本身也不再读
		//   ConfigValue 的缓存，见 FullFunnyConfig#readApplied(...)。
		modEventBus.addListener((net.neoforged.fml.event.config.ModConfigEvent.Loading event) -> {
			if (event.getConfig().getSpec() == FullFunnyConfig.COMMON_SPEC) {
				FullFunnyConfig.logAppliedCommonConfig("loaded");
			}
		});
		modEventBus.addListener((net.neoforged.fml.event.config.ModConfigEvent.Reloading event) -> {
			if (event.getConfig().getSpec() == FullFunnyConfig.COMMON_SPEC) {
				FullFunnyConfig.logAppliedCommonConfig("hot-reloaded");
			}
		});
		// ★ 玩家反馈：「配置」按钮是灰的（点不动）。NeoForge 的模组列表只在模组注册了
		//   IConfigScreenFactory 扩展点时才启用那个按钮（ModListScreen#updateCache 里就是
		//   configButton.active = IConfigScreenFactory.getForMod(...).isPresent()），
		//   「有 *.toml」并不会自动出现界面。所以这里在客户端注册 NeoForge 自带的
		//   ConfigurationScreen（见 FullFunnyConfigScreen），CLIENT / COMMON 都能在界面里改，
		//   承载模式等下拉选项也能直接在界面里改。
		//   必须用 Dist 判断再调：那个类属于客户端包，专用服务器上不能加载。
		//   26.1.2：FMLEnvironment 的 dist 字段改成 getDist() 方法。
		if (net.neoforged.api.distmarker.Dist.CLIENT == net.neoforged.fml.loading.FMLEnvironment.getDist()) {
			full_funny.client.FullFunnyConfigScreen.register(modContainer);
		}
		// 注册自定义游戏规则 black_hole_affects_players / dose_hole_grow。
		// 26.1.2 的原版注册表在 mod 构造阶段已经冻结，真正的注册动作放进
		// RegisterEvent（游戏规则注册表那一轮，NeoForge 会先解冻），仍然早于
		// 任何存档的 GameRules 实例被创建，否则世界数据里不会有这条规则。
		BlackHoleGameRule.register(modEventBus);
		// End of user code block mod constructor
		NeoForge.EVENT_BUS.register(this);
		FullFunnyModSounds.REGISTRY.register(modEventBus);
		FullFunnyModBlocks.REGISTRY.register(modEventBus);
		FullFunnyModBlockEntities.REGISTRY.register(modEventBus);
		FullFunnyModItems.REGISTRY.register(modEventBus);
		// ★ 发射器能发射飞盘：注册 DispenseItemBehavior。
		//   26.1.2 的 FMLCommonSetupEvent 已经不再派发（见 FullFunnyDispensers 的类注释），
		//   所以这里改成挂在 RegisterEvent 的 ITEM 那一轮；必须**放在物品注册之后**，
		//   那一轮里 DeferredRegister 的监听器先跑，holder 才已绑定。
		FullFunnyDispensers.register(modEventBus);
		// ★ 幽匿飞盘的两个数据组件（攻击累计次数 / 形态）。
		//   必须在物品注册之前就想清楚顺序吗？不必 —— DataComponentType 是独立注册表，
		//   组件只会在「有人 set/get」时才被解析，而那时注册早已完成。
		FullFunnyModDataComponents.REGISTRY.register(modEventBus);
		FullFunnyModEntities.REGISTRY.register(modEventBus);
		FullFunnyModTabs.REGISTRY.register(modEventBus);
		FullFunnyModVariables.ATTACHMENT_TYPES.register(modEventBus);
		FullFunnyModMobEffects.REGISTRY.register(modEventBus);
		FullFunnyModMenus.REGISTRY.register(modEventBus);
		FullFunnyModParticleTypes.REGISTRY.register(modEventBus);
		// ★ 本单新增：「旋风发射器 + 风弹 ⇒ 旋风发射器（保留原数据、不透明度回满）」这个
		//   特殊配方需要一个自己的 RecipeSerializer（普通 shapeless 搬不动物品组件）。
		FullFunnyModRecipes.REGISTRY.register(modEventBus);
		// Start of user code block mod init
		// ★ 本单第 1 条：这里**不再**注册「旋风发射器」实体的属性。
		// 它已经从 PathfinderMob 改回普通 Entity（玩家要求「实体没有生命值属性」），
		// 而普通 Entity 没有 AttributeMap，EntityAttributeCreationEvent 只接受
		// EntityType<? extends LivingEntity>，所以那一行在这里已经是编译错误 ——
		// 它的删除是「实体真的没有生命值/属性」这件事的结构性证据之一。
		// A* 仍然保留：算法本身要的那个 Mob 由 WhirlwindLauncherEntity#createPathTo()
		// 临时造一个「不进世界的宿主」来满足，见那里的注释。
		// End of user code block mod init
	}

	// Start of user code block mod methods
	// ★ 本单第 1 条：原来的 onEntityAttributeCreation(...) 已删除，说明见上面 mod init 里的注释。
	//   它注册的是 Mob.createMobAttributes().add(FOLLOW_RANGE, 16) —— 那 16 现在以
	//   WhirlwindLauncherEntity.PATH_FOLLOW_RANGE_DEFAULT 的形式存在（数值不变，
	//   仍然是 A* 的节点预算 16×16=256 与路径长度上限 16 格）。
	// End of user code block mod methods
	private static final Queue<IntObjectPair<Runnable>> workToBeScheduled = new ConcurrentLinkedQueue<>();
	private static final PriorityQueue<TickTask> workQueue = new PriorityQueue<>(Comparator.comparingInt(TickTask::getTick));

	public static void queueServerWork(int delay, Runnable action) {
		if (Thread.currentThread().getThreadGroup() == SidedThreadGroups.SERVER)
			workToBeScheduled.add(new IntObjectImmutablePair<>(delay, action));
	}

	@SubscribeEvent
	public void tick(ServerTickEvent.Post event) {
		int currentTick = event.getServer().getTickCount();
		IntObjectPair<Runnable> work;
		while ((work = workToBeScheduled.poll()) != null) {
			workQueue.add(new TickTask(currentTick + work.leftInt(), work.right()));
		}
		while (!workQueue.isEmpty() && currentTick >= workQueue.peek().getTick()) {
			workQueue.poll().run();
		}
	}
}
