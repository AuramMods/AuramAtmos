package art.arcane.auram.ship.client;

import art.arcane.auram.ship.ShipFrame;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.List;

/** Moving grids in the client level, captured once per rendered frame. */
public final class ShipFrames {
    private static Boolean sable;
    private static List<ShipFrame> current = List.of();
    private static ClientLevel currentLevel;

    private ShipFrames() {}

    static List<ShipFrame> capture(ClientLevel level) {
        if (sable == null) sable = ModList.get().isLoaded("sable");
        if (!sable || level == null) {
            current = List.of();
        } else {
            List<ShipFrame> frames = new ArrayList<>();
            SableShips.collect(level, frames);
            current = frames;
        }
        currentLevel = level;
        return current;
    }

    static void forget(ClientLevel level) {
        if (currentLevel == level) {
            current = List.of();
            currentLevel = null;
        }
    }
}
