package full_funny.client.particle;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

import full_funny.entity.WhirlwindLauncherFiring;

/**
 * 超新星巨锤的「冲击环碎片」：环面上的一颗光点，带<b>径向初速度</b>，
 * 靠摩擦衰减从环心自然滑到配置半径 —— 一次生成就是一整圈扩散的环。
 *
 * <p><b>为什么不用原版 dust 逐刻铺帧</b>：dust 的寿命是随机的 8–44 刻（×粒径），
 * 而冲击环每刻铺一帧、14 刻才扩到满半径 —— 上一帧的点还没死，下一帧又在更大半径铺新点，
 * 几十代点同场叠加，观感是<b>一坨实心渐变圆盘</b>而不是环（游戏降到 1 刻/秒时尤其灾难）。
 * 改成「一代粒子自带速度」后，场上永远只有一圈，环随扩散变稀、自然消散。
 *
 * <p><b>颜色</b>：按初速度方向（= 这颗点在圆周上的方位角）取
 * {@link WhirlwindLauncherFiring#SUPERNOVA_RING_COLOR_A} ↔
 * {@link WhirlwindLauncherFiring#SUPERNOVA_RING_COLOR_B} 的余弦渐变，
 * 整圈连起来就是「FFE4AE → FF8FDE → FFE4AE」的双色循环。
 *
 * <p><b>运动</b>：服务端按「摩擦 {@link #FRICTION}、寿命 {@link #LIFETIME_TICKS} 内
 * 恰好滑到目标半径」反出初速度（见服务端 {@code WhirlwindLauncherFiring#supernovaRing}）；
 * 这里只负责照着惯性滑行 + 末端淡出。全程 FULL_BRIGHT，渐变色在暗处也看得清。
 *
 * <p><b>26.1.2 移植</b>：{@code TextureSheetParticle} → {@link SingleQuadParticle}，
 * {@code getRenderType()}/{@code ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT}
 * → {@link #getLayer()} 返回 {@code SingleQuadParticle.Layer.TRANSLUCENT}（同为半透明粒子图集）。
 */
@OnlyIn(Dist.CLIENT)
public class SupernovaRingParticle extends SingleQuadParticle {

	/** 与服务端 {@code SUPERNOVA_RING_FRICTION} 保持一致：决定滑行距离。 */
	private static final float FRICTION = 0.9F;
	/** 扩散动画总长（刻）：与服务端 {@code SUPERNOVA_RING_TRAVEL_TICKS} 保持一致。 */
	private static final int LIFETIME_TICKS = 14;
	/** 淡出占用的刻数。 */
	private static final int FADE_TICKS = 4;
	/** 光点满粒径（格）：比 dust（≈0.1）大一圈，环才看得清。 */
	private static final float QUAD_SIZE = 0.16F;

	public static SupernovaRingProvider provider(SpriteSet spriteSet) {
		return new SupernovaRingProvider(spriteSet);
	}

	public static class SupernovaRingProvider implements ParticleProvider<SimpleParticleType> {
		private final SpriteSet spriteSet;

		public SupernovaRingProvider(SpriteSet spriteSet) {
			this.spriteSet = spriteSet;
		}

		@Override
		public Particle createParticle(SimpleParticleType type, ClientLevel level, double x, double y, double z,
				double vx, double vy, double vz, RandomSource random) {
			return new SupernovaRingParticle(level, x, y, z, vx, vy, vz, this.spriteSet);
		}
	}

	private SupernovaRingParticle(ClientLevel level, double x, double y, double z,
			double vx, double vy, double vz, SpriteSet spriteSet) {
		// 原来是 super(level, x, y, z) + 末尾 setSprite(spriteSet.get(0, 1))：
		// 26.1.2 的构造器要贴图，直接传同一帧（第 0 帧）。
		super(level, x, y, z, spriteSet.get(0, 1));
		this.lifetime = LIFETIME_TICKS;
		this.gravity = 0.0F;
		this.friction = FRICTION;
		this.hasPhysics = false;
		// 初速度就是服务端算好的「径向滑行速度」，原样照收（不走 dust 那套 ×0.1）。
		this.xd = vx;
		this.yd = vy;
		this.zd = vz;
		this.alpha = 1.0F;
		this.quadSize = 0.0F;
		float[] color = colorAt(vx, vz);
		this.setColor(color[0], color[1], color[2]);
	}

	/** 按圆周方位角取双色渐变：angle 0 → A，半圈 → B，整圈回到 A。 */
	private static float[] colorAt(double vx, double vz) {
		double angle = Math.atan2(vz, vx);
		double mix = 0.5D - 0.5D * Math.cos(angle * 2.0D);
		return new float[] {
				Mth.lerp((float) mix, chanR(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_A),
						chanR(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_B)) / 255.0F,
				Mth.lerp((float) mix, chanG(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_A),
						chanG(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_B)) / 255.0F,
				Mth.lerp((float) mix, chanB(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_A),
						chanB(WhirlwindLauncherFiring.SUPERNOVA_RING_COLOR_B)) / 255.0F };
	}

	private static int chanR(int rgb) {
		return (rgb >> 16) & 0xFF;
	}

	private static int chanG(int rgb) {
		return (rgb >> 8) & 0xFF;
	}

	private static int chanB(int rgb) {
		return rgb & 0xFF;
	}

	@Override
	public void tick() {
		super.tick();
		// 起手两刻从 0 涨到满粒径（「炸开」的顿感），末端随 alpha 一起消散。
		float fadeIn = Math.min(1.0F, this.age / 2.0F);
		float fadeOut = Math.min(1.0F, (float) (LIFETIME_TICKS - this.age) / FADE_TICKS);
		this.quadSize = QUAD_SIZE * fadeIn;
		this.alpha = fadeOut;
	}

	@Override
	protected int getLightCoords(float partialTick) {
		return LightCoordsUtil.FULL_BRIGHT;
	}

	@Override
	public SingleQuadParticle.Layer getLayer() {
		// 对应 1.21.1 的 ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT。
		return SingleQuadParticle.Layer.TRANSLUCENT;
	}
}
