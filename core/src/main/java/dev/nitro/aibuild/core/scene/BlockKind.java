package dev.nitro.aibuild.core.scene;

import java.util.Set;

/**
 * What a block means to someone about to build: empty, ground, something that
 * grows, or something that was put there (a build, a trunk, a chest).
 *
 * <p>A heuristic over block names, because "is this natural" is not something the
 * game records. Getting one wrong only moves a block between the ground map and
 * the list of existing blocks, and the model sees both.
 */
public enum BlockKind {
    /** Nothing there. Air, cave air. */
    AIR,
    /** Water, lava, bubble columns. */
    FLUID,
    /** Natural ground: stone, dirt, sand, ores, snow, ice. */
    TERRAIN,
    /** Ground cover that is fine to build over: grass, flowers, saplings, snow layers. */
    PLANT,
    /** Tree canopies: leaves and mushroom caps. Shown as an outline, not block by block. */
    FOLIAGE,
    /** Anything else: builds, logs, furniture, redstone. */
    OBJECT;

    private static final Set<String> AIR_NAMES = Set.of(
            "air", "cave_air", "void_air", "structure_void");

    private static final Set<String> FLUID_NAMES = Set.of("water", "lava", "bubble_column");

    private static final Set<String> TERRAIN_NAMES = Set.of(
            "stone", "deepslate", "dirt", "grass_block", "coarse_dirt", "podzol", "rooted_dirt",
            "mycelium", "mud", "sand", "red_sand", "suspicious_sand", "gravel", "suspicious_gravel",
            "clay", "sandstone", "red_sandstone", "granite", "diorite", "andesite", "tuff", "calcite",
            "dripstone_block", "pointed_dripstone", "smooth_basalt", "basalt", "blackstone",
            "netherrack", "soul_sand", "soul_soil", "crimson_nylium", "warped_nylium", "end_stone",
            "bedrock", "snow_block", "powder_snow", "ice", "packed_ice", "blue_ice", "terracotta",
            "magma_block", "moss_block", "pale_moss_block", "farmland", "dirt_path", "sculk",
            "amethyst_block", "budding_amethyst", "raw_iron_block", "raw_copper_block",
            "infested_stone", "infested_deepslate", "glowstone", "muddy_mangrove_roots",
            "frosted_ice");

    private static final Set<String> PLANT_NAMES = Set.of(
            "short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "seagrass",
            "tall_seagrass", "kelp", "kelp_plant", "sugar_cane", "snow", "vine", "glow_lichen",
            "moss_carpet", "pale_moss_carpet", "pale_hanging_moss", "pink_petals", "leaf_litter",
            "wildflowers", "bush", "firefly_bush", "short_dry_grass", "tall_dry_grass",
            "sweet_berry_bush", "brown_mushroom", "red_mushroom", "lily_pad", "hanging_roots",
            "spore_blossom", "cave_vines", "cave_vines_plant", "big_dripleaf", "big_dripleaf_stem",
            "small_dripleaf", "azalea", "flowering_azalea", "cactus", "cactus_flower", "bamboo",
            "bamboo_sapling", "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet",
            "oxeye_daisy", "cornflower", "lily_of_the_valley", "wither_rose", "sunflower", "lilac",
            "rose_bush", "peony", "torchflower", "pitcher_plant", "open_eyeblossom",
            "closed_eyeblossom", "crimson_roots", "warped_roots", "nether_sprouts",
            "crimson_fungus", "warped_fungus", "weeping_vines", "weeping_vines_plant",
            "twisting_vines", "twisting_vines_plant", "sea_pickle", "sculk_vein", "cocoa");

    private static final Set<String> FOLIAGE_NAMES = Set.of(
            "brown_mushroom_block", "red_mushroom_block", "mushroom_stem", "nether_wart_block",
            "warped_wart_block", "shroomlight");

    /**
     * @param block a block id, with or without namespace and state,
     *              e.g. {@code minecraft:oak_leaves[distance=3]}
     */
    public static BlockKind of(String block) {
        if (block == null) {
            return AIR;
        }
        String path = pathOf(block);

        if (AIR_NAMES.contains(path)) {
            return AIR;
        }
        if (FLUID_NAMES.contains(path)) {
            return FLUID;
        }
        if (TERRAIN_NAMES.contains(path) || path.endsWith("_ore")
                || (path.endsWith("_terracotta") && !path.endsWith("_glazed_terracotta"))) {
            return TERRAIN;
        }
        if (path.endsWith("_leaves") || FOLIAGE_NAMES.contains(path)) {
            return FOLIAGE;
        }
        if (PLANT_NAMES.contains(path) || path.endsWith("_sapling") || path.endsWith("_tulip")
                || path.endsWith("_coral") || path.endsWith("_coral_fan")
                || path.endsWith("_propagule")) {
            return PLANT;
        }
        return OBJECT;
    }

    /** {@code minecraft:oak_stairs[facing=east]} becomes {@code oak_stairs}. */
    static String pathOf(String block) {
        int bracket = block.indexOf('[');
        String id = bracket >= 0 ? block.substring(0, bracket) : block;
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    /** True for what a column's surface is made of: ground or open fluid. */
    public boolean isGround() {
        return this == TERRAIN || this == FLUID;
    }
}
