package full_funny.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModSounds;
import full_funny.util.DiscOrbit;
import full_funny.util.SculkDiscTraits;

/**
 * 客户端 → 服务端：<b>切换飞盘 / 三叉戟的环绕形态</b>。
 *
 * <p>触发方式：
 * <ul>
 *   <li>手持时 <b>Shift + Ctrl + 右键</b>（{@code OrbitGestureClient}）；</li>
 *   <li>物品栏里 <b>Shift + Ctrl + 右键那一格</b>（{@code OrbitInventoryToggleClient}）。</li>
 * </ul>
 *
 * <p>包里只带一个背包槽号，服务端自己取那一格的物品栈再判断：
 * 有忠诚 / 是飞盘或三叉戟才切换，已经环绕的收回，否则尝试部署（点数不够会静默失败）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record OrbitToggleMessage(int slot) implements CustomPacketPayload {

	public static final Type<OrbitToggleMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "orbit_toggle"));

	public static final StreamCodec<FriendlyByteBuf, OrbitToggleMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.slot()),
			buf -> new OrbitToggleMessage(buf.readVarInt()));

	@Override
	public Type<OrbitToggleMessage> type() {
		return TYPE;
	}

	public static void handle(OrbitToggleMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			int slot = message.slot();
			if (slot < 0 || slot >= player.getInventory().getContainerSize()) {
				// 客户端给不出可信的背包索引（创造模式物品栏等界面），
				// 退化为「在背包里找那枚带 orbit_deployed 或第一个可环绕的物品」。
				slot = resolveSlotFallback(player);
				if (slot < 0) {
					return;
				}
			}
			ItemStack stack = player.getInventory().getItem(slot);
			if (!DiscOrbit.canOrbit(player, stack) && !DiscOrbit.isDeployed(stack)) {
				return;
			}
			boolean deployed = DiscOrbit.isDeployed(stack);
			boolean ok;
			if (deployed) {
				ok = DiscOrbit.recall(player, stack);
			} else {
				// ★ 玩家要求：末影飞盘在水中无法切换到跟随形态。
				if (player.isInWater() && full_funny.util.EnderDiscTraits.isEnderDisc(stack)) {
					return;
				}
				ok = DiscOrbit.tryDeploy(player, stack);
			}
			// ★ 吞掉同一刻可能到达的 use()：切换手势是 Shift+Ctrl+右键，
			//   Ctrl 不会同步到服务端，只能靠这个标记告诉物品「这一下不是投掷」。
			DiscOrbit.markToggleJustNow(player);
			if (ok && player.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
				// ★ 形态切换音效。
				//   ★ 注意 deployed 是<b>切换前</b>的状态：true = 这次是「收回」，false = 这次是「进入跟随」。
				//   原来「进入跟随」复用了 DISC_RETURN，而<b>字幕取自音效事件自身的 subtitle 键</b>
				//   （播放时改不了），于是切到跟随模式时字幕显示成「飞盘：返回」（玩家报的问题）。
				//   现在进入跟随走专属事件 DISC_FOLLOW：音色不变，字幕变成「飞盘：跟随」。
				serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
						deployed
								? net.minecraft.sounds.SoundEvents.ITEM_PICKUP
								: FullFunnyModSounds.DISC_FOLLOW.get(),
						net.minecraft.sounds.SoundSource.PLAYERS, 0.7F, deployed ? 1.4F : 1.1F);
			}
			SculkDiscTraits.syncSlot(player, slot);
		});
	}

	/**
	 * 客户端没能给出可信背包索引时，自己在背包里找那一枚。
	 *
	 * <p>优先找<b>已部署</b>的（这样收回一定成功），找不到再找第一枚可环绕的物品
	 * （带忠诚的飞盘 / 重盘 / 幽匿盘 / 三叉戟）。
	 */
	private static int resolveSlotFallback(ServerPlayer player) {
		var inventory = player.getInventory();
		int firstOrbitable = -1;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack candidate = inventory.getItem(i);
			if (candidate.isEmpty()) {
				continue;
			}
			if (DiscOrbit.isDeployed(candidate)) {
				return i;
			}
			if (firstOrbitable < 0 && DiscOrbit.canOrbit(player, candidate)) {
				firstOrbitable = i;
			}
		}
		return firstOrbitable;
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, OrbitToggleMessage::handle);
	}
}
