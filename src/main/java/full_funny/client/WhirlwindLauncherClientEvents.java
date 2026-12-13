package full_funny.client;

import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器」的客户端接线（只在物理客户端加载，服务端不会碰这些类）。
 *
 * <h2>1.21.1 里这个类做三件事，26.1.2 里只剩第一件 —— 另外两件的 API 被整体删除了</h2>
 * <ol>
 *   <li><b>换世界 / 登出时清掉客户端锁定镜像</b>（{@link #onLoggingOut}）—— 与渲染无关，
 *       1:1 照搬，26.1.2 的 {@link ClientPlayerNetworkEvent.LoggingOut} 签名没变。</li>
 *   <li><b>把烘焙模型包一层让 {@code isCustomRenderer()} 变 true</b>（原来走
 *       {@code ModelEvent.ModifyBakingResult} + {@code BakedModelWrapper}）；</li>
 *   <li><b>注册 {@code IClientItemExtensions#getCustomRenderer()} → BEWLR</b>。</li>
 * </ol>
 *
 * <h2>2. 为什么 26.1.2 里第 2、3 件做不了（API 被删除，不是「没时间做」）</h2>
 * <p>26.1.2 把整个物品模型系统重写了：
 * <ul>
 *   <li>{@code net.minecraft.client.resources.model.BakedModel}、
 *       {@code ModelResourceLocation}、{@code BakedQuad}、NeoForge 的 {@code BakedModelWrapper}
 *       全都不存在了；烘焙结果换成 {@code ModelBakery.BakingResult}
 *       （{@code blockStateModels} / {@code itemStackModels} / {@code itemProperties}），
 *       {@code ModelEvent.ModifyBakingResult} 只给 {@code getBakingResult()}，
 *       里面没有「按 id 取一个 BakedModel 再换掉」的入口；</li>
 *   <li>{@code IClientItemExtensions#getCustomRenderer()} 与
 *       {@code BlockEntityWithoutLevelRenderer} 也一起删了 —— BEWLR 这条路径在 26.1.2 里
 *       根本不存在，自定义物品渲染只剩「自定义 {@code ItemModel} / {@code SpecialModelRenderer}」
 *       这一条路。</li>
 * </ul>
 *
 * <h2>3. 26.1.2 里第 2、3 件改由谁承接（已经落地）</h2>
 * <p>{@code WhirlwindLauncherItemRenderer} 已经被改写成<b>直接实现
 * {@code net.minecraft.client.renderer.item.ItemModel}</b> 的自定义物品模型，
 * 并由它<b>自己</b>在 mod 总线上监听 {@code RegisterItemModelsEvent} 注册模型类型：
 * <pre>{@code
 *   MODEL_TYPE = full_funny:whirlwind_launcher_emissive
 *   event.register(MODEL_TYPE, WhirlwindLauncherItemRenderer.Unbaked.MAP_CODEC);
 * }</pre>
 * 原来「Java 包一层烘焙模型打旗子 + 注册 BEWLR」那两步，在 26.1.2 里被
 * 「items JSON 直接指定我们的模型类型」取代，<b>Java 侧不需要再有别处接线</b>。
 *
 * <h2>4. 还需要 K 组补的资源（唯一剩下的跨组事项）</h2>
 * <p>{@code assets/full_funny/items/whirlwind_launcher.json} 的 {@code "type"} 必须写成
 * {@code "full_funny:whirlwind_launcher_emissive"}（其余字段与原版 {@code minecraft:model} 一致），
 * 否则原版按普通物品模型烘焙，高亮那一趟不会发光。
 *
 * <p><b>PORT-TODO(26.1.2 物品模型系统重写)</b>：本类不再负责物品渲染接线 ——
 * 那部分整体迁到了 {@code WhirlwindLauncherItemRenderer} 自己身上
 * （它自带 {@code @EventBusSubscriber}）。本类留下的唯一实际行为是
 * {@link #onLoggingOut}：登出时清客户端锁定镜像，行为与 1.21.1 完全一致。
 *
 * <p>⚠️ 这个类在 MCreator 重新生成工程时不会被覆盖（它在 {@code client/} 包下，
 * 不是 MCreator 生成的文件）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherClientEvents {

	/**
	 * 物品注册名（模型/贴图路径都跟它走）。26.1.2：{@code ResourceLocation} → {@link Identifier}。
	 *
	 * <p>它对应的模型类型 id 见 {@code WhirlwindLauncherItemRenderer.MODEL_TYPE}。
	 */
	private static final Identifier ITEM_ID = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "whirlwind_launcher");

	private WhirlwindLauncherClientEvents() {
	}

	/**
	 * 换世界 / 登出：发射器实体的 UUID 全部作废，把「按发射器记录」的锁定镜像一起清掉，
	 * 免得跨存档残留（残留本身不会串到别的发射器，但会白白占内存）。
	 */
	@SubscribeEvent
	public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
		WhirlwindLauncherLandingLock.clearAll();
	}
}
