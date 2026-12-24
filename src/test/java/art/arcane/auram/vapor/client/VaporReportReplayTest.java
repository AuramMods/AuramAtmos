package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.vapor.client.VaporCompute.Step;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class VaporReportReplayTest {
    private static final int SIDE = 64;

    private static Step[] steps(Step... taken) {
        Step[] steps = new Step[16];
        for (Step step : taken) steps[(int) (step.sequence() % steps.length)] = step;
        return steps;
    }

    @Test
    public void reportFromTheLastStepIsUsedAsItIs() {
        Bounds reported = new Bounds(20, 20, 20, 24, 24, 24);
        assertSame(reported, VaporCompute.replay(reported, 7, 7, steps(), SIDE));
    }

    @Test
    public void lateReportGrowsOnceForEachStepAndIncludesWhatWasAdded() {
        Bounds reported = new Bounds(20, 20, 20, 24, 24, 24);
        Step[] steps = steps(new Step(8, 0, 0, 0, Bounds.EMPTY), new Step(9, 4, 0, 0, new Bounds(40, 20, 20, 41, 21, 21)));
        Bounds first = new Bounds(19, 19, 19, 25, 25, 25);
        assertEquals(first, VaporCompute.replay(reported, 7, 8, steps, SIDE));
        assertEquals(new Bounds(13, 17, 17, 42, 27, 27), VaporCompute.replay(reported, 7, 9, steps, SIDE));
    }

    @Test
    public void emptyReportStaysEmptyUntilVaporIsAdded() {
        Step[] steps = steps(new Step(8, 0, 0, 0, Bounds.EMPTY), new Step(9, 0, 0, 0, new Bounds(5, 5, 5, 6, 6, 6)));
        assertTrue(VaporCompute.replay(Bounds.EMPTY, 7, 8, steps, SIDE).empty());
        assertEquals(new Bounds(4, 4, 4, 7, 7, 7), VaporCompute.replay(Bounds.EMPTY, 7, 9, steps, SIDE));
    }

    @Test
    public void reportOlderThanTheKnownStepsIsIgnored() {
        assertNull(VaporCompute.replay(new Bounds(1, 1, 1, 2, 2, 2), 3, 8, steps(new Step(8, 0, 0, 0, Bounds.EMPTY)), SIDE));
    }

    @Test
    public void regionSettlesWhenReportsArriveThreeStepsLate() {
        // One cell of vapor that never moves. The region used to grow by a cell on every side until it filled the grid.
        Bounds vapor = new Bounds(30, 30, 30, 31, 31, 31);
        Bounds region = vapor;
        Step[] steps = new Step[16];
        for (long sequence = 1; sequence <= 200; sequence++) {
            if (sequence > 4) region = VaporCompute.replay(vapor, sequence - 4, sequence - 1, steps, SIDE);
            Step step = new Step(sequence, 0, 0, 0, Bounds.EMPTY);
            steps[(int) (sequence % steps.length)] = step;
            region = step.advance(region, SIDE);
        }
        assertEquals(new Bounds(26, 26, 26, 35, 35, 35), region);
    }
}
