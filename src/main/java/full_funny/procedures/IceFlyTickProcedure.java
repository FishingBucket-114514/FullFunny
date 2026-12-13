package full_funny.procedures;

import net.minecraft.world.level.GameType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.Minecraft;

import full_funny.entity.IceEntity;

public class IceFlyTickProcedure {
	public static void execute(Entity entity, Entity immediatesourceentity) {
		if (entity == null || immediatesourceentity == null)
			return;
		
		if (!immediatesourceentity.getPersistentData().getBooleanOr("Checking", false)) {
			immediatesourceentity.getPersistentData().putBoolean("Checking", true);
			
			// 获取发射者的副手物品
			ItemStack offhandItem = entity instanceof LivingEntity _livEnt ? _livEnt.getOffhandItem() : ItemStack.EMPTY;
			
			// 修改的空检测：副手是方块类型，或者是龙息、回响碎片
			if (offhandItem.getItem() instanceof BlockItem || offhandItem.getItem() == Items.DRAGON_BREATH || offhandItem.getItem() == Items.ECHO_SHARD) {
				// 注意：这里【不再消耗】副手物品。
				// 消耗统一由发射流程（IceUseMixinProcedureProcedure）在发射瞬间扣一次 ——
				// 否则多重射击会按"每发"扣 3 次，而且发射时就扣了、这里根本读不到。
				// 这段读取保留作为兜底：只有"SubBlock 还没被设置"的弹射物才走这里。
				if (immediatesourceentity instanceof IceEntity ice) {
					if (ice.getSubBlock().isEmpty()) {
						ice.setSubBlock(offhandItem);
					}
				} else if (!immediatesourceentity.getPersistentData().contains("SubBlock")) {
					immediatesourceentity.getPersistentData().put("SubBlock", ItemStack.OPTIONAL_CODEC
							.encodeStart(immediatesourceentity.level().registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), offhandItem).getOrThrow());
				}
			}
		}
	}

	private static GameType getEntityGameType(Entity entity) {
		if (entity instanceof ServerPlayer serverPlayer) {
			return serverPlayer.gameMode.getGameModeForPlayer();
		} else if (entity instanceof Player player && player.level().isClientSide()) {
			PlayerInfo playerInfo = Minecraft.getInstance().getConnection().getPlayerInfo(player.getGameProfile().id());
			if (playerInfo != null)
				return playerInfo.getGameMode();
		}
		return null;
	}
}