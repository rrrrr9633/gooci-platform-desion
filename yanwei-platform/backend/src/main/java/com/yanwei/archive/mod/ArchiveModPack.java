package com.yanwei.archive.mod;

import com.yanwei.archive.service.ArchiveDocService;
import com.yanwei.archive.service.FillService;
import com.yanwei.archive.service.MatchService;
import com.yanwei.platform.mod.ModOp;
import com.yanwei.platform.mod.ModPackBridge;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 图档包挂上总线。图纸、填参、匹配都从这里点名。
 */
@Component
public class ArchiveModPack implements ModPackBridge {

    private final ArchiveDocService docs;
    private final FillService fill;
    private final MatchService match;

    public ArchiveModPack(ArchiveDocService docs, FillService fill, MatchService match) {
        this.docs = docs;
        this.fill = fill;
        this.match = match;
    }

    @Override
    public String pack() {
        return "archive";
    }

    @Override
    public String appCode() {
        return "EXT_YANWEI_ARCHIVE";
    }

    @Override
    public String name() {
        return "图文档";
    }

    @Override
    public String entry() {
        return "draw";
    }

    @Override
    public List<ModOp> ops() {
        return List.of(
                ModOp.of("docs.tree", "read", "", "图档分类树", args -> docs.tree()),
                ModOp.of("docs.list", "read", "kw,customer,category,secret,status,tree,quick", "按分类/关键字列图纸",
                        args -> docs.list(args.str("kw"), args.str("customer"), args.str("category"),
                                args.str("secret"), args.str("status"), args.str("tree"), args.str("quick"))),
                ModOp.of("docs.get", "read", "id", "一张图纸", args -> docs.get(args.requireId())),
                ModOp.of("fill.docs", "read", "tree,kw", "图纸及填参版本状态",
                        args -> fill.docs(args.str("tree"), args.str("kw"))),
                ModOp.of("fill.list", "read", "docId,dwg", "某张图的填参版本",
                        args -> fill.list(args.lng("docId"), args.str("dwg"))),
                ModOp.of("fill.get", "read", "id", "一份填参模板", args -> fill.get(args.requireId())),
                ModOp.of("match.board", "read", "", "匹配规则表", args -> match.board()),
                ModOp.of("match.resolve", "read", "dwg,material", "图号+材质试算填参模板",
                        args -> match.resolve(require(args.str("dwg"), "dwg"), args.str("material"))),
                ModOp.of("match.packs", "read", "kw", "主图号带分图包", args -> match.packs(args.str("kw")))
        );
    }

    private String require(String value, String key) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少 " + key);
        return value;
    }
}
