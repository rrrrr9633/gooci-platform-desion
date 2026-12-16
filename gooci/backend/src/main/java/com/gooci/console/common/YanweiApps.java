package com.gooci.console.common;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 工作台四块砖跳进延伟同一套壳：图文档 / 质检 / 订单 / 发货。
 */
public final class YanweiApps {

    public record App(String code, String name, String entry, String pack, int sortNo) {
    }

    public static final List<App> ALL = List.of(
            new App("EXT_YANWEI_ARCHIVE", "图文档管理", "draw", "archive", 10),
            new App("EXT_YANWEI_QUALITY", "质量检验", "qc", "qc", 20),
            new App("EXT_YANWEI_ORDER", "订单管理", "order", "order", 30),
            new App("EXT_YANWEI_REPORT", "报告生成器", "delivery", "ship", 40)
    );

    private static final Map<String, App> BY_CODE = ALL.stream()
            .collect(Collectors.toUnmodifiableMap(App::code, app -> app));

    private YanweiApps() {
    }

    public static boolean member(String appCode) {
        return entryOf(appCode) != null;
    }

    public static String entryOf(String appCode) {
        App app = of(appCode);
        return app == null ? null : app.entry();
    }

    public static String packOf(String appCode) {
        App app = of(appCode);
        return app == null ? null : app.pack();
    }

    public static App of(String appCode) {
        if (appCode == null || appCode.isBlank()) return null;
        return BY_CODE.get(appCode.trim());
    }

    public static String origin(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return "";
        try {
            URI uri = URI.create(baseUrl.trim());
            if (uri.getScheme() == null || uri.getAuthority() == null) return "";
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    public static String href(String baseUrl, String appCode) {
        String root = origin(baseUrl);
        String entry = entryOf(appCode);
        if (root.isBlank() || entry == null) return "";
        return root + "/?entry=" + entry;
    }
}
