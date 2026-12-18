package art.arcane.auram.field;

import art.arcane.auram.atmos.AuramAtmos;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class FieldCoordinates {
    private static volatile Function<Level, UnaryOperator<Vec3>> frames = level -> null;

    private FieldCoordinates() {}

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public static void connect(InterModProcessEvent event) {
        event.getIMCStream("cubism_field_position_v1"::equals)
                .filter(message -> "cubism".equals(message.senderModId()))
                .forEach(message -> frames = (Function<Level, UnaryOperator<Vec3>>) message.messageSupplier().get());
    }

    public static UnaryOperator<Vec3> frame(Level level) {
        return frames.apply(level);
    }

    public record Observer(UnaryOperator<Vec3> frame, Vec3 origin, Vec3 feet) {
        public static Observer of(ServerPlayer player, Vec3 origin) {
            var frame = FieldCoordinates.frame(player.serverLevel());
            Vec3 feet = player.position();
            return frame == null ? new Observer(null, origin, feet)
                    : new Observer(frame, frame.apply(origin), frame.apply(feet));
        }

        public Vec3 center(BlockPos pos) {
            Vec3 center = Vec3.atCenterOf(pos);
            return frame == null ? center : frame.apply(center);
        }

        public boolean includes(Vec3 center, int range) {
            return center != null && origin != null && feet != null && Math.abs(center.x - origin.x) <= range
                    && Math.abs(center.y - origin.y) <= range && Math.abs(center.z - origin.z) <= range;
        }
    }
}
