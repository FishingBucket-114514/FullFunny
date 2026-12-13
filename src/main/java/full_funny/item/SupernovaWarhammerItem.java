package full_funny.item;

import full_funny.procedures.SupernovaWarhammerTextProcedure;

import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.api.distmarker.Dist;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * 超新星巨锤。
 *
 * <p>交互分工：
 * <ul>
 *   <li><b>潜行 + 标组键</b>（{@code FullFunnyKeyMappings#MARK_CREATURE}，默认就是
 *       <b>鼠标右键</b>，可在「选项 → 控制 → 妙趣横生」里改）—— 给准星指着的生物标组。
 *       ★ 玩家要求这是<b>唯一</b>的标组方式：改键之后右键就不再标组。
 *       实现全在客户端 {@code SupernovaWarhammerMarkKey}，<b>本类不覆写
 *       {@code interactLivingEntity}</b>（物品层面的入口会变成「改键后右键也能标」的第二条路）；</li>
 *   <li><b>按 G</b> —— 打开「分组设置」界面
 *       （{@code SupernovaWarhammerGroupKey} + {@code FullFunnyKeyMappings#OPEN_GROUPS}）。</li>
 * </ul>
 *
 * <p>★ 玩家要求：不潜行时右击生物交回原版（骑马 / 交易 / 喂食 / 剪毛…），
 * 不会再误把生物标进组里。
 *
 * <p>分组界面原来是「右击空气 / 右击方块」打开的，已改为按 G。
 * 因此本类<b>不</b>覆写 {@code use} / {@code useOn} —— 右击空气和右击方块回到原版默认行为，
 * 既不会误弹界面，也不会打断对着方块右键的操作。
 */
public class SupernovaWarhammerItem extends MaceItem {
    /**
     * 26.1.2：物品的 {@code Item.Properties} 由 {@code FullFunnyModItems} 传进来
     * （新的注册辅助 {@code DeferredRegister.Items#registerItem} 负责往 Properties 里写物品 id）。
     */
    public SupernovaWarhammerItem(Item.Properties properties) {
        // 26.1.2：Item#getEnchantmentValue() 已被删除，附魔能力改成 Properties#enchantable(int)
        // （数据组件 minecraft:enchantable，语义与数值都和原来的 15 一致）。
        super(properties.durability(500).rarity(Rarity.RARE).enchantable(15)
                .attributes(ItemAttributeModifiers.builder()
                        .add(Attributes.ATTACK_DAMAGE, new AttributeModifier(BASE_ATTACK_DAMAGE_ID, 4, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                        .add(Attributes.ATTACK_SPEED, new AttributeModifier(BASE_ATTACK_SPEED_ID, -3, AttributeModifier.Operation.ADD_VALUE), EquipmentSlotGroup.MAINHAND)
                        .build()));
    }

    @Override
    public float getDestroySpeed(ItemStack itemstack, BlockState state) {
        return 1.25f;
    }

    @Override
    @OnlyIn(Dist.CLIENT)
    public void appendHoverText(ItemStack itemstack, Item.TooltipContext context, TooltipDisplay display, Consumer<Component> list, TooltipFlag flag) {
        // 26.1.2：appendHoverText 多了 TooltipDisplay 参数，输出从 List<Component> 改成 Consumer<Component>。
        super.appendHoverText(itemstack, context, display, list, flag);
        // 原实现在这里算了一个从未被使用的 Entity 变量（且 Minecraft.getInstance().player 可能为 null）
        String hoverText = SupernovaWarhammerTextProcedure.execute();
        if (hoverText != null) {
            for (String line : hoverText.split("\n")) {
                list.accept(Component.literal(line));
            }
        }
    }
}