package com.yanwei.archive.support;

import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * @ClassName FillPdf
 * @Description PDF 出页图。本机 PDFKit，不读 PDF 文本/表格结构
 */
public final class FillPdf {

    private static volatile boolean tried;
    private static volatile Path bin;

    private FillPdf() {}

    public static List<FillPages.Page> pages(byte[] pdf) {
        Path in = null;
        Path dir = null;
        try {
            Path tool = binary();
            if (tool == null) return List.of();
            in = Files.createTempFile("yanwei-pdf-", ".pdf");
            dir = Files.createTempDirectory("yanwei-pdf-out-");
            Files.write(in, pdf);
            ProcessBuilder pb = new ProcessBuilder(tool.toString(), in.toAbsolutePath().toString(), dir.toAbsolutePath().toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(50, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return List.of();
            }
            if (p.exitValue() != 0) return List.of();
            List<Path> files = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path f : stream) {
                    String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")) files.add(f);
                }
            }
            files.sort(Comparator.comparing(f -> f.getFileName().toString()));
            List<FillPages.Page> pages = new ArrayList<>();
            for (Path f : files) {
                FillPages.Page page = FillPages.rasterBytes(Files.readAllBytes(f));
                if (page != null) pages.add(page);
            }
            return pages;
        } catch (Exception e) {
            return List.of();
        } finally {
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
    }

    private static Path binary() throws Exception {
        if (bin != null) return bin;
        if (tried) return null;
        tried = true;
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "yanwei-fill-pdf");
        if (Files.isExecutable(out) && Files.size(out) > 0) {
            bin = out;
            return out;
        }
        Path script;
        try (InputStream in = FillPdf.class.getResourceAsStream("/ocr/FillPdf.swift")) {
            if (in == null) return null;
            script = Path.of(System.getProperty("java.io.tmpdir"), "yanwei-FillPdf.swift");
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("swiftc");
        cmd.add("-O");
        cmd.add("-o");
        cmd.add(out.toString());
        cmd.add(script.toString());
        String sdk = sdk();
        if (!sdk.isBlank()) {
            cmd.add("-sdk");
            cmd.add(sdk);
        }
        FillPages.run(cmd, 90);
        if (!Files.isExecutable(out) || Files.size(out) == 0) return null;
        bin = out;
        return out;
    }

    private static String sdk() {
        try {
            return FillPages.run(List.of("xcrun", "--sdk", "macosx", "--show-sdk-path"), 8).trim();
        } catch (Exception e) {
            return "";
        }
    }
}
