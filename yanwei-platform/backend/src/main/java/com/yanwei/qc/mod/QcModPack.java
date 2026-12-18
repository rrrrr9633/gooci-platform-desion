package com.yanwei.qc.mod;

import com.yanwei.platform.mod.ModOp;
import com.yanwei.platform.mod.ModPackBridge;
import com.yanwei.qc.service.QcService;
import com.yanwei.qc.service.QcStdService;
import com.yanwei.qc.service.QcTplService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 质检包挂上总线。标准区间和报告模板跟主域走，不另起门口。
 */
@Component
public class QcModPack implements ModPackBridge {

    private final QcService tasks;
    private final QcStdService std;
    private final QcTplService tpls;

    public QcModPack(QcService tasks, QcStdService std, QcTplService tpls) {
        this.tasks = tasks;
        this.std = std;
        this.tpls = tpls;
    }

    @Override
    public String pack() {
        return "qc";
    }

    @Override
    public String appCode() {
        return "EXT_YANWEI_QUALITY";
    }

    @Override
    public String name() {
        return "质量检验";
    }

    @Override
    public String entry() {
        return "qc";
    }

    @Override
    public List<ModOp> ops() {
        return List.of(
                ModOp.of("tasks.board", "read", "kw,cust,type,from,to,status,today,overdue,day", "检验任务列表",
                        args -> tasks.board(args.str("kw"), args.str("cust"), args.str("type"), args.str("from"),
                                args.str("to"), args.str("status"), args.str("today"), args.str("overdue"), args.str("day"))),
                ModOp.of("tasks.get", "read", "id", "检验单及项目行", args -> tasks.get(args.requireId())),
                ModOp.of("std.board", "read", "grade,prod", "材质牌号×产品类型的标准区间",
                        args -> std.board(args.str("grade"), args.str("prod"))),
                ModOp.of("tpls.list", "read", "", "报告版式，含未发布草稿", args -> tpls.list()),
                ModOp.of("tpls.get", "read", "id", "一份报告模板", args -> tpls.get(args.requireId()))
        );
    }
}
