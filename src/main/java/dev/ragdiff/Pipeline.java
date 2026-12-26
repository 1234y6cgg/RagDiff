package dev.ragdiff;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.*;

/** Local HTTP attempts and upstream spans use separate clocks. */
final class Pipeline {
    enum Stage { REWRITE, EMBED, RETRIEVE, RERANK, CONTEXT, GENERATE, POSTPROCESS }
    enum Status { OK, ERROR }
    record Span(String id, String parentId, Stage stage, Integer startMs, Integer durationMs,
                Status status, List<String> documents) {}
    record Remote(String traceId, List<Span> spans) {}
    record Attempt(String spanId, int startMs, int durationMs, String error, List<Span> spans, String warning) {}
    record Capture(String traceId, long startedMs, List<Attempt> attempts) {
        Attempt last() { return attempts.isEmpty() ? null : attempts.get(attempts.size()-1); }
    }
    record Review(String traceId, String spanId, long startedMs, int durationMs) {}

    static String id() { return UUID.randomUUID().toString().replace("-",""); }
    static String span() { return id().substring(0,16); }
    static String header(String trace,String span) { return "00-"+trace+"-"+span+"-01"; }

    private final String traceId=id();
    private final long startedMs=System.currentTimeMillis();
    private final List<Attempt> attempts=new ArrayList<>();

    String parent(String span) { return header(traceId,span); }
    Capture snapshot() { return new Capture(traceId,startedMs,List.copyOf(attempts)); }

    void add(String spanId,int start,int end,String error,JsonNode trace) {
        List<Span> spans=List.of();
        String warning=null;
        if (trace!=null && !trace.isNull()) {
            try {
                Remote remote=Input.JSON.treeToValue(trace,Remote.class);
                if (remote==null || !traceId.equals(remote.traceId)) throw new IllegalArgumentException();
                validate(remote.spans);
                spans=remote.spans.stream().sorted(Comparator.comparingInt(Span::startMs)).toList();
            } catch (IOException | RuntimeException ex) {
                warning="INVALID_TRACE";
            }
        }
        attempts.add(new Attempt(spanId,start,end-start,error,spans,warning));
    }

    private static void validate(List<Span> spans) {
        if (spans==null || spans.isEmpty() || spans.size()>32) throw new IllegalArgumentException();
        var index=new HashMap<String,Span>();
        int chars=0;
        for (var s:spans) {
            if (s==null || s.id==null || !s.id.matches("[A-Za-z0-9_-]{1,64}") || index.put(s.id,s)!=null
                    || s.stage==null || s.status==null || s.startMs==null || s.durationMs==null
                    || s.startMs<0 || s.durationMs<0 || (long)s.startMs+s.durationMs>600000)
                throw new IllegalArgumentException();
            if (s.documents!=null) {
                if (s.documents.size()>100 || new HashSet<>(s.documents).size()!=s.documents.size())
                    throw new IllegalArgumentException();
                for (String doc:s.documents) {
                    if (doc==null || doc.isBlank() || doc.length()>200 || !doc.equals(doc.strip()))
                        throw new IllegalArgumentException();
                    chars+=doc.length();
                    if (chars>16000) throw new IllegalArgumentException();
                }
            }
        }
        for (var s:spans) {
            var child=s;
            for (int depth=0;child.parentId!=null;depth++) {
                var parent=index.get(child.parentId);
                if (depth>=spans.size() || parent==null || parent.startMs>child.startMs
                        || parent.startMs+parent.durationMs<child.startMs+child.durationMs)
                    throw new IllegalArgumentException();
                child=parent;
            }
        }
    }
}
