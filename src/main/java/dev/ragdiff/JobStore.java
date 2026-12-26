package dev.ragdiff;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.Callable;
import static dev.ragdiff.HistoryStore.*;

/** MySQL owns jobs. Redis may deliver a job ID zero, one or multiple times. */
final class JobStore {
    record Ticket(String id, long seq) {}
    record Spec(String id, String mode, BatchPlan plan, String config,long projectId) {}
    record Status(String id, String parentId, String name, String mode, String phase,
                  int total, int completed, int failures, int attempts, int judgeTotal, int judgeCompleted,
                  int judgeFailures, long elapsedMs, int reused, Integer code) {
        boolean retryable() {
            return "FAILED".equals(phase) || "CANCELLED".equals(phase) || code != null && code >= 3;
        }
    }

    static final class Conflict extends RuntimeException {
        Conflict(String message) { super(message); }
    }

    private final HistoryStore history;
    JobStore(HistoryStore history) { this.history = history; }

    @FunctionalInterface
    private interface Work<T> { T run(Connection c) throws SQLException, IOException; }

    private <T> T transaction(Work<T> work) {
        try (Connection c = history.connect()) {
            c.setAutoCommit(false);
            try {
                T value = work.run(c);
                c.commit();
                return value;
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException | IOException e) { throw new Unavailable(e); }
    }

    private static String requestKey(String token) {
        if (token==null || ProjectScope.id()==1) return token;
        try {
            var bytes=(ProjectScope.id()+":"+token).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return "#"+HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new AssertionError(ex); }
    }

    Ticket submit(BatchRunner runner, String key, String config, String parent) {
        if (key != null && !key.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new IllegalArgumentException("Idempotency-Key 需要 1–128 个字母、数字或 . _ : -");
        return transaction(c -> {
            var plan = runner.plan();
            String scopedKey=requestKey(key);
            byte[] bytes = Input.JSON.writeValueAsBytes(plan);
            execute(c, """
                    INSERT INTO rd_job(id,parent_id,request_key,config_hash,mode,title,total,plan_data,project_id)
                    VALUES(?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE seq=seq
                    """,runner.id,parent,scopedKey,config,runner.mode(),plan.name(),plan.cases().size()*2,bytes,ProjectScope.id());
            try (var ps = c.prepareStatement("""
                    SELECT id,seq,mode,plan_data,config_hash FROM rd_job
                    WHERE (id=? OR request_key=? OR parent_id=?) AND project_id=? FOR UPDATE
                    """)) {
                bind(ps,runner.id,scopedKey,parent,ProjectScope.id());
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) throw new SQLException("Missing job");
                    if (!runner.mode().equals(rs.getString("mode")) || !config.equals(rs.getString("config_hash"))
                            || !Arrays.equals(bytes,rs.getBytes("plan_data")))
                        throw new Conflict("该幂等键已用于其他评测配置");
                    var ticket = new Ticket(rs.getString("id"),rs.getLong("seq"));
                    if (parent != null && runner.id.equals(ticket.id())) {
                        execute(c, """
                                INSERT INTO rd_step(job_id,slot,is_judge,failed,reused,attempts,payload)
                                SELECT ?,slot,is_judge,0,1,0,payload FROM rd_step WHERE job_id=? AND failed=0
                                """,runner.id,parent);
                    }
                    return ticket;
                }
            }
        });
    }

    Spec spec(String id) { return spec(id,false); }
    Spec workerSpec(String id) { return spec(id,true); }
    private Spec spec(String id,boolean worker) {
        return transaction(c -> {
            try (var ps = c.prepareStatement("SELECT * FROM rd_job WHERE id=?"+(worker?"":" AND project_id=?"))) {
                bind(ps,id);
                if (!worker) ps.setLong(2,ProjectScope.id());
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) throw new NoSuchElementException();
                    return new Spec(rs.getString("id"),rs.getString("mode"),
                            Input.JSON.readValue(rs.getBytes("plan_data"),BatchPlan.class),
                            rs.getString("config_hash"),rs.getLong("project_id"));
                }
            }
        });
    }

    private static final String SUMMARY = """
            SELECT j.id,j.parent_id,j.title,j.mode,j.phase,j.total,j.judge_total,j.code,
                TIMESTAMPDIFF(MICROSECOND,j.started_at,COALESCE(j.finished_at,NOW(3))) DIV 1000 AS ms,
                SUM(s.is_judge=0) AS completed,SUM(s.is_judge=0 AND s.failed) AS failures,
                SUM(s.attempts) AS attempts,SUM(s.is_judge) AS judged,
                SUM(s.is_judge AND s.failed) AS judge_errors,SUM(s.reused) AS reused
            FROM rd_job j LEFT JOIN rd_step s ON s.job_id=j.id
            """;

    List<Status> list(String id) {
        return transaction(c -> {
            String filter = id == null ? """
                    JOIN (SELECT seq FROM rd_job WHERE project_id=? ORDER BY seq DESC LIMIT 50) recent ON recent.seq=j.seq
                    """ : " WHERE j.project_id=? AND j.id=? ";
            var result = new ArrayList<Status>();
            try (var ps = c.prepareStatement(SUMMARY + filter + " GROUP BY j.seq ORDER BY j.seq DESC")) {
                bind(ps,ProjectScope.id());
                if (id != null) ps.setString(2,id);
                try (var r = ps.executeQuery()) {
                    while (r.next()) result.add(new Status(r.getString("id"),r.getString("parent_id"),
                            r.getString("title"),r.getString("mode"),r.getString("phase"),
                            r.getInt("total"),r.getInt("completed"),r.getInt("failures"),r.getInt("attempts"),
                            r.getInt("judge_total"),r.getInt("judged"),r.getInt("judge_errors"),
                            r.getLong("ms"),r.getInt("reused"),(Integer)r.getObject("code")));
                }
            }
            return result;
        });
    }

    Status status(String id) { return list(id).stream().findFirst().orElse(null); }

    private static final String READY = "(phase='QUEUED' OR (owner IS NOT NULL AND lease_until<=NOW(3)))";
    private static final String OWNED = "id=? AND owner=? AND lease_until>NOW(3)";
    private static final String RENEW = "lease_until=DATE_ADD(NOW(3), INTERVAL 15 SECOND)";

    List<Ticket> ready() {
        return transaction(c -> {
            var tickets = new ArrayList<Ticket>();
            try (var ps = c.prepareStatement("SELECT id,seq FROM rd_job WHERE "+READY+" ORDER BY seq LIMIT 100");
                 var rs = ps.executeQuery()) {
                while (rs.next()) tickets.add(new Ticket(rs.getString(1),rs.getLong(2)));
            }
            return tickets;
        });
    }

    boolean claim(String id, String owner) {
        return transaction(c -> execute(c, "UPDATE rd_job SET phase='CALLING',owner=?,started_at=COALESCE(started_at,NOW(3)),"
                + RENEW + " WHERE id=? AND " + READY,owner,id) == 1);
    }

    boolean heartbeat(String id, String owner) {
        return transaction(c -> execute(c,"UPDATE rd_job SET "+RENEW+" WHERE "+OWNED,id,owner) == 1);
    }

    void cancel(String id) {
        transaction(c -> execute(c, """
                UPDATE rd_job SET phase='CANCELLED',owner=NULL,finished_at=NOW(3)
                WHERE id=? AND finished_at IS NULL AND project_id=?
                """,id,ProjectScope.id()));
    }

    void fail(String id, String owner) {
        transaction(c -> execute(c,"UPDATE rd_job SET phase='FAILED',owner=NULL,finished_at=NOW(3) WHERE "+OWNED,id,owner));
    }

    static void complete(Connection c, String id, String owner, int code) throws SQLException {
        check(execute(c,"UPDATE rd_job SET phase='DONE',owner=NULL,finished_at=NOW(3),code=? WHERE "+OWNED,code,id,owner));
    }

    private static void check(int count) {
        if (count != 1) throw new Conflict("任务已取消或执行权已转移");
    }

    BatchRunner.Checkpoints steps(String id, String owner) {
        long prior = status(id).elapsedMs();
        return new BatchRunner.Checkpoints() {
            public long previousMs() { return prior; }

            public void judging(int total) {
                transaction(c -> {
                    check(execute(c,"UPDATE rd_job SET phase='JUDGING',judge_total=? WHERE "+OWNED,total,id,owner));
                    return null;
                });
            }

            public RagClient.Outcome call(int slot, Callable<RagClient.Outcome> work) throws Exception {
                var cached = load(slot,false,RagClient.Outcome.class);
                if (cached != null) return cached;
                var value = work.call();
                saveStep(slot,false,value.error()!=null,value.attempts(),value,null);
                return value;
            }

            public Judge.Result review(int slot, Judge member, Callable<Judge.Result> work) throws Exception {
                var cached = load(slot,true,Judge.Result.class);
                if (cached != null) return cached;
                var value = work.call();
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                saveStep(slot,true,value.error()!=null,0,value,member);
                return value;
            }

            private <T> T load(int slot, boolean judge, Class<T> type) {
                return transaction(c -> {
                    try (var ps = c.prepareStatement("""
                            SELECT payload,reused FROM rd_job LEFT JOIN rd_step
                            ON job_id=id AND slot=? AND is_judge=? WHERE
                            """ + OWNED)) {
                        bind(ps,slot,judge,id,owner);
                        try (var rs = ps.executeQuery()) {
                            check(rs.next()?1:0);
                            var data = rs.getBytes(1);
                            if (data == null) return null;
                            T value = Input.JSON.readValue(data,type);
                            if (rs.getBoolean(2) && value instanceof RagClient.Outcome out)
                                return type.cast(new RagClient.Outcome(out.run(),null,0,out.elapsedMs(),out.capture()));
                            if (rs.getBoolean(2) && value instanceof Judge.Result result)
                                return type.cast(result.reused());
                            return value;
                        }
                    }
                });
            }

            private void saveStep(int slot, boolean judge, boolean failed, int attempts, Object value, Judge member) {
                transaction(c -> {
                    // Lock only for the commit, never during a network call.
                    try (var ps = c.prepareStatement("SELECT id FROM rd_job WHERE "+OWNED+" FOR UPDATE")) {
                        bind(ps,id,owner);
                        try (var rs = ps.executeQuery()) { check(rs.next()?1:0); }
                    }
                    if (value instanceof Judge.Result r && r.tokens()!=null)
                        UsageStore.checkpoint(c,id,slot,member,r.tokens());
                    return execute(c,"INSERT INTO rd_step(job_id,slot,is_judge,failed,attempts,payload) VALUES(?,?,?,?,?,?)",
                            id,slot,judge,failed,attempts,Input.JSON.writeValueAsBytes(value));
                });
            }
        };
    }
}
