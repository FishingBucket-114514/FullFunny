package full_funny.block;

import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.Containers;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;

import java.util.function.Function;

import io.netty.buffer.Unpooled;

import full_funny.world.inventory.GalacticAnvil1Menu;

import full_funny.procedures.RightClickGalacticAnvilProcedure;

import full_funny.block.entity.GalacticAnvilBlockEntity;

import com.mojang.serialization.MapCodec;

public class GalacticAnvilBlock extends FallingBlock implements EntityBlock {
	/**
	 * 26.1.2：{@code DirectionProperty} 这个类被删了，方向属性统一用
	 * {@code EnumProperty<Direction>}（{@code HorizontalDirectionalBlock.FACING} 现在就是
	 * {@code BlockStateProperties.HORIZONTAL_FACING}）。属性名仍是 {@code facing}，
	 * 取值集合仍是水平四方向，方块状态存档格式不变。
	 */
	public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
	// 26.1.2：getShapeForEachState(...) 的返回类型从 ImmutableMap 改成了 Function<BlockState, VoxelShape>
	// （内部仍是一张不可变映射，只是对外只暴露 apply）。取形状处相应改成 shapes.apply(state)。
	private final Function<BlockState, VoxelShape> shapes = this.makeShapes();
	public static final MapCodec<GalacticAnvilBlock> CODEC = simpleCodec(GalacticAnvilBlock::new);

	public MapCodec<GalacticAnvilBlock> codec() {
		return CODEC;
	}

	/**
	 * 26.1.2：方块 id 必须在构造之前写进 {@code BlockBehaviour.Properties}
	 * （{@code BlockBehaviour} 构造期就会取 {@code effectiveDescriptionId()}，
	 * 里面是 {@code requireNonNull(id, "Block id not set")}），
	 * 所以构造函数改成接收 properties；原本的属性链整体搬到了
	 * {@link full_funny.init.FullFunnyModBlocks} 的注册 lambda 里
	 * （与 MCreator 26.1.2 生成物、原版 {@code Blocks} 的形状一致）。
	 * 属性内容、顺序与 1.21.1 版逐项相同。
	 */
	public GalacticAnvilBlock(BlockBehaviour.Properties properties) {
		super(properties);
		this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	private Function<BlockState, VoxelShape> makeShapes() {
		return this.getShapeForEachState(state -> {
			return switch (state.getValue(FACING)) {
				case NORTH -> Shapes.or(box(0, 8, 3, 16, 15, 13), box(2, 0, 4, 14, 2, 12), box(11, 6, 7, 14, 8, 9), box(5, 2, 6, 11, 8, 10), box(-0.5, 7.5, 2.5, 16.5, 15.5, 13.5), box(1.5, -0.5, 3.5, 14.5, 2.5, 12.5),
						box(10.5, 5.5, 6.5, 14.5, 8.5, 9.5), box(4.5, 1.5, 5.5, 11.5, 8.5, 10.5));
				case EAST -> Shapes.or(box(3, 8, 0, 13, 15, 16), box(4, 0, 2, 12, 2, 14), box(7, 6, 11, 9, 8, 14), box(6, 2, 5, 10, 8, 11), box(2.5, 7.5, -0.5, 13.5, 15.5, 16.5), box(3.5, -0.5, 1.5, 12.5, 2.5, 14.5),
						box(6.5, 5.5, 10.5, 9.5, 8.5, 14.5), box(5.5, 1.5, 4.5, 10.5, 8.5, 11.5));
				case WEST -> Shapes.or(box(3, 8, 0, 13, 15, 16), box(4, 0, 2, 12, 2, 14), box(7, 6, 2, 9, 8, 5), box(6, 2, 5, 10, 8, 11), box(2.5, 7.5, -0.5, 13.5, 15.5, 16.5), box(3.5, -0.5, 1.5, 12.5, 2.5, 14.5), box(6.5, 5.5, 1.5, 9.5, 8.5, 5.5),
						box(5.5, 1.5, 4.5, 10.5, 8.5, 11.5));
				default -> Shapes.or(box(0, 8, 3, 16, 15, 13), box(2, 0, 4, 14, 2, 12), box(2, 6, 7, 5, 8, 9), box(5, 2, 6, 11, 8, 10), box(-0.5, 7.5, 2.5, 16.5, 15.5, 13.5), box(1.5, -0.5, 3.5, 14.5, 2.5, 12.5), box(1.5, 5.5, 6.5, 5.5, 8.5, 9.5),
						box(4.5, 1.5, 5.5, 11.5, 8.5, 10.5));
			};
		});
	}

	@Override
	public VoxelShape getShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
		return shapes.apply(state);
	}

	/** 26.1.2：签名少了 BlockGetter / BlockPos（只按方块状态判断）。 */
	@Override
	public boolean propagatesSkylightDown(BlockState state) {
		return true;
	}

	/** 26.1.2：getLightBlock(state, getter, pos) 改名 getLightDampening(state)（只按状态判断）。 */
	@Override
	public int getLightDampening(BlockState state) {
		return 0;
	}

	@Override
	public VoxelShape getVisualShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
		return Shapes.empty();
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockState state = super.getStateForPlacement(context);
		if (state == null)
			return null;
		return state.setValue(FACING, context.getHorizontalDirection().getOpposite());
	}

	public BlockState rotate(BlockState state, Rotation rot) {
		return state.setValue(FACING, rot.rotate(state.getValue(FACING)));
	}

	public BlockState mirror(BlockState state, Mirror mirrorIn) {
		return state.rotate(mirrorIn.getRotation(state.getValue(FACING)));
	}

	@Override
	public InteractionResult useWithoutItem(BlockState blockstate, Level world, BlockPos pos, Player entity, BlockHitResult hit) {
		super.useWithoutItem(blockstate, world, pos, entity, hit);
		if (entity instanceof ServerPlayer player) {
			player.openMenu(new MenuProvider() {
				@Override
				public Component getDisplayName() {
					return Component.translatable("block.full_funny.galactic_anvil");
				}

				@Override
				public AbstractContainerMenu createMenu(int id, Inventory inventory, Player player) {
					return new GalacticAnvil1Menu(id, inventory, new FriendlyByteBuf(Unpooled.buffer()).writeBlockPos(pos));
				}
			}, pos);
		}
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();
		double hitX = hit.getLocation().x;
		double hitY = hit.getLocation().y;
		double hitZ = hit.getLocation().z;
		Direction direction = hit.getDirection();
		RightClickGalacticAnvilProcedure.execute(world, x, y, z, entity, hitX, hitY, hitZ);
		return InteractionResult.SUCCESS;
	}

	@Override
	public MenuProvider getMenuProvider(BlockState state, Level worldIn, BlockPos pos) {
		BlockEntity tileEntity = worldIn.getBlockEntity(pos);
		return tileEntity instanceof MenuProvider menuProvider ? menuProvider : null;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new GalacticAnvilBlockEntity(pos, state);
	}

	@Override
	public boolean triggerEvent(BlockState state, Level world, BlockPos pos, int eventID, int eventParam) {
		super.triggerEvent(state, world, pos, eventID, eventParam);
		BlockEntity blockEntity = world.getBlockEntity(pos);
		return blockEntity != null && blockEntity.triggerEvent(eventID, eventParam);
	}

	/**
	 * 26.1.2：{@code onRemove(state, level, pos, newState, isMoving)} 被换成了
	 * {@code affectNeighborsAfterRemoval(state, ServerLevel, pos, movedByPiston)}。
	 *
	 * <p>原来这个回调做的两件事各有归属：
	 * <ul>
	 *   <li><b>把容器里的东西掉出来</b>：改由 {@code BlockEntity#preRemoveSideEffects(pos, state)}
	 *       自动完成（它在 {@code affectNeighborsAfterRemoval} 之前被调用，默认实现就是
	 *       {@code Containers.dropContents}，本方块实体是 {@code BaseContainerBlockEntity}
	 *       = {@code Container}，所以照旧掉落，无需在这里重复写）；</li>
	 *   <li><b>更新邻方块的红石比较器输出</b>：仍在这里补一句（原版 BarrelBlock 等容器方块
	 *       的写法就是 {@code Containers.updateNeighboursAfterDestroy}，等价于原来的
	 *       {@code level.updateNeighbourForOutputSignal(pos, this)}）。</li>
	 * </ul>
	 * 调用时机与旧版一致：只在服务端、且旧方块真的被换掉时触发
	 * （LevelChunk 里 {@code blockChanged && flags} 才调）。
	 */
	@Override
	protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
		super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
		Containers.updateNeighboursAfterDestroy(state, level, pos);
	}

	@Override
	public boolean hasAnalogOutputSignal(BlockState state) {
		return true;
	}

	/** 26.1.2：多了一个 direction 参数（比较器从哪一侧读），本方块用不到。 */
	@Override
	public int getAnalogOutputSignal(BlockState blockState, Level world, BlockPos pos, Direction direction) {
		BlockEntity tileentity = world.getBlockEntity(pos);
		if (tileentity instanceof GalacticAnvilBlockEntity be)
			return AbstractContainerMenu.getRedstoneSignalFromContainer(be);
		else
			return 0;
	}

	/**
	 * 26.1.2 新增抽象方法：方块下落时扬起的尘土粒子颜色。
	 *
	 * <p>1.21.1 这里没有这个方法（那时 {@code FallingBlock} 不强制实现）。取"映射色"
	 * 与原版 {@code AnvilBlock#getDustColor} 完全一致 —— 本方块 mapColor 是
	 * {@code COLOR_MAGENTA}，所以尘土就是那种品红色，和破坏粒子同色。
	 */
	@Override
	public int getDustColor(BlockState blockState, BlockGetter level, BlockPos pos) {
		return blockState.getMapColor(level, pos).col;
	}
}
