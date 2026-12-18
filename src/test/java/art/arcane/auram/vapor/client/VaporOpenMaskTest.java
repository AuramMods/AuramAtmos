package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class VaporOpenMaskTest {
    @Test
    public void openMaskKeepsBothWordHalvesAndClearsTheUnusedTailBeforeWindLabels() {
        int count = (VoxelGrid.VAPOR.cells() + 31) / 32;
        long[] full = new long[(count + 1) / 2];
        Arrays.fill(full, 0x8123456789abcdefL);
        full[full.length - 1] = 0xdeadbeefcafebabeL;
        for (var order : new ByteOrder[]{ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            var target = ByteBuffer.allocateDirect((count + 3) * Integer.BYTES).order(order).asIntBuffer();
            target.put(0, 1234);
            target.put(count + 2, 5678);
            for (long[] words : new long[][]{full, { -7L, 0xfa55abcdef0123L }, {}}) {
                target.position(2);
                VaporCompute.writeOpenBlocks(target, words);
                assertEquals(count + 2, target.position());
                for (int i = 0; i < count; i++) {
                    long word = i / 2 < words.length ? words[i / 2] : 0;
                    assertEquals((int) (word >>> ((i & 1) * 32)), target.get(2 + i));
                }
                assertEquals(1234, target.get(0));
                assertEquals(5678, target.get(count + 2));
            }
        }
    }
}
