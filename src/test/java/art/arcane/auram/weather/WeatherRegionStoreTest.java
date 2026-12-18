package art.arcane.auram.weather;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class WeatherRegionStoreTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void persistsSeparateFieldsAcrossNegativeRegionBoundariesAndEviction() throws IOException {
        Path directory = temporary.getRoot().toPath();
        try (var store = new WeatherRegionStore(directory, 1)) {
            var first = store.region(-1, -64);
            int slot = WeatherRegionStore.slot(-1, -64);
            first.putFloat("auram:humidity", slot, 0.75f, 0);
            first.putFloat("example:flux", slot, 8.5f, 0);
            var second = store.region(63, -64);
            assertEquals(slot, WeatherRegionStore.slot(63, -64));
            assertEquals(0.21f, second.getFloat("auram:humidity", slot, 0.21f), 0);
            second.putFloat("example:radiation", slot, 0.2f, 0);
        }
        try (var reopened = new WeatherRegionStore(directory, 1)) {
            int slot = WeatherRegionStore.slot(-1, -64);
            var first = reopened.region(-1, -64);
            assertEquals(0.75f, first.getFloat("auram:humidity", slot, 0), 0);
            assertEquals(8.5f, first.getFloat("example:flux", slot, 0), 0);
            var second = reopened.region(63, -64);
            assertEquals(0.2f, second.getFloat("example:radiation", slot, 0), 0);
        }
        assertTrue(Files.exists(directory.resolve("r.-1.-1.awr")));
    }

    @Test
    public void restingValuesStaySparseAndRemoveTheLastColumn() throws IOException {
        Path directory = temporary.getRoot().toPath();
        try (var store = new WeatherRegionStore(directory, 2)) {
            var region = store.region(64, 128);
            assertEquals(123, region.get("example:flux", 0, 123));
            region.put("example:flux", 0, 123, 123);
            store.flush();
            assertFalse(Files.exists(directory.resolve("r.1.2.awr")));
            region.put("example:flux", 0, 124, 123);
            store.flush();
            assertTrue(Files.exists(directory.resolve("r.1.2.awr")));
            region.put("example:flux", 0, 123, 123);
        }
        assertFalse(Files.exists(directory.resolve("r.1.2.awr")));
    }

    @Test
    public void distinguishesUnrefreshedClimateFromUnknownCells() throws IOException {
        try (var store = new WeatherRegionStore(temporary.getRoot().toPath(), 1)) {
            var region = store.region(0, 0);
            region.put("climate", 1, 1, 0);
            region.put("climate", 2, 1, 0);
            region.put("climate", 3, 1, 0);
            region.put("time", 1, 340, 0);
            region.put("time", 3, 100, 0);
            var requested = new BitSet();
            requested.set(0, 3);
            assertEquals(new WeatherRegionStore.Coverage(2, 340), region.coverage(requested, "climate", "time"));
        }
    }

    @Test
    public void damagedRegionIsNeverReplacedWithImplicitValues() throws IOException {
        Path directory = temporary.getRoot().toPath();
        Path file = directory.resolve("r.0.0.awr");
        Files.writeString(file, "invalid region");
        try (var store = new WeatherRegionStore(directory, 1)) {
            assertThrows(IOException.class, () -> store.region(0, 0));
        }
        assertEquals("invalid region", Files.readString(file));
    }
}
