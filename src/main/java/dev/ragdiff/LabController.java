package dev.ragdiff;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Semaphore;
import static dev.ragdiff.Dataset.require;

@RestController
@RequestMapping("/api/lab")
final class LabController {
    private final DatasetStore datasets;
    private final HistoryStore history;
    private final Lab.Models models=Lab.Models.load(System.getenv());
    private final Semaphore slots=new Semaphore(2);
    LabController(DatasetStore datasets,HistoryStore history) {
        this.datasets=datasets;
        this.history=history;
    }
    record Request(String datasetId,Integer version,int k,Lab.Strategy baseline,Lab.Strategy candidate,String question) {}
    record Preview(LabIndex.Query baseline,LabIndex.Query candidate) {}

    @GetMapping("/config")
    Map<String,Object> config() {
        return Map.of("embedding",Lab.Models.name(models.embed()),"generator",Lab.Models.name(models.chat()),
                "persistent",history.enabled(),"examples",Lab.demo().items().stream().map(i->i.label().question()).toList());
    }

    @PostMapping("/preview")
    @Operation(summary="对同一问题试跑两套检索和回答方案")
    Preview preview(@RequestBody Request form) throws IOException,InterruptedException {
        String question=Dataset.text(form.question,2000,"问题");
        return execute(form,(data,a,b)->new Preview(a.query(question,form.k),b.query(question,form.k)));
    }

    @PostMapping("/run")
    @Operation(summary="按已发布数据集版本执行配对评测")
    BatchRunner.Result run(@RequestBody Request form) throws IOException,InterruptedException {
        require(form.version!=null,"批量评测需要已发布版本");
        return execute(form,(data,a,b)->{
            var suite=data.plan(null,"A · "+form.baseline.search(),"B · "+form.candidate.search(),form.k);
            var plan=new BatchPlan(suite.name(),suite.baseline(),suite.candidate(),suite.k(),suite.gate(),
                    suite.concurrency(),60000,0,suite.cases());
            var result=new BatchRunner("LAB",plan,null,null,null).runLab(a,b,data);
            history.save(result,plan);
            return result;
        });
    }

    private interface Task<T> {
        T apply(Dataset data,LabIndex a,LabIndex b) throws IOException,InterruptedException;
    }

    private <T> T execute(Request form,Task<T> task) throws IOException,InterruptedException {
        require(form.baseline!=null && form.candidate!=null && form.k>=1 && form.k<=10,"需要两套方案，Top K 为 1 到 10");
        String id=Dataset.text(form.datasetId,64,"数据集编号");
        form.baseline.validate(models);
        form.candidate.validate(models);
        if(!slots.tryAcquire()) throw new Busy();
        try {
            if(id.equals("demo") && !Objects.equals(form.version,1)) throw new NoSuchElementException();
            var data=id.equals("demo")?Lab.demo():datasets.read(id,form.version);
            require(!data.sources().isEmpty(),"请先在数据集中导入文档");
            var a=new LabIndex(data.sources(),form.baseline,models);
            var b=form.baseline.equals(form.candidate)?a:new LabIndex(data.sources(),form.candidate,models);
            return task.apply(data,a,b);
        } finally { slots.release(); }
    }

    static final class Busy extends RuntimeException {}
    @ExceptionHandler(Busy.class)
    ResponseEntity<?> busy() { return ResponseEntity.status(429).body(Map.of("error","实验室繁忙，请稍后重试")); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(Map.of("error",e.getMessage())); }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("error","数据集或版本不存在")); }
    @ExceptionHandler(IOException.class)
    ResponseEntity<?> failed() { return ResponseEntity.status(502).body(Map.of("error","实验执行失败，请检查模型接口和返回格式")); }
}
