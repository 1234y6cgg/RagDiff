package dev.ragdiff;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/auth")
final class AccountController {
    private final Accounts accounts;
    AccountController(Accounts accounts) { this.accounts=accounts; }

    record Login(@Schema(example="admin") String username,@Schema(format="password") String password) {}
    record Change(String current,String replacement) {}
    record Title(String name) {}
    record Grant(String username,@Schema(description="仅创建新账号时填写，添加已有账号时省略") String initialPassword,
                 Accounts.Role role) {}
    private record Limit(long until,int count) {}
    private final Map<String,Limit> limits=new HashMap<>();

    private synchronized void limit(String ip) {
        long now=System.currentTimeMillis();
        limits.values().removeIf(v->v.until<=now);
        var previous=limits.getOrDefault(ip,new Limit(now+60000,0));
        if (previous.count>=15 || limits.size()>=4096)
            throw new Accounts.Denied(429,"登录请求过多，请稍后再试");
        limits.put(ip,new Limit(previous.until,previous.count+1));
    }

    @GetMapping("/status")
    @Operation(summary="读取运行模式和服务版本")
    Map<String,Object> status() { return Map.of("team",accounts.team(),"version","1.0.0"); }

    @PostMapping("/login")
    @Operation(summary="登录并获取一小时有效的 JWT 与项目列表")
    Accounts.Session login(@RequestBody Login form,HttpServletRequest req) {
        limit(req.getRemoteAddr());
        return accounts.login(form.username,form.password);
    }

    @GetMapping("/me")
    @Operation(summary="查看可访问的项目与角色")
    Accounts.Profile me(@RequestAttribute Accounts.User identity) { return accounts.profile(identity); }

    @PostMapping("/logout")
    @Operation(summary="注销当前账号的全部登录会话")
    void logout(@RequestAttribute Accounts.User identity) { accounts.logout(identity); }

    @PutMapping("/password")
    @Operation(summary="更换密码并注销全部会话")
    void password(@RequestAttribute Accounts.User identity,@RequestBody Change form) {
        accounts.password(identity,form.current,form.replacement);
    }

    @PostMapping("/workspaces")
    @Operation(summary="站点管理员创建工作空间与首个项目")
    Map<String,Long> workspace(@RequestAttribute Accounts.User identity,@RequestBody Title form) {
        return Map.of("projectId",accounts.create(identity,null,form.name));
    }

    @PostMapping("/workspaces/{workspace}/projects")
    @Operation(summary="工作空间所有者创建项目")
    Map<String,Long> create(@RequestAttribute Accounts.User identity,@PathVariable long workspace,@RequestBody Title form) {
        return Map.of("projectId",accounts.create(identity,workspace,form.name));
    }

    @GetMapping("/members")
    @Operation(summary="项目管理员查看成员")
    List<Accounts.Member> members() { return accounts.members(); }

    @PutMapping("/members")
    @Operation(summary="创建账号、授予项目权限或更新角色")
    void grant(@RequestAttribute Accounts.User identity,@RequestBody Grant form) {
        accounts.grant(identity,form.username,form.initialPassword,form.role);
    }

    @DeleteMapping("/members/{member}")
    @Operation(summary="撤销指定成员在当前项目的权限")
    void remove(@RequestAttribute Accounts.User identity,@PathVariable long member) {
        accounts.remove(identity,member);
    }

    @ExceptionHandler(Accounts.Denied.class)
    ResponseEntity<?> denied(Accounts.Denied e) { return ResponseEntity.status(e.code).body(Map.of("error",e.getMessage())); }
}
