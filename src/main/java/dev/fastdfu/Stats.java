package dev.fastdfu;

import java.util.concurrent.atomic.LongAdder;

public enum Stats {
    FACTORY, FOUR, UNSUPPORTED, RECOGNIZED, NOT_ROOT, COLD, OTHER_OPS, BUDGET, LINK_FAILED,
    LINK_NANOS, LINKED, EXECUTED, MERGED, NON_PLAIN, CUSTOM_FUNCTION, ORIGINAL_COMBINE,
    JSON_READER, JSON_COMPACT, CRI_HIT, CRI_MISS, CRI_SKIP, SUPPORT_GRID, SUPPORT_FALLBACK, JOIN_OR,
    JOIN_DISK_HIT, JOIN_MEMORY_HIT, JOIN_STORED, MERRY_BUILD, MERRY_COPY, MODEL_REUSE, MODEL_BUILD,
    REGISTRY_FACTORY, REGISTRY_INVOKE, JEI_RECIPE_ROWS, JEI_RECIPE_KEYS, JEI_STRING_FAST,
    GRID_RUNS, INVENTORY_INDEX, INVENTORY_FALLBACK, MENU_SLOT, EMPTY_MAP, EMPTY_RESTORE, EMPTY_GEMS, JEI_GROUPS,
    RECIPE_TABLES, RECIPE_DENSE_WORDS, RECIPE_PAGES, RECIPE_PAGE_WORDS,
    RECIPE_MARK_CHECK, RECIPE_READ_CHECK, RECIPE_MISMATCH,
    SLOT_HIT, SLOT_STORE, SLOT_VERIFIED, SLOT_MISMATCH, TOOLTIP_SKIP, TOOLTIP_ORIGINAL, TOOLTIP_VERIFIED, TOOLTIP_MISMATCH,
    MIP_TABLE, MIP_CHECKED, MIP_MISMATCH,
    RULE_WRITE,
    PACK_PATH, PACK_PATH_FALLBACK, PACK_PATH_CHECK, PACK_PATH_MISMATCH;

    private final LongAdder value = Options.DIAGNOSTICS ? new LongAdder() : null;

    public void hit() {
        if (Options.DIAGNOSTICS) value.increment();
    }

    public void add(long delta) {
        if (Options.DIAGNOSTICS) value.add(delta);
    }

    public long count() { return Options.DIAGNOSTICS ? value.sum() : 0; }

    public static String summary() {
        StringBuilder result = new StringBuilder("[fastdfucodecs] ap4");
        for (Stats s : values()) result.append(' ').append(s).append('=').append(s.count());
        return result.toString();
    }

    public static void startup() {
        if (Options.DIAGNOSTICS) {
            System.err.println("[fastdfucodecs] enabled=" + Options.ENABLED + " merge=" + Options.MERGE
                    + " plan=" + Options.PLAN + " threshold=" + Options.THRESHOLD);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> System.err.println(summary()), "fastdfucodecs-stats"));
        }
    }
}
