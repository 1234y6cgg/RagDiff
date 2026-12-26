package dev.ragdiff;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import java.io.IOException;
import java.io.InputStream;

final class Input {
    static final int LIMIT = 5 * 1024 * 1024;
    static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(LogicalType.Textual, config -> {
                for (var shape : new CoercionInputShape[]{CoercionInputShape.Integer,
                        CoercionInputShape.Float, CoercionInputShape.Boolean}) {
                    config.setCoercion(shape, CoercionAction.Fail);
                }
            }).build();

    private Input() {}

    static Experiment read(InputStream input) throws IOException {
        return read(input, Experiment.class);
    }

    static <T> T read(InputStream input, Class<T> type) throws IOException {
        byte[] bytes = input.readNBytes(LIMIT + 1);
        if (bytes.length > LIMIT) throw new IllegalArgumentException("文件超过 5 MiB");
        T experiment;
        try {
            experiment = JSON.readValue(bytes, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            var location = ex.getLocation();
            String at = location == null ? "" : "（行 " + location.getLineNr() + "，列 " + location.getColumnNr() + "）";
            throw new IllegalArgumentException("JSON 格式或字段类型错误" + at + "，请对照示例检查字段名、必填项及重复键");
        }
        if (experiment == null) throw new IllegalArgumentException("缺少实验数据");
        return experiment;
    }
}
