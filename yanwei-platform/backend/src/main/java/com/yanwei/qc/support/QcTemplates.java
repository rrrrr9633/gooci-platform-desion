package com.yanwei.qc.support;

import com.yanwei.qc.domain.QcItem;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @ClassName QcTemplates
 * @Description 检验类型绑定的项目与标准区间。建单时按类型展开到实测行
 */
public final class QcTemplates {

    public record TypeDef(String type, String material, String stdRef, String equipment, List<ItemDef> items) {
    }

    public record ItemDef(String name, String unit, String stdText, String lo, String hi, int dec, String stdRef) {
    }

    private static final Map<String, TypeDef> BY_TYPE = new LinkedHashMap<>();

    static {
        put(new TypeDef("力学性能(拉伸)", "35CrMoA", "GB/T 3077", "WE-100 液压万能试验机（检定至2027-03）", List.of(
                item("抗拉强度Rm", "MPa", "930~1080", "930", "1080", 0, "GB/T 3077"),
                item("屈服强度ReL", "MPa", "≥785", "785", "920", 0, "GB/T 3077"),
                item("断后伸长率A", "%", "12~20", "12", "20", 0, "GB/T 3077"),
                item("冲击功KV2", "J", "63~110", "63", "110", 0, "GB/T 3077")
        )));
        put(new TypeDef("硬度检验", "25Cr2MoVA", "GB/T 230", "HR-150A 洛氏硬度计（检定至2027-01）", List.of(
                item("硬度HB", "HB", "241~269", "241", "269", 0, "GB/T 230")
        )));
        put(new TypeDef("化学成分(光谱)", "42CrMoA", "GB/T 3077", "SPECTROMAXx 光谱仪（检定至2026-12）", List.of(
                item("C", "%", "0.32~0.40", "0.32", "0.40", 2, "GB/T 3077"),
                item("Si", "%", "0.17~0.37", "0.17", "0.37", 2, "GB/T 3077"),
                item("Mn", "%", "0.40~0.70", "0.40", "0.70", 2, "GB/T 3077"),
                item("Cr", "%", "0.80~1.10", "0.80", "1.10", 2, "GB/T 3077"),
                item("Mo", "%", "0.15~0.25", "0.15", "0.25", 2, "GB/T 3077")
        )));
        put(new TypeDef("超声检验", "35CrMoA", "NB/T 47013", "CTS-9009 超声探伤仪（检定至2027-06）", List.of(
                item("当量直径", "mm", "≤φ2", "0", "2", 1, "NB/T 47013"),
                item("指示长度", "mm", "≤10", "0", "10", 1, "NB/T 47013")
        )));
        put(new TypeDef("探伤(磁粉)", "1Cr11MoVA", "JB/T 4730", "CJX-1000 磁粉探伤机（检定至2027-04）", List.of(
                item("线性缺陷", "条", "0", "0", "0", 0, "JB/T 4730"),
                item("圆形缺陷", "个", "≤2", "0", "2", 0, "JB/T 4730")
        )));
        put(new TypeDef("尺寸与外观", "35CrMoA", "图纸", "数显卡尺 / 投影仪", List.of(
                item("外径公差", "mm", "-0.5~0.5", "-0.5", "0.5", 1, "图纸"),
                item("厚度公差", "mm", "-0.1~0.1", "-0.1", "0.1", 2, "图纸"),
                item("外观", "", "无裂纹无毛刺", "0", "0", 0, "图纸")
        )));
    }

    private QcTemplates() {
    }

    public static List<String> types() {
        return new ArrayList<>(BY_TYPE.keySet());
    }

    public static TypeDef of(String type) {
        TypeDef def = BY_TYPE.get(type);
        return def != null ? def : BY_TYPE.get("力学性能(拉伸)");
    }

    public static List<QcItem> itemsOf(String type, Long taskId) {
        TypeDef def = of(type);
        List<QcItem> rows = new ArrayList<>();
        int n = 1;
        for (ItemDef it : def.items()) {
            QcItem row = new QcItem();
            row.setTaskId(taskId);
            row.setLineNo(n++);
            row.setItemName(it.name());
            row.setUnit(it.unit());
            row.setStdText(it.stdText());
            row.setLoVal(new BigDecimal(it.lo()));
            row.setHiVal(new BigDecimal(it.hi()));
            row.setDecPlaces(it.dec());
            row.setStdRef(it.stdRef());
            row.setJudge("待生成");
            row.setLock1(0);
            row.setLock2(0);
            row.setLock3(0);
            rows.add(row);
        }
        return rows;
    }

    private static ItemDef item(String name, String unit, String stdText, String lo, String hi, int dec, String stdRef) {
        return new ItemDef(name, unit, stdText, lo, hi, dec, stdRef);
    }

    private static void put(TypeDef def) {
        BY_TYPE.put(def.type(), def);
    }
}
