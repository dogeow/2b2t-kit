package dev.twob2tkit.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.twob2tkit.KitClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 注入目标：{@link Minecraft#tick()}。
 * <p>
 * 注入点：{@code HEAD}，Mixin 优先级 2000（偏晚，尽量排在其它 HEAD 注入之后）。
 * 为何在此时机：26.1 里玩家在 {@code tick} 开头就采样 {@code KeyMapping}；
 * 盾构/巡航等导航输入必须在采样之前写好，否则会出现「键已按下但人不走」。
 * 写在 {@code END_CLIENT_TICK} 会太晚。
 */
@Mixin(value = Minecraft.class, priority = 2000)
public abstract class MinecraftTickMixin {
	/** 在玩家采样按键之前分发导航 tick，写入移动/挖掘等输入。 */
	@Inject(method = "tick", at = @At("HEAD"))
	private void kit$tickBeforeMeteor(CallbackInfo info) {
		KitClient.tickNavigation(Minecraft.getInstance());
	}

	/** The first use call consumes a queued press, unlike held or scripted use. */
	@WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 0))
	private void kit$manualStorageUse(Minecraft client, Operation<Void> original) {
		if (client.isWindowActive()) KitClient.manualStorageUse(() -> original.call(client));
		else original.call(client);
	}

	/** Scripted mining drives the normal game-mode API once per tick, even unfocused. */
	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
	private void kit$ownedMining(boolean held, CallbackInfo info) {
		if (dev.twob2tkit.automation.AutomationBridge.ownsMining() || KitClient.borer()!=null && KitClient.borer().ownsMining() || KitClient.chopper()!=null && KitClient.chopper().ownsMining() || KitClient.concrete()!=null && KitClient.concrete().ownsMining() || KitClient.planter()!=null && KitClient.planter().ownsMining()) info.cancel();
	}
}
