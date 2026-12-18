package com.yanwei.qc.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.qc.domain.QcGrade;
import com.yanwei.qc.domain.QcItem;
import com.yanwei.qc.domain.QcStd;
import com.yanwei.qc.domain.QcStdLog;
import com.yanwei.qc.mapper.QcGradeMapper;
import com.yanwei.qc.mapper.QcStdLogMapper;
import com.yanwei.qc.mapper.QcStdMapper;
import com.yanwei.qc.web.dto.GradeReq;
import com.yanwei.qc.web.dto.GradeView;
import com.yanwei.qc.web.dto.SaveStdReq;
import com.yanwei.qc.web.dto.StdBoardView;
import com.yanwei.qc.web.dto.StdLogView;
import com.yanwei.qc.web.dto.StdRowView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName QcStdService
 * @Description 检验标准区间维护。建单按材质牌号×产品类型读已保存行
 */
@Service
public class QcStdService {

    private static final List<String> PROD_TYPES = List.of("螺栓", "螺母", "垫片");

    private final QcGradeMapper gradeMapper;
    private final QcStdMapper stdMapper;
    private final QcStdLogMapper logMapper;

    public QcStdService(QcGradeMapper gradeMapper, QcStdMapper stdMapper, QcStdLogMapper logMapper) {
        this.gradeMapper = gradeMapper;
        this.stdMapper = stdMapper;
        this.logMapper = logMapper;
    }

    public List<String> gradeCodes() {
        return grades().stream().map(QcGrade::getGradeCode).toList();
    }

    public StdBoardView board(String grade, String prod) {
        List<QcGrade> grades = grades();
        String useGrade = blank(grade)
                ? (grades.isEmpty() ? "35CrMoA" : grades.get(0).getGradeCode())
                : grade.trim();
        String useProd = PROD_TYPES.contains(nz(prod)) ? prod : "螺栓";
        List<QcStd> rows = rowsOf(useGrade, useProd);

        StdBoardView board = new StdBoardView();
        board.setProdTypes(PROD_TYPES);
        board.setGrade(useGrade);
        board.setProdType(useProd);
        for (QcGrade g : grades) {
            GradeView v = new GradeView();
            v.setCode(g.getGradeCode());
            v.setStdRef(g.getStdRef());
            board.getGrades().add(v);
            if (useGrade.equals(g.getGradeCode())) board.setStdRef(g.getStdRef());
        }
        if (!rows.isEmpty()) {
            board.setVer(rows.get(0).getVer());
            board.setStatus(rows.get(0).getStatus());
            if (blank(board.getStdRef())) board.setStdRef(rows.get(0).getStdRef());
        } else {
            board.setVer("V1");
            board.setStatus("草稿");
        }
        board.setRows(rows.stream().map(this::toRow).toList());
        board.setLogs(logsOf(useGrade, useProd).stream().map(this::toLog).toList());
        return board;
    }

    @Transactional
    public StdBoardView addGrade(GradeReq req) {
        if (req == null || blank(req.getGradeCode())) return board(null, "螺栓");
        String code = req.getGradeCode().trim();
        if (gradeMapper.selectById(code) == null) {
            QcGrade g = new QcGrade();
            g.setGradeCode(code);
            g.setStdRef(blank(req.getStdRef()) ? "GB/T 3077-2015" : req.getStdRef().trim());
            g.setSortNo(nextGradeSort());
            gradeMapper.insert(g);
        }
        return board(code, "螺栓");
    }

    @Transactional
    public StdBoardView save(SaveStdReq req) {
        if (req == null || blank(req.getGradeCode()) || blank(req.getProdType())) {
            return board(null, "螺栓");
        }
        String grade = req.getGradeCode().trim();
        String prod = req.getProdType().trim();
        String ver = currentVer(grade, prod);
        stdMapper.delete(new LambdaQueryWrapper<QcStd>()
                .eq(QcStd::getGradeCode, grade).eq(QcStd::getProdType, prod));
        int n = 10;
        for (StdRowView row : req.getRows() == null ? List.<StdRowView>of() : req.getRows()) {
            if (row == null || blank(row.getItemName())) continue;
            QcStd s = new QcStd();
            s.setGradeCode(grade);
            s.setProdType(prod);
            s.setItemName(row.getItemName().trim());
            s.setUnit(row.getUnit());
            s.setStdRef(blank(row.getStdRef()) ? "GB/T 3077" : row.getStdRef().trim());
            s.setLoVal(row.getLoVal() == null ? BigDecimal.ZERO : row.getLoVal());
            s.setHiVal(row.getHiVal() == null ? s.getLoVal() : row.getHiVal());
            s.setDecPlaces(row.getDecPlaces() == null ? 0 : row.getDecPlaces());
            s.setMargin(blank(row.getMargin()) ? "5%" : row.getMargin());
            s.setAutoGen(Boolean.FALSE.equals(row.getAutoGen()) ? 0 : 1);
            s.setSortNo(n);
            n += 10;
            s.setVer(ver);
            s.setStatus("草稿");
            stdMapper.insert(s);
        }
        log(grade, prod, ver, "保存", "保存区间表 " + ver);
        return board(grade, prod);
    }

    @Transactional
    public StdBoardView publish(SaveStdReq req) {
        StdBoardView saved = save(req);
        String grade = saved.getGrade();
        String prod = saved.getProdType();
        String next = bump(saved.getVer());
        List<QcStd> rows = rowsOf(grade, prod);
        for (QcStd s : rows) {
            s.setVer(next);
            s.setStatus("已发布");
            stdMapper.updateById(s);
        }
        log(grade, prod, next, "发布", "发布区间表 " + next);
        return board(grade, prod);
    }

    public List<QcItem> itemsFor(String grade, String prodType, String inspectType) {
        if (!isStdType(inspectType)) return List.of();
        String useProd = resolveProd(prodType, inspectType);
        List<QcStd> rows = rowsOf(nz(grade), useProd);
        if ("硬度检验".equals(inspectType)) {
            List<QcStd> hard = rows.stream().filter(s -> nz(s.getItemName()).contains("硬度")).toList();
            if (!hard.isEmpty()) rows = hard;
        } else if ("尺寸与外观".equals(inspectType)) {
            List<QcStd> dim = rows.stream()
                    .filter(s -> nz(s.getItemName()).contains("公差") || nz(s.getItemName()).contains("外观"))
                    .toList();
            if (!dim.isEmpty()) rows = dim;
        }
        List<QcItem> items = new ArrayList<>();
        int n = 1;
        for (QcStd s : rows) {
            QcItem item = new QcItem();
            item.setLineNo(n++);
            item.setItemName(s.getItemName());
            item.setUnit(s.getUnit());
            item.setStdText(stdText(s.getLoVal(), s.getHiVal()));
            item.setLoVal(s.getLoVal());
            item.setHiVal(s.getHiVal());
            item.setDecPlaces(s.getDecPlaces() == null ? 0 : s.getDecPlaces());
            item.setStdRef(s.getStdRef());
            item.setJudge("待生成");
            item.setLock1(0);
            item.setLock2(0);
            item.setLock3(0);
            items.add(item);
        }
        return items;
    }

    public String stdRefOf(String grade, String prodType, String inspectType) {
        List<QcStd> rows = rowsOf(nz(grade), resolveProd(prodType, inspectType));
        return rows.isEmpty() ? null : rows.get(0).getStdRef();
    }

    public static String guessProd(String name, String inspectType) {
        if ("硬度检验".equals(inspectType) || "尺寸与外观".equals(inspectType)) return "垫片";
        String n = name == null ? "" : name;
        if (n.contains("螺母")) return "螺母";
        if (n.contains("垫片")) return "垫片";
        return "螺栓";
    }

    private boolean isStdType(String inspectType) {
        return "力学性能(拉伸)".equals(inspectType)
                || "硬度检验".equals(inspectType)
                || "尺寸与外观".equals(inspectType);
    }

    private String resolveProd(String prodType, String inspectType) {
        if ("硬度检验".equals(inspectType) || "尺寸与外观".equals(inspectType)) return "垫片";
        return PROD_TYPES.contains(nz(prodType)) ? prodType : "螺栓";
    }

    private List<QcGrade> grades() {
        return gradeMapper.selectList(new LambdaQueryWrapper<QcGrade>().orderByAsc(QcGrade::getSortNo));
    }

    private List<QcStd> rowsOf(String grade, String prod) {
        return stdMapper.selectList(new LambdaQueryWrapper<QcStd>()
                .eq(QcStd::getGradeCode, grade)
                .eq(QcStd::getProdType, prod)
                .orderByAsc(QcStd::getSortNo)
                .orderByAsc(QcStd::getId));
    }

    private List<QcStdLog> logsOf(String grade, String prod) {
        return logMapper.selectList(new LambdaQueryWrapper<QcStdLog>()
                .eq(QcStdLog::getGradeCode, grade)
                .eq(QcStdLog::getProdType, prod)
                .orderByDesc(QcStdLog::getId));
    }

    private String currentVer(String grade, String prod) {
        List<QcStd> rows = rowsOf(grade, prod);
        return rows.isEmpty() || blank(rows.get(0).getVer()) ? "V1" : rows.get(0).getVer();
    }

    private void log(String grade, String prod, String ver, String action, String detail) {
        QcStdLog log = new QcStdLog();
        log.setGradeCode(grade);
        log.setProdType(prod);
        log.setVer(ver);
        log.setAction(action);
        log.setDetail(detail);
        log.setOperator(CurrentActor.name());
        log.setLogAt(nowStamp());
        logMapper.insert(log);
    }

    private StdRowView toRow(QcStd s) {
        StdRowView v = new StdRowView();
        v.setId(s.getId());
        v.setItemName(s.getItemName());
        v.setUnit(s.getUnit());
        v.setStdRef(s.getStdRef());
        v.setLoVal(s.getLoVal());
        v.setHiVal(s.getHiVal());
        v.setDecPlaces(s.getDecPlaces());
        v.setMargin(s.getMargin());
        v.setAutoGen(s.getAutoGen() != null && s.getAutoGen() == 1);
        return v;
    }

    private StdLogView toLog(QcStdLog s) {
        StdLogView v = new StdLogView();
        v.setId(s.getId());
        v.setVer(s.getVer());
        v.setAction(s.getAction());
        v.setDetail(s.getDetail());
        v.setOperator(s.getOperator());
        v.setLogAt(s.getLogAt());
        return v;
    }

    private int nextGradeSort() {
        return grades().stream().map(QcGrade::getSortNo).filter(n -> n != null).mapToInt(n -> n).max().orElse(0) + 10;
    }

    static String stdText(BigDecimal lo, BigDecimal hi) {
        BigDecimal l = lo == null ? BigDecimal.ZERO : lo;
        BigDecimal h = hi == null ? l : hi;
        if (l.compareTo(h) == 0) return strip(l);
        return strip(l) + "~" + strip(h);
    }

    static String bump(String ver) {
        if (ver == null || ver.isBlank()) return "V1";
        String n = ver.startsWith("V") || ver.startsWith("v") ? ver.substring(1) : ver;
        try {
            return "V" + (Integer.parseInt(n.trim()) + 1);
        } catch (NumberFormatException e) {
            return "V1";
        }
    }

    private static String strip(BigDecimal n) {
        return n.stripTrailingZeros().toPlainString();
    }

    private String nowStamp() {
        return LocalDate.now() + " " + LocalTime.now().withNano(0).toString().substring(0, 5);
    }

    private boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private String nz(String s) {
        return s == null ? "" : s;
    }
}
