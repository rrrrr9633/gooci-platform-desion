package com.yanwei.qc.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.qc.domain.QcItem;
import com.yanwei.qc.domain.QcTask;
import com.yanwei.qc.mapper.QcItemMapper;
import com.yanwei.qc.mapper.QcTaskMapper;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.platform.hub.HubNoticeClient;
import com.yanwei.qc.support.QcTemplates;
import com.yanwei.qc.web.dto.GenerateReq;
import com.yanwei.qc.web.dto.ItemSaveReq;
import com.yanwei.qc.web.dto.ItemView;
import com.yanwei.qc.web.dto.TabView;
import com.yanwei.qc.web.dto.TaskBoardView;
import com.yanwei.qc.web.dto.TaskCreateReq;
import com.yanwei.qc.web.dto.TaskSaveReq;
import com.yanwei.qc.web.dto.TaskView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * @ClassName QcService
 * @Description 检验任务检索、建单、填报、按区间生成实测值、提交/审核/作废
 */
@Service
public class QcService {

    private static final List<String> TAB_CODES = List.of("全部", "待检", "检验中", "待审核", "已生效", "已作废");
    private static final String DEMO_DAY = "2026-11-24";

    private final QcTaskMapper taskMapper;
    private final QcItemMapper itemMapper;
    private final QcStdService stdService;
    private final HubNoticeClient hub;

    public QcService(QcTaskMapper taskMapper, QcItemMapper itemMapper, QcStdService stdService, HubNoticeClient hub) {
        this.taskMapper = taskMapper;
        this.itemMapper = itemMapper;
        this.stdService = stdService;
        this.hub = hub;
    }

    public TaskBoardView board(String kw, String cust, String type, String from, String to,
                               String status, String today, String overdue, String day) {
        String d = blank(day) ? DEMO_DAY : day;
        List<QcTask> all = taskMapper.selectList(
                new LambdaQueryWrapper<QcTask>().orderByDesc(QcTask::getCreatedAt).orderByDesc(QcTask::getId));
        List<QcTask> matched = all.stream()
                .filter(t -> matchBase(t, kw, cust, type, from, to))
                .toList();

        TaskBoardView board = new TaskBoardView();
        for (String code : TAB_CODES) {
            TabView tab = new TabView();
            tab.setCode(code);
            tab.setName(code);
            tab.setQty((int) matched.stream().filter(t -> "全部".equals(code) || code.equals(t.getStatus())).count());
            board.getTabs().add(tab);
        }
        List<QcTask> pending = matched.stream().filter(t -> "待检".equals(t.getStatus())).toList();
        board.setTodayQty((int) pending.stream().filter(t -> createdDay(t).equals(d)).count());
        List<String> overdueNos = pending.stream()
                .filter(t -> !blank(t.getDueDate()) && t.getDueDate().compareTo(d) < 0)
                .map(QcTask::getTaskNo)
                .toList();
        board.setOverdueQty(overdueNos.size());
        board.setOverdueNos(overdueNos);
        board.setCusts(all.stream().map(QcTask::getCustName).filter(n -> !blank(n)).distinct().toList());
        board.setTypes(QcTemplates.types());
        board.setGrades(stdService.gradeCodes());
        board.setProdTypes(List.of("螺栓", "螺母", "垫片"));

        List<QcTask> rows = matched;
        if ("1".equals(today)) {
            rows = rows.stream().filter(t -> "待检".equals(t.getStatus()) && createdDay(t).equals(d)).toList();
        } else if ("1".equals(overdue)) {
            rows = rows.stream().filter(t -> isOverdue(t, d)).toList();
        } else if (!blank(status) && !"全部".equals(status)) {
            rows = rows.stream().filter(t -> status.equals(t.getStatus())).toList();
        }
        board.setRows(rows.stream().map(t -> toView(t, false, List.of(), d)).toList());
        return board;
    }

    public TaskView get(Long id) {
        QcTask task = taskMapper.selectById(id);
        if (task == null) return null;
        List<QcItem> items = itemsOf(id);
        return toView(task, true, items, DEMO_DAY);
    }

    @Transactional
    public TaskView create(TaskCreateReq req) {
        if (req == null || blank(req.getDwgNo())) return null;
        String type = blank(req.getInspectType()) ? "力学性能(拉伸)" : req.getInspectType();
        QcTemplates.TypeDef def = QcTemplates.of(type);
        String material = blank(req.getMaterial()) ? def.material() : req.getMaterial().trim();
        String prod = blank(req.getProdType()) ? QcStdService.guessProd(req.getName(), type) : req.getProdType().trim();
        List<QcItem> items = stdService.itemsFor(material, prod, type);
        if (items.isEmpty()) items = QcTemplates.itemsOf(type, null);
        String stdRef = stdService.stdRefOf(material, prod, type);
        QcTask task = new QcTask();
        task.setTaskNo(nextNo());
        task.setDwgNo(req.getDwgNo().trim());
        task.setName(req.getName());
        task.setSpec(req.getSpec());
        task.setBatchNo(blank(req.getBatchNo()) ? ("P" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd")) + "99") : req.getBatchNo());
        task.setQty(req.getQty() == null ? 0 : req.getQty());
        task.setInspectType(def.type());
        task.setStatus("待检");
        task.setInspector(blank(req.getInspector()) ? "陈质检" : req.getInspector());
        task.setCreatedAt(nowStamp());
        task.setCustName(blank(req.getCustName()) ? "哈汽" : req.getCustName());
        task.setMaterial(material);
        task.setStdRef(blank(stdRef) ? def.stdRef() : stdRef);
        task.setEquipment(def.equipment());
        task.setTemperature("22.5");
        task.setHumidity("48");
        task.setInspectDate(DEMO_DAY);
        task.setDueDate(blank(req.getDueDate()) ? DEMO_DAY : req.getDueDate());
        task.setConclusion("合格（待系统判定确认）");
        task.setApprover("待审核");
        task.setSource(blank(req.getSource()) ? "手工" : req.getSource());
        task.setReportNo(task.getTaskNo().replace("JY-", "YW-"));
        taskMapper.insert(task);
        int n = 1;
        for (QcItem item : items) {
            item.setTaskId(task.getId());
            item.setLineNo(n++);
            itemMapper.insert(item);
        }
        return get(task.getId());
    }

    @Transactional
    public TaskView save(Long id, TaskSaveReq req) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || frozen(task)) return get(id);
        if (req != null) {
            if (req.getEquipment() != null) task.setEquipment(req.getEquipment());
            if (req.getTemperature() != null) task.setTemperature(req.getTemperature());
            if (req.getHumidity() != null) task.setHumidity(req.getHumidity());
            if (req.getInspector() != null) task.setInspector(req.getInspector());
            if (req.getInspectDate() != null) task.setInspectDate(req.getInspectDate());
            if (req.getNote() != null) task.setNote(req.getNote());
            for (ItemSaveReq row : req.getItems() == null ? List.<ItemSaveReq>of() : req.getItems()) {
                QcItem item = itemMapper.selectById(row.getId());
                if (item == null || !id.equals(item.getTaskId())) continue;
                item.setV1(row.getV1());
                item.setV2(row.getV2());
                item.setV3(row.getV3());
                if (row.getLock1() != null) item.setLock1(row.getLock1() ? 1 : 0);
                if (row.getLock2() != null) item.setLock2(row.getLock2() ? 1 : 0);
                if (row.getLock3() != null) item.setLock3(row.getLock3() ? 1 : 0);
                item.setJudge(judge(item));
                itemMapper.updateById(item);
            }
        }
        if ("待检".equals(task.getStatus())) task.setStatus("检验中");
        refreshConclusion(task);
        taskMapper.updateById(task);
        return get(id);
    }

    @Transactional
    public TaskView generate(Long id, GenerateReq req) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || frozen(task)) return get(id);
        String scope = req == null || blank(req.getScope()) ? "all" : req.getScope();
        Integer col = req == null ? null : req.getCol();
        Long itemId = req == null ? null : req.getItemId();
        for (QcItem item : itemsOf(id)) {
            if ("row".equals(scope) && (itemId == null || !itemId.equals(item.getId()))) continue;
            fill(item, 1, !"col".equals(scope) || (col != null && col == 1));
            fill(item, 2, !"col".equals(scope) || (col != null && col == 2));
            fill(item, 3, !"col".equals(scope) || (col != null && col == 3));
            item.setJudge(judge(item));
            itemMapper.updateById(item);
        }
        if ("待检".equals(task.getStatus())) task.setStatus("检验中");
        refreshConclusion(task);
        taskMapper.updateById(task);
        return get(id);
    }

    @Transactional
    public TaskView submit(Long id) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || frozen(task)) return get(id);
        List<QcItem> items = itemsOf(id);
        if (items.stream().anyMatch(i -> "待生成".equals(i.getJudge()))) return get(id);
        task.setStatus("待审核");
        refreshConclusion(task);
        taskMapper.updateById(task);
        pushReview(task);
        return get(id);
    }

    @Transactional
    public TaskView approve(Long id) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || !"待审核".equals(task.getStatus())) return get(id);
        task.setStatus("已生效");
        task.setApprover(CurrentActor.name());
        taskMapper.updateById(task);
        closeReview(task, "检验单 " + nz(task.getTaskNo()) + " 已审核生效");
        return get(id);
    }

    @Transactional
    public TaskView reject(Long id) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || !"待审核".equals(task.getStatus())) return get(id);
        task.setStatus("检验中");
        task.setApprover("待审核");
        taskMapper.updateById(task);
        closeReview(task, "检验单 " + nz(task.getTaskNo()) + " 已退回");
        return get(id);
    }

    @Transactional
    public TaskView voidTask(Long id) {
        QcTask task = taskMapper.selectById(id);
        if (task == null || "已生效".equals(task.getStatus()) || "已作废".equals(task.getStatus())) return get(id);
        task.setStatus("已作废");
        taskMapper.updateById(task);
        closeReview(task, "检验单 " + nz(task.getTaskNo()) + " 已作废");
        return get(id);
    }

    private List<QcItem> itemsOf(Long taskId) {
        return itemMapper.selectList(new LambdaQueryWrapper<QcItem>()
                .eq(QcItem::getTaskId, taskId).orderByAsc(QcItem::getLineNo));
    }

    private boolean matchBase(QcTask t, String kw, String cust, String type, String from, String to) {
        if (!blank(cust) && !"全部客户".equals(cust) && !cust.equals(t.getCustName())) return false;
        if (!blank(type) && !"全部类型".equals(type) && !type.equals(t.getInspectType())) return false;
        String day = createdDay(t);
        if (!blank(from) && day.compareTo(from) < 0) return false;
        if (!blank(to) && day.compareTo(to) > 0) return false;
        if (blank(kw)) return true;
        String hay = String.join(" ",
                nz(t.getTaskNo()), nz(t.getDwgNo()), nz(t.getName()), nz(t.getSpec()),
                nz(t.getBatchNo()), nz(t.getCustName()), nz(t.getInspectType()));
        return hay.contains(kw.trim());
    }

    private TaskView toView(QcTask t, boolean withItems, List<QcItem> items, String day) {
        TaskView v = new TaskView();
        v.setId(t.getId());
        v.setTaskNo(t.getTaskNo());
        v.setDwgNo(t.getDwgNo());
        v.setName(t.getName());
        v.setSpec(t.getSpec());
        v.setBatchNo(t.getBatchNo());
        v.setQty(t.getQty());
        v.setInspectType(t.getInspectType());
        v.setStatus(t.getStatus());
        v.setInspector(t.getInspector());
        v.setCreatedAt(t.getCreatedAt());
        v.setCustName(t.getCustName());
        v.setMaterial(t.getMaterial());
        v.setStdRef(t.getStdRef());
        v.setEquipment(t.getEquipment());
        v.setTemperature(t.getTemperature());
        v.setHumidity(t.getHumidity());
        v.setInspectDate(t.getInspectDate());
        v.setDueDate(t.getDueDate());
        v.setConclusion(t.getConclusion());
        v.setNote(t.getNote());
        v.setApprover(t.getApprover());
        v.setSource(t.getSource());
        v.setReportNo(t.getReportNo());
        v.setOverdue(isOverdue(t, day));
        if (withItems) v.setItems(items.stream().map(this::toItem).toList());
        return v;
    }

    private ItemView toItem(QcItem i) {
        ItemView v = new ItemView();
        v.setId(i.getId());
        v.setLineNo(i.getLineNo());
        v.setItemName(i.getItemName());
        v.setUnit(i.getUnit());
        v.setStdText(i.getStdText());
        v.setLoVal(i.getLoVal());
        v.setHiVal(i.getHiVal());
        v.setDecPlaces(i.getDecPlaces());
        v.setStdRef(i.getStdRef());
        v.setV1(i.getV1());
        v.setV2(i.getV2());
        v.setV3(i.getV3());
        v.setLock1(i.getLock1() != null && i.getLock1() == 1);
        v.setLock2(i.getLock2() != null && i.getLock2() == 1);
        v.setLock3(i.getLock3() != null && i.getLock3() == 1);
        v.setJudge(i.getJudge());
        return v;
    }

    private void fill(QcItem item, int col, boolean apply) {
        if (!apply) return;
        if (col == 1 && item.getLock1() != null && item.getLock1() == 1) return;
        if (col == 2 && item.getLock2() != null && item.getLock2() == 1) return;
        if (col == 3 && item.getLock3() != null && item.getLock3() == 1) return;
        String val = genVal(item.getLoVal(), item.getHiVal(), item.getDecPlaces() == null ? 0 : item.getDecPlaces());
        if (col == 1) item.setV1(val);
        if (col == 2) item.setV2(val);
        if (col == 3) item.setV3(val);
    }

    static String genVal(BigDecimal lo, BigDecimal hi, int dec) {
        double l = lo == null ? 0 : lo.doubleValue();
        double h = hi == null ? l : hi.doubleValue();
        if (h <= l) return BigDecimal.valueOf(l).setScale(dec, RoundingMode.HALF_UP).toPlainString();
        double mid = (l + h) / 2;
        double sd = (h - l) / 6;
        double m = (h - l) * 0.05;
        double v = mid + (ThreadLocalRandom.current().nextDouble() - 0.5) * 2 * sd * 1.3;
        v = Math.max(l + m, Math.min(h - m, v));
        return BigDecimal.valueOf(v).setScale(dec, RoundingMode.HALF_UP).toPlainString();
    }

    private String judge(QcItem item) {
        List<String> vs = List.of(nz(item.getV1()), nz(item.getV2()), nz(item.getV3()));
        if (vs.stream().anyMatch(this::blank)) return "待生成";
        BigDecimal lo = item.getLoVal() == null ? BigDecimal.ZERO : item.getLoVal();
        BigDecimal hi = item.getHiVal() == null ? lo : item.getHiVal();
        for (String s : vs) {
            try {
                BigDecimal n = new BigDecimal(s);
                if (n.compareTo(lo) < 0 || n.compareTo(hi) > 0) return "超差";
            } catch (NumberFormatException e) {
                return "超差";
            }
        }
        return "合格";
    }

    private void refreshConclusion(QcTask task) {
        List<String> judges = itemsOf(task.getId()).stream().map(QcItem::getJudge).toList();
        if (judges.stream().anyMatch(j -> "超差".equals(j))) {
            task.setConclusion("存在超差项，须走不合格评审");
        } else if (judges.stream().anyMatch(j -> "待生成".equals(j) || blank(j))) {
            task.setConclusion("合格（待系统判定确认）");
        } else {
            task.setConclusion("合格");
        }
    }

    private String nextNo() {
        String prefix = "JY-" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd")) + "-";
        List<QcTask> rows = taskMapper.selectList(new LambdaQueryWrapper<QcTask>().likeRight(QcTask::getTaskNo, prefix));
        int max = 0;
        for (QcTask t : rows) {
            String no = t.getTaskNo();
            int i = no.lastIndexOf('-');
            if (i < 0) continue;
            try {
                max = Math.max(max, Integer.parseInt(no.substring(i + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return prefix + String.format("%03d", max + 1);
    }

    private boolean frozen(QcTask task) {
        return "已生效".equals(task.getStatus()) || "已作废".equals(task.getStatus());
    }

    private boolean isOverdue(QcTask t, String day) {
        return "待检".equals(t.getStatus()) && !blank(t.getDueDate()) && t.getDueDate().compareTo(day) < 0;
    }

    private String createdDay(QcTask t) {
        String s = nz(t.getCreatedAt());
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private String nowStamp() {
        return LocalDate.now() + " " + java.time.LocalTime.now().withNano(0).toString().substring(0, 5);
    }

    private boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private String nz(String s) {
        return s == null ? "" : s;
    }

    private String reviewSource(QcTask task) {
        return "qc:task:" + task.getId();
    }

    private void pushReview(QcTask task) {
        String no = nz(task.getTaskNo());
        hub.upsertTodo(
                HubNoticeClient.APP_QC,
                reviewSource(task),
                "质量检验",
                "待审核",
                "检验单 " + no + " 待审核",
                "/inspection/" + task.getId());
        hub.inbox(HubNoticeClient.APP_QC, reviewSource(task) + ":submit", "检验单 " + no + " 已提交审核");
    }

    private void closeReview(QcTask task, String inboxText) {
        hub.done(HubNoticeClient.APP_QC, reviewSource(task));
        hub.inbox(HubNoticeClient.APP_QC, reviewSource(task) + ":done", inboxText);
    }
}
