package com.yanwei.archive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.archive.domain.ArchiveDoc;
import com.yanwei.archive.domain.ArchiveTreeNode;
import com.yanwei.archive.mapper.ArchiveDocMapper;
import com.yanwei.archive.mapper.ArchiveTreeMapper;
import com.yanwei.archive.support.JsonLists;
import com.yanwei.archive.web.dto.DocCreateReq;
import com.yanwei.archive.web.dto.DocView;
import com.yanwei.archive.web.dto.TreeBoardView;
import com.yanwei.archive.web.dto.TreeNodeView;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * @ClassName ArchiveDocService
 * @Description 图档库检索、树、入库。填参版本挂在图纸上，由 FillService 维护
 */
@Service
public class ArchiveDocService {

    private final ArchiveDocMapper docMapper;
    private final ArchiveTreeMapper treeMapper;

    public ArchiveDocService(ArchiveDocMapper docMapper, ArchiveTreeMapper treeMapper) {
        this.docMapper = docMapper;
        this.treeMapper = treeMapper;
    }

    public TreeBoardView tree() {
        List<ArchiveTreeNode> rows = treeMapper.selectList(
                new LambdaQueryWrapper<ArchiveTreeNode>().orderByAsc(ArchiveTreeNode::getSortNo));
        Map<String, TreeNodeView> byCode = rows.stream().collect(Collectors.toMap(
                ArchiveTreeNode::getNodeCode,
                this::toNode,
                (a, b) -> a));
        TreeBoardView board = new TreeBoardView();
        for (ArchiveTreeNode row : rows) {
            TreeNodeView node = byCode.get(row.getNodeCode());
            if (row.getParentCode() == null) {
                board.getNodes().add(node);
            } else {
                TreeNodeView parent = byCode.get(row.getParentCode());
                if (parent != null) parent.getChildren().add(node);
            }
        }
        board.getQuick().add(quick("recent-upload", "最近上传", countFlag(ArchiveDoc::getRecentUpload)));
        board.getQuick().add(quick("recent-print", "最近打印", countFlag(ArchiveDoc::getRecentPrint)));
        board.getQuick().add(quick("pending-link", "待挂接", countFlag(ArchiveDoc::getPendingLink)));
        board.getQuick().add(quick("no-dwg", "无图号产品", countFlag(ArchiveDoc::getNoDwg)));
        return board;
    }

    public List<DocView> list(String kw, String customer, String category, String secret,
                              String status, String tree, String quick) {
        return docMapper.selectList(new LambdaQueryWrapper<ArchiveDoc>().orderByDesc(ArchiveDoc::getId))
                .stream()
                .filter(doc -> match(doc, kw, customer, category, secret, status, tree, quick))
                .map(this::toView)
                .toList();
    }

    public DocView get(Long id) {
        ArchiveDoc doc = docMapper.selectById(id);
        return doc == null ? null : toView(doc);
    }

    public DocView create(DocCreateReq req) {
        ArchiveDoc doc = new ArchiveDoc();
        doc.setDwgNo(req.getDwgNo());
        doc.setName(blank(req.getName()) ? req.getDwgNo() : req.getName());
        doc.setVersion(blank(req.getVersion()) ? "A" : req.getVersion());
        doc.setSecret(blank(req.getSecret()) ? "内部" : req.getSecret());
        doc.setCategory(blank(req.getCategory()) ? "产品图纸" : req.getCategory());
        doc.setStatus("临时");
        doc.setCustomer("其他");
        doc.setOrderCount(0);
        doc.setPageCount(1);
        doc.setPendingLink(1);
        doc.setRecentUpload(1);
        doc.setProductsJson("[]");
        doc.setVersionsJson("[]");
        doc.setLogsJson("[]");
        docMapper.insert(doc);
        return toView(doc);
    }

    public void voidDoc(Long id) {
        ArchiveDoc doc = docMapper.selectById(id);
        if (doc == null) return;
        doc.setStatus("作废");
        docMapper.updateById(doc);
    }

    private boolean match(ArchiveDoc doc, String kw, String customer, String category, String secret,
                          String status, String tree, String quick) {
        if (!blank(kw)) {
            String q = kw.toLowerCase();
            boolean hit = contains(doc.getDwgNo(), q) || contains(doc.getName(), q) || contains(doc.getMaterial(), q);
            if (!hit) return false;
        }
        if (!blank(customer) && !"全部客户".equals(customer) && !customer.equals(doc.getCustomer())) return false;
        if (!blank(category) && !"全部类别".equals(category) && !category.equals(doc.getCategory())) return false;
        if (!blank(secret) && !"全部密级".equals(secret) && !secret.equals(doc.getSecret())) return false;
        if (!blank(status) && !"全部版本".equals(status) && !status.equals(doc.getStatus())) return false;
        if (!matchTree(doc, tree)) return false;
        if ("recent-upload".equals(quick) && nz(doc.getRecentUpload()) == 0) return false;
        if ("recent-print".equals(quick) && nz(doc.getRecentPrint()) == 0) return false;
        if ("pending-link".equals(quick) && nz(doc.getPendingLink()) == 0) return false;
        if ("no-dwg".equals(quick) && nz(doc.getNoDwg()) == 0) return false;
        return true;
    }

    private boolean matchTree(ArchiveDoc doc, String tree) {
        if (blank(tree) || "all".equals(tree)) return true;
        return switch (tree) {
            case "HC" -> "哈汽".equals(doc.getCustomer());
            case "HC-bolt" -> "哈汽".equals(doc.getCustomer()) && contains(doc.getName(), "螺栓");
            case "HC-nut" -> "哈汽".equals(doc.getCustomer()) && contains(doc.getName(), "螺母");
            case "HC-washer" -> "哈汽".equals(doc.getCustomer()) && contains(doc.getName(), "垫片");
            case "DQ" -> "东汽".equals(doc.getCustomer());
            case "SQ" -> "上汽".equals(doc.getCustomer());
            case "GB" -> "国标".equals(doc.getCustomer());
            case "CH" -> "测绘".equals(doc.getCustomer());
            case "QT" -> "其他".equals(doc.getCustomer());
            default -> true;
        };
    }

    private DocView toView(ArchiveDoc doc) {
        DocView view = new DocView();
        view.setId(doc.getId());
        view.setDwgNo(doc.getDwgNo());
        view.setName(doc.getName());
        view.setSpec(doc.getSpec());
        view.setMaterial(doc.getMaterial());
        view.setVersion(doc.getVersion());
        view.setStatus(doc.getStatus());
        view.setSecret(doc.getSecret());
        view.setCustomer(doc.getCustomer());
        view.setCategory(doc.getCategory());
        view.setOrderCount(doc.getOrderCount());
        view.setLastPrintAt(doc.getLastPrintAt());
        view.setPageCount(doc.getPageCount());
        view.setStandard(doc.getStandard());
        view.setWeight(doc.getWeight());
        view.setProcess(doc.getProcess());
        view.setCustomerScope(doc.getCustomerScope());
        view.setPreviewTitle(doc.getPreviewTitle());
        view.setProducts(JsonLists.read(doc.getProductsJson()));
        view.setVersions(JsonLists.read(doc.getVersionsJson()));
        view.setLogs(JsonLists.read(doc.getLogsJson()));
        view.setRecentUpload(nz(doc.getRecentUpload()) == 1);
        view.setRecentPrint(nz(doc.getRecentPrint()) == 1);
        view.setPendingLink(nz(doc.getPendingLink()) == 1);
        view.setNoDwg(nz(doc.getNoDwg()) == 1);
        return view;
    }

    private TreeNodeView toNode(ArchiveTreeNode row) {
        TreeNodeView node = new TreeNodeView();
        node.setCode(row.getNodeCode());
        node.setName(row.getNodeName());
        node.setQty(row.getQty());
        return node;
    }

    private TreeNodeView quick(String code, String name, int qty) {
        TreeNodeView node = new TreeNodeView();
        node.setCode(code);
        node.setName(name);
        node.setQty(qty);
        return node;
    }

    private int countFlag(java.util.function.Function<ArchiveDoc, Integer> flag) {
        return (int) docMapper.selectList(null).stream().filter(d -> nz(flag.apply(d)) == 1).count();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase().contains(q.toLowerCase());
    }

    private static int nz(Integer n) {
        return n == null ? 0 : n;
    }
}
