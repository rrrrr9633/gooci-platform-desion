package com.yanwei.archive.support;

import com.yanwei.archive.web.dto.FillAnchorView;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @ClassName FillOcr
 * @Description 从页图 OCR 抽字母。SVG 只作没有页图时的兜底，不读文档表格
 */
public final class FillOcr {

    private static final Pattern TEXT = Pattern.compile(
            "<text\\b([^>]*)>([^<]*)</text>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR = Pattern.compile("\\b(x|y|transform)=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern VIEW = Pattern.compile(
            "viewBox=\"\\s*([0-9.]+)\\s+([0-9.]+)\\s+([0-9.]+)\\s+([0-9.]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER = Pattern.compile("^(d\\d+|l\\d+|ℓ\\d+|c|l|ds)$", Pattern.CASE_INSENSITIVE);

    private FillOcr() {}

    public static List<FillAnchorView> scan(String imageKind, String imageBody, List<String> cols) {
        Set<String> allow = allow(cols);
        List<FillAnchorView> ocr = letters(FillVision.words(imageKind, imageBody), allow);
        if (!ocr.isEmpty()) return ocr;
        String svg = svgOf(imageKind, imageBody);
        if (svg == null) return List.of();
        double[] box = viewBox(svg);
        List<FillAnchorView> hits = new ArrayList<>();
        Matcher m = TEXT.matcher(svg);
        while (m.find()) {
            String code = normalize(m.group(2));
            if (!accept(code, allow)) continue;
            double[] xy = xy(m.group(1));
            if (xy == null) continue;
            FillAnchorView a = new FillAnchorView();
            a.setCode(code);
            a.setNx(round((xy[0] - box[0]) / box[2] * 100));
            a.setNy(round((xy[1] - box[1]) / box[3] * 100));
            a.setAxis(axisOf(m.group(1)));
            a.setSource("ocr");
            hits.add(a);
        }
        return hits;
    }

    public static List<FillAnchorView> letters(List<FillWord> words, Set<String> allow) {
        if (words == null || words.isEmpty()) return List.of();
        List<FillWord> merged = mergeSplit(words);
        List<FillAnchorView> hits = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (FillWord w : merged) {
            String code = normalize(w.text);
            if (!accept(code, allow)) continue;
            String key = code + "@" + Math.round(w.nx) + "," + Math.round(w.ny);
            if (!seen.add(key)) continue;
            FillAnchorView a = new FillAnchorView();
            a.setCode(code);
            boolean v = "v".equals(w.axis) || (w.axis == null || w.axis.isBlank()) && w.nh > w.nw * 1.35;
            a.setAxis(v ? "v" : "h");
            a.setNx(round(v ? w.nx : w.nx + w.nw / 2.0));
            a.setNy(round(v ? w.ny - w.nh / 2.0 : w.ny));
            a.setSource("ocr");
            hits.add(a);
        }
        return hits;
    }

    public static List<FillAnchorView> letters(List<FillWord> words, List<String> cols) {
        return letters(words, allow(cols));
    }

    static boolean accept(String code, Set<String> allow) {
        if (code == null || code.isBlank()) return false;
        if (!allow.isEmpty()) return allow.contains(code);
        return LETTER.matcher(code).matches();
    }

    private static String svgOf(String kind, String body) {
        if (body == null || body.isBlank()) return null;
        String raw = body.trim();
        if ("svg".equalsIgnoreCase(kind) || raw.startsWith("<svg") || raw.startsWith("<?xml")) return raw;
        if (raw.startsWith("data:image/svg")) {
            int comma = raw.indexOf(',');
            if (comma < 0) return null;
            String payload = raw.substring(comma + 1);
            if (raw.substring(0, comma).contains("base64")) {
                return new String(java.util.Base64.getDecoder().decode(payload), StandardCharsets.UTF_8);
            }
            return URLDecoder.decode(payload, StandardCharsets.UTF_8);
        }
        return null;
    }

    private static double[] viewBox(String svg) {
        Matcher m = VIEW.matcher(svg);
        if (!m.find()) return new double[]{0, 0, 1400, 720};
        return new double[]{
                Double.parseDouble(m.group(1)),
                Double.parseDouble(m.group(2)),
                Double.parseDouble(m.group(3)),
                Double.parseDouble(m.group(4))
        };
    }

    private static double[] xy(String attrs) {
        Double x = null;
        Double y = null;
        Matcher m = ATTR.matcher(attrs);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            if ("x".equals(name)) x = firstNum(m.group(2));
            if ("y".equals(name)) y = firstNum(m.group(2));
        }
        if (x == null || y == null) return null;
        return new double[]{x, y};
    }

    private static String axisOf(String attrs) {
        String low = attrs == null ? "" : attrs.toLowerCase(Locale.ROOT);
        if (low.contains("rotate(-90") || low.contains("rotate(90") || low.contains("rotate(270")) return "v";
        return "h";
    }

    private static List<FillWord> mergeSplit(List<FillWord> words) {
        List<FillWord> ds = new ArrayList<>();
        List<FillWord> nums = new ArrayList<>();
        List<FillWord> rest = new ArrayList<>();
        for (FillWord w : words) {
            String t = w.text == null ? "" : w.text.trim();
            if (t.equalsIgnoreCase("d")) ds.add(w);
            else if (t.matches("[1-7]")) nums.add(w);
            else rest.add(w);
        }
        boolean[] used = new boolean[nums.size()];
        for (FillWord d : ds) {
            int best = -1;
            double bestDist = 8;
            for (int i = 0; i < nums.size(); i++) {
                if (used[i]) continue;
                FillWord n = nums.get(i);
                double dist = Math.hypot(n.nx - d.nx, n.ny - d.ny);
                if (dist < bestDist && dist > 0.3) {
                    bestDist = dist;
                    best = i;
                }
            }
            if (best < 0) {
                rest.add(d);
                continue;
            }
            used[best] = true;
            FillWord n = nums.get(best);
            boolean v = Math.abs(n.ny - d.ny) >= Math.abs(n.nx - d.nx);
            rest.add(new FillWord(
                    "d" + n.text,
                    d.nx,
                    Math.min(d.ny, n.ny),
                    v ? Math.max(d.nw, n.nw) : d.nw + n.nw,
                    v ? Math.abs(d.ny - n.ny) + Math.max(d.nh, n.nh) : Math.max(d.nh, n.nh)
            ));
        }
        for (int i = 0; i < nums.size(); i++) {
            if (!used[i]) rest.add(nums.get(i));
        }
        return rest;
    }

    private static Set<String> allow(List<String> cols) {
        Set<String> set = new LinkedHashSet<>();
        if (cols == null) return set;
        for (String col : cols) {
            String n = normalize(col);
            if (!n.isBlank()) set.add(n);
        }
        return set;
    }

    static String normalize(String raw) {
        if (raw == null) return "";
        String t = raw.replace("ℓ", "l").replace("Ｌ", "L").replace(" ", "").trim();
        if (t.equalsIgnoreCase("d-9W")) return "";
        if (t.equalsIgnoreCase("ds")) return "d3";
        if (t.length() >= 2 && (t.charAt(0) == 'd' || t.charAt(0) == 'D' || t.charAt(0) == 'l' || t.charAt(0) == 'L')) {
            return t.substring(0, 1).toLowerCase(Locale.ROOT) + t.substring(1);
        }
        if (t.equals("C") || t.equals("c")) return "C";
        return t;
    }

    private static Double firstNum(String s) {
        Matcher m = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(s);
        if (!m.find()) return null;
        return Double.parseDouble(m.group(1));
    }

    private static double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
