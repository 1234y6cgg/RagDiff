package dev.ragdiff;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/monitors")
final class MonitorController {
    private final MonitorService service;
    private final AtomicBoolean preview=new AtomicBoolean();
    MonitorController(MonitorService service) { this.service=service; }

    @GetMapping
    Map<String,Object> dashboard() {
        return Map.of("enabled",service.enabled(),"webhook",service.hook.configured(),
                "schedules",service.enabled() ? service.store.schedules() : List.of(),
                "runs",service.enabled() ? service.store.recent() : List.of());
    }

    @PostMapping(value="/preview",consumes="application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=Regression.Policy.class)))
    Regression.Decision preview(HttpServletRequest request) throws IOException, InterruptedException {
        var policy=Input.read(request.getInputStream(),Regression.Policy.class);
        if (!preview.compareAndSet(false,true)) throw new JobStore.Conflict("演示运行中");
        try { return Regression.decide(policy,BatchRunner.demo(12).run(),null); }
        finally { preview.set(false); }
    }

    private void requireQueue() {
        if (!service.enabled()) throw new JobStore.Conflict("请配置 MySQL 和 Redis 或使用 start-queue.ps1");
    }

    @PostMapping(consumes="application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=MonitorStore.Settings.class)))
    Map<String,String> create(HttpServletRequest request) throws IOException {
        requireQueue();
        return Map.of("id",service.create(Input.read(request.getInputStream(),MonitorStore.Settings.class)));
    }

    record Switch(boolean enabled) {}
    @PutMapping(value="/{id}",consumes="application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=MonitorController.Switch.class)))
    void toggle(@PathVariable String id, HttpServletRequest request) throws IOException {
        requireQueue();
        service.store.enable(id,Input.read(request.getInputStream(),Switch.class).enabled(),System.currentTimeMillis());
    }

    @PostMapping(value="/{id}/runs",consumes="application/json")
    Map<String,String> run(@PathVariable String id) {
        requireQueue();
        return Map.of("jobId",service.store.start(id,false,System.currentTimeMillis()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));
    }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("error","计划或题集版本不存在")); }
    @ExceptionHandler(JobStore.Conflict.class)
    ResponseEntity<?> conflict(JobStore.Conflict e) { return ResponseEntity.status(409).body(Map.of("error",e.getMessage())); }
}
