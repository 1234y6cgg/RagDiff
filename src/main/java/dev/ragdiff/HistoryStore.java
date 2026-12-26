package dev.ragdiff;

import com.fasterxml.jackson.core.type.TypeReference;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

@Component
public final class HistoryStore implements AutoCloseable {
    record Entry(String id, long savedMs, String title, String note, boolean archived, String mode,
                 String baseline, String candidate, int k, int total, int paired, int code, long elapsedMs,
                 String suite, Map<String, HistoryAnalysis.Score> scores) {}
    record Page(List<Entry> items, int total) {}
    record Point(String id, long savedMs, String title, String baseline, String candidate,
                 double baselineScore, double candidateScore, int count) {}
    record Edit(String title, String note, Boolean archived) {}
    static final class Unavailable extends RuntimeException {
        Unavailable(Throwable cause) { super("MySQL 历史库不可用，请检查连接和账号权限", cause); }
    }

    private final HikariDataSource db;

    public HistoryStore() { this(System.getenv()); }

    HistoryStore(Map<String,String> env) {
        String url = env.getOrDefault("RAGDIFF_DB_URL", "").strip();
        if (url.isEmpty()) { db = null; return; }
        if (!url.startsWith("jdbc:mysql://") || env.getOrDefault("RAGDIFF_DB_PASSWORD","").isBlank()) {
            throw new IllegalArgumentException("请检查 RAGDIFF_DB_URL 和 RAGDIFF_DB_PASSWORD");
        }
        var cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername(env.getOrDefault("RAGDIFF_DB_USER","ragdiff"));
        cfg.setPassword(env.get("RAGDIFF_DB_PASSWORD"));
        cfg.setMaximumPoolSize(5);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(6000);
        cfg.addDataSourceProperty("connectTimeout", "5000");
        cfg.addDataSourceProperty("socketTimeout", "20000");
        cfg.addDataSourceProperty("allowLoadLocalInfile", "false");
        try {
            db = new HikariDataSource(cfg);
        } catch (RuntimeException e) { throw new Unavailable(e); }
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            String ddl = new ClassPathResource("history.sql").getContentAsString(StandardCharsets.UTF_8);
            for (String sql : ddl.split(";")) if (!sql.isBlank()) st.execute(sql);
            // Existing v0.9 rows belong to the bootstrap project. MySQL DDL commits implicitly.
            for (String table : List.of("rd_dataset","rd_experiment","rd_job","rd_monitor")) {
                try (var columns=st.executeQuery("SHOW COLUMNS FROM "+table+" LIKE 'project_id'")) {
                    if (columns.next()) continue;
                }
                try {
                    st.execute("ALTER TABLE "+table+" ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1, ADD INDEX rd_project_scope(project_id)");
                } catch (SQLException e) {
                    if (e.getErrorCode()!=1060) throw e;
                }
            }
        } catch (SQLException | IOException e) {
            db.close();
            throw new Unavailable(e);
        }
    }

    boolean enabled() { return db != null; }
    public void close() { if (db != null) db.close(); }

    String catalog() {
        if (!enabled()) return "";
        try (var c=connect()) { return c.getCatalog(); }
        catch (SQLException e) { throw new Unavailable(e); }
    }

    Connection connect() throws SQLException {
        if (!enabled()) throw new Unavailable(null);
        return db.getConnection();
    }

    String record(String mode, Experiment experiment, Evaluator.Report report) {
        if (!enabled()) return null;
        String id = UUID.randomUUID().toString();
        int n = report.rows().size();
        int code = report.judge() != null && report.judge().errors() > 0 ? 3 : report.passed() ? 0 : 2;
        save(new BatchRunner.Result(id, mode, experiment.name(), n, n, 0, 0, 0, 0, 0, List.of(),
                experiment, report, report.passed(), code), null);
        return id;
    }

    void save(BatchRunner.Result value, BatchPlan plan) {
        save(value, plan, null);
    }

    void save(BatchRunner.Result value, BatchPlan plan, String owner) {
        if (!enabled()) return;
        try {
            String suite = HistoryAnalysis.suite(value, plan);
            var scores = HistoryAnalysis.scores(value, suite);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (var zip = new GZIPOutputStream(buffer)) { Input.JSON.writeValue(zip, value); }
            var e = value.experiment();
            String a = e != null ? e.baseline() : plan.baseline();
            String b = e != null ? e.candidate() : plan.candidate();
            int k = e != null ? e.k() : plan.k();
            try (var c = connect()) {
                c.setAutoCommit(false);
                try {
                    long savedMs = System.currentTimeMillis();
                    if (owner != null) JobStore.complete(c, value.id(), owner, value.exitCode());
                    execute(c, """
                        INSERT INTO rd_experiment
                        (id,saved_ms,title,mode,baseline,candidate,top_k,total,paired,code,elapsed_ms,suite,score_json,project_id)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """, value.id(), savedMs, value.name(), value.mode(), a,b,k,
                            value.total(), value.paired(), value.exitCode(), value.elapsedMs(), suite,
                            Input.JSON.writeValueAsString(scores),ProjectScope.id());
                    try (var ps = c.prepareStatement("""
                            INSERT INTO rd_metric(experiment_id,metric,cohort,baseline,candidate,n) VALUES(?,?,?,?,?,?)
                            """)) {
                        for (var item : scores.entrySet()) {
                            var score = item.getValue();
                            bind(ps, value.id(), item.getKey(), score.cohort(), score.baseline(), score.candidate(), score.count());
                            ps.addBatch();
                        }
                        if (!scores.isEmpty()) ps.executeBatch();
                    }
                    UsageStore.record(c,value,savedMs);
                    execute(c, "INSERT INTO rd_snapshot(experiment_id,payload) VALUES(?,?)", value.id(), buffer.toByteArray());
                    c.commit();
                } catch (SQLException | RuntimeException ex) {
                    c.rollback();
                    throw ex;
                }
            }
        } catch (SQLException | IOException ex) { throw new Unavailable(ex); }
    }

    static void bind(PreparedStatement statement, Object... params) throws SQLException {
        for (int i=0; i<params.length; i++) statement.setObject(i+1,params[i]);
    }

    static int execute(Connection c, String sql, Object... params) throws SQLException {
        try (var ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }

    Page search(String q, boolean archived, String status, String mode, int page, int size) {
        if (page < 1 || page > 1000000 || size < 1 || size > 100 || q.length()>180) {
            throw new IllegalArgumentException("分页或搜索参数超出范围");
        }
        String conditions = """
                FROM rd_experiment WHERE project_id=? AND archived=?
                AND LOCATE(?,CONCAT_WS(' ',title,note,baseline,candidate,id))>0
                AND (?='' OR mode=?)
                """ + switch (status) {
            case "passed" -> " AND code=0";
            case "failed" -> " AND code=2";
            case "error" -> " AND code>=3";
            case "" -> "";
            default -> throw new IllegalArgumentException("未知状态");
        };
        try (var c = connect();
             var count = c.prepareStatement("SELECT COUNT(*) " + conditions);
             var ps = c.prepareStatement("SELECT * " + conditions + " ORDER BY seq DESC LIMIT ? OFFSET ?")) {
            c.setAutoCommit(false);
            bind(count,ProjectScope.id(), archived, q, mode, mode);
            int total;
            try (var rs=count.executeQuery()) { rs.next(); total=rs.getInt(1); }
            bind(ps,ProjectScope.id(), archived,q,mode,mode,size,(page-1)*size);
            var rows = new ArrayList<Entry>();
            try (var rs=ps.executeQuery()) { while (rs.next()) rows.add(entry(rs)); }
            c.commit();
            return new Page(rows,total);
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    private Entry entry(ResultSet rs) throws SQLException, IOException {
        return new Entry(rs.getString("id"), rs.getLong("saved_ms"), rs.getString("title"), rs.getString("note"),
                rs.getBoolean("archived"), rs.getString("mode"), rs.getString("baseline"), rs.getString("candidate"),
                rs.getInt("top_k"), rs.getInt("total"), rs.getInt("paired"), rs.getInt("code"), rs.getLong("elapsed_ms"),
                rs.getString("suite"), Input.JSON.readValue(rs.getString("score_json"), new TypeReference<>() {}));
    }

    Entry get(String id) {
        try (var c=connect(); var ps=c.prepareStatement("SELECT * FROM rd_experiment WHERE id=? AND project_id=?")) {
            bind(ps,id,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                if (!rs.next()) throw new NoSuchElementException();
                return entry(rs);
            }
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    BatchRunner.Result result(String id) {
        try (var c=connect(); var ps=c.prepareStatement("SELECT payload FROM rd_snapshot s JOIN rd_experiment e ON e.id=s.experiment_id WHERE e.id=? AND e.project_id=?")) {
            bind(ps,id,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                if (!rs.next()) throw new NoSuchElementException();
                try (var zip=new GZIPInputStream(rs.getBinaryStream(1))) {
                    return Input.JSON.readValue(zip,BatchRunner.Result.class);
                }
            }
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    QualityReport.Output insight(String id) {
        if (!enabled()) return null;
        try (var c=connect(); var ps=c.prepareStatement("SELECT payload FROM rd_quality_report s JOIN rd_experiment e ON e.id=s.experiment_id WHERE e.id=? AND e.project_id=?")) {
            bind(ps,id,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                return rs.next() ? Input.JSON.readValue(rs.getString(1),QualityReport.Output.class) : null;
            }
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    void saveInsight(String id,QualityReport.Output output) {
        if (!enabled()) return;
        try (var c=connect()) {
            String json=Input.JSON.writeValueAsString(output);
            execute(c,"""
                    INSERT INTO rd_quality_report(experiment_id,payload)
                    SELECT id,? FROM rd_experiment WHERE id=? AND project_id=? ON DUPLICATE KEY UPDATE payload=?
                    """,json,id,ProjectScope.id(),json);
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    Entry edit(String id, Edit edit) {
        if (edit.title()!=null && (edit.title().isBlank() || edit.title().length()>180)
                || edit.note()!=null && edit.note().length()>1000) throw new IllegalArgumentException("请检查名称和备注长度");
        try (var c=connect()) {
            execute(c,"UPDATE rd_experiment SET title=COALESCE(?,title),note=COALESCE(?,note),archived=COALESCE(?,archived) WHERE id=? AND project_id=?",
                    edit.title()==null ? null : edit.title().strip(),edit.note(),edit.archived(),id,ProjectScope.id());
        } catch (SQLException e) { throw new Unavailable(e); }
        return get(id);
    }

    List<Point> trend(String id, String key, int limit) {
        if (limit<1 || limit>200) throw new IllegalArgumentException("趋势条数应为 1 到 200");
        var anchor = get(id);
        var score = anchor.scores().get(key);
        if (score==null) return List.of();
        try (var c=connect(); var ps=c.prepareStatement("""
            SELECT e.id,e.saved_ms,e.title,e.baseline,e.candidate,m.baseline,m.candidate,m.n
            FROM rd_metric m JOIN rd_experiment e ON e.id=m.experiment_id
            WHERE e.project_id=? AND m.metric=? AND m.cohort=? AND e.archived=0 AND e.code IN (0,2)
            ORDER BY e.seq DESC LIMIT ?
            """)) {
            bind(ps,ProjectScope.id(),key,score.cohort(),limit);
            var items=new ArrayList<Point>();
            try(var rs=ps.executeQuery()) {
                while(rs.next()) items.add(new Point(rs.getString(1),rs.getLong(2),rs.getString(3),rs.getString(4),
                        rs.getString(5),rs.getDouble(6),rs.getDouble(7),rs.getInt(8)));
            }
            Collections.reverse(items);
            return items;
        } catch (SQLException e) { throw new Unavailable(e); }
    }
}
