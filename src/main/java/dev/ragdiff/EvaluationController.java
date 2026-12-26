package dev.ragdiff;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
public class EvaluationController {
    private final Evaluator evaluator = new Evaluator();
    private final HistoryStore history;

    EvaluationController() { this(new HistoryStore(Map.of())); }

    @org.springframework.beans.factory.annotation.Autowired
    public EvaluationController(HistoryStore history) { this.history = history; }

    @PostMapping(value = "/api/evaluate", consumes = "application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=Experiment.class)))
    public ResponseEntity<?> evaluate(HttpServletRequest request) throws IOException {
        try {
            var input = Input.read(request.getInputStream());
            var report = evaluator.evaluate(input);
            if ("true".equals(request.getParameter("save"))) {
                if (!history.enabled()) return ResponseEntity.status(503).body(Map.of("error","未配置 MySQL"));
                String mode = "true".equals(request.getParameter("example")) ? "EXAMPLE" : "OFFLINE";
                var id = history.record(mode, input, report);
                return ResponseEntity.ok().header("X-Experiment-Id", id).body(report);
            }
            return ResponseEntity.ok(report);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }
}
