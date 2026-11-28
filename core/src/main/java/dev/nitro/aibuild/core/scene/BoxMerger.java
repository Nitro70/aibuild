package dev.nitro.aibuild.core.scene;

import java.util.ArrayList;
import java.util.List;

/**
 * Merges a labelled 3D grid into as few solid boxes as it reasonably can.
 *
 * <p>Greedy: from each unclaimed cell, grow along X, then Z, then Y while every
 * cell in the way carries the same label. Not optimal, but a wall becomes one box
 * and a floor becomes one box, which is what keeps a description of an existing
 * house short enough to hand to a model.
 */
public final class BoxMerger {

    /** One merged box, inclusive on both ends, as offsets from the grid's minimum corner. */
    public record Box(int x1, int y1, int z1, int x2, int y2, int z2, int label) {
        public long volume() {
            return (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1);
        }
    }

    private BoxMerger() {}

    /**
     * @param labels one entry per cell, indexed {@code (y * sizeZ + z) * sizeX + x};
     *               0 means "leave out", anything else is a label to merge on
     */
    public static List<Box> merge(int[] labels, int sizeX, int sizeY, int sizeZ) {
        if (labels.length != sizeX * sizeY * sizeZ) {
            throw new IllegalArgumentException("labels do not match the size given");
        }
        boolean[] claimed = new boolean[labels.length];
        List<Box> boxes = new ArrayList<>();

        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    int at = (y * sizeZ + z) * sizeX + x;
                    int label = labels[at];
                    if (label == 0 || claimed[at]) {
                        continue;
                    }

                    int x2 = x;
                    while (x2 + 1 < sizeX && free(labels, claimed, x2 + 1, y, z, sizeX, sizeZ, label)) {
                        x2++;
                    }

                    int z2 = z;
                    while (z2 + 1 < sizeZ && row(labels, claimed, x, x2, y, z2 + 1, sizeX, sizeZ, label)) {
                        z2++;
                    }

                    int y2 = y;
                    while (y2 + 1 < sizeY && layer(labels, claimed, x, x2, z, z2, y2 + 1, sizeX, sizeZ, label)) {
                        y2++;
                    }

                    for (int yy = y; yy <= y2; yy++) {
                        for (int zz = z; zz <= z2; zz++) {
                            for (int xx = x; xx <= x2; xx++) {
                                claimed[(yy * sizeZ + zz) * sizeX + xx] = true;
                            }
                        }
                    }
                    boxes.add(new Box(x, y, z, x2, y2, z2, label));
                }
            }
        }
        return boxes;
    }

    private static boolean free(int[] labels, boolean[] claimed, int x, int y, int z,
                                int sizeX, int sizeZ, int label) {
        int at = (y * sizeZ + z) * sizeX + x;
        return !claimed[at] && labels[at] == label;
    }

    private static boolean row(int[] labels, boolean[] claimed, int x1, int x2, int y, int z,
                               int sizeX, int sizeZ, int label) {
        for (int x = x1; x <= x2; x++) {
            if (!free(labels, claimed, x, y, z, sizeX, sizeZ, label)) {
                return false;
            }
        }
        return true;
    }

    private static boolean layer(int[] labels, boolean[] claimed, int x1, int x2, int z1, int z2,
                                 int y, int sizeX, int sizeZ, int label) {
        for (int z = z1; z <= z2; z++) {
            if (!row(labels, claimed, x1, x2, y, z, sizeX, sizeZ, label)) {
                return false;
            }
        }
        return true;
    }
}
