package com.gooci.console.service;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.gooci.console.common.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import static com.gooci.console.service.SkillLibrary.require;

/** Same parser and content checks for uploads, sandbox output and persisted bytes. */
final class ExchangeCodec {
    static final int MAX = 262144;
    static final int REQUEST = 1500000;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24).maxNumberLength(128)
                    .maxNameLength(256).maxStringLength(400000).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static JsonNode parse(String text) {
        try { return JSON.readTree(text); }
        catch (Exception invalid) { throw new BusinessException("JSON 格式无效"); }
    }
    static String json(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (Exception invalid) { throw new BusinessException("无法编码"); }
    }
    static void fields(JsonNode obj, String... allowed) {
        require(obj!=null && obj.isObject(),"需要对象参数");
        var names=Set.of(allowed);
        obj.fieldNames().forEachRemaining(k->require(names.contains(k),"包含未允许的字段"));
    }
    static String text(JsonNode node,String key) {
        String v=node.path(key).textValue();
        require(v!=null && !v.isBlank(),"缺少文本参数");
        return v;
    }
    static UUID uuid(String value) {
        try {
            UUID id=UUID.fromString(value);
            require(id.toString().equalsIgnoreCase(value),"标识不规范");
            return id;
        } catch(IllegalArgumentException ex) { throw new BusinessException("标识无效"); }
    }
    static String utf8(byte[] bytes) {
        try {return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();}
        catch(Exception invalid) {throw new BusinessException("只接受 UTF-8");}
    }
    static String hash(byte[] bytes) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception ex) {throw new IllegalStateException();}
    }
    record Blob(String name,byte[] bytes,String mime,String sha) {}
    static Blob decode(JsonNode f) {
        fields(f,"name","base64");
        String encoded=text(f,"base64");
        require(encoded.length()<=349528,"单文件超过 256 KiB");
        byte[] bytes;
        try { bytes=Base64.getDecoder().decode(encoded); }
        catch(IllegalArgumentException e) { throw new BusinessException("Base64 无效"); }
        require(Base64.getEncoder().encodeToString(bytes).equals(encoded),"Base64 不规范");
        return check(text(f,"name"),bytes);
    }
    private static final Pattern ACTIVE=Pattern.compile("(?i)<\\s*[/!?a-z]|javascript\\s*:|data\\s*:\\s*text/html|^\\s*(?:#!|%PDF|MZ|PK\\x03)");
    static Blob check(String name,byte[] bytes) {
        require(bytes.length>0 && bytes.length<=MAX && name.length()<=100
                && name.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N} _()-]*\\.(txt|md|json|csv)")
                && !name.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9]) *\\..+"),"文件名、大小或类型无效");
        String content=utf8(bytes);
        require(!content.isBlank() && content.codePoints().noneMatch(c->Character.getType(c)==Character.FORMAT
                || (Character.isISOControl(c) && c!='\n' && c!='\r' && c!='\t'))
                && !ACTIVE.matcher(content).find(),"文件含不支持的内容");
        String mime="text/plain";
        if(name.endsWith(".json")) {
            require(parse(content).isContainerNode(),"JSON 文件需要对象或数组");
            mime="application/json";
        } else if(name.endsWith(".csv")) {
            // Restricted CSV dialect: disallow quoted/multi-line fields and spreadsheet formulas.
            require(content.indexOf('"')<0 && content.indexOf(';')<0 && content.indexOf('\t')<0,"仅接受简单逗号分隔 CSV");
            int columns=0;
            for(String line:content.lines().toList()) {
                var cells=line.split(",",-1);
                if(columns==0) columns=cells.length;
                require(cells.length==columns && columns<=128,"CSV 列数无效");
                for(String cell:cells) {
                    String value=java.text.Normalizer.normalize(cell,java.text.Normalizer.Form.NFKC).stripLeading();
                    require(value.isEmpty() || "=+-@".indexOf(value.charAt(0))<0 || value.matches("-?[0-9]+(?:\\.[0-9]+)?"),"CSV 公式禁止");
                }
            }
            mime="text/csv";
        }
        return new Blob(name,bytes,mime,hash(bytes));
    }
    private ExchangeCodec() {}
}
