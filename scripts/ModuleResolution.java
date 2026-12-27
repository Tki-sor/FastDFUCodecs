import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.module.*;
import java.net.URI;
import java.util.*;

/** Local experiment for the JDK part of a large mod graph. No game or launcher classes are loaded. */
public final class ModuleResolution {
    private static ModuleReference module(int id) {
        String name = "test.auto.m" + id;
        var descriptor = ModuleDescriptor.newAutomaticModule(name).packages(Set.of(name + ".game")).build();
        return new ModuleReference(descriptor, URI.create("memory:/" + name)) {
            @Override public ModuleReader open() throws IOException { throw new IOException("no bytecode"); }
        };
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        if (count < 1 || count > 1000) throw new IllegalArgumentException("Use 1 through 1000 modules");
        var refs = new LinkedHashMap<String,ModuleReference>();
        for (int index=0;index<count;index++) {
            var ref = module(index);
            refs.put(ref.descriptor().name(), ref);
        }
        Set<ModuleReference> all = Collections.unmodifiableSet(new LinkedHashSet<>(refs.values()));
        var finder = new ModuleFinder() {
            @Override public Optional<ModuleReference> find(String name) { return Optional.ofNullable(refs.get(name)); }
            @Override public Set<ModuleReference> findAll() { return all; }
        };
        var base = ModuleLayer.boot().configuration();
        var none = ModuleFinder.of();
        var bean = ManagementFactory.getThreadMXBean();
        if (!bean.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("Thread CPU unavailable");
        long wall = System.nanoTime(), cpu = bean.getCurrentThreadCpuTime();
        var config = base.resolveAndBind(finder, none, refs.keySet());
        cpu = bean.getCurrentThreadCpuTime() - cpu;
        wall = System.nanoTime() - wall;
        if (config.modules().size() != count) throw new AssertionError("missing modules");
        // Validate every edge inside the synthetic module layer. Ignore JDK-dependent parent modules.
        long edges = config.modules().stream().mapToLong(m -> m.reads().stream()
                .filter(q -> q.configuration() == config && q != m).count()).sum();
        if (edges != (long)count*(count-1)) throw new AssertionError("incomplete readability");
        System.out.printf(Locale.ROOT,"%s,%d,%d,%.3f,%.3f%n",Runtime.version(),count,edges,cpu/1e6,wall/1e6);
    }
}
