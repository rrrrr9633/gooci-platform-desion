package com.yanwei.platform.identity;

import java.util.List;
import java.util.Set;

/**
 * @ClassName CurrentActor
 * @Description 当前操作人。请求线程绑定谷器跳转身份；没有票时用本机演示人。业务包只调 name / code / roles / can
 */
public final class CurrentActor {

    public record Snapshot(
            String id,
            String name,
            String code,
            String title,
            String enterId,
            List<String> roles,
            Set<String> entries,
            boolean admin) {
    }

    public static final Snapshot DEMO = new Snapshot(
            "demo-li",
            "李技术",
            "li-tech",
            "技术员",
            "",
            List.of("admin"),
            Set.of("draw", "order", "qc", "report", "delivery"),
            true);

    private static final ThreadLocal<Snapshot> HOLD = new ThreadLocal<>();

    private CurrentActor() {
    }

    public static void bind(Snapshot snapshot) {
        HOLD.set(snapshot == null ? DEMO : snapshot);
    }

    public static void clear() {
        HOLD.remove();
    }

    public static Snapshot get() {
        Snapshot snapshot = HOLD.get();
        return snapshot == null ? DEMO : snapshot;
    }

    public static String id() {
        return get().id();
    }

    public static String name() {
        return get().name();
    }

    public static String code() {
        return get().code();
    }

    public static String title() {
        return get().title();
    }

    public static String enterId() {
        return get().enterId() == null ? "" : get().enterId();
    }

    public static List<String> roles() {
        return get().roles();
    }

    public static boolean can(String action) {
        Snapshot snapshot = get();
        if (snapshot.admin()) return true;
        if (action == null || action.isBlank()) return true;
        if ("actors".equals(action)) return false;
        return snapshot.entries().contains(action);
    }
}
