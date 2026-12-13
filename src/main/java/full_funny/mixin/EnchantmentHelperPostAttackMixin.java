package full_funny.mixin;

import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import full_funny.util.HeavyMaceReference;

/**
 * <b>「重锤借用超新星巨锤附魔」的 post-attack 补发点。</b>
 *
 * <p>挂在原版 {@link EnchantmentHelper#doPostAttackEffectsWithItemSource} 的<b>尾部</b>：
 * 原版在这里按「实际手持武器」的附魔结算命中后效果（风爆就是这条路），
 * 手里的原版重锤自己没有风爆 ⇒ 什么都放不出来。
 * 本 mixin 在原版结算完之后，检查 {@link HeavyMaceReference} 里有没有
 * 「这次借用击杀的存单」（死亡事件存的），有就按<b>借来的更高等级</b>补一次。
 *
 * <h3>为什么选这个注入点</h3>
 * {@code Player.attack} 的顺序是：{@code target.hurt()}（死亡事件在其中触发，不能在那里放
 * 效果 —— 玩家刚被弹起就会被紧随其后的 {@code MaceItem#hurtEnemy} 清掉 Y 速度）→
 * {@code hurtEnemy} → <b>这里的 post-attack 结算</b>（{@code fallDistance} 还没被
 * {@code postHurtEnemy} 重置，风爆「摔落 ≥ 1.5」的条件仍成立）→ {@code postHurtEnemy}。
 * 也就是说：这是「既在清速度之后、又在重置摔落距离之前」的唯一窗口。
 *
 * <h3>26.1.2 核对</h3>
 * 方法名与描述符<b>一字未变</b>：
 * {@code EnchantmentHelper#doPostAttackEffectsWithItemSource(ServerLevel, Entity, DamageSource, @Nullable ItemStack)}
 * （{@code build2612/src2612/net/minecraft/world/item/enchantment/EnchantmentHelper.java:240}）。
 * 唯一要改的是 {@code @Nullable} 的来源：26.1.2 的 Minecraft 已整体从 {@code org.jspecify.annotations.Nullable}
 * 换成 {@code org.jspecify.annotations.Nullable}（原版自己这个方法用的就是它）。
 *
 * <h3>安全性</h3>
 * {@link HeavyMaceReference#applyStashedPostAttackIfKilled} 内部会核对
 * 「存单存在 / 受害者就是存单里的死者 / 死者确实死了」三条，任何一条不满足都直接返回 ——
 * 平时（没借用、或拿超新星巨锤本体）这个 mixin 是纯空转，一次 {@code Map.get} 的开销。
 */
@Mixin(EnchantmentHelper.class)
public abstract class EnchantmentHelperPostAttackMixin {

	@Inject(method = "doPostAttackEffectsWithItemSource", at = @At("TAIL"))
	private static void snw$onPostAttackEffects(ServerLevel level, Entity entity, DamageSource damageSource,
			@Nullable ItemStack itemSource, CallbackInfo callbackInfo) {
		if (!(damageSource.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		HeavyMaceReference.applyStashedPostAttackIfKilled(player, entity, damageSource, itemSource);
	}
}
