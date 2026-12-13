package full_funny.compat;

import full_funny.FullFunnyMod;
import full_funny.client.SupernovaWarhammerClientGlow;
import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.item.SupernovaWarhammerItem;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import snownee.jade.api.EntityAccessor;
import snownee.jade.api.IEntityComponentProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.config.IPluginConfig;

/**
 * <b>Jade（玉）联动：看向旋风发射器时多显示一行「剩余风量：x%」。</b>
 *
 * <h3>为什么整个文件只有这一个类</h3>
 * 本模组<b>不强制</b>依赖 Jade：编译期只用 {@code libs/Jade-1.21.1-NeoForge.jar}
 * （{@code compileOnly}），运行期玩家装没装 Jade 都不影响本模组加载 ——
 * 因为 {@code snownee.jade.*} 的类型只出现在这一个文件里，Jade 不在时
 * 这个类根本不会被加载（也就不会有 {@code NoClassDefFoundError}）。
 *
 * <h3>Jade 是怎么找到这个类的</h3>
 * Jade 15（1.21.1 NeoForge）扫描各 mod 的 {@code ModFileScanData} 注解，
 * 找 {@link WailaPlugin} 标注的 {@link IWailaPlugin} 实现，然后调
 * {@link #registerClient(IWailaClientRegistration)}（仅客户端）。
 * 注解的 {@code value()} 是「要求已加载的 mod id」，填自己的 {@code full_funny}。
 *
 * <h3>为什么挂在实体上而不是方块上</h3>
 * 旋风发射器在游戏里是<b>实体</b>（{@code WhirlwindLauncherEntity}），不是方块，
 * 所以要走 {@code registerEntityComponent}（方块那条 {@code registerBlockComponent} 收不到它）。
 *
 * <h3>为什么文本用语言文件</h3>
 * 玩家要求原文是「剩余风量：x%」。中文走 {@code zh_cn.json}，
 * 英文走 {@code en_us.json}，数值由 {@code %s} 代入、字面百分号写 {@code %%}。
 */
@WailaPlugin(FullFunnyMod.MODID)
public final class JadeWindOpacityPlugin implements IWailaPlugin {

	/** 本插件的唯一 id（Jade 配置界面用它做开关的键，同 mod 内不能重复）。 */
	public static final Identifier WIND_OPACITY_UID =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "wind_opacity");

	/**
	 * 「跟随中……」那一行的 id（第 18 轮新增；只有已绑定 / 跟随中的实体才出现）。
	 * 注册顺序放在最前，让它显示在「剩余风量」之前（玩家要求第一行）。
	 */
	public static final Identifier FOLLOWING_UID =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "following");

	/** 超新星巨锤标组信息（组名 + by 玩家显示名）。 */
	public static final Identifier GROUP_MARK_UID =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "group_mark");

	/** 环绕飞盘 / 三叉戟的剩余耐久。 */
	public static final Identifier DISC_DURABILITY_UID =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "disc_durability");

	@Override
	public void registerClient(IWailaClientRegistration registration) {
		// 所有生物都可能被标组；只有本地玩家标过、且手持巨锤时才显示。
		registration.registerEntityComponent(GroupMarkProvider.INSTANCE, LivingEntity.class);
		registration.registerEntityComponent(DiscDurabilityProvider.INSTANCE,
				full_funny.entity.OrbitingDiscEntity.class);
		// 只登记给旋风发射器这一个类；子类/其它实体不会多出这几行。
		// 顺序 = 显示顺序：跟随中 → 剩余风量。
		// ★ 不再注册自定义的「包含的物品」图标行：发射器实现了 Container，Jade 的通用
		//   物品存储插件会自己显示带数量的详细物品列表；我们只保留那一份，避免两排重复。
		registration.registerEntityComponent(FollowingProvider.INSTANCE, WhirlwindLauncherEntity.class);
		registration.registerEntityComponent(WindOpacityProvider.INSTANCE, WhirlwindLauncherEntity.class);
	}

	/**
	 * 被本地玩家标组的生物：显示「组名（组色） by 玩家显示名（灰色）」。
	 * Jade 只在瞄准实体时调用；这里再确认手持 / 副手是超新星巨锤。
	 */
	public enum GroupMarkProvider implements IEntityComponentProvider {
		INSTANCE;

		@Override
		public void appendTooltip(ITooltip tooltip, EntityAccessor accessor, IPluginConfig config) {
			if (!(accessor.getEntity() instanceof LivingEntity living)) {
				return;
			}
			Minecraft mc = Minecraft.getInstance();
			Player player = mc.player;
			if (player == null) {
				return;
			}
			boolean holding = player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
					|| player.getOffhandItem().getItem() instanceof SupernovaWarhammerItem;
			if (!holding || !SupernovaWarhammerClientGlow.isMarkedByLocalPlayer(living)) {
				return;
			}
			SupernovaWarhammerClientGlow.MarkInfo info = SupernovaWarhammerClientGlow.markInfo(living);
			if (info.groupName().isBlank()) {
				return;
			}
			String ownerName = info.ownerName().isBlank()
					? player.getDisplayName().getString()
					: info.ownerName();
			Component group = Component.literal(info.groupName())
					.withStyle(style -> style.withColor(info.color()));
			Component by = Component.literal("by " + ownerName)
					.withStyle(ChatFormatting.GRAY);
			tooltip.add(group.copy().append(Component.literal(" ")).append(by));
		}

		@Override
		public Identifier getUid() {
			return GROUP_MARK_UID;
		}
	}

	/**
	 * <b>「跟随中……」</b>（第 18 轮新增，玩家要求）：
	 * 只在实体<b>已绑定</b>（即正在跟随主人）时显示；颜色取它当前的发光轮廓色，
	 * 默认发光色时不染色（与 Jade 其它行同色）。
	 */
	public enum FollowingProvider implements IEntityComponentProvider {
		INSTANCE;

		@Override
		public void appendTooltip(ITooltip tooltip, EntityAccessor accessor, IPluginConfig config) {
			if (!(accessor.getEntity() instanceof WhirlwindLauncherEntity launcher) || !launcher.isBound()) {
				return;
			}
			var line = Component.translatable("tooltip.full_funny.whirlwind_launcher.following");
			if (!launcher.isDefaultGlowColor()) {
				line = line.copy().withStyle(style -> style.withColor(launcher.getGlowColor()));
			}
			tooltip.add(line);
		}

		@Override
		public Identifier getUid() {
			return FOLLOWING_UID;
		}
	}

	/**
	 * 环绕中的飞盘 / 三叉戟：显示「剩余耐久：x/y」。
	 *
	 * <p>物品本体在玩家背包里，这里读的是环绕实体同步过来的那一份副本；
	 * 数值与背包里的耐久条完全一致（每 5 刻同步一次）。
	 */
	public enum DiscDurabilityProvider implements IEntityComponentProvider {
		INSTANCE;

		@Override
		public void appendTooltip(ITooltip tooltip, EntityAccessor accessor, IPluginConfig config) {
			if (!(accessor.getEntity() instanceof full_funny.entity.OrbitingDiscEntity disc)) {
				return;
			}
			var stack = disc.getStack();
			if (stack.isEmpty() || !stack.isDamageableItem()) {
				return;
			}
			int remaining = stack.getMaxDamage() - stack.getDamageValue();
			tooltip.add(Component.translatable("jade.full_funny.disc_durability", remaining,
					stack.getMaxDamage()));
		}

		@Override
		public Identifier getUid() {
			return DISC_DURABILITY_UID;
		}
	}

	/**
	 * 真正往悬浮信息里加一行的组件。
	 *
	 * <p>写成单例枚举：Jade 会按 {@link #getUid()} 去重 / 记忆配置，
	 * 每次刷新都 new 一个新对象虽然也能用，但没必要。
	 */
	public enum WindOpacityProvider implements IEntityComponentProvider {
		INSTANCE;

		@Override
		public void appendTooltip(ITooltip tooltip, EntityAccessor accessor, IPluginConfig config) {
			// accessor.getEntity() 一定是被瞄准的那个实体；还是要判一次类型，
			// 因为 Jade 的「实体组件」是按注册的类 + 其子类匹配的。
			if (accessor.getEntity() instanceof WhirlwindLauncherEntity launcher) {
				tooltip.add(Component.translatable("jade.full_funny.wind_opacity", launcher.getWindOpacity()));
			}
		}

		@Override
		public Identifier getUid() {
			return WIND_OPACITY_UID;
		}
	}
}
