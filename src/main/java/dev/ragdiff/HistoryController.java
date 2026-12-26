package dev.ragdiff;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/api/history")
public class HistoryController {
    private final HistoryStore store;

    HistoryController(HistoryStore store) { this.store = store; }

    @GetMapping("/config")
    Map<String, Boolean> config() { return Map.of("enabled",store.enabled()); }

    @GetMapping
    HistoryStore.Page list(@RequestParam(defaultValue="") String q, @RequestParam(defaultValue="") String status,
                           @RequestParam(defaultValue="") String mode, @RequestParam(defaultValue="false") boolean archived,
                           @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return store.search(q.strip(), archived, status, mode, page, size);
    }

    @GetMapping("/{id}")
    HistoryStore.Entry entry(@PathVariable String id) { return store.get(id); }

    @GetMapping("/{id}/result")
    ResponseEntity<BatchRunner.Result> result(@PathVariable String id) {
        return ResponseEntity.ok().header("Cache-Control","no-store").body(store.result(id));
    }

    @PatchMapping("/{id}")
    HistoryStore.Entry edit(@PathVariable String id, @RequestBody HistoryStore.Edit edit) {
        return store.edit(id, edit);
    }

    @GetMapping("/{id}/trend")
    List<HistoryStore.Point> trend(@PathVariable String id, @RequestParam String metric,
                                   @RequestParam(defaultValue="30") int limit) {
        return store.trend(id, metric, limit);
    }

    @GetMapping("/costs")
    UsageStore.Dashboard costs(@RequestParam(defaultValue="30") int days) {
        return UsageStore.dashboard(store,days);
    }

    @GetMapping("/compare")
    HistoryAnalysis.Comparison compare(@RequestParam String from, @RequestParam String to,
                                       @RequestParam(defaultValue="answerF1") String metric) {
        if (from.equals(to)) throw new IllegalArgumentException("请选择两个不同实验");
        return HistoryAnalysis.compare(store.get(from), store.get(to), metric, store.result(from), store.result(to));
    }

    @PostMapping("/examples")
    synchronized List<String> examples() throws IOException {
        if (!store.enabled()) throw new HistoryStore.Unavailable(null);
        // All six versions are labelled simulations, evaluated now against the same annotations.
        try (var in = new ClassPathResource("static/examples/demo.json").getInputStream()) {
            var source = Input.read(in);
            var ids = new ArrayList<String>();
            int n=0;
            for (int cutoff : List.of(0, 4, 8, 11, 9, 18)) {
                var rows = new ArrayList<Experiment.Sample>();
                for (var s : source.cases()) {
                    rows.add(new Experiment.Sample(s.id(),s.category(),s.question(),s.relevant(),s.references(),
                            s.baseline(),rows.size()<cutoff ? s.candidate() : s.baseline()));
                }
                String version = "方案 " + (++n);
                var e = new Experiment("客服知识库 · "+version, "BM25", version, source.k(),source.gate(),rows);
                ids.add(store.record("EXAMPLE", e, new Evaluator().evaluate(e)));
            }
            return ids;
        }
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("error","没有找到该实验")); }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));
    }
}

@RestControllerAdvice
class HistoryErrors {
    @ExceptionHandler(HistoryStore.Unavailable.class)
    ResponseEntity<?> unavailable(HistoryStore.Unavailable e) {
        return ResponseEntity.status(503).body(Map.of("error", e.getMessage()));
    }
}
