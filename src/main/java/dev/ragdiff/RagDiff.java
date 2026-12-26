package dev.ragdiff;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

@SpringBootApplication
public class RagDiff {
    public static void main(String[] args) {
        if (args.length == 0 || args[0].startsWith("--server.")) {
            SpringApplication.run(RagDiff.class, args);
        } else {
            System.exit(cli(args, System.out, System.err));
        }
    }

    static int cli(String[] args, PrintStream out, PrintStream err) {
        if (args.length > 0 && "insights".equals(args[0])) return InsightController.cli(args,out,err);
        if (args.length > 0 && "gate".equals(args[0])) return Regression.cli(args,out,err);
        if (args.length > 0 && args[0].startsWith("batch")) return batch(args, out, err);
        boolean live = args.length > 0 && "judge".equals(args[0]);
        if (args.length != 3 || !(live || "eval".equals(args[0]))) {
            err.println("Usage: java -jar ragdiff.jar (eval|judge) INPUT.json REPORT.json");
            return 1;
        }
        try (var input = Files.newInputStream(Path.of(args[1]))) {
            Path output = Path.of(args[2]);
            if (Files.exists(output) || !Files.isDirectory(output.toAbsolutePath().getParent())) {
                throw new IllegalArgumentException("输出文件已存在或目录不存在");
            }
            var experiment = Input.read(input);
            var judge = live ? new JudgeConfig(System.getenv()).create() : null;
            var report = new Evaluator().evaluate(experiment, judge);
            byte[] json = Input.JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
            Files.write(output, json, StandardOpenOption.CREATE_NEW);
            try (var store = new HistoryStore()) {
                String id = store.record(live ? "REVIEW" : "OFFLINE", experiment, report);
                if (id != null) out.println("MySQL experiment " + id);
            } catch (HistoryStore.Unavailable | IllegalArgumentException ex) {
                err.println("Report written, MySQL save failed");
                return 5;
            }
            out.printf("%s | n=%d | k=%d%n", report.name(), report.rows().size(), report.k());
            report.metrics().forEach((key, m) -> out.printf(java.util.Locale.ROOT,
                    "%-20s %9.4f -> %9.4f (%+.4f)  n=%d%n", key, m.baseline(), m.candidate(), m.delta(), m.count()));
            report.checks().forEach(c -> out.printf("%s %s  actual=%s  threshold=%s%n",
                    c.passed() ? "PASS" : "FAIL", c.rule(), c.actual(), c.threshold()));
            if (report.judge() != null) {
                out.printf("Judge %s | paired=%d | errors=%d%n", report.judge().model(),
                        report.judge().paired(), report.judge().errors());
                if (report.judge().errors() > 0) return 3;
            }
            return report.passed() ? 0 : 2;
        } catch (IOException | IllegalArgumentException ex) {
            err.println("Evaluation failed: " + ex.getMessage());
            return 1;
        }
    }

    private static int batch(String[] args, PrintStream out, PrintStream err) {
        boolean demo = args[0].equals("batch-demo");
        boolean judge = args[0].equals("batch-judge");
        if (demo ? args.length != 2 : args.length != 3 || !(judge || args[0].equals("batch"))) {
            err.println("Usage: batch-demo OUTPUT.json | (batch|batch-judge) SUITE.json OUTPUT.json");
            return 1;
        }
        try {
            Path output = Path.of(args[args.length - 1]);
            if (Files.exists(output) || !Files.isDirectory(output.toAbsolutePath().getParent())) {
                throw new IllegalArgumentException("输出文件已存在或目录不存在");
            }
            BatchRunner runner;
            if (demo) {
                runner = BatchRunner.demo(null);
            } else {
                try (var input = Files.newInputStream(Path.of(args[1]))) {
                    runner = BatchRunner.live(Input.read(input, BatchPlan.class), judge, System.getenv());
                }
            }
            var result = runner.run();
            Files.write(output, Input.JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(result),
                    StandardOpenOption.CREATE_NEW);
            try (var store = new HistoryStore()) {
                store.save(result, runner.plan());
                if (store.enabled()) out.println("MySQL experiment " + result.id());
            } catch (HistoryStore.Unavailable | IllegalArgumentException ex) {
                err.println("Report written, MySQL save failed");
                return 5;
            }
            out.printf("%s | paired=%d/%d attempts=%d elapsed=%dms exit=%d%n", result.mode(),
                    result.paired(), result.total(), result.attempts(), result.elapsedMs(), result.exitCode());
            result.calls().stream().filter(c -> c.error() != null)
                    .forEach(c -> err.printf("%s %s %s%n", c.id(), c.side(), c.error()));
            if (result.report() != null) result.report().checks().forEach(c ->
                    out.printf("%s %s actual=%s threshold=%s%n", c.passed() ? "PASS" : "FAIL",
                            c.rule(), c.actual(), c.threshold()));
            return result.exitCode();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            err.println("Batch cancelled");
            return 130;
        } catch (IOException | IllegalArgumentException ex) {
            err.println("Batch failed: " + ex.getMessage());
            return 1;
        }
    }
}
