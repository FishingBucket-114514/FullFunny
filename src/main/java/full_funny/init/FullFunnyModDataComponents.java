package full_funny.init;

import com.mojang.serialization.Codec;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;

import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import full_funny.FullFunnyMod;

/**
 * 本模组的<b>物品数据组件</b>（{@code minecraft:data_component_type}）。
 *
 * <p>为什么用数据组件而不是 26.1.2 之前的自定义 NBT：26.1.2 的物品数据已经<b>完全组件化</b>，
 * {@code ItemStack#getTag()} 那套搬迁 API 已经被删除。数据组件的三个好处在这里都用得上：
 * <ul>
 *   <li><b>自动存档</b>（{@link DataComponentType.Builder#persistent}）—— 幽匿飞盘被扔出去、
 *       掉在地上、被放进箱子、跨维度传送，攻击累计次数都不会丢；</li>
 *   <li><b>自动同步</b>（{@link DataComponentType.Builder#networkSynchronized}）—— 服务端
 *       加一次攻击计数，客户端物品栏里的进度条下一帧就变；</li>
 *   <li><b>能直接进物品模型 JSON</b> —— {@code minecraft:condition} 的
 *       {@code minecraft:has_component} 属性就是读这两个组件，两张贴图的切换完全由数据驱动，
 *       不需要写一行客户端渲染代码。</li>
 * </ul>
 *
 * <p>两个组件都<b>故意不写默认值</b>：
 * <ul>
 *   <li>{@link #SCULK_ATTACKS} 缺省即 0（没打过），写入 0 时直接 {@code remove} 掉，
 *       物品上不会留一份没用的数据；</li>
 *   <li>{@link #SCULK_SPREAD} 缺省即「额外经验」形态。物品模型里用
 *       {@code ignore_default: true} 读它，所以只要组件<b>不存在</b>就显示图一，
 *       存在（= 蔓延形态）就显示图二。</li>
 * </ul>
 */
public final class FullFunnyModDataComponents {

	private FullFunnyModDataComponents() {
	}

	public static final DeferredRegister<DataComponentType<?>> REGISTRY =
			DeferredRegister.create(Registries.DATA_COMPONENT_TYPE, FullFunnyMod.MODID);

	/**
	 * 幽匿飞盘「攻击累计次数」（0 ~ 8）。
	 *
	 * <p>玩家要求：每攻击 8 次，下一次攻击可以召唤监守者。所以这里存的是<b>已经打了几下</b>，
	 * 满 8 之后下一次命中会先清零、再召唤。
	 */
	public static final DeferredHolder<DataComponentType<?>, DataComponentType<Integer>> SCULK_ATTACKS =
			REGISTRY.register("sculk_attacks", () -> DataComponentType.<Integer>builder()
					.persistent(Codec.INT)
					.networkSynchronized(ByteBufCodecs.VAR_INT)
					.build());

	/**
	 * 幽匿飞盘「形态」：{@code true} = 幽匿蔓延（图二），{@code false} / 缺省 = 额外经验（图一）。
	 *
	 * <p>用 {@link Boolean} 而不是枚举，是为了让物品模型可以直接用
	 * {@code minecraft:has_component} 判定（它只认「有没有这个组件」）。
	 */
	public static final DeferredHolder<DataComponentType<?>, DataComponentType<Boolean>> SCULK_SPREAD =
			REGISTRY.register("sculk_spread", () -> DataComponentType.<Boolean>builder()
					.persistent(Codec.BOOL)
					.networkSynchronized(ByteBufCodecs.BOOL)
					.build());

	/**
	 * 「忠诚环绕」部署状态：组件存在 = 这枚飞盘 / 三叉戟正处于环绕跟随形态。
	 *
	 * <p>玩家要求「物品不消失、变形态为空圆盘贴图」——所以物品本体一直留在背包里，
	 * 只是换成灰色空盘图标，同时由一个 {@code full_funny:orbiting_disc} 实体在玩家身边环绕。
	 * 物品模型用 {@code minecraft:has_component} 读它，{@code ignore_default: true}：
	 * 组件不存在 ⇒ 普通贴图，存在 ⇒ 空盘贴图。
	 */
	public static final DeferredHolder<DataComponentType<?>, DataComponentType<String>> ORBIT_DEPLOYED =
			REGISTRY.register("orbit_deployed", () -> DataComponentType.<String>builder()
					.persistent(Codec.STRING)
					.networkSynchronized(ByteBufCodecs.STRING_UTF8)
					.build());

	/**
	 * 「药水飞盘」的数据：药水 + 飞盘合成后写入，装 {@link full_funny.potion.PotionDiscData}
	 * ——残余量、药水形态（饮用 / 喷溅 / 滞留）与原版 {@code PotionContents}。
	 *
	 * <p>缺省即「普通飞盘」，不带任何药水效果。
	 */
	public static final DeferredHolder<DataComponentType<?>, DataComponentType<full_funny.potion.PotionDiscData>> POTION_DISC =
			REGISTRY.register("potion_disc", () -> DataComponentType.<full_funny.potion.PotionDiscData>builder()
					.persistent(full_funny.potion.PotionDiscData.CODEC)
					.networkSynchronized(full_funny.potion.PotionDiscData.STREAM_CODEC)
					.build());

	/**
	 * 「监守者掉落的幽匿催发体」标记：组件存在 = 这一枚幽匿催发体来自监守者，可以用于锻造幽匿飞盘。
	 *
	 * <p>普通幽匿催发体（自然生成 / 幽匿蔓延 / 创造模式背包里的）<b>没有</b>这个组件，
	 * 锻造台不会接受。组件会随物品自动存档 / 同步，放进箱子、丢在地上、跨维度都不会丢。
	 *
	 * <p>放到世界里之后，这个标记会写进方块实体的 NeoForge 持久数据
	 * （见 {@link full_funny.util.WardenCatalystProvenance}），所以挖掉 / 活塞搬运 / 再放回来
	 * 仍然认得出；挖掉时由 {@link full_funny.events.WardenCatalystEvents} 还原成带标记的掉落物。
	 */
	public static final DeferredHolder<DataComponentType<?>, DataComponentType<Boolean>> WARDEN_SCULK_CATALYST =
			REGISTRY.register("warden_sculk_catalyst", () -> DataComponentType.<Boolean>builder()
					.persistent(Codec.BOOL)
					.networkSynchronized(ByteBufCodecs.BOOL)
					.build());
}
