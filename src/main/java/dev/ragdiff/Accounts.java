package dev.ragdiff;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static dev.ragdiff.HistoryStore.*;

@Component
final class Accounts {
    enum Role { ADMIN, EDITOR, VIEWER }
    record User(long id,String username,boolean siteAdmin,long version) {}
    record Project(long id,String name,long workspaceId,String workspace,boolean owner,Role role) {}
    record Member(long userId,String username,Role role,boolean owner) {}
    record Profile(String username,boolean siteAdmin,List<Project> projects) {}
    record Session(String token,long expiresAt,Profile profile) {}
    static final class Denied extends RuntimeException {
        final int code;
        Denied(int code,String message) { super(message); this.code=code; }
    }
    private static final String ISSUER="ragdiff",AUDIENCE="ragdiff-api";
    private final HistoryStore history;
    private final Algorithm signing;
    private final JWTVerifier verifier;
    private final String dummy;
    private static final SecureRandom RANDOM=new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    Accounts(HistoryStore history,BatchQueue queue) { this(history,queue.enabled(),System.getenv()); }

    Accounts(HistoryStore history,boolean queue,Map<String,String> env) {
        this.history=history;
        String mode=env.getOrDefault("RAGDIFF_AUTH","local");
        if ("local".equals(mode)) {
            if (history.enabled() && tx(c->exists(c,"SELECT 1 FROM rd_user LIMIT 1")))
                throw new IllegalStateException("团队数据库需要 RAGDIFF_AUTH=team");
            signing=null; verifier=null; dummy=null;
            return;
        }
        if (!"team".equals(mode) || !queue || !history.enabled())
            throw new IllegalStateException("团队模式需要 RAGDIFF_AUTH=team、MySQL 和 Redis");
        byte[] secret;
        try { secret=Base64.getDecoder().decode(env.getOrDefault("RAGDIFF_JWT_SECRET","")); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("JWT 密钥须为 Base64"); }
        if (secret.length<32) throw new IllegalStateException("JWT 密钥至少需要 32 个随机字节");
        signing=Algorithm.HMAC256(secret);
        verifier=JWT.require(signing).withIssuer(ISSUER).withAudience(AUDIENCE)
                .withClaimPresence("exp").withClaimPresence("sub").withClaimPresence("ver").build();
        dummy=hash(UUID.randomUUID().toString());
        tx(c->{
            if (!exists(c,"SELECT 1 FROM rd_user LIMIT 1")) {
                String password=env.get("RAGDIFF_ADMIN_PASSWORD");
                validatePassword(password);
                execute(c,"INSERT INTO rd_user(id,username,password_hash,site_admin) VALUES(1,'admin',?,1)",hash(password));
                execute(c,"INSERT INTO rd_workspace(id,name,owner_id) VALUES(1,'默认工作空间',1)");
                execute(c,"INSERT INTO rd_project(id,name,workspace_id) VALUES(1,'默认项目',1)");
                execute(c,"INSERT INTO rd_member VALUES(1,1,'ADMIN')");
            }
            return null;
        });
    }

    boolean team() { return signing!=null; }
    private interface Task<T> { T run(Connection c) throws SQLException; }
    private <T> T tx(Task<T> work) {
        try (var c=history.connect()) {
            c.setAutoCommit(false);
            try {
                T result=work.run(c);
                c.commit();
                return result;
            } catch (RuntimeException | SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLIntegrityConstraintViolationException e) {
            throw new Denied(409,"名称或账号已存在，请检查输入");
        } catch (SQLException e) { throw new Unavailable(e); }
    }
    private static boolean exists(Connection c,String sql,Object... values) throws SQLException {
        try (var ps=c.prepareStatement(sql)) {
            bind(ps,values);
            try (var r=ps.executeQuery()) { return r.next(); }
        }
    }
    private static long insert(Connection c,String sql,Object... values) throws SQLException {
        try (var ps=c.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS)) {
            bind(ps,values);
            ps.executeUpdate();
            try (var r=ps.getGeneratedKeys()) { if (!r.next()) throw new SQLException(); return r.getLong(1); }
        }
    }
    static void validatePassword(String value) {
        if (value==null || value.isBlank() || value.length()<12 || value.length()>128)
            throw new Denied(400,"密码需 12–128 个字符");
    }
    private static String name(String value) {
        if (value==null || value.isBlank() || value.length()>80) throw new Denied(400,"名称需 1–80 个字符");
        return value.strip();
    }
    private static String username(String value) {
        if (value==null || !value.matches("[a-zA-Z0-9_.-]{3,48}")) throw new Denied(400,"用户名需 3–48 个字母、数字或 . _ -");
        return value.toLowerCase(Locale.ROOT);
    }
    private static byte[] derive(String value,byte[] salt) {
        var spec=new PBEKeySpec(value.toCharArray(),salt,600000,256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        finally { spec.clearPassword(); }
    }
    static String hash(String value) {
        byte[] salt=new byte[16];
        RANDOM.nextBytes(salt);
        var enc=Base64.getEncoder();
        return "pbkdf2-v1:"+enc.encodeToString(salt)+":"+enc.encodeToString(derive(value,salt));
    }
    static boolean matches(String password,String stored) {
        if (password==null || password.length()>128) return false;
        var parts=stored.split(":");
        var dec=Base64.getDecoder();
        return parts.length==3 && parts[0].equals("pbkdf2-v1") &&
                MessageDigest.isEqual(dec.decode(parts[2]),derive(password,dec.decode(parts[1])));
    }

    private record Credentials(User user,String hash) {}
    private static User user(ResultSet rs) throws SQLException {
        return new User(rs.getLong("id"),rs.getString("username"),rs.getBoolean("site_admin"),rs.getLong("token_version"));
    }
    private Credentials credentials(String login) {
        return tx(c->{
            try (var ps=c.prepareStatement("SELECT * FROM rd_user WHERE username=?")) {
                bind(ps,login);
                try (var rs=ps.executeQuery()) {
                    return rs.next() ? new Credentials(user(rs),rs.getString("password_hash")) : new Credentials(null,dummy);
                }
            }
        });
    }

    Session login(String login,String password) {
        var auth=credentials(username(login));
        if (!matches(password,auth.hash) || auth.user==null) throw new Denied(401,"用户名或密码错误");
        var now=Instant.now();
        var expires=now.plusSeconds(3600);
        var token=JWT.create().withIssuer(ISSUER).withAudience(AUDIENCE).withSubject(""+auth.user.id)
                .withIssuedAt(now).withExpiresAt(expires).withJWTId(UUID.randomUUID().toString())
                .withClaim("ver",auth.user.version).sign(signing);
        return new Session(token,expires.getEpochSecond()*1000,profile(auth.user));
    }

    User verify(String authorization) {
        var failure=new Denied(401,"请重新登录");
        if (authorization==null || authorization.length()>4096 || !authorization.startsWith("Bearer ")) throw failure;
        try {
            var jwt=verifier.verify(authorization.substring(7));
            long id=Long.parseLong(jwt.getSubject());
            Long version=jwt.getClaim("ver").asLong();
            if (version==null) throw failure;
            return tx(c->{
                try (var ps=c.prepareStatement("SELECT * FROM rd_user WHERE id=? AND token_version=?")) {
                    bind(ps,id,version);
                    try (var rs=ps.executeQuery()) {
                        if (!rs.next()) throw failure;
                        return user(rs);
                    }
                }
            });
        } catch (JWTVerificationException | IllegalArgumentException e) { throw failure; }
    }

    void logout(User user) {
        tx(c->execute(c,"UPDATE rd_user SET token_version=token_version+1 WHERE id=? AND token_version=?",user.id,user.version));
    }
    void password(User user,String current,String replacement) {
        validatePassword(replacement);
        if (!matches(current,credentials(user.username).hash)) throw new Denied(403,"当前密码不正确");
        String hash=hash(replacement);
        if (tx(c->execute(c,"UPDATE rd_user SET password_hash=?,token_version=token_version+1 WHERE id=? AND token_version=?",
                hash,user.id,user.version))!=1) throw new Denied(401,"登录状态已变化");
    }

    Profile profile(User user) {
        return tx(c->{
            var result=new ArrayList<Project>();
            try (var ps=c.prepareStatement("""
                    SELECT p.id,p.name,w.id,w.name,w.owner_id,m.role_name FROM rd_member m
                    JOIN rd_project p ON p.id=m.project_id JOIN rd_workspace w ON w.id=p.workspace_id
                    WHERE m.user_id=? ORDER BY w.id,p.id
                    """)) {
                bind(ps,user.id);
                try (var rs=ps.executeQuery()) {
                    while (rs.next()) result.add(new Project(rs.getLong(1),rs.getString(2),rs.getLong(3),
                            rs.getString(4),rs.getLong(5)==user.id,Role.valueOf(rs.getString(6))));
                }
            }
            return new Profile(user.username,user.siteAdmin,result);
        });
    }

    Role role(User user,long project) {
        return tx(c->{
            try (var ps=c.prepareStatement("SELECT role_name FROM rd_member WHERE project_id=? AND user_id=?")) {
                bind(ps,project,user.id);
                try (var rs=ps.executeQuery()) {
                    if (!rs.next()) throw new Denied(403,"没有该项目的权限");
                    return Role.valueOf(rs.getString(1));
                }
            }
        });
    }

    long create(User user,Long workspace,String title) {
        return tx(c->{
            long target;
            if (workspace==null) {
                if (!user.siteAdmin) throw new Denied(403,"仅站点管理员能创建工作空间");
                target=insert(c,"INSERT INTO rd_workspace(name,owner_id) VALUES(?,?)",name(title),user.id);
            } else {
                if (!exists(c,"SELECT 1 FROM rd_workspace WHERE id=? AND owner_id=?",workspace,user.id))
                    throw new Denied(403,"只有工作空间所有者可新建项目");
                target=workspace;
            }
            long id=insert(c,"INSERT INTO rd_project(workspace_id,name) VALUES(?,?)",target,workspace==null?"默认项目":name(title));
            execute(c,"INSERT INTO rd_member VALUES(?,?,'ADMIN')",id,user.id);
            return id;
        });
    }

    List<Member> members() {
        return tx(c->{
            var members=new ArrayList<Member>();
            try (var ps=c.prepareStatement("""
                    SELECT u.id,u.username,m.role_name,w.owner_id FROM rd_member m JOIN rd_user u ON u.id=m.user_id
                    JOIN rd_project p ON p.id=m.project_id JOIN rd_workspace w ON w.id=p.workspace_id
                    WHERE m.project_id=? ORDER BY u.id
                    """)) {
                bind(ps,ProjectScope.id());
                try (var rs=ps.executeQuery()) {
                    while (rs.next()) members.add(new Member(rs.getLong(1),rs.getString(2),
                            Role.valueOf(rs.getString(3)),rs.getLong(4)==rs.getLong(1)));
                }
            }
            return members;
        });
    }

    void grant(User actor,String account,String initialPassword,Role role) {
        String login=username(account);
        if (role==null) throw new Denied(400,"请选择角色");
        if (initialPassword!=null) validatePassword(initialPassword);
        String hash=initialPassword==null ? null : hash(initialPassword);
        tx(c->{
            long project=ProjectScope.id();
            if (hash!=null) insert(c,"INSERT INTO rd_user(username,password_hash) VALUES(?,?)",login,hash);
            try (var ps=c.prepareStatement("SELECT id FROM rd_user WHERE username=?")) {
                bind(ps,login);
                try (var rs=ps.executeQuery()) {
                    if (!rs.next()) throw new Denied(404,"账号不存在");
                    long id=rs.getLong(1);
                    protect(c,actor,project,id);
                    execute(c,"INSERT INTO rd_member VALUES(?,?,?) ON DUPLICATE KEY UPDATE role_name=?",project,id,role.name(),role.name());
                }
            }
            return null;
        });
    }
    void remove(User actor,long member) {
        tx(c->{
            long project=ProjectScope.id();
            protect(c,actor,project,member);
            return execute(c,"DELETE FROM rd_member WHERE project_id=? AND user_id=?",project,member);
        });
    }
    private static void protect(Connection c,User actor,long project,long member) throws SQLException {
        if (actor.id==member || exists(c,"SELECT 1 FROM rd_workspace w JOIN rd_project p ON p.workspace_id=w.id WHERE p.id=? AND w.owner_id=?",project,member))
            throw new Denied(403,"不能修改自己或工作空间所有者的权限");
        if (!exists(c,"SELECT 1 FROM rd_member WHERE project_id=? AND user_id=? AND role_name='ADMIN' FOR UPDATE",project,actor.id))
            throw new Denied(403,"需要项目管理员权限");
    }
}
