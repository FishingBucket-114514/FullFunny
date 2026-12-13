package full_funny.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import full_funny.FullFunnyMod;
import full_funny.util.SculkDiscTraits;

/**
 * 客户端 → 服务端：<b>切换幽匿飞盘的「击杀效果」形态</b>（spread 开 / 关）。
 *
 * <p>手势约定（玩家要求，三套手势互不重叠）：
 * <ul>
 *   <li><b>非 GUI 的 Ctrl + 右键</b> ⇒ 切击杀效果形态（就是本包）；</li>
 *   <li><b>物品栏内的 Ctrl + 右键</b> ⇒ 切进度条 / 耐久条的显示；</li>
 *   <li><b>Shift + Ctrl + 右键</b> ⇒ 切跟随模式（交给 {@link full_funny.util.DiscOrbit}）。</li>
 * </ul>
 *
 * <p>为什么必须走网络：{@code full_funny:sculk_spread} 是物品组件，改它属于服务端权威数据，
 * 客户端单边修改会被下一次同步覆盖，所以只发「哪只手」，由服务端改并回同步。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public record SculkSpreadToggleMessage(int hand) implements CustomPacketPayload {

	public static final Type<SculkSpreadToggleMessage> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "sculk_spread_toggle"));

	public static final StreamCodec<FriendlyByteBuf, SculkSpreadToggleMessage> STREAM_CODEC = StreamCodec.of(
			(buf, msg) -> buf.writeVarInt(msg.hand()),
			buf -> new SculkSpreadToggleMessage(buf.readVarInt()));

	@Override
	public Type<SculkSpreadToggleMessage> type() {
		return TYPE;
	}

	public static void handle(SculkSpreadToggleMessage message, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			if (!(player.level() instanceof ServerLevel level)) {
				return;
			}
			InteractionHand hand = message.hand() == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
			ItemStack stack = player.getItemInHand(hand);
			if (!SculkDiscTraits.isSculkDisc(stack)) {
				return;
			}
			// 打个标记：让同一刻的 use() 不要去发射飞盘
			SculkDiscTraits.markToggleJustNow(player);
			boolean spread = !SculkDiscTraits.isSpread(stack);
			SculkDiscTraits.setSpread(stack, spread);

			int slot = hand == InteractionHand.MAIN_HAND
					? player.getInventory().getSelectedSlot()
					: net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND;
			SculkDiscTraits.syncSlot(player, slot);

			level.playSound(null, player.getX(), player.getY(), player.getZ(),
					spread ? SoundEvents.SCULK_CATALYST_BLOOM : SoundEvents.SCULK_BLOCK_CHARGE,
					SoundSource.PLAYERS, 0.8F, spread ? 0.7F : 1.4F);
		});
	}

	@SubscribeEvent
	public static void register(RegisterPayloadHandlersEvent event) {
		event.registrar(FullFunnyMod.MODID).playToServer(TYPE, STREAM_CODEC, SculkSpreadToggleMessage::handle);
	}
}
