package art.arcane.auram.weather;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.eventbus.api.Event;

public record StormFlash(ResourceLocation dimension, long gameTick, int blockX, int blockZ, float strength) {
    public static final int CELL_CHUNKS = 13;
    public static final float DURATION_SECONDS = 0.49f;

    public int cellX() {
        return Math.floorDiv(blockX, CELL_CHUNKS * 16);
    }

    public int cellZ() {
        return Math.floorDiv(blockZ, CELL_CHUNKS * 16);
    }

    void encode(FriendlyByteBuf buffer) {
        buffer.writeResourceLocation(dimension);
        buffer.writeVarLong(gameTick);
        buffer.writeInt(blockX);
        buffer.writeInt(blockZ);
        buffer.writeFloat(strength);
    }

    static StormFlash decode(FriendlyByteBuf buffer) {
        return new StormFlash(buffer.readResourceLocation(), buffer.readVarLong(),
                buffer.readInt(), buffer.readInt(), buffer.readFloat());
    }

    public static final class Started extends Event {
        private final ServerLevel level;
        private final StormFlash flash;

        Started(ServerLevel level, StormFlash flash) {
            this.level = level;
            this.flash = flash;
        }

        public ServerLevel level() {
            return level;
        }

        public StormFlash flash() {
            return flash;
        }
    }

    public static final class Received extends Event {
        private final StormFlash flash;

        public Received(StormFlash flash) {
            this.flash = flash;
        }

        public StormFlash flash() {
            return flash;
        }
    }
}
