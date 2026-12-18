package com.yanwei.archive.support;

import com.yanwei.archive.web.dto.FillSaveReq;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @ClassName FillTable
 * @Description 从页图 OCR 字块拼规格表。不读文档里的表格结构
 */
public final class FillTable {

    private static final Pattern SPEC = Pattern.compile("M\\s*\\d+\\s*[x×X＊*]\\s*\\d+", Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER = Pattern.compile("^(d\\d+|l\\d+|ℓ\\d+|c|l)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUM = Pattern.compile("^\\d+(?:\\.\\d+)?$");

    private FillTable() {}

    public static final class Hit {
        public final List<String> cols;
        public final List<FillSaveReq.FillSpecSave> specs;

        public Hit(List<String> cols, List<FillSaveReq.FillSpecSave> specs) {
            this.cols = cols;
            this.specs = specs;
        }
    }

    public static Hit parse(List<FillWord> words, List<String> fallbackCols) {
        List<String> cols = fallbackCols == null || fallbackCols.isEmpty()
                ? List.of("d1", "d2", "d3", "d4", "d5", "d6", "l1", "l2", "l3", "l4", "l5", "l6", "l7", "C", "L")
                : fallbackCols;
        if (words == null || words.isEmpty()) return new Hit(cols, List.of());
        List<List<FillWord>> rows = cluster(words);
        int head = headerRow(rows);
        List<Col> layout = head >= 0 ? colsOf(rows.get(head), cols) : List.of();
        Map<String, FillSaveReq.FillSpecSave> uniq = new LinkedHashMap<>();
        int sort = 10;
        for (int i = 0; i < rows.size(); i++) {
            if (i == head) continue;
            FillSaveReq.FillSpecSave row = dataRow(rows.get(i), layout, cols, sort);
            if (row == null) continue;
            uniq.putIfAbsent(row.getSpec(), row);
            sort += 10;
        }
        List<String> outCols = layout.isEmpty()
                ? cols
                : layout.stream().filter(c -> !c.qty).map(c -> c.code).toList();
        return new Hit(outCols.isEmpty() ? cols : outCols, new ArrayList<>(uniq.values()));
    }

    private static List<List<FillWord>> cluster(List<FillWord> words) {
        List<FillWord> sorted = new ArrayList<>(words);
        sorted.sort(Comparator.comparingDouble((FillWord w) -> w.ny).thenComparingDouble(w -> w.nx));
        List<List<FillWord>> rows = new ArrayList<>();
        for (FillWord w : sorted) {
            if (w.text.isBlank()) continue;
            List<FillWord> last = rows.isEmpty() ? null : rows.get(rows.size() - 1);
            if (last == null || Math.abs(w.ny - meanY(last)) > 1.6) {
                List<FillWord> row = new ArrayList<>();
                row.add(w);
                rows.add(row);
            } else {
                last.add(w);
            }
        }
        for (List<FillWord> row : rows) row.sort(Comparator.comparingDouble(w -> w.nx));
        return rows;
    }

    private static int headerRow(List<List<FillWord>> rows) {
        int best = -1;
        int score = 0;
        for (int i = 0; i < rows.size(); i++) {
            int s = 0;
            for (FillWord w : rows.get(i)) {
                String n = FillOcr.normalize(w.text);
                if (LETTER.matcher(n).matches()) s += 3;
                if (n.contains("规格") || n.equalsIgnoreCase("spec")) s += 4;
                if (n.contains("数量")) s += 2;
            }
            if (s > score) {
                score = s;
                best = i;
            }
        }
        return score >= 6 ? best : -1;
    }

    private record Col(String code, double nx, boolean qty) {}

    private static List<Col> colsOf(List<FillWord> header, List<String> allow) {
        List<Col> cols = new ArrayList<>();
        for (FillWord w : header) {
            String n = FillOcr.normalize(w.text.replace("ℓ", "l"));
            if (n.contains("数量") || n.equalsIgnoreCase("qty")) {
                cols.add(new Col("qty", w.nx, true));
                continue;
            }
            if (n.contains("规格") || n.equalsIgnoreCase("spec")) continue;
            if (!allow.isEmpty() && !allow.contains(n) && !LETTER.matcher(n).matches()) continue;
            if (n.isBlank()) continue;
            cols.add(new Col(n, w.nx, false));
        }
        return cols;
    }

    private static FillSaveReq.FillSpecSave dataRow(List<FillWord> row, List<Col> layout, List<String> cols, int sort) {
        String spec = specOf(row);
        if (spec == null) return null;
        Map<String, String> values = new LinkedHashMap<>();
        int qty = 0;
        List<String> nums = new ArrayList<>();
        for (FillWord w : row) {
            String t = compact(w.text);
            if (SPEC.matcher(t).find() || t.contains("规格")) continue;
            if (!NUM.matcher(t).matches()) continue;
            if (!layout.isEmpty()) {
                Col col = nearest(layout, w.nx);
                if (col == null) continue;
                if (col.qty) qty = (int) Math.round(Double.parseDouble(t));
                else values.put(col.code, t);
            } else {
                nums.add(t);
            }
        }
        if (layout.isEmpty()) {
            for (int i = 0; i < nums.size() && i < cols.size(); i++) values.put(cols.get(i), nums.get(i));
            if (nums.size() == cols.size() + 1) {
                try {
                    qty = Integer.parseInt(nums.get(nums.size() - 1));
                    values.remove(cols.get(cols.size() - 1));
                    for (int i = 0; i < cols.size(); i++) values.put(cols.get(i), nums.get(i));
                } catch (Exception ignored) {
                }
            }
        }
        if (values.isEmpty()) return null;
        FillSaveReq.FillSpecSave s = new FillSaveReq.FillSpecSave();
        s.setSpec(spec);
        s.setQty(qty);
        s.setValues(values);
        s.setSortNo(sort);
        return s;
    }

    private static String specOf(List<FillWord> row) {
        StringBuilder joined = new StringBuilder();
        for (FillWord w : row) joined.append(compact(w.text));
        Matcher m = SPEC.matcher(joined);
        if (m.find()) return m.group().replace(" ", "").replace('x', '×').replace('X', '×').replace('*', '×').replace('＊', '×');
        for (FillWord w : row) {
            Matcher one = SPEC.matcher(compact(w.text));
            if (one.find()) return one.group().replace(" ", "").replace('x', '×').replace('X', '×');
        }
        return null;
    }

    private static Col nearest(List<Col> layout, double nx) {
        Col best = null;
        double dist = 4.5;
        for (Col c : layout) {
            double d = Math.abs(c.nx - nx);
            if (d < dist) {
                dist = d;
                best = c;
            }
        }
        return best;
    }

    private static double meanY(List<FillWord> row) {
        double s = 0;
        for (FillWord w : row) s += w.ny;
        return s / row.size();
    }

    private static String compact(String t) {
        return t == null ? "" : t.replace(" ", "").replace("，", ",").trim();
    }
}
