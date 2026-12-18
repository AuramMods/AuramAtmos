package art.arcane.auram.weather;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** Sparse chunk-coordinate data owned exclusively by the weather worker. */
final class WeatherRegionStore implements AutoCloseable {
    private static final int REGION_BITS = 6;
    private static final int REGION_SIZE = 1 << REGION_BITS;
    private static final int CELL_COUNT = REGION_SIZE * REGION_SIZE;
    private static final int MAGIC = 0x41575247; // AWRG
    private static final int VERSION = 1;
    private static final int MAX_COLUMNS = 256;

    private final Path directory;
    private final int cacheCapacity;
    private final LinkedHashMap<Long, Region> cached = new LinkedHashMap<>(16, 0.75f, true);

    WeatherRegionStore(Path directory, int cacheCapacity) {
        if (cacheCapacity < 1) {
            throw new IllegalArgumentException("Weather region cache capacity must be positive");
        }
        this.directory = directory;
        this.cacheCapacity = cacheCapacity;
    }

    Region region(int chunkX, int chunkZ) throws IOException {
        int regionX = chunkX >> REGION_BITS;
        int regionZ = chunkZ >> REGION_BITS;
        long key = (long) regionX << 32 | Integer.toUnsignedLong(regionZ);
        Region region = cached.get(key);
        if (region != null) {
            return region;
        }
        if (cached.size() >= cacheCapacity) {
            var oldest = cached.entrySet().iterator();
            Region unused = oldest.next().getValue();
            unused.save();
            oldest.remove();
        }
        region = new Region(directory.resolve("r." + regionX + "." + regionZ + ".awr"));
        region.load();
        cached.put(key, region);
        return region;
    }

    static int slot(int chunkX, int chunkZ) {
        return (chunkX & (REGION_SIZE - 1)) | ((chunkZ & (REGION_SIZE - 1)) << REGION_BITS);
    }

    void flush() throws IOException {
        IOException failure = null;
        for (Region region : cached.values()) {
            try {
                region.save();
            } catch (IOException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        flush();
        cached.clear();
    }

    private static final class Column {
        private final BitSet present = new BitSet(CELL_COUNT);
        private final long[] values = new long[CELL_COUNT];
    }

    record Coverage(int eligible, long earliestUpdate) {}

    static final class Region {
        private final Path file;
        private final Map<String, Column> columns = new LinkedHashMap<>();
        private boolean dirty;

        private Region(Path file) {
            this.file = file;
        }

        long get(String field, int slot, long resting) {
            Column column = columns.get(field);
            return column == null || !column.present.get(slot) ? resting : column.values[slot];
        }

        float getFloat(String field, int slot, float resting) {
            return Float.intBitsToFloat((int) get(field, slot, Float.floatToIntBits(resting)));
        }

        void put(String field, int slot, long value, long resting) {
            Column column = columns.get(field);
            if (value == resting) {
                if (column != null && column.present.get(slot)) {
                    column.present.clear(slot);
                    if (column.present.isEmpty()) {
                        columns.remove(field);
                    }
                    dirty = true;
                }
                return;
            }
            if (column == null) {
                if (columns.size() == MAX_COLUMNS) {
                    throw new IllegalStateException("Too many weather fields in " + file);
                }
                column = new Column();
                columns.put(field, column);
            }
            if (!column.present.get(slot) || column.values[slot] != value) {
                column.values[slot] = value;
                column.present.set(slot);
                dirty = true;
            }
        }

        void putFloat(String field, int slot, float value, float resting) {
            put(field, slot, Float.floatToIntBits(value), Float.floatToIntBits(resting));
        }

        BitSet occupied(String field) {
            Column column = columns.get(field);
            return column == null ? new BitSet() : column.present;
        }

        Coverage coverage(BitSet requested, String availabilityField, String timeField) {
            Column available = columns.get(availabilityField);
            if (available == null) {
                return new Coverage(0, Long.MAX_VALUE);
            }
            Column times = columns.get(timeField);
            BitSet eligible = (BitSet) available.present.clone();
            eligible.and(requested);
            long earliest = Long.MAX_VALUE;
            if (times != null) {
                for (int slot = eligible.nextSetBit(0); slot >= 0; slot = eligible.nextSetBit(slot + 1)) {
                    if (times.present.get(slot)) {
                        earliest = Math.min(earliest, times.values[slot]);
                    }
                }
            }
            return new Coverage(eligible.cardinality(), earliest);
        }

        private void load() throws IOException {
            try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                if (input.readInt() != MAGIC || input.readUnsignedShort() != VERSION) {
                    throw new IOException("Unsupported weather region format: " + file);
                }
                int fieldCount = input.readUnsignedShort();
                if (fieldCount > MAX_COLUMNS) {
                    throw new IOException("Too many fields in weather region " + file);
                }
                for (int field = 0; field < fieldCount; field++) {
                    String name = input.readUTF();
                    Column column = new Column();
                    int count = input.readUnsignedShort();
                    if (count == 0 || count > CELL_COUNT || columns.putIfAbsent(name, column) != null) {
                        throw new IOException("Invalid weather field " + name + " in " + file);
                    }
                    for (int entry = 0; entry < count; entry++) {
                        int slot = input.readUnsignedShort();
                        if (slot >= CELL_COUNT || column.present.get(slot)) {
                            throw new IOException("Invalid weather cell index " + slot + " in " + file);
                        }
                        column.present.set(slot);
                        column.values[slot] = input.readLong();
                    }
                }
                if (input.read() != -1) {
                    throw new IOException("Trailing data in weather region " + file);
                }
            } catch (NoSuchFileException absent) {
                // A missing region consists entirely of implicit resting values.
            }
        }

        private void save() throws IOException {
            if (!dirty) {
                return;
            }
            if (columns.isEmpty()) {
                Files.deleteIfExists(file);
                dirty = false;
                return;
            }
            Files.createDirectories(file.getParent());
            Path temporary = Files.createTempFile(file.getParent(), ".weather-", ".tmp");
            try {
                try (var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                    output.writeInt(MAGIC);
                    output.writeShort(VERSION);
                    output.writeShort(columns.size());
                    for (var entry : columns.entrySet()) {
                        Column column = entry.getValue();
                        output.writeUTF(entry.getKey());
                        output.writeShort(column.present.cardinality());
                        for (int slot = column.present.nextSetBit(0); slot >= 0; slot = column.present.nextSetBit(slot + 1)) {
                            output.writeShort(slot);
                            output.writeLong(column.values[slot]);
                        }
                    }
                }
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                dirty = false;
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }
}
