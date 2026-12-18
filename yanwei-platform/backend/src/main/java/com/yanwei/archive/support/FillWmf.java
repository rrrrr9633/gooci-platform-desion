package com.yanwei.archive.support;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * @ClassName FillWmf
 * @Description 把文档里抽出的原版 WMF 栅格成页图。走文件自带的画线和字，不另造图
 */
public final class FillWmf {

    private static final int MAX_EDGE = 2200;
    private static final Charset GBK = Charset.forName("GBK");
    private static final Pattern DEG = Pattern.compile("^\\d+\\s*°$");
    private static final String CJK = pickCjk();

    private FillWmf() {}

    public static BufferedImage render(byte[] bytes) {
        Box box = boxOf(bytes);
        if (box == null) return null;
        return draw(bytes, box);
    }

    /** 从图纸自带的字记录抽字母挂点，不走 OCR */
    public static List<FillWord> words(byte[] bytes) {
        Box box = boxOf(bytes);
        if (box == null) return List.of();
        List<Run> runs = runs(bytes, box);
        return group(runs, box);
    }

    private static Box boxOf(byte[] bytes) {
        if (bytes == null || bytes.length < 24) return null;
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (buf.getShort() != 1 || buf.getShort() != 9) return null;
        int winX = 0, winY = 0, extX = 0, extY = 0;
        buf.position(18);
        while (buf.remaining() >= 6) {
            int start = buf.position();
            int size = buf.getInt();
            int func = Short.toUnsignedInt(buf.getShort());
            int end = start + size * 2;
            if (size < 3 || end > bytes.length) break;
            ByteBuffer rec = buf.slice().order(ByteOrder.LITTLE_ENDIAN);
            rec.limit(Math.max(0, end - buf.position()));
            buf.position(end);
            if (func == 0x020B && rec.remaining() >= 4) {
                winY = rec.getShort();
                winX = rec.getShort();
            } else if (func == 0x020C && rec.remaining() >= 4) {
                extY = rec.getShort();
                extX = rec.getShort();
            } else if (func == 0x0000) {
                break;
            }
        }
        int ew = Math.abs(extX) == 0 ? 3894 : Math.abs(extX);
        int eh = Math.abs(extY) == 0 ? 2160 : Math.abs(extY);
        return new Box(winX, winY, ew, eh);
    }

    private static BufferedImage draw(byte[] bytes, Box box) {
        double scale = MAX_EDGE / (double) Math.max(box.ew, box.eh);
        int iw = Math.max(32, (int) Math.round(box.ew * scale));
        int ih = Math.max(32, (int) Math.round(box.eh * scale));
        BufferedImage img = new BufferedImage(iw, ih, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, iw, ih);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(18);
        List<Gdi> objs = new ArrayList<>();
        for (int i = 0; i < 256; i++) objs.add(null);
        Gdi pen = Gdi.pen(Color.BLACK, 1);
        Gdi brush = Gdi.brush(new Color(0, true));
        Gdi font = Gdi.font(14, 0, 134, Color.BLACK);
        Color textColor = Color.BLACK;
        while (buf.remaining() >= 6) {
            int start = buf.position();
            int size = buf.getInt();
            int func = Short.toUnsignedInt(buf.getShort());
            int end = start + size * 2;
            if (size < 3 || end > bytes.length) break;
            ByteBuffer rec = buf.slice().order(ByteOrder.LITTLE_ENDIAN);
            rec.limit(Math.max(0, end - buf.position()));
            buf.position(end);
            switch (func) {
                case 0x02FA -> {
                    rec.getShort();
                    int w = rec.getShort();
                    rec.getShort();
                    put(objs, Gdi.pen(color(rec), Math.max(1, w)));
                }
                case 0x02FC -> {
                    rec.getShort();
                    put(objs, Gdi.brush(color(rec)));
                }
                case 0x02FB -> put(objs, fontOf(rec, textColor));
                case 0x012D -> {
                    int i = Short.toUnsignedInt(rec.getShort());
                    if (i < objs.size() && objs.get(i) != null) {
                        Gdi o = objs.get(i);
                        if (o.kind == 1) pen = o;
                        else if (o.kind == 2) brush = o;
                        else font = o;
                    }
                }
                case 0x01F0 -> {
                    int i = Short.toUnsignedInt(rec.getShort());
                    if (i < objs.size()) objs.set(i, null);
                }
                case 0x0209, 0x013E -> textColor = color(rec);
                case 0x0325, 0x0324 -> poly(g, rec, box, iw, ih, pen, brush, func == 0x0324);
                case 0x041B -> rect(g, rec, box, iw, ih, pen, brush);
                case 0x041F -> pixel(g, rec, box, iw, ih);
                case 0x0A32 -> text(g, rec, box, iw, ih, font, textColor);
                case 0x0000 -> {
                    g.dispose();
                    return img;
                }
                default -> {
                }
            }
        }
        g.dispose();
        return img;
    }

    private static List<Run> runs(byte[] bytes, Box box) {
        List<Run> out = new ArrayList<>();
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(18);
        List<Gdi> objs = new ArrayList<>();
        for (int i = 0; i < 256; i++) objs.add(null);
        Gdi font = Gdi.font(14, 0, 134, Color.BLACK);
        while (buf.remaining() >= 6) {
            int start = buf.position();
            int size = buf.getInt();
            int func = Short.toUnsignedInt(buf.getShort());
            int end = start + size * 2;
            if (size < 3 || end > bytes.length) break;
            ByteBuffer rec = buf.slice().order(ByteOrder.LITTLE_ENDIAN);
            rec.limit(Math.max(0, end - buf.position()));
            buf.position(end);
            switch (func) {
                case 0x02FA -> {
                    rec.getShort();
                    int w = rec.getShort();
                    rec.getShort();
                    put(objs, Gdi.pen(color(rec), Math.max(1, w)));
                }
                case 0x02FC -> {
                    rec.getShort();
                    put(objs, Gdi.brush(color(rec)));
                }
                case 0x02FB -> put(objs, fontOf(rec, Color.BLACK));
                case 0x012D -> {
                    int i = Short.toUnsignedInt(rec.getShort());
                    if (i < objs.size() && objs.get(i) != null && objs.get(i).kind == 3) font = objs.get(i);
                }
                case 0x01F0 -> {
                    int i = Short.toUnsignedInt(rec.getShort());
                    if (i < objs.size()) objs.set(i, null);
                }
                case 0x0A32 -> {
                    Run run = runOf(rec, font);
                    if (run != null) out.add(run);
                }
                case 0x0000 -> {
                    return out;
                }
                default -> {
                }
            }
        }
        return out;
    }

    private static List<FillWord> group(List<Run> runs, Box box) {
        List<Run> marks = new ArrayList<>();
        List<Run> digits = new ArrayList<>();
        List<FillWord> hits = new ArrayList<>();
        for (Run r : runs) {
            if (notLetter(r.text)) continue;
            if (r.text.equalsIgnoreCase("C")) {
                hits.add(word("C", glyph(r), box, false));
                continue;
            }
            if (isOverall(r.text)) {
                hits.add(word("L", glyph(r), box, false));
                continue;
            }
            if (r.text.equalsIgnoreCase("d")) {
                marks.add(r);
                continue;
            }
            if (r.text.length() == 1 && r.text.charAt(0) >= '1' && r.text.charAt(0) <= '7') {
                digits.add(r);
            }
        }
        Set<Run> used = new LinkedHashSet<>();
        for (Run d : marks) {
            Run sub = nearestDigit(d, digits, used);
            if (sub == null) continue;
            used.add(sub);
            hits.add(word("d" + sub.text, glyph(d).union(glyph(sub)), box, Math.abs(d.esc) > 450));
        }
        for (Run n : digits) {
            if (used.contains(n)) continue;
            hits.add(word("l" + n.text, glyph(n), box, false));
        }
        return hits;
    }

    private static Run nearestDigit(Run d, List<Run> digits, Set<Run> used) {
        Run best = null;
        double bestDist = 90;
        for (Run n : digits) {
            if (used.contains(n)) continue;
            double dx = n.x - d.x;
            double dy = n.y - d.y;
            if (Math.abs(dx) > 40) continue;
            if (Math.abs(dy) < 20 || Math.abs(dy) > 120) continue;
            double dist = Math.hypot(dx, dy);
            if (dist < bestDist) {
                bestDist = dist;
                best = n;
            }
        }
        return best;
    }

    /** TA_BASELINE + 旋转后的字形框，坐标仍是窗口单位 */
    private static Rect glyph(Run r) {
        double ascent = Math.max(8, Math.abs(r.size));
        double adv = 0;
        if (r.dx != null) {
            for (int d : r.dx) adv += d;
        }
        if (adv <= 0) adv = ascent * 0.55 * Math.max(1, r.text.length());
        double rad = Math.toRadians(r.esc / 10.0);
        double bx = Math.cos(rad);
        double by = -Math.sin(rad);
        double ax = -Math.sin(rad);
        double ay = -Math.cos(rad);
        double[] xs = {r.x, r.x + bx * adv, r.x + ax * ascent, r.x + bx * adv + ax * ascent};
        double[] ys = {r.y, r.y + by * adv, r.y + ay * ascent, r.y + by * adv + ay * ascent};
        double x0 = xs[0], x1 = xs[0], y0 = ys[0], y1 = ys[0];
        for (int i = 1; i < 4; i++) {
            x0 = Math.min(x0, xs[i]);
            x1 = Math.max(x1, xs[i]);
            y0 = Math.min(y0, ys[i]);
            y1 = Math.max(y1, ys[i]);
        }
        return new Rect(x0, y0, x1, y1);
    }

    private static FillWord word(String code, Rect g, Box box, boolean vertical) {
        double cx = (g.x0 + g.x1) / 2.0;
        double cy = (g.y0 + g.y1) / 2.0;
        double nw = Math.max(0.4, (g.x1 - g.x0) / (double) box.ew * 100);
        double nh = Math.max(0.4, (g.y1 - g.y0) / (double) box.eh * 100);
        return new FillWord(
                code,
                round((cx - box.winX) / (double) box.ew * 100),
                round((cy - box.winY) / (double) box.eh * 100),
                round(nw),
                round(nh),
                vertical ? "v" : "h"
        );
    }

    private static boolean skipDraw(String s) {
        if (s == null || s.isBlank()) return true;
        String t = s.trim();
        if (t.equalsIgnoreCase("d-9W")) return true;
        return t.matches("(?i)[a-z]-\\d+[a-z]+");
    }

    private static boolean notLetter(String s) {
        if (skipDraw(s)) return true;
        String t = s.trim();
        if (DEG.matcher(t).matches() || t.contains("°")) return true;
        return t.matches("\\d+\\.\\d+");
    }

    private static boolean isOverall(String t) {
        return t.startsWith("L") || (t.startsWith("l") && t.length() > 1 && !Character.isDigit(t.charAt(1)));
    }

    private static void poly(Graphics2D g, ByteBuffer rec, Box box, int iw, int ih,
                             Gdi pen, Gdi brush, boolean fill) {
        if (rec.remaining() < 2) return;
        int n = Short.toUnsignedInt(rec.getShort());
        if (n < 2 || rec.remaining() < n * 4) return;
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < n; i++) {
            int x = rec.getShort();
            int y = rec.getShort();
            double px = (x - box.winX) / (double) box.ew * iw;
            double py = (y - box.winY) / (double) box.eh * ih;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        g.setStroke(new BasicStroke(Math.max(1f, (float) (pen.width * iw / (double) box.ew)), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if (fill && brush.color.getAlpha() > 0) {
            g.setColor(brush.color);
            path.closePath();
            g.fill(path);
        }
        g.setColor(pen.color);
        g.draw(path);
    }

    private static void rect(Graphics2D g, ByteBuffer rec, Box box, int iw, int ih,
                             Gdi pen, Gdi brush) {
        if (rec.remaining() < 8) return;
        int b = rec.getShort();
        int r = rec.getShort();
        int t = rec.getShort();
        int l = rec.getShort();
        int x1 = (int) Math.round((l - box.winX) / (double) box.ew * iw);
        int y1 = (int) Math.round((t - box.winY) / (double) box.eh * ih);
        int x2 = (int) Math.round((r - box.winX) / (double) box.ew * iw);
        int y2 = (int) Math.round((b - box.winY) / (double) box.eh * ih);
        int x = Math.min(x1, x2);
        int y = Math.min(y1, y2);
        int w = Math.abs(x2 - x1);
        int h = Math.abs(y2 - y1);
        if (brush.color.getAlpha() > 0) {
            g.setColor(brush.color);
            g.fillRect(x, y, w, h);
        }
        g.setColor(pen.color);
        g.drawRect(x, y, w, h);
    }

    private static void pixel(Graphics2D g, ByteBuffer rec, Box box, int iw, int ih) {
        if (rec.remaining() < 8) return;
        Color c = color(rec);
        int y = rec.getShort();
        int x = rec.getShort();
        int px = (int) Math.round((x - box.winX) / (double) box.ew * iw);
        int py = (int) Math.round((y - box.winY) / (double) box.eh * ih);
        g.setColor(c.getRGB() == 0 ? Color.BLACK : c);
        g.fillRect(px, py, 2, 2);
    }

    private static void text(Graphics2D g, ByteBuffer rec, Box box, int iw, int ih,
                             Gdi font, Color textColor) {
        Run run = runOf(rec, font);
        if (run == null || skipDraw(run.text)) return;
        double px = (run.x - box.winX) / (double) box.ew * iw;
        double py = (run.y - box.winY) / (double) box.eh * ih;
        int size = Math.max(10, (int) Math.round(Math.abs(run.size) * ih / (double) box.eh));
        g.setFont(new Font(CJK, Font.PLAIN, size));
        g.setColor(textColor.getRGB() == 0 ? Color.BLACK : textColor);
        AffineTransform old = g.getTransform();
        if (run.esc != 0) {
            g.rotate(Math.toRadians(-run.esc / 10.0), px, py);
        }
        if (run.dx == null || run.text.length() <= 1) {
            g.drawString(run.text, (float) px, (float) py);
        } else {
            float x = (float) px;
            int bi = 0;
            for (int i = 0; i < run.text.length(); i++) {
                String ch = run.text.substring(i, i + 1);
                g.drawString(ch, x, (float) py);
                int nbytes = ch.getBytes(GBK).length;
                int adv = 0;
                for (int k = 0; k < nbytes && run.dx != null && bi < run.dx.length; k++, bi++) {
                    adv += run.dx[bi];
                }
                x += (float) (adv * iw / (double) box.ew);
            }
        }
        g.setTransform(old);
    }

    private static Run runOf(ByteBuffer rec, Gdi font) {
        if (rec.remaining() < 8) return null;
        int y = rec.getShort();
        int x = rec.getShort();
        int count = Short.toUnsignedInt(rec.getShort());
        int opt = Short.toUnsignedInt(rec.getShort());
        if ((opt & 0x0006) != 0 && rec.remaining() >= 8) rec.position(rec.position() + 8);
        byte[] raw = new byte[Math.min(count, rec.remaining())];
        rec.get(raw);
        if ((count % 2) == 1 && rec.remaining() >= 1) rec.get();
        int[] dx = null;
        if (count > 0 && rec.remaining() >= count * 2) {
            dx = new int[count];
            for (int i = 0; i < count; i++) dx[i] = rec.getShort();
        }
        String s = new String(raw, GBK).trim();
        if (s.isBlank()) return null;
        return new Run(s, x, y, font.esc, font.size, dx);
    }

    private static Gdi fontOf(ByteBuffer rec, Color c) {
        if (rec.remaining() < 2) return Gdi.font(14, 0, 134, c);
        int h = rec.getShort();
        if (rec.remaining() >= 2) rec.getShort();
        int esc = rec.remaining() >= 2 ? rec.getShort() : 0;
        int charset = 134;
        if (rec.remaining() >= 8) {
            rec.getShort();
            rec.getShort();
            rec.get();
            rec.get();
            rec.get();
            charset = rec.get() & 0xff;
        }
        return Gdi.font(h == 0 ? 14 : h, esc, charset, c);
    }

    private static Color color(ByteBuffer rec) {
        if (rec.remaining() < 4) return Color.BLACK;
        int v = rec.getInt();
        return new Color(v & 0xff, (v >> 8) & 0xff, (v >> 16) & 0xff);
    }

    private static void put(List<Gdi> objs, Gdi gdi) {
        for (int i = 0; i < objs.size(); i++) {
            if (objs.get(i) == null) {
                objs.set(i, gdi);
                return;
            }
        }
        objs.add(gdi);
    }

    private static String pickCjk() {
        Set<String> have = Set.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        for (String n : List.of("Songti SC", "STSong", "SimSun", "PingFang SC", "Serif")) {
            if (have.contains(n)) return n;
        }
        return Font.SERIF;
    }

    private static double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private record Box(int winX, int winY, int ew, int eh) {}

    private record Rect(double x0, double y0, double x1, double y1) {
        Rect union(Rect o) {
            return new Rect(Math.min(x0, o.x0), Math.min(y0, o.y0), Math.max(x1, o.x1), Math.max(y1, o.y1));
        }
    }

    private record Run(String text, int x, int y, int esc, int size, int[] dx) {}

    private record Gdi(int kind, Color color, int width, int size, int esc, int charset) {
        static Gdi pen(Color c, int w) { return new Gdi(1, c, w, 0, 0, 0); }
        static Gdi brush(Color c) { return new Gdi(2, c, 0, 0, 0, 0); }
        static Gdi font(int size, int esc, int charset, Color c) { return new Gdi(3, c, 0, size, esc, charset); }
    }
}
