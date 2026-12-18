package com.yanwei.archive.support;

import com.yanwei.archive.web.dto.FillAnchorView;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * @ClassName FillVision
 * @Description 页图 OCR。优先本机 Vision / tesseract，没有引擎就空列表
 */
public final class FillVision {

    private FillVision() {}

    public static List<FillAnchorView> scan(String imageKind, String imageBody, Set<String> allow) {
        return FillOcr.letters(words(imageKind, imageBody), allow);
    }

    public static List<FillWord> words(String imageKind, String imageBody) {
        Decoded img = decode(imageKind, imageBody);
        if (img == null) return List.of();
        try {
            Path tmp = Files.createTempFile("yanwei-fill-", img.ext);
            Files.write(tmp, img.bytes);
            try {
                List<FillWord> hits = fromVision(tmp);
                if (!hits.isEmpty()) return hits;
                return fromTesseract(tmp, img.bytes);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<FillWord> fromVision(Path image) throws Exception {
        Path bin = binary();
        if (bin == null) return List.of();
        String out = run(List.of(bin.toString(), image.toAbsolutePath().toString()), 40);
        List<FillWord> hits = new ArrayList<>();
        for (String line : out.split("\n")) {
            String[] p = line.trim().split("\t");
            if (p.length < 5) continue;
            String text = p[0].replace(" ", "");
            if (text.isBlank()) continue;
            double x = Double.parseDouble(p[1]);
            double y = Double.parseDouble(p[2]);
            double w = Double.parseDouble(p[3]);
            double h = Double.parseDouble(p[4]);
            hits.add(new FillWord(
                    text,
                    round((x + w / 2) * 100),
                    round((1 - y - h / 2) * 100),
                    round(w * 100),
                    round(h * 100)
            ));
        }
        return hits;
    }

    private static List<FillWord> fromTesseract(Path image, byte[] bytes) throws Exception {
        if (!hasCmd("tesseract")) return List.of();
        String out = run(List.of("tesseract", image.toAbsolutePath().toString(), "stdout", "tsv", "-l", "eng+chi_sim"), 40);
        BufferedImage pic = ImageIO.read(new ByteArrayInputStream(bytes));
        if (pic == null) return List.of();
        double iw = pic.getWidth();
        double ih = pic.getHeight();
        List<FillWord> hits = new ArrayList<>();
        String[] lines = out.split("\n");
        for (int i = 1; i < lines.length; i++) {
            String[] p = lines[i].split("\t");
            if (p.length < 12) continue;
            String text = p[11] == null ? "" : p[11].replace(" ", "");
            if (text.isBlank() || text.equals("-1")) continue;
            double left = Double.parseDouble(p[6]);
            double top = Double.parseDouble(p[7]);
            double w = Double.parseDouble(p[8]);
            double h = Double.parseDouble(p[9]);
            hits.add(new FillWord(
                    text,
                    round((left + w / 2) / iw * 100),
                    round((top + h / 2) / ih * 100),
                    round(w / iw * 100),
                    round(h / ih * 100)
            ));
        }
        return hits;
    }

    private static volatile boolean visionTried;
    private static volatile Path visionBin;

    private static Path binary() throws Exception {
        if (visionBin != null) return visionBin;
        if (visionTried) return null;
        visionTried = true;
        Path bin = Path.of(System.getProperty("java.io.tmpdir"), "yanwei-fill-ocr");
        if (Files.isExecutable(bin) && Files.size(bin) > 0) {
            visionBin = bin;
            return bin;
        }
        if (!hasCmd("swiftc")) return null;
        Path script = scriptFile();
        if (script == null) return null;
        List<String> cmd = new ArrayList<>();
        cmd.add("swiftc");
        cmd.add("-O");
        cmd.add("-o");
        cmd.add(bin.toString());
        cmd.add(script.toString());
        String sdk = xcrunSdk();
        if (!sdk.isBlank()) {
            cmd.add("-sdk");
            cmd.add(sdk);
        }
        run(cmd, 90);
        if (!Files.isExecutable(bin) || Files.size(bin) == 0) return null;
        visionBin = bin;
        return bin;
    }

    private static String xcrunSdk() {
        try {
            String out = run(List.of("xcrun", "--sdk", "macosx", "--show-sdk-path"), 8);
            return out == null ? "" : out.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static Path scriptFile() throws Exception {
        try (InputStream in = FillVision.class.getResourceAsStream("/ocr/FillVision.swift")) {
            if (in == null) return null;
            Path out = Path.of(System.getProperty("java.io.tmpdir"), "yanwei-FillVision.swift");
            Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            return out;
        }
    }

    private static String run(List<String> cmd, int sec) throws Exception {
        Path log = Files.createTempFile("yanwei-ocr-", ".out");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(log.toFile());
            Process p = pb.start();
            boolean ok = p.waitFor(sec, TimeUnit.SECONDS);
            if (!ok) {
                p.destroyForcibly();
                return "";
            }
            if (p.exitValue() != 0 && !cmd.get(0).equals("which") && !cmd.get(0).equals("xcrun")) return "";
            return Files.readString(log, StandardCharsets.UTF_8);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static boolean hasCmd(String name) {
        try {
            String out = run(List.of("which", name), 3);
            return out != null && !out.isBlank() && !out.contains("not found");
        } catch (Exception e) {
            return false;
        }
    }

    private static Decoded decode(String kind, String body) {
        if (body == null || body.isBlank()) return null;
        String raw = body.trim();
        if (raw.startsWith("<svg") || raw.startsWith("<?xml") || "svg".equalsIgnoreCase(kind)) return null;
        if (raw.startsWith("data:image/svg")) return null;
        if (!raw.startsWith("data:image")) return null;
        int comma = raw.indexOf(',');
        if (comma < 0) return null;
        String meta = raw.substring(0, comma).toLowerCase(Locale.ROOT);
        String payload = raw.substring(comma + 1);
        byte[] bytes;
        try {
            if (meta.contains("base64")) bytes = Base64.getDecoder().decode(payload);
            else bytes = URLDecoder.decode(payload, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
        String ext = meta.contains("png") ? ".png" : ".jpg";
        return new Decoded(bytes, ext);
    }

    private static double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private record Decoded(byte[] bytes, String ext) {}
}
