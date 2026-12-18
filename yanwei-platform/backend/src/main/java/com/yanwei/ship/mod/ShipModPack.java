package com.yanwei.ship.mod;

import com.yanwei.platform.mod.ModOp;
import com.yanwei.platform.mod.ModPackBridge;
import com.yanwei.ship.service.ShipService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 发货包挂上总线。工作台砖块名是报告生成器，入口仍是发货组。
 */
@Component
public class ShipModPack implements ModPackBridge {

    private final ShipService ship;

    public ShipModPack(ShipService ship) {
        this.ship = ship;
    }

    @Override
    public String pack() {
        return "ship";
    }

    @Override
    public String appCode() {
        return "EXT_YANWEI_REPORT";
    }

    @Override
    public String name() {
        return "发货 / 报告生成器";
    }

    @Override
    public String entry() {
        return "delivery";
    }

    @Override
    public List<ModOp> ops() {
        return List.of(
                ModOp.of("draft.get", "read", "", "当前发货草稿", args -> ship.draft()),
                ModOp.of("pick.lines", "read", "kw,cust", "可勾选进发货单的订单行",
                        args -> ship.pickLines(args.str("kw"), args.str("cust"))),
                ModOp.of("reports.board", "read", "kw,cust,status", "随货报告中心",
                        args -> ship.reports(args.str("kw"), args.str("cust"), args.str("status"))),
                ModOp.of("reports.get", "read", "id", "一份已生成报告", args -> ship.getReport(args.requireId())),
                ModOp.of("records.list", "read", "from,to,kw,cust,rpt", "发货记录",
                        args -> ship.records(args.str("from"), args.str("to"), args.str("kw"), args.str("cust"), args.str("rpt"))),
                ModOp.of("board.day", "read", "day", "发货进度看板", args -> ship.board(args.str("day"))),
                ModOp.of("due.board", "read", "tab,cust,kw,day", "交期计划",
                        args -> ship.due(args.str("tab"), args.str("cust"), args.str("kw"), args.str("day")))
        );
    }
}
