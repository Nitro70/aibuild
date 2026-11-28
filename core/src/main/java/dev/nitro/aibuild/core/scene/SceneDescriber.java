package dev.nitro.aibuild.core.scene;

import dev.nitro.aibuild.core.plan.Pos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a {@link SceneGrid} into text a model can build against.
 *
 * <p>Four parts, chosen to stay small while still answering what a builder needs
 * to know: how high the ground is in every column, what the ground is made of,
 * what has already been built (merged into boxes, in the same shape as the ops
 * the model writes), and where the trees are. A 33 by 33 area comes to a few
 * thousand tokens, which every provider takes in its stride.
 */
public final class SceneDescriber {

    /** A named point the player marked, shown so a prompt can refer to it. */
    public record Mark(String name, Pos pos) {}

    /**
     * @param frame          one line saying what the coordinates are, e.g. "world
     *                       coordinates" or "your plan's coordinates"
     * @param compass        an optional line relating the frame to the real compass
     * @param maxObjectLines cap on the existing block list, so a city does not
     *                       swamp the prompt
     * @param maxMapColumns  maps wider than this are sampled every few columns
     */
    public record Options(String frame, String compass, int maxObjectLines, int maxMapColumns) {
        public static Options forModel(String compass) {
            return new Options("in your plan's own coordinates", compass, 600, 48);
        }

        public static Options forWorld() {
            return new Options("in world coordinates", "-Z is north, +Z is south, +X is east, -X is west.",
                    800, 64);
        }
    }

    /** Symbols for surface blocks, most common first. Water and lava keep fixed ones. */
    private static final String SYMBOLS =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789#%&*+=@$";

    private SceneDescriber() {}

    public static String describe(SceneGrid grid, Pos viewer, List<Mark> marks, Options options) {
        StringBuilder out = new StringBuilder(8192);
        int sizeX = grid.sizeX();
        int sizeZ = grid.sizeZ();

        out.append("AREA ").append(options.frame()).append(": x ").append(grid.minX()).append("..").append(grid.maxX())
                .append(", y ").append(grid.minY()).append("..").append(grid.maxY())
                .append(", z ").append(grid.minZ()).append("..").append(grid.maxZ()).append('\n');
        if (options.compass() != null && !options.compass().isBlank()) {
            out.append(options.compass()).append('\n');
        }
        if (viewer != null) {
            out.append("PLAYER standing at ").append(viewer).append(" (feet). Keep that spot clear.\n");
        }
        if (marks != null && !marks.isEmpty()) {
            out.append("MARKS the player placed: ");
            for (int i = 0; i < marks.size(); i++) {
                Mark mark = marks.get(i);
                out.append(i == 0 ? "" : "; ").append('"').append(mark.name()).append("\" at ").append(mark.pos());
            }
            out.append('\n');
        }

        // ----------------------------------------------------- ground columns
        int[] groundY = new int[sizeX * sizeZ];
        String[] surface = new String[sizeX * sizeZ];
        final int unknown = Integer.MIN_VALUE;
        final int above = Integer.MAX_VALUE;
        final int none = Integer.MIN_VALUE + 1;

        for (int dz = 0; dz < sizeZ; dz++) {
            for (int dx = 0; dx < sizeX; dx++) {
                int x = grid.minX() + dx;
                int z = grid.minZ() + dz;
                int column = dz * sizeX + dx;
                String top = grid.get(x, grid.maxY(), z);
                if (top == null) {
                    groundY[column] = unknown;
                    continue;
                }
                if (BlockKind.of(top) == BlockKind.TERRAIN) {
                    groundY[column] = above;
                    surface[column] = top;
                    continue;
                }
                groundY[column] = none;
                for (int y = grid.maxY(); y >= grid.minY(); y--) {
                    String block = grid.get(x, y, z);
                    if (block != null && BlockKind.of(block).isGround()) {
                        groundY[column] = y;
                        surface[column] = block;
                        break;
                    }
                }
            }
        }

        int step = Math.max(1, (int) Math.ceil(Math.max(sizeX, sizeZ) / (double) options.maxMapColumns()));
        List<Integer> columnsX = new ArrayList<>();
        for (int dx = 0; dx < sizeX; dx += step) {
            columnsX.add(dx);
        }
        List<Integer> rowsZ = new ArrayList<>();
        for (int dz = 0; dz < sizeZ; dz += step) {
            rowsZ.add(dz);
        }

        out.append("\nGROUND HEIGHT: the Y of the top ground block in each column, so anything standing on it")
                .append(" starts one higher. Rows run from low z (top) to high z, columns from low x (left) to high x.")
                .append(" ^ = ground is above this area, v = no ground in this area, ? = not loaded.");
        if (step > 1) {
            out.append(" Sampled every ").append(step).append(" blocks.");
        }
        out.append('\n');

        int width = 3;
        for (int value : groundY) {
            if (value != unknown && value != above && value != none) {
                width = Math.max(width, Integer.toString(value).length() + 1);
            }
        }
        String rowLabelFormat = "z=%" + (labelWidth(grid.minZ(), grid.maxZ())) + "d:";
        out.append(" ".repeat(String.format(rowLabelFormat, 0).length())).append(' ');
        for (int dx : columnsX) {
            out.append(pad(Integer.toString(grid.minX() + dx), width));
        }
        out.append("   <- x\n");
        for (int dz : rowsZ) {
            out.append(String.format(rowLabelFormat, grid.minZ() + dz)).append(' ');
            for (int dx : columnsX) {
                int value = groundY[dz * sizeX + dx];
                String cell = value == unknown ? "?" : value == above ? "^" : value == none ? "v" : Integer.toString(value);
                out.append(pad(cell, width));
            }
            out.append('\n');
        }

        // ------------------------------------------------------ surface blocks
        Map<String, Integer> counts = new HashMap<>();
        for (String block : surface) {
            if (block != null) {
                counts.merge(simplify(block), 1, Integer::sum);
            }
        }
        List<Map.Entry<String, Integer>> byCount = new ArrayList<>(counts.entrySet());
        byCount.sort((a, b) -> b.getValue() - a.getValue());
        Map<String, Character> symbols = new LinkedHashMap<>();
        int next = 0;
        for (Map.Entry<String, Integer> entry : byCount) {
            String path = BlockKind.pathOf(entry.getKey());
            char symbol;
            if (path.equals("water")) {
                symbol = '~';
            } else if (path.equals("lava")) {
                symbol = '!';
            } else if (next < SYMBOLS.length()) {
                symbol = SYMBOLS.charAt(next++);
            } else {
                symbol = '+';
            }
            symbols.put(entry.getKey(), symbol);
        }

        out.append("\nSURFACE BLOCK of each column, same layout:");
        for (Map.Entry<String, Character> entry : symbols.entrySet()) {
            out.append(' ').append(entry.getValue()).append('=').append(shortId(entry.getKey()));
        }
        out.append(" (?=not loaded, .=no ground)\n");
        for (int dz : rowsZ) {
            out.append(String.format(rowLabelFormat, grid.minZ() + dz)).append(' ');
            for (int dx : columnsX) {
                int column = dz * sizeX + dx;
                String block = surface[column];
                char symbol = block != null ? symbols.get(simplify(block))
                        : groundY[column] == unknown ? '?' : '.';
                out.append(symbol);
            }
            out.append('\n');
        }

        // ------------------------------------------------- existing blocks
        Map<String, Integer> labelOf = new HashMap<>();
        List<String> labelNames = new ArrayList<>();
        labelNames.add(null);
        int sizeY = grid.sizeY();
        int[] objectLabels = new int[(int) grid.volume()];
        boolean[] foliageColumn = new boolean[sizeX * sizeZ];
        int[] foliageMinY = new int[sizeX * sizeZ];
        int[] foliageMaxY = new int[sizeX * sizeZ];
        int plants = 0;
        boolean anyFoliage = false;

        for (int dy = 0; dy < sizeY; dy++) {
            for (int dz = 0; dz < sizeZ; dz++) {
                for (int dx = 0; dx < sizeX; dx++) {
                    String block = grid.get(grid.minX() + dx, grid.minY() + dy, grid.minZ() + dz);
                    if (block == null) {
                        continue;
                    }
                    switch (BlockKind.of(block)) {
                        case OBJECT -> {
                            int label = labelOf.computeIfAbsent(block, key -> {
                                labelNames.add(key);
                                return labelNames.size() - 1;
                            });
                            objectLabels[grid.index(dx, dy, dz)] = label;
                        }
                        case PLANT -> plants++;
                        case FOLIAGE -> {
                            int column = dz * sizeX + dx;
                            int y = grid.minY() + dy;
                            if (!foliageColumn[column]) {
                                foliageColumn[column] = true;
                                foliageMinY[column] = y;
                                foliageMaxY[column] = y;
                            } else {
                                foliageMinY[column] = Math.min(foliageMinY[column], y);
                                foliageMaxY[column] = Math.max(foliageMaxY[column], y);
                            }
                            anyFoliage = true;
                        }
                        default -> {
                            // Air, fluid and terrain are covered by the maps above.
                        }
                    }
                }
            }
        }

        List<BoxMerger.Box> boxes = BoxMerger.merge(objectLabels, sizeX, sizeY, sizeZ);
        out.append("\nEXISTING BLOCKS that are not natural ground (buildings, tree trunks, redstone, anything placed).");
        if (boxes.isEmpty()) {
            out.append(" None: the area is untouched.\n");
        } else {
            out.append(" One per line, \"x,y,z block\" or \"x1,y1,z1 to x2,y2,z2 block\" for a solid box:\n");
            int shown = Math.min(boxes.size(), options.maxObjectLines());
            for (int i = 0; i < shown; i++) {
                BoxMerger.Box box = boxes.get(i);
                int x1 = grid.minX() + box.x1();
                int y1 = grid.minY() + box.y1();
                int z1 = grid.minZ() + box.z1();
                out.append(x1).append(',').append(y1).append(',').append(z1);
                if (box.volume() > 1) {
                    out.append(" to ").append(grid.minX() + box.x2()).append(',')
                            .append(grid.minY() + box.y2()).append(',').append(grid.minZ() + box.z2());
                }
                out.append(' ').append(shortId(labelNames.get(box.label()))).append('\n');
            }
            if (boxes.size() > shown) {
                out.append("... and ").append(boxes.size() - shown)
                        .append(" more not shown. The area is busy; look at a smaller part for the rest.\n");
            }
        }

        if (anyFoliage) {
            out.append("\nTREE CANOPIES (leaves), as areas they cover:\n");
            int[] canopyLabels = new int[sizeX * sizeZ];
            for (int i = 0; i < canopyLabels.length; i++) {
                canopyLabels[i] = foliageColumn[i] ? 1 : 0;
            }
            // Merged in two dimensions: a flat grid of columns, one layer deep.
            List<BoxMerger.Box> canopies = BoxMerger.merge(canopyLabels, sizeX, sizeZ, 1);
            int shown = 0;
            for (BoxMerger.Box canopy : canopies) {
                if (shown++ >= 150) {
                    out.append("... more canopy not shown.\n");
                    break;
                }
                int low = Integer.MAX_VALUE;
                int high = Integer.MIN_VALUE;
                // In this 2D merge the grid's "y" axis is z.
                for (int dz = canopy.y1(); dz <= canopy.y2(); dz++) {
                    for (int dx = canopy.x1(); dx <= canopy.x2(); dx++) {
                        int column = dz * sizeX + dx;
                        low = Math.min(low, foliageMinY[column]);
                        high = Math.max(high, foliageMaxY[column]);
                    }
                }
                out.append("x ").append(grid.minX() + canopy.x1()).append("..").append(grid.minX() + canopy.x2())
                        .append(", z ").append(grid.minZ() + canopy.y1()).append("..").append(grid.minZ() + canopy.y2())
                        .append(", y ").append(low).append("..").append(high).append('\n');
            }
        }

        if (plants > 0) {
            out.append("\nGround cover such as grass and flowers (").append(plants)
                    .append(" blocks) is not listed. Building over it is fine.\n");
        }
        return out.toString();
    }

    /**
     * The surface map groups by block, not by state, so grass with and without
     * snow on it share a symbol.
     */
    private static String simplify(String block) {
        int bracket = block.indexOf('[');
        return bracket >= 0 ? block.substring(0, bracket) : block;
    }

    /** Drops the default namespace. The plan format puts it back. */
    static String shortId(String block) {
        return block.startsWith("minecraft:") ? block.substring("minecraft:".length()) : block;
    }

    private static int labelWidth(int min, int max) {
        return Math.max(Integer.toString(min).length(), Integer.toString(max).length());
    }

    private static String pad(String text, int width) {
        return text.length() >= width ? " " + text : " ".repeat(width - text.length()) + text;
    }
}
