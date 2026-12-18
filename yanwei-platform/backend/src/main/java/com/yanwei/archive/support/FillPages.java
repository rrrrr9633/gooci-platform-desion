package com.yanwei.archive.support;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * @ClassName FillPages
 * @Description 文档先出页图。不读 Word/PDF 表格结构，后面字母和规格都走 OCR
 */
public final class FillPages {

    private static final int MAX_EDGE = 2200;

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private FillPages() {}

    public static final class Page {
        public final String kind;
        public final String body;
        public final int width;
        public final int height;
        public final List<FillWord> words;

        public Page(String kind, String body, int width, int height) {
            this(kind, body, width, height, List.of());
        }

        public Page(String kind, String body, int width, int height, List<FillWord> words) {
            this.kind = kind;
            this.body = body;
            this.width = width;
            this.height = height;
            this.words = words == null ? List.of() : words;
        }
    }

    public static List<Page> from(String name, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return List.of();
        String ext = ext(name);
        if (isPdf(bytes, ext)) return pdf(bytes);
        if (isWmf(bytes) || "wmf".equals(ext) || "emf".equals(ext)) {
            Page wmf = rasterWmf(bytes);
            return wmf == null ? List.of() : List.of(wmf);
        }
        if (isRaster(bytes, ext)) {
            Page page = rasterBytes(bytes);
            return page == null ? List.of() : List.of(page);
        }
        if (isZip(bytes) || "docx".equals(ext)) {
            List<Page> media = docxMedia(bytes);
            byte[] pdf = sofficePdf(name, bytes, ext);
            if (pdf != null) {
                List<Page> pages = pdf(pdf);
                if (!pages.isEmpty()) return pages;
            }
            if (!media.isEmpty()) return media;
            return nativePreview(name, bytes, ext);
        }
        if (isRtf(bytes) || "doc".equals(ext) || "rtf".equals(ext)) {
            List<Page> picts = FillRtf.pages(bytes);
            if (!picts.isEmpty()) return picts;
            byte[] pdf = sofficePdf(name, bytes, ext);
            if (pdf != null) {
                List<Page> pages = pdf(pdf);
                if (!pages.isEmpty()) return pages;
            }
            return nativePreview(name, bytes, ext);
        }
        byte[] pdf = sofficePdf(name, bytes, ext);
        if (pdf != null) {
            List<Page> pages = pdf(pdf);
            if (!pages.isEmpty()) return pages;
        }
        List<Page> nativePages = nativePreview(name, bytes, ext);
        if (!nativePages.isEmpty()) return nativePages;
        Page page = rasterBytes(bytes);
        return page == null ? List.of() : List.of(page);
    }

    public static String resourceDataUrl(String path) {
        if (path == null || path.isBlank()) return "";
        String loc = path.startsWith("/") ? path : "/" + path;
        try (InputStream in = FillPages.class.getResourceAsStream(loc)) {
            if (in == null) return "";
            byte[] bytes = in.readAllBytes();
            String low = loc.toLowerCase(Locale.ROOT);
            Page page = null;
            if (low.endsWith(".wmf") || isWmf(bytes)) page = rasterWmf(bytes);
            if (page == null) page = rasterBytes(bytes);
            if (page != null) return page.body;
            String mime = low.endsWith(".png") ? "png" : "jpeg";
            return "data:image/" + mime + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes);
        } catch (Exception e) {
            return "";
        }
    }

    static Page ofImage(BufferedImage img) {
        if (img == null) return null;
        BufferedImage scaled = scale(img, MAX_EDGE);
        String body = jpeg(scaled);
        if (body.isBlank()) return null;
        return new Page("jpeg", body, scaled.getWidth(), scaled.getHeight(), List.of());
    }

    static Page ofImage(BufferedImage img, List<FillWord> words) {
        Page page = ofImage(img);
        if (page == null) return null;
        return new Page(page.kind, page.body, page.width, page.height, words);
    }

    static Page rasterBytes(byte[] bytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            return ofImage(img);
        } catch (Exception e) {
            return null;
        }
    }

    static Page rasterWmf(byte[] bytes) {
        try {
            BufferedImage drawn = FillWmf.render(bytes);
            Page page = ofImage(drawn, FillWmf.words(bytes));
            if (page != null) return page;
        } catch (Exception ignored) {
        }
        return dibOf(bytes);
    }

    private static Page dibOf(byte[] wmf) {
        try {
            ByteBuffer buf = java.nio.ByteBuffer.wrap(wmf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            if (wmf.length < 18) return null;
            buf.position(18);
            while (buf.remaining() >= 6) {
                int start = buf.position();
                int size = buf.getInt();
                int func = Short.toUnsignedInt(buf.getShort());
                int end = start + size * 2;
                if (size < 3 || end > wmf.length) break;
                if (func == 0x0F43 || func == 0x0B41 || func == 0x0940) {
                    byte[] rec = java.util.Arrays.copyOfRange(wmf, buf.position(), end);
                    int bih = indexOf(rec, new byte[]{0x28, 0, 0, 0});
                    if (bih >= 0 && bih + 16 <= rec.length) {
                        int w = java.nio.ByteBuffer.wrap(rec, bih + 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                        int h = Math.abs(java.nio.ByteBuffer.wrap(rec, bih + 8, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
                        if (w < 200 || h < 120) {
                            buf.position(end);
                            continue;
                        }
                        byte[] dib = java.util.Arrays.copyOfRange(rec, bih, rec.length);
                        ByteArrayOutputStream bmp = new ByteArrayOutputStream();
                        bmp.write(new byte[]{'B', 'M', 0, 0, 0, 0, 0, 0, 0, 0, 54, 0, 0, 0});
                        bmp.write(dib);
                        byte[] file = bmp.toByteArray();
                        int len = file.length;
                        file[2] = (byte) (len);
                        file[3] = (byte) (len >> 8);
                        file[4] = (byte) (len >> 16);
                        file[5] = (byte) (len >> 24);
                        return rasterBytes(file);
                    }
                }
                buf.position(end);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int indexOf(byte[] src, byte[] n) {
        outer:
        for (int i = 0; i + n.length <= src.length; i++) {
            for (int j = 0; j < n.length; j++) if (src[i + j] != n[j]) continue outer;
            return i;
        }
        return -1;
    }

    static Page pageOfBlob(String name, byte[] data) {
        if (data == null || data.length < 32) return null;
        String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (low.endsWith(".wmf") || low.endsWith(".emf") || isWmf(data)) return rasterWmf(data);
        return rasterBytes(data);
    }

    private static List<Page> pdf(byte[] bytes) {
        List<Page> swift = FillPdf.pages(bytes);
        if (!swift.isEmpty()) return swift;
        return nativePreview("doc.pdf", bytes, "pdf");
    }

    private static List<Page> nativePreview(String name, byte[] bytes, String ext) {
        Path in = null;
        Path dir = null;
        try {
            String useExt = ext == null || ext.isBlank() ? "bin" : ext;
            in = Files.createTempFile("yanwei-fill-", "." + useExt);
            dir = Files.createTempDirectory("yanwei-ql-");
            Files.write(in, bytes);
            run(List.of("/usr/bin/qlmanage", "-t", "-s", String.valueOf(MAX_EDGE), "-o", dir.toString(), in.toString()), 25);
            Page page = firstImage(dir);
            return page == null ? List.of() : List.of(page);
        } catch (Exception e) {
            return List.of();
        } finally {
            deleteTree(in, dir);
        }
    }

    private static List<Page> docxMedia(byte[] bytes) {
        Map<String, Page> uniq = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (!name.startsWith("word/media/")) continue;
                byte[] data = zip.readAllBytes();
                Page page = pageOfBlob(name, data);
                if (page != null) uniq.putIfAbsent(key(data), page);
            }
        } catch (Exception e) {
            return List.of();
        }
        return new ArrayList<>(uniq.values());
    }

    private static byte[] sofficePdf(String name, byte[] bytes, String ext) {
        String bin = soffice();
        if (bin == null) return null;
        String useExt = ext.isBlank() ? "doc" : ext;
        Path in = null;
        Path dir = null;
        try {
            in = Files.createTempFile("yanwei-fill-", "." + useExt);
            Files.write(in, bytes);
            dir = Files.createTempDirectory("yanwei-fill-pdf-");
            ProcessBuilder pb = new ProcessBuilder(
                    bin, "--headless", "--norestore", "--nolockcheck",
                    "--convert-to", "pdf", "--outdir", dir.toString(), in.toString());
            pb.environment().put("SAL_USE_VCLPLUGIN", "svp");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(40, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            if (p.exitValue() != 0) return null;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.pdf")) {
                for (Path pdf : stream) return Files.readAllBytes(pdf);
            }
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            deleteTree(in, dir);
        }
    }

    private static String soffice() {
        String[] cands = {
                "/Applications/LibreOffice.app/Contents/MacOS/soffice",
                "/usr/bin/soffice",
                "/usr/local/bin/soffice",
                "/opt/homebrew/bin/soffice"
        };
        for (String c : cands) {
            if (Files.isExecutable(Path.of(c))) return c;
        }
        return null;
    }

    private static Page firstImage(Path dir) throws Exception {
        if (dir == null || !Files.isDirectory(dir)) return null;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path f : stream) {
                String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!(n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".tif") || n.endsWith(".tiff"))) {
                    continue;
                }
                Page page = rasterBytes(Files.readAllBytes(f));
                if (page != null) return page;
            }
        }
        return null;
    }

    private static BufferedImage scale(BufferedImage img, int maxEdge) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (Math.max(w, h) <= maxEdge) return img;
        double s = maxEdge / (double) Math.max(w, h);
        int nw = Math.max(1, (int) Math.round(w * s));
        int nh = Math.max(1, (int) Math.round(h * s));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, nw, nh);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, nw, nh, null);
        g.dispose();
        return out;
    }

    private static String jpeg(BufferedImage img) {
        BufferedImage rgb = img;
        if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            g.drawImage(img, 0, 0, null);
            g.dispose();
        }
        try {
            Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName("jpeg");
            if (!it.hasNext()) return "";
            ImageWriter writer = it.next();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(buf)) {
                writer.setOutput(ios);
                ImageWriteParam p = writer.getDefaultWriteParam();
                if (p.canWriteCompressed()) {
                    p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    p.setCompressionQuality(0.86f);
                }
                writer.write(null, new IIOImage(rgb, null, null), p);
            }
            writer.dispose();
            return "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(buf.toByteArray());
        } catch (Exception e) {
            return "";
        }
    }

    static String run(List<String> cmd, int sec) throws Exception {
        Path log = Files.createTempFile("yanwei-fill-cmd-", ".out");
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
            return Files.readString(log);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static void deleteTree(Path in, Path dir) {
        try {
            if (in != null) Files.deleteIfExists(in);
            if (dir != null && Files.isDirectory(dir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                    for (Path f : stream) Files.deleteIfExists(f);
                }
                Files.deleteIfExists(dir);
            }
        } catch (Exception ignored) {
        }
    }

    private static String ext(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        if (i < 0) return "";
        return name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isPdf(byte[] b, String ext) {
        return "pdf".equals(ext) || (b.length > 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F');
    }

    private static boolean isRaster(byte[] b, String ext) {
        if ("png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext) || "webp".equals(ext) || "bmp".equals(ext)) {
            return true;
        }
        if (b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return true;
        return b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8;
    }

    private static boolean isZip(byte[] b) {
        return b.length > 3 && b[0] == 'P' && b[1] == 'K';
    }

    private static boolean isRtf(byte[] b) {
        return b.length > 5 && b[0] == '{' && b[1] == '\\' && b[2] == 'r' && b[3] == 't' && b[4] == 'f';
    }

    static boolean isWmf(byte[] b) {
        if (b.length < 8) return false;
        if ((b[0] & 0xff) == 0xd7 && (b[1] & 0xff) == 0xcd) return true;
        return b[0] == 1 && b[1] == 0 && b[2] == 9 && b[3] == 0;
    }

    private static String key(byte[] data) {
        int n = Math.min(data.length, 64);
        StringBuilder sb = new StringBuilder();
        sb.append(data.length).append(':');
        for (int i = 0; i < n; i++) sb.append(String.format("%02x", data[i]));
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: FillPages <in.doc|pdf> <out-dir>");
            return;
        }
        Path src = Path.of(args[0]);
        Path dir = Path.of(args[1]);
        Files.createDirectories(dir);
        List<Page> pages = from(src.getFileName().toString(), Files.readAllBytes(src));
        int i = 0;
        for (Page page : pages) {
            i++;
            int comma = page.body.indexOf(',');
            byte[] jpg = java.util.Base64.getDecoder().decode(page.body.substring(comma + 1));
            Path out = dir.resolve(String.format("p%02d.jpg", i));
            Files.write(out, jpg);
            System.out.println(out + " " + page.width + "x" + page.height + " " + jpg.length);
        }
        if (pages.isEmpty()) System.err.println("no pages");
    }
}
