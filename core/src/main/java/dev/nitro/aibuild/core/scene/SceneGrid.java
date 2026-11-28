package dev.nitro.aibuild.core.scene;

import dev.nitro.aibuild.core.plan.Pos;

import java.util.HashMap;
import java.util.Map;

/**
 * A box of blocks read out of the world, in whatever coordinate frame the reader
 * chose: the plan's own local frame for a model prompt, or plain world
 * coordinates for an agent.
 *
 * <p>Pure data, so everything that interprets it can be tested without the game.
 * Each cell holds the block as a {@code /setblock} string, for example
 * {@code minecraft:oak_stairs[facing=east]}, or null when that part of the world
 * is not loaded and so is genuinely unknown.
 */
public final class SceneGrid {

    /** Reads one block in the grid's frame. Returns null for unloaded or unknown. */
    @FunctionalInterface
    public interface BlockReader {
        String blockAt(int x, int y, int z);
    }

    /** Largest grid allowed, so a typo in a radius cannot exhaust the heap. */
    public static final long MAX_VOLUME = 4_000_000L;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final String[] cells;

    public SceneGrid(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("a scene needs at least one block in each direction");
        }
        long volume = (long) sizeX * sizeY * sizeZ;
        if (volume > MAX_VOLUME) {
            throw new IllegalArgumentException("an area of " + volume + " blocks is too large to read at once (limit "
                    + MAX_VOLUME + "). Ask for a smaller area.");
        }
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.cells = new String[(int) volume];
    }

    /** A grid covering the inclusive box between two corners. */
    public static SceneGrid between(Pos a, Pos b) {
        int x0 = Math.min(a.x(), b.x());
        int y0 = Math.min(a.y(), b.y());
        int z0 = Math.min(a.z(), b.z());
        return new SceneGrid(x0, y0, z0,
                Math.abs(a.x() - b.x()) + 1,
                Math.abs(a.y() - b.y()) + 1,
                Math.abs(a.z() - b.z()) + 1);
    }

    /**
     * Fills every cell from {@code reader}. Strings are pooled per grid, so a
     * scene of grass and stone holds two strings, not thirty thousand.
     */
    public SceneGrid fill(BlockReader reader) {
        Map<String, String> pool = new HashMap<>();
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    String block = reader.blockAt(minX + x, minY + y, minZ + z);
                    if (block != null) {
                        block = pool.computeIfAbsent(block, key -> key);
                    }
                    cells[index(x, y, z)] = block;
                }
            }
        }
        return this;
    }

    /** Index of a cell given offsets from the minimum corner. Matches {@link BoxMerger}. */
    int index(int dx, int dy, int dz) {
        return (dy * sizeZ + dz) * sizeX + dx;
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x < minX + sizeX
                && y >= minY && y < minY + sizeY
                && z >= minZ && z < minZ + sizeZ;
    }

    /** The block at a position in the grid's frame, or null if unknown or outside. */
    public String get(int x, int y, int z) {
        if (!contains(x, y, z)) {
            return null;
        }
        return cells[index(x - minX, y - minY, z - minZ)];
    }

    public void set(int x, int y, int z, String block) {
        if (!contains(x, y, z)) {
            throw new IndexOutOfBoundsException(x + "," + y + "," + z + " is outside the scene");
        }
        cells[index(x - minX, y - minY, z - minZ)] = block;
    }

    public int minX() { return minX; }
    public int minY() { return minY; }
    public int minZ() { return minZ; }
    public int maxX() { return minX + sizeX - 1; }
    public int maxY() { return minY + sizeY - 1; }
    public int maxZ() { return minZ + sizeZ - 1; }
    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }

    public long volume() {
        return (long) sizeX * sizeY * sizeZ;
    }
}
