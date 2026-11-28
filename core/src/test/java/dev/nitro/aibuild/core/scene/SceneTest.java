package dev.nitro.aibuild.core.scene;

import dev.nitro.aibuild.core.plan.Pos;
import dev.nitro.aibuild.core.transform.PlanRotation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneTest {

    /** Flat grass at y=-1 with stone under it, air above. */
    private static String flatWorld(int x, int y, int z) {
        if (y < -1) {
            return "minecraft:stone";
        }
        return y == -1 ? "minecraft:grass_block[snowy=false]" : "minecraft:air";
    }

    @Test
    void classifiesTheUsualSuspects() {
        assertEquals(BlockKind.AIR, BlockKind.of("minecraft:cave_air"));
        assertEquals(BlockKind.FLUID, BlockKind.of("minecraft:water[level=0]"));
        assertEquals(BlockKind.TERRAIN, BlockKind.of("minecraft:grass_block[snowy=false]"));
        assertEquals(BlockKind.TERRAIN, BlockKind.of("minecraft:deepslate_diamond_ore"));
        assertEquals(BlockKind.TERRAIN, BlockKind.of("minecraft:orange_terracotta"));
        assertEquals(BlockKind.OBJECT, BlockKind.of("minecraft:orange_glazed_terracotta[facing=north]"));
        assertEquals(BlockKind.PLANT, BlockKind.of("minecraft:short_grass"));
        assertEquals(BlockKind.PLANT, BlockKind.of("minecraft:oak_sapling[stage=0]"));
        assertEquals(BlockKind.FOLIAGE, BlockKind.of("minecraft:oak_leaves[distance=2,persistent=false]"));
        assertEquals(BlockKind.OBJECT, BlockKind.of("minecraft:oak_log[axis=y]"));
        assertEquals(BlockKind.OBJECT, BlockKind.of("minecraft:oak_planks"));
        assertEquals(BlockKind.OBJECT, BlockKind.of("minecraft:redstone_wire"));
    }

    @Test
    void mergesAWallIntoOneBox() {
        int sizeX = 5;
        int sizeY = 3;
        int sizeZ = 1;
        int[] labels = new int[sizeX * sizeY * sizeZ];
        java.util.Arrays.fill(labels, 7);
        List<BoxMerger.Box> boxes = BoxMerger.merge(labels, sizeX, sizeY, sizeZ);
        assertEquals(1, boxes.size());
        assertEquals(new BoxMerger.Box(0, 0, 0, 4, 2, 0, 7), boxes.get(0));
    }

    @Test
    void mergeKeepsDifferentBlocksApartAndCoversEveryCell() {
        int sizeX = 4;
        int sizeY = 2;
        int sizeZ = 3;
        int[] labels = new int[sizeX * sizeY * sizeZ];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = (i % 3 == 0) ? 0 : 1 + (i % 2);
        }
        List<BoxMerger.Box> boxes = BoxMerger.merge(labels, sizeX, sizeY, sizeZ);

        int[] rebuilt = new int[labels.length];
        for (BoxMerger.Box box : boxes) {
            for (int y = box.y1(); y <= box.y2(); y++) {
                for (int z = box.z1(); z <= box.z2(); z++) {
                    for (int x = box.x1(); x <= box.x2(); x++) {
                        int at = (y * sizeZ + z) * sizeX + x;
                        assertEquals(0, rebuilt[at], "a cell was claimed twice");
                        rebuilt[at] = box.label();
                    }
                }
            }
        }
        assertEquals(java.util.Arrays.toString(labels), java.util.Arrays.toString(rebuilt));
    }

    @Test
    void flatGroundReadsAsMinusOneEverywhere() {
        SceneGrid grid = new SceneGrid(-2, -3, -2, 5, 6, 5).fill(SceneTest::flatWorld);
        String text = SceneDescriber.describe(grid, null, List.of(), SceneDescriber.Options.forWorld());

        assertTrue(text.contains("z=-2:  -1 -1 -1 -1 -1"), text);
        assertTrue(text.contains("a=grass_block"), text);
        assertTrue(text.contains("None: the area is untouched."), text);
    }

    @Test
    void anExistingWallIsListedAsOneBox() {
        SceneGrid grid = new SceneGrid(-4, -2, -4, 9, 8, 9).fill((x, y, z) -> {
            if (z == 2 && x >= -1 && x <= 3 && y >= 0 && y <= 2) {
                return "minecraft:cobblestone";
            }
            return flatWorld(x, y, z);
        });
        String text = SceneDescriber.describe(grid, new Pos(0, 0, -3), List.of(), SceneDescriber.Options.forWorld());

        assertTrue(text.contains("-1,0,2 to 3,2,2 cobblestone"), text);
        assertTrue(text.contains("PLAYER standing at 0,0,-3"), text);
        // Built blocks are not ground, so the ground under the wall still reads -1.
        assertFalse(text.contains("   0  "), text);
    }

    @Test
    void waterGetsItsOwnSymbolAndCanopiesAreOutlined() {
        SceneGrid grid = new SceneGrid(0, -2, 0, 6, 10, 6).fill((x, y, z) -> {
            if (x == 0 && y == -1) {
                return "minecraft:water[level=0]";
            }
            if (x >= 3 && z >= 3 && y >= 4 && y <= 5) {
                return "minecraft:oak_leaves[distance=1,persistent=false]";
            }
            if (x == 4 && z == 4 && y >= 0 && y <= 3) {
                return "minecraft:oak_log[axis=y]";
            }
            if (x == 1 && z == 1 && y == 0) {
                return "minecraft:poppy";
            }
            return flatWorld(x, y, z);
        });
        String text = SceneDescriber.describe(grid, null, List.of(), SceneDescriber.Options.forWorld());

        assertTrue(text.contains("~=water"), text);
        assertTrue(text.contains("4,0,4 to 4,3,4 oak_log[axis=y]"), text);
        assertTrue(text.contains("x 3..5, z 3..5, y 4..5"), text);
        assertTrue(text.contains("Ground cover such as grass and flowers (1 blocks)"), text);
    }

    @Test
    void unloadedColumnsAreMarkedUnknownNotEmpty() {
        SceneGrid grid = new SceneGrid(0, -2, 0, 3, 4, 1).fill((x, y, z) -> x == 2 ? null : flatWorld(x, y, z));
        String text = SceneDescriber.describe(grid, null, List.of(), SceneDescriber.Options.forWorld());
        assertTrue(text.contains("z=0:  -1 -1  ?"), text);
    }

    @Test
    void marksAreListedByName() {
        SceneGrid grid = new SceneGrid(0, 0, 0, 2, 2, 2).fill((x, y, z) -> "minecraft:air");
        String text = SceneDescriber.describe(grid, null,
                List.of(new SceneDescriber.Mark("gate", new Pos(5, 0, -3))), SceneDescriber.Options.forWorld());
        assertTrue(text.contains("\"gate\" at 5,0,-3"), text);
    }

    @Test
    void largeAreasAreSampledNotDumped() {
        SceneGrid grid = new SceneGrid(-60, -2, -60, 121, 4, 121).fill(SceneTest::flatWorld);
        String text = SceneDescriber.describe(grid, null, List.of(),
                new SceneDescriber.Options("in world coordinates", null, 100, 40));
        assertTrue(text.contains("Sampled every 4 blocks"), text);
        // 121 rows sampled every 4 is 31 rows per map.
        long rows = text.lines().filter(line -> line.startsWith("z=")).count();
        assertEquals(62, rows);
    }

    @Test
    void compassFollowsTheRotation() {
        assertTrue(Compass.describe(PlanRotation.NONE).contains("-Z is north"));
        // A player looking north gets the plan turned 180, so plan -Z points south.
        String turned = Compass.describe(PlanRotation.CLOCKWISE_180);
        assertTrue(turned.contains("-Z points south"), turned);
        assertTrue(turned.contains("+X points west"), turned);
    }
}
