package full_funny.client.particle;

import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.api.distmarker.Dist;

import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.RandomSource;

/**
 * 冻结粒子的 MCreator 原生实现。
 *
 * <p><b>26.1.2 移植</b>：{@code TextureSheetParticle} → {@link SingleQuadParticle}；
 * {@code ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT} → {@link #getLayer()} 返回
 * {@code SingleQuadParticle.Layer.TRANSLUCENT}；{@code ParticleProvider#createParticle}
 * 多了 {@code RandomSource} 参数（随机源统一由 {@code ParticleEngine} 传入）。
 */
@OnlyIn(Dist.CLIENT)
public class FreezingParticle extends SingleQuadParticle {
	public static FreezingParticleProvider provider(SpriteSet spriteSet) {
		return new FreezingParticleProvider(spriteSet);
	}

	public static class FreezingParticleProvider implements ParticleProvider<SimpleParticleType> {
		private final SpriteSet spriteSet;

		public FreezingParticleProvider(SpriteSet spriteSet) {
			this.spriteSet = spriteSet;
		}

		@Override
		public Particle createParticle(SimpleParticleType typeIn, ClientLevel worldIn, double x, double y, double z, double xSpeed, double ySpeed, double zSpeed,
				RandomSource random) {
			return new FreezingParticle(worldIn, x, y, z, xSpeed, ySpeed, zSpeed, this.spriteSet);
		}
	}

	private final SpriteSet spriteSet;
	private float angularVelocity;
	private float angularAcceleration;

	protected FreezingParticle(ClientLevel world, double x, double y, double z, double vx, double vy, double vz, SpriteSet spriteSet) {
		// 26.1.2 的 SingleQuadParticle 构造器必须带贴图：先给第 0 帧，
		// 下面照旧用 setSpriteFromAge(spriteSet) 覆盖成按年龄取帧。
		super(world, x, y, z, spriteSet.get(0, 1));
		this.spriteSet = spriteSet;
		this.setSize(0.2f, 0.2f);
		this.lifetime = (int) Math.max(1, 7 + (this.random.nextInt(4) - 2));
		this.gravity = 0.6f;
		this.hasPhysics = true;
		this.xd = vx * 1;
		this.yd = vy * 1;
		this.zd = vz * 1;
		this.angularVelocity = 0.05f;
		this.angularAcceleration = 0.02f;
		this.setSpriteFromAge(spriteSet);
	}

	@Override
	public SingleQuadParticle.Layer getLayer() {
		// 对应 1.21.1 的 ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT。
		return SingleQuadParticle.Layer.TRANSLUCENT;
	}

	@Override
	public void tick() {
		super.tick();
		this.oRoll = this.roll;
		this.roll += this.angularVelocity;
		this.angularVelocity += this.angularAcceleration;
		if (!this.removed) {
			this.setSprite(this.spriteSet.get((this.age / 6) % 1 + 1, 1));
		}
	}
}
