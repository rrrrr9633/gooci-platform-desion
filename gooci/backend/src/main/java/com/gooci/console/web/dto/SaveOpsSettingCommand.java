package com.gooci.console.web.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.gooci.console.common.BusinessException;

import java.io.IOException;

@JsonDeserialize(using = SaveOpsSettingCommand.Reader.class)
public record SaveOpsSettingCommand(String paramKey, JsonNode values, boolean confirm) {
    public static final class Reader extends JsonDeserializer<SaveOpsSettingCommand> {
        @Override
        public SaveOpsSettingCommand deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode body = SettingInput.read(parser, 3);
            if (!body.path("paramKey").isTextual() || !body.path("values").isObject()) {
                throw new BusinessException("请提交参数编码和完整的参数值对象");
            }
            return new SaveOpsSettingCommand(body.get("paramKey").textValue(), body.get("values"), true);
        }
    }
}

// 仅平台参数禁止重复字段、尾随内容和标量自动转换，不改变其他接口的 Jackson 配置。
final class SettingInput {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    static JsonNode read(JsonParser parser, int size) throws IOException {
        JsonNode body = JSON.readTree(parser);
        if (!body.isObject() || body.size() != size || !body.path("confirm").isBoolean()
                || !body.path("confirm").booleanValue()) {
            throw new BusinessException("平台参数请求字段不正确或未二次确认");
        }
        return body;
    }
}
