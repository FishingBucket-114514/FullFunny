package full_funny.client;

import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModBlockEntities;

/**
 * 「星界铁砧」物品形态的客户端接线（只在物理客户端加载），与
 * {@link SupernovaWarhammerClientEvents} 一一对应。
 *
 * <h2>1.21.1 里的两件事，26.1.2 里只剩第一件</h2>
 * <ol>
 *   <li><b>方块实体渲染器</b>（{@link #registerBlockEntityRenderers}）—— 26.1.2 仍然要注册，
 *       但方法签名多了渲染状态类型参数：{@code registerBlockEntityRenderer(BlockEntityType<T>,
 *       BlockEntityRendererProvider<T, S>)}，也就是 {@code GalacticAnvilRenderer} 必须实现
 *       {@code BlockEntityRenderer<GalacticAnvilBlockEntity, GalacticAnvilBlockEntityRenderState>}
 *       （渲染状态那套新范式）。本类这一行写法不变，F 组改好渲染器后自动对上。</li>
 *   <li><b>物品形态的 BEWLR + 模型打旗子</b> —— 见下面第 2 节，API 被删除。</li>
 * </ol>
 *
 * <h2>2. 为什么物品那半做不了（API 被删除）</h2>
 * <p>26.1.2 删掉了 {@code BakedModel} / {@code ModelResourceLocation} / {@code BakedQuad} /
 * {@code BakedModelWrapper} / {@code BlockEntityWithoutLevelRenderer} /
 * {@code IClientItemExtensions#getCustomRenderer()}，物品模型整体换成
 * 「{@code ItemModel} + {@code SpecialModelRenderer}」范式，
 * {@code ModelEvent.ModifyBakingResult} 也不再暴露可替换的「按 id 索引的 BakedModel 表」。
 * <p>原来这里靠 {@code variant == "inventory"} 只包物品模型（不碰方块模型）的那段逻辑，
 * 在 26.1.2 里由<b>数据</b>天然区分：方块模型和物品模型分别是
 * {@code blockstates/*.json} 和 {@code items/*.json}，物品那份指向我们自己的模型类型即可，
 * 根本不会碰到方块的烘焙结果 —— 所以「只包物品模型」这个顾虑自动消失了。
 *
 * <h2>3. 26.1.2 的正确做法（同族两个物品已经这么做了，铁砧照抄即可）</h2>
 * <p>{@code SupernovaWarhammerItemRenderer} 与 {@code WhirlwindLauncherItemRenderer} 的移植
 * 已经把这条链路走通：渲染器<b>直接实现 {@code net.minecraft.client.renderer.item.ItemModel}</b>，
 * 并在自己的类里监听 {@code RegisterItemModelsEvent} 注册一个模型类型
 * （{@code full_funny:supernova_warhammer_emissive} /
 * {@code full_funny:whirlwind_launcher_emissive}）。铁砧要的是同一套：
 * <ol>
 *   <li><b>渲染器侧</b>（{@code GalacticAnvilItemRenderer}）：改成实现 {@code ItemModel}，
 *       自带 {@code @EventBusSubscriber} + {@code RegisterItemModelsEvent}，
 *       模型类型建议 {@code full_funny:galactic_anvil_emissive}；</li>
 *   <li><b>资源侧</b>：{@code assets/full_funny/items/galactic_anvil.json} 的 {@code "type"}
 *       指向上面的模型类型（其余字段与原版 {@code minecraft:model} 一致）；</li>
 *   <li><b>本类</b>：不需要再加任何东西（BEWLR 那条注册路径在 26.1.2 里已经不存在）。</li>
 * </ol>
 * <p>方块在世界里本来就已经全亮了（{@code GalacticAnvilBlock} 的 {@code emissiveRendering}），
 * 不需要也不应该在方块侧塞自定义物品模型。
 *
 * <p><b>PORT-TODO(26.1.2 物品模型系统重写)</b>：物品那半要等 F 组把
 * {@code GalacticAnvilItemRenderer} 改成 {@code ItemModel}（照上面第 3 节的模式）后才能接上；
 * 接上之前游戏里的表现等价于「原版物品模型照常显示，但没有自发光那一趟」。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class GalacticAnvilClientEvents {

	/**
	 * 物品注册名（物品模型 / 贴图路径都跟它走）。26.1.2：{@code ResourceLocation} → {@link Identifier}。
	 *
	 * <p>它对应的模型类型 id 由 {@code GalacticAnvilItemRenderer} 注册（见类注释第 3 节）。
	 */
	private static final Identifier ITEM_ID = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "galactic_anvil");

	private GalacticAnvilClientEvents() {
	}

	/**
	 * 挂方块实体渲染器：把砧里的物品像展示框一样显示在顶面。
	 *
	 * <p>26.1.2 起这个是带渲染状态的两参接口（{@code BlockEntityRenderer<T, S>}），
	 * 方法引用 {@code GalacticAnvilRenderer::new} 的写法本身不变。
	 */
	@SubscribeEvent
	public static void registerBlockEntityRenderers(EntityRenderersEvent.RegisterRenderers event) {
		event.registerBlockEntityRenderer(FullFunnyModBlockEntities.GALACTIC_ANVIL.get(), GalacticAnvilRenderer::new);
	}
}
