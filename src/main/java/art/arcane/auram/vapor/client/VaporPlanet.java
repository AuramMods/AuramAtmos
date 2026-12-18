package art.arcane.auram.vapor.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy.SectionOccupancy;
import art.arcane.auram.field.WindField;
import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Vector3d;

import static art.arcane.auram.field.VoxelGrid.SECTIONS;
import static art.arcane.auram.field.VoxelGrid.VAPOR;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class VaporPlanet {
    private static Function<ClientLevel, List<Pair<AABB, Matrix4dc>>> layouts = level -> List.of();
    private final List<Pair<AABB, Matrix4dc>> frames;
    private final List<Matrix4dc> inverse;
    private final Map<Position, Piece> pieces = new HashMap<>();
    private final Map<Position, Map<Position, BitSet>> contributors = new HashMap<>();
    private final Map<Position, SectionOccupancy> folded = new HashMap<>();

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public static void connect(InterModProcessEvent event) {
        event.getIMCStream("cubism_storage_frames_v1"::equals)
                .filter(message -> "cubism".equals(message.senderModId()))
                .forEach(message -> layouts = (Function<ClientLevel, List<Pair<AABB, Matrix4dc>>>) message.messageSupplier().get());
    }

    static VaporPlanet forLevel(ClientLevel level, VaporPlanet previous) {
        var frames = layouts.apply(level);
        if (frames.isEmpty()) return null;
        return previous != null && previous.frames == frames ? previous : new VaporPlanet(frames);
    }

    private VaporPlanet(List<Pair<AABB, Matrix4dc>> frames) {
        this.frames = frames;
        inverse = frames.stream().map(entry -> (Matrix4dc) entry.getSecond().invertAffine(new Matrix4d())).toList();
    }

    /** Storage-to-cube transform for a position's face, shared by the ship render data. */
    public static @Nullable Matrix4dc storageFrame(ClientLevel level, double x, double z) {
        var frames = layouts.apply(level);
        int index = face(frames, x, z);
        return index < 0 ? null : frames.get(index).getSecond();
    }

    private int face(double x, double z) {
        return face(frames, x, z);
    }

    private static int face(List<Pair<AABB, Matrix4dc>> frames, double x, double z) {
        for (int i = 0; i < frames.size(); i++) {
            var bounds = frames.get(i).getFirst();
            if (x >= bounds.minX && x < bounds.maxX && z >= bounds.minZ && z < bounds.maxZ) return i;
        }
        return -1;
    }

    Vector3d project(Vector3d storage) {
        int face = face(storage.x, storage.z);
        if (face >= 0) frames.get(face).getSecond().transformPosition(storage).add(0.5, 0.5, 0.5);
        return storage;
    }

    Position cell(Position storage) {
        var point = project(new Vector3d(storage.x() + 0.5, storage.y() + 0.5, storage.z() + 0.5));
        return floor(point);
    }

    VaporVolume.Source project(VaporVolume.Source source) {
        return new VaporVolume.Source(cell(source.position()), source.density(), source.radius(), source.flux());
    }

    WindField.Source project(WindField.Source source) {
        int face = face(source.position().x(), source.position().z());
        if (face < 0) return source;
        var flow = frames.get(face).getSecond().transformDirection(new Vector3d(source.x(), source.y(), source.z()));
        return new WindField.Source(cell(source.position()), (float) flow.x, (float) flow.y, (float) flow.z);
    }

    Position storage(int x, int y, int z) {
        return floor(inverse.get(owner(x, y, z)).transformPosition(new Vector3d(x, y, z)));
    }

    BlockPos sampleBlock(BlockPos camera, BlockPos sample) {
        int frame = face(camera.getX(), camera.getZ());
        if (frame < 0) return sample;
        var point = frames.get(frame).getSecond().transformPosition(
                new Vector3d(sample.getX() + 0.5, sample.getY() + 0.5, sample.getZ() + 0.5));
        int x = (int) Math.round(point.x), y = (int) Math.round(point.y), z = (int) Math.round(point.z);
        // Keep orbit samples in space when their surface image lies above the face's build limit.
        int owner = owner(x, y, z);
        if (owner == frame) return sample;
        var source = storage(x, y, z);
        var bounds = frames.get(owner).getFirst();
        return bounds.contains(source.x() + 0.5, source.y() + 0.5, source.z() + 0.5)
                ? new BlockPos(source.x(), source.y(), source.z()) : sample;
    }

    Position cameraCell(net.minecraft.world.phys.Vec3 eye) {
        return floor(project(new Vector3d(eye.x, eye.y, eye.z)));
    }

    private static Position floor(Vector3d point) {
        return new Position((int) Math.floor(point.x), (int) Math.floor(point.y), (int) Math.floor(point.z));
    }

    // The inverse image of a cubic field is an equal-sized axis-aligned window on each strip.
    List<Position> storageOrigins(Position origin) {
        return storageOrigins(origin, false);
    }

    List<Position> storageOrigins(Position origin, boolean includeSpace) {
        var result = new ArrayList<Position>();
        int last = VAPOR.side() - 1;
        for (int i = 0; i < (includeSpace ? frames.size() : 6); i++) {
            var matrix = inverse.get(i);
            var low = matrix.transformPosition(new Vector3d(origin.x(), origin.y(), origin.z()));
            var high = matrix.transformPosition(new Vector3d(origin.x() + last, origin.y() + last, origin.z() + last));
            var a = floor(low.min(high));
            var b = frames.get(i).getFirst();
            if (a.x() + last >= b.minX && a.x() < b.maxX && a.y() + last >= b.minY && a.y() < b.maxY
                    && a.z() + last >= b.minZ && a.z() < b.maxZ) result.add(a);
        }
        return result;
    }

    boolean intersectsSurface(Position section) {
        int sx = section.x()*16, sy = section.y()*16, sz = section.z()*16;
        int face = face(sx + 8, sz + 8);
        if (face < 0 || face >= 6) return false;
        var bounds = frames.get(face).getFirst();
        if (sy >= bounds.maxY || sy + 15 < bounds.minY) return false;
        var center = frames.get(face).getSecond().transformPosition(new Vector3d(sx + 8, sy + 8, sz + 8));
        double normal = switch (face) {
            case 0 -> center.y;
            case 1 -> center.x;
            case 2 -> -center.y;
            case 3 -> -center.x;
            case 4 -> center.z;
            default -> -center.z;
        };
        return normal + 16 >= Math.max(Math.abs(center.x), Math.max(Math.abs(center.y), Math.abs(center.z)));
    }

    static int owner(int x, int y, int z) {
        int ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
        if (ay >= ax && ay >= az) return y >= 0 ? 0 : 2;
        if (ax >= az) return x >= 0 ? 1 : 3;
        return z >= 0 ? 4 : 5;
    }

    private record Piece(SectionOccupancy source, Map<Position, BitSet> open) {}

    // Rebuild only cube sections touched by a replaced, evicted or newly available storage tile.
    Map<Position, SectionOccupancy> assemble(Map<Position, SectionOccupancy> storage) {
        var dirty = new HashSet<Position>();
        pieces.entrySet().removeIf(entry -> {
            if (entry.getValue().source == storage.get(entry.getKey())) return false;
            for (var section : entry.getValue().open.keySet()) {
                contributors.get(section).remove(entry.getKey());
                dirty.add(section);
            }
            return true;
        });
        storage.forEach((section, occupancy) -> {
            if (pieces.containsKey(section)) return;
            var piece = split(section, occupancy);
            pieces.put(section, piece);
            piece.open.forEach((target, bits) -> {
                contributors.computeIfAbsent(target, key -> new HashMap<>()).put(section, bits);
                dirty.add(target);
            });
        });
        for (var section : dirty) {
            var remaining = contributors.get(section);
            if (remaining.isEmpty()) {
                contributors.remove(section);
                folded.remove(section);
            } else {
                var open = new BitSet(4096);
                remaining.values().forEach(open::or);
                open.flip(0, 4096);
                folded.put(section, new SectionOccupancy(open));
            }
        }
        return folded;
    }

    private Piece split(Position section, SectionOccupancy occupancy) {
        int sx = section.x() * 16, sy = section.y() * 16, sz = section.z() * 16;
        int face = face(sx + 8, sz + 8);
        if (face < 0 || face >= 6) return new Piece(occupancy, Map.of());
        var matrix = frames.get(face).getSecond();
        var start = matrix.transformPosition(new Vector3d(sx + 0.5, sy + 0.5, sz + 0.5));
        var occupied = occupancy.occupied();
        var open = new HashMap<Position, BitSet>();
        Position target = null;
        BitSet bits = null;
        for (int z = 0; z < 16; z++) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int cx = (int) (start.x + matrix.m00()*x + matrix.m10()*y + matrix.m20()*z);
                    int cy = (int) (start.y + matrix.m01()*x + matrix.m11()*y + matrix.m21()*z);
                    int cz = (int) (start.z + matrix.m02()*x + matrix.m12()*y + matrix.m22()*z);
                    if (owner(cx, cy, cz) != face) continue;
                    if (target == null || target.x() != (cx >> 4) || target.y() != (cy >> 4) || target.z() != (cz >> 4)) {
                        target = new Position(cx >> 4, cy >> 4, cz >> 4);
                        bits = open.computeIfAbsent(target, key -> new BitSet(4096));
                    }
                    if (!occupied.get(SECTIONS.index(x, y, z))) bits.set(SECTIONS.index(cx & 15, cy & 15, cz & 15));
                }
            }
        }
        return new Piece(occupancy, open);
    }
}
