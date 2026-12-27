package dev.fastdfu.test;

import dev.fastdfu.Options;
import dev.fastdfu.Stats;

public final class Check {
    public static void main(String[] args) throws Exception {
        Differential.main(args);
        System.out.println(Stats.summary());
        if (Options.PLAN && (Stats.EXECUTED.count() == 0 || Stats.LINK_FAILED.count() > 0))
            throw new AssertionError("Plan not executed");
        if (Options.MERGE != (Stats.MERGED.count() > 0)) throw new AssertionError("Unexpected merge coverage");
    }
}
