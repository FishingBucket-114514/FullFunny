package full_funny.procedures;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import full_funny.init.FullFunnyModParticleTypes;

/**
 * 超新星巨锤击杀特效。
 *
 * <p>在死亡生物脚底 +0.5 格处生成一个面向玩家的圆形光团：
 * 寿命随机 1.26–1.33 秒，半径 0–0.45 格缓出展开，最后 0.25 秒缓出收缩。
 */
public final class SupernovaWarhammerKillEffect {

	private SupernovaWarhammerKillEffect() {
	}

	public static void spawn(ServerLevel level, Entity victim) {
		double x = victim.getX();
		double z = victim.getZ();
		double y = victim.getY() + 1D;
		level.sendParticles(FullFunnyModParticleTypes.SUPERNOVA_KILL.get(),
				x, y, z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
	}
}
