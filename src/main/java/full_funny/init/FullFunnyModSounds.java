/*
 *    MCreator note: This file will be REGENERATED on each build.
 */
package full_funny.init;

import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.Registries;

import full_funny.FullFunnyMod;

public class FullFunnyModSounds {
	public static final DeferredRegister<SoundEvent> REGISTRY = DeferredRegister.create(Registries.SOUND_EVENT, FullFunnyMod.MODID);
	public static final DeferredHolder<SoundEvent, SoundEvent> ICE_LAUNCH = REGISTRY.register("ice_launch", () -> SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath("full_funny", "ice_launch")));

	// ★ 飞盘专用音效（玩家要求：字幕不能再显示「三叉戟」）。
	//   音色仍复用原版三叉戟的 ogg（见 sounds.json 的 "type": "event"），只换字幕键，
	//   所以听感不变、字幕变成「飞盘：…」。
	public static final DeferredHolder<SoundEvent, SoundEvent> DISC_THROW = sound("disc_throw");
	public static final DeferredHolder<SoundEvent, SoundEvent> DISC_HIT = sound("disc_hit");
	public static final DeferredHolder<SoundEvent, SoundEvent> DISC_RETURN = sound("disc_return");
	public static final DeferredHolder<SoundEvent, SoundEvent> DISC_RIPTIDE = sound("disc_riptide");

	/**
	 * <b>切换为跟随 / 环绕形态</b>的音效（玩家反馈：字幕显示成「飞盘：返回」而不是「跟随」）。
	 *
	 * <p>根因是切换代码复用了 {@link #DISC_RETURN}，而音效的<b>字幕取自事件本身的
	 * {@code subtitle} 键</b>，不是播放处能临时改的 —— 所以「进入跟随」也被念成「返回」。
	 * 这里单独开一个事件（音色仍复用原版三叉戟的 ogg，听感不变），只换字幕键。
	 */
	public static final DeferredHolder<SoundEvent, SoundEvent> DISC_FOLLOW = sound("disc_follow");

	private static DeferredHolder<SoundEvent, SoundEvent> sound(String name) {
		return REGISTRY.register(name, () -> SoundEvent.createVariableRangeEvent(
				Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, name)));
	}
}