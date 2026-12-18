package art.arcane.auram.ship.client;

import art.arcane.auram.ship.ShipFrame;
import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;

import java.util.List;

/** The only class that reads Sable. Load it only when Sable is installed. */
final class SableShips {
    private SableShips() {}

    static void collect(ClientLevel level, List<ShipFrame> into) {
        ClientSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) return;
        for (ClientSubLevel ship : container.getAllSubLevels()) {
            if (ship == null || ship.isRemoved()) continue;
            var bounds = ship.getPlot().getBoundingBox();
            if (bounds == BoundingBox3i.EMPTY) continue;
            // Sable's render pose is cached for this frame's partial tick, so it matches the drawn hull.
            var pose = ship.renderPose();
            into.add(new ShipFrame(ship.getUniqueId(), bounds.minX(), bounds.minY(), bounds.minZ(),
                    bounds.maxX(), bounds.maxY(), bounds.maxZ(),
                    pose.position(), pose.orientation(), pose.rotationPoint(), pose.scale()));
        }
    }
}
