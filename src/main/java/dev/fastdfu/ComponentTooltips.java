package dev.fastdfu;

/** A failed cross-check disables negative filtering for this loader, including subsequent reloads. */
public final class ComponentTooltips {
    private ComponentTooltips() {}
    private static volatile boolean bypass;
    public static boolean bypass(){return bypass;}
    public static void mismatch(){
        if (!bypass) System.err.println("[fastdfucodecs] incomplete item component keys; restoring registry scans");
        bypass=true;
        Stats.TOOLTIP_MISMATCH.hit();
    }
}
