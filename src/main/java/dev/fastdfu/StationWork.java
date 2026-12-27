package dev.fastdfu;

import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One startup request per game loader. No response or parsed station list is stored here. */
public final class StationWork {
    private static boolean first = true;
    private static FutureTask<Void> pending;

    private StationWork() {}

    public static synchronized <T> void load(Supplier<T> readLocal, Consumer<T> load) {
        await();
        boolean initial = first;
        first = false;
        T local = readLocal.get();
        if (!initial || local != null || !startup()) {
            load.accept(local);
            return;
        }

        // Only the existing remote branch moves. Its original request, codec and list updates run once.
        var task = new FutureTask<Void>(() -> {
            long start = System.nanoTime();
            try {
                load.accept(null);
                if (Options.DIAGNOSTICS) elapsed("completed", start);
            } catch (RuntimeException | Error failure) {
                System.err.println("[fastdfucodecs] station initialization failed " + failure.getClass().getName());
                throw failure;
            }
            return null;
        });
        try {
            var thread = Thread.ofPlatform().daemon().inheritInheritableThreadLocals(false)
                    .name("FastDFU station initialization").unstarted(task);
            thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
            thread.start();
        } catch (SecurityException | IllegalThreadStateException unavailable) {
            load.accept(null);
            return;
        }
        pending = task;
        if (Options.DIAGNOSTICS) System.err.println("[fastdfucodecs] stations async started");
    }

    private static boolean startup() {
        if (!Thread.currentThread().getName().startsWith("modloading-worker-")
                || System.getProperty("adastra.stations") != null) return false;
        return StackWalker.getInstance().walk(frames -> frames.limit(8).anyMatch(f ->
                f.getClassName().equals("earth.terrarium.adastra.AdAstra") && f.getMethodName().equals("init")));
    }

    /** Called before either public reader and before command reloads. Publish the original list via Future.get. */
    public static synchronized void await() {
        if (pending == null) return;
        long start = System.nanoTime();
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    pending.get();
                    return;
                } catch (InterruptedException retry) {
                    interrupted = true;
                } catch (ExecutionException error) {
                    if (error.getCause() instanceof Error fatal) throw fatal;
                    if (error.getCause() instanceof RuntimeException cause) throw cause;
                    throw new IllegalStateException(error.getCause());
                }
            }
        } finally {
            pending = null;
            if (interrupted) Thread.currentThread().interrupt();
            if (Options.DIAGNOSTICS) elapsed("wait", start);
        }
    }

    private static void elapsed(String label, long start) {
        System.err.printf(Locale.ROOT, "[fastdfucodecs] stations async %s ms=%.3f%n", label,
                (System.nanoTime() - start) / 1e6);
    }
}
