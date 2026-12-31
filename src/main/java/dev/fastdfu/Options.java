package dev.fastdfu;

/** Read once. Safe to load in Mixin's configuration phase. */
public final class Options {
    private static final String PREFIX = "fastdfucodecs.";
    public static final boolean ENABLED = flag("enabled", true);
    public static final boolean MERGE = ENABLED && flag("merge", true);
    public static final boolean PLAN = ENABLED && flag("plan", true);
    public static final boolean JSON = ENABLED && flag("json", true);
    public static final boolean JSON_INPUT = JSON && flag("jsonInput", true);
    public static final boolean CRITERIA = ENABLED && flag("criteria", true);
    public static final boolean SUPPORT = ENABLED && flag("support", true);
    public static final boolean JOIN = ENABLED && flag("join", true);
    public static final boolean BOOTSTRAP_PRIORITY = ENABLED && flag("bootstrapPriority", true);
    public static final boolean INVENTORY_PARTS = ENABLED && flag("inventoryParts", true);
    public static final boolean MENU_COPIES = ENABLED && flag("menuCopies", true);
    public static final boolean EMPTY_MAP = ENABLED && flag("emptyMap", true);
    public static final boolean EMPTY_RESTORE = EMPTY_MAP && flag("emptyRestore", true);
    public static final boolean EMPTY_GEMS = ENABLED && flag("emptyGems", true);
    public static final boolean RECIPE_ARENA = ENABLED && flag("recipeArena", true);
    public static final boolean VERIFY_RECIPE_ARENA = RECIPE_ARENA && flag("verifyRecipeArena", false);
    public static final boolean VOXEL_CACHE = JOIN && flag("voxelCache", true);
    public static final boolean GRID_RUNS = VOXEL_CACHE && flag("gridRuns", true);
    public static final boolean MERRY = JOIN && flag("merryShapes", true);
    public static final boolean FACTORIES = ENABLED && flag("registryFactories", true);
    public static final boolean RESOURCEFUL_FACTORIES = FACTORIES && flag("resourcefulFactories", true);
    public static final boolean RULE_WRITES = ENABLED && flag("ruleWrites", true);
    public static final boolean MODELS = ENABLED && flag("modelVariants", true);
    public static final boolean MODEL_SET = ENABLED && flag("modelSet", true);
    public static final boolean MIP_COLORS = ENABLED && flag("mipColors", true);
    public static final boolean VERIFY_MIP_COLORS = MIP_COLORS && flag("verifyMipColors", false);
    public static final boolean JEI_RECIPES = ENABLED && flag("jeiRecipes", true);
    public static final boolean JEI_FILTER = ENABLED && flag("jeiFilter", true);
    public static final boolean JEI_GROUPS = JEI_FILTER && flag("jeiGroups", true);
    public static final boolean SLOT_TAGS = ENABLED && flag("slotTags", true);
    public static final boolean COMPONENT_TOOLTIPS = ENABLED && flag("componentTooltips", true);
    public static final boolean VERIFY_TOOLTIPS = COMPONENT_TOOLTIPS && flag("verifyTooltips", false);
    public static final boolean VERIFY_SLOT_TAGS = SLOT_TAGS && flag("verifyTooltips", false);
    public static final boolean IRIS_PATH = ENABLED && flag("irisPath", true);
    public static final boolean PACK_PATHS = ENABLED && flag("packPaths", true);
    public static final boolean STATIONS = ENABLED && flag("stations", true);
    public static final boolean HANDLES = flag("handles", true);
    public static final boolean DIAGNOSTICS = flag("diagnostics", false);
    public static final boolean VERIFY_PACK_PATHS = PACK_PATHS && DIAGNOSTICS && flag("verifyPackPaths", false);
    public static final boolean STRICT = flag("strict", false);
    public static final int THRESHOLD = Math.max(1, Integer.getInteger(PREFIX + "threshold", 256));
    static final int MAX_LINKS = Math.clamp(Integer.getInteger(PREFIX + "maxLinks", 1024), 0, 4096);
    static final long MAX_NANOS = Math.clamp(Integer.getInteger(PREFIX + "linkMillis", 100), 0, 1000) * 1_000_000L;

    private static boolean flag(String name, boolean fallback) {
        return Boolean.parseBoolean(System.getProperty(PREFIX + name, Boolean.toString(fallback)));
    }

    private Options() {}
}
