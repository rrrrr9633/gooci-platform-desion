package com.yanwei.archive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.archive.domain.ArchiveDoc;
import com.yanwei.archive.domain.ArchivePrintItem;
import com.yanwei.archive.mapper.ArchiveDocMapper;
import com.yanwei.archive.mapper.ArchivePrintItemMapper;
import com.yanwei.archive.web.dto.PrintItemView;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName ArchivePrintService
 * @Description 打印清单：加入、改份数、移除、提交
 */
@Service
public class ArchivePrintService {

    private final ArchivePrintItemMapper itemMapper;
    private final ArchiveDocMapper docMapper;

    public ArchivePrintService(ArchivePrintItemMapper itemMapper, ArchiveDocMapper docMapper) {
        this.itemMapper = itemMapper;
        this.docMapper = docMapper;
    }

    public List<PrintItemView> list() {
        List<ArchivePrintItem> rows = itemMapper.selectList(
                new LambdaQueryWrapper<ArchivePrintItem>().orderByAsc(ArchivePrintItem::getSortNo));
        List<PrintItemView> out = new ArrayList<>();
        for (ArchivePrintItem row : rows) {
            ArchiveDoc doc = docMapper.selectById(row.getDocId());
            if (doc == null) continue;
            PrintItemView view = new PrintItemView();
            view.setId(row.getId());
            view.setDocId(doc.getId());
            view.setDwgNo(doc.getDwgNo());
            view.setName(doc.getName());
            view.setVersion(doc.getVersion());
            view.setPreviewTitle(doc.getPreviewTitle());
            view.setCopies(row.getCopies());
            view.setPages(doc.getPageCount());
            out.add(view);
        }
        return out;
    }

    public List<PrintItemView> add(List<Long> docIds) {
        if (docIds == null) return list();
        int sort = itemMapper.selectCount(null).intValue() * 10 + 10;
        for (Long docId : docIds) {
            if (docId == null) continue;
            ArchiveDoc doc = docMapper.selectById(docId);
            if (doc == null || !"受控".equals(doc.getStatus())) continue;
            Long exists = itemMapper.selectCount(
                    new LambdaQueryWrapper<ArchivePrintItem>().eq(ArchivePrintItem::getDocId, docId));
            if (exists != null && exists > 0) continue;
            ArchivePrintItem item = new ArchivePrintItem();
            item.setDocId(docId);
            item.setCopies(1);
            item.setSortNo(sort);
            sort += 10;
            itemMapper.insert(item);
        }
        return list();
    }

    public List<PrintItemView> copies(Long id, Integer copies) {
        ArchivePrintItem item = itemMapper.selectById(id);
        if (item != null && copies != null && copies > 0) {
            item.setCopies(copies);
            itemMapper.updateById(item);
        }
        return list();
    }

    public List<PrintItemView> remove(Long id) {
        itemMapper.deleteById(id);
        return list();
    }

    public List<PrintItemView> submit() {
        String today = LocalDate.now().toString();
        for (ArchivePrintItem row : itemMapper.selectList(null)) {
            ArchiveDoc doc = docMapper.selectById(row.getDocId());
            if (doc == null) continue;
            doc.setLastPrintAt(today);
            doc.setRecentPrint(1);
            docMapper.updateById(doc);
        }
        return list();
    }
}
