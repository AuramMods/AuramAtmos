package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.WeatherCommands;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.commands.WeatherCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WeatherCommand.class)
abstract class WeatherCommandMixin {
    @Inject(method = "register", at = @At("HEAD"), cancellable = true)
    private static void auram$localWeatherCommands(CommandDispatcher<CommandSourceStack> dispatcher, CallbackInfo callback) {
        WeatherCommands.register(dispatcher);
        callback.cancel();
    }
}
