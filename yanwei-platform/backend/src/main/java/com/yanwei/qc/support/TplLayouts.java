package com.yanwei.qc.support;

/**
 * @ClassName TplLayouts
 * @Description 报告模板画布默认块。历史已生成报告不读这里
 */
public final class TplLayouts {

    public static final String DEFAULT_JSON = "["
            + "{\"id\":\"company\",\"on\":true,\"label\":\"企业名称\",\"src\":\"固定文本\"},"
            + "{\"id\":\"title\",\"on\":true,\"label\":\"报告标题\",\"src\":\"固定文本\"},"
            + "{\"id\":\"meta\",\"on\":true,\"label\":\"图号 / 规格 / 材质\",\"src\":\"系统变量\"},"
            + "{\"id\":\"items\",\"on\":true,\"label\":\"检验项目表格\",\"src\":\"绑定数据集（检验项目）\",\"unit\":\"MPa\",\"dec\":0,\"autoGen\":true,\"width\":\"100%\",\"align\":\"left\"},"
            + "{\"id\":\"conclusion\",\"on\":true,\"label\":\"检验结论\",\"src\":\"系统变量\"},"
            + "{\"id\":\"sign\",\"on\":true,\"label\":\"签字区\",\"src\":\"系统变量\"},"
            + "{\"id\":\"stamp\",\"on\":true,\"label\":\"检验专用章\",\"src\":\"固定文本\"},"
            + "{\"id\":\"qr\",\"on\":false,\"label\":\"二维码\",\"src\":\"系统变量\"},"
            + "{\"id\":\"logo\",\"on\":false,\"label\":\"企业LOGO\",\"src\":\"固定文本\"}"
            + "]";

    private TplLayouts() {
    }
}
