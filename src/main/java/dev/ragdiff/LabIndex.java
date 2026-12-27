package dev.ragdiff;

import java.io.IOException;
import java.util.*;
import static dev.ragdiff.Lab.*;
import static dev.ragdiff.Pipeline.Stage.*;

/** Per-request, read-only index. Retrieval and generation receive no annotations or answer keys. */
final class LabIndex {
    record Hit(LabChunks.Chunk chunk, double bm25, double cosine, double score) {}
    record Query(Setup setup, List<Hit> hits, RagClient.Outcome outcome) {}
    private record Terms(Map<String,Integer> counts,int length) {}
    private record Passage(LabChunks.Chunk chunk,Terms terms,double norm,double[] vector) {}
    private static final Set<String> STOP=Set.of("的","是","了","吗","呢","么","什","如","何","请","问","久","多","少",
            "the","a","is","are","what","how","of","to","can","in");
    private final Strategy strategy;
    private final Models models;
    private final List<Passage> passages=new ArrayList<>();
    private final Map<String,Integer> frequency=new HashMap<>();
    private final double mean;
    private final int count;

    LabIndex(List<Dataset.Source> docs, Strategy strategy, Models models) throws IOException,InterruptedException {
        this.strategy=strategy;
        this.models=models;
        strategy.validate(models);
        var chunks=LabChunks.split(docs,strategy,models);
        count=chunks.size();
        var vectors=strategy.dense()?LabModels.embed(models.embed(),chunks.stream().map(LabChunks.Chunk::text).toList()):new double[count][];
        var terms=chunks.stream().map(c->terms(c.text())).toList();
        mean=terms.stream().mapToInt(Terms::length).average().orElse(0);
        for(var t:terms) for(String key:t.counts.keySet()) frequency.merge(key,1,Integer::sum);
        for(int i=0;i<count;i++) passages.add(new Passage(chunks.get(i),terms.get(i),norm(terms.get(i)),vectors[i]));
    }

    Setup setup() {
        return new Setup(strategy,count,strategy.dense() || strategy.split()==Split.SEMANTIC ? Models.name(models.embed()):"",
                strategy.answer()==Answer.CHAT ? Models.name(models.chat()):"");
    }

    private static Terms terms(String value) {
        var counts=new HashMap<String,Integer>();
        String prev=null;
        int n=0;
        for(String word:Scoring.tokens(value)) {
            if(STOP.contains(word)) { prev=null; continue; }
            boolean han=Character.UnicodeScript.of(word.codePointAt(0))==Character.UnicodeScript.HAN;
            if(prev!=null && han) { counts.merge(prev+word,1,Integer::sum); n++; }
            counts.merge(word,1,Integer::sum);
            prev=han ? word : null;
            n++;
        }
        return new Terms(counts,n);
    }

    private double idf(String key) {
        return Math.log((count+1.0)/(frequency.getOrDefault(key,0)+0.5));
    }

    private double norm(Terms t) {
        double sum=0;
        for(var e:t.counts.entrySet()) {
            double weight=e.getValue()*idf(e.getKey());
            sum+=weight*weight;
        }
        return Math.sqrt(sum);
    }

    private List<Hit> retrieve(Terms query,double[] vector) throws IOException {
        double queryNorm=norm(query);
        var hits=new ArrayList<Hit>();
        double max=0;
        for(var p:passages) {
            double bm=0, dot=0;
            var small=p.terms.counts.size()<query.counts.size()?p.terms.counts:query.counts;
            for(String word:small.keySet()) {
                int tf=p.terms.counts.getOrDefault(word,0),q=query.counts.getOrDefault(word,0);
                if(tf==0 || q==0) continue;
                double idf=idf(word);
                bm+=idf*tf*2.2/(tf+1.2*(.25+.75*p.terms.length/mean));
                dot+=idf*idf*tf*q;
            }
            double cosine=vector!=null?LabModels.cosine(vector,p.vector):dot==0?0:dot/(queryNorm*p.norm);
            max=Math.max(max,bm);
            hits.add(new Hit(p.chunk,bm,cosine,0));
        }
        double scale=max==0?1:max;
        return hits.stream().map(h->new Hit(h.chunk,h.bm25,h.cosine,switch(strategy.search()) {
            case BM25 -> h.bm25;
            case TFIDF,DENSE -> h.cosine;
            case HYBRID,DENSE_HYBRID -> .5*(h.bm25/scale+Math.max(0,h.cosine));
        })).filter(h->h.score>0).sorted(Comparator.comparingDouble(Hit::score).reversed()).toList();
    }

    private static double coverage(Terms q,String sentence) {
        if(q.counts.isEmpty()) return 0;
        var t=terms(sentence);
        return (double)t.counts.keySet().stream().filter(q.counts::containsKey).count()/q.counts.size();
    }

    private record Sentence(String text,double score) {}
    private static Sentence best(Terms q,String text) {
        var best=new Sentence("",0);
        for(var raw:text.split("(?<=[。！？!?；;\\n])|(?<=\\.)\\s+")) {
            var sentence=raw.strip();
            double score=coverage(q,sentence);
            if(score>best.score) best=new Sentence(sentence,score);
        }
        return best;
    }

    private static List<Hit> rerank(List<Hit> hits,Terms q,int k) {
        if(hits.isEmpty()) return hits;
        double top=hits.get(0).score;
        var ranked=new ArrayList<Hit>();
        int limit=Math.max(20,4*k);
        for(var hit:hits.subList(0,Math.min(hits.size(),limit))) {
            double score=.35*hit.score/top+.65*best(q,hit.chunk.text()).score;
            ranked.add(new Hit(hit.chunk,hit.bm25,hit.cosine,score));
        }
        ranked.sort(Comparator.comparingDouble(Hit::score).reversed());
        // Preserve the tail so multiple fragments from one document cannot exhaust Top K.
        ranked.addAll(hits.subList(ranked.size(),hits.size()));
        return ranked;
    }

    private LabModels.Answer answer(String question,Terms q,Map<String,String> contexts)
            throws IOException,InterruptedException {
        if(!contexts.isEmpty() && strategy.answer()==Answer.CHAT)
            return LabModels.generate(models.chat(),question,contexts);
        var best=new Sentence("",0);
        String id="";
        for(var item:contexts.entrySet()) {
            var sentence=best(q,item.getValue());
            if(sentence.score>best.score) { best=sentence; id=item.getKey(); }
        }
        return best.score<.28 ? new LabModels.Answer("",true,List.of())
                : new LabModels.Answer(best.text,false,List.of(id));
    }

    Query query(String question,int k) throws InterruptedException {
        var trace=new Timeline();
        var chosen=new ArrayList<Hit>();
        try {
            var q=terms(question);
            double[] vector=null;
            if(strategy.dense()) {
                vector=LabModels.embed(models.embed(),List.of(question))[0];
                trace.add(EMBED,List.of());
            }
            var hits=retrieve(q,vector);
            trace.add(RETRIEVE,ids(hits));
            if(strategy.rerank()) {
                hits=rerank(hits,q,k);
                trace.add(RERANK,ids(hits));
            }
            var contexts=new LinkedHashMap<String,String>();
            for(var hit:hits) {
                if(contexts.putIfAbsent(hit.chunk.id(),hit.chunk.text())==null) chosen.add(hit);
                if(chosen.size()==k) break;
            }
            var ids=List.copyOf(contexts.keySet());
            trace.add(CONTEXT,ids);
            var answer=answer(question,q,contexts);
            trace.add(GENERATE,answer.citations());
            var run=new Experiment.Run(ids,answer.answer(),answer.abstained(),answer.citations(),trace.ms,contexts);
            return new Query(setup(),chosen,trace.finish(run,null));
        } catch(IOException | IllegalArgumentException e) {
            var stage=trace.spans.isEmpty()?EMBED:GENERATE;
            trace.add(stage,null);
            return new Query(setup(),chosen,trace.finish(null,stage+"_FAILED"));
        }
    }

    private static List<String> ids(List<Hit> hits) {
        return hits.stream().map(h->h.chunk.id()).distinct().toList();
    }

    private static final class Timeline {
        final long started=System.currentTimeMillis(),start=System.nanoTime();
        final List<Pipeline.Span> spans=new ArrayList<>();
        int ms;
        void add(Pipeline.Stage stage,List<String> ids) {
            int end=(int)((System.nanoTime()-start)/1_000_000);
            spans.add(new Pipeline.Span(Pipeline.span(),null,stage,ms,end-ms,
                    ids==null?Pipeline.Status.ERROR:Pipeline.Status.OK,ids==null?List.of():ids));
            ms=end;
        }
        RagClient.Outcome finish(Experiment.Run run,String error) {
            var attempt=new Pipeline.Attempt(Pipeline.span(),0,ms,error,spans,null);
            return new RagClient.Outcome(run,error,1,ms,new Pipeline.Capture(Pipeline.id(),started,List.of(attempt)));
        }
    }
}
