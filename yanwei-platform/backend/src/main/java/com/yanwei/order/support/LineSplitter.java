package com.yanwei.order.support;

import com.yanwei.order.web.dto.LineView;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @ClassName LineSplitter
 * @Description 把混写单元格拆成图号/规格/材质/标准/热处理。低置信度标黄，不拦导入
 */
public final class LineSplitter {

    private static final Pattern DWG = Pattern.compile("(W\\d+(?:\\.\\d+)?|[A-Z]{1,4}-[A-Za-z0-9._-]+)");
    private static final Pattern SPEC = Pattern.compile("(M\\d+(?:[×xX]\\d+(?:~M?\\d+)?)?|φ\\d+(?:[×xX]\\d+)?|M\\d+~M\\d+)");
    private static final Pattern STD = Pattern.compile("(GB/?T?\\s*\\d+(?:-\\d+)?)");
    private static final Pattern MAT = Pattern.compile("(\\d*[A-Z]?[A-Za-z]*Cr[A-Za-z0-9.-]*|35CrMoA|15CrMoA|1Cr13)");
    private static final Pattern HEAT = Pattern.compile("(调质|正火|磁粉探伤|HB\\s*\\d+(?:~\\d+)?|Ra\\s*[\\d.]+)");
    private static final Pattern QTY = Pattern.compile("(?:×|x|X|数量)\\s*(\\d{1,4})\\s*(?:件)?$");

    private LineSplitter() {
    }

    public static List<LineView> split(String rawText) {
        List<LineView> rows = new ArrayList<>();
        if (rawText == null || rawText.isBlank()) return rows;
        int n = 0;
        for (String line : rawText.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            n++;
            rows.add(parseOne(n, s));
        }
        return rows;
    }

    private static LineView parseOne(int no, String s) {
        LineView row = new LineView();
        row.setLineNo(no);
        row.setQty(1);
        row.setDwgVer("A");
        row.setDwgState("临时");
        String rest = s;

        String dwg = first(DWG, rest);
        if (dwg != null) {
            row.setDwgNo(dwg);
            rest = rest.replace(dwg, " ");
        }
        String spec = first(SPEC, rest);
        if (spec != null) {
            row.setSpec(spec.replace('x', '×').replace('X', '×'));
            rest = rest.replace(spec, " ");
        }
        String std = first(STD, rest);
        if (std != null) rest = rest.replace(std, " ");

        String upgrade = null;
        int up = rest.indexOf("升级");
        if (up >= 0) {
            String after = rest.substring(up + 2);
            upgrade = first(MAT, after);
            if (upgrade != null) rest = rest.replaceFirst("升级", " ").replace(upgrade, " ");
        }
        row.setUpgradeMat(upgrade);

        String mat = first(MAT, rest);
        if (mat != null) {
            row.setMaterial(mat.endsWith("?") ? mat.substring(0, mat.length() - 1) : mat);
            rest = rest.replace(mat, " ");
        }

        List<String> heats = new ArrayList<>();
        Matcher hm = HEAT.matcher(s);
        while (hm.find()) heats.add(hm.group(1).trim());
        if (!heats.isEmpty()) row.setHeat(String.join(" / ", heats));

        Matcher qm = QTY.matcher(s);
        if (qm.find()) row.setQty(Integer.parseInt(qm.group(1)));

        row.setName(guessName(s, dwg));
        int conf = 90;
        if (blank(row.getDwgNo()) || "待确认".equals(row.getDwgNo())) {
            row.setDwgNo(blank(row.getDwgNo()) ? "待确认" : row.getDwgNo());
            conf -= 40;
        }
        if (blank(row.getMaterial()) || s.contains("?")) conf -= 28;
        if (blank(row.getSpec())) conf -= 12;
        if (conf < 20) conf = 20;
        row.setConf(conf);
        if (std != null && blank(row.getHeat())) row.setHeat(std.replace(" ", ""));
        return row;
    }

    private static String guessName(String s, String dwg) {
        if (s.contains("双头") || (dwg != null && dwg.startsWith("W1713"))) return "双头螺柱";
        if (s.contains("螺母")) return "六角头螺母";
        if (s.contains("垫片")) return "垫片";
        if (s.contains("阀杆")) return "阀杆";
        if (s.contains("汽封")) return "汽封圈";
        if (s.contains("挡油")) return "挡油环";
        if (s.contains("法兰")) return "法兰";
        if (s.contains("螺栓") || (dwg != null && dwg.contains("1234"))) return "六角头螺栓";
        return "配件";
    }

    private static String first(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
