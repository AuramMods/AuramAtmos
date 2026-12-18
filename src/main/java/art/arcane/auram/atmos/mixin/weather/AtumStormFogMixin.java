package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.WeatherClient;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.irisshaders.iris.Iris;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.teammetallurgy.atum.client.ClientEvents", remap = false)
abstract class AtumStormFogMixin {
    @ModifyExpressionValue(method = "renderFog", at = @At(value = "FIELD",
            target = "Lcom/teammetallurgy/atum/world/SandstormHandler;stormStrength:F", opcode = Opcodes.GETFIELD))
    private static float auram$useLocalSandstormFog(float strength) {
        return WeatherClient.hasAtumWeather() && "AuramBliss".equals(Iris.getCurrentPackName()) ? 0f : strength;
    }
}
