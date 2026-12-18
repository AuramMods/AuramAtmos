package art.arcane.auram.field;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.Test;

import static art.arcane.auram.field.VoxelGrid.VAPOR;
import static art.arcane.auram.field.VoxelGrid.VAPOR_RADIUS;
import static org.junit.Assert.*;

public class VaporWindowTest {
    @Test
    public void guardBlocksCoverTheFullRadiusThroughNegativeSectionBoundaries() {
        for (int block = -116; block <= -80; block++) {
            var origin = VoxelGrid.vaporOriginAround(block, block, block);
            assertEquals(0, origin.x() & 1);
            assertTrue(block - VAPOR_RADIUS - origin.x() >= 1);
            assertTrue(origin.x() + VAPOR.side() - (block + 1 + VAPOR_RADIUS) >= 1);
        }
    }

    @Test
    public void occupancyCopiesPartialSectionsWithTheCorrectWorldOffsets() {
        var origin = new VoxelGrid.Position(-2, -2, -2);
        var solid = new BitSet();
        solid.set(VoxelGrid.SECTIONS.index(15, 15, 15));
        var occupancy = new VoxelOccupancy(origin, Map.of(
                new VoxelGrid.Position(-1, -1, -1), new VoxelOccupancy.SectionOccupancy(solid),
                new VoxelGrid.Position(4, 4, 4), new VoxelOccupancy.SectionOccupancy(new BitSet())));
        BitSet open = occupancy.openBlocks();
        assertTrue(open.get(VAPOR.index(0, 0, 0)));
        assertFalse(open.get(VAPOR.index(1, 1, 1)));
        assertTrue(open.get(VAPOR.index(67, 67, 67)));
        assertFalse(open.get(VAPOR.index(2, 2, 2)));
        assertEquals(new VoxelGrid.Position(16, 16, 16), VAPOR.lastSection(origin));
    }

    @Test
    public void packedRowsMatchBlockByBlockAcrossWordAndWindowBoundaries() {
        var random = new Random(1128);
        var sections = new HashMap<VoxelGrid.Position, VoxelOccupancy.SectionOccupancy>();
        for (int z = -2; z <= 2; z++) {
            for (int y = -2; y <= 2; y++) {
                for (int x = -2; x <= 2; x++) {
                    int variant = random.nextInt(5);
                    if (variant == 0) continue;
                    var blocked = new BitSet();
                    for (int cell = 0; cell < VoxelGrid.SECTIONS.cells(); cell++) {
                        if (variant == 1 || variant > 2 && random.nextInt(3) < variant - 2) blocked.set(cell);
                    }
                    sections.put(new VoxelGrid.Position(x, y, z), new VoxelOccupancy.SectionOccupancy(blocked));
                }
            }
        }
        var edited = new VoxelGrid.Position(-1, 0, 1);
        sections.put(edited, new VoxelOccupancy.SectionOccupancy(new BitSet()));
        var origin = new VoxelGrid.Position(-19, -7, -23);
        var shifted = new VoxelGrid.Position(-17, -9, -20);
        for (var grid : new VoxelGrid[]{VAPOR, VoxelGrid.WIND_BLOCKS, new VoxelGrid(23, 1)}) {
            assertEquals(referenceOpen(grid, origin, sections),
                    new VoxelOccupancy(origin, sections).openBlocks(grid, origin));
            sections.put(edited, sections.get(edited).with(15, 2, 0, true));
            assertEquals(referenceOpen(grid, shifted, sections),
                    new VoxelOccupancy(shifted, sections).openBlocks(grid, shifted));
        }
    }

    @Test
    public void incrementalMaskMatchesRebuildAfterAddRemoveEditAndMove() {
        var empty = new VoxelOccupancy.SectionOccupancy(new BitSet());
        var origin = new VoxelGrid.Position(-3, -7, 5);
        var edited = new VoxelGrid.Position(0, 0, 1);
        var removed = new VoxelGrid.Position(0, 1, 1);
        var added = new VoxelGrid.Position(1, 0, 1);
        var before = new VoxelOccupancy(origin, Map.of(edited, empty, removed, empty));
        var previousOpen = before.openBlocks();
        var previousBytes = previousOpen.toLongArray();
        var after = new VoxelOccupancy(origin, Map.of(edited, empty.with(15, 7, 5, true), added, empty));
        var updated = after.updateOpenBlocks(before, previousOpen);
        assertEquals(after.openBlocks(), updated);
        assertArrayEquals(previousBytes, previousOpen.toLongArray());

        var identical = new VoxelOccupancy(origin, after.sections());
        assertSame(updated, identical.updateOpenBlocks(after, updated));
        var moved = new VoxelOccupancy(new VoxelGrid.Position(-5, -7, 7), after.sections());
        assertEquals(moved.openBlocks(), moved.updateOpenBlocks(after, updated));
    }

    private static BitSet referenceOpen(VoxelGrid grid, VoxelGrid.Position origin,
                                        Map<VoxelGrid.Position, VoxelOccupancy.SectionOccupancy> sections) {
        var open = new BitSet();
        sections.forEach((section, occupancy) -> {
            BitSet blocked = occupancy.occupied();
            for (int cell = 0; cell < VoxelGrid.SECTIONS.cells(); cell++) {
                int x = section.x() * 16 + cell % 16 - origin.x();
                int y = section.y() * 16 + cell / 16 % 16 - origin.y();
                int z = section.z() * 16 + cell / 256 - origin.z();
                if (grid.contains(x, y, z) && !blocked.get(cell)) open.set(grid.index(x, y, z));
            }
        });
        return open;
    }
}
