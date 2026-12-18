package com.yanwei.archive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.yanwei.archive.domain.ArFillSpec;
import com.yanwei.archive.domain.ArFillTpl;
import com.yanwei.archive.mapper.ArFillSpecMapper;
import com.yanwei.archive.mapper.ArFillTplMapper;
import com.yanwei.archive.support.FillJson;
import com.yanwei.archive.support.FillOcr;
import com.yanwei.archive.support.FillPages;
import com.yanwei.archive.support.FillTable;
import com.yanwei.archive.support.FillVision;
import com.yanwei.archive.support.FillWord;
import com.yanwei.archive.web.dto.DocView;
import com.yanwei.archive.web.dto.FillAnchorView;
import com.yanwei.archive.web.dto.FillDocView;
import com.yanwei.archive.web.dto.FillOcrReq;
import com.yanwei.archive.web.dto.FillSaveReq;
import com.yanwei.archive.web.dto.FillSpecView;
import com.yanwei.archive.web.dto.FillTplView;
import com.yanwei.platform.identity.CurrentActor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * @ClassName FillService
 * @Description 填参挂在图档图纸上。首版抽出，以后可补传新版；不是每张图都必须有填参
 */
@Service
public class FillService {

    private final ArFillTplMapper tplMapper;
    private final ArFillSpecMapper specMapper;
    private final ArchiveDocService archiveDocService;

    public FillService(ArFillTplMapper tplMapper, ArFillSpecMapper specMapper, ArchiveDocService archiveDocService) {
        this.tplMapper = tplMapper;
        this.specMapper = specMapper;
        this.archiveDocService = archiveDocService;
    }

    public List<FillDocView> docs(String tree, String kw) {
        return archiveDocService.list(kw, null, null, null, "全部版本", tree, null)
                .stream().map(this::withFill).toList();
    }

    public List<FillTplView> list(Long docId, String dwg) {
        LambdaQueryWrapper<ArFillTpl> q = new LambdaQueryWrapper<ArFillTpl>()
                .orderByAsc(ArFillTpl::getVerNo)
                .orderByAsc(ArFillTpl::getId);
        if (docId != null) q.eq(ArFillTpl::getDocId, docId);
        else if (!blank(dwg)) q.eq(ArFillTpl::getDwgNo, dwg.trim());
        return tplMapper.selectList(q).stream().map(this::toView).toList();
    }

    public FillTplView get(Long id) {
        ArFillTpl t = tplMapper.selectById(id);
        return t == null ? null : toView(t);
    }

    @Transactional
    public FillTplView create(FillSaveReq req) {
        if (req == null || req.getDocId() == null) throw new IllegalStateException("填参必须挂在图档图纸上");
        DocView doc = archiveDocService.get(req.getDocId());
        if (doc == null) throw new IllegalStateException("图档不存在");
        List<ArFillTpl> old = byDoc(doc.getId());
        int nextVer = old.stream().mapToInt(t -> nz(t.getVerNo())).max().orElse(0) + 1;
        if ((req.getSpecs() == null || req.getSpecs().isEmpty()) && !old.isEmpty()) {
            ArFillTpl src = currentOf(old);
            req.setSpecs(specSaves(src.getId()));
            if (req.getCols() == null || req.getCols().isEmpty()) req.setCols(FillJson.cols(src.getColsJson()));
        }
        demote(doc.getId());
        ArFillTpl t = new ArFillTpl();
        t.setDocId(doc.getId());
        t.setVerNo(nextVer);
        t.setCurrentFlag(1);
        t.setDwgNo(blank(req.getDwgNo()) ? doc.getDwgNo() : req.getDwgNo().trim());
        t.setTplCode(codeOf(t.getDwgNo(), nextVer));
        t.setName(blank(req.getName()) ? doc.getName() : req.getName().trim());
        t.setMaterial(blank(req.getMaterial()) ? nz(doc.getMaterial()) : req.getMaterial());
        t.setStandard(blank(req.getStandard()) ? nz(doc.getStandard()) : req.getStandard());
        t.setImageKind(blank(req.getImageKind()) ? "jpeg" : req.getImageKind());
        t.setImageBody(req.getImageBody());
        t.setAnchorsJson(FillJson.write(req.getAnchors() == null ? List.of() : req.getAnchors()));
        t.setColsJson(FillJson.write(req.getCols() == null || req.getCols().isEmpty()
                ? defaultCols() : req.getCols()));
        t.setStatus("草稿");
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.insert(t);
        replaceSpecs(t.getId(), req.getSpecs());
        return toView(t);
    }

    @Transactional
    public FillTplView save(Long id, FillSaveReq req) {
        ArFillTpl t = tplMapper.selectById(id);
        if (t == null) return null;
        if (!blank(req.getDwgNo())) t.setDwgNo(req.getDwgNo().trim());
        if (!blank(req.getName())) t.setName(req.getName().trim());
        if (req.getMaterial() != null) t.setMaterial(req.getMaterial());
        if (req.getStandard() != null) t.setStandard(req.getStandard());
        if (!blank(req.getImageKind())) t.setImageKind(req.getImageKind());
        if (req.getImageBody() != null) t.setImageBody(req.getImageBody());
        if (req.getAnchors() != null) t.setAnchorsJson(FillJson.write(req.getAnchors()));
        if (req.getCols() != null) t.setColsJson(FillJson.write(req.getCols()));
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.updateById(t);
        if (req.getSpecs() != null) replaceSpecs(id, req.getSpecs());
        return toView(tplMapper.selectById(id));
    }

    @Transactional
    public FillTplView confirm(Long id) {
        ArFillTpl t = tplMapper.selectById(id);
        if (t == null) return null;
        t.setStatus("已复核");
        t.setOperator(CurrentActor.name());
        t.setUpdatedAt(nowStamp());
        tplMapper.updateById(t);
        return toView(t);
    }

    public List<FillAnchorView> ocr(FillOcrReq req) {
        if (req == null) return List.of();
        return FillOcr.scan(req.getImageKind(), req.getImageBody(), req.getCols());
    }

    @Transactional
    public FillTplView ingest(MultipartFile file, Long docId) {
        if (docId == null) throw new IllegalStateException("先选图文档里的图纸");
        if (file == null || file.isEmpty()) throw new IllegalStateException("没有文件");
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new IllegalStateException("读文件失败");
        }
        List<FillPages.Page> pages = FillPages.from(file.getOriginalFilename(), bytes);
        if (pages.isEmpty()) throw new IllegalStateException("文档没有出成页图，请传 doc / docx / pdf 或图纸原图");
        List<FillWord> words = new ArrayList<>();
        List<FillAnchorView> anchors = List.of();
        FillPages.Page draw = pages.get(0);
        for (FillPages.Page page : pages) {
            List<FillWord> pageWords = (page.words != null && !page.words.isEmpty())
                    ? page.words
                    : FillVision.words(page.kind, page.body);
            words.addAll(pageWords);
            List<FillAnchorView> letters = FillOcr.letters(pageWords, defaultCols());
            if (letters.size() > anchors.size()) {
                anchors = letters;
                draw = page;
            }
        }
        FillTable.Hit table = FillTable.parse(words, defaultCols());
        FillSaveReq req = new FillSaveReq();
        req.setDocId(docId);
        req.setImageKind(draw.kind);
        req.setImageBody(draw.body);
        req.setAnchors(anchors);
        req.setCols(table.cols);
        req.setSpecs(table.specs);
        return create(req);
    }

    private FillDocView withFill(DocView doc) {
        List<ArFillTpl> vers = byDoc(doc.getId());
        FillDocView v = new FillDocView();
        v.setId(doc.getId());
        v.setDwgNo(doc.getDwgNo());
        v.setName(doc.getName());
        v.setSpec(doc.getSpec());
        v.setMaterial(doc.getMaterial());
        v.setStandard(doc.getStandard());
        v.setCustomer(doc.getCustomer());
        v.setCategory(doc.getCategory());
        v.setSecret(doc.getSecret());
        v.setStatus(doc.getStatus());
        v.setVerCount(vers.size());
        if (vers.isEmpty()) {
            v.setFillStatus("未生成");
            v.setVerNo(0);
            return v;
        }
        ArFillTpl cur = currentOf(vers);
        v.setFillStatus(blank(cur.getStatus()) ? "草稿" : cur.getStatus());
        v.setCurrentTplId(cur.getId());
        v.setVerNo(nz(cur.getVerNo()));
        return v;
    }

    private List<ArFillTpl> byDoc(Long docId) {
        return tplMapper.selectList(new LambdaQueryWrapper<ArFillTpl>()
                .eq(ArFillTpl::getDocId, docId)
                .orderByAsc(ArFillTpl::getVerNo)
                .orderByAsc(ArFillTpl::getId));
    }

    private ArFillTpl currentOf(List<ArFillTpl> vers) {
        return vers.stream().filter(t -> nz(t.getCurrentFlag()) == 1).findFirst()
                .orElse(vers.get(vers.size() - 1));
    }

    private void demote(Long docId) {
        tplMapper.update(null, new LambdaUpdateWrapper<ArFillTpl>()
                .eq(ArFillTpl::getDocId, docId)
                .set(ArFillTpl::getCurrentFlag, 0));
    }

    private List<FillSaveReq.FillSpecSave> specSaves(Long tplId) {
        List<FillSaveReq.FillSpecSave> out = new ArrayList<>();
        for (ArFillSpec s : specMapper.selectList(new LambdaQueryWrapper<ArFillSpec>()
                .eq(ArFillSpec::getTplId, tplId)
                .orderByAsc(ArFillSpec::getSortNo)
                .orderByAsc(ArFillSpec::getId))) {
            FillSaveReq.FillSpecSave row = new FillSaveReq.FillSpecSave();
            row.setSpec(s.getSpec());
            row.setQty(s.getQty());
            row.setValues(FillJson.values(s.getValuesJson()));
            row.setSortNo(s.getSortNo());
            out.add(row);
        }
        return out;
    }

    private void replaceSpecs(Long tplId, List<FillSaveReq.FillSpecSave> specs) {
        specMapper.delete(new LambdaQueryWrapper<ArFillSpec>().eq(ArFillSpec::getTplId, tplId));
        if (specs == null) return;
        int i = 0;
        for (FillSaveReq.FillSpecSave row : specs) {
            if (row == null || blank(row.getSpec())) continue;
            ArFillSpec s = new ArFillSpec();
            s.setTplId(tplId);
            s.setSpec(row.getSpec().trim());
            s.setQty(row.getQty() == null ? 0 : row.getQty());
            s.setValuesJson(FillJson.writeMap(row.getValues() == null ? Map.of() : row.getValues()));
            s.setSortNo(row.getSortNo() == null ? (i + 1) * 10 : row.getSortNo());
            specMapper.insert(s);
            i++;
        }
    }

    private FillTplView toView(ArFillTpl t) {
        FillTplView v = new FillTplView();
        v.setId(t.getId());
        v.setDocId(t.getDocId());
        v.setVerNo(nz(t.getVerNo()));
        v.setCurrent(nz(t.getCurrentFlag()) == 1);
        v.setTplCode(t.getTplCode());
        v.setDwgNo(t.getDwgNo());
        v.setName(t.getName());
        v.setMaterial(t.getMaterial());
        v.setStandard(t.getStandard());
        if ("res".equalsIgnoreCase(t.getImageKind())) {
            v.setImageKind("jpeg");
            v.setImageBody(FillPages.resourceDataUrl(t.getImageBody()));
        } else {
            v.setImageKind(t.getImageKind());
            v.setImageBody(t.getImageBody());
        }
        v.setAnchors(FillJson.anchors(t.getAnchorsJson()));
        v.setCols(FillJson.cols(t.getColsJson()));
        v.setStatus(t.getStatus());
        v.setOperator(t.getOperator());
        v.setUpdatedAt(t.getUpdatedAt());
        v.setSpecs(specMapper.selectList(new LambdaQueryWrapper<ArFillSpec>()
                        .eq(ArFillSpec::getTplId, t.getId())
                        .orderByAsc(ArFillSpec::getSortNo)
                        .orderByAsc(ArFillSpec::getId))
                .stream().map(this::toSpec).toList());
        return v;
    }

    private FillSpecView toSpec(ArFillSpec s) {
        FillSpecView v = new FillSpecView();
        v.setId(s.getId());
        v.setSpec(s.getSpec());
        v.setQty(s.getQty());
        v.setValues(FillJson.values(s.getValuesJson()));
        v.setSortNo(s.getSortNo());
        return v;
    }

    private String codeOf(String dwg, int ver) {
        String base = dwg.replaceAll("[^A-Za-z0-9._-]", "");
        if (base.isBlank()) base = "TPL";
        String code = ver <= 1 ? base : base + "-v" + ver;
        ArFillTpl hit = tplMapper.selectOne(new LambdaQueryWrapper<ArFillTpl>().eq(ArFillTpl::getTplCode, code));
        if (hit == null) return code;
        return code + "-" + System.currentTimeMillis() % 100000;
    }

    private List<String> defaultCols() {
        List<String> cols = new ArrayList<>();
        cols.addAll(List.of("d1", "d2", "d3", "d4", "d5", "d6"));
        cols.addAll(List.of("l1", "l2", "l3", "l4", "l5", "l6", "l7", "C", "L"));
        return cols;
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

    private int nz(Integer n) {
        return n == null ? 0 : n;
    }
}
