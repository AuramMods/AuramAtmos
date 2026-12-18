package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.vapor.VaporObstacles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

/** Local emitters that can use the client's existing block and entity state. */
final class VaporAmbient {
    private static final int NEAR_SAMPLES_PER_TICK = 32;
    private static final int FAR_SAMPLES_PER_TICK = 128;
    private static final int BLOCK_RADIUS = 16;
    private static final int HORIZONTAL_RANGE = 8;
    private static final int VERTICAL_RANGE = 4;
    private static final int MAX_BURNING_ENTITIES = 32;
    private static final float LAVA_PUFF = 0.10f;
    private static final float MAGMA_PUFF = 0.25f;
    private static final float TORCH_PUFF = 0.03f;
    private static final float BURNING_ENTITY_RATE = 0.15f;
    private static final float BURNING_PLAYER_RATE = BURNING_ENTITY_RATE * 0.5f;
    private static final RandomSource RANDOM = RandomSource.create();
    private static final EntityTypeTest<Entity, Entity> ALL_ENTITIES = EntityTypeTest.forClass(Entity.class);

    record Sources(List<VaporVolume.Source> puffs, List<VaporVolume.Source> burning) {
        static final Sources EMPTY = new Sources(List.of(), List.of());

        boolean empty() {
            return puffs.isEmpty() && burning.isEmpty();
        }
    }

    private VaporAmbient() {
    }

    static Sources sample(ClientLevel level, BlockPos camera, VoxelGrid.Position origin, VaporPlanet planet) {
        List<VaporVolume.Source> puffs = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < NEAR_SAMPLES_PER_TICK; i++) {
            sampleBlock(level, pos.setWithOffset(camera, offset(HORIZONTAL_RANGE), offset(VERTICAL_RANGE),
                    offset(HORIZONTAL_RANGE)), puffs, true, planet, camera);
        }
        // Preserve the density of nearby puffs while extending the sample area.
        for (int i = 0; i < FAR_SAMPLES_PER_TICK; i++) {
            int x = offset(BLOCK_RADIUS), y = offset(BLOCK_RADIUS), z = offset(BLOCK_RADIUS);
            if (x * x + y * y + z * z > BLOCK_RADIUS * BLOCK_RADIUS || (Math.abs(y) <= VERTICAL_RANGE
                    && Math.abs(x) <= HORIZONTAL_RANGE && Math.abs(z) <= HORIZONTAL_RANGE)) continue;
            sampleBlock(level, pos.setWithOffset(camera, x, y, z), puffs, false, planet, camera);
        }

        int side = VaporVolume.SIDE;
        var origins = planet == null ? List.of(origin) : planet.storageOrigins(origin, true);
        var windows = origins.stream().map(p -> new AABB(p.x(), p.y(), p.z(),
                p.x() + side, p.y() + side, p.z() + side)).toList();
        // A blaze reports itself on fire when charging an attack. Its passive effect covers that visual.
        var entities = entities(level, ALL_ENTITIES, windows,
                entity -> entity.isOnFire() && entity.getType() != EntityType.BLAZE, MAX_BURNING_ENTITIES);
        List<VaporVolume.Source> burning = new ArrayList<>(entities.size());
        for (Entity entity : entities) {
            float rate = entity instanceof Player ? BURNING_PLAYER_RATE : BURNING_ENTITY_RATE;
            burning.add(new VaporVolume.Source(VaporClient.position(entity.blockPosition()), rate, 0));
        }
        VanillaEntityEffects.addVapor(level, windows, puffs, burning);
        if (ModList.get().isLoaded("botania")) BotaniaEffects.addVapor(level, windows, burning);
        return puffs.isEmpty() && burning.isEmpty() ? Sources.EMPTY : new Sources(puffs, burning);
    }

    static <T extends Entity> List<T> entities(ClientLevel level, EntityTypeTest<Entity, T> type,
                                               List<AABB> windows, Predicate<? super T> filter, int limit) {
        List<T> found = new ArrayList<>();
        var seen = windows.size() > 1 ? new IntOpenHashSet() : null;
        for (var window : windows) {
            level.getEntities(type, window, entity -> filter.test(entity) && (seen == null || seen.add(entity.getId())),
                    found, limit);
            if (found.size() >= limit) break;
        }
        return found;
    }

    private static void sampleBlock(ClientLevel level, BlockPos pos, List<VaporVolume.Source> puffs, boolean sampleMagma, VaporPlanet planet, BlockPos camera) {
        if (planet != null) pos = planet.sampleBlock(camera, pos);
        if (level.isOutsideBuildHeight(pos) || !level.hasChunkAt(pos)) return;
        var state = level.getBlockState(pos);
        boolean lava = state.getFluidState().is(FluidTags.LAVA);
        if (lava || (sampleMagma && state.is(Blocks.MAGMA_BLOCK))) {
            BlockPos vent = pos.above();
            if (!level.isOutsideBuildHeight(vent) && !VaporObstacles.blocksVapor(level, vent, level.getBlockState(vent))) {
                puffs.add(new VaporVolume.Source(VaporClient.position(vent), lava ? LAVA_PUFF : MAGMA_PUFF, 0));
            }
        } else if (state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH)
                || state.is(Blocks.SOUL_TORCH) || state.is(Blocks.SOUL_WALL_TORCH)) {
            puffs.add(new VaporVolume.Source(VaporClient.position(pos), TORCH_PUFF, 0));
        }
    }

    private static int offset(int range) {
        return RANDOM.nextInt(range * 2 + 1) - range;
    }
}
