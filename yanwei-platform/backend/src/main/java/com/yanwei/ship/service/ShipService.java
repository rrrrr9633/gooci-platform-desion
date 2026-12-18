package com.yanwei.ship.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.yanwei.order.domain.OdCustomer;
import com.yanwei.order.domain.OdLine;
import com.yanwei.order.domain.OdOrder;
import com.yanwei.order.domain.OdShip;
import com.yanwei.order.mapper.OdCustomerMapper;
import com.yanwei.order.mapper.OdLineMapper;
import com.yanwei.order.mapper.OdOrderMapper;
import com.yanwei.order.mapper.OdShipMapper;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.qc.domain.QcTask;
import com.yanwei.qc.mapper.QcTaskMapper;
import com.yanwei.qc.service.QcTplService;
import com.yanwei.ship.domain.ShDue;
import com.yanwei.ship.domain.ShLine;
import com.yanwei.ship.domain.ShNote;
import com.yanwei.ship.domain.ShReport;
import com.yanwei.ship.mapper.ShDueMapper;
import com.yanwei.ship.mapper.ShLineMapper;
import com.yanwei.ship.mapper.ShNoteMapper;
import com.yanwei.ship.mapper.ShReportMapper;
import com.yanwei.ship.web.dto.BoardView;
import com.yanwei.ship.web.dto.CustBarView;
import com.yanwei.ship.web.dto.DelayReq;
import com.yanwei.ship.web.dto.DueBoardView;
import com.yanwei.ship.web.dto.DueRowView;
import com.yanwei.ship.web.dto.FitItemView;
import com.yanwei.ship.web.dto.FitView;
import com.yanwei.ship.web.dto.LineQtyReq;
import com.yanwei.ship.web.dto.LineView;
import com.yanwei.ship.web.dto.NoteView;
import com.yanwei.ship.web.dto.PickLineView;
import com.yanwei.ship.web.dto.RecordView;
import com.yanwei.ship.web.dto.ReportBoardView;
import com.yanwei.ship.web.dto.ReportView;
import com.yanwei.ship.web.dto.RptProgView;
import com.yanwei.ship.web.dto.SaveNoteReq;
import com.yanwei.ship.web.dto.TabView;
import com.yanwei.ship.web.dto.TreeNodeView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * @ClassName ShipService
 * @Description 发货单、齐套、随货报告、进度/交期看板、记录查询。回写订单已发数量。操作人走 CurrentActor
 */
@Service
public class ShipService {

    private static final String DEMO_DAY = "2026-11-24";
    private static final List<String> DUE_TABS = List.of("全部", "逾期", "今日", "本周", "已延后");

    private final ShNoteMapper noteMapper;
    private final ShLineMapper lineMapper;
    private final ShReportMapper reportMapper;
    private final ShDueMapper dueMapper;
    private final OdOrderMapper orderMapper;
    private final OdLineMapper odLineMapper;
    private final OdShipMapper odShipMapper;
    private final OdCustomerMapper customerMapper;
    private final QcTaskMapper qcTaskMapper;
    private final QcTplService tplService;

    public ShipService(ShNoteMapper noteMapper, ShLineMapper lineMapper, ShReportMapper reportMapper,
                       ShDueMapper dueMapper, OdOrderMapper orderMapper, OdLineMapper odLineMapper,
                       OdShipMapper odShipMapper, OdCustomerMapper customerMapper, QcTaskMapper qcTaskMapper,
                       QcTplService tplService) {
        this.noteMapper = noteMapper;
        this.lineMapper = lineMapper;
        this.reportMapper = reportMapper;
        this.dueMapper = dueMapper;
        this.orderMapper = orderMapper;
        this.odLineMapper = odLineMapper;
        this.odShipMapper = odShipMapper;
        this.customerMapper = customerMapper;
        this.qcTaskMapper = qcTaskMapper;
        this.tplService = tplService;
    }

    public NoteView draft() {
        ShNote note = noteMapper.selectOne(new LambdaQueryWrapper<ShNote>()
                .eq(ShNote::getStatus, "草稿")
                .orderByDesc(ShNote::getId)
                .last("LIMIT 1"));
        if (note == null) note = createDraft();
        return toNote(note);
    }

    @Transactional
    public NoteView save(SaveNoteReq req) {
        ShNote note = requireDraft();
        if (req != null) {
            if (req.getLogistics() != null) note.setLogistics(req.getLogistics());
            if (req.getWaybill() != null) note.setWaybill(req.getWaybill());
            if (req.getReceiver() != null) note.setReceiver(req.getReceiver());
            if (req.getAddr() != null) note.setAddr(req.getAddr());
            if (req.getNeedCert() != null) note.setNeedCert(req.getNeedCert() ? 1 : 0);
            if (req.getNeedQc() != null) note.setNeedQc(req.getNeedQc() ? 1 : 0);
            if (req.getNeedMat() != null) note.setNeedMat(req.getNeedMat() ? 1 : 0);
            note.setOperator(CurrentActor.name());
            noteMapper.updateById(note);
            for (LineQtyReq q : req.getLines() == null ? List.<LineQtyReq>of() : req.getLines()) {
                if (q.getId() == null) continue;
                ShLine line = lineMapper.selectById(q.getId());
                if (line == null || !note.getId().equals(line.getNoteId())) continue;
                if (q.getThisQty() != null) line.setThisQty(Math.max(0, q.getThisQty()));
                if (q.getBatchNo() != null) line.setBatchNo(q.getBatchNo());
                lineMapper.updateById(line);
            }
        }
        refreshLabel(note);
        return toNote(note);
    }

    @Transactional
    public NoteView addLines(List<Long> lineIds) {
        ShNote note = requireDraft();
        List<Long> picked = linesOf(note.getId()).stream().map(ShLine::getLineId).toList();
        String yymmdd = LocalDate.parse(DEMO_DAY).format(DateTimeFormatter.ofPattern("yyMMdd"));
        for (Long lineId : lineIds == null ? List.<Long>of() : lineIds) {
            if (picked.contains(lineId)) continue;
            OdLine od = odLineMapper.selectById(lineId);
            if (od == null) continue;
            int pending = Math.max(0, nz(od.getQty()) - nz(od.getSentQty()));
            if (pending <= 0) continue;
            OdOrder order = orderMapper.selectById(od.getOrderId());
            if (order == null) continue;
            OdCustomer cust = byCode(order.getCustCode());
            QcTask qc = qcOf(od.getDwgNo());
            ShLine line = new ShLine();
            line.setNoteId(note.getId());
            line.setOrderId(order.getId());
            line.setLineId(od.getId());
            line.setOrderNo(order.getOrderNo());
            line.setLineNo(od.getLineNo());
            line.setCustName(custName(cust, order));
            line.setDwgNo(od.getDwgNo());
            line.setName(od.getName());
            line.setSpec(od.getSpec());
            line.setMaterial(od.getMaterial());
            line.setQty(nz(od.getQty()));
            line.setSentQty(nz(od.getSentQty()));
            line.setThisQty(pending);
            line.setBatchNo("P" + yymmdd + String.format("%02d", od.getLineNo()));
            if (qc != null) {
                line.setQcTaskNo(qc.getTaskNo());
                line.setQcStatus(qc.getStatus());
            }
            lineMapper.insert(line);
        }
        refreshLabel(note);
        return toNote(note);
    }

    @Transactional
    public NoteView removeLine(Long id) {
        ShNote note = requireDraft();
        ShLine line = lineMapper.selectById(id);
        if (line != null && note.getId().equals(line.getNoteId())) lineMapper.deleteById(id);
        refreshLabel(note);
        return toNote(note);
    }

    public List<PickLineView> pickLines(String kw, String cust) {
        ShNote note = noteMapper.selectOne(new LambdaQueryWrapper<ShNote>()
                .eq(ShNote::getStatus, "草稿").orderByDesc(ShNote::getId).last("LIMIT 1"));
        List<Long> picked = note == null ? List.of() : linesOf(note.getId()).stream().map(ShLine::getLineId).toList();
        Map<String, OdCustomer> custs = customers();
        Map<Long, OdOrder> orders = orders();
        return odLineMapper.selectList(new LambdaQueryWrapper<OdLine>().orderByAsc(OdLine::getOrderId).orderByAsc(OdLine::getLineNo))
                .stream()
                .map(l -> {
                    OdOrder o = orders.get(l.getOrderId());
                    if (o == null) return null;
                    OdCustomer c = custs.get(o.getCustCode());
                    PickLineView v = new PickLineView();
                    v.setLineId(l.getId());
                    v.setOrderId(o.getId());
                    v.setOrderNo(o.getOrderNo());
                    v.setLineNo(l.getLineNo());
                    v.setCustName(custName(c, o));
                    v.setDwgNo(l.getDwgNo());
                    v.setName(l.getName());
                    v.setSpec(l.getSpec());
                    v.setMaterial(l.getMaterial());
                    v.setQty(nz(l.getQty()));
                    v.setSentQty(nz(l.getSentQty()));
                    v.setPendingQty(Math.max(0, nz(l.getQty()) - nz(l.getSentQty())));
                    v.setDone(v.getPendingQty() <= 0);
                    v.setPicked(picked.contains(l.getId()));
                    return v;
                })
                .filter(Objects::nonNull)
                .filter(v -> {
                    if (!blank(kw)) {
                        String q = kw.toLowerCase();
                        if (!(contains(v.getOrderNo(), q) || contains(v.getDwgNo(), q) || contains(v.getName(), q) || contains(v.getCustName(), q))) {
                            return false;
                        }
                    }
                    if (!blank(cust) && !"全部客户".equals(cust) && !cust.equals(v.getCustName())) return false;
                    return v.getOrderNo() != null && v.getOrderNo().contains("-26");
                })
                .toList();
    }

    public FitView fit() {
        NoteView note = draft();
        FitView view = new FitView();
        boolean qtyOk = true;
        String qtyDetail;
        List<String> over = new ArrayList<>();
        for (LineView line : note.getLines()) {
            if (nz(line.getThisQty()) > nz(line.getPendingQty())) {
                qtyOk = false;
                over.add(line.getDwgNo());
            }
        }
        qtyDetail = qtyOk
                ? note.getLines().stream().map(l -> String.valueOf(l.getThisQty())).collect(Collectors.joining(" / ")) + " 均未超出"
                : "超出未发：" + String.join("、", over);
        view.getItems().add(item("发货数量 ≤ 未发数量", qtyOk, qtyDetail));

        boolean qcOk = true;
        StringBuilder qcDetail = new StringBuilder();
        for (LineView line : note.getLines()) {
            QcTask qc = qcOf(line.getDwgNo());
            String st = qc == null ? "无检验单" : qc.getStatus();
            String no = qc == null ? "—" : qc.getTaskNo();
            if (!"已生效".equals(st)) {
                qcOk = false;
                if (qcDetail.length() > 0) qcDetail.append("；");
                qcDetail.append(line.getDwgNo()).append(" ").append(no).append(" 仍为\"").append(st).append("\"");
            }
        }
        if (qcOk) qcDetail.append("检验单均已生效");
        view.getItems().add(item("检验单已生效", qcOk, qcDetail.toString()));

        boolean tplOk = note.isNeedCert() || note.isNeedQc() || note.isNeedMat();
        String tpl = List.of(note.isNeedCert() ? "合格证" : "", note.isNeedQc() ? "质量检验报告" : "", note.isNeedMat() ? "材质单" : "")
                .stream().filter(s -> !s.isEmpty()).collect(Collectors.joining(" + "));
        view.getItems().add(item("报告模板已选择", tplOk, tplOk ? tpl : "未勾选任何报告"));

        boolean custOk = !blank(note.getReceiver()) && !blank(note.getAddr());
        view.getItems().add(item("客户资料完整", custOk, custOk ? note.getCustLabel() + " 地址与收货人齐全" : "收货人或地址为空"));

        view.setOk(view.getItems().stream().allMatch(FitItemView::isOk));
        ShNote row = noteMapper.selectById(note.getId());
        if (row != null) {
            row.setFitOk(view.isOk() ? 1 : 0);
            noteMapper.updateById(row);
        }
        return view;
    }

    @Transactional
    public NoteView genDraftReports() {
        ShNote note = requireDraft();
        List<ShLine> lines = linesOf(note.getId());
        List<String> types = typesOf(note);
        for (ShLine line : lines) {
            for (String type : types) {
                ShReport exist = reportMapper.selectOne(new LambdaQueryWrapper<ShReport>()
                        .eq(ShReport::getNoteId, note.getId())
                        .eq(ShReport::getLineId, line.getId())
                        .eq(ShReport::getRptType, type));
                if (exist != null) {
                    exist.setStatus("已生成");
                    exist.setOperator(CurrentActor.name());
                    exist.setQty(line.getThisQty());
                    reportMapper.updateById(exist);
                } else {
                    insertReport(note, line, type, "已生成");
                }
            }
        }
        return toNote(note);
    }

    @Transactional
    public NoteView confirm() {
        FitView check = fit();
        ShNote note = requireDraft();
        if (!check.isOk()) return toNote(note);
        List<ShLine> lines = linesOf(note.getId());
        Map<Long, Integer> byOrder = new LinkedHashMap<>();
        for (ShLine line : lines) {
            OdLine od = odLineMapper.selectById(line.getLineId());
            if (od == null) continue;
            int add = nz(line.getThisQty());
            od.setSentQty(nz(od.getSentQty()) + add);
            odLineMapper.updateById(od);
            line.setSentQty(od.getSentQty());
            line.setQty(od.getQty());
            lineMapper.updateById(line);
            byOrder.merge(line.getOrderId(), add, Integer::sum);
            refreshOrder(line.getOrderId());
        }
        boolean first = true;
        for (Map.Entry<Long, Integer> e : byOrder.entrySet()) {
            String no = first ? note.getShipNo() : note.getShipNo() + "-" + e.getKey();
            first = false;
            OdShip exist = odShipMapper.selectOne(new LambdaQueryWrapper<OdShip>().eq(OdShip::getShipNo, no));
            if (exist != null) continue;
            OdShip ship = new OdShip();
            ship.setOrderId(e.getKey());
            ship.setShipNo(no);
            ship.setShipDate(note.getShipDate());
            ship.setQty(e.getValue());
            ship.setLogistics(note.getLogistics());
            ship.setReceiver(note.getReceiver());
            ship.setStatus("已发货");
            odShipMapper.insert(ship);
        }
        note.setStatus("已发货");
        note.setFitOk(1);
        note.setOperator(CurrentActor.name());
        noteMapper.updateById(note);
        return toNote(note);
    }

    public List<PickLineView> pick(String kw, String cust) {
        return pickLines(kw, cust);
    }

    public ReportBoardView reports(String kw, String cust, String status) {
        List<ShReport> all = reportMapper.selectList(new LambdaQueryWrapper<ShReport>().orderByAsc(ShReport::getRptNo));
        List<ShReport> pending = all.stream().filter(r -> "待生成".equals(r.getStatus())).toList();
        ReportBoardView board = new ReportBoardView();
        board.setPendingQty(pending.size());
        Map<String, List<ShReport>> byCust = pending.stream().collect(Collectors.groupingBy(r -> nz(r.getCustName()), LinkedHashMap::new, Collectors.toList()));
        TreeNodeView root = new TreeNodeView();
        root.setCode("all");
        root.setName("全部待生成");
        root.setQty(pending.size());
        for (Map.Entry<String, List<ShReport>> e : byCust.entrySet()) {
            TreeNodeView node = new TreeNodeView();
            node.setCode(e.getKey());
            node.setName(e.getKey());
            node.setQty(e.getValue().size());
            e.getValue().stream().map(ShReport::getOrderNo).distinct().forEach(no -> {
                TreeNodeView child = new TreeNodeView();
                child.setCode(no);
                child.setName(no);
                child.setQty((int) e.getValue().stream().filter(r -> no.equals(r.getOrderNo())).count());
                node.getChildren().add(child);
            });
            root.getChildren().add(node);
        }
        board.getTree().add(root);
        board.getTree().addAll(root.getChildren());
        List<ShReport> rows = all.stream().filter(r -> matchRpt(r, kw, cust, status)).toList();
        if (blank(status) || "待生成".equals(status)) {
            List<ShReport> wait = rows.stream().filter(r -> "待生成".equals(r.getStatus())).toList();
            if (!wait.isEmpty() && blank(status)) rows = wait;
        }
        board.setRows(rows.stream().map(this::toRpt).toList());
        if (!board.getRows().isEmpty()) board.setPreview(board.getRows().get(0));
        return board;
    }

    public ReportView getReport(Long id) {
        ShReport r = reportMapper.selectById(id);
        return r == null ? null : toRpt(r);
    }

    @Transactional
    public ReportBoardView generate(List<Long> ids) {
        List<ShReport> target;
        if (ids == null || ids.isEmpty()) {
            target = reportMapper.selectList(new LambdaQueryWrapper<ShReport>().eq(ShReport::getStatus, "待生成"));
        } else {
            target = reportMapper.selectBatchIds(ids);
        }
        for (ShReport r : target) {
            if (r == null || "已生成".equals(r.getStatus()) || "已补打".equals(r.getStatus())) continue;
            r.setStatus("已生成");
            r.setOperator(CurrentActor.name());
            reportMapper.updateById(r);
        }
        return reports(null, null, null);
    }

    @Transactional
    public ReportView reprint(Long id) {
        ShReport r = reportMapper.selectById(id);
        if (r == null) return null;
        r.setStatus("已补打");
        r.setPrintCount(nz(r.getPrintCount()) + 1);
        r.setOperator(CurrentActor.name());
        reportMapper.updateById(r);
        return toRpt(r);
    }

    public List<RecordView> records(String from, String to, String kw, String cust, String rpt) {
        List<ShNote> notes = noteMapper.selectList(new LambdaQueryWrapper<ShNote>()
                .eq(ShNote::getStatus, "已发货")
                .orderByDesc(ShNote::getShipDate)
                .orderByDesc(ShNote::getId));
        List<RecordView> rows = new ArrayList<>();
        for (ShNote note : notes) {
            if (!blank(from) && note.getShipDate() != null && note.getShipDate().compareTo(from) < 0) continue;
            if (!blank(to) && note.getShipDate() != null && note.getShipDate().compareTo(to) > 0) continue;
            for (ShLine line : linesOf(note.getId())) {
                RecordView v = new RecordView();
                v.setId(line.getId());
                v.setNoteId(note.getId());
                v.setShipNo(note.getShipNo());
                v.setShipDate(note.getShipDate());
                v.setCustName(line.getCustName());
                v.setDwgNo(line.getDwgNo());
                v.setName(line.getName());
                v.setQty(line.getThisQty());
                v.setBatchNo(line.getBatchNo());
                v.setQcTaskNo(line.getQcTaskNo());
                v.setLogistics(shortLog(note.getLogistics()));
                v.setOperator(note.getOperator());
                ShReport hit = reportMapper.selectList(new LambdaQueryWrapper<ShReport>().eq(ShReport::getNoteId, note.getId()).eq(ShReport::getDwgNo, line.getDwgNo()))
                        .stream().findFirst().orElse(null);
                v.setReportStatus(hit == null ? "未生成" : hit.getStatus());
                v.setReportId(hit == null ? null : hit.getId());
                if (!blank(kw)) {
                    String q = kw.toLowerCase();
                    if (!(contains(v.getShipNo(), q) || contains(v.getDwgNo(), q) || contains(v.getCustName(), q) || contains(line.getOrderNo(), q))) continue;
                }
                if (!blank(cust) && !"全部客户".equals(cust) && !cust.equals(v.getCustName())) continue;
                if (!blank(rpt) && !"全部报告状态".equals(rpt) && !rpt.equals(v.getReportStatus())) continue;
                rows.add(v);
            }
        }
        return rows;
    }

    public BoardView board(String day) {
        String d = blank(day) ? DEMO_DAY : day;
        List<DueRowView> pending = dueRows(null, null, null, d).stream()
                .filter(r -> r.getPendingQty() > 0)
                .toList();
        BoardView board = new BoardView();
        board.setDay(d);
        board.setTodayDue((int) pending.stream().filter(DueRowView::isToday).count());
        board.setOverdue((int) pending.stream().filter(DueRowView::isOverdue).count());
        board.setInWork((int) orderMapper.selectList(null).stream()
                .filter(o -> "生产中".equals(o.getStatus()) || "部分发货".equals(o.getStatus()) || "已下达".equals(o.getStatus()))
                .count());
        String month = d.substring(0, 7);
        List<ShLine> monthLines = new ArrayList<>();
        for (ShNote n : noteMapper.selectList(new LambdaQueryWrapper<ShNote>().eq(ShNote::getStatus, "已发货"))) {
            if (n.getShipDate() != null && n.getShipDate().startsWith(month)) {
                monthLines.addAll(linesOf(n.getId()));
            }
        }
        board.setMonthQty(monthLines.stream().mapToInt(l -> nz(l.getThisQty())).sum());
        board.setTodaySent((int) noteMapper.selectList(new LambdaQueryWrapper<ShNote>()
                        .eq(ShNote::getStatus, "已发货").eq(ShNote::getShipDate, d))
                .stream().mapToLong(n -> linesOf(n.getId()).size()).sum());
        List<ShReport> rpts = reportMapper.selectList(null);
        board.setReportPending((int) rpts.stream().filter(r -> "待生成".equals(r.getStatus())).count());

        Map<String, Integer> byCust = new LinkedHashMap<>();
        monthLines.forEach(l -> byCust.merge(nz(l.getCustName()), nz(l.getThisQty()), Integer::sum));
        int max = byCust.values().stream().mapToInt(i -> i).max().orElse(1);
        byCust.forEach((name, qty) -> {
            CustBarView b = new CustBarView();
            b.setName(name);
            b.setQty(qty);
            board.getCustBars().add(b);
        });
        if (max > 0) { /* keep raw qty; frontend scales */ }

        for (String type : List.of("合格证", "质量检验报告", "材质单")) {
            RptProgView p = new RptProgView();
            p.setType(type);
            p.setTotal((int) rpts.stream().filter(r -> type.equals(r.getRptType())).count());
            p.setDone((int) rpts.stream().filter(r -> type.equals(r.getRptType()) && !"待生成".equals(r.getStatus())).count());
            board.getRptProg().add(p);
        }
        board.setRows(pending.stream().limit(12).toList());
        return board;
    }

    public DueBoardView due(String tab, String cust, String kw, String day) {
        String d = blank(day) ? DEMO_DAY : day;
        List<DueRowView> all = dueRows(null, cust, kw, d);
        DueBoardView board = new DueBoardView();
        for (String code : DUE_TABS) {
            TabView t = new TabView();
            t.setCode(code);
            t.setName(switch (code) {
                case "全部" -> "全部待发";
                case "逾期" -> "逾期未发";
                case "今日" -> "今日到期";
                case "本周" -> "本周到期";
                default -> "已延后";
            });
            t.setQty((int) all.stream().filter(r -> "全部".equals(code) || code.equals(r.getBucket())).count());
            board.getTabs().add(t);
        }
        board.setCusts(all.stream().map(DueRowView::getCustName).filter(n -> !blank(n)).distinct().toList());
        board.setRows(all.stream()
                .filter(r -> blank(tab) || "全部".equals(tab) || tab.equals(r.getBucket()))
                .toList());
        return board;
    }

    @Transactional
    public DueBoardView delay(Long lineId, DelayReq req) {
        OdLine line = odLineMapper.selectById(lineId);
        if (line != null && req != null && !blank(req.getDueDate())) {
            ShDue due = dueMapper.selectOne(new LambdaQueryWrapper<ShDue>().eq(ShDue::getLineId, lineId));
            if (due == null) {
                due = new ShDue();
                due.setLineId(lineId);
                due.setOrigDue(line.getDueDate());
            }
            due.setDueDate(req.getDueDate());
            due.setNote(blank(req.getNote()) ? ("已延后 → " + req.getDueDate()) : req.getNote());
            due.setDelayFlag(1);
            due.setOperator(CurrentActor.name());
            if (due.getId() == null) dueMapper.insert(due);
            else dueMapper.updateById(due);
            line.setDueDate(req.getDueDate());
            odLineMapper.updateById(line);
        }
        return due("全部", null, null, DEMO_DAY);
    }

    private ShNote createDraft() {
        ShNote note = new ShNote();
        note.setShipNo(nextNo());
        note.setShipDate(DEMO_DAY);
        note.setStatus("草稿");
        note.setLogistics("德邦物流");
        note.setReceiver("");
        note.setAddr("");
        note.setOperator(CurrentActor.name());
        note.setFitOk(0);
        note.setNeedCert(1);
        note.setNeedQc(1);
        note.setNeedMat(0);
        note.setCustLabel("—");
        noteMapper.insert(note);
        return note;
    }

    private ShNote requireDraft() {
        ShNote note = noteMapper.selectOne(new LambdaQueryWrapper<ShNote>()
                .eq(ShNote::getStatus, "草稿").orderByDesc(ShNote::getId).last("LIMIT 1"));
        return note == null ? createDraft() : note;
    }

    private void refreshLabel(ShNote note) {
        List<String> names = linesOf(note.getId()).stream().map(ShLine::getCustName).filter(n -> !blank(n)).distinct().toList();
        note.setCustLabel(names.isEmpty() ? "—" : String.join(" / ", names) + (names.size() > 1 ? "（跨订单）" : ""));
        noteMapper.updateById(note);
    }

    private void refreshOrder(Long orderId) {
        OdOrder order = orderMapper.selectById(orderId);
        if (order == null) return;
        List<OdLine> lines = odLineMapper.selectList(new LambdaQueryWrapper<OdLine>().eq(OdLine::getOrderId, orderId));
        int qty = lines.stream().mapToInt(l -> nz(l.getQty())).sum();
        int sent = lines.stream().mapToInt(l -> nz(l.getSentQty())).sum();
        order.setProgress(qty == 0 ? 0 : (int) Math.round(sent * 100.0 / qty));
        if (!"待确认".equals(order.getStatus()) && !"已关闭".equals(order.getStatus())) {
            if (qty > 0 && sent >= qty) order.setStatus("已发货");
            else if (sent > 0) order.setStatus("部分发货");
        }
        orderMapper.updateById(order);
    }

    private void insertReport(ShNote note, ShLine line, String type, String status) {
        ShReport r = new ShReport();
        r.setNoteId(note.getId());
        r.setLineId(line.getId());
        r.setShipNo(note.getShipNo());
        r.setOrderNo(line.getOrderNo());
        r.setCustName(line.getCustName());
        r.setDwgNo(line.getDwgNo());
        r.setName(line.getName());
        r.setSpec(line.getSpec());
        r.setMaterial(line.getMaterial());
        r.setBatchNo(line.getBatchNo());
        r.setQty(line.getThisQty());
        r.setRptType(type);
        r.setTemplate(tplOf(type, line.getCustName()));
        r.setRptNo(nextRptNo());
        r.setStatus(status);
        r.setPrintCount("已生成".equals(status) ? 1 : 0);
        r.setOperator(CurrentActor.name());
        reportMapper.insert(r);
    }

    private List<String> typesOf(ShNote note) {
        List<String> types = new ArrayList<>();
        if (nz(note.getNeedCert()) == 1) types.add("合格证");
        if (nz(note.getNeedQc()) == 1) types.add("质量检验报告");
        if (nz(note.getNeedMat()) == 1) types.add("材质单");
        return types;
    }

    private String tplOf(String type, String cust) {
        return tplService.nameOf(type, cust);
    }

    private NoteView toNote(ShNote n) {
        NoteView v = new NoteView();
        v.setId(n.getId());
        v.setShipNo(n.getShipNo());
        v.setShipDate(n.getShipDate());
        v.setStatus(n.getStatus());
        v.setLogistics(n.getLogistics());
        v.setWaybill(n.getWaybill());
        v.setReceiver(n.getReceiver());
        v.setAddr(n.getAddr());
        v.setOperator(n.getOperator());
        v.setFitOk(nz(n.getFitOk()) == 1);
        v.setNeedCert(nz(n.getNeedCert()) == 1);
        v.setNeedQc(nz(n.getNeedQc()) == 1);
        v.setNeedMat(nz(n.getNeedMat()) == 1);
        v.setCustLabel(n.getCustLabel());
        List<LineView> lines = linesOf(n.getId()).stream().map(this::toLine).toList();
        v.setLines(lines);
        v.setTotalQty(lines.stream().mapToInt(l -> nz(l.getThisQty())).sum());
        v.setDwgCount((int) lines.stream().map(LineView::getDwgNo).distinct().count());
        int cert = v.isNeedCert() ? v.getDwgCount() : 0;
        int qc = v.isNeedQc() ? v.getDwgCount() : 0;
        int mat = v.isNeedMat() ? v.getDwgCount() : 0;
        v.setPreview("将生成：合格证 ×" + cert + " · 检验报告 ×" + qc + (mat > 0 ? " · 材质单 ×" + mat : ""));
        String cust = lines.stream().map(LineView::getCustName).filter(nme -> nme != null && !nme.isBlank()).findFirst().orElse(n.getCustLabel());
        v.setCertTpl(tplOf("合格证", cust));
        v.setQcTpl(tplOf("质量检验报告", cust));
        v.setMatTpl(tplOf("材质单", cust));
        return v;
    }

    private LineView toLine(ShLine l) {
        OdLine od = odLineMapper.selectById(l.getLineId());
        int qty = od == null ? nz(l.getQty()) : nz(od.getQty());
        int sent = od == null ? nz(l.getSentQty()) : nz(od.getSentQty());
        QcTask qc = qcOf(l.getDwgNo());
        LineView v = new LineView();
        v.setId(l.getId());
        v.setOrderId(l.getOrderId());
        v.setLineId(l.getLineId());
        v.setOrderNo(l.getOrderNo());
        v.setLineNo(l.getLineNo());
        v.setCustName(l.getCustName());
        v.setDwgNo(l.getDwgNo());
        v.setName(l.getName());
        v.setSpec(l.getSpec());
        v.setMaterial(l.getMaterial());
        v.setQty(qty);
        v.setSentQty(sent);
        v.setThisQty(nz(l.getThisQty()));
        v.setPendingQty(Math.max(0, qty - sent));
        v.setBatchNo(l.getBatchNo());
        v.setQcTaskNo(qc == null ? l.getQcTaskNo() : qc.getTaskNo());
        v.setQcStatus(qc == null ? l.getQcStatus() : qc.getStatus());
        return v;
    }

    private ReportView toRpt(ShReport r) {
        ReportView v = new ReportView();
        v.setId(r.getId());
        v.setNoteId(r.getNoteId());
        v.setLineId(r.getLineId());
        v.setShipNo(r.getShipNo());
        v.setOrderNo(r.getOrderNo());
        v.setCustName(r.getCustName());
        v.setDwgNo(r.getDwgNo());
        v.setName(r.getName());
        v.setSpec(r.getSpec());
        v.setMaterial(r.getMaterial());
        v.setBatchNo(r.getBatchNo());
        v.setQty(r.getQty());
        v.setRptType(r.getRptType());
        v.setTemplate(r.getTemplate());
        v.setRptNo(r.getRptNo());
        v.setStatus(r.getStatus());
        v.setPrintCount(nz(r.getPrintCount()));
        v.setOperator(r.getOperator());
        return v;
    }

    private List<DueRowView> dueRows(String tab, String cust, String kw, String day) {
        Map<String, OdCustomer> custs = customers();
        Map<Long, OdOrder> orders = orders();
        Map<Long, ShDue> dues = dueMapper.selectList(Wrappers.emptyWrapper()).stream()
                .filter(x -> x.getLineId() != null)
                .collect(Collectors.toMap(ShDue::getLineId, x -> x, (a, b) -> a));
        List<ShReport> rpts = reportMapper.selectList(Wrappers.emptyWrapper());
        LocalDate today = parseDay(day);
        if (today == null) today = parseDay(DEMO_DAY);
        if (today == null) today = LocalDate.now();
        LocalDate weekEnd = today.plusDays(7);
        return odLineMapper.selectList(new LambdaQueryWrapper<OdLine>().orderByAsc(OdLine::getDueDate))
                .stream()
                .map(l -> {
                    OdOrder o = orders.get(l.getOrderId());
                    if (o == null) return null;
                    int pending = Math.max(0, nz(l.getQty()) - nz(l.getSentQty()));
                    if (pending <= 0) return null;
                    OdCustomer c = custs.get(o.getCustCode());
                    ShDue adj = dues.get(l.getId());
                    String due = adj != null && !blank(adj.getDueDate()) ? adj.getDueDate() : l.getDueDate();
                    DueRowView v = new DueRowView();
                    v.setLineId(l.getId());
                    v.setOrderId(o.getId());
                    v.setDueDate(due);
                    v.setOrderNo(o.getOrderNo());
                    v.setCustName(custName(c, o));
                    v.setDwgNo(l.getDwgNo());
                    v.setName(l.getName());
                    v.setSpec(l.getSpec());
                    v.setQty(nz(l.getQty()));
                    v.setSentQty(nz(l.getSentQty()));
                    v.setPendingQty(pending);
                    v.setProgress(nz(l.getQty()) == 0 ? 0 : (int) Math.round(nz(l.getSentQty()) * 100.0 / nz(l.getQty())));
                    v.setDueNote(adj == null ? (nz(o.getUrgent()) == 1 ? "急单" : "—") : adj.getNote());
                    v.setStatus(o.getStatus());
                    v.setUrgent(nz(o.getUrgent()) == 1 || "急单".equals(o.getOrderType()));
                    v.setDelayed(adj != null && nz(adj.getDelayFlag()) == 1);
                    boolean overdue = !blank(due) && due.compareTo(day) < 0;
                    boolean isToday = day.equals(due);
                    v.setOverdue(overdue);
                    v.setToday(isToday);
                    if (v.isDelayed()) v.setBucket("已延后");
                    else if (overdue) v.setBucket("逾期");
                    else if (isToday) v.setBucket("今日");
                    else {
                        LocalDate dueDay = parseDay(due);
                        if (dueDay != null && !dueDay.isAfter(weekEnd)) v.setBucket("本周");
                        else v.setBucket("全部");
                    }
                    String rpt = rpts.stream().filter(r -> l.getDwgNo().equals(r.getDwgNo()) && o.getOrderNo().equals(r.getOrderNo()))
                            .map(ShReport::getStatus).findFirst().orElse("未生成");
                    v.setReportStatus(rpt);
                    return v;
                })
                .filter(Objects::nonNull)
                .filter(v -> {
                    if (!blank(cust) && !"全部客户".equals(cust) && !cust.equals(v.getCustName())) return false;
                    if (!blank(kw)) {
                        String q = kw.toLowerCase();
                        if (!(contains(v.getOrderNo(), q) || contains(v.getDwgNo(), q) || contains(v.getName(), q))) return false;
                    }
                    return true;
                })
                .toList();
    }

    private boolean matchRpt(ShReport r, String kw, String cust, String status) {
        if (!blank(kw)) {
            String q = kw.toLowerCase();
            if (!(contains(r.getDwgNo(), q) || contains(r.getName(), q) || contains(r.getRptNo(), q) || contains(r.getOrderNo(), q))) {
                return false;
            }
        }
        if (!blank(cust) && !"全部客户".equals(cust) && !cust.equals(r.getCustName())) return false;
        if (!blank(status) && !"全部".equals(status) && !status.equals(r.getStatus())) return false;
        return true;
    }

    private FitItemView item(String name, boolean ok, String detail) {
        FitItemView v = new FitItemView();
        v.setName(name);
        v.setOk(ok);
        v.setDetail(detail);
        return v;
    }

    private List<ShLine> linesOf(Long noteId) {
        return lineMapper.selectList(new LambdaQueryWrapper<ShLine>().eq(ShLine::getNoteId, noteId).orderByAsc(ShLine::getId));
    }

    private QcTask qcOf(String dwg) {
        if (blank(dwg)) return null;
        return qcTaskMapper.selectList(new LambdaQueryWrapper<QcTask>()
                        .eq(QcTask::getDwgNo, dwg)
                        .ne(QcTask::getStatus, "已作废")
                        .orderByDesc(QcTask::getId))
                .stream()
                .filter(t -> "已生效".equals(t.getStatus()))
                .findFirst()
                .orElseGet(() -> qcTaskMapper.selectList(new LambdaQueryWrapper<QcTask>()
                                .eq(QcTask::getDwgNo, dwg)
                                .ne(QcTask::getStatus, "已作废")
                                .orderByDesc(QcTask::getId))
                        .stream().findFirst().orElse(null));
    }

    private String nextNo() {
        String prefix = "FH-" + LocalDate.parse(DEMO_DAY).format(DateTimeFormatter.ofPattern("yyMMdd")) + "-";
        int max = noteMapper.selectList(new LambdaQueryWrapper<ShNote>().likeRight(ShNote::getShipNo, prefix))
                .stream()
                .map(ShNote::getShipNo)
                .mapToInt(no -> {
                    try {
                        return Integer.parseInt(no.substring(no.lastIndexOf('-') + 1));
                    } catch (Exception e) {
                        return 0;
                    }
                })
                .max()
                .orElse(0);
        return prefix + String.format("%02d", max + 1);
    }

    private String nextRptNo() {
        String prefix = "YW-" + LocalDate.parse(DEMO_DAY).format(DateTimeFormatter.ofPattern("yyMMdd")) + "-";
        int max = reportMapper.selectList(new LambdaQueryWrapper<ShReport>().likeRight(ShReport::getRptNo, prefix))
                .stream()
                .map(ShReport::getRptNo)
                .mapToInt(no -> {
                    try {
                        return Integer.parseInt(no.substring(no.lastIndexOf('-') + 1));
                    } catch (Exception e) {
                        return 0;
                    }
                })
                .max()
                .orElse(0);
        return prefix + String.format("%02d", max + 1);
    }

    private Map<String, OdCustomer> customers() {
        Map<String, OdCustomer> map = new LinkedHashMap<>();
        customerMapper.selectList(null).forEach(c -> map.put(c.getCustCode(), c));
        return map;
    }

    private Map<Long, OdOrder> orders() {
        Map<Long, OdOrder> map = new LinkedHashMap<>();
        orderMapper.selectList(null).forEach(o -> map.put(o.getId(), o));
        return map;
    }

    private OdCustomer byCode(String code) {
        if (blank(code)) return null;
        return customerMapper.selectOne(new LambdaQueryWrapper<OdCustomer>().eq(OdCustomer::getCustCode, code));
    }

    private String custName(OdCustomer c, OdOrder o) {
        if (c == null) return o.getCustCode();
        if ("retail".equals(c.getParentCode())) return "散户";
        return c.getCustName();
    }

    private String shortLog(String s) {
        if (blank(s)) return "—";
        if (s.contains("德邦")) return "德邦";
        if (s.contains("顺丰")) return "顺丰";
        return s;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static LocalDate parseDay(String s) {
        if (blank(s)) return null;
        try {
            return LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase().contains(q);
    }

    private static int nz(Integer n) {
        return n == null ? 0 : n;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
