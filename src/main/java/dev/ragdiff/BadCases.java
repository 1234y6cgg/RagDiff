package dev.ragdiff;

import java.util.*;
import static dev.ragdiff.Diagnosis.*;

/** Deterministic leader clustering. No external embeddings or training corpus required. */
final class BadCases {
    private static final Set<String> STOP=Set.of("什么","怎么","如何","可以","是否","多少","哪些","需要","the","is","to","how");
    private record Vector(Item item,Cause cause,String signature,Map<String,Double> weights) {}
    private BadCases() {}

    static List<Cluster> cluster(List<Item> items) {
        var cases=items.stream().filter(i->!i.findings().isEmpty()).sorted(Comparator.comparing(Item::id)).toList();
        var frequencies=new HashMap<String,Integer>();
        var bags=new ArrayList<Map<String,Double>>();
        for (var item:cases) {
            var terms=terms(item.question());
            terms.keySet().forEach(t->frequencies.merge(t,1,Integer::sum));
            bags.add(terms);
        }
        var groups=new ArrayList<List<Vector>>();
        for (int i=0;i<cases.size();i++) {
            var weights=bags.get(i);
            weights.replaceAll((term,count)->(1+Math.log(count))*(1+Math.log((cases.size()+1d)/(1+frequencies.get(term)))));
            double norm=Math.sqrt(weights.values().stream().mapToDouble(w->w*w).sum());
            if (norm>0) weights.replaceAll((key,w)->w/norm);
            var item=cases.get(i);
            var first=item.findings().get(0);
            var vector=new Vector(item,first.cause(),signature(first),weights);
            double best=0.35;
            List<Vector> target=null;
            for (var group:groups) {
                var leader=group.get(0);
                if (leader.cause!=vector.cause) continue;
                double similarity=similarity(leader,vector);
                if (similarity>best) {
                    best=similarity;
                    target=group;
                }
            }
            if (target==null) { target=new ArrayList<>(); groups.add(target); }
            target.add(vector);
        }
        groups.sort(Comparator.<List<Vector>>comparingInt(List::size).reversed());
        var result=new ArrayList<Cluster>();
        for (var group:groups) {
            var cause=group.get(0).cause;
            var totals=new TreeMap<String,Double>();
            group.forEach(v->v.weights.forEach((k,w)->totals.merge(k,w,Double::sum)));
            var keywords=totals.entrySet().stream().sorted(Map.Entry.<String,Double>comparingByValue().reversed())
                    .limit(3).map(Map.Entry::getKey).toList();
            result.add(new Cluster("C"+(result.size()+1),cause,cause.title,
                    group.stream().map(v->v.item.id()).toList(),keywords,cause.action));
        }
        return result;
    }

    private static String signature(Finding f) {
        return switch (f.cause()) {
            case STAGE, SERVICE -> f.evidence().split("，",2)[0];
            case REFUSAL, CITATION -> f.evidence();
            case RERANK, RETRIEVAL, CONTEXT, LATENCY -> f.cause().name();
            default -> "";
        };
    }

    private static double similarity(Vector a,Vector b) {
        double score=0;
        for (var e:b.weights.entrySet()) score+=e.getValue()*a.weights.getOrDefault(e.getKey(),0d);
        return score*0.54+(a.item.category().equals(b.item.category()) ? 0.1 : 0)
                +(!a.signature.isEmpty() && a.signature.equals(b.signature) ? 0.36 : 0);
    }

    private static Map<String,Double> terms(String question) {
        var words=Scoring.tokens(question);
        var terms=new TreeMap<String,Double>();
        for (int i=0;i<words.size() && terms.size()<64;i++) {
            String term=words.get(i);
            if (term.length()==1 && i+1<words.size()) term+=words.get(i+1);
            if (term.length()>1 && term.length()<=32 && !STOP.contains(term)) terms.merge(term,1d,Double::sum);
        }
        return terms;
    }
}
