package dev.ragdiff;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;

final class JudgeConfig {
    record Spec(String model, String url, String apiKeyEnv, BigDecimal inputPerMillion, BigDecimal outputPerMillion) {}
    private final List<ChatJudge> clients = new ArrayList<>();
    private final List<Panel.Rate> rates = new ArrayList<>();

    JudgeConfig(Map<String,String> env) {
        var raw = env.getOrDefault("RAGDIFF_JUDGES","").strip();
        if (raw.isEmpty()) {
            clients.add(new ChatJudge(env));
            rates.add(Panel.Rate.UNKNOWN);
            return;
        }
        Spec[] specs;
        try { specs = Input.JSON.readValue(raw,Spec[].class); }
        catch (IOException e) { throw new IllegalArgumentException("RAGDIFF_JUDGES 格式错误，请检查模型列表"); }
        if (specs==null || specs.length<1 || specs.length>4)
            throw new IllegalArgumentException("请配置 1–4 个裁判");
        var names = new HashSet<String>();
        for (var spec : specs) {
            if (spec==null || spec.model()==null || spec.url()==null || !names.add(spec.model().strip()))
                throw new IllegalArgumentException("每个模型需要独立的名称和接口地址");
            var key = spec.apiKeyEnv();
            if (key!=null && (!key.matches("RAGDIFF_[A-Z0-9_]+_API_KEY") || env.getOrDefault(key,"").isBlank()))
                throw new IllegalArgumentException("请检查裁判 apiKeyEnv 指向的 RAGDIFF_*_API_KEY 环境变量");
            clients.add(new ChatJudge(Map.of("RAGDIFF_JUDGE_MODEL",spec.model(),"RAGDIFF_JUDGE_URL",spec.url(),
                    "RAGDIFF_JUDGE_API_KEY",key==null?"":env.get(key))));
            rates.add(new Panel.Rate(spec.inputPerMillion(),spec.outputPerMillion()));
        }
    }

    ChatJudge.Info info() {
        var models=new StringJoiner(" · ");
        var hosts=new StringJoiner(" · ");
        for (var c : clients) {
            models.add(c.info().model());
            hosts.add(c.info().host());
        }
        return new ChatJudge.Info(true,models.toString(),hosts.toString(),"",clients.size());
    }

    Judge create() {
        var peers = new ArrayList<Judge>();
        for (int i=1;i<clients.size();i++)
            peers.add(new Judge("LIVE",clients.get(i).info().model(),clients.get(i),rates.get(i),List.of()));
        return new Judge("LIVE",clients.get(0).info().model(),clients.get(0),rates.get(0),peers);
    }
}
