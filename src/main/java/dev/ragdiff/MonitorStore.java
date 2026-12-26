package dev.ragdiff;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import static dev.ragdiff.HistoryStore.*;

final class MonitorStore {
    record Settings(String name, String mode, String datasetId, Integer version, Dataset.Difficulty difficulty,
                    Integer k, int intervalMinutes, boolean webhook, Regression.Policy policy) {
        long next(long now) { return now + intervalMinutes * 60000L; }
    }
    record Schedule(String id, Settings settings, String title, int total, boolean enabled, long nextMs,
                    String activeId, String goodId, String lastStatus) {}
    record Run(String jobId, String monitorId, String previousId, long startedMs, boolean automatic,
               Long finishedMs, String phase, Regression.Decision decision, String eventType, String delivery, int attempts) {}
    record Pending(String jobId, String monitorId, String previousId, String phase, Settings settings,long projectId) {}
    record Event(String eventId, String monitorId, String type, long finishedMs, Regression.Decision decision) {}

    private final HistoryStore db;
    MonitorStore(HistoryStore db) { this.db=db; }

    @FunctionalInterface private interface Action<T> { T run(Connection c) throws SQLException, IOException; }
    private <T> T transaction(Action<T> action) {
        try (var c=db.connect()) {
            c.setAutoCommit(false);
            try {
                T result=action.run(c);
                c.commit();
                return result;
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException | IOException ex) { throw new Unavailable(ex); }
    }

    @FunctionalInterface private interface Row<T> { T read(ResultSet rs) throws SQLException, IOException; }
    private <T> List<T> select(String sql, Row<T> reader, Object... values) {
        return transaction(c -> {
            try (var ps=c.prepareStatement(sql)) {
                bind(ps,values);
                var items=new ArrayList<T>();
                try (var rs=ps.executeQuery()) { while (rs.next()) items.add(reader.read(rs)); }
                return items;
            }
        });
    }

    String create(Settings spec, BatchPlan plan, String hash, long now) {
        String id=UUID.randomUUID().toString();
        transaction(c->execute(c,"""
                INSERT INTO rd_monitor(id,created_ms,settings,title,mode,config_hash,total,plan_data,enabled,next_ms,project_id)
                VALUES(?,?,?,?,?,?,?,?,false,?,?)
                """,id,now,Input.JSON.writeValueAsString(spec),plan.name(),spec.mode,hash,
                plan.cases().size()*2,Input.JSON.writeValueAsBytes(plan),spec.next(now),ProjectScope.id()));
        return id;
    }

    private static Settings settings(ResultSet rs) throws SQLException, IOException {
        return Input.JSON.readValue(rs.getString("settings"),Settings.class);
    }
    private static Schedule schedule(ResultSet rs) throws SQLException, IOException {
        return new Schedule(rs.getString("id"),settings(rs),rs.getString("title"),rs.getInt("total")/2,
                rs.getBoolean("enabled"),rs.getLong("next_ms"),rs.getString("active_id"),
                rs.getString("good_id"),rs.getString("last_status"));
    }

    List<Schedule> schedules() {
        return select("SELECT id,settings,title,total,enabled,next_ms,active_id,good_id,last_status FROM rd_monitor WHERE project_id=? ORDER BY created_ms DESC",
                MonitorStore::schedule,ProjectScope.id());
    }

    private Schedule lock(Connection c,String id) throws SQLException, IOException {
        try (var ps=c.prepareStatement("""
                SELECT id,settings,title,total,enabled,next_ms,active_id,good_id,last_status
                FROM rd_monitor WHERE id=? AND project_id=? FOR UPDATE
                """)) {
            bind(ps,id,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                if (!rs.next()) throw new NoSuchElementException();
                return schedule(rs);
            }
        }
    }

    void enable(String id,boolean enabled,long now) {
        transaction(c->{
            var s=lock(c,id);
            if (s.enabled!=enabled)
                execute(c,"UPDATE rd_monitor SET enabled=?,next_ms=? WHERE id=?",enabled,s.settings.next(now),id);
            return null;
        });
    }

    void enqueueDue(long now) {
        record Due(String id,long project) {}
        var due=select("SELECT id,project_id FROM rd_monitor WHERE enabled AND active_id IS NULL AND next_ms<=? ORDER BY next_ms LIMIT 50",
                rs->new Due(rs.getString(1),rs.getLong(2)),now);
        for (var task:due) {
            try (var scope=new ProjectScope(task.project)) { start(task.id,true,now); }
        }
    }

    List<String> due(long now) {
        return select("SELECT id FROM rd_monitor WHERE project_id=? AND enabled AND active_id IS NULL AND next_ms<=? ORDER BY next_ms LIMIT 50",
                rs->rs.getString(1),ProjectScope.id(),now);
    }

    // Commit the schedule cursor, run and durable queue record together. BatchQueue repairs Redis from rd_job.
    String start(String id,boolean automatic,long now) {
        return transaction(c->{
            var s=lock(c,id);
            if (automatic && (!s.enabled || s.nextMs>now)) return null;
            if (s.activeId!=null) {
                if (automatic) return null;
                throw new JobStore.Conflict("此计划已有批次在执行");
            }
            String job=UUID.randomUUID().toString();
            execute(c,"""
                    INSERT INTO rd_job(id,config_hash,mode,title,total,plan_data,project_id)
                    SELECT ?,config_hash,mode,title,total,plan_data,project_id FROM rd_monitor WHERE id=?
                    """,job,id);
            execute(c,"INSERT INTO rd_monitor_run(job_id,monitor_id,previous_id,started_ms,automatic) VALUES(?,?,?,?,?)",
                    job,id,s.goodId,now,automatic);
            execute(c,"UPDATE rd_monitor SET active_id=?,next_ms=? WHERE id=?",job,
                    automatic || s.nextMs<=now ? s.settings.next(now) : s.nextMs,id);
            return job;
        });
    }

    List<Pending> completed() {
        return select("""
                SELECT r.job_id,r.monitor_id,r.previous_id,j.phase,m.settings,m.project_id
                FROM rd_monitor m JOIN rd_monitor_run r ON r.job_id=m.active_id JOIN rd_job j ON j.id=r.job_id
                WHERE j.phase IN ('DONE','FAILED','CANCELLED')
                """,rs->new Pending(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),settings(rs),rs.getLong("project_id")));
    }

    void finish(Pending pending, Regression.Decision decision,long now) {
        transaction(c->{
            var s=lock(c,pending.monitorId);
            if (!pending.jobId.equals(s.activeId)) return null;
            boolean pass="PASS".equals(decision.status());
            boolean recovery=pass && s.lastStatus!=null && !"PASS".equals(s.lastStatus);
            String type=pass ? (recovery ? "RECOVERED" : null) : decision.status();
            String delivery=s.settings.webhook && type!=null ? "PENDING" : "NONE";
            execute(c,"""
                    UPDATE rd_monitor_run SET finished_ms=?,decision=?,event_type=?,delivery=?,retry_ms=?
                    WHERE job_id=?
                    """,now,Input.JSON.writeValueAsString(decision),type,delivery,now,pending.jobId);
            execute(c,"UPDATE rd_monitor SET active_id=NULL,good_id=?,last_status=? WHERE id=?",
                    pass ? pending.jobId : s.goodId,decision.status(),s.id);
            return null;
        });
    }

    List<Run> recent() {
        return select("""
                SELECT r.*,j.phase FROM rd_monitor_run r JOIN rd_job j ON j.id=r.job_id
                WHERE j.project_id=? ORDER BY started_ms DESC LIMIT 50
                """,rs->new Run(rs.getString("job_id"),rs.getString("monitor_id"),rs.getString("previous_id"),
                rs.getLong("started_ms"),rs.getBoolean("automatic"),rs.getObject("finished_ms",Long.class),
                rs.getString("phase"),rs.getString("decision")==null ? null :
                Input.JSON.readValue(rs.getString("decision"),Regression.Decision.class),
                rs.getString("event_type"),rs.getString("delivery"),rs.getInt("attempts")),ProjectScope.id());
    }

    record Delivery(Event event,int attempt) {}
    Delivery claim(long now) {
        return transaction(c->{
            execute(c,"UPDATE rd_monitor_run SET delivery='FAILED' WHERE delivery='PENDING' AND attempts>=3 AND retry_ms<=?",now);
            try (var ps=c.prepareStatement("""
                    SELECT * FROM rd_monitor_run WHERE delivery='PENDING' AND retry_ms<=? AND attempts<3
                    ORDER BY retry_ms LIMIT 1 FOR UPDATE SKIP LOCKED
                    """)) {
                bind(ps,now);
                try (var rs=ps.executeQuery()) {
                    if (!rs.next()) return null;
                    var event=new Event(rs.getString("job_id"),rs.getString("monitor_id"),rs.getString("event_type"),
                            rs.getLong("finished_ms"),Input.JSON.readValue(rs.getString("decision"),Regression.Decision.class));
                    int attempt=rs.getInt("attempts")+1;
                    execute(c,"UPDATE rd_monitor_run SET attempts=?,retry_ms=? WHERE job_id=?",attempt,now+30000,event.eventId);
                    return new Delivery(event,attempt);
                }
            }
        });
    }

    void delivered(Delivery work,boolean success,long now) {
        transaction(c->execute(c,"""
                UPDATE rd_monitor_run SET delivery=?,retry_ms=? WHERE job_id=? AND delivery='PENDING' AND attempts=?
                """,success ? "SENT" : work.attempt>=3 ? "FAILED" : "PENDING",
                now+(work.attempt==1 ? 10000 : 60000),work.event.eventId,work.attempt));
    }
}
