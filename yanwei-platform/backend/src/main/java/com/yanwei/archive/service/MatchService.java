package com.yanwei.archive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.archive.domain.ArFillTpl;
import com.yanwei.archive.domain.ArMatchPack;
import com.yanwei.archive.domain.ArMatchPackItem;
import com.yanwei.archive.domain.ArMatchRule;
import com.yanwei.archive.domain.ArchiveDoc;
import com.yanwei.archive.mapper.ArFillTplMapper;
import com.yanwei.archive.mapper.ArMatchPackItemMapper;
import com.yanwei.archive.mapper.ArMatchPackMapper;
import com.yanwei.archive.mapper.ArMatchRuleMapper;
import com.yanwei.archive.mapper.ArchiveDocMapper;
import com.yanwei.archive.web.dto.MatchBoardView;
import com.yanwei.archive.web.dto.MatchHitView;
import com.yanwei.archive.web.dto.MatchPackItemView;
import com.yanwei.archive.web.dto.MatchPackView;
import com.yanwei.archive.web.dto.MatchResolveView;
import com.yanwei.archive.web.dto.MatchRuleView;
import com.yanwei.archive.web.dto.MatchTplOpt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * @ClassName MatchService
 * @Description 订单行图号+材质对填参模板；主图号带出分图
 */
@Service
public class MatchService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ArMatchRuleMapper ruleMapper;
    private final ArMatchPackMapper packMapper;
    private final ArMatchPackItemMapper packItemMapper;
    private final ArFillTplMapper tplMapper;
    private final ArchiveDocMapper docMapper;

    public MatchService(ArMatchRuleMapper ruleMapper, ArMatchPackMapper packMapper,
                        ArMatchPackItemMapper packItemMapper, ArFillTplMapper tplMapper,
                        ArchiveDocMapper docMapper) {
        this.ruleMapper = ruleMapper;
        this.packMapper = packMapper;
        this.packItemMapper = packItemMapper;
        this.tplMapper = tplMapper;
        this.docMapper = docMapper;
    }

    public MatchBoardView board() {
        MatchBoardView view = new MatchBoardView();
        view.setRules(ruleMapper.selectList(new LambdaQueryWrapper<ArMatchRule>()
                .orderByAsc(ArMatchRule::getSortNo)
                .orderByAsc(ArMatchRule::getId)).stream().map(this::toRule).toList());
        view.setTpls(tplOpts());
        return view;
    }

    public MatchResolveView resolve(String dwg, String material) {
        String d = trim(dwg);
        String m = trim(material);
        List<MatchHitView> hits = new ArrayList<>();
        for (ArMatchRule rule : ranked()) {
            if (!dwgHit(rule.getDwgPat(), d)) continue;
            if (!matHit(rule.getMaterial(), m)) continue;
            hits.add(toHit(rule));
        }
        MatchResolveView view = new MatchResolveView();
        view.setDwg(d);
        view.setMaterial(m);
        view.setHits(hits);
        List<MatchHitView> auto = hits.stream().filter(h -> "自动".equals(h.getMatchMode())).toList();
        List<MatchHitView> manual = hits.stream().filter(h -> !"自动".equals(h.getMatchMode())).toList();
        if (auto.size() == 1) {
            view.setStatus("自动");
            view.setPicked(auto.get(0));
            view.setHint("已按图号+材质锁定填参模板。多套零件共用材质时，靠零件类型区分。");
            touch(auto.get(0).getRuleId());
        } else if (auto.size() > 1) {
            view.setStatus("需点选");
            view.setHint("多套模板同时命中，点选一套再填参。一期不自动拆零件类型。");
        } else if (!manual.isEmpty()) {
            view.setStatus("手动");
            view.setHint("无固定规则。订单完工后手选填参版，不阻断发货登记。");
        } else {
            view.setStatus("未命中");
            view.setHint("没有匹配规则。订单完工后手选填参版，不阻断发货登记。");
        }
        return view;
    }

    public MatchPackView packs(String kw) {
        String q = trim(kw);
        MatchPackView view = new MatchPackView();
        view.setItems(List.of());
        if (q.isEmpty()) {
            view.setNote("输入主图号。可试 HC-5-2001 或 W1713.1");
            return view;
        }
        ArMatchPack pack = pickPack(q);
        if (pack != null) {
            view.setMainNo(pack.getMainNo());
            view.setNote(pack.getNote());
            view.setItems(packItemMapper.selectList(new LambdaQueryWrapper<ArMatchPackItem>()
                            .eq(ArMatchPackItem::getPackId, pack.getId())
                            .orderByAsc(ArMatchPackItem::getSortNo)).stream()
                    .map(this::toPackItem).toList());
            return view;
        }
        List<ArchiveDoc> docs = docMapper.selectList(new LambdaQueryWrapper<ArchiveDoc>()
                .and(w -> w.eq(ArchiveDoc::getDwgNo, q)
                        .or().likeRight(ArchiveDoc::getDwgNo, q + "-")
                        .or().likeRight(ArchiveDoc::getDwgNo, q))
                .orderByAsc(ArchiveDoc::getDwgNo)
                .last("LIMIT 20"));
        if (docs.isEmpty()) {
            view.setNote("未命中多图号规则。可试 HC-5-2001 或 W1713.1");
            return view;
        }
        view.setMainNo(q);
        view.setNote("按图档前缀带出");
        view.setItems(docs.stream().map(this::docItem).toList());
        return view;
    }

    @Transactional
    public MatchBoardView save(List<MatchRuleView> incoming) {
        List<MatchRuleView> rows = incoming == null ? List.of() : incoming;
        Set<Long> keep = rows.stream().map(MatchRuleView::getId).filter(Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
        for (ArMatchRule old : ruleMapper.selectList(null)) {
            if (!keep.contains(old.getId())) ruleMapper.deleteById(old.getId());
        }
        int i = 0;
        for (MatchRuleView row : rows) {
            i += 10;
            ArMatchRule rec = row.getId() == null ? new ArMatchRule() : ruleMapper.selectById(row.getId());
            if (rec == null) rec = new ArMatchRule();
            rec.setDwgPat(trim(row.getDwgPat()));
            rec.setMaterial(nz(row.getMaterial()));
            rec.setPartType(nz(row.getPartType()));
            rec.setMatchMode("手动".equals(row.getMatchMode()) ? "手动" : "自动");
            rec.setSortNo(row.getSortNo() == null ? i : row.getSortNo());
            bindTpl(rec, row.getTplId(), row.getTplName());
            if (rec.getId() == null) ruleMapper.insert(rec);
            else ruleMapper.updateById(rec);
        }
        return board();
    }

    @Transactional
    public MatchBoardView add(MatchRuleView row) {
        if (row == null || blank(row.getDwgPat())) throw new IllegalArgumentException("请填写图号规则");
        Integer max = ruleMapper.selectList(null).stream()
                .map(ArMatchRule::getSortNo).filter(Objects::nonNull)
                .max(Integer::compareTo).orElse(0);
        ArMatchRule rec = new ArMatchRule();
        rec.setSortNo(max + 10);
        fill(rec, row);
        ruleMapper.insert(rec);
        return board();
    }

    @Transactional
    public MatchBoardView update(Long id, MatchRuleView row) {
        if (id == null) throw new IllegalArgumentException("规则不存在");
        if (row == null || blank(row.getDwgPat())) throw new IllegalArgumentException("请填写图号规则");
        ArMatchRule rec = ruleMapper.selectById(id);
        if (rec == null) throw new IllegalArgumentException("规则不存在");
        fill(rec, row);
        ruleMapper.updateById(rec);
        return board();
    }

    private void fill(ArMatchRule rec, MatchRuleView row) {
        rec.setDwgPat(trim(row.getDwgPat()));
        rec.setMaterial(nz(row.getMaterial()));
        rec.setPartType(nz(row.getPartType()));
        rec.setMatchMode("手动".equals(row.getMatchMode()) ? "手动" : "自动");
        bindTpl(rec, row.getTplId(), row.getTplName());
    }

    @Transactional
    public MatchBoardView remove(Long id) {
        if (id != null) ruleMapper.deleteById(id);
        return board();
    }

    private List<ArMatchRule> ranked() {
        List<ArMatchRule> all = ruleMapper.selectList(null);
        all.sort(Comparator
                .comparingInt((ArMatchRule r) -> spec(r.getDwgPat())).reversed()
                .thenComparingInt(r -> r.getSortNo() == null ? 0 : r.getSortNo())
                .thenComparingLong(r -> r.getId() == null ? 0L : r.getId()));
        return all;
    }

    private List<MatchTplOpt> tplOpts() {
        return tplMapper.selectList(new LambdaQueryWrapper<ArFillTpl>()
                        .eq(ArFillTpl::getCurrentFlag, 1)
                        .orderByAsc(ArFillTpl::getDwgNo)).stream()
                .map(t -> {
                    MatchTplOpt o = new MatchTplOpt();
                    o.setId(t.getId());
                    o.setDwgNo(t.getDwgNo());
                    o.setMaterial(t.getMaterial());
                    String ver = t.getVerNo() == null ? "" : (" V" + t.getVerNo());
                    o.setName((blank(t.getName()) ? t.getTplCode() : t.getName()) + ver);
                    return o;
                }).toList();
    }

    private void bindTpl(ArMatchRule rec, Long tplId, String tplName) {
        if (tplId != null) {
            ArFillTpl tpl = tplMapper.selectById(tplId);
            rec.setTplId(tpl == null ? null : tpl.getId());
            if (tpl != null && blank(tplName)) {
                rec.setTplName(tpl.getName() + (tpl.getVerNo() == null ? "" : (" V" + tpl.getVerNo())));
            } else {
                rec.setTplName(trim(tplName));
            }
            return;
        }
        rec.setTplId(null);
        rec.setTplName(trim(tplName));
    }

    private void touch(Long id) {
        if (id == null) return;
        ArMatchRule rec = ruleMapper.selectById(id);
        if (rec == null) return;
        rec.setLastHitAt(LocalDateTime.now().format(TS));
        ruleMapper.updateById(rec);
    }

    private ArMatchPack pickPack(String q) {
        List<ArMatchPack> all = packMapper.selectList(null);
        ArMatchPack exact = all.stream().filter(p -> q.equalsIgnoreCase(p.getMainNo())).findFirst().orElse(null);
        if (exact != null) return exact;
        return all.stream()
                .filter(p -> {
                    String m = nz(p.getMainNo());
                    return !m.isEmpty() && (m.contains(q) || q.contains(m));
                })
                .max(Comparator.comparingInt(p -> nz(p.getMainNo()).length()))
                .orElse(null);
    }

    private MatchPackItemView toPackItem(ArMatchPackItem item) {
        MatchPackItemView v = new MatchPackItemView();
        v.setDwgNo(item.getDwgNo());
        v.setNote(item.getNote());
        v.setPartType(item.getPartType());
        fillDocLink(v, item.getDwgNo());
        return v;
    }

    private MatchPackItemView docItem(ArchiveDoc doc) {
        MatchPackItemView v = new MatchPackItemView();
        v.setDwgNo(doc.getDwgNo());
        v.setNote(doc.getName());
        v.setPartType(doc.getCategory());
        v.setDocId(doc.getId());
        ArFillTpl tpl = currentTpl(doc.getId(), doc.getDwgNo());
        if (tpl != null) v.setTplId(tpl.getId());
        return v;
    }

    private void fillDocLink(MatchPackItemView v, String dwgNo) {
        if (blank(dwgNo)) return;
        ArchiveDoc doc = docMapper.selectOne(new LambdaQueryWrapper<ArchiveDoc>()
                .eq(ArchiveDoc::getDwgNo, dwgNo).last("LIMIT 1"));
        if (doc != null) v.setDocId(doc.getId());
        ArFillTpl tpl = currentTpl(v.getDocId(), dwgNo);
        if (tpl != null) v.setTplId(tpl.getId());
    }

    private ArFillTpl currentTpl(Long docId, String dwgNo) {
        LambdaQueryWrapper<ArFillTpl> q = new LambdaQueryWrapper<ArFillTpl>()
                .eq(ArFillTpl::getCurrentFlag, 1)
                .last("LIMIT 1");
        if (docId != null) q.eq(ArFillTpl::getDocId, docId);
        else if (!blank(dwgNo)) q.eq(ArFillTpl::getDwgNo, dwgNo);
        else return null;
        return tplMapper.selectOne(q);
    }

    private MatchRuleView toRule(ArMatchRule r) {
        MatchRuleView v = new MatchRuleView();
        v.setId(r.getId());
        v.setDwgPat(r.getDwgPat());
        v.setMaterial(r.getMaterial());
        v.setPartType(r.getPartType());
        v.setTplId(r.getTplId());
        v.setTplName(r.getTplName());
        v.setMatchMode(r.getMatchMode());
        v.setLastHitAt(r.getLastHitAt());
        v.setLastHit(hitLabel(r.getLastHitAt()));
        v.setSortNo(r.getSortNo());
        return v;
    }

    private MatchHitView toHit(ArMatchRule r) {
        MatchHitView v = new MatchHitView();
        v.setRuleId(r.getId());
        v.setDwgPat(r.getDwgPat());
        v.setMaterial(r.getMaterial());
        v.setPartType(r.getPartType());
        v.setTplId(r.getTplId());
        v.setTplName(r.getTplName());
        v.setMatchMode(r.getMatchMode());
        if (r.getTplId() != null) {
            ArFillTpl tpl = tplMapper.selectById(r.getTplId());
            if (tpl != null) v.setDocId(tpl.getDocId());
        }
        return v;
    }

    static boolean dwgHit(String pat, String dwg) {
        if (blank(pat) || blank(dwg)) return false;
        String p = pat.trim();
        String d = dwg.trim();
        if (!p.contains("*")) return p.equalsIgnoreCase(d);
        StringBuilder sb = new StringBuilder("(?i)");
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*') sb.append(".*");
            else sb.append(Pattern.quote(String.valueOf(c)));
        }
        return d.matches(sb.toString());
    }

    static boolean matHit(String ruleMat, String mat) {
        if (blank(ruleMat) || "（不限）".equals(ruleMat.trim()) || "*".equals(ruleMat.trim())) return true;
        if (blank(mat)) return false;
        return ruleMat.trim().equalsIgnoreCase(mat.trim());
    }

    static int spec(String pat) {
        if (blank(pat)) return 0;
        String p = pat.trim();
        if (!p.contains("*")) return 10000 + p.length();
        int lit = p.replace("*", "").length();
        int stars = p.length() - lit;
        return lit * 10 - stars;
    }

    static String hitLabel(String at) {
        if (blank(at) || at.length() < 10) return "—";
        try {
            LocalDate day = LocalDate.parse(at.substring(0, 10));
            long n = ChronoUnit.DAYS.between(day, LocalDate.now());
            if (n <= 0) return "今日";
            if (n == 1) return "昨日";
            return n + "天前";
        } catch (Exception e) {
            return "—";
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }
}
