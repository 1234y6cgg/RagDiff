package dev.ragdiff;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class UsageStore {
    record Line(String name, String id, Long savedMs, long calls, long measured, long priced, long reused,
                long inputTokens, long outputTokens, BigDecimal costUsd, String phase) {}
    record Dashboard(int days, List<Line> models, List<Line> recent) {}

    private UsageStore() {}

    static void record(Connection c, BatchRunner.Result value, long savedMs) throws SQLException {
        var judge = value.report()==null ? null : value.report().judge();
        if (judge==null || judge.analysis()==null || !"LIVE".equals(judge.mode())) return;
        for (var model : judge.analysis().models()) {
            var u = model.usage();
            HistoryStore.execute(c,"""
                    INSERT INTO rd_judge_usage
                    (experiment_id,model,saved_ms,requests,measured,priced,reused,input_tokens,output_tokens,cost_usd)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, value.id(),model.name(),savedMs,u.calls(),u.measured(),u.costUsd()==null?0:u.measured(),
                    u.reused(),u.inputTokens(),u.outputTokens(),u.costUsd());
        }
    }

    static void checkpoint(Connection c, String id, int slot, Judge judge, Panel.Tokens t) throws SQLException {
        HistoryStore.execute(c,"""
                INSERT INTO rd_judge_checkpoint(job_id,slot,model,saved_ms,input_tokens,output_tokens,cost_usd)
                VALUES(?,?,?,?,?,?,?)
                """,id,slot,judge.model,System.currentTimeMillis(),t.input(),t.output(),
                t.input()==null ? null : judge.rate.estimate(t.input(),t.output()));
    }

    static Dashboard dashboard(HistoryStore db, int days) {
        if (days<1 || days>365) throw new IllegalArgumentException("查询天数范围为 1 到 365");
        long since = System.currentTimeMillis()-TimeUnit.DAYS.toMillis(days);
        try (var c=db.connect()) {
            c.setAutoCommit(false);
            var dashboard = new Dashboard(days,lines(c,since,false),lines(c,since,true));
            c.commit();
            return dashboard;
        } catch (SQLException ex) { throw new HistoryStore.Unavailable(ex); }
    }

    private static List<Line> lines(Connection c, long since, boolean recent) throws SQLException {
        String fields = recent ? "u.title,u.id,MAX(u.saved_ms)" : "u.model,NULL,NULL";
        String group = recent ? "u.id,u.title ORDER BY MAX(u.saved_ms) DESC,u.id LIMIT 50"
                : "u.model ORDER BY SUM(u.cost_usd) DESC,u.model";
        String sql = "SELECT "+fields+"""
                ,SUM(u.requests),SUM(u.measured),SUM(u.priced),SUM(u.reused),
                SUM(u.input_tokens),SUM(u.output_tokens),SUM(u.cost_usd),MAX(u.phase)
                FROM (
                    SELECT e.title,e.id,x.saved_ms,x.model,x.requests,x.measured,x.priced,x.reused,
                           x.input_tokens,x.output_tokens,x.cost_usd,'DONE' phase
                    FROM rd_judge_usage x JOIN rd_experiment e ON e.id=x.experiment_id WHERE e.project_id=? AND x.saved_ms>=?
                    UNION ALL
                    SELECT j.title,j.id,p.saved_ms,p.model,1,p.input_tokens IS NOT NULL,p.cost_usd IS NOT NULL,0,
                           COALESCE(p.input_tokens,0),COALESCE(p.output_tokens,0),p.cost_usd,j.phase
                    FROM rd_judge_checkpoint p JOIN rd_job j ON j.id=p.job_id
                    WHERE j.project_id=? AND j.phase<>'DONE' AND p.saved_ms>=?
                ) u GROUP BY
                """ + group;
        var items = new ArrayList<Line>();
        try (var ps=c.prepareStatement(sql)) {
            HistoryStore.bind(ps,ProjectScope.id(),since,ProjectScope.id(),since);
            try (var rs=ps.executeQuery()) {
                while (rs.next()) items.add(new Line(rs.getString(1),rs.getString(2),
                        recent?rs.getLong(3):null,rs.getLong(4),rs.getLong(5),rs.getLong(6),rs.getLong(7),
                        rs.getLong(8),rs.getLong(9),rs.getBigDecimal(10),recent?rs.getString(11):null));
            }
        }
        return items;
    }
}
