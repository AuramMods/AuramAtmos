package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.weather.FluxVisual;
import art.arcane.auram.weather.OverworldWeather;
import art.arcane.auram.weather.StormFlash;
import art.arcane.auram.weather.WeatherCellEncoding;
import art.arcane.auram.weather.WeatherConfig;
import art.arcane.auram.weather.WeatherNetwork;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class WeatherClient {
    static final int TILE = WeatherNetwork.TILE_SIZE;
    static final int TEXTURE_CHANNELS = 4;
    static final int RAIN = 3;
    static final int PRESSURE = 4;
    static final int SNOW = 5;
    static final int CELL_STRIDE = 6;
    private static final long START = System.nanoTime();
    static final Long2ObjectOpenHashMap<Frame> FRAMES = new Long2ObjectOpenHashMap<>();
    static final FalloutSurvey SURVEY = new FalloutSurvey();
    static final List<ReceivedFlash> FLASHES = new ArrayList<>();
    static WeatherNetwork.Window window;
    static boolean clear;
    static int revision;
    static int flashRevision;

    record ReceivedFlash(StormFlash flash, float arrived) {}

    record Frame(int x, int z, float[] previous, float arrived, float duration, boolean dust,
                 float[] values, int[] packedCells, byte[] flux, byte[] radiation) {
        float linearRate() {
            return 1 / duration;
        }

        float dustHalfLifeRate() {
            return dust ? 0.5f * linearRate() : 0;
        }

        float fraction(float time) {
            float age = Math.max(0, time - arrived);
            return dust ? (float) (1 - Math.pow(2, -age * dustHalfLifeRate()))
                    : Math.min(1, age * linearRate());
        }

        void copyAt(float time, float[] destination) {
            float blend = fraction(time);
            for (int i = 0; i < destination.length; i++) {
                destination[i] = previous[i] + (values[i] - previous[i]) * blend;
            }
        }

        float precipitation(int offset, float time) {
            float before = previous[offset + RAIN] + previous[offset + SNOW];
            float after = values[offset + RAIN] + values[offset + SNOW];
            return before + (after - before) * fraction(time);
        }
    }

    private WeatherClient() {}

    static float seconds() {
        return (System.nanoTime() - START) / 1_000_000_000f;
    }

    public static boolean hasWeather() {
        return hasField() && window.precipitation();
    }

    static boolean hasOverworldWeather() {
        return hasField() && window.dimension().equals(Level.OVERWORLD);
    }

    static boolean inAstralDimension() {
        var level = Minecraft.getInstance().level;
        return level != null && level.dimension().equals(WeatherNetwork.ASTRAL);
    }

    static boolean inGlacioDimension() {
        var level = Minecraft.getInstance().level;
        return level != null && level.dimension().equals(WeatherNetwork.GLACIO);
    }

    static int rockyPlanetProfile() {
        var level = Minecraft.getInstance().level;
        var planet = level == null ? null : WeatherNetwork.sandstormPlanet(level.dimension());
        return planet == null ? 0 : planet.shaderProfile;
    }

    public static boolean hasField() {
        var level = Minecraft.getInstance().level;
        return window != null && window.radius() > 0 && level != null && level.dimension().equals(window.dimension());
    }

    public static boolean hasAtumWeather() {
        return hasField() && window.atum();
    }

    public static boolean hasDustWeather() {
        return hasField() && window.dust();
    }

    public static WeatherNetwork.Window radarWindow(boolean flux) {
        return hasField() && (flux || !window.fluxOnly()) ? window : null;
    }

    public static int surveyRank() {
        return window != null && window.surveyRank() > 0 && hasField() ? window.surveyRank() : 0;
    }

    @SubscribeEvent
    public static void approach(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || surveyRank() < 2 || !WeatherConfig.RADIATION_CLICKS.get()) return;
        var client = Minecraft.getInstance();
        var player = client.player;
        if (player != null && player.isAlive() && !client.isPaused() && player.tickCount % 4 == 0
                && SURVEY.warn(player.getX(), player.getZ(), seconds())) {
            player.playSound(SoundEvents.UI_BUTTON_CLICK.get(), 0.45f, 1.9f);
        }
    }

    /** Copy the latest server values into the radar grid in chunk order, from northwest to southeast. */
    public static void copyRadarCells(WeatherNetwork.Window view, int[] destination, boolean flux) {
        Arrays.fill(destination, 0);
        int width = view.radius() * 2 + 1;
        int minX = view.x() - view.radius();
        int minZ = view.z() - view.radius();
        int maxX = minX + width;
        int maxZ = minZ + width;
        for (Frame frame : FRAMES.values()) {
            int tileX = frame.x() * TILE;
            int tileZ = frame.z() * TILE;
            int left = Math.max(minX, tileX);
            int right = Math.min(maxX, tileX + TILE);
            for (int row = Math.max(minZ, tileZ); row < Math.min(maxZ, tileZ + TILE) && left < right; row++) {
                int source = (row - tileZ) * TILE + left - tileX;
                int target = (row - minZ) * width + left - minX;
                if (flux) {
                    for (int i = 0; i < right - left; i++) destination[target + i] = fluxSource(frame, source + i);
                } else {
                    System.arraycopy(frame.packedCells(), source, destination, target, right - left);
                }
            }
        }
    }

    static int fluxSource(Frame frame, int slot) {
        return frame.flux == null ? 0 : FluxVisual.encode(Byte.toUnsignedInt(frame.flux[slot]), frame.packedCells[slot]);
    }

    public static float shaderPrecipitation(double x, double z) {
        return clear ? 0 : Math.max(0, precipitation(x, z));
    }

    public static float vanillaPrecipitation(double blockX, double blockZ) {
        float amount = precipitation(blockX, blockZ);
        return amount < 0 || OverworldWeather.countsAsVanillaPrecipitation(amount) ? amount : 0;
    }

    public static float precipitation(double blockX, double blockZ) {
        if (!hasWeather()) {
            return -1;
        }
        int chunkX = ((int) Math.floor(blockX)) >> 4;
        int chunkZ = ((int) Math.floor(blockZ)) >> 4;
        int tileX = Math.floorDiv(chunkX, TILE);
        int tileZ = Math.floorDiv(chunkZ, TILE);
        Frame frame = FRAMES.get(key(tileX, tileZ));
        if (frame == null) {
            return 0;
        }
        int offset = (Math.floorMod(chunkZ, TILE) * TILE + Math.floorMod(chunkX, TILE)) * CELL_STRIDE;
        return frame.precipitation(offset, seconds());
    }

    public record LocalWeather(float rain, float snow, float wind, float dust) {
        static final LocalWeather CLEAR = new LocalWeather(0f, 0f, 0f, 0f);

        public boolean rainOnGlass() {
            return rain > 0.5f;
        }
    }

    @Nullable
    public static LocalWeather glassWeather(Minecraft client) {
        if (!hasWeather() && !hasDustWeather()) return null;
        var camera = client.gameRenderer.getMainCamera();
        if (clear || !camera.isInitialized()) return LocalWeather.CLEAR;
        var block = camera.getBlockPosition();
        return localWeather(block.getX(), block.getZ());
    }

    static LocalWeather localWeather(int blockX, int blockZ) {
        if (!hasWeather() && !hasDustWeather()) return LocalWeather.CLEAR;
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        int tileX = Math.floorDiv(chunkX, TILE);
        int tileZ = Math.floorDiv(chunkZ, TILE);
        Frame frame = FRAMES.get(key(tileX, tileZ));
        if (frame == null) return LocalWeather.CLEAR;
        int slot = (Math.floorMod(chunkZ, TILE) * TILE + Math.floorMod(chunkX, TILE)) * CELL_STRIDE;
        return sample(frame, slot, seconds());
    }

    static LocalWeather sample(Frame frame, int slot, float time) {
        float blend = frame.fraction(time);
        float windX = field(frame, slot, blend);
        float windZ = field(frame, slot + 1, blend);
        float wind = (float) Math.hypot(windX, windZ);
        float amount = field(frame, slot + RAIN, blend);
        return frame.dust() ? new LocalWeather(0f, 0f, wind, amount)
                : new LocalWeather(amount, field(frame, slot + SNOW, blend), wind, 0f);
    }

    private static float field(Frame frame, int slot, float blend) {
        return frame.previous()[slot] + (frame.values()[slot] - frame.previous()[slot]) * blend;
    }

    /** Sample the shared wind at chunk centers using the same snapshot timing as the weather texture. */
    public static float[] sampleWindCenters(int minChunkX, int minChunkZ, int side) {
        float[] wind = new float[side * side * 2];
        WeatherNetwork.Window view = window;
        if (view == null) return wind;
        float time = seconds();
        int minX = view.x() - view.radius(), maxX = view.x() + view.radius();
        int minZ = view.z() - view.radius(), maxZ = view.z() + view.radius();
        for (int z = 0; z < side; z++) {
            int chunkZ = minChunkZ + z;
            if (chunkZ < minZ || chunkZ > maxZ) continue;
            for (int x = 0; x < side; x++) {
                int chunkX = minChunkX + x;
                if (chunkX < minX || chunkX > maxX) continue;
                Frame frame = FRAMES.get(key(Math.floorDiv(chunkX, TILE), Math.floorDiv(chunkZ, TILE)));
                if (frame == null) continue;
                int slot = (Math.floorMod(chunkZ, TILE) * TILE + Math.floorMod(chunkX, TILE)) * CELL_STRIDE;
                int index = 2 * (x + side * z);
                float fraction = frame.fraction(time);
                wind[index] = frame.previous[slot] + (frame.values[slot] - frame.previous[slot]) * fraction;
                wind[index + 1] = frame.previous[slot + 1] + (frame.values[slot + 1] - frame.previous[slot + 1]) * fraction;
            }
        }
        return wind;
    }

    private static void receive(WeatherNetwork.Window next) {
        if (window != null && next.id() < window.id()) {
            return;
        }
        if (window == null || window.id() != next.id()) {
            FRAMES.clear();
            SURVEY.reset();
        }
        if (next.radius() == 0 || (window != null && !window.dimension().equals(next.dimension()))) {
            clearFlashes();
        }
        window = next;
        FRAMES.values().removeIf(frame -> !overlaps(frame.x, frame.z));
        SURVEY.retain(WeatherClient::overlaps);
        revision++;
    }

    private static void receive(StormFlash flash) {
        var level = Minecraft.getInstance().level;
        if (level == null || !level.dimension().location().equals(flash.dimension())) return;
        float now = seconds();
        expireFlashes(now);
        FLASHES.add(new ReceivedFlash(flash, now));
        flashRevision++;
        MinecraftForge.EVENT_BUS.post(new StormFlash.Received(flash));
    }

    static void expireFlashes(float now) {
        if (!FLASHES.isEmpty() && FLASHES.removeIf(entry -> now - entry.arrived() >= StormFlash.DURATION_SECONDS)) {
            flashRevision++;
        }
    }

    private static void clearFlashes() {
        if (!FLASHES.isEmpty()) {
            FLASHES.clear();
            flashRevision++;
        }
    }

    private static void receive(WeatherNetwork.Tile tile) {
        if (window == null || window.id() != tile.window() || !overlaps(tile.x(), tile.z())) {
            return;
        }
        float now = seconds();
        long key = key(tile.x(), tile.z());
        Frame current = FRAMES.get(key);
        if (window.surveyRank() > 0) SURVEY.accept(tile, window.surveyRank(), now);
        float[] values = new float[WeatherNetwork.TILE_CELLS * CELL_STRIDE];
        for (int i = 0; i < tile.cells().length; i++) {
            int cell = tile.cells()[i];
            if (!WeatherCellEncoding.valid(cell)) {
                continue;
            }
            int offset = i * CELL_STRIDE;
            if (window.dust()) {
                values[offset] = WeatherCellEncoding.windX(cell);
                values[offset + 1] = WeatherCellEncoding.windZ(cell);
                values[offset + PRESSURE] = WeatherCellEncoding.pressure(cell);
                // The shared atlas's weather amount channel carries dust storm intensity in dry dimensions.
                values[offset + RAIN] = WeatherCellEncoding.haboob(cell);
            } else {
                decodeCell(cell, values, offset);
            }
        }

        float[] previous = new float[values.length];
        if (current != null) current.copyAt(now, previous);
        FRAMES.put(key, new Frame(tile.x(), tile.z(), previous, now, window.interval() / 1000f, window.dust(),
                values, tile.cells(), tile.flux(), tile.radiation()));
        revision++;
    }

    static void decodeCell(int cell, float[] values, int offset) {
        values[offset] = WeatherCellEncoding.windX(cell);
        values[offset + 1] = WeatherCellEncoding.windZ(cell);
        values[offset + 2] = WeatherCellEncoding.humidity(cell);
        values[offset + PRESSURE] = 1 - WeatherCellEncoding.pressure(cell);
        values[offset + (WeatherCellEncoding.snow(cell) ? SNOW : RAIN)] = WeatherCellEncoding.precipitation(cell);
    }

    private static boolean overlaps(int tileX, int tileZ) {
        return window.radius() > 0 && tileX * TILE <= window.x() + window.radius()
                && tileX * TILE + TILE > window.x() - window.radius()
                && tileZ * TILE <= window.z() + window.radius()
                && tileZ * TILE + TILE > window.z() - window.radius();
    }

    private static long key(int x, int z) {
        return (long) x << 32 | Integer.toUnsignedLong(z);
    }

    @SubscribeEvent
    public static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear = false;
        resetWindow();
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) {
            if (window != null && level.dimension().equals(window.dimension())) resetWindow();
            else clearFlashes();
        }
    }

    private static void resetWindow() {
        window = null;
        FRAMES.clear();
        SURVEY.reset();
        clearFlashes();
        WeatherRadarTexture.release();
        revision++;
    }

    @Mod.EventBusSubscriber(modid = AuramAtmos.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class Bootstrap {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> WeatherNetwork.receivers(WeatherClient::receive, WeatherClient::receive,
                    enabled -> clear = enabled, WeatherClient::receive));
        }
    }
}
