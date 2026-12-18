package art.arcane.auram.rf.client;

import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.field.VoxelGrid.Position;
import net.minecraft.core.BlockPos;
import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;
import java.util.Collection;

import static art.arcane.auram.field.VoxelGrid.BLOCKS;

/** Packs the six half-edges and shared circuit clocks used by Bliss's RF shaders. */
final class RfVolumePacking {
    private RfVolumePacking() {}

    static Bounds bounds(Position base, Collection<RfPresentation.Track> tracks) {
        Bounds region = Bounds.EMPTY;
        for (var track : tracks) {
            BlockPos pos = BlockPos.of(track.edge.position());
            int x = pos.getX() - base.x(), y = pos.getY() - base.y(), z = pos.getZ() - base.z();
            if (BLOCKS.contains(x, y, z)) region = region.include(x, y, z);
            int axis = track.edge.axis();
            x += axis == 0 ? 1 : 0;
            y += axis == 1 ? 1 : 0;
            z += axis == 2 ? 1 : 0;
            if (BLOCKS.contains(x, y, z)) region = region.include(x, y, z);
        }
        return region;
    }

    static void pack(Position base, Bounds bounds, Collection<RfPresentation.Track> tracks, IntBuffer staging) {
        staging.clear();
        staging.limit(bounds.cells() * 4);
        MemoryUtil.memSet(MemoryUtil.memAddress(staging), 0, (long) staging.remaining() * Integer.BYTES);
        for (var track : tracks) {
            BlockPos pos = BlockPos.of(track.edge.position());
            int axis = track.edge.axis();
            int x = pos.getX() - base.x(), y = pos.getY() - base.y(), z = pos.getZ() - base.z();
            int rates = track.packedRates();
            int clock = track.clock.slot + 1;
            put(bounds, staging, x, y, z, axis, rates, clock);
            put(bounds, staging, x + (axis == 0 ? 1 : 0), y + (axis == 1 ? 1 : 0), z + (axis == 2 ? 1 : 0),
                    axis, rates << 16, clock);
        }
    }

    private static void put(Bounds bounds, IntBuffer staging, int x, int y, int z, int axis, int packed, int clock) {
        if (!bounds.contains(x, y, z)) return;
        int offset = bounds.index(x, y, z) * 4;
        staging.put(offset + axis, staging.get(offset + axis) | packed);
        staging.put(offset + 3, clock);
    }

    static int clocks(RfPresentation presentation, IntBuffer staging) {
        int side = BLOCKS.side();
        var clocks = presentation.clocks();
        int rows = (clocks.size() + side - 1) / side;
        staging.clear();
        staging.limit(rows * side * 4);
        for (var clock : clocks) staging.put(clock.slot * 4, clock.encodedPhase());
        return rows;
    }
}
