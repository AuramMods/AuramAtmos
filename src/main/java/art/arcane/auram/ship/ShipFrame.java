package art.arcane.auram.ship;

import net.minecraft.core.BlockPos;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.UUID;

/**
 * A moving block grid at one render instant. Its blocks live at plot coordinates in the same level,
 * and its pose places those plot coordinates in the world.
 */
public record ShipFrame(UUID id, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                        Vector3dc position, Quaterniondc orientation, Vector3dc rotationPoint, Vector3dc scale) {
    public ShipFrame {
        position = new Vector3d(position);
        orientation = new Quaterniond(orientation);
        rotationPoint = new Vector3d(rotationPoint);
        scale = new Vector3d(scale);
    }

    /** Converts a plot position to the world. */
    public Vector3d toWorld(double x, double y, double z, Vector3d dest) {
        dest.set(x, y, z).sub(rotationPoint).mul(scale);
        return orientation.transform(dest).add(position);
    }

    /** Converts a world position to the plot. */
    public Vector3d toPlot(double x, double y, double z, Vector3d dest) {
        dest.set(x, y, z).sub(position);
        orientation.transformInverse(dest);
        return dest.div(scale.x(), scale.y(), scale.z()).add(rotationPoint);
    }

    public boolean contains(BlockPos plot) {
        return contains(plot.getX(), plot.getY(), plot.getZ());
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public int sizeX() {
        return maxX - minX + 1;
    }

    public int sizeY() {
        return maxY - minY + 1;
    }

    public int sizeZ() {
        return maxZ - minZ + 1;
    }

    /** The world-space center of the block bounds. */
    public Vector3d center(Vector3d dest) {
        return toWorld((minX + maxX + 1) * 0.5, (minY + maxY + 1) * 0.5, (minZ + maxZ + 1) * 0.5, dest);
    }

    /** Radius of a sphere around {@link #center} that contains every block. */
    public double radius() {
        double x = sizeX() * scale.x(), y = sizeY() * scale.y(), z = sizeZ() * scale.z();
        return 0.5 * Math.sqrt(x * x + y * y + z * z);
    }

    /** Distance from a world position to the nearest point of the block bounds. */
    public double distanceTo(double x, double y, double z) {
        Vector3d local = toPlot(x, y, z, new Vector3d());
        double dx = Math.max(0.0, Math.max(minX - local.x, local.x - (maxX + 1)));
        double dy = Math.max(0.0, Math.max(minY - local.y, local.y - (maxY + 1)));
        double dz = Math.max(0.0, Math.max(minZ - local.z, local.z - (maxZ + 1)));
        return Math.sqrt(dx * dx * scale.x() * scale.x() + dy * dy * scale.y() * scale.y()
                + dz * dz * scale.z() * scale.z());
    }
}
