package full_funny.client.particle;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 超新星巨锤击杀特效：一个始终面向玩家的圆形光团（粒子 atlas 贴图）。
 *
 * <p>寿命每次随机 1.26–1.33 秒；半径 0–0.45 缓出展开、保持、缓出收缩；
 * 贴图绕自身中心 1.75 秒一圈。
 *
 * <p><b>26.1.2 移植</b>：{@code TextureSheetParticle} 已并入
 * {@link SingleQuadParticle}（渲染改成「先 extract 出
 * {@link QuadParticleRenderState} 再统一提交」），原来的自定义
 * {@code ParticleRenderType} + {@code RenderSystem} 立即模式状态
 * 换成了 {@link SupernovaParticlePipelines} 里的两条 {@code RenderPipeline}。
 */
@OnlyIn(Dist.CLIENT)
public class SupernovaKillParticle extends SingleQuadParticle {

	private static final float EXPAND_SECONDS = 0.25F;
	private static final float SHRINK_SECONDS = 0.25F;
	private static final float MIN_LIFE_SECONDS = 1.26F;
	private static final float MAX_LIFE_SECONDS = 1.33F;
	private static final int MAX_LIFETIME_TICKS = 30;
	private static final float MAX_RADIUS = 0.65F;
	private static final float ROLL_PER_TICK = (float) (Math.PI * 2.0D / 35.0D);

	private final double centerX;
	private final double centerY;
	private final double centerZ;
	private final long startNanos;
	private final float lifeSeconds;

	public static SupernovaParticleProvider provider(SpriteSet spriteSet) {
		return new SupernovaParticleProvider(spriteSet);
	}

	public static class SupernovaParticleProvider implements ParticleProvider<SimpleParticleType> {
		private final SpriteSet spriteSet;

		public SupernovaParticleProvider(SpriteSet spriteSet) {
			this.spriteSet = spriteSet;
		}

		@Override
		public Particle createParticle(SimpleParticleType type, ClientLevel level, double x, double y, double z,
				double vx, double vy, double vz, RandomSource random) {
			return new SupernovaKillParticle(level, x, y, z, this.spriteSet);
		}
	}

	private SupernovaKillParticle(ClientLevel level, double x, double y, double z, SpriteSet spriteSet) {
		// 原来是先 super(...) 再 setSprite(spriteSet.get(0, 1))：
		// 26.1.2 的 SingleQuadParticle 构造器必须带贴图，等价于原来的「第 0 帧贴图」。
		// ★ 开光影时改用第 1 张「硬边 alpha」贴图：GLOW_ONLY_LAYER 是不透明层，
		//   软边贴图会变成带噪点的黑方框；alpha 只有 0/255 的版本才能被光影的
		//   cutout 分组正确丢弃透明像素。
		var sprite = SupernovaParticlePipelines.shadersInUse()
				? spriteSet.get(1, 1)
				: spriteSet.get(0, 1);
		super(level, x, y, z, sprite);
		this.centerX = x;
		this.centerY = y;
		this.centerZ = z;
		this.startNanos = System.nanoTime();
		this.lifeSeconds = MIN_LIFE_SECONDS
				+ this.random.nextFloat() * (MAX_LIFE_SECONDS - MIN_LIFE_SECONDS);
		this.lifetime = MAX_LIFETIME_TICKS;
		this.gravity = 0.0F;
		this.hasPhysics = false;
		this.xd = 0.0D;
		this.yd = 0.0D;
		this.zd = 0.0D;
		this.alpha = 1.0F;
		this.setColor(1.0F, 1.0F, 1.0F);
		this.quadSize = 0.0F;
	}

	@Override
	public void tick() {
		this.age++;
		if (this.age >= MAX_LIFETIME_TICKS) {
			this.remove();
			return;
		}
		this.xo = this.x;
		this.yo = this.y;
		this.zo = this.z;
		this.setPos(this.centerX, this.centerY, this.centerZ);
		this.oRoll = this.roll;
		this.roll += ROLL_PER_TICK;
	}

	/**
	 * 26.1.2 的渲染入口：原 {@code render(VertexConsumer, Camera, float)}。
	 * 每帧先把「是否被方块挡住」「当前半径 / alpha」算进粒子状态，
	 * 再交给父类把四边形写进 {@link QuadParticleRenderState}。
	 */
	@Override
	public void extract(QuadParticleRenderState particleTypeRenderState, Camera camera, float partialTick) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level != null && minecraft.player != null) {
			Vec3 from = camera.position();
			Vec3 to = new Vec3(this.centerX, this.centerY, this.centerZ);
			HitResult hit = minecraft.level.clip(new ClipContext(from, to,
					ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, minecraft.player));
			if (hit.getType() != HitResult.Type.MISS
					&& hit.getLocation().distanceToSqr(from) < from.distanceToSqr(to) - 1.0E-4D) {
				this.quadSize = 0.0F;
				return;
			}
		}

		float elapsed = (System.nanoTime() - this.startNanos) / 1.0E9F;
		this.alpha = Math.min(1.0F, elapsed / 0.08F);
		float radius;
		if (elapsed <= EXPAND_SECONDS) {
			float p = Math.max(0.0F, elapsed / EXPAND_SECONDS);
			radius = MAX_RADIUS * easeOut(p);
		} else if (elapsed <= this.lifeSeconds - SHRINK_SECONDS) {
			radius = MAX_RADIUS;
		} else if (elapsed < this.lifeSeconds) {
			float p = (elapsed - (this.lifeSeconds - SHRINK_SECONDS)) / SHRINK_SECONDS;
			radius = MAX_RADIUS * (1.0F - p * p);
		} else {
			radius = 0.0F;
		}
		this.quadSize = radius * 2.0F;
		// 原来这里还要 setShader / setShaderTexture / setShaderColor：26.1.2 里
		// 着色器与图集由 Layer 携带的管线绑定，顶点色（含 alpha）已经在
		// SingleQuadParticle 里按 rCol/gCol/bCol/alpha 打包成 ARGB。
		super.extract(particleTypeRenderState, camera, partialTick);
	}

	private static float easeOut(float p) {
		float inv = 1.0F - p;
		return 1.0F - inv * inv * inv;
	}

	@Override
	protected int getLightCoords(float partialTick) {
		return LightCoordsUtil.FULL_BRIGHT;
	}

	@Override
	public SingleQuadParticle.Layer getLayer() {
		// 开光影：换成「不透明 + 只发光」的层。
		// 原因：世界粒子是按半透明通道 / 材质分组交给光影的，我们的粒子名不在光影包的
		// block/item/entity.properties 里 ⇒ 材质 ID = 0，DERCODE 的 gbuffers_textured 会
		// 用它自己的材质判断（蓝底 + 软边会命中 albedo.a < 0.1 那一支）把粒子 discard 掉，
		// 于是开光影就看不到击杀光团。不透明 + 只有 alpha 0/1 的贴图能避开那条判断。
		if (SupernovaParticlePipelines.shadersInUse()) {
			return SupernovaParticlePipelines.GLOW_ONLY_LAYER;
		}
		// 原版：第一人称下手持物品/手臂已经写入深度，开启深度测试，粒子才会被手正确遮住，
		// 不会再盖到玩家手持物品上。其它视角保持原来的无深度测试行为。
		return Minecraft.getInstance().options.getCameraType().isFirstPerson()
				? SupernovaParticlePipelines.GLOW_WITH_DEPTH_TEST_LAYER
				: SupernovaParticlePipelines.GLOW_NO_DEPTH_TEST_LAYER;
	}
}
