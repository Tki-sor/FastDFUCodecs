package dev.fastdfu;

/** Implemented on the existing ap4 decoder. The decoder owns its sole plan. */
public interface PlanTarget {
    void fastdfu$install(DecodePlan plan);
}
