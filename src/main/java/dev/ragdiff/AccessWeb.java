package dev.ragdiff;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.Map;

/** Check the resolved controller, so path spelling never determines an authorization exception. */
@Configuration
class AccessWeb implements WebMvcConfigurer,HandlerInterceptor {
    private final Accounts accounts;
    AccessWeb(Accounts accounts) { this.accounts=accounts; }
    public void addInterceptors(InterceptorRegistry registry) { registry.addInterceptor(this); }

    static boolean business(HandlerMethod h) { return h.getBeanType().getPackageName().equals("dev.ragdiff"); }
    static boolean account(HandlerMethod h) { return h.getBeanType()==AccountController.class; }
    static boolean open(HandlerMethod h) {
        return account(h) && (h.getMethod().getName().equals("login") || h.getMethod().getName().equals("status"));
    }
    static boolean project(HandlerMethod h) {
        return !account(h) || switch(h.getMethod().getName()) {
            case "members","grant","remove" -> true;
            default -> false;
        };
    }

    public boolean preHandle(HttpServletRequest req,HttpServletResponse res,Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod h) || !business(h)) return true;
        res.setHeader("Cache-Control","no-store");
        try {
            if (!accounts.team()) {
                String ip=req.getRemoteAddr();
                if (!"127.0.0.1".equals(ip) && !"::1".equals(ip) && !"0:0:0:0:0:0:0:1".equals(ip))
                    throw new Accounts.Denied(403,"单人模式仅限本机访问");
                if (account(h) && !h.getMethod().getName().equals("status"))
                    throw new Accounts.Denied(403,"请启用团队模式");
                return true;
            }
            if (open(h)) return true;
            var user=accounts.verify(req.getHeader("Authorization"));
            req.setAttribute("identity",user);
            if (!project(h)) return true;
            long project;
            try { project=Long.parseLong(req.getHeader("X-Project-Id")); }
            catch (NumberFormatException e) { throw new Accounts.Denied(400,"需要项目编号 X-Project-Id"); }
            var role=accounts.role(user,project);
            if (account(h) && role!=Accounts.Role.ADMIN) throw new Accounts.Denied(403,"仅管理员可管理成员");
            boolean read=req.getMethod().equals("GET") || req.getMethod().equals("HEAD")
                    || h.getBeanType()==EvaluationController.class && !"true".equals(req.getParameter("save"));
            if (!read && role==Accounts.Role.VIEWER) throw new Accounts.Denied(403,"当前项目为只读权限");
            req.setAttribute("projectScope",new ProjectScope(project));
            return true;
        } catch (Accounts.Denied e) {
            res.setStatus(e.code);
            res.setContentType("application/json;charset=UTF-8");
            Input.JSON.writeValue(res.getOutputStream(),Map.of("error",e.getMessage()));
            return false;
        }
    }

    public void afterCompletion(HttpServletRequest req,HttpServletResponse res,Object handler,Exception ex) {
        if (req.getAttribute("projectScope") instanceof ProjectScope scope) scope.close();
    }
}
