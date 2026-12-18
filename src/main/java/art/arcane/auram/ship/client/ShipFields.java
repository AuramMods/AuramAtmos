package art.arcane.auram.ship.client;

import art.arcane.auram.field.client.FieldInterestClient;
import art.arcane.auram.field.FieldNetwork;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.client.VoxelTextureUpload;
import art.arcane.auram.ship.ShipFrame;
import art.arcane.auram.vapor.client.ShipVaporVolumes;
import art.arcane.auram.vapor.client.VaporPlanet;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.uniforms.CameraUniforms;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.PER_FRAME;
import static org.lwjgl.opengl.GL30C.*;

/**
 * Per-frame ship data for shaders. Every nearby ship gets a pose and hull so lighting can recognize its blocks.
 * Ships within {@link #LIGHT_RANGE} also get colored light propagated in their own grid, and ships within the
 * world vapor radius get their own Vapor solver.
 */
public final class ShipFields {
    public static final String DATA_SAMPLER = "auramShipData";
    public static final String LIGHT_SAMPLER = "auramShipLight";
    public static final String VAPOR_SAMPLER = "auramShipVapor";
    public static final int MAX_SHIPS = 16;
    public static final int TEXELS = 10;
    public static final int LIGHT_SIDE = ShipLightVolumes.SIDE;
    public static final int LIGHT_SLOTS = ShipLightVolumes.SLOTS;
    static final double LIGHT_RANGE = 32.0;
    private static final double LIGHT_FADE = 8.0;
    private static int vaporRange = VoxelGrid.VAPOR_RADIUS;
    private static final Vector3f spillMin = new Vector3f();
    private static final Vector3f spillMax = new Vector3f();

    private static final ShipLightVolumes lights = new ShipLightVolumes();
    private static final ShipVaporVolumes vapor = new ShipVaporVolumes();
    private static FloatBuffer rows;
    private static int data;
    private static int count;
    private static boolean vaporActive;
    private static int frame;
    private static ClientLevel level;
    private static boolean failed;

    private ShipFields() {}

    public static void setVaporRange(int blocks) {
        vaporRange = Math.max(0, Math.min(blocks, VoxelGrid.VAPOR_RADIUS));
    }

    public static void prepareFrame() {
        if (failed) return;
        try {
            prepare();
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Could not prepare ship fields", failure);
            failed = true;
            count = 0;
            vaporActive = false;
        }
    }

    public static void unload(ClientLevel departing) {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(() -> unload(departing));
            return;
        }
        if (level != departing) return;
        lights.close();
        vapor.close();
        ShipFrames.forget(departing);
        level = null;
        count = 0;
        vaporActive = false;
        failed = false;
        glDeleteTextures(data);
        data = 0;
        MemoryUtil.memFree(rows);
        rows = null;
    }

    private static void prepare() {
        var client = Minecraft.getInstance();
        ClientLevel current = client.level;
        if (current != level) {
            lights.close();
            vapor.close();
            level = current;
        }
        count = 0;
        vaporActive = false;
        spillMin.set(Float.MAX_VALUE);
        spillMax.set(-Float.MAX_VALUE);
        if (current == null) return;
        frame++;
        if (data == 0) allocate();

        var camera = CameraUniforms.getUnshiftedCameraPosition();
        var cameraFrame = VaporPlanet.storageFrame(current, camera.x, camera.z);
        var cubeToView = cameraFrame == null ? null : cameraFrame.invertAffine(new Matrix4d());
        double reach = Math.max(vaporRange, client.options.getEffectiveRenderDistance() * 16.0 + LIGHT_RANGE);
        List<VisibleShip> ships = new ArrayList<>();
        for (var ship : ShipFrames.capture(current)) {
            var storageFrame = cubeToView == null ? null
                    : VaporPlanet.storageFrame(current, ship.position().x(), ship.position().z());
            var toView = storageFrame == null || storageFrame == cameraFrame ? null
                    : new Matrix4d(cubeToView).mul(storageFrame);
            var storageCamera = new Vector3d(camera.x, camera.y, camera.z);
            if (toView != null) toView.invertAffine(new Matrix4d()).transformPosition(storageCamera);
            double distance = ship.distanceTo(storageCamera.x, storageCamera.y, storageCamera.z);
            if (distance <= reach) ships.add(new VisibleShip(ship, toView, storageCamera, distance));
        }
        ships.sort(Comparator.comparingDouble(VisibleShip::distance));
        boolean vaporEnabled = FieldInterestClient.enabled(FieldNetwork.VAPOR);

        rows.clear();
        var scratch = new Vector3d();
        var inverse = new Quaterniond();
        for (var visible : ships) {
            if (count == MAX_SHIPS) break;
            var ship = visible.ship();
            var toView = visible.toView();
            var storageCamera = visible.storageCamera();
            double distance = visible.distance();
            // The ship solvers use plot and storage positions even when the hull is drawn in another face.
            ShipLightVolumes.Region light = distance < LIGHT_RANGE
                    ? lights.request(ship, storageCamera.x, storageCamera.y, storageCamera.z, frame) : null;
            ShipVaporVolumes.View smoke = vaporEnabled && distance <= vaporRange
                    ? vapor.visit(current, ship, storageCamera.x, storageCamera.y, storageCamera.z, frame) : null;
            vaporActive |= smoke != null;

            var rotation = ship.rotationPoint();
            ship.center(scratch);
            if (toView != null) toView.transformPosition(scratch);
            put(scratch.x - camera.x, scratch.y - camera.y, scratch.z - camera.z, ship.radius());
            double lightWeight = light == null || !light.lit() ? 0.0
                    : Math.max(0.0, Math.min(1.0, (LIGHT_RANGE - distance) / LIGHT_FADE));
            if (lightWeight > 0.0) {
                float radius = (float) ship.radius() + 3.0f;
                float x = (float) (scratch.x - camera.x), y = (float) (scratch.y - camera.y), z = (float) (scratch.z - camera.z);
                spillMin.set(Math.min(spillMin.x, x - radius), Math.min(spillMin.y, y - radius), Math.min(spillMin.z, z - radius));
                spillMax.set(Math.max(spillMax.x, x + radius), Math.max(spillMax.y, y + radius), Math.max(spillMax.z, z + radius));
            }
            scratch.set(ship.position());
            inverse.set(ship.orientation());
            if (toView != null) {
                toView.transformPosition(scratch);
                inverse.premul(new Quaterniond().setFromNormalized(toView));
            }
            put(scratch.x - camera.x, scratch.y - camera.y, scratch.z - camera.z, lightWeight);
            inverse.conjugate();
            put(inverse.x, inverse.y, inverse.z, inverse.w);
            var scale = ship.scale();
            put(1.0 / scale.x(), 1.0 / scale.y(), 1.0 / scale.z(),
                    lightWeight > 0.0 ? light.slot * ShipLightVolumes.SIDE : -1);
            put(ship.minX() - rotation.x(), ship.minY() - rotation.y(), ship.minZ() - rotation.z(),
                    smoke == null ? -1 : smoke.layer());
            put(ship.maxX() + 1 - rotation.x(), ship.maxY() + 1 - rotation.y(), ship.maxZ() + 1 - rotation.z(),
                    smoke == null ? 0 : smoke.blend());
            if (light == null) put(0, 0, 0, 0);
            else put(rotation.x() - light.originX, rotation.y() - light.originY, rotation.z() - light.originZ, 0);
            if (smoke == null) {
                put(0, 0, 0, 0);
                put(0, 0, 0, 0);
                put(0, 0, 0, 0);
            } else {
                var origin = smoke.origin();
                var bounds = smoke.bounds();
                put(rotation.x() - origin.x(), rotation.y() - origin.y(), rotation.z() - origin.z(), 0);
                put(bounds.minX(), bounds.minY(), bounds.minZ(), 0);
                put(bounds.maxX(), bounds.maxY(), bounds.maxZ(), 0);
            }
            count++;
        }
        lights.update(current, frame);
        vapor.retire(frame);
        vapor.flush(current);
        if (count > 0) {
            rows.flip();
            VoxelTextureUpload.withUnpackState2D(data, () ->
                    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, TEXELS, count, GL_RGBA, GL_FLOAT, rows));
        }
    }

    private record VisibleShip(ShipFrame ship, Matrix4dc toView, Vector3d storageCamera, double distance) {}

    private static void put(double x, double y, double z, double w) {
        rows.put((float) x).put((float) y).put((float) z).put((float) w);
    }

    private static void allocate() {
        rows = MemoryUtil.memAllocFloat(MAX_SHIPS * TEXELS * 4);
        data = glGenTextures();
        VoxelTextureUpload.withUnpackState2D(data, () -> {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, TEXELS, MAX_SHIPS, 0, GL_RGBA, GL_FLOAT, (FloatBuffer) null);
        });
    }

    public static void uniforms(UniformHolder uniforms) {
        uniforms.uniform3f(PER_FRAME, "auramShipSpillMin", () -> spillMin);
        uniforms.uniform3f(PER_FRAME, "auramShipSpillMax", () -> spillMax);
        uniforms.uniform1i(PER_FRAME, "auramShipCount", () -> count);
        uniforms.uniform1b(PER_FRAME, "auramShipVaporActive", () -> vaporActive);
    }

    public static int dataTexture() {
        if (data == 0 && RenderSystem.isOnRenderThread()) allocate();
        return data;
    }

    public static int lightTexture() {
        return lights.texture();
    }

    public static int vaporTexture() {
        return vapor.texture();
    }

    /** Plot blocks inside a ship's grid invalidate that ship's light and vapor terrain. */
    public static void blockChanged(ClientLevel changed, BlockPos pos) {
        if (changed != level) return;
        lights.blockChanged(pos);
        vapor.blockChanged(pos);
    }
}
