package com.gooci.console.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.common.BusinessException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 平台参数的输入、存储和运行时读取使用同一组字段及取值限制。 */
public enum PlatformSetting {
    CODING("PLT-CODING", "单据编码规则", "仅保存规则。现有员工和设备编码沿用各自规则，不修改已有编码。",
            "统一为\\s*前缀\\s*\\+\\s*日期段\\s*[(（](\\d+)[)）]\\s*\\+\\s*流水\\s*[(（](\\d+)[)）]",
            List.of(6, 3),
            new Field("dateFormat", "日期格式", "", 6, 8, List.of(new Option(6, "yyMMdd"), new Option(8, "yyyyMMdd"))),
            new Field("serialDigits", "流水位数", "位", 1, 9)),
    UPLOAD("PLT-UPLOAD", "文件上传上限", "限制证照上传和员工、设备导入的单文件大小；仍受容器限制（默认单文件 4 MB、请求 8 MB）和证照 4 MB 限制。租户容量仅记录。",
            "单文件\\s*(\\d+)\\s*MB\\s*·\\s*单租户\\s*(\\d+)\\s*GB",
            List.of(50, 50), new Field("fileMb", "单文件上限", "MB", 1, 1024),
            new Field("tenantGb", "租户容量", "GB", 1, 102400)),
    LOGIN("PLT-LOGIN", "登录失败策略", "平台和租户账号连续密码错误达到阈值后临时锁定。仅当前实例计数，成功或重启清零；已锁定账号沿用原解锁时间。",
            "连续\\s*(\\d+)\\s*次失败锁\\s*(\\d+)\\s*分钟",
            List.of(5, 30), new Field("maxFailures", "连续失败阈值", "次", 1, 20),
            new Field("lockMinutes", "锁定时间", "分钟", 1, 1440)),
    SESSION("PLT-SESSION", "会话有效期", "Web 小时数用于平台和租户新签发的登录令牌，已有令牌不变。移动端天数仅记录。",
            "Web\\s*(\\d+)\\s*小时\\s*·\\s*移动端\\s*(\\d+)\\s*天",
            List.of(8, 30), new Field("webHours", "Web 有效期", "小时", 1, 720),
            new Field("mobileDays", "移动端有效期", "天", 1, 365)),
    AI_QUOTA("PLT-AIQUOTA", "AI 模型用量上限", "仅记录单租户月额度，未接入模型计量、限流或降级。",
            "单租户\\s*(\\d+)\\s*万\\s*Token\\s*/\\s*月",
            List.of(500), new Field("monthlyWanTokens", "租户月额度", "万 Token/月", 1, 1000000));

    public record Option(int value, String label) {}
    public record Field(String key, String label, String unit, int min, int max, List<Option> options) {
        Field(String key, String label, String unit, int min, int max) {
            this(key, label, unit, min, max, List.of());
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    public final String key;
    public final String title;
    public final String description;
    public final List<Field> fields;
    private final Pattern legacy;
    private final List<Integer> initial;

    PlatformSetting(String key, String title, String description, String pattern, List<Integer> initial, Field... fields) {
        this.key = key;
        this.title = title;
        this.description = description;
        this.fields = List.of(fields);
        this.legacy = Pattern.compile(pattern);
        this.initial = initial;
    }

    public static PlatformSetting of(String key) {
        for (PlatformSetting item : values()) {
            if (item.key.equals(key)) return item;
        }
        throw new BusinessException("未知平台参数");
    }

    public String initialJson() {
        var node = JSON.createObjectNode();
        for (int i = 0; i < fields.size(); i++) node.put(fields.get(i).key(), initial.get(i));
        return encode(validate(node));
    }

    public Map<String, Integer> validate(JsonNode node) {
        if (node == null || !node.isObject() || node.size() != fields.size()) {
            throw new BusinessException(title + "：必须提交完整且无额外字段的数字对象");
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Field field : fields) {
            JsonNode n = node.path(field.key());
            if (!n.isIntegralNumber() || !n.canConvertToInt()) {
                throw new BusinessException(field.label() + "必须是整数");
            }
            int v = n.intValue();
            if (!field.options().isEmpty() && field.options().stream().noneMatch(o -> o.value() == v)) {
                throw new BusinessException(field.label() + "不在可选范围内");
            }
            if (v < field.min() || v > field.max()) {
                throw new BusinessException(field.label() + "应在 " + field.min() + " 至 " + field.max() + " 之间");
            }
            result.put(field.key(), v);
        }
        return result;
    }

    public Map<String, Integer> decode(String raw) {
        String text = raw == null ? "" : raw.strip();
        try {
            if (text.startsWith("{")) return validate(JSON.readTree(text));
            Matcher m = legacy.matcher(text);
            if (m.matches()) {
                var node = JSON.createObjectNode();
                for (int i = 0; i < fields.size(); i++) node.put(fields.get(i).key(), Integer.parseInt(m.group(i + 1)));
                return validate(node);
            }
        } catch (JsonProcessingException | NumberFormatException | BusinessException e) {
            throw invalidStored();
        }
        throw invalidStored();
    }

    private BusinessException invalidStored() {
        return new BusinessException(key + " 的存量值无法解析或超出范围，已保留原值，请核对后再操作");
    }

    public static String encode(Map<String, Integer> values) {
        String text = JSON.valueToTree(values).toString();
        if (text.length() > 200) throw new BusinessException("平台参数超过 200 字符");
        return text;
    }
}
