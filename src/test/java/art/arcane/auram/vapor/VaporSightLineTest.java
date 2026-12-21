package art.arcane.auram.vapor;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VaporSightLineTest {
    private final BlockPos origin = new BlockPos(0, 64, 0);
    private final Vec3 calm = VaporSightLine.velocity(Vec3.ZERO);

    private VaporSightLine across(double east, double rise) {
        Vec3 center = Vec3.atCenterOf(origin).add(east, rise, 0);
        return new VaporSightLine(center.add(0, 0, -4), center.add(0, 0, 4), point -> false);
    }

    @Test
    public void smokeRisesFromAnEmitterButNotThroughACeiling() {
        var ray = across(0, 2);
        assertTrue(ray.plume(origin, 0.14f, 0, -1, calm, cell -> true));
        assertFalse(ray.plume(origin, 0.14f, 0, -1, calm, cell -> cell.getY() != 65));
        assertFalse(across(0, 6).plume(origin, 0.14f, 0, -1, calm, cell -> true));
    }

    @Test
    public void burstMovesDownwindThenExpires() {
        var east = VaporSightLine.velocity(new Vec3(1, 0, 0));
        var ray = across(5, 1);
        assertFalse(ray.plume(origin, 1, 1, 0, east, cell -> true));
        assertTrue(ray.plume(origin, 1, 1, 9, east, cell -> true));
        assertFalse(ray.plume(origin, 1, 1, 9, east, cell -> cell.getX() != 2));
        assertFalse(ray.plume(origin, 1, 1, 9, calm, cell -> true));
        assertTrue(VaporSightLine.active(31));
        assertFalse(VaporSightLine.active(32));
        assertFalse(VaporSightLine.active(-1));
    }

    @Test
    public void ventMasksOnlyItsOwnSectionOfTheRay() {
        var ray = new VaporSightLine(new Vec3(-4, 64.5, 0.5), new Vec3(6, 64.5, 0.5), point -> point.x < 2);
        assertFalse(ray.plume(origin, 1, 0, 0, calm, cell -> true));
        assertTrue(ray.plume(origin.east(4), 1, 0, 0, calm, cell -> true));
        assertFalse(ray.plume(origin.east(4), 0.001f, 0, 0, calm, cell -> true));
        assertFalse(ray.nearby(origin.east(20), VaporSightLine.REACH));
    }
}
