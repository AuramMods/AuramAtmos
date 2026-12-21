package art.arcane.auram.vapor;

import art.arcane.auram.weather.OverworldWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.function.Predicate;

final class VaporSightLine {
    static final int LIFETIME = 32;
    static final int REACH = 7;
    private static final double MIN_DENSITY = 0.025;
    private final AABB bounds;
    private final Vec3[] samples;
    private int count;

    VaporSightLine(Vec3 from, Vec3 to, Predicate<Vec3> cleared) {
        bounds = new AABB(from, to);
        int steps = Math.max(1, (int) Math.ceil(from.distanceTo(to) * 2));
        samples = new Vec3[steps + 1];
        for (int index = steps; index >= 0; index--) {
            var point = from.lerp(to, (double) index / steps);
            if (!cleared.test(point)) samples[count++] = point;
        }
    }

    boolean nearby(BlockPos source, int margin) {
        return count > 0 && source.getX() + 1 + margin >= bounds.minX && source.getX() - margin <= bounds.maxX
                && source.getY() + 1 + margin >= bounds.minY && source.getY() - margin <= bounds.maxY
                && source.getZ() + 1 + margin >= bounds.minZ && source.getZ() - margin <= bounds.maxZ;
    }

    boolean intersects(ServerLevel level, VaporNetwork.Pulse pulse, long age) {
        var source = pulse.position();
        if (!active(age) || !nearby(source, pulse.radius() + (int) age + 1)
                || !VaporDemonstrators.open(level, source)) return false;
        return plume(source, pulse.density(), pulse.radius(), age, drift(level, source), pos -> VaporDemonstrators.open(level, pos));
    }

    static boolean active(long age) {
        return age >= 0 && age < LIFETIME;
    }

    boolean intersects(ServerLevel level, VaporNetwork.Emitter emitter) {
        var source = emitter.position();
        if (VaporDemonstrators.isFluxVapor(emitter) || !VaporDemonstrators.open(level, source)) return false;
        return plume(source, emitter.rate(), 0, -1, drift(level, source), pos -> VaporDemonstrators.open(level, pos));
    }

    static Vec3 velocity(Vec3 wind) {
        double speed = wind.length();
        double bias = Math.min(0.98, 0.6 * speed);
        double magnitude = Math.abs(wind.x) + Math.abs(wind.z);
        var horizontal = magnitude == 0 ? Vec3.ZERO : wind.scale(bias * (0.745 + 0.24 * bias) / magnitude);
        return horizontal.add(0, 0.335 * (1 - bias), 0);
    }

    private static Vec3 drift(ServerLevel level, BlockPos source) {
        return velocity(level.canSeeSky(source) ? OverworldWeather.falloutWind(level, source) : Vec3.ZERO);
    }

    boolean plume(BlockPos source, float density, int radius, long age, Vec3 drift, Predicate<BlockPos> open) {
        Vec3 origin = Vec3.atCenterOf(source);
        for (int index = 0; index < count; index++) {
            Vec3 point = samples[index];
            Vec3 offset = point.subtract(origin);
            double travel = age < 0 ? Math.max(0, Math.min(6, offset.dot(drift) / drift.lengthSqr())) : age;
            double distance = offset.subtract(drift.scale(travel)).length();
            double width = 1 + radius + 0.3 * Math.sqrt(travel);
            if (distance >= width) continue;
            double weight = 1 - Math.max(0, distance - 0.5) / width;
            if (density * weight * weight / (1 + travel * 0.18) < MIN_DENSITY) continue;
            if (connected(origin, point, open)) return true;
        }
        return false;
    }

    private static boolean connected(Vec3 origin, Vec3 point, Predicate<BlockPos> open) {
        return open.test(BlockPos.containing(point)) && BlockGetter.traverseBlocks(origin, point, open,
                (air, cell) -> air.test(cell) ? null : Boolean.FALSE, air -> Boolean.TRUE);
    }

    boolean localSources(ServerLevel level) {
        BlockPos previous = null;
        var local = new java.util.ArrayList<VaporNetwork.Emitter>();
        for (int index = 0; index < count; index++) {
            var cell = BlockPos.containing(samples[index]);
            if (cell.equals(previous) || !level.hasChunkAt(cell)) continue;
            previous = cell;
            var drift = drift(level, cell);
            BlockPos last = null;
            for (int age = 0; age <= 6; age++) {
                var anchor = BlockPos.containing(Vec3.atCenterOf(cell).subtract(drift.scale(age)));
                if (anchor.equals(last) || !level.hasChunkAt(anchor)) continue;
                last = anchor;
                VaporDemonstrators.clientEmitter(level, anchor, level.getBlockState(anchor), local::add);
                var below = anchor.below();
                VaporDemonstrators.clientEmitter(level, below, level.getBlockState(below), local::add);
                for (var emitter : local) if (intersects(level, emitter)) return true;
                local.clear();
            }
        }
        return false;
    }
}
