package com.yanwei.qc.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.qc.domain.QcTpl;
import com.yanwei.qc.mapper.QcTplMapper;
import com.yanwei.qc.support.TplLayouts;
import com.yanwei.qc.web.dto.TplSaveReq;
import com.yanwei.qc.web.dto.TplView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * @ClassName QcTplService
 * @Description 报告模板维护。发货勾选版式读已发布模板名；历史报告行不回写
 */
@Service
public class QcTplService {

    private final QcTplMapper tplMapper;

    public QcTplService(QcTplMapper tplMapper) {
        this.tplMapper = tplMapper;
    }

    public List<TplView> list() {
        return tplMapper.selectList(new LambdaQueryWrapper<QcTpl>()
                        .orderByAsc(QcTpl::getRptType)
                        .orderByDesc(QcTpl::getIsDef)
                        .orderByAsc(QcTpl::getId))
                .stream().map(this::toView).toList();
    }

    public TplView get(Long id) {
        QcTpl t = tplMapper.selectById(id);
        return t == null ? null : toView(t);
    }

    @Transactional
    public TplView create(TplSaveReq req) {
        QcTpl t = new QcTpl();
        t.setTplCode(nextCode());
        t.setTplName(blank(req == null ? null : req.getTplName()) ? "未命名模板" : req.getTplName().trim());
        t.setRptType(blank(req == null ? null : req.getRptType()) ? "质量检验报告" : req.getRptType().trim());
        t.setVer("V1");
        t.setStatus("草稿");
        t.setIsDef(0);
        t.setCompany(blank(req == null ? null : req.getCompany()) ? "沈阳市延伟电力设备配件有限公司" : req.getCompany());
        t.setTitle(blank(req == null ? null : req.getTitle()) ? defaultTitle(t.getRptType()) : req.getTitle());
        t.setLayoutJson(blank(req == null ? null : req.getLayoutJson()) ? TplLayouts.DEFAULT_JSON : req.getLayoutJson());
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.insert(t);
        return toView(t);
    }

    @Transactional
    public TplView save(Long id, TplSaveReq req) {
        QcTpl t = tplMapper.selectById(id);
        if (t == null) return null;
        if (req != null) {
            if (!blank(req.getTplName())) t.setTplName(req.getTplName().trim());
            if (!blank(req.getRptType())) t.setRptType(req.getRptType().trim());
            if (req.getCompany() != null) t.setCompany(req.getCompany());
            if (req.getTitle() != null) t.setTitle(req.getTitle());
            if (req.getLayoutJson() != null) t.setLayoutJson(req.getLayoutJson());
        }
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.updateById(t);
        return toView(t);
    }

    @Transactional
    public TplView copy(Long id) {
        QcTpl src = tplMapper.selectById(id);
        if (src == null) return null;
        TplSaveReq req = new TplSaveReq();
        req.setTplName(src.getTplName() + " 副本");
        req.setRptType(src.getRptType());
        req.setCompany(src.getCompany());
        req.setTitle(src.getTitle());
        req.setLayoutJson(src.getLayoutJson());
        return create(req);
    }

    @Transactional
    public TplView setDefault(Long id) {
        QcTpl t = tplMapper.selectById(id);
        if (t == null) return null;
        if (!"已发布".equals(t.getStatus())) throw new IllegalArgumentException("先发布，再设为发货默认");
        if (unnamed(t.getTplName())) throw new IllegalArgumentException("先给模板起名，再设为发货默认");
        List<QcTpl> same = tplMapper.selectList(new LambdaQueryWrapper<QcTpl>().eq(QcTpl::getRptType, t.getRptType()));
        for (QcTpl row : same) {
            int flag = row.getId().equals(id) ? 1 : 0;
            if (row.getIsDef() == null || row.getIsDef() != flag) {
                row.setIsDef(flag);
                tplMapper.updateById(row);
            }
        }
        return get(id);
    }

    @Transactional
    public TplView publish(Long id) {
        QcTpl t = tplMapper.selectById(id);
        if (t == null) return null;
        if (unnamed(t.getTplName())) throw new IllegalArgumentException("先给模板起名再发布，发货才能认");
        t.setVer(bump(t.getVer()));
        t.setStatus("已发布");
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.updateById(t);
        return toView(t);
    }

    @Transactional
    public boolean remove(Long id) {
        QcTpl t = tplMapper.selectById(id);
        if (t == null) return false;
        if (t.getIsDef() != null && t.getIsDef() == 1) return false;
        tplMapper.deleteById(id);
        return true;
    }

    public String nameOf(String rptType, String cust) {
        List<QcTpl> list = tplMapper.selectList(new LambdaQueryWrapper<QcTpl>()
                .eq(QcTpl::getRptType, rptType)
                .eq(QcTpl::getStatus, "已发布")
                .orderByDesc(QcTpl::getIsDef)
                .orderByAsc(QcTpl::getId));
        if (list.isEmpty()) return fallbackName(rptType, cust);
        if ("合格证".equals(rptType) && "上汽".equals(cust)) {
            for (QcTpl t : list) {
                if (nz(t.getTplName()).contains("上汽")) return t.getTplName();
            }
        }
        for (QcTpl t : list) {
            if (t.getIsDef() != null && t.getIsDef() == 1) return t.getTplName();
        }
        return list.get(0).getTplName();
    }

    private TplView toView(QcTpl t) {
        TplView v = new TplView();
        v.setId(t.getId());
        v.setTplCode(t.getTplCode());
        v.setTplName(t.getTplName());
        v.setRptType(t.getRptType());
        v.setVer(t.getVer());
        v.setStatus(t.getStatus());
        v.setIsDef(t.getIsDef() != null && t.getIsDef() == 1);
        v.setCompany(t.getCompany());
        v.setTitle(t.getTitle());
        v.setLayoutJson(blank(t.getLayoutJson()) ? TplLayouts.DEFAULT_JSON : t.getLayoutJson());
        v.setOperator(t.getOperator());
        v.setUpdatedAt(t.getUpdatedAt());
        v.setBindHint(bindHint(t));
        return v;
    }

    private String bindHint(QcTpl t) {
        String type = nz(t.getRptType());
        if (!"已发布".equals(t.getStatus())) {
            return "草稿，发货不会用。起名后点发布，发货管理勾选「" + type + "」才会套这套版式。";
        }
        if (t.getIsDef() != null && t.getIsDef() == 1) {
            return "已绑定：发货勾选「" + type + "」时默认用这份。已生成的报告不回写。";
        }
        if ("合格证".equals(type) && nz(t.getTplName()).contains("上汽")) {
            return "已绑定：上汽客户勾选合格证时优先用这份。";
        }
        return "已发布，但不是默认。发货勾选「" + type + "」时仍用该类默认模板。要点「设默认」才换绑。";
    }

    private boolean unnamed(String name) {
        return blank(name) || "未命名模板".equals(name.trim());
    }

    private String nextCode() {
        String prefix = "TPL-" + LocalDate.now().toString().replace("-", "").substring(2);
        List<QcTpl> rows = tplMapper.selectList(new LambdaQueryWrapper<QcTpl>().likeRight(QcTpl::getTplCode, prefix));
        return prefix + "-" + String.format("%02d", rows.size() + 1);
    }

    private String defaultTitle(String rptType) {
        if ("合格证".equals(rptType)) return "产品合格证";
        if ("材质单".equals(rptType)) return "材质单";
        return "质量检验报告";
    }

    private String fallbackName(String rptType, String cust) {
        if ("合格证".equals(rptType) && "上汽".equals(cust)) return "上汽专用模板";
        if ("质量检验报告".equals(rptType)) return "力学性能模板";
        return "默认模板";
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
