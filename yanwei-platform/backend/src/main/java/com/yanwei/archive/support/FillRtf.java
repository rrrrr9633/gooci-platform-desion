package com.yanwei.archive.support;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @ClassName FillRtf
 * @Description 从 RTF / 另存为 .doc 的文件里抽出内嵌图，栅格成页图。不读表格域
 */
public final class FillRtf {

    private static final Pattern PNG = Pattern.compile("89504e47.*?49454e44ae426082", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern WMF = Pattern.compile(
            "\\\\wmetafile8\\\\bliptag\\d+(?:\\\\blipupi\\d+)?\\{\\\\\\*\\\\blipuid [0-9a-fA-F]+\\}",
            Pattern.CASE_INSENSITIVE);

    private FillRtf() {}

    public static List<FillPages.Page> pages(byte[] bytes) {
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        Map<String, FillPages.Page> uniq = new LinkedHashMap<>();
        Matcher png = PNG.matcher(raw);
        while (png.find()) {
            byte[] blob = hex(raw.substring(png.start(), png.end()));
            FillPages.Page page = FillPages.pageOfBlob(".png", blob);
            if (page != null && page.width >= 200 && page.height >= 120) {
                uniq.putIfAbsent(key(blob), page);
            }
        }
        Matcher wmf = WMF.matcher(raw);
        while (wmf.find()) {
            int i = wmf.end();
            while (i < raw.length() && (raw.charAt(i) == '\r' || raw.charAt(i) == '\n' || raw.charAt(i) == ' ')) i++;
            int j = i;
            while (j < raw.length() && raw.charAt(j) != '}') j++;
            byte[] blob = hex(raw.substring(i, j));
            FillPages.Page page = FillPages.pageOfBlob(".wmf", blob);
            if (page != null) uniq.putIfAbsent(key(blob), page);
        }
        return new ArrayList<>(uniq.values());
    }

    private static byte[] hex(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) sb.append(c);
        }
        if (sb.length() % 2 == 1) sb.setLength(sb.length() - 1);
        int n = sb.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(sb.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String key(byte[] data) {
        int n = Math.min(data.length, 48);
        StringBuilder sb = new StringBuilder();
        sb.append(data.length).append(':');
        for (int i = 0; i < n; i++) sb.append(String.format("%02x", data[i]));
        return sb.toString();
    }
}
