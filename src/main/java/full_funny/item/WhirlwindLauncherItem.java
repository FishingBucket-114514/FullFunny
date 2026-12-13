package full_funny.item;

import java.util.Optional;

import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import full_funny.item.tooltip.WhirlwindLauncherTooltip;

/**
 * 「旋风发射器」物品。
 *
 * <p>它本来就是一个普通 {@link Item}（不是 {@code BlockItem}；方块形态早已删除），
 * 这里只是因为第 13 轮要给物品加一条<b>自定义 tooltip</b>
 * （「剩余风量 / 包含 / 改装物」三行，其中「包含 / 改装物」要画物品图标和数量），
 * 而 {@code appendHoverText} 只能追加纯文字、画不了图标，所以改成子类覆盖
 * {@link Item#getTooltipImage(ItemStack)}，返回一个
 * {@link WhirlwindLauncherTooltip} 数据对象；真正的绘制在客户端
 * {@code ClientWhirlwindLauncherTooltip} 里（通过 NeoForge 的
 * {@code RegisterClientTooltipComponentFactoriesEvent} 注册工厂）。
 *
 * <p>数据对象只拿 {@code ItemStack} 的副本（不在这里碰客户端类），所以这个类
 * 在专用服务端上加载也没有问题。
 */
public class WhirlwindLauncherItem extends Item {

	public WhirlwindLauncherItem(Properties properties) {
		super(properties);
	}

	/**
	 * <b>★ 本轮：物品从 NBT / 网络读出来时，顺手把「旧版本的默认值状态」清理掉。</b>
	 *
	 * <p>为什么必须在这个回调里做：{@code ItemStack} 的堆叠判据是「同物品 + 同组件」，
	 * 而本模组把状态放在 {@code CUSTOM_DATA → full_funny:launcher} 里。旧版本的
	 * {@code writeStateToItem} 无条件写满一堆默认值，导致<b>每一枚</b>旧回收物都带着
	 * {@code CUSTOM_DATA}，永远堆不上刚合成 / {@code /give} 的发射器。新版已经改成
	 * 「只写非默认值」，但存档里已有的旧物品还得清一次账。
	 *
	 * <p>原版只在两个地方调它：{@code ItemStack} 的私有构造（凡是从 NBT / 数据包
	 * 反序列化出来的物品都会走）与 {@code ItemStack#applyComponents}。所以
	 * 「世界一加载 / 服务器把背包同步给客户端」旧物品就自动变干净，
	 * <b>不需要每刻扫背包</b>。详细判据见
	 * {@link full_funny.entity.WhirlwindLauncherEntity#normalizeItemState(ItemStack)}。
	 */
	// PORT-TODO(26.1.2 删除了 Item#verifyComponentsAfterLoad(ItemStack)：ItemStack 反序列化后
	//   不再回调物品类（ItemStack#applyComponentsAndValidate 现在只做 validateStrict，不再找物品要钩子），
	//   也没有等价的新回调。旧存档里「写满默认值」的旧物品因此只剩下面 inventoryTick 这一道兜底：
	//   服务端每刻对背包 / 容器里的物品清理一次，语义上仍然是「进世界后最多一刻就变干净」，
	//   只是不再是「反序列化的那一刻」。)

	/**
	 * <b>★ 第二道保险：物品每刻待在背包里时也顺手清理一次。</b>
	 *
	 * <p>原来 {@code Item#verifyComponentsAfterLoad}（26.1.2 已删除，见上面那条 PORT-TODO）管的是「从 NBT / 网络读出来的那一刻」，
	 * 正常情况下已经够了；但物品也可能是<b>很久以前</b>就在内存里的（例如
	 * {@code /give} 时塞进背包、或者由别的代码直接 {@code new} 出来再改组件的），
	 * 那种物品不会经过反序列化。这个方法保证「只要它待在玩家背包 / 容器槽里，
	 * 最多一刻之后就会变干净」。
	 *
	 * <p>成本：{@link full_funny.entity.WhirlwindLauncherEntity#normalizeItemState}
	 * 在「没有 {@code CUSTOM_DATA}」或「没有默认值键」时只做两次 map 查询就返回，
	 * 不分配任何对象 —— 每刻每枚物品一次，可以忽略。
	 */
	// 26.1.2：签名从 (ItemStack, Level, Entity, int slotId, boolean isSelected) 变成
	// (ItemStack, ServerLevel, Entity, EquipmentSlot)，并且只在服务端调用
	// —— 清理本来就应该由服务端权威地做，组件改完自然会同步给客户端。
	@Override
	public void inventoryTick(ItemStack stack, net.minecraft.server.level.ServerLevel level,
			net.minecraft.world.entity.Entity entity, net.minecraft.world.entity.EquipmentSlot slot) {
		full_funny.entity.WhirlwindLauncherEntity.normalizeItemState(stack);
	}

	@Override
	public Optional<TooltipComponent> getTooltipImage(ItemStack stack) {
		// 只在「有自定义状态」时挂？不：空的发射器也要显示「剩余风量：100% / 包含： / 改装物：」，
		// 所以任何情况下都返回（数据对象很小，tooltip 只在客户端构建）。
		return Optional.of(new WhirlwindLauncherTooltip(stack.copy()));
	}
}
