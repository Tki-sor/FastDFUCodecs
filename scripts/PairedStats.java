import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.TreeMap;

/** java scripts/PairedStats.java trials.csv summary.csv
 * Each observation is a pair of JVMs. Repeated reloads are averaged within each JVM.
 * Positive savings mean plan was faster. Percentages use the baseline group mean.
 */
public final class PairedStats {
    private static final int DRAWS = 100_000;
    private static final long SEED = 0xDF012L;
    private static final String INPUT = "trial,order,mode,ready_ms,reload1_ms,reload2_ms,reload3_ms,"
            + "reload4_ms,reload5_ms,reload6_ms";
    private static final String OUTPUT = "metric,pairs,baseline_mean_ms,plan_mean_ms,baseline_median_ms,"
            + "plan_median_ms,mean_saved_ms,median_saved_ms,saved_pct,plan_faster_pairs,ties,"
            + "ci95_saved_ms_low,ci95_saved_ms_high,ci95_saved_pct_low,ci95_saved_pct_high,p_two_sided";

    private record Run(int order, BigDecimal[] ms) {
        BigDecimal sum(int start, int end) {
            BigDecimal total = BigDecimal.ZERO;
            for (int i = start; i < end; i++) total = total.add(ms[i]);
            return total;
        }
    }

    // The fixed schema contains only numbers and mode names. Accept PowerShell's quoted fields.
    private static String[] fields(String line) {
        String[] columns = line.split(",", -1);
        if (columns.length != 10) throw new IllegalArgumentException("Expected ten fields in " + line);
        for (int i = 0; i < columns.length; i++) {
            String s = columns[i].strip();
            if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
            columns[i] = s;
        }
        return columns;
    }

    private static Run[][] read(Path file) throws Exception {
        var rows = Files.readAllLines(file);
        if (rows.isEmpty() || !String.join(",", fields(rows.getFirst().replace("\uFEFF", ""))).equals(INPUT))
            throw new IllegalArgumentException("Expected header " + INPUT);
        var pairs = new TreeMap<Integer, Run[]>();
        for (String row : rows.subList(1, rows.size())) {
            if (row.isBlank()) continue;
            String[] fields = fields(row);
            int trial = Integer.parseInt(fields[0]), order = Integer.parseInt(fields[1]);
            int mode = switch (fields[2]) {
                case "baseline" -> 0;
                case "plan" -> 1;
                default -> throw new IllegalArgumentException("Unknown mode in " + row);
            };
            Run[] pair = pairs.computeIfAbsent(trial, key -> new Run[2]);
            if (trial < 0 || (order != 1 && order != 2) || pair[mode] != null)
                throw new IllegalArgumentException("Invalid or duplicate trial entry " + row);
            var ms = new BigDecimal[7];
            for (int j = 0; j < ms.length; j++) {
                ms[j] = new BigDecimal(fields[j + 3]);
                if (!(ms[j].doubleValue() > 0) || !Double.isFinite(ms[j].doubleValue()))
                    throw new IllegalArgumentException("Invalid elapsed time in " + row);
            }
            pair[mode] = new Run(order, ms);
        }
        if (pairs.isEmpty()) throw new IllegalArgumentException("No trials");
        for (int trial = 0; trial < pairs.size(); trial++) {
            Run[] pair = pairs.get(trial);
            if (pair == null || pair[0] == null || pair[1] == null || pair[0].order == pair[1].order)
                throw new IllegalArgumentException("Incomplete or incorrectly ordered trial " + trial);
        }
        return pairs.values().toArray(Run[][]::new);
    }

    // Common divisors (rounds and pair count) cancel. Compare decimal sums to include exact ties.
    private static double flips(BigDecimal[] delta, int i, BigDecimal sum, BigDecimal threshold) {
        if (threshold.signum() == 0) return 1;
        if (i == delta.length) return sum.abs().compareTo(threshold) >= 0 ? 1 : 0;
        if (delta[i].signum() == 0) return flips(delta, i + 1, sum, threshold);
        return 0.5 * (flips(delta, i + 1, sum.add(delta[i]), threshold)
                + flips(delta, i + 1, sum.subtract(delta[i]), threshold));
    }

    private static double quantile(double[] sorted, double p) {
        double k = p * (sorted.length - 1);
        int i = (int) k;
        return sorted[i] + (k - i) * (sorted[(int) Math.ceil(k)] - sorted[i]);
    }

    private static String metric(Run[][] pairs, String name, int start, int end) {
        int n = pairs.length, rounds = end - start, wins = 0, ties = 0;
        double[] baseline = new double[n], plan = new double[n], saved = new double[n];
        BigDecimal[] delta = new BigDecimal[n];
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            var b = pairs[i][0].sum(start, end);
            var p = pairs[i][1].sum(start, end);
            baseline[i] = b.doubleValue() / rounds;
            plan[i] = p.doubleValue() / rounds;
            delta[i] = b.subtract(p);
            sum = sum.add(delta[i]);
            saved[i] = delta[i].doubleValue() / rounds;
            if (delta[i].signum() > 0) wins++;
            if (delta[i].signum() == 0) ties++;
        }
        double meanB = Arrays.stream(baseline).average().orElseThrow();
        double meanP = Arrays.stream(plan).average().orElseThrow();
        double meanSaved = sum.doubleValue() / rounds / n;
        double[] bootMs = new double[DRAWS], bootPct = new double[DRAWS];
        // Reusing the same seed for each metric selects the same paired JVMs in each draw.
        var random = new SplittableRandom(SEED);
        for (int draw = 0; draw < DRAWS; draw++) {
            double b = 0, d = 0;
            for (int i = 0; i < n; i++) {
                int pair = random.nextInt(n);
                b += baseline[pair];
                d += saved[pair];
            }
            bootMs[draw] = d / n;
            bootPct[draw] = 100 * d / b;
        }
        Arrays.sort(bootMs);
        Arrays.sort(bootPct);
        Arrays.sort(baseline);
        Arrays.sort(plan);
        Arrays.sort(saved);
        return String.format(Locale.ROOT,
                "%s,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%d,%d,%.6f,%.6f,%.6f,%.6f,%s",
                name, n, meanB, meanP, quantile(baseline, .5), quantile(plan, .5),
                meanSaved, quantile(saved, .5), 100 * meanSaved / meanB, wins, ties,
                quantile(bootMs, .025), quantile(bootMs, .975), quantile(bootPct, .025),
                quantile(bootPct, .975), flips(delta, 0, BigDecimal.ZERO, sum.abs()));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: java PairedStats.java input.csv output.csv");
        Path input = Path.of(args[0]), output = Path.of(args[1]).toAbsolutePath();
        if (Files.exists(output) && Files.isSameFile(input, output))
            throw new IllegalArgumentException("Use a separate output file");
        Run[][] pairs = read(input);
        String csv = String.join("\n", OUTPUT, metric(pairs, "startup", 0, 1), metric(pairs, "reload1", 1, 2),
                metric(pairs, "reload2_6", 2, 7), metric(pairs, "reload1_6", 1, 7));
        Files.createDirectories(output.getParent());
        Files.writeString(output, csv + "\n");
    }
}
