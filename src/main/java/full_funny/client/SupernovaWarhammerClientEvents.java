package full_funny.client;

import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.EventBusSubscriber;

import full_funny.FullFunnyMod;

/**
 * 「超新星巨锤」的客户端接线（只在物理客户端加载）。
 *
 * <h2>1.21.1 里这个类干什么</h2>
 * <p>只为一件事：让模型里所有 {@code "name": "Light"} 的 element（当前 33 个 / 198 个面）
 * 走自发光渲染（见 {@code SupernovaWarhammerItemRenderer}）。为了把那个自定义渲染器真正接上，
 * 需要两件互相依赖的接线：
 * <ol>
 *   <li><b>把烘焙模型标记成 {@code isCustomRenderer() == true}</b>：在
 *       {@code ModelEvent.ModifyBakingResult} 里把 {@code full_funny:supernova_warhammer}
 *       的烘焙结果包一层 {@code BakedModelWrapper}（并覆盖 {@code applyTransform} 保住旗子）；</li>
 *   <li><b>注册 {@code IClientItemExtensions#getCustomRenderer()}</b>，返回
 *       {@code SupernovaWarhammerItemRenderer.get()} 那个 BEWLR。</li>
 * </ol>
 *
 * <h2>2. 26.1.2 里这两件都不存在了</h2>
 * <p>物品模型系统整体换成了「{@code ItemModel} + {@code SpecialModelRenderer}」范式：
 * {@code BakedModel} / {@code BakedQuad} / {@code ModelResourceLocation} /
 * {@code BakedModelWrapper} / {@code BlockEntityWithoutLevelRenderer} /
 * {@code IClientItemExtensions#getCustomRenderer()} 全都被删除；
 * {@code ModelEvent.ModifyBakingResult} 现在只给 {@code getBakingResult()}
 * （{@code blockStateModels} / {@code itemStackModels} / {@code itemProperties} 三张表），
 * 没有「按 id 取出一个 BakedModel 再替换」的入口。
 * 原来那个「面数自检」（{@code countQuads}，数 tintindex 标记还在不在）也依赖
 * {@code BakedModel#getQuads}，同样没有对应 API 了。
 * <p>另外，原版那条「粒子阶段结束后恢复深度测试 / 面剔除」的补偿
 * （{@code RenderLevelStageEvent.Stage.AFTER_PARTICLES} + {@code RenderSystem.enableDepthTest/enableCull}）
 * 在 26.1.2 里也不需要了：{@code RenderSystem} 上已经没有这两个全局开关 ——
 * 深度测试 / 面剔除现在是每个 {@code RenderPipeline} 自带的固定状态，画完随 pipeline 复位。
 *
 * <h2>3. 26.1.2 里改由谁承接（已经落地，本类不再需要注册任何东西）</h2>
 * <p>{@code SupernovaWarhammerItemRenderer} 已经被改写成<b>直接实现
 * {@code net.minecraft.client.renderer.item.ItemModel}</b> 的自定义物品模型，
 * 并由它<b>自己</b>在 mod 总线上监听 {@code RegisterItemModelsEvent} 注册模型类型：
 * <pre>{@code
 *   MODEL_TYPE = full_funny:supernova_warhammer_emissive
 *   event.register(MODEL_TYPE, SupernovaWarhammerItemRenderer.Unbaked.MAP_CODEC);
 * }</pre>
 * 也就是说 1.21.1 里「用 BakedModel 包装打旗子」那一套，在 26.1.2 里由
 * 「items JSON 直接指定我们的模型类型」取代 —— <b>Java 侧不需要再有别处接线</b>。
 *
 * <h2>4. 还需要 K 组补的资源（唯一剩下的跨组事项）</h2>
 * <p>{@code assets/full_funny/items/supernova_warhammer.json} 里的 {@code "type"} 必须写成
 * {@code "full_funny:supernova_warhammer_emissive"}（字段与原版 {@code minecraft:model}
 * 完全一致：{@code model} / {@code transformation} / {@code tints}），
 * 否则原版会按普通物品模型烘焙，Light 面不会自发光。
 *
 * <p><b>PORT-TODO(26.1.2 物品模型系统重写)</b>：本类在 26.1.2 里<b>已经没有活要干</b> ——
 * 上面的 Java 接线全部迁到了 {@code SupernovaWarhammerItemRenderer} 自己身上
 * （它自带 {@code @EventBusSubscriber}），这里只留一个 {@link #ITEM_ID} 作对照：
 * 那个 id 曾经是「要打旗子的物品」，现在等价物是上面那个模型类型 id。
 * 之所以保留这个空壳类而不是删文件：26.1.2 的源码是<b>覆盖</b>式的（删掉 {@code src/mc2612}
 * 里的同名文件就会退回 {@code src/main} 里那份 1.21.1 实现、直接编译不过）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerClientEvents {

	/**
	 * 物品注册名（模型/贴图路径都跟它走）。26.1.2：{@code ResourceLocation} → {@link Identifier}。
	 *
	 * <p>它对应的模型类型 id 见 {@code SupernovaWarhammerItemRenderer.MODEL_TYPE}。
	 */
	private static final Identifier ITEM_ID = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_warhammer");

	private SupernovaWarhammerClientEvents() {
	}
}
