package dev.ragdiff;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/datasets")
final class DatasetController {
    private final DatasetStore store;
    private final QuestionGenerator generator=new QuestionGenerator(System.getenv());
    private final AtomicBoolean generating=new AtomicBoolean();

    DatasetController(DatasetStore store) { this.store=store; }

    record Settings(String name,boolean archived) {}
    record Publish(String note) {}

    @GetMapping
    Map<String,Object> list() {
        String model="";
        try {
            var info=generator.model().info();
            model=info.model()+" @ "+info.host();
        } catch (IllegalArgumentException ignored) { /* local generation is always available */ }
        return Map.of("persistent",store.persistent(),"generator",model,"items",store.list());
    }

    @PostMapping
    Dataset create(@RequestBody Settings form) { return store.save(Dataset.create(form.name)); }

    @PostMapping("/demo")
    Dataset demo() throws IOException {
        var text=new ClassPathResource("dataset-demo.md").getContentAsString(StandardCharsets.UTF_8);
        var draft=Dataset.create("星河云 · 客服知识库");
        var withDoc=draft.add(new Dataset.Source("KB-01","星河云服务手册",text));
        var ready=generator.run(withDoc,new QuestionGenerator.Request("KB-01","LOCAL",12,null));
        return store.save(new Dataset(ready.id(),ready.name(),1,0,ready.updatedMs(),false,ready.sources(),ready.items()));
    }

    @GetMapping("/{id}")
    Dataset detail(@PathVariable String id) { return store.read(id,null); }

    @PutMapping("/{id}")
    Dataset settings(@PathVariable String id,@RequestParam long revision,@RequestBody Settings form) {
        return store.save(store.draft(id,revision).settings(form.name,form.archived));
    }

    @PostMapping(value="/{id}/documents",consumes="application/json")
    Dataset text(@PathVariable String id,@RequestParam long revision,@RequestBody Dataset.Source source) {
        return store.save(store.draft(id,revision).add(source));
    }

    @PostMapping(value="/{id}/documents",consumes="multipart/form-data")
    Dataset upload(@PathVariable String id,@RequestParam long revision,@RequestParam String code,
                   @RequestParam String name,@RequestParam MultipartFile file) throws IOException {
        var draft=store.draft(id,revision);
        var body=DocumentText.extract(Objects.toString(file.getOriginalFilename(),""),file.getBytes());
        return store.save(draft.add(new Dataset.Source(code,name,body)));
    }

    @DeleteMapping("/{id}/documents")
    Dataset removeDocument(@PathVariable String id,@RequestParam long revision,@RequestParam String code) {
        return store.save(store.draft(id,revision).removeSource(code));
    }

    @PostMapping("/{id}/generate")
    Dataset generate(@PathVariable String id,@RequestParam long revision,@RequestBody QuestionGenerator.Request request) {
        if (!generating.compareAndSet(false,true)) throw new IllegalArgumentException("已有出题任务运行中，请稍后重试");
        try { return store.save(generator.run(store.draft(id,revision),request)); }
        finally { generating.set(false); }
    }

    @PostMapping("/{id}/items")
    Dataset createItem(@PathVariable String id,@RequestParam long revision,@RequestBody Dataset.Annotation annotation) {
        return store.save(store.draft(id,revision).edit(null,annotation));
    }

    @PutMapping("/{id}/items/{item}")
    Dataset edit(@PathVariable String id,@PathVariable String item,@RequestParam long revision,
                 @RequestBody Dataset.Annotation annotation) {
        return store.save(store.draft(id,revision).edit(item,annotation));
    }

    @DeleteMapping("/{id}/items/{item}")
    Dataset remove(@PathVariable String id,@PathVariable String item,@RequestParam long revision) {
        return store.save(store.draft(id,revision).remove(item));
    }

    @GetMapping("/{id}/versions")
    List<DatasetStore.Version> versions(@PathVariable String id) { return store.versions(id); }

    @PostMapping("/{id}/versions")
    Dataset publish(@PathVariable String id,@RequestParam long revision,@RequestBody Publish form) {
        return store.publish(store.draft(id,revision),form.note);
    }

    @GetMapping("/{id}/versions/{version}")
    Dataset snapshot(@PathVariable String id,@PathVariable int version) { return store.read(id,version); }

    @PostMapping("/{id}/versions/{version}/restore")
    Dataset restore(@PathVariable String id,@PathVariable int version,@RequestParam long revision) {
        return store.save(store.draft(id,revision).restore(store.read(id,version)));
    }

    @GetMapping("/{id}/versions/{version}/suite")
    BatchPlan suite(@PathVariable String id,@PathVariable int version,
                    @RequestParam(required=false) Dataset.Difficulty difficulty,
                    @RequestParam(defaultValue="Baseline") String baseline,
                    @RequestParam(defaultValue="Candidate") String candidate,
                    @RequestParam(defaultValue="3") int k) {
        return store.read(id,version).plan(difficulty,baseline,candidate,k);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error",ex.getMessage()));
    }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("error","数据集或版本不存在")); }

    @ExceptionHandler(DatasetStore.Conflict.class)
    ResponseEntity<?> conflict(DatasetStore.Conflict ex) {
        return ResponseEntity.status(409).body(Map.of("error",ex.getMessage()));
    }
}
