package dev.ragdiff;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/insights")
final class InsightController {
    record View(Diagnosis.Report report,String model,QualityReport.Output analysis) {}
    private final BatchController batches;
    private final HistoryStore history;
    private final QualityReport analyst=new QualityReport(System.getenv());
    private final AtomicBoolean generating=new AtomicBoolean();
    private Diagnosis.Report example;

    InsightController(BatchController batches,HistoryStore history) {
        this.batches=batches;
        this.history=history;
    }

    private synchronized Diagnosis.Report demo() throws IOException,InterruptedException {
        if (example==null) example=Diagnosis.inspect(BatchRunner.demo(12).run());
        return example;
    }
    private Diagnosis.Report load(String id) throws IOException,InterruptedException {
        return "demo".equals(id) ? demo() : Diagnosis.inspect(batches.snapshot(id));
    }

    @GetMapping("/{id}")
    ResponseEntity<View> inspect(@PathVariable String id) throws IOException,InterruptedException {
        var report=load(id);
        var saved="demo".equals(id) ? null : history.insight(id);
        return ResponseEntity.ok().header("Cache-Control","no-store").body(new View(report,analyst.model(),saved));
    }

    @PostMapping(value="/{id}/report",consumes="application/json")
    QualityReport.Output generate(@PathVariable String id) throws IOException,InterruptedException {
        if (!generating.compareAndSet(false,true)) throw new IllegalArgumentException("有报告正在生成，请稍后再试");
        try {
            var report=load(id);
            var output=analyst.generate(report);
            if (!"demo".equals(id)) history.saveInsight(id,output);
            return output;
        } finally { generating.set(false); }
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("error","实验不存在或尚未结束")); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));
    }

    static int cli(String[] args,PrintStream out,PrintStream err) {
        boolean useModel=args.length==4 && "--model".equals(args[3]);
        if (args.length!=3 && !useModel) {
            err.println("Usage: insights BATCH.json OUTPUT.json [--model]");
            return 1;
        }
        try {
            Path output=Path.of(args[2]);
            if (Files.exists(output) || !Files.isDirectory(output.toAbsolutePath().getParent()))
                throw new IllegalArgumentException("输出路径无效");
            var result=Input.JSON.readValue(Path.of(args[1]).toFile(),BatchRunner.Result.class);
            var report=Diagnosis.inspect(result);
            if (result.total()<1 || report.items().size()!=result.total()) throw new IllegalArgumentException("批次不完整");
            var analysis=useModel ? new QualityReport(System.getenv()).generate(report) : null;
            var view=new View(report,useModel ? analysis.model() : "",analysis);
            Files.write(output,Input.JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(view),StandardOpenOption.CREATE_NEW);
            out.printf("Cases %d | review %d | clusters %d | traced %d%n",report.total(),report.bad(),
                    report.clusters().size(),report.traced());
            return 0;
        } catch (IOException | RuntimeException e) {
            err.println("诊断失败，请检查完整批次文件、输出路径或分析模型配置 ("+e.getClass().getSimpleName()+")");
            return 1;
        }
    }
}
