package com.yanwei.order.mod;

import com.yanwei.order.service.CustomerService;
import com.yanwei.order.service.OrderService;
import com.yanwei.platform.mod.ModOp;
import com.yanwei.platform.mod.ModPackBridge;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 订单包挂上总线。混写单元格拆表走 orders.parse，对应杨总说的 AI 洗数据。
 */
@Component
public class OrderModPack implements ModPackBridge {

    private final OrderService orders;
    private final CustomerService customers;

    public OrderModPack(OrderService orders, CustomerService customers) {
        this.orders = orders;
        this.customers = customers;
    }

    @Override
    public String pack() {
        return "order";
    }

    @Override
    public String appCode() {
        return "EXT_YANWEI_ORDER";
    }

    @Override
    public String name() {
        return "销售订单";
    }

    @Override
    public String entry() {
        return "order";
    }

    @Override
    public List<ModOp> ops() {
        return List.of(
                ModOp.of("orders.board", "read", "kw,cust,year,from,to,pay,type,status,urgent", "订单列表",
                        args -> orders.board(args.str("kw"), args.str("cust"), args.str("year"), args.str("from"),
                                args.str("to"), args.str("pay"), args.str("type"), args.str("status"), args.str("urgent"))),
                ModOp.of("orders.get", "read", "id", "订单详情含明细和发货进度", args -> orders.get(args.requireId())),
                ModOp.of("orders.parse", "read", "rawText", "客户乱表拆成明细行，不落库",
                        args -> orders.parse(require(args.str("rawText"), "rawText"))),
                ModOp.of("customers.tree", "read", "", "客户归档树，散户在散户大类下", args -> customers.tree()),
                ModOp.of("customers.orders", "read", "code", "某客户全部订单",
                        args -> orders.byCustomer(require(args.str("code"), "code")))
        );
    }

    private String require(String value, String key) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少 " + key);
        return value;
    }
}
