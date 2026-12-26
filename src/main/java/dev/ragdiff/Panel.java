package dev.ragdiff;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.*;

/** Judge comparisons use the intersection of valid answers for each model pair. */
final class Panel {
    record Tokens(Long input, Long output, boolean reused) {
        static final Tokens UNKNOWN = new Tokens(null,null,false);
        static Tokens read(JsonNode usage) {
            var a = usage.path("prompt_tokens");
            var b = usage.path("completion_tokens");
            if (!valid(a) || !valid(b)) return UNKNOWN;
            return new Tokens(a.longValue(),b.longValue(),false);
        }
        private static boolean valid(JsonNode n) {
            return n.isIntegralNumber() && n.canConvertToInt() && n.intValue() >= 0;
        }
    }

    record Rate(BigDecimal inputPerMillion, BigDecimal outputPerMillion) {
        static final Rate UNKNOWN = new Rate(null,null);
        Rate {
            if ((inputPerMillion == null) != (outputPerMillion == null) ||
                    !valid(inputPerMillion) || !valid(outputPerMillion))
                throw new IllegalArgumentException("请同时提供输入和输出单价，范围 0–1000000，最多六位小数");
        }
        private static boolean valid(BigDecimal n) {
            return n == null || n.signum() >= 0 && n.scale() <= 6 && n.compareTo(BigDecimal.valueOf(1000000)) <= 0;
        }
        BigDecimal estimate(long input, long output) {
            if (inputPerMillion == null) return null;
            return inputPerMillion.multiply(BigDecimal.valueOf(input))
                    .add(outputPerMillion.multiply(BigDecimal.valueOf(output))).movePointLeft(6);
        }
    }

    record Usage(int calls, int measured, int reused, long inputTokens, long outputTokens,
                 Rate rate, BigDecimal costUsd) {}
    record Model(String name, Judge.Totals baseline, Judge.Totals candidate, Usage usage) {}
    record Agreement(String left, String right, int count, Double faithfulnessMae, Double relevanceMae,
                     Double hallucinationAgreement, Double kappa) {}
    record Analysis(List<Model> models, List<Agreement> comparisons, int disputed, int comparable) {}

    private Panel() {}

    static Usage usage(List<Judge.Result> results, Rate price) {
        int calls=0, measured=0, reused=0;
        long input=0, output=0;
        for (var result : results) {
            var t = result.tokens();
            if (t == null) continue; // abstained or circuit open
            if (t.reused()) { reused++; continue; }
            calls++;
            if (t.input()==null || t.output()==null) continue;
            measured++;
            input += t.input();
            output += t.output();
        }
        var cost = calls==0 ? BigDecimal.ZERO : measured==0 ? null : price.estimate(input,output);
        return new Usage(calls,measured,reused,input,output,price,cost);
    }

    static Analysis analyze(List<Judge> judges, List<Judge.Pair> pairs) {
        var models = new ArrayList<Model>();
        var byModel = new ArrayList<List<Judge.Result>>();
        var comparisons = new ArrayList<Agreement>();
        for (int i=0;i<judges.size();i++) {
            var judge = judges.get(i);
            var a = new ArrayList<Judge.Result>();
            var b = new ArrayList<Judge.Result>();
            for (var pair : pairs) {
                a.add(pair.baseline().at(i));
                b.add(pair.candidate().at(i));
            }
            var all = new ArrayList<>(a);
            all.addAll(b);
            byModel.add(all);
            models.add(new Model(judge.model,Judge.totals(a),Judge.totals(b),usage(all,judge.rate)));
            for (int j=0;j<i;j++) comparisons.add(compare(judges.get(j).model,judge.model,byModel.get(j),all));
        }
        int comparable=0, disputed=0;
        for (int k=0;k<pairs.size()*2;k++) {
            Judge.Result first=null;
            boolean multiple=false, differs=false;
            for (var rows : byModel) {
                var r=rows.get(k);
                if (!r.ok()) continue;
                if (first==null) first=r;
                else {
                    multiple=true;
                    if (!first.faithfulness().equals(r.faithfulness()) || !first.relevance().equals(r.relevance())
                            || !first.hallucinationRate().equals(r.hallucinationRate())) differs=true;
                }
            }
            if (multiple) comparable++;
            if (differs) disputed++;
        }
        return new Analysis(models,comparisons,disputed,comparable);
    }

    static Agreement compare(String left, String right, List<Judge.Result> a, List<Judge.Result> b) {
        int count=0, agree=0, posA=0, posB=0;
        double faith=0, relevance=0;
        for (int i=0;i<a.size();i++) {
            var x=a.get(i);
            var y=b.get(i);
            if (!x.ok() || !y.ok()) continue;
            count++;
            faith+=Math.abs(x.faithfulness()-y.faithfulness());
            relevance+=Math.abs(x.relevance()-y.relevance());
            boolean flagA=x.hallucinationRate()>0, flagB=y.hallucinationRate()>0;
            if (flagA) posA++;
            if (flagB) posB++;
            if (flagA==flagB) agree++;
        }
        if (count==0) return new Agreement(left,right,0,null,null,null,null);
        double expected=(posA*posB+(count-posA)*(count-posB))/(double)(count*count);
        double observed=agree/(double)count;
        return new Agreement(left,right,count,faith/count,relevance/count,observed,
                expected==1 ? null : (observed-expected)/(1-expected));
    }
}
