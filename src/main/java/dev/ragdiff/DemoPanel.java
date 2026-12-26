package dev.ragdiff;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

/** Synthetic decisions, token counts and prices. Only used by the fixed demo endpoint. */
final class DemoPanel implements Judge.Client {
    private final JsonNode fixtures;
    private final int index;

    private DemoPanel(JsonNode fixtures, int index) {
        this.fixtures = fixtures;
        this.index = index;
    }

    static Judge model(JsonNode fixtures, int index, List<Judge> peers) {
        var rate = new Panel.Rate(new BigDecimal(List.of("2.50","0.80","1.50").get(index)),
                new BigDecimal(List.of("10","3","6").get(index)));
        return new Judge("DEMO",List.of("Atlas","Cedar","Lumen").get(index),
                new DemoPanel(fixtures,index),rate,peers);
    }

    public Judge.Verdict request(Judge.Evidence e, Judge.Meter meter) throws IOException {
        meter.tokens = new Panel.Tokens(420L+index*23+e.question().length(),135L+index*17+e.answer().length(),false);
        return request(e);
    }

    public Judge.Verdict request(Judge.Evidence e) throws IOException {
        var v=Input.JSON.treeToValue(fixtures.get(e.answer()),Judge.Verdict.class);
        if (index==1 && e.answer().startsWith("保留 30 天，"))
            return new Judge.Verdict(4,"仅核对了时长，漏掉了免费恢复的承诺。",List.of(v.claims().get(0)));
        if (index==1 && e.answer().startsWith("账号支持"))
            return new Judge.Verdict(0,"回答没有提供密码重置步骤。",v.claims());
        if (index==2 && e.answer().startsWith("退款将在")) {
            var claim=new Judge.Claim("7 天内到账",Judge.Label.SUPPORTED,"KB-02","7 个工作日",
                    "该裁判将自然日和工作日视作等价，需人工复核。");
            return new Judge.Verdict(4,"回答给出了时间。",List.of(claim));
        }
        if (index==2 && e.answer().startsWith("可以刷脸"))
            return new Judge.Verdict(2,"给出了操作方向，但缺少具体步骤。",v.claims());
        return v;
    }
}
