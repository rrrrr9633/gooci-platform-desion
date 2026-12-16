package com.gooci.console.web.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.gooci.console.common.BusinessException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@JsonDeserialize(using = RestoreOpsSettingsCommand.Reader.class)
public record RestoreOpsSettingsCommand(List<String> keys, boolean confirm) {
    public static final class Reader extends JsonDeserializer<RestoreOpsSettingsCommand> {
        @Override
        public RestoreOpsSettingsCommand deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode keys = SettingInput.read(parser, 2).path("keys");
            if (!keys.isArray() || keys.isEmpty()) throw new BusinessException("请选择要恢复的参数");
            List<String> selected = new ArrayList<>();
            for (JsonNode key : keys) {
                if (!key.isTextual()) throw new BusinessException("参数编码必须是字符串");
                selected.add(key.textValue());
            }
            return new RestoreOpsSettingsCommand(List.copyOf(selected), true);
        }
    }
}
