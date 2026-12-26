package dev.ragdiff;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
public class JudgeController {
    private final HistoryStore history;

    JudgeController() { this(new HistoryStore(Map.of())); }

    @org.springframework.beans.factory.annotation.Autowired
    public JudgeController(HistoryStore history) { this.history = history; }
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Evaluator evaluator = new Evaluator();

    @GetMapping("/api/judge/config")
    ChatJudge.Info config() {
        try {
            return new JudgeConfig(System.getenv()).info();
        } catch (IllegalArgumentException ex) {
            return new ChatJudge.Info(false, "", "", ex.getMessage(), 0);
        }
    }

    @PostMapping(value = "/api/judge", consumes = "application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=Experiment.class)))
    ResponseEntity<?> evaluate(HttpServletRequest request) throws IOException {
        if (!busy.compareAndSet(false, true)) {
            return ResponseEntity.status(409).body(Map.of("error", "已有裁判批次正在运行"));
        }
        try {
            var input = Input.read(request.getInputStream());
            var judge = new JudgeConfig(System.getenv()).create();
            var report = evaluator.evaluate(input, judge);
            try {
                var id = history.record("REVIEW", input, report);
                return id == null ? ResponseEntity.ok(report)
                        : ResponseEntity.ok().header("X-Experiment-Id", id).body(report);
            } catch (HistoryStore.Unavailable e) {
                return ResponseEntity.ok().header("X-History-Error", "save-failed").body(report);
            }
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } finally {
            busy.set(false);
        }
    }

    record Demo(Experiment experiment, Evaluator.Report report) {}

    // Fixed inputs only. Fixture answers are never selected for user-supplied experiments.
    @GetMapping("/api/judge/demo")
    Demo demo() throws IOException {
        try (var example = new ClassPathResource("static/examples/judge-demo.json").getInputStream();
             var stream = new ClassPathResource("judge-fixtures.json").getInputStream()) {
            var experiment = Input.read(example);
            var fixtures = Input.JSON.readTree(stream);
            var peers=java.util.List.of(DemoPanel.model(fixtures,1,java.util.List.of()),
                    DemoPanel.model(fixtures,2,java.util.List.of()));
            var judge=DemoPanel.model(fixtures,0,peers);
            return new Demo(experiment, evaluator.evaluate(experiment, judge));
        }
    }
}
