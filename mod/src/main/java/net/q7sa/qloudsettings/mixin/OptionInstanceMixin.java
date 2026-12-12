package net.q7sa.qloudsettings.mixin;

import net.minecraft.client.OptionInstance;
import net.q7sa.qloudsettings.QloudSettingsClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Instant sync: every in-game setting change (slider drag, toggle click) goes through
 * {@code OptionInstance#set}. Minecraft itself only writes options.txt when an Options screen
 * closes, so this lets Qloud save + upload a moment after the player stops changing something.
 */
@Mixin(OptionInstance.class)
public abstract class OptionInstanceMixin {
    @Inject(method = "set", at = @At("TAIL"))
    private void qloud$onSet(Object value, CallbackInfo ci) {
        QloudSettingsClient.onOptionValueChanged();
    }
}
