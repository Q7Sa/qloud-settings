package net.q7sa.qloudsettings.mixin;

import net.minecraft.client.Options;
import net.q7sa.qloudsettings.QloudSettingsClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks the game's own options save so user edits trigger debounced passive sync
 * without needing a background filesystem watcher.
 */
@Mixin(Options.class)
public abstract class OptionsMixin {
    @Inject(method = "save", at = @At("TAIL"))
    private void qloud$onOptionsSaved(CallbackInfo ci) {
        QloudSettingsClient.onGameOptionsSaved();
    }
}
