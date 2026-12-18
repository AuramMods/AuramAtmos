package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Position;

import art.arcane.auram.vapor.Vapor;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.BitSet;

import static art.arcane.auram.field.VoxelGrid.VAPOR;

/** Rasterizes both backends' pulse inputs using the same fine-block paths. */
final class VaporPulse {
    private final VoxelGrid grid;
    private static final int DIAMETER = 2 * Vapor.MAX_RADIUS + 1;
    private final int[] pulseQueue = new int[DIAMETER * DIAMETER * DIAMETER];
    private final IntOpenHashSet visited = new IntOpenHashSet();
    private BitSet open;

    VaporPulse() {
        this(VAPOR);
    }

    VaporPulse(VoxelGrid grid) {
        this.grid = grid;
    }

    @FunctionalInterface
    interface CellConsumer {
        void accept(int index, float amount);
    }

    void visit(VaporVolume.Source source, Position origin, BitSet open, CellConsumer consumer) {
        this.open = open;
        int side = grid.side();
        int plane = side * side;
        int x = source.position().x() - origin.x();
        int y = source.position().y() - origin.y();
        int z = source.position().z() - origin.z();
        if (source.density() == 0 || !grid.contains(x, y, z) || !open.get(grid.index(x, y, z))) return;
        if (source.radius() == 0) {
            consumer.accept(grid.index(x, y, z), source.density());
            return;
        }

        // Visit only cells connected to the pulse center within its radius.
        visited.clear();
        int center = grid.index(x, y, z);
        int tail = visit(center, 0);
        int radiusSquared = source.radius() * source.radius();
        for (int head = 0; head < tail; head++) {
            int offset = pulseQueue[head];
            int px = offset % side;
            int py = offset / side % side;
            int pz = offset / plane;
            int dx = px - x, dy = py - y, dz = pz - z;
            int distanceSquared = dx * dx + dy * dy + dz * dz;
            float fade = 1.0f - (float) Math.sqrt(distanceSquared) / (source.radius() + 1);
            consumer.accept(offset, source.density() * fade * fade);
            if (px > 0 && distanceSquared - 2 * dx + 1 <= radiusSquared) tail = visit(offset - 1, tail);
            if (px + 1 < side && distanceSquared + 2 * dx + 1 <= radiusSquared) tail = visit(offset + 1, tail);
            if (py > 0 && distanceSquared - 2 * dy + 1 <= radiusSquared) tail = visit(offset - side, tail);
            if (py + 1 < side && distanceSquared + 2 * dy + 1 <= radiusSquared) tail = visit(offset + side, tail);
            if (pz > 0 && distanceSquared - 2 * dz + 1 <= radiusSquared) tail = visit(offset - plane, tail);
            if (pz + 1 < side && distanceSquared + 2 * dz + 1 <= radiusSquared) tail = visit(offset + plane, tail);
        }
    }

    private int visit(int offset, int tail) {
        if (!open.get(offset) || !visited.add(offset)) return tail;
        pulseQueue[tail] = offset;
        return tail + 1;
    }

}
