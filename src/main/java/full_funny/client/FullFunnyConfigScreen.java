package full_funny.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

// 26.1.2：javax.annotation（JSR-305）不再随 JDK 提供，原版自己用的是 org.jspecify.annotations.Nullable。
import org.jspecify.annotations.Nullable;

import com.electronwill.nightconfig.core.UnmodifiableConfig;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
// 26.1.2：GuiGraphics 不存在了，绘制参数换成 GuiGraphicsExtractor（render-state 范式）。
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
// 26.1.2：输入事件从 (x, y, button) / (key, scanCode, modifiers) 这些裸参数换成了事件记录。
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;

/**
 * 「模组列表 → 配置」那个按钮背后的界面。
 *
 * <h2>为什么必须专门注册这个</h2>
 * 玩家反馈：模组列表里的<b>「配置」按钮是灰的</b>（点不动），只能「打开模组文件夹」。
 * 原因不在配置有没有注册 —— NeoForge 的模组列表是这么启用按钮的
 * （{@code ModListScreen#updateCache}）：
 * <pre>
 *   this.configButton.active = IConfigScreenFactory.getForMod(selectedMod).isPresent();
 * </pre>
 * 也就是说<b>只有模组主动注册了 {@link IConfigScreenFactory} 扩展点，按钮才会亮</b>；
 * 「有 {@code *.toml} 配置文件」并不会自动出现界面。
 *
 * <h2>为什么直接用原版（NeoForge）的 {@link ConfigurationScreen}</h2>
 * 它会自动把本模组注册过的所有配置都列出来，下拉枚举（例如承载生物、承载方条件）
 * 也能直接在界面里选，不用去翻 {@code run/config/full_funny-common.toml}。
 *
 * <h2>本类在它上面做的五件事</h2>
 * <ol>
 *   <li><b>tooltip 不带「取值范围」</b>：玩家要求滑动条上不要那行；</li>
 *   <li><b>震屏阈值随开关变灰</b>：震屏关闭时两个阈值仍显示但不可编辑；</li>
 *   <li><b>「缩放显示文本」三个秒数用滑动条</b>（原生控件是文本框）；</li>
 *   <li><b>★ 每一项单独重置 + 全部重置</b> —— 每行数值控件左边多一个写着「重置」的按钮，
 *       只把这一项恢复默认值；底部「全部重置」恢复<b>整个配置文件</b>（含「重击特效」这类子页，
 *       之前只重置当前页，子页里改过的项会漏下）。两者都立即落盘、都能撤销，
 *       语义不必再分「这页 / 那页」。</li>
 *   <li><b>★ 真正的「取消」</b> —— 底部那排按钮改成
 *       <b>撤销 / 全部重置 / 取消 / 完成</b>。NeoForge 自带的中文把 {@code Undo}
 *       翻译成了「取消」（见 {@code neoforge.configuration.uitext.undo}），于是玩家一点
 *       「取消」就变成撤销上一步，根本退不出去。本类把撤销按钮改名「撤销」，
 *       再补一个真正的「取消」：把本次打开配置界面以来的所有修改还原、落盘并退出。</li>
 * </ol>
 *
 * <p>本类<i>只能</i>在客户端加载（{@link IConfigScreenFactory} 在
 * {@code net.neoforged.neoforge.client} 包里，专用服务器上没有这些类），
 * 所以 {@link FullFunnyMod} 用 {@code Dist.CLIENT} 判断之后才调 {@link #register(ModContainer)}。
 */
public final class FullFunnyConfigScreen implements IConfigScreenFactory {

	/** 底部「全部重置」按钮（原名「重置」，玩家要求改名以区别于逐项重置）。 */
	private static final String RESET_ALL_KEY = "gui.full_funny.config.reset_all";
	private static final String RESET_ALL_TOOLTIP_KEY = "gui.full_funny.config.reset_all.tooltip";

	/**
	 * 「缩放」那一页在配置树里的键（根级分类，{@code common.push("zoom")}）。
	 * 玩家要求：<b>进入这一页的按钮</b>显示当前绑定的缩放键，并把这一页改名成「键缩放」。
	 */
	private static final String ZOOM_SECTION_KEY = "zoom";
	/** 该按钮的标题：{@code 键缩放（<当前绑定键>）}。 */
	private static final String ZOOM_SECTION_BUTTON_KEY = "full_funny.configuration.zoom_section";
	/** 该按钮的说明：第一行写「缩放绑定的按键」，并告诉玩家去哪改键。 */
	private static final String ZOOM_SECTION_TOOLTIP_KEY = "full_funny.configuration.zoom_section.tooltip";

	/** 每行「重置」按钮上的文字：把这一项恢复默认值。 */
	private static final String RESET_ONE_KEY = "gui.full_funny.config.reset_one";
	/** 每行「重置」按钮的提示：把这一项恢复默认值（{@code %s} = 该项名称）。 */
	private static final String RESET_ONE_TOOLTIP_KEY = "gui.full_funny.config.reset_one.tooltip";

	/**
	 * 底部「撤销」按钮的文字 / 提示。
	 *
	 * <p>为什么不用 NeoForge 自带的 {@code ConfigurationScreen.UNDO}：它的中文翻译是
	 * <b>「取消」</b>（{@code neoforge.configuration.uitext.undo}），玩家会把它当成退出按钮。
	 * 这里换成自己的翻译键，保证中文显示的是「撤销」。
	 */
	private static final String UNDO_KEY = "gui.full_funny.config.undo";
	private static final String UNDO_TOOLTIP_KEY = "gui.full_funny.config.undo.tooltip";

	/** 底部真正「取消」按钮的文字 / 提示：放弃本次打开界面以来的全部修改并退出。 */
	private static final String CANCEL_KEY = "gui.full_funny.config.cancel";
	private static final String CANCEL_TOOLTIP_KEY = "gui.full_funny.config.cancel.tooltip";

	private FullFunnyConfigScreen() {
	}

	/**
	 * 配置页的「单项重置」钩子所在的分区界面。
	 *
	 * <p>★ 为什么要靠 {@code holder} 绕一下：NeoForge 的过滤器是在
	 * {@code super(...)} 里作为参数传进去的，那时 {@code this} 还不能用。
	 * 但过滤器真正被调用是在 {@code init() → rebuild()}，对象早就构造完了，
	 * 所以先在构造时塞一个「转发给 holder[0]」的 lambda，构造完再把 this 放进去。
	 */
	private static Screen createSection(ConfigurationScreen configScreen, ModConfig.Type type,
			ModConfig modConfig, Component title) {
		Section[] holder = new Section[1];
		Section section = new Section(configScreen, type, modConfig, title,
				(context, key, element) -> holder[0].filterEntry(context, key, element));
		holder[0] = section;
		return section;
	}

	@Override
	public Screen createScreen(ModContainer container, Screen parent) {
		// 父界面传进去，左上角的「完成 / 返回」就能回到模组列表。
		return new ConfigurationScreen(container, parent, FullFunnyConfigScreen::createSection);
	}

	/** 配置页的一个分区：负责 tooltip、灰化、滑块、单项重置、取消。 */
	private static final class Section extends ConfigurationScreen.ConfigurationSectionScreen {

		/**
		 * 打开配置界面时（= 顶层分区构造时）拍下的整文件快照；只有顶层分区非 {@code null}。
		 *
		 * <p>底部「取消」用它把<b>本次打开界面以来</b>的所有修改一次还原。
		 * 快照只在这里拍一次（不是在每次 {@code added()} 时重拍），所以从子页点「取消」
		 * 也会把前面几页的修改一起丢掉 —— 这才是玩家理解的「取消」。
		 */
		@Nullable
		private Map<ModConfigSpec.ConfigValue<?>, Object> sessionSnapshot;

		/** 底部真正的「取消」按钮：还原快照并退出整个配置界面。 */
		private final Button cancelButton = Button.builder(Component.translatable(CANCEL_KEY),
				button -> cancelEverything())
				.tooltip(Tooltip.create(Component.translatable(CANCEL_TOOLTIP_KEY)))
				.width(Button.SMALL_WIDTH)
				.build();

		private Section(Screen parent, ModConfig.Type type, ModConfig modConfig, Component title,
				Filter filter) {
			super(parent, type, modConfig, title, filter);
			// ★ 顶层分区一构造出来就拍快照：这时玩家还没改任何值。
			this.sessionSnapshot = captureAllValues();
		}

		/**
		 * tooltip 里不显示「取值范围」（玩家要求）。
		 *
		 * <p>★ 不要去改这里的「名字 + 空行 + 说明」拼装：NeoForge 的
		 * {@code getTooltipComponent} 本身就是
		 * {@code 名字 + 空行 + translatableWithFallback(<translation>.tooltip, comment)} ——
		 * 只要语言文件里有 {@code <translation>.tooltip}，游戏内显示的就是那条翻译，
		 * spec 里写死的中英混排 comment 只是<b>没有该键时</b>的兜底。
		 * 飞盘那一节的 {@code full_funny.configuration.throwing_disc.tooltip} 之前缺了，
		 * 于是整段掉回 comment（玩家反馈的「翻译不完全」就是这个）。补键即可，不要在这里覆盖。
		 */
		@Override
		protected Component getTooltipComponent(String key, ModConfigSpec.@Nullable Range<?> range) {
			return super.getTooltipComponent(key, null);
		}

		/**
		 * 底部的「重置」→「<b>全部重置</b>」。
		 *
		 * <p>★ 不能直接用 NeoForge 的 {@code super.createResetButton()}：
		 * 它只在<b>本页</b>的 {@code context.entries} 里找 {@code ConfigValue}，
		 * 而子页（例如「重击特效」）在父页里只是一个 {@code UnmodifiableConfig} 子节点，
		 * 于是「全部重置」会把子页里改过的项<b>原样留着</b> —— 名不副实。
		 * 这里换成自己建的按钮：遍历<b>整个配置文件</b>（含所有子页）的值，
		 * 逐项写回默认值，并立刻落盘 + 重建界面（与单项重置的行为完全一致）；
		 * 同时把这些改动压进撤销栈，保留原生「撤销」按钮的能力。
		 */
		@Override
		protected void createResetButton() {
			this.resetButton = Button.builder(Component.translatable(RESET_ALL_KEY), button -> resetEverything())
					.tooltip(Tooltip.create(Component.translatable(RESET_ALL_TOOLTIP_KEY)))
					.width(Button.SMALL_WIDTH)
					.build();
		}

		/**
		 * 子页也开成<b>本类</b>，而不是 NeoForge 直接 {@code new} 的基类。
		 *
		 * <p>原生实现是在 {@code createSection} 里硬编码
		 * {@code new ConfigurationSectionScreen(...)}，于是「重击特效」「界面 / 缩放显示文本」
		 * 这些子页的底部按钮仍然是原版的「重置」（只重置本子页），和上一页的「全部重置」
		 * 两套语义混在一起，看起来就像 bug。
		 * 这里把原生造好的那个入口按钮换成「打开本类实例」的按钮：
		 * 按钮文字直接沿用原生造好的（不用去复刻它的翻译键），点进去的页面则是
		 * {@link Section}，底部按钮同样是「全部重置」、tooltip 同样不带取值范围。
		 */
		@Override
		protected ConfigurationScreen.ConfigurationSectionScreen.@Nullable Element createSection(String key,
				UnmodifiableConfig subconfig, UnmodifiableConfig subsection) {
			ConfigurationScreen.ConfigurationSectionScreen.Element original = super.createSection(key, subconfig, subsection);
			if (original == null || !(original.widget() instanceof Button source)) {
				return original;
			}
			// 分类入口的说明由 NeoForge 自己拼：名字 + 空行 + 语言文件里的
			// {@code full_funny.configuration.<节>.tooltip}（没有才用 spec 的 comment），
			// 所以这里原样沿用，不再另做替换。
			Component message = source.getMessage();
			Component tooltip = original.tooltip();
			// ★ 玩家要求：<b>进入「缩放」那一页的按钮</b>要显示「当前绑定的按键」，
			//   并且这一页改名为「键缩放」。
			//   缩放键本身是客户端的 KeyMapping（在「选项 → 控制 → 妙趣横生」里改），
			//   所以这里建按钮时把绑定键名读出来拼进标题，并在 tooltip 里点明去哪改键。
			if (ZOOM_SECTION_KEY.equals(key)) {
				Component bound = FullFunnyKeyMappings.IN_GAME_ZOOM.getTranslatedKeyMessage();
				message = Component.translatable(ZOOM_SECTION_BUTTON_KEY, bound);
				tooltip = Component.translatable(ZOOM_SECTION_TOOLTIP_KEY, bound);
			}
			Button.Builder builder = Button.builder(message, button -> this.minecraft.setScreen(
					this.sectionCache.computeIfAbsent(key, k -> new Section(this.context, this, subconfig.valueMap(),
							key, subsection.entrySet(), Component.translatable(getTranslationKey(key))).rebuild())))
					.width(Button.DEFAULT_WIDTH);
			if (tooltip != null) {
				builder.tooltip(Tooltip.create(tooltip));
			}
			return new ConfigurationScreen.ConfigurationSectionScreen.Element(original.name(), original.tooltip(),
					builder.build(), original.undoable());
		}

		/** 子页用：{@code super()} 会自己拼「上一页 > 本页」的面包屑标题。 */
		private Section(ConfigurationScreen.ConfigurationSectionScreen.Context parentContext, Screen parent,
				Map<String, Object> valueSpecs, String key,
				java.util.Set<? extends UnmodifiableConfig.Entry> entrySet, Component title) {
			super(parentContext, parent, valueSpecs, key, entrySet, title);
		}

		/**
		 * 「全部重置」按钮什么时候可以点。
		 *
		 * <p>原生实现只看本页，于是「子页里还改着东西」时按钮是灰的 —— 看起来像没得重置。
		 * 这里按整个配置文件判断：只要还有任何一项不是默认值，按钮就亮。
		 */
		@Override
		protected boolean isAnyNondefault() {
			for (ModConfigSpec.ConfigValue<?> value : allValues()) {
				if (isModified(value)) {
					return true;
				}
			}
			return false;
		}

		/**
		 * 整个配置文件（含所有子页）里的每一处 {@code ConfigValue}。
		 *
		 * <p>{@code getValues()} 的 {@code valueMap()} 里，子页是一个嵌套的
		 * {@link UnmodifiableConfig}，所以递归下去才能拿到「重击特效」「缩放显示文本」里的值。
		 * 列表项（默认值是 {@code List}）按原生实现的惯例跳过；只有拍快照时
		 * （{@link #captureAllValues()}）才需要连列表一起收集。
		 */
		private List<ModConfigSpec.ConfigValue<?>> allValues() {
			return allValues(false);
		}

		private List<ModConfigSpec.ConfigValue<?>> allValues(boolean includeLists) {
			List<ModConfigSpec.ConfigValue<?>> values = new ArrayList<>();
			collectValues(this.context.modSpec().getValues().valueMap(), values, includeLists);
			return values;
		}

		private static void collectValues(Map<String, Object> map,
				List<ModConfigSpec.ConfigValue<?>> out, boolean includeLists) {
			for (Object raw : map.values()) {
				if (raw instanceof ModConfigSpec.ConfigValue<?> value) {
					if (includeLists || !(value.getDefault() instanceof List<?>)) {
						out.add(value);
					}
				} else if (raw instanceof UnmodifiableConfig sub) {
					collectValues(sub.valueMap(), out, includeLists);
				}
			}
		}

		/**
		 * 把当前整个配置文件的值复制一份，供「取消」还原。
		 *
		 * <p>列表按内容复制一层：{@code ConfigValue#getRaw()} 返回的是配置内部的那个
		 * {@code List} 实例，直接存引用的话，之后对列表的修改会把快照一起改掉。
		 */
		private Map<ModConfigSpec.ConfigValue<?>, Object> captureAllValues() {
			Map<ModConfigSpec.ConfigValue<?>, Object> snapshot = new LinkedHashMap<>();
			for (ModConfigSpec.ConfigValue<?> value : allValues(true)) {
				snapshot.put(value, copyValue(value.getRaw()));
			}
			return snapshot;
		}

		/** 列表复制一层；字符串 / 数字 / 枚举 / 布尔都是不可变对象，直接用原引用。 */
		private static Object copyValue(Object raw) {
			return raw instanceof List<?> list ? new ArrayList<>(list) : raw;
		}

		/** 把 {@link #sessionSnapshot} 里的值写回配置（不落盘，由调用方统一保存）。 */
		private static void restoreValues(Map<ModConfigSpec.ConfigValue<?>, Object> snapshot) {
			for (Map.Entry<ModConfigSpec.ConfigValue<?>, Object> entry : snapshot.entrySet()) {
				if (!Objects.equals(entry.getKey().getRaw(), entry.getValue())) {
					setRaw(entry.getKey(), copyValue(entry.getValue()));
				}
			}
		}

		/** 把整个配置文件恢复默认值（含子页），并落盘、重建当前界面。 */
		private void resetEverything() {
			// 撤销步骤必须压进「玩家眼前那一页」的撤销栈（每页各有一个 UndoManager），
			// 否则在子页点重置后，子页的「撤销」按钮仍然是灰的。
			Section target = activeSection(this);
			List<ConfigurationScreen.UndoManager.Step<?>> steps = new ArrayList<>();
			for (ModConfigSpec.ConfigValue<?> value : allValues()) {
				if (!isModified(value)) {
					continue;
				}
				Object before = value.getRaw();
				Object after = value.getDefault();
				steps.add(target.undoManager.step(v -> {
					setRaw(value, v);
					target.changed = true;
				}, after, v -> {
					setRaw(value, v);
					target.changed = true;
				}, before));
			}
			if (!steps.isEmpty()) {
				// add(...) 会立即执行一遍 runRedo ⇒ 值在这里被写回默认值。
				target.undoManager.add(steps);
			}
			FullFunnyConfig.saveCommonConfig();
			// ★ 必须真正重建控件。不能再用 setScreen(同一个 Screen)：
			// Minecraft 的 Screen#init 带 initialized 标记，同一个对象第二次 setScreen
			// 只会 repositionElements()，根本不会重跑 init()/rebuild()，界面于是停在旧数字上
			// （玩家看到的就是「点了重置没反应」，关闭时还把旧控件里的值写回去）。
			refreshOpenScreens(true);
		}

		/**
		 * 每个配置项都会经过这里：先做原本那几项调整（滑块 / 灰化），最后再套一层「单项重置」。
		 */
		private ConfigurationScreen.ConfigurationSectionScreen.Element filterEntry(
				ConfigurationScreen.ConfigurationSectionScreen.Context context, String key,
				ConfigurationScreen.ConfigurationSectionScreen.Element element) {
			ConfigurationScreen.ConfigurationSectionScreen.Element working = applyValueSlider(element, context.keylist(), key);
			working = applyScreenShakeState(key, working);
			return withItemReset(context, key, working);
		}

		/**
		 * 需要滑动条的数值项：原生控件是文本框（double）/ 只有 int 才给滑块，
		 * 这里统一换成滑动条（缩放渐显 / 渐隐 / 停留 三个秒数，以及「标组轮廓的粗细」）。
		 */
		private ConfigurationScreen.ConfigurationSectionScreen.Element applyValueSlider(
				ConfigurationScreen.ConfigurationSectionScreen.Element element, List<String> keylist,
				String key) {
			SliderSpec spec = sliderSpec(keylist, key);
			if (spec == null) {
				return element;
			}
			Component tooltip = element.tooltip() == null ? Component.empty() : element.tooltip();
			ValueSlider widget = new ValueSlider(spec);
			widget.setTooltip(Tooltip.create(tooltip));
			return new ConfigurationScreen.ConfigurationSectionScreen.Element(element.name(), tooltip, widget);
		}

		/**
		 * 震屏关闭时，把震屏相关参数条目变成灰色且不可点击 / 不可输入。
		 *
		 * <p>只处理 screen_shake_enabled 以外的震屏参数；其它条目原样返回。
		 * 条目本身仍然显示，方便玩家看到默认值。
		 */
		private ConfigurationScreen.ConfigurationSectionScreen.Element applyScreenShakeState(
				String key, ConfigurationScreen.ConfigurationSectionScreen.Element element) {
			if (!isScreenShakeDependentKey(key) || FullFunnyConfig.supernovaScreenShakeEnabled()) {
				return element;
			}
			// 得到实际控件。数值项可能延迟创建 widget；这里显式取一次并把它放进新 Element，
			// 这样列表后续直接使用这个已禁用的控件。
			AbstractWidget widget = element.widget();
			if (widget == null) {
				widget = element.getWidget(Minecraft.getInstance().options);
			}
			if (widget != null) {
				widget.active = false;
				if (widget instanceof EditBox editBox) {
					editBox.setEditable(false);
					editBox.setTextColor(0x707070);
				}
			}
			Component grayName = element.name() == null
					? Component.empty()
					: element.name().copy().withStyle(ChatFormatting.GRAY);
			return new ConfigurationScreen.ConfigurationSectionScreen.Element(
					grayName, element.tooltip(), widget, element.option(), element.undoable());
		}

		/**
		 * <b>★ 每一项单独重置</b> —— 给这一行的数值控件左边加一个写着「重置」的按钮。
		 *
		 * <p>不是所有行都加：只有<b>真正对应一个配置值</b>的行才有（分区入口、列表入口没有），
		 * 判据就是能从当前分区的 {@code entries} 里按 key 找回
		 * {@link ModConfigSpec.ConfigValue}；找不到就原样返回。
		 *
		 * <p>点一下 = 把这一项写成 {@code getDefault()}，然后立刻落盘并让当前配置页重建一遍
		 * （细节见 {@link #resetSingle}）。已经是默认值时按钮变灰、点不动。
		 */
		private ConfigurationScreen.ConfigurationSectionScreen.Element withItemReset(
				ConfigurationScreen.ConfigurationSectionScreen.Context context, String key,
				ConfigurationScreen.ConfigurationSectionScreen.Element element) {
			if (!element.undoable()) {
				// 列表（ListValueSpec）/ 超长字符串 / 分区入口：没有「默认值」这个概念。
				return element;
			}
			ModConfigSpec.ConfigValue<?> value = findValue(context, key);
			if (value == null) {
				return element;
			}
			AbstractWidget widget = element.widget();
			if (widget == null) {
				widget = element.getWidget(Minecraft.getInstance().options);
			}
			if (widget == null || widget instanceof ResetRow) {
				return element;
			}
			Component name = element.name() == null ? Component.empty() : element.name();
			Tooltip tooltip = Tooltip.create(Component.translatable(RESET_ONE_TOOLTIP_KEY, name));
			ResetRow row = new ResetRow(widget, tooltip, () -> resetSingle(value), () -> isModified(value));
			return new ConfigurationScreen.ConfigurationSectionScreen.Element(
					element.name(), element.tooltip(), row, element.undoable());
		}

		/**
		 * 把<b>一项</b>写成默认值，并让「当前打开的那个配置页」立刻反映出来。
		 *
		 * <p>四个细节，都不是随便写的：
		 * <ul>
		 *   <li><b>走撤销栈</b>：和「全部重置」一样压一个 {@code undoManager} 步骤 ——
		 *       否则两个重置按钮一个能撤销、一个不能，玩家会以为单项重置「撤不回去」。</li>
		 *   <li><b>立刻落盘</b>：原版的保存时机是「关闭界面时如果改过就 save」，
		 *       而单项重置可能连点好几项再看别的，靠 onClose 会丢掉。</li>
		 *   <li><b>用 {@code rebuild()} 刷新，不能 {@code setScreen(当前页)}</b>：
		 *       配置页的控件是在 {@code init()}（内部走 {@code rebuild}）里按「当前值」造的，
		 *       不重建就停在旧数字上。而 {@code Screen#init} 只在第一次 {@code setScreen} 时
		 *       真正调用 {@code init()}（{@code initialized} 标记），同一个对象再
		 *       {@code setScreen} 一次只会 {@code repositionElements()} —— 界面不会刷新。
		 *       父页也一起重建：从子页重置后按「完成」回到父页时，父页不会重新 init。</li>
		 *   <li>已经被改成默认值的项直接跳过（按钮本来就是灰的，双保险）。</li>
		 * </ul>
		 */
		private void resetSingle(ModConfigSpec.ConfigValue<?> value) {
			// 见 activeSection(...)：子页里的行由顶层过滤器创建，回调里的 this 是顶层页。
			Section target = activeSection(this);
			if (isModified(value)) {
				Object before = value.getRaw();
				Object after = value.getDefault();
				target.undoManager.add(v -> {
					setRaw(value, v);
					target.changed = true;
				}, after, v -> {
					setRaw(value, v);
					target.changed = true;
				}, before);
			}
			FullFunnyConfig.saveCommonConfig();
			// 当前页刷新就够（这一项只显示在本页）；但父页的控件也按旧值建过，
			// 一起重建最省事，避免返回父页时看到旧数字。
			target.refreshOpenScreens(false);
		}

		/**
		 * 玩家眼前真正显示着的那个分区。
		 *
		 * <p>为什么不能直接用 {@code this}：每行的「重置」按钮是由<b>顶层</b>分区注册的
		 * {@code Filter} 创建的（NeoForge 的子页直接继承父页的 {@code context.filter}），
		 * 所以站在「重击特效」这类子页上按行重置时，回调里的 {@code this} 其实是顶层页。
		 * 拿它去 {@code rebuild()} 只会重建<b>看不见的</b>顶层，玩家眼前那一页纹丝不动 ——
		 * 和最初「点了没反应」的现象一模一样。用 {@code Minecraft#screen} 拿当前页就都对了。
		 *
		 * <p>{@code fallback} 用于极端情况（例如界面还没挂上去），此时退回调用者自己。
		 */
		private static Section activeSection(Section fallback) {
			return Minecraft.getInstance().screen instanceof Section section ? section : fallback;
		}

		/**
		 * 重建「当前页 + 来路上的所有父页」的控件列表。
		 *
		 * <p>{@code rebuild()} 只清空当前页的 {@code OptionsList} 再按配置里的 raw 值重建，
		 * 这正是原版 undo / reset 用的刷新方式（不会触发 {@code ScreenEvent.Closing}，
		 * 也不会重新走一遍 {@code init()}）。
		 *
		 * <p>{@code dropCaches} 为 {@code true} 时还会丢掉沿途每一页的 {@code sectionCache}：
		 * 「全部重置」会改到<b>所有子页</b>的值，而这些子页对象是第一次打开时按当时的 raw 值
		 * 造好并缓存下来的；不丢缓存的话，再次打开它们会直接复用旧控件（点「完成」时
		 * 旧控件还会把旧值写回去），看起来就像重置只对当前页生效。
		 */
		private void refreshOpenScreens(boolean dropCaches) {
			// ★ 起点必须是「当前显示的那一页」，不是 this（原因见 activeSection）。
			Section screen = activeSection(this);
			while (true) {
				if (dropCaches) {
					screen.sectionCache.clear();
				}
				screen.rebuild();
				// 父页一定是本类的 Section（子页入口由本类创建）；顶层父页是 ConfigurationScreen，停。
				if (screen.lastScreen instanceof Section parent) {
					screen = parent;
				} else {
					return;
				}
			}
		}

		/** 从当前页沿 {@code lastScreen} 找到顶层分区（整个配置文件的入口页）。 */
		private Section topSection() {
			Section top = activeSection(this);
			while (top.lastScreen instanceof Section parent) {
				top = parent;
			}
			return top;
		}

		/**
		 * <b>★ 真正的「取消」</b>：把本次打开配置界面以来的所有修改还原、落盘，然后退出。
		 *
		 * <p>为什么需要它：NeoForge 自带的中文语言文件把 {@code Undo} 翻成了「取消」，
		 * 底部原来那个「取消」其实只撤销一步，玩家越点越回不去。这里把撤销按钮改名
		 * 「撤销」（见 {@link #createUndoButton()}），另加这个按钮做玩家真正想要的取消：
		 * <ul>
		 *   <li>还原的是 {@link #sessionSnapshot}（<b>顶层分区</b>构造时拍的整文件快照），
		 *       所以不管当前在哪一页，改过的值都会回到刚打开界面时的样子；</li>
		 *   <li>还原后立刻 {@code save()}：本模组的滑动条和两个重置按钮都会即时落盘，
		 *       只改内存不写文件的话，下次启动又会看到被「取消」掉的值；</li>
		 *   <li>把 {@code changed} 清掉，再让顶层分区走一次正常的 {@code onClose()}：
		 *       既不会在退出时把当前控件的旧值再写一遍，也能保留原版的 autoClose
		 *       （只有一个配置类型时直接回到模组列表）和重启提示逻辑。</li>
		 * </ul>
		 */
		private void cancelEverything() {
			Section top = topSection();
			if (top.sessionSnapshot != null) {
				restoreValues(top.sessionSnapshot);
			}
			FullFunnyConfig.saveCommonConfig();
			top.changed = false;
			// 既然全部还原了，就不该再弹「需要重启游戏 / 世界」的确认框。
			top.needsRestart = ModConfigSpec.RestartType.NONE;
			// 顶层分区的 lastScreen 是 ConfigurationScreen；它的 added() 会按 autoClose
			// 继续退回模组列表。这里不能只 setScreen(lastScreen) 当前页，否则中间层不会收尾。
			top.onClose();
		}

		/**
		 * 底部「撤销」按钮：用本类自己的翻译键，避免 NeoForge 中文把 Undo 显示成「取消」。
		 * 逻辑与原生一致 —— 撤销一步后重建当前页（也重建父页，防止返回时看到旧值）。
		 */
		@Override
		protected void createUndoButton() {
			this.undoButton = Button.builder(Component.translatable(UNDO_KEY), button -> {
				this.undoManager.undo();
				refreshOpenScreens(false);
			}).tooltip(Tooltip.create(Component.translatable(UNDO_TOOLTIP_KEY)))
					.width(Button.SMALL_WIDTH)
					.build();
			this.undoButton.active = false;
		}

		/**
		 * 底部一排：<b>撤销 / 全部重置 / 取消 / 完成</b>。
		 *
		 * <p>为什么整个重写而不是调 {@code super.addFooter()}：原生只放三个按钮
		 * （撤销 / 重置 / 完成，宽度各 {@link Button#SMALL_WIDTH}），加不下第四个。
		 * 这里按窗口宽度平分四份，窄窗口下自动缩到 60 像素，不会超出屏幕。
		 * 顶层页没有可撤销 / 可重置的项时（只有子页入口），仍然显示「取消 / 完成」。
		 */
		@Override
		protected void addFooter() {
			int spacing = 8;
			int buttonWidth = Mth.clamp((this.width - 40 - 3 * spacing) / 4, 60,
					Button.SMALL_WIDTH);
			if (this.undoButton != null) {
				this.undoButton.setWidth(buttonWidth);
			}
			if (this.resetButton != null) {
				this.resetButton.setWidth(buttonWidth);
			}
			this.cancelButton.setWidth(buttonWidth);
			this.doneButton.setWidth(buttonWidth);

			LinearLayout footer = this.layout.addToFooter(LinearLayout.horizontal().spacing(spacing));
			if (this.undoButton != null) {
				footer.addChild(this.undoButton);
			}
			if (this.resetButton != null) {
				footer.addChild(this.resetButton);
			}
			footer.addChild(this.cancelButton);
			footer.addChild(this.doneButton);
		}
	}

	/** 写回配置值（{@code ConfigValue<?>} 的泛型在运行期已擦除，只能走原生类型）。 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void setRaw(ModConfigSpec.ConfigValue<?> value, Object raw) {
		((ModConfigSpec.ConfigValue) value).set(raw);
	}

	/**
	 * 这一项是不是被改过（= 重置按钮该不该亮）。
	 *
	 * <p>数值带容差：滑动条按步长取整后可能出现 {@code 0.7000000000000001} 这种表示误差，
	 * 用 {@code Objects.equals} 会把它当成「改过」，于是重置按钮永远亮着、点了也不灭。
	 */
	private static boolean isModified(ModConfigSpec.ConfigValue<?> value) {
		Object raw = value.getRaw();
		Object def = value.getDefault();
		if (raw instanceof Number r && def instanceof Number d) {
			return Math.abs(r.doubleValue() - d.doubleValue()) > 1.0E-9D;
		}
		return !Objects.equals(raw, def);
	}

	/** 从当前分区的条目里按 key 找回配置值；不是配置值（分区 / 列表）时返回 {@code null}。 */
	private static ModConfigSpec.@Nullable ConfigValue<?> findValue(
			ConfigurationScreen.ConfigurationSectionScreen.Context context, String key) {
		for (UnmodifiableConfig.Entry entry : context.entries()) {
			if (key.equals(entry.getKey()) && entry.getRawValue() instanceof ModConfigSpec.ConfigValue<?> value) {
				return value;
			}
		}
		return null;
	}

	/** 震屏相关参数（不含开关本身）。 */
	private static boolean isScreenShakeDependentKey(String key) {
		return key != null
				&& (key.endsWith("screen_shake_min_fall_height")
						|| key.endsWith("screen_shake_min_damage")
						|| key.endsWith("screen_shake_min_amplitude")
						|| key.endsWith("screen_shake_max_amplitude")
						|| key.endsWith("screen_shake_mass_kill_count")
						|| key.endsWith("screen_shake_min_duration")
						|| key.endsWith("screen_shake_max_duration")
						|| key.endsWith("screen_shake_damage_ratio"));
	}

	// ------------------------------------------------------------------
	// 滑动条：三个「缩放秒数」+ 标组轮廓粗细 + 飞盘外轮廓粗细
	// ------------------------------------------------------------------
	private static final String ZOOM_HINT_PATH = "whirlwind_launcher.gui.zoom_hint.";
	private static final String ZOOM_HINT_SECONDS_KEY = "gui.full_funny.whirlwind_launcher.zoom_hint.seconds";
	/** 缩放时长滑动条一档 = 0.1 秒（1.5 秒 15 档、15 秒 150 档，手感都对）。 */
	private static final double SECONDS_STEP = 0.1D;

	/** 标组轮廓粗细：它在配置文件里的完整路径。 */
	private static final String OUTLINE_PATH = "supernova_warhammer.outline_thickness";
	/** 飞盘外轮廓粗细：同样是完整路径（和标组轮廓是两项独立配置）。 */
	private static final String DISC_OUTLINE_PATH = "throwing_disc.outline_thickness";
	/** 轮廓粗细滑动条上显示的单位（{@code %s} = 像素值）。 */
	private static final String OUTLINE_PIXELS_KEY = "gui.full_funny.config.outline_thickness.value";
	/** 轮廓粗细一档 = 0.5 像素（0.5 ~ 16.0 共 32 档）。 */
	private static final double OUTLINE_STEP = 0.5D;

	/** 一条滑动条：取值范围 + 每档步长 + 显示格式 + 它写回哪个配置项。 */
	private record SliderSpec(double min, double max, double step, String messageKey,
			ModConfigSpec.DoubleValue value) {
	}

	/**
	 * 判断这一条配置是不是要用滑动条的数值项。
	 *
	 * <p>用完整路径匹配（{@code whirlwind_launcher.gui.zoom_hint.fade_in}、
	 * {@code supernova_warhammer.outline_thickness}），而不是只看 key ——
	 * 别的页面以后也可能有同名项。
	 */
	@Nullable
	private static SliderSpec sliderSpec(List<String> keylist, String key) {
		String path = String.join(".", keylist) + "." + key;
		if (OUTLINE_PATH.equals(path)) {
			return new SliderSpec(0.5D, 16.0D, OUTLINE_STEP, OUTLINE_PIXELS_KEY,
					FullFunnyConfig.SUPERNOVA_OUTLINE_THICKNESS);
		}
		if (DISC_OUTLINE_PATH.equals(path)) {
			return new SliderSpec(0.5D, 16.0D, OUTLINE_STEP, OUTLINE_PIXELS_KEY,
					FullFunnyConfig.THROWING_DISC_OUTLINE_THICKNESS);
		}
		if (!path.startsWith(ZOOM_HINT_PATH)) {
			return null;
		}
		return switch (path.substring(ZOOM_HINT_PATH.length())) {
			case "fade_in" -> new SliderSpec(0.0D, 1.5D, SECONDS_STEP, ZOOM_HINT_SECONDS_KEY,
					FullFunnyConfig.ZOOM_HINT_FADE_IN);
			case "hold" -> new SliderSpec(0.0D, 15.0D, SECONDS_STEP, ZOOM_HINT_SECONDS_KEY,
					FullFunnyConfig.ZOOM_HINT_HOLD);
			case "fade_out" -> new SliderSpec(0.0D, 1.5D, SECONDS_STEP, ZOOM_HINT_SECONDS_KEY,
					FullFunnyConfig.ZOOM_HINT_FADE_OUT);
			default -> null;
		};
	}

	/** 按滑动条的步长格式化：整数不带小数点（{@code 5} / {@code 0.5} / {@code 3}）。 */
	private static String formatValue(double value, double step) {
		int decimals = step >= 1.0D ? 0 : (step >= 0.1D ? 1 : 2);
		if (decimals == 0) {
			return Long.toString(Math.round(value));
		}
		String text = String.format(Locale.ROOT, "%." + decimals + "f", value);
		while (text.endsWith("0")) {
			text = text.substring(0, text.length() - 1);
		}
		if (text.endsWith(".")) {
			text = text.substring(0, text.length() - 1);
		}
		return text;
	}

	/**
	 * 数值滑动条：内部 0~1 的百分比映射到 [min, max]，按步长取整后写回配置。
	 *
	 * <p>为什么不直接返回 {@code ModConfigSpec.DoubleValue}：NeoForge 的配置界面把 double
	 * 一律画成文本框（{@code createDoubleValue → createNumberBox}），只有 int 才给滑块。
	 * 玩家要求这几个数值「都是滑动条」，所以在过滤器里把控件换掉。
	 */
	private static final class ValueSlider extends AbstractSliderButton {
		private final SliderSpec spec;
		/** {@code super()} 里会先调一次 {@link #updateMessage()}，那时字段还没赋值 —— 用它挡住。 */
		private boolean ready;

		private ValueSlider(SliderSpec spec) {
			super(0, 0, Button.DEFAULT_WIDTH, Button.DEFAULT_HEIGHT, Component.empty(),
					fraction(spec.value().getRaw(), spec.min(), spec.max()));
			this.spec = spec;
			this.ready = true;
			this.updateMessage();
		}

		private static double fraction(double value, double min, double max) {
			return max <= min ? 0.0D : Mth.clamp((value - min) / (max - min), 0.0D, 1.0D);
		}

		/** 当前滑块位置换算成实际值（按步长取整，夹在范围内）。 */
		private double snapped() {
			double raw = this.spec.min() + this.value * (this.spec.max() - this.spec.min());
			double step = this.spec.step();
			double snapped = Math.round(raw / step) * step;
			return Mth.clamp(snapped, this.spec.min(), this.spec.max());
		}

		@Override
		protected void updateMessage() {
			if (!this.ready) {
				this.setMessage(Component.empty());
				return;
			}
			this.setMessage(Component.translatable(this.spec.messageKey(),
					formatValue(this.snapped(), this.spec.step())));
		}

		@Override
		protected void applyValue() {
			if (!this.ready) {
				return;
			}
			double value = this.snapped();
			this.value = fraction(value, this.spec.min(), this.spec.max());
			// 只改内存：拖动时每帧都会走到这里，写盘留到松手（见 onRelease）。
			this.spec.value().set(value);
			this.updateMessage();
		}

		/**
		 * 26.1.2：鼠标松开改成覆写 {@code AbstractWidget#onRelease(MouseButtonEvent)}
		 * （原来的 {@code mouseReleased(double, double, int)} 一一对应）。
		 * {@code AbstractSliderButton.onRelease} 负责结束拖拽并播放点击音，所以必须先调 super。
		 */
		@Override
		public void onRelease(MouseButtonEvent event) {
			super.onRelease(event);
			if (this.ready) {
				// ConfigValue#set 只改内存，原生控件是退出界面时统一保存的；这里松手就落盘。
				FullFunnyConfig.saveCommonConfig();
			}
		}
	}

	// ------------------------------------------------------------------
	// ★ 本单：单项重置行
	// ------------------------------------------------------------------

	/**
	 * <b>一行 = 「重置」按钮 + 原来的控件</b>。
	 *
	 * <p>为什么不能直接把按钮塞进列表：NeoForge 的配置列表每行只有两列
	 * （{@code OptionsList#addSmall(标签, 控件)}，各 150 宽），没有第三列可用。
	 * 所以这里把「控件」换成一个复合控件：左边固定宽度画重置按钮，右边留给原控件。
	 * 总宽仍是原来那 150，整行不会歪。
	 *
	 * <p>按钮文案用文字而不是符号：玩家反馈原来的「↺」图标看不出是干什么的
	 * （很多字体里那个字符还画成一个小方块）。现在直接写「重置」（英文「Reset」），
	 * 宽度按当前字体的文字宽度算，按钮不会因为语言变长而被截断。
	 *
	 * <p>事件是<b>手动转发</b>的：本类不是 {@code ContainerEventHandler}（那套要求子控件进
	 * {@code children()} 列表），所以点击 / 拖动 / 键盘都自己判断落在哪一半，再转给对应的子控件。
	 * 这样文本框还能正常打字、滑动条还能正常拖。
	 */
	private static final class ResetRow extends AbstractWidget {

		/** 重置按钮的最小宽度（文字很短的语言也不至于挤成一个点）。 */
		private static final int MIN_RESET_WIDTH = 20;
		/** 重置按钮的最大宽度（留出足够空间给右边的数值控件）。 */
		private static final int MAX_RESET_WIDTH = 52;
		/** 文字两侧留白。 */
		private static final int RESET_PADDING = 8;
		/** 重置按钮与控件之间的空隙。 */
		private static final int GAP = 2;

		private final AbstractWidget value;
		private final Button reset;
		/** 按钮实际宽度（按「重置」二字的宽度算出来，见 {@link #measureResetWidth()}）。 */
		private final int resetWidth;
		private final java.util.function.BooleanSupplier modified;

		private ResetRow(AbstractWidget value, Tooltip tooltip, Runnable action,
				java.util.function.BooleanSupplier modified) {
			// 总宽保持原控件宽度（150），把差值让给重置按钮 —— 行宽不变，标签列不会错位。
			super(0, 0, value.getWidth(), Math.max(Button.DEFAULT_HEIGHT, value.getHeight()), Component.empty());
			this.value = value;
			this.modified = modified;
			this.resetWidth = measureResetWidth();
			this.reset = Button.builder(Component.translatable(RESET_ONE_KEY), button -> action.run())
					.bounds(0, 0, this.resetWidth, Button.DEFAULT_HEIGHT)
					.tooltip(tooltip)
					.build();
		}

		/** 按钮宽度 = 文字宽度 + 两侧留白，夹在 [MIN_RESET_WIDTH, MAX_RESET_WIDTH]。 */
		private static int measureResetWidth() {
			int text = Minecraft.getInstance().font.width(Component.translatable(RESET_ONE_KEY));
			return Mth.clamp(text + RESET_PADDING, MIN_RESET_WIDTH, MAX_RESET_WIDTH);
		}

		/**
		 * 26.1.2：{@code renderWidget} 改名为 {@code extractWidgetRenderState}，
		 * 参数类型 {@code GuiGraphics} → {@link GuiGraphicsExtractor}；
		 * 子控件的 {@code render(...)} 对应改成 {@code extractRenderState(...)}。
		 */
		@Override
		protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			int x = this.getX();
			int y = this.getY();
			int valueWidth = Math.max(40, this.getWidth() - this.resetWidth - GAP);
			// 位置每帧重新摆一次：列表只在 render 里把「本控件」摆到位，子控件得跟着走。
			this.value.setX(x + this.resetWidth + GAP);
			this.value.setY(y);
			this.value.setWidth(valueWidth);
			this.value.extractRenderState(graphics, mouseX, mouseY, partialTick);

			this.reset.setX(x);
			this.reset.setY(y);
			this.reset.setHeight(this.getHeight());
			// 已经是默认值 ⇒ 按钮灰掉（点了也没有变化）。
			this.reset.active = this.modified.getAsBoolean();
			this.reset.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}

		/** 26.1.2：{@code (mouseX, mouseY, button)} → {@link MouseButtonEvent}。 */
		@Override
		public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
			if (this.reset.active && this.reset.isMouseOver(event.x(), event.y())) {
				return this.reset.mouseClicked(event, doubleClick);
			}
			return this.value.mouseClicked(event, doubleClick);
		}

		@Override
		public boolean mouseReleased(MouseButtonEvent event) {
			return this.value.mouseReleased(event)
					|| this.reset.mouseReleased(event);
		}

		@Override
		public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
			return this.value.mouseDragged(event, dragX, dragY);
		}

		@Override
		public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			return this.value.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
		}

		@Override
		public boolean keyPressed(KeyEvent event) {
			// 文本框要靠这个收字符、光标键；Enter / 空格不转发（避免误触发按钮）。
			return this.value.keyPressed(event);
		}

		@Override
		public boolean charTyped(CharacterEvent event) {
			return this.value.charTyped(event);
		}

		@Override
		public void setFocused(boolean focused) {
			super.setFocused(focused);
			// 焦点必须透传：EditBox 只有自己 isFocused() 为真时才会画光标、接受输入。
			this.value.setFocused(focused);
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput narration) {
			this.value.updateNarration(narration);
		}
	}

	/** 由 {@link FullFunnyMod} 的构造函数在客户端调一次。 */
	public static void register(ModContainer container) {
		container.registerExtensionPoint(IConfigScreenFactory.class, new FullFunnyConfigScreen());
		FullFunnyMod.LOGGER.info("[full_funny] config screen registered: mod list -> Config");
	}
}
