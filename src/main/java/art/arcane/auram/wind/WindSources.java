package art.arcane.auram.wind;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.FieldCoordinates;
import art.arcane.auram.field.FieldNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

import static art.arcane.auram.wind.WindNetwork.*;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID)
public final class WindSources {
    private static final int MAX_LEVEL_EMITTERS = 4096;
    private static final int REFRESH_TICKS = 40;
    private static final Comparator<Emitter> ORDER = Comparator.comparing(Emitter::id)
            .thenComparing(emitter -> emitter.flow().position());
    private static final Map<ServerLevel, LevelSources> LEVELS = new HashMap<>();

    private record Key(ResourceLocation id, BlockPos position) {}
    private record Sent(List<Emitter> emitters, long refreshAt, int revision) {}

    private WindSources() {}

    static boolean gust(ServerLevel level, Flow gust) {
        LevelSources sources = LEVELS.computeIfAbsent(level, ignored -> new LevelSources());
        if (sources.gusts.size() >= MAX_GUSTS_PER_TICK) return false;
        return sources.gusts.add(gust);
    }

    static boolean set(ServerLevel level, Emitter emitter) {
        LevelSources sources = LEVELS.computeIfAbsent(level, ignored -> new LevelSources());
        Key key = new Key(emitter.id(), emitter.flow().position());
        if (sources.emitters.size() >= MAX_LEVEL_EMITTERS && !sources.emitters.containsKey(key)) return false;
        if (!emitter.equals(sources.emitters.put(key, emitter))) sources.dirty = true;
        return true;
    }

    static boolean stop(ServerLevel level, ResourceLocation id, BlockPos position) {
        LevelSources sources = LEVELS.get(level);
        if (sources == null || sources.emitters.remove(new Key(id, position)) == null) return false;
        sources.dirty = true;
        return true;
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) LEVELS.remove(level);
    }

    @SubscribeEvent
    public static void unloadChunk(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        LevelSources sources = LEVELS.get(level);
        if (sources == null) return;
        var pos = event.getChunk().getPos();
        sources.dirty |= sources.emitters.keySet().removeIf(key ->
                (key.position.getX() >> 4) == pos.x && (key.position.getZ() >> 4) == pos.z);
    }

    @SubscribeEvent
    public static void tick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        LevelSources sources = LEVELS.get(level);
        if (sources == null) return;
        sources.dispatch(level);
        if (sources.emitters.isEmpty() && sources.gusts.isEmpty() && sources.sent.isEmpty()) LEVELS.remove(level);
    }

    private record Candidate(Emitter emitter, double distance) {}

    private static final class LevelSources {
        private final Map<Key, Emitter> emitters = new HashMap<>();
        private final List<Flow> gusts = new ArrayList<>();
        private final Map<ServerPlayer, Sent> sent = new HashMap<>();
        private boolean dirty;

        private void dispatch(ServerLevel level) {
            long ticks = level.getGameTime();
            if (!dirty && gusts.isEmpty() && (ticks & 3) != 0) return;
            Set<ServerPlayer> present = new HashSet<>();
            for (ServerPlayer player : level.players()) {
                if (!available(player) || !FieldNetwork.interested(player, FieldNetwork.VAPOR)) continue;
                present.add(player);
                var observer = FieldCoordinates.Observer.of(player, Vec3.atCenterOf(player.blockPosition()));
                boolean ownsVisuals = FieldNetwork.supportsLocalSources(player);
                var visible = new ArrayList<Candidate>();
                for (Emitter emitter : emitters.values()) {
                    if (ownsVisuals && OpenBlocksWind.FAN.equals(emitter.id())) continue;
                    var pos = emitter.flow().position();
                    var center = observer.center(pos);
                    // The section-aligned wind window can reach 48 blocks from the player's cell.
                    if (observer.includes(center, 48) && level.hasChunkAt(pos)) {
                        visible.add(new Candidate(emitter, center.distanceToSqr(observer.feet())));
                    }
                }
                List<Emitter> selected = visible.stream().sorted(Comparator.comparingDouble(Candidate::distance)
                                .thenComparing(Candidate::emitter, ORDER))
                        .limit(MAX_EMITTERS_PER_CLIENT).map(Candidate::emitter).sorted(ORDER).toList();
                List<Flow> nearbyGusts = gusts.stream()
                        .filter(gust -> observer.includes(observer.center(gust.position()), 48)).toList();
                Sent previous = sent.get(player);
                int revision = FieldNetwork.revision(player, FieldNetwork.VAPOR);
                boolean changed = previous == null ? !selected.isEmpty()
                        : !selected.equals(previous.emitters) || previous.revision != revision;
                if (changed || !nearbyGusts.isEmpty() || (previous != null && ticks >= previous.refreshAt)) {
                    send(player, new Frame(level.dimension().location(), selected, nearbyGusts));
                    if (selected.isEmpty()) sent.remove(player);
                    else sent.put(player, new Sent(selected, ticks + REFRESH_TICKS, revision));
                }
            }
            sent.keySet().retainAll(present);
            gusts.clear();
            dirty = false;
        }
    }
}
