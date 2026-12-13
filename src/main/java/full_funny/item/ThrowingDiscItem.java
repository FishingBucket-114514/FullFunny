package full_funny.item;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import full_funny.entity.ThrowingDiscEntity;
import full_funny.init.FullFunnyModEntities;
import full_funny.init.FullFunnyModSounds;
import full_funny.util.DiscEnchantments;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscTargeting;
import full_funny.util.HeavyDiscReference;
import full_funny.util.SculkDiscTraits;

/**
 * 「飞盘」（Throwing Disc）物品。
 *
 * <p>按 Minecraft Wiki 的 Throwing Disc 移植：手持右击把它掷出去，飞盘无重力直线飞行、
 * 沿路穿透攻击生物、撞到硬表面会反弹（越弹越快、留空越久），飞出一段距离后像回旋镖一样
 * 回到投掷者手里；副手掷出的回到副手槽。
 *
 * <p>每种材质（木 / 铜 / 铁 / 金 / 钻石 / 下界合金）各注册一个物品，只有两处不同：
 * <ul>
 *   <li>{@link #attackDamage} —— 命中伤害（玩家指定：铜 3.5 / 铁 4 / 金 2 / 钻石 4.5 / 下界合金 5 / 重盘 6）；</li>
 *   <li>耐久（由 {@code FullFunnyModItems} 里的 {@code Properties#durability} 给定）。
 *       每次投掷消耗 1 点耐久，飞盘回来时带着这份损耗，所以耐久条会正常显示。</li>
 * </ul>
 *
 * <p><b>为什么掷出时要把物品从背包里拿走、由实体自己保管：</b>
 * 飞盘不是「发射后消失再生成新物品」的消耗品，它必须原样回到玩家手里（附魔、命名、耐久都要保留）。
 * 所以掷出时把这一格 {@code shrink(1)}，把 <b>那一份 ItemStack 的副本</b>交给
 * {@link ThrowingDiscEntity}（同时扣 1 点耐久），返回时把实体手里那份原样还回去。
 * 这样中途退出游戏 / 区块卸载也不会复制物品：物品只存在于「玩家背包」或「飞行中的实体」其中一处。
 */
public class ThrowingDiscItem extends Item {

	/** 命中伤害（点 = 半颗心）。数值由 {@code FullFunnyModItems} 按玩家指定逐个给定。 */
	private final float attackDamage;

	public ThrowingDiscItem(Properties properties, float attackDamage) {
		super(properties);
		this.attackDamage = attackDamage;
	}

	/** 这个材质的飞盘命中时造成多少伤害（供 {@link ThrowingDiscEntity} 读取）。 */
	public float getAttackDamage() {
		return this.attackDamage;
	}

	/**
	 * 耐久条颜色：剩余耐久 &lt; 25% 时固定 <b>纯红</b>（{@code 0xFF0000}）。
	 *
	 * <p>玩家要求：怪物掉落 / 盾反掉落的破损飞盘耐久条要显示红色，一眼就能看出是残破货。
	 * 原版只在剩余很低时才渐变到红，但破损飞盘剩余 25%~50% 时还停在黄绿，所以这里直接
	 * 把「低耐久」这一档强制成纯红；耐久充足时仍走原版绿→黄渐变，不影响正常飞盘。
	 */
	@Override
	public int getBarColor(ItemStack stack) {
		int max = stack.getMaxDamage();
		if (max > 0) {
			float remaining = 1.0F - (float) stack.getDamageValue() / (float) max;
			if (remaining < 0.25F) {
				return 0xFF0000;
			}
		}
		return super.getBarColor(stack);
	}

	/**
	 * 右击<b>生物</b>时的入口。
	 *
	 * <p>玩家要求：<b>忠诚环绕形态</b>下背包里那枚占位符物品（带 {@code orbit_deployed}
	 * 组件的那一格）右击生物时，也要有<b>挥动</b>手臂的动作，「像右键打开箱子一样」。
	 *
	 * <p>为什么只用返回 {@link InteractionResult#SUCCESS} 就能挥：26.1.2 的
	 * {@code InteractionResult.Success} 带一个 {@code SwingSource}，而
	 * {@code SUCCESS} 的 swingSource 正是 {@code CLIENT} —— 客户端会替玩家摆手，
	 * 并把 {@code ServerboundSwingPacket} 发给服务端，别的玩家也看得到。
	 * 右键箱子（{@code ChestBlock#use}）走的就是这一条，所以手感和它完全一致。
	 *
	 * <p>不自己做 {@code player.swing(...)}：那会在客户端 / 服务端各摆一次。
	 *
	 * <p>★ 只掐「已部署」这一种：其余情况一律 {@link InteractionResult#PASS}，
	 * 把这次右击让给生物自己的交互（村民交易、给动物喂食、坐船…），
	 * 不能因为手持飞盘就把这些操作吞掉。
	 */
	@Override
	public InteractionResult interactLivingEntity(ItemStack stack, Player player,
			LivingEntity target, InteractionHand hand) {
		if (DiscOrbit.isDeployed(stack)) {
			return InteractionResult.SUCCESS;
		}
		return InteractionResult.PASS;
	}

	/**
	 * 右击掷出。
	 *
	 * <p>只在服务端真正生成实体（客户端返回 {@link InteractionResult#SUCCESS} 让手臂摆动）。
	 * 生成前先扣 1 点耐久：耐久扣完的那一次直接碎掉、不生成实体 —— 破坏音效与
	 * 原版工具耗尽耐久时的表现一致。
	 */
	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		// ★ 准星对着村民（交易）时直接放行：不能把飞盘掷出去，也不能吞掉这次交互。
		//   客户端的 DiscTargetClient 已经不再把村民当可标记目标，这里再兜一层服务端。
		if (aimedAtVillager(player)) {
			return InteractionResult.PASS;
		}
		// ★ 潜行+右键对着生物 = 设定攻击目标，优先级高于切形态/发射。
		if (player != null && full_funny.util.DiscManualTarget.pointedJustNow(player)) {
			return InteractionResult.SUCCESS;
		}
		ItemStack heldStack = player.getItemInHand(hand);

		// ★ 跟随形态的切换 = <b>Shift+Ctrl+右键</b>（玩家最新要求）。
		//   Ctrl 不会同步到服务端，所以真正的切换由客户端发 {@code orbit_toggle} 包完成；
		//   这里只是在同一刻的 use() 上补一层保险，别把刚切完的盘子顺手扔出去。
		if (DiscOrbit.toggledJustNow(player)) {
			return InteractionResult.SUCCESS;
		}

		// ★ 已处于跟随形态：普通右键一律「吞掉」——既不掷出，也不再用右键收回。
		//   收回同样走 Shift+Ctrl+右键（客户端 → orbit_toggle）。
		//   必须吞，不能往下走 —— {@code Minecraft#startUseItem} 在实体交互返回 PASS 之后
		//   会继续调 {@code useItem}，也就是「右键点怪标记目标」会顺带把盘子扔出去。
		// ★ 玩家要求：末影飞盘在水中无法使用（不能扔出）。
		if (player.isInWater() && full_funny.util.EnderDiscTraits.isEnderDisc(heldStack)) {
			return InteractionResult.FAIL;
		}
		if (DiscOrbit.isDeployed(heldStack)) {
			return InteractionResult.SUCCESS;
		}

		// ★ 冷却：按物品冷却组记，客户端也要判，否则玩家能点、只是服务端拒绝，手感会"卡一下"。
		//   例外：重盘的 3 秒「攻击特性借用冷却」、幽匿飞盘的「借用冷却」都只用来掐断
		//   <b>其它飞盘的借用</b>，本体出手不看它 ——
		//   与超新星巨锤「本体击杀不看引用冷却」同构。否则借一次特性之后，
		//   连这两种盘自己都会被那个冷却挡住扔不出去。
		boolean borrowCooled = HeavyDiscReference.isHeavyDisc(heldStack)
				|| SculkDiscTraits.isSculkDisc(heldStack);
		if (!borrowCooled && player.getCooldowns().isOnCooldown(heldStack)) {
			return InteractionResult.FAIL;
		}
		if (level instanceof ServerLevel serverLevel) {
			ItemStack held = player.getItemInHand(hand);
			ItemStack discStack = held.copyWithCount(1);

			// 创造模式不消耗耐久（与原版工具一致）
			boolean broken = false;
			if (discStack.isDamageableItem() && !player.hasInfiniteMaterials()) {
				int nextDamage = discStack.getDamageValue() + 1;
				if (nextDamage >= discStack.getMaxDamage()) {
					broken = true;
				} else {
					discStack.setDamageValue(nextDamage);
				}
			}

			// 先把这一格拿走：后面无论成功生成还是碎掉，物品都已经离开背包
			held.shrink(1);

			if (broken) {
				serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
						SoundEvents.ITEM_BREAK.value(), SoundSource.PLAYERS, 0.8F, 1.0F);
				return InteractionResult.SUCCESS;
			}

			ThrowingDiscEntity disc = new ThrowingDiscEntity(FullFunnyModEntities.THROWING_DISC.get(),
					serverLevel, player, hand, discStack);
			// ★ 玩家要求「重盘优先到发射时所看的生物上方再追踪下砸」：
			//   出手这一帧做一次目标判定，把准星指着的那只生物记进实体；
			//   它会在射程内被优先当成砸击目标。
			//   判定走 DiscTargeting#lockTarget：精确射线打不中（远处生物只有几像素宽、
			//   射线从它边缘擦过去）时，退到「视线 ±10° 锥内最近生物」——
			//   这正是「明明瞄着远处的怪，飞盘却去追身边怪」的修复点。
			// ★ 射程口径与 HUD、飞行锁定完全一致：材质射程（铜 24 / 铁 32 / 钻石 = 幽匿 40 /
			//   下界合金 = 重盘 48 / 金 64）+ 寻猎等级。
			int hunting = DiscEnchantments.level(serverLevel.registryAccess(), discStack,
					DiscEnchantments.HUNTING);
			double reach = ThrowingDiscEntity.reachRange(discStack, hunting);
			// ★ 与指示器共用同一个锁定口径：准星直接指着的目标优先，否则在空地落点半径 n 内找。
			LivingEntity looked = DiscTargeting.huntingTarget(player, reach, hunting);
			if (looked != null) {
				disc.setLockedTarget(looked);
			}
			// 从眼睛前方一点点出生，避免刚生成就和自己重叠
			disc.setPos(player.getEyePosition().add(player.getViewVector(1.0F).scale(0.4D)).add(0.0D, -0.15D, 0.0D));
			// ★ 对着地面 / 墙扔（准星打在方块上、也没瞄着生物）：把那个点记成落点，
			//   飞盘会「飞到它正上方 → 原地升起 → 垂直砸落」，落点就是玩家瞄的那一格。
			//   放在 setPos 之后：这一步要按飞盘的实际出生位置算，不能还算在原点。
			if (looked == null) {
				disc.setAimPoint(DiscTargeting.aimedBlock(player, reach));
			}
			disc.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0F,
					ThrowingDiscEntity.LAUNCH_SPEED, 0.0F);
			serverLevel.addFreshEntity(disc);

			serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
					FullFunnyModSounds.DISC_THROW.get(), SoundSource.PLAYERS, 0.5F, 1.35F);
		}

		return InteractionResult.SUCCESS;
	}

	/** 准星附近（原版交互距离内）有没有村民 / 其它可交易村民类实体。 */
	private static boolean aimedAtVillager(Player player) {
		if (player == null) {
			return false;
		}
		net.minecraft.world.phys.HitResult hit = player.pick(4.0D, 0.0F, false);
		return hit.getType() == net.minecraft.world.phys.HitResult.Type.ENTITY
				&& ((net.minecraft.world.phys.EntityHitResult) hit).getEntity()
						instanceof net.minecraft.world.entity.npc.villager.AbstractVillager;
	}

	/**
	 * 丢弃前先转回「未部署」状态（玩家要求「丢弃时先转收回状态再丢弃」）。
	 *
	 * <p>否则掉在地上的物品还带着 {@code full_funny:orbit_deployed} 组件：图标一直是灰色空盘，
	 * 别人捡起来也会被当成「正在环绕」。这里只清组件 + 让环绕体收回，不阻止丢弃本身。
	 */
	@Override
	public boolean onDroppedByPlayer(ItemStack item, Player player) {
		if (DiscOrbit.isDeployed(item) && player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
			DiscOrbit.recall(serverPlayer, item);
		}
		return true;
	}
}
