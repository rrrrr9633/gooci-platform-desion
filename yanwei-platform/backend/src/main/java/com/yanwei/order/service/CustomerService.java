package com.yanwei.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.order.domain.OdCustomer;
import com.yanwei.order.domain.OdLine;
import com.yanwei.order.domain.OdOrder;
import com.yanwei.order.mapper.OdCustomerMapper;
import com.yanwei.order.mapper.OdLineMapper;
import com.yanwei.order.mapper.OdOrderMapper;
import com.yanwei.order.web.dto.CustomerNodeView;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * @ClassName CustomerService
 * @Description 客户树。散户大类下挂真实客户，计数来自订单
 */
@Service
public class CustomerService {

    private final OdCustomerMapper customerMapper;
    private final OdOrderMapper orderMapper;
    private final OdLineMapper lineMapper;

    public CustomerService(OdCustomerMapper customerMapper, OdOrderMapper orderMapper, OdLineMapper lineMapper) {
        this.customerMapper = customerMapper;
        this.orderMapper = orderMapper;
        this.lineMapper = lineMapper;
    }

    public List<CustomerNodeView> tree() {
        List<OdCustomer> rows = customerMapper.selectList(
                new LambdaQueryWrapper<OdCustomer>().orderByAsc(OdCustomer::getSortNo));
        Map<String, Long> counts = orderMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(OdOrder::getCustCode, Collectors.counting()));
        Map<String, Boolean> hasW1713 = w1713Flags();
        Map<String, CustomerNodeView> byCode = new LinkedHashMap<>();
        for (OdCustomer row : rows) {
            CustomerNodeView node = new CustomerNodeView();
            node.setCode(row.getCustCode());
            node.setName(row.getCustName());
            node.setQty(counts.getOrDefault(row.getCustCode(), 0L).intValue());
            node.setMeta(meta(row, node.getQty(), hasW1713.getOrDefault(row.getCustCode(), false)));
            byCode.put(row.getCustCode(), node);
        }
        List<CustomerNodeView> roots = new ArrayList<>();
        for (OdCustomer row : rows) {
            CustomerNodeView node = byCode.get(row.getCustCode());
            if (row.getParentCode() == null) {
                roots.add(node);
            } else {
                CustomerNodeView parent = byCode.get(row.getParentCode());
                if (parent != null) parent.getChildren().add(node);
                else roots.add(node);
            }
        }
        for (CustomerNodeView root : roots) {
            if (!root.getChildren().isEmpty()) {
                int sum = root.getChildren().stream().mapToInt(c -> c.getQty() == null ? 0 : c.getQty()).sum();
                root.setQty(sum);
                root.setMeta("累计 " + sum + " 单 · 真实客户名写在表格内");
            }
        }
        return roots;
    }

    public List<OdCustomer> list() {
        return customerMapper.selectList(new LambdaQueryWrapper<OdCustomer>().orderByAsc(OdCustomer::getSortNo));
    }

    private Map<String, Boolean> w1713Flags() {
        Map<Long, String> orderCust = orderMapper.selectList(null).stream()
                .collect(Collectors.toMap(OdOrder::getId, OdOrder::getCustCode, (a, b) -> a));
        return lineMapper.selectList(null).stream()
                .filter(l -> l.getDwgNo() != null && l.getDwgNo().startsWith("W1713"))
                .map(l -> orderCust.get(l.getOrderId()))
                .filter(c -> c != null)
                .collect(Collectors.toMap(c -> c, c -> true, (a, b) -> a));
    }

    private String meta(OdCustomer row, int qty, boolean w1713) {
        String span = "retail".equals(row.getParentCode()) ? "散户节点 · 与普通客户同一套订单逻辑"
                : (qty == 0 ? "暂无订单" : "累计 " + qty + " 单");
        if (w1713) span = "累计 " + qty + " 单 · 含公司标准 W1713.1";
        return span;
    }
}
