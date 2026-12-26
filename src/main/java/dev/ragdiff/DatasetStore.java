package dev.ragdiff;

import org.springframework.stereotype.Component;
import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static dev.ragdiff.HistoryStore.*;

@Component
final class DatasetStore {
    record Version(int number,long savedMs,int count,String note) {}
    private record Release(Version info,Dataset snapshot) {}
    private record Local(Dataset draft, List<Release> releases) {}
    private final Map<String,Local> memory=new ConcurrentHashMap<>();
    private final HistoryStore db;

    DatasetStore(HistoryStore db) { this.db=db; }
    boolean persistent() { return db.enabled(); }

    static final class Conflict extends RuntimeException {
        Conflict() { super("草稿已有更新，请重新加载后再提交"); }
    }

    List<Dataset.Summary> list() {
        if (!persistent()) return memory.values().stream().map(v->v.draft.summary())
                .sorted(Comparator.comparingLong(Dataset.Summary::updatedMs).reversed()).toList();
        try (var c=db.connect(); var ps=c.prepareStatement("SELECT summary_json FROM rd_dataset WHERE project_id=? ORDER BY updated_ms DESC")) {
            bind(ps,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                var result=new ArrayList<Dataset.Summary>();
                while (rs.next()) result.add(Input.JSON.readValue(rs.getString(1),Dataset.Summary.class));
                return result;
            }
        } catch (SQLException | IOException ex) { throw new Unavailable(ex); }
    }

    private Local local(String id) {
        var current=memory.get(id);
        if (current==null) throw new NoSuchElementException();
        return current;
    }

    Dataset read(String id,Integer number) {
        if (!persistent()) {
            var current=local(id);
            if (number==null) return current.draft;
            return current.releases.stream().filter(v->v.info.number==number).findFirst().orElseThrow().snapshot;
        }
        String sql=number==null?"SELECT payload FROM rd_dataset WHERE id=? AND project_id=?":
                "SELECT v.payload FROM rd_dataset_version v JOIN rd_dataset d ON d.id=v.dataset_id WHERE d.id=? AND d.project_id=? AND version_no=?";
        try (var c=db.connect(); var ps=c.prepareStatement(sql)) {
            bind(ps,id,ProjectScope.id());
            if (number!=null) ps.setInt(3,number);
            try (var rs=ps.executeQuery()) {
                if (!rs.next()) throw new NoSuchElementException();
                return Input.JSON.readValue(rs.getBytes(1),Dataset.class);
            }
        } catch (SQLException | IOException ex) { throw new Unavailable(ex); }
    }

    List<Version> versions(String id) {
        if (!persistent()) return local(id).releases.stream().map(Release::info).toList();
        try (var c=db.connect(); var ps=c.prepareStatement("""
                SELECT version_no,published_ms,item_count,note FROM rd_dataset_version
                WHERE dataset_id=? AND dataset_id IN (SELECT id FROM rd_dataset WHERE project_id=?) ORDER BY version_no DESC
                """)) {
            bind(ps,id,ProjectScope.id());
            try (var rs=ps.executeQuery()) {
                var result=new ArrayList<Version>();
                while (rs.next()) result.add(new Version(rs.getInt(1),rs.getLong(2),rs.getInt(3),rs.getString(4)));
                return result;
            }
        } catch (SQLException ex) { throw new Unavailable(ex); }
    }

    Dataset draft(String id,long expected) {
        var draft=read(id,null);
        if (draft.revision()!=expected) throw new Conflict();
        return draft;
    }

    Dataset save(Dataset draft) { return write(draft,null); }

    Dataset publish(Dataset draft,String note) {
        var updated=draft.publish();
        String message=Objects.toString(note,"").strip();
        Dataset.require(message.length()<=300,"版本说明最多 300 字符");
        var snapshot=updated.snapshot();
        snapshot.plan(null,"Baseline","Candidate",3);
        return write(updated,new Release(new Version(updated.latest(),updated.updatedMs(),snapshot.items().size(),message),snapshot));
    }

    private Dataset write(Dataset draft,Release release) {
        String id=draft.id();
        if (!persistent()) {
            memory.compute(id,(key,previous)->{
                if (draft.revision()!=(previous==null?1:previous.draft.revision()+1)) throw new Conflict();
                var versions=previous==null?List.<Release>of():previous.releases;
                if (release==null) return new Local(draft,versions);
                var next=new ArrayList<>(versions);
                next.add(0,release);
                return new Local(draft,List.copyOf(next));
            });
            return draft;
        }
        try (var c=db.connect()) {
            c.setAutoCommit(false);
            try {
                String summary=Input.JSON.writeValueAsString(draft.summary());
                byte[] payload=Input.JSON.writeValueAsBytes(draft);
                if (draft.revision()==1) {
                    execute(c,"INSERT INTO rd_dataset(id,revision,updated_ms,summary_json,payload,project_id) VALUES(?,1,?,?,?,?)",
                            id,draft.updatedMs(),summary,payload,ProjectScope.id());
                } else if (execute(c,"""
                        UPDATE rd_dataset SET revision=?,updated_ms=?,summary_json=?,payload=?
                        WHERE id=? AND revision=? AND project_id=?
                        """,draft.revision(),draft.updatedMs(),summary,payload,id,draft.revision()-1,ProjectScope.id())!=1) {
                    throw new Conflict();
                }
                if (release!=null) {
                    var v=release.info;
                    execute(c,"""
                            INSERT INTO rd_dataset_version(dataset_id,version_no,published_ms,item_count,note,payload)
                            VALUES(?,?,?,?,?,?)
                            """,id,v.number,v.savedMs,v.count,v.note,Input.JSON.writeValueAsBytes(release.snapshot));
                }
                c.commit();
                return draft;
            } catch (SQLException | IOException | RuntimeException ex) {
                c.rollback();
                throw ex;
            }
        } catch (SQLException | IOException ex) { throw new Unavailable(ex); }
    }
}
