package full_funny.procedures;

import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.sounds.SoundSource;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.BlockPos;

import full_funny.init.FullFunnyModItems;
import full_funny.block.entity.GalacticAnvilBlockEntity;

/**
 * 右击银河砧时执行，共两条支路（都只在服务端跑）：
 * <ol>
 *   <li>用 3 瓶龙息修复砧内物品；</li>
 *   <li>用 3 瓶龙息把砧内重锤变成超新星巨锤。</li>
 * </ol>
 *
 * <p><b>注：</b>「重盘」已改为<b>工作台配方</b>（{@code minecraft:crafting_transmute}：
 * 沉重核心 + 下界合金飞盘，无序、保留附魔与全部组件），不再由银河砧转化产出，
 * 所以这里不再有重盘支路。
 *
 * <p>这里只允许服务端执行。服务端改完方块实体后，必须把方块实体数据同步给
 * 客户端，否则砧顶上的展示模型会一直停在旧物品（以前客户端也执行一遍，
 * 但客户端改的是本地方块实体，随后又被服务端的旧数据覆盖，所以看起来
 * “方块里的物品变了、上面的模型却没变”）。
 */
public class RightClickGalacticAnvilProcedure {
	public static void execute(LevelAccessor world, double x, double y, double z, Entity entity, double hitX, double hitY, double hitZ) {
		if (entity == null)
			return;
		// 只在逻辑服务端处理，避免客户端本地改完又被服务端数据覆盖。
		if (world.isClientSide())
			return;

		BlockPos pos = BlockPos.containing(x, y, z);
		if (!(world.getBlockEntity(pos) instanceof GalacticAnvilBlockEntity anvil))
			return;

		ItemStack held = entity instanceof LivingEntity living ? living.getMainHandItem() : ItemStack.EMPTY;
		ItemStack stored = anvil.getItem(0);

		// ---- 支路 1 / 2：龙息修复 · 重锤转超新星巨锤 ------------------------
		if (held.getItem() != Items.DRAGON_BREATH || held.getCount() < 3)
			return;
		if (stored.isEmpty())
			return;

		boolean creative = entity instanceof Player player && player.isCreative();

		if (stored.getDamageValue() > 0) {
			// ---- 修复：3 瓶龙息把砧内物品修满 ----
			if (entity instanceof Player player)
				player.closeContainer();
			if (!creative) {
				held.shrink(3);
				spawnBottles(world, hitX, hitY, hitZ, 3);
			}
			playRepairEffects(world, pos, true);
			stored.setDamageValue(0);
			anvil.setChanged();
			syncBlockInventoryToClients(world, pos);
			return;
		}

		// 已经处理过的物品不再重复消耗龙息。
		if (stored.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getBooleanOr("Moon", false))
			return;

		if (entity instanceof Player player)
			player.closeContainer();
		if (!creative) {
			held.shrink(3);
			spawnBottles(world, hitX, hitY, hitZ, 3);
		}
		playRepairEffects(world, pos, false);

		// 打上 Moon 标记（原逻辑就是这样，用于武器伤害判定）。
		CustomData.update(DataComponents.CUSTOM_DATA, stored, tag -> tag.putBoolean("Moon", true));

		if (stored.is(Items.MACE)) {
			// ---- 重锤 -> 超新星巨锤，保留附魔 / 自定义名称 / 描述 / 自定义数据 ----
			ItemStack hammer = new ItemStack(FullFunnyModItems.SUPERNOVA_WARHAMMER.get());
			hammer.setCount(1);
			copyComponent(stored, hammer, DataComponents.ENCHANTMENTS);
			copyComponent(stored, hammer, DataComponents.CUSTOM_NAME);
			copyComponent(stored, hammer, DataComponents.LORE);
			copyComponent(stored, hammer, DataComponents.CUSTOM_DATA);
			anvil.setItem(0, hammer);
		}

		anvil.setChanged();
		syncBlockInventoryToClients(world, pos);
	}

	private static <T> void copyComponent(ItemStack from, ItemStack to, net.minecraft.core.component.DataComponentType<T> type) {
		T value = from.get(type);
		if (value != null) {
			to.set(type, value);
		}
	}

	private static void spawnBottles(LevelAccessor world, double hitX, double hitY, double hitZ, int count) {
		if (!(world instanceof ServerLevel level))
			return;
		for (int i = 0; i < count; i++) {
			ItemEntity bottle = new ItemEntity(level, hitX, hitY, hitZ, new ItemStack(Items.GLASS_BOTTLE));
			bottle.setPickUpDelay(10);
			level.addFreshEntity(bottle);
		}
	}

	private static void playRepairEffects(LevelAccessor world, BlockPos pos, boolean repair) {
		double x = pos.getX() + 0.5;
		double y = pos.getY() + 0.5;
		double z = pos.getZ() + 0.5;
		if (world instanceof Level level) {
			if (!level.isClientSide()) {
				level.playSound(null, pos, BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.amethyst_block.place")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.BLOCKS, 3, 1);
			} else {
				level.playLocalSound(x, y, z, BuiltInRegistries.SOUND_EVENT.get(Identifier.parse("block.amethyst_block.place")).map(net.minecraft.core.Holder::value).orElse(null), SoundSource.BLOCKS, 3, 1, false);
			}
		}
		if (world instanceof ServerLevel level) {
			level.sendParticles(repair ? ParticleTypes.WITCH : ParticleTypes.PORTAL, x, y, z, 15, 0.5, 0.5, 0.5, 0.08);
		}
	}

	/**
	 * 服务端改完银河砧物品后：标记保存，并把方块实体更新包广播给附近的客户端，
	 * 让展示在砧顶的物品模型立刻换成新物品。
	 */
	private static void syncBlockInventoryToClients(LevelAccessor world, BlockPos pos) {
		if (!(world instanceof ServerLevel serverLevel))
			return;
		if (world.getBlockEntity(pos) instanceof GalacticAnvilBlockEntity blockEntity) {
			blockEntity.setChanged();
			ClientboundBlockEntityDataPacket packet = blockEntity.getUpdatePacket();
			if (packet != null) {
				for (ServerPlayer player : serverLevel.players()) {
					if (player.connection != null
							&& player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) < 64.0D * 64.0D) {
						player.connection.send(packet);
					}
				}
			}
		}
	}

}
