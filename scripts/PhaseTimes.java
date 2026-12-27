import jdk.jfr.consumer.RecordingFile;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/** Read only timestamps and opaque counters. Do not export full JFR event payloads. */
public final class PhaseTimes {
    private static Instant earliest(Instant a, Instant b) {
        return a == null || b.isBefore(a) ? b : a;
    }

    private static long ms(Instant start, Instant end) {
        return end == null ? -1 : Duration.between(start, end).toMillis();
    }

    private static void read(Path path) throws Exception {
        Instant start = null, stop = null, server = null, probe = null;
        try (var file = new RecordingFile(path)) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.JVMInformation" -> start = event.getInstant("jvmStartTime");
                    case "jdk.Shutdown" -> stop = event.getStartTime();
                    case "jdk.ThreadStart" -> {
                        var thread = event.getThread("thread");
                        if (thread != null && "Server thread".equals(thread.getJavaName())) {
                            server = earliest(server, event.getStartTime());
                        }
                    }
                    case "jdk.ClassLoad" -> {
                        if (event.getClass("loadedClass").getName().equals("probe.Probe")) {
                            probe = earliest(probe, event.getStartTime());
                        }
                    }
                }
            }
        }
        if (start == null || stop == null || probe == null)
            throw new IllegalStateException("Missing startup, probe or shutdown event " + path);
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d%n", path.getParent().getFileName(), ms(start,stop),
                ms(start,server), ms(start,probe), server == null ? -1 : ms(server,probe));
    }

    public static void main(String[] args) throws Exception {
        System.out.println("key,jvm_wall_ms,server_thread_ms,probe_enter_ms,server_to_probe_ms");
        for (String arg : args) read(Path.of(arg));
    }
}
