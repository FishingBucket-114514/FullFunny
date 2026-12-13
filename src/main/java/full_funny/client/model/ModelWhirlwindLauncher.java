package full_funny.client.model;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.resources.Identifier;

/**
 * Blockbench 5.2.1 导出的「旋风发射器」原始模型（未做任何几何修改）。
 *
 * <h2>26.1.2 移植点（三处，全部在类头）</h2>
 * <ol>
 *   <li><b>类型参数换了上界</b>：{@code EntityModel<T extends Entity>} →
 *       {@code EntityModel<T extends EntityRenderState>}（EntityModel.java:13）。
 *       26.1.2 的实体渲染是「先 extract 渲染状态、再 submit」，模型拿到的是
 *       {@code EntityRenderState}，不再是 {@code Entity}。</li>
 *   <li><b>构造函数必须调 {@code super(root)}</b>：{@code EntityModel} 在 26.1.2 里
 *       <b>没有无参构造</b>了，只有 {@code EntityModel(ModelPart)} 与
 *       {@code EntityModel(ModelPart, Function<Identifier, RenderType>)} 两个
 *       （EntityModel.java:16-22）。不传就等于把根节点丢了（模型画不出来）。
 *       这里用单参版本，默认渲染类型是 {@code RenderTypes::entityCutout}。</li>
 *   <li><b>删掉了 {@code renderToBuffer} 覆写</b>：26.1.2 的
 *       {@code Model#renderToBuffer(PoseStack, VertexConsumer, int, int, int)} 已是
 *       <b>{@code final}</b>（Model.java:38-44），覆写会直接编译失败
 *       （「cannot override final method」）。它的默认实现就是
 *       {@code this.root().render(...)} = 递归画完所有子孙，与本类原来逐行画
 *       {@code wind_top / wind_middle / wind_bottom / block} 四块<b>完全等价</b>
 *       （四块都是根节点的直接子级），所以删掉覆写不丢任何东西。</li>
 * </ol>
 *
 * <p>除此之外的内容（贴图偏移、立方体尺寸、{@code PartPose}、贴图尺寸 128x128）
 * 与导出文件逐字相同；26.1.2 的 {@code MeshDefinition} / {@code PartDefinition} /
 * {@code CubeListBuilder} / {@code LayerDefinition} API 与 1.21.1 一致，无需改动。
 *
 * <p>注：本类只用于在 {@code FullFunnyModModels} 里注册模型层
 * （{@code ModelWhirlwindLauncher.LAYER_LOCATION} + {@code ::createBodyLayer}），
 * 真正的渲染走 {@link WhirlwindLauncherModel}。
 */
public class ModelWhirlwindLauncher<T extends EntityRenderState> extends EntityModel<T> {
	// This layer location should be baked with EntityRendererProvider.Context in
	// the entity renderer and passed into this model's constructor
	public static final ModelLayerLocation LAYER_LOCATION = new ModelLayerLocation(Identifier.fromNamespaceAndPath("full_funny", "model_whirlwind_launcher"), "main");
	public final ModelPart wind_top;
	public final ModelPart wind_middle;
	public final ModelPart wind_bottom;
	public final ModelPart block;

	public ModelWhirlwindLauncher(ModelPart root) {
		// 26.1.2：EntityModel 没有无参构造，必须把根节点交给父类（父类还要用它算 allParts）。
		super(root);
		this.wind_top = root.getChild("wind_top");
		this.wind_middle = root.getChild("wind_middle");
		this.wind_bottom = root.getChild("wind_bottom");
		this.block = root.getChild("block");
	}

	public static LayerDefinition createBodyLayer() {
		MeshDefinition meshdefinition = new MeshDefinition();
		PartDefinition partdefinition = meshdefinition.getRoot();
		PartDefinition wind_top = partdefinition.addOrReplaceChild("wind_top", CubeListBuilder.create().texOffs(105, 57).addBox(-2.5F, -8.0F, -2.5F, 5.0F, 8.0F, 5.0F, new CubeDeformation(0.0F)).texOffs(0, 0)
				.addBox(-9.0F, -8.0F, -9.0F, 18.0F, 8.0F, 18.0F, new CubeDeformation(0.0F)).texOffs(6, 6).addBox(-6.0F, -8.0F, -6.0F, 12.0F, 8.0F, 12.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 11.0F, 0.0F));
		PartDefinition wind_middle = partdefinition.addOrReplaceChild("wind_middle", CubeListBuilder.create().texOffs(74, 28).addBox(-6.0F, -6.0F, -6.0F, 12.0F, 6.0F, 12.0F, new CubeDeformation(0.0F)).texOffs(78, 32)
				.addBox(-4.0F, -6.0F, -4.0F, 8.0F, 6.0F, 8.0F, new CubeDeformation(0.0F)).texOffs(49, 71).addBox(-2.5F, -6.0F, -2.5F, 5.0F, 6.0F, 5.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 17.0F, 0.0F));
		PartDefinition wind_bottom = partdefinition.addOrReplaceChild("wind_bottom", CubeListBuilder.create().texOffs(1, 83).addBox(-2.5F, -7.0F, -2.5F, 5.0F, 7.0F, 5.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 24.0F, 0.0F));
		PartDefinition block = partdefinition.addOrReplaceChild("block", CubeListBuilder.create().texOffs(80, 104).addBox(-6.0F, -26.0F, -6.0F, 12.0F, 12.0F, 12.0F, new CubeDeformation(0.0F)), PartPose.offset(0.0F, 24.0F, 0.0F));
		return LayerDefinition.create(meshdefinition, 128, 128);
	}

	/**
	 * 26.1.2：入口参数从 6 个（实体 + 五个浮点）变成 1 个渲染状态。
	 * 本类不做任何动画（原始导出的方法体本来就是空的），只把父类默认的
	 * {@code resetPose()} 保留下来。
	 */
	@Override
	public void setupAnim(T state) {
		super.setupAnim(state);
	}
}
