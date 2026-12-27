package dev.ragdiff;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Offsets are Unicode code points in the source. Every chunk remains a literal substring. */
final class LabChunks {
    record Chunk(String id, String name, int offset, String text) {}
    private static final Pattern SENTENCE=Pattern.compile("[。！？!?；;\\n]+|\\.(?=\\s|$)");

    static List<Chunk> split(List<Dataset.Source> docs,Lab.Strategy strategy,Lab.Models models)
            throws IOException,InterruptedException {
        var chunks=new ArrayList<Chunk>();
        var boundaries=strategy.split()==Lab.Split.SEMANTIC ? semantic(docs,models.embed()) : Map.<String,NavigableMap<Integer,Double>>of();
        for(var doc:docs) {
            int[] chars=doc.text().codePoints().toArray();
            int start=0;
            while(start<chars.length) {
                int end=Math.min(chars.length,start+strategy.size());
                if(end<chars.length && strategy.split()!=Lab.Split.FIXED) {
                    int min=start+(strategy.size()+strategy.overlap())/2;
                    var weights=boundaries.get(doc.id());
                    var cut=weights==null ? Optional.<Integer>empty() : weights.subMap(min,true,end,true)
                            .entrySet().stream().min(Map.Entry.comparingByValue()).map(Map.Entry::getKey);
                    end=cut.isPresent()?cut.get():boundary(chars,min,end);
                }
                var text=new String(chars,start,end-start);
                if(!text.isBlank()) chunks.add(new Chunk(doc.id(),doc.name(),start,text));
                Dataset.require(chunks.size()<=(strategy.dense()?256:2048),"切片数量超限，请增大分块或减少文档");
                if(end==chars.length) break;
                start=end-strategy.overlap();
            }
        }
        Dataset.require(!chunks.isEmpty(),"请先导入含正文的文档");
        return chunks;
    }

    // Prefer paragraphs, sentences, clauses, then word boundaries. Fall back to a hard cut.
    private static int boundary(int[] chars,int min,int end) {
        for(String delimiters:List.of("\n","。！？!?；;", "，,、", " \t"))
            for(int i=end;i>=min;i--)
                if(delimiters.indexOf(chars[i-1])>=0 || chars[i-1]=='.' && Character.isWhitespace(chars[i])) return i;
        return end;
    }

    // At each possible sentence boundary measure the similarity to the next sentence.
    private static Map<String,NavigableMap<Integer,Double>> semantic(List<Dataset.Source> docs,ChatJudge model)
            throws IOException,InterruptedException {
        var sentences=new ArrayList<String>();
        var ends=new ArrayList<Integer>();
        var owners=new ArrayList<String>();
        for(var doc:docs) {
            var m=SENTENCE.matcher(doc.text());
            int last=0,offset=0;
            while(last<doc.text().length()) {
                int end=m.find()?m.end():doc.text().length();
                var sentence=doc.text().substring(last,end);
                offset+=sentence.codePointCount(0,sentence.length());
                last=end;
                if(sentence.isBlank()) continue;
                Dataset.require(sentence.length()<=2400 && sentences.size()<256,"语义切分最多 256 句，单句最多 2400 字符");
                sentences.add(sentence);
                ends.add(offset);
                owners.add(doc.id());
            }
        }
        double[][] vectors=LabModels.embed(model,sentences);
        var result=new HashMap<String,NavigableMap<Integer,Double>>();
        for(int i=1;i<vectors.length;i++) if(owners.get(i-1).equals(owners.get(i)))
            result.computeIfAbsent(owners.get(i),k->new TreeMap<>()).put(ends.get(i-1),LabModels.cosine(vectors[i-1],vectors[i]));
        return result;
    }
}
