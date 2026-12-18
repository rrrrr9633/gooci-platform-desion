package com.yanwei.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.order.domain.OdCustomer;
import com.yanwei.order.domain.OdLine;
import com.yanwei.order.domain.OdOrder;
import com.yanwei.order.domain.OdShip;
import com.yanwei.order.mapper.OdCustomerMapper;
import com.yanwei.order.mapper.OdLineMapper;
import com.yanwei.order.mapper.OdOrderMapper;
import com.yanwei.order.mapper.OdShipMapper;
import com.yanwei.order.support.LineSplitter;
import com.yanwei.order.web.dto.LineReq;
import com.yanwei.order.web.dto.LineView;
import com.yanwei.order.web.dto.OrderBoardView;
import com.yanwei.order.web.dto.OrderCreateReq;
import com.yanwei.order.web.dto.OrderView;
import com.yanwei.order.web.dto.ShipView;
import com.yanwei.order.web.dto.TabView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * @ClassName OrderService
 * @Description 销售订单检索、建单、拆表入库、明细追加/删行、回款、下达、关闭
 */
@Service
public class OrderService {

    private static final List<String> TAB_CODES = List.of("全部", "待确认", "已下达", "生产中", "部分发货", "已发货");

    private final OdOrderMapper orderMapper;
    private final OdLineMapper lineMapper;
    private final OdShipMapper shipMapper;
    private final OdCustomerMapper customerMapper;

    public OrderService(OdOrderMapper orderMapper, OdLineMapper lineMapper,
                        OdShipMapper shipMapper, OdCustomerMapper customerMapper) {
        this.orderMapper = orderMapper;
        this.lineMapper = lineMapper;
        this.shipMapper = shipMapper;
        this.customerMapper = customerMapper;
    }

    public OrderBoardView board(String kw, String cust, String year, String from, String to,
                                String pay, String type, String status, String urgent) {
        Map<String, OdCustomer> custs = customers();
        List<OdLine> allLines = lineMapper.selectList(null);
        Map<Long, List<OdLine>> byOrder = allLines.stream().collect(Collectors.groupingBy(OdLine::getOrderId));
        List<OdOrder> matched = orderMapper.selectList(
                        new LambdaQueryWrapper<OdOrder>().orderByDesc(OdOrder::getOrderDate).orderByDesc(OdOrder::getId))
                .stream()
                .filter(o -> matchBase(o, kw, cust, year, from, to, pay, type, urgent, custs, byOrder.getOrDefault(o.getId(), List.of())))
                .toList();

        OrderBoardView board = new OrderBoardView();
        for (String code : TAB_CODES) {
            TabView tab = new TabView();
            tab.setCode(code);
            tab.setName(code);
            tab.setQty((int) matched.stream().filter(o -> "全部".equals(code) || code.equals(o.getStatus())).count());
            board.getTabs().add(tab);
        }
        board.setRows(matched.stream()
                .filter(o -> blank(status) || "全部".equals(status) || status.equals(o.getStatus()))
                .map(o -> toView(o, custs.get(o.getCustCode()), false, List.of(), List.of()))
                .toList());
        return board;
    }

    public OrderView get(Long id) {
        OdOrder order = orderMapper.selectById(id);
        if (order == null) return null;
        List<OdLine> lines = lineMapper.selectList(
                new LambdaQueryWrapper<OdLine>().eq(OdLine::getOrderId, id).orderByAsc(OdLine::getLineNo));
        List<OdShip> ships = shipMapper.selectList(
                new LambdaQueryWrapper<OdShip>().eq(OdShip::getOrderId, id).orderByDesc(OdShip::getShipDate));
        return toView(order, customers().get(order.getCustCode()), true, lines, ships);
    }

    public List<LineView> parse(String rawText) {
        return LineSplitter.split(rawText);
    }

    @Transactional
    public OrderView create(OrderCreateReq req) {
        OdCustomer customer = byCode(req.getCustCode());
        if (customer == null) return null;
        OdOrder order = new OdOrder();
        order.setOrderNo(nextNo(customer));
        order.setCustCode(customer.getCustCode());
        order.setRealCust(blank(req.getRealCust()) ? customer.getFullName() : req.getRealCust().trim());
        order.setContractNo(blank(req.getContractNo()) ? null : req.getContractNo().trim());
        order.setCustPo(blank(req.getCustPo()) ? null : req.getCustPo().trim());
        order.setOrderDate(blank(req.getOrderDate()) ? LocalDate.now().toString() : req.getOrderDate());
        order.setDueDate(req.getDueDate());
        order.setAmount(req.getAmount() == null ? BigDecimal.ZERO : req.getAmount());
        order.setPayStatus(blank(req.getPayStatus()) ? "未收款" : req.getPayStatus());
        String type = blank(req.getOrderType()) ? "正常订单" : req.getOrderType();
        order.setOrderType(type);
        order.setStatus("待确认");
        order.setProgress(0);
        order.setAddr(blank(req.getAddr()) ? customer.getAddr() : req.getAddr());
        int urgent = req.getUrgent() != null ? req.getUrgent() : ("急单".equals(type) ? 1 : 0);
        order.setUrgent(urgent);
        orderMapper.insert(order);

        int no = 1;
        for (LineReq line : req.getLines() == null ? List.<LineReq>of() : req.getLines()) {
            if (req.isOnlySure() && line.getConf() != null && line.getConf() < 80) continue;
            if (blank(line.getDwgNo()) || "待确认".equals(line.getDwgNo().trim())) {
                if (req.isOnlySure()) continue;
            }
            insertLine(order.getId(), no++, line, order.getDueDate());
        }
        return get(order.getId());
    }

    @Transactional
    public OrderView update(Long id, OrderCreateReq req) {
        OdOrder order = orderMapper.selectById(id);
        if (order == null) return null;
        if (!blank(req.getRealCust())) order.setRealCust(req.getRealCust().trim());
        if (req.getContractNo() != null) order.setContractNo(blank(req.getContractNo()) ? null : req.getContractNo().trim());
        if (req.getCustPo() != null) order.setCustPo(blank(req.getCustPo()) ? null : req.getCustPo().trim());
        if (!blank(req.getOrderDate())) order.setOrderDate(req.getOrderDate());
        if (req.getDueDate() != null) order.setDueDate(req.getDueDate());
        if (!blank(req.getAddr())) order.setAddr(req.getAddr());
        if (req.getAmount() != null) order.setAmount(req.getAmount());
        if (!blank(req.getOrderType())) {
            order.setOrderType(req.getOrderType());
            if ("急单".equals(req.getOrderType())) order.setUrgent(1);
        }
        if (req.getUrgent() != null) order.setUrgent(req.getUrgent());
        orderMapper.updateById(order);
        return get(id);
    }

    @Transactional
    public OrderView addLine(Long orderId, LineReq req) {
        OdOrder order = orderMapper.selectById(orderId);
        if (order == null) return null;
        Integer max = lineMapper.selectList(new LambdaQueryWrapper<OdLine>().eq(OdLine::getOrderId, orderId))
                .stream().map(OdLine::getLineNo).max(Integer::compareTo).orElse(0);
        insertLine(orderId, max + 1, req, order.getDueDate());
        refreshProgress(order);
        return get(orderId);
    }

    @Transactional
    public OrderView removeLine(Long orderId, Long lineId) {
        OdLine line = lineMapper.selectById(lineId);
        if (line != null && orderId.equals(line.getOrderId())) lineMapper.deleteById(lineId);
        OdOrder order = orderMapper.selectById(orderId);
        if (order != null) refreshProgress(order);
        return get(orderId);
    }

    @Transactional
    public OrderView pay(Long id, String payStatus) {
        OdOrder order = orderMapper.selectById(id);
        if (order == null) return null;
        if (!blank(payStatus)) order.setPayStatus(payStatus);
        orderMapper.updateById(order);
        return get(id);
    }

    @Transactional
    public OrderView issue(Long id) {
        OdOrder order = orderMapper.selectById(id);
        if (order == null) return null;
        if ("待确认".equals(order.getStatus()) || "已关闭".equals(order.getStatus())) {
            order.setStatus("已下达");
            orderMapper.updateById(order);
        }
        return get(id);
    }

    @Transactional
    public OrderView close(Long id) {
        OdOrder order = orderMapper.selectById(id);
        if (order == null) return null;
        order.setStatus("已关闭");
        orderMapper.updateById(order);
        return get(id);
    }

    public List<OrderView> byCustomer(String code) {
        Map<String, OdCustomer> custs = customers();
        OdCustomer node = custs.get(code);
        if (node == null) return List.of();
        List<String> codes = new ArrayList<>();
        if (node.getParentCode() == null && custs.values().stream().anyMatch(c -> code.equals(c.getParentCode()))) {
            custs.values().stream().filter(c -> code.equals(c.getParentCode())).forEach(c -> codes.add(c.getCustCode()));
        } else {
            codes.add(code);
        }
        return orderMapper.selectList(new LambdaQueryWrapper<OdOrder>()
                        .in(OdOrder::getCustCode, codes)
                        .orderByDesc(OdOrder::getOrderDate))
                .stream()
                .map(o -> toView(o, custs.get(o.getCustCode()), false, List.of(), List.of()))
                .toList();
    }

    private void insertLine(Long orderId, int no, LineReq req, String fallbackDue) {
        OdLine line = new OdLine();
        line.setOrderId(orderId);
        line.setLineNo(no);
        line.setDwgNo(blank(req.getDwgNo()) ? "待确认" : req.getDwgNo().trim());
        line.setName(blank(req.getName()) ? "配件" : req.getName().trim());
        line.setSpec(req.getSpec());
        line.setMaterial(req.getMaterial());
        line.setUpgradeMat(req.getUpgradeMat());
        line.setHeat(req.getHeat());
        line.setQty(req.getQty() == null || req.getQty() < 1 ? 1 : req.getQty());
        line.setDueDate(blank(req.getDueDate()) ? fallbackDue : req.getDueDate());
        line.setDwgVer(blank(req.getDwgVer()) ? "A" : req.getDwgVer());
        line.setDwgState(blank(req.getDwgState()) ? "临时" : req.getDwgState());
        line.setSentQty(0);
        lineMapper.insert(line);
    }

    private void refreshProgress(OdOrder order) {
        List<OdLine> lines = lineMapper.selectList(new LambdaQueryWrapper<OdLine>().eq(OdLine::getOrderId, order.getId()));
        int qty = lines.stream().mapToInt(l -> nz(l.getQty())).sum();
        int sent = lines.stream().mapToInt(l -> nz(l.getSentQty())).sum();
        order.setProgress(qty == 0 ? 0 : (int) Math.round(sent * 100.0 / qty));
        if (!"待确认".equals(order.getStatus()) && !"已关闭".equals(order.getStatus())) {
            if (qty > 0 && sent >= qty) order.setStatus("已发货");
            else if (sent > 0) order.setStatus("部分发货");
        }
        orderMapper.updateById(order);
    }

    private String nextNo(OdCustomer customer) {
        String yymm = LocalDate.now().format(DateTimeFormatter.ofPattern("yyMM"));
        String prefix = "DD-" + customer.getShortCode() + "-" + yymm + "-";
        int max = orderMapper.selectList(new LambdaQueryWrapper<OdOrder>().likeRight(OdOrder::getOrderNo, prefix))
                .stream()
                .map(OdOrder::getOrderNo)
                .mapToInt(no -> {
                    int i = no.lastIndexOf('-');
                    try {
                        return Integer.parseInt(no.substring(i + 1));
                    } catch (Exception e) {
                        return 0;
                    }
                })
                .max()
                .orElse(0);
        return prefix + String.format("%03d", max + 1);
    }

    private boolean matchBase(OdOrder o, String kw, String cust, String year, String from, String to,
                              String pay, String type, String urgent,
                              Map<String, OdCustomer> custs, List<OdLine> lines) {
        OdCustomer c = custs.get(o.getCustCode());
        if (!blank(kw)) {
            String q = kw.toLowerCase();
            boolean hit = contains(o.getOrderNo(), q) || contains(o.getRealCust(), q)
                    || contains(o.getContractNo(), q) || (c != null && contains(c.getCustName(), q));
            if (!hit) {
                hit = lines.stream().anyMatch(l -> contains(l.getDwgNo(), q) || contains(l.getName(), q));
            }
            if (!hit) return false;
        }
        if (!blank(cust) && !"全部客户".equals(cust)) {
            boolean ok = cust.equals(o.getCustCode())
                    || (c != null && cust.equals(c.getCustName()))
                    || ("retail".equals(cust) && c != null && "retail".equals(c.getParentCode()))
                    || ("散户".equals(cust) && c != null && "retail".equals(c.getParentCode()));
            if (!ok) return false;
        }
        if (!blank(year) && !"全部年份".equals(year) && o.getOrderDate() != null) {
            String y = year.replace(" 年", "").replace("年", "").trim();
            if (!o.getOrderDate().startsWith(y)) return false;
        }
        if (!blank(from) && o.getOrderDate() != null && o.getOrderDate().compareTo(from) < 0) return false;
        if (!blank(to) && o.getOrderDate() != null && o.getOrderDate().compareTo(to) > 0) return false;
        if (!blank(pay) && !"全部回款".equals(pay) && !pay.equals(o.getPayStatus())) return false;
        if (!blank(type) && !"全部类型".equals(type) && !type.equals(o.getOrderType())) return false;
        if ("1".equals(urgent) || "true".equalsIgnoreCase(urgent) || "急单".equals(urgent)) {
            if (nz(o.getUrgent()) != 1 && !"急单".equals(o.getOrderType())) return false;
        }
        return true;
    }

    private OrderView toView(OdOrder o, OdCustomer c, boolean detail, List<OdLine> lines, List<OdShip> ships) {
        OrderView v = new OrderView();
        v.setId(o.getId());
        v.setOrderNo(o.getOrderNo());
        v.setCustCode(o.getCustCode());
        v.setCustName(c == null ? o.getCustCode() : ("retail".equals(c.getParentCode()) ? "散户" : c.getCustName()));
        v.setRealCust(o.getRealCust());
        v.setParentCode(c == null ? null : c.getParentCode());
        v.setContractNo(o.getContractNo());
        v.setCustPo(o.getCustPo());
        v.setOrderDate(o.getOrderDate());
        v.setDueDate(o.getDueDate());
        v.setAmount(o.getAmount());
        v.setPayStatus(o.getPayStatus());
        v.setOrderType(o.getOrderType());
        v.setStatus(o.getStatus());
        v.setProgress(o.getProgress());
        v.setAddr(o.getAddr());
        v.setUrgent(nz(o.getUrgent()) == 1 || "急单".equals(o.getOrderType()));
        if (detail) {
            v.setLines(lines.stream().map(this::toLine).toList());
            v.setShips(ships.stream().map(this::toShip).toList());
        }
        return v;
    }

    private LineView toLine(OdLine l) {
        LineView v = new LineView();
        v.setId(l.getId());
        v.setLineNo(l.getLineNo());
        v.setDwgNo(l.getDwgNo());
        v.setName(l.getName());
        v.setSpec(l.getSpec());
        v.setMaterial(l.getMaterial());
        v.setUpgradeMat(l.getUpgradeMat());
        v.setHeat(l.getHeat());
        v.setQty(l.getQty());
        v.setDueDate(l.getDueDate());
        v.setDwgVer(l.getDwgVer());
        v.setDwgState(l.getDwgState());
        v.setSentQty(nz(l.getSentQty()));
        v.setPendingQty(Math.max(0, nz(l.getQty()) - nz(l.getSentQty())));
        return v;
    }

    private ShipView toShip(OdShip s) {
        ShipView v = new ShipView();
        v.setId(s.getId());
        v.setShipNo(s.getShipNo());
        v.setShipDate(s.getShipDate());
        v.setQty(s.getQty());
        v.setLogistics(s.getLogistics());
        v.setReceiver(s.getReceiver());
        v.setStatus(s.getStatus());
        return v;
    }

    private Map<String, OdCustomer> customers() {
        Map<String, OdCustomer> map = new LinkedHashMap<>();
        customerMapper.selectList(new LambdaQueryWrapper<OdCustomer>().orderByAsc(OdCustomer::getSortNo))
                .forEach(c -> map.put(c.getCustCode(), c));
        return map;
    }

    private OdCustomer byCode(String code) {
        if (blank(code)) return null;
        return customerMapper.selectOne(new LambdaQueryWrapper<OdCustomer>().eq(OdCustomer::getCustCode, code));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase().contains(q);
    }

    private static int nz(Integer n) {
        return n == null ? 0 : n;
    }
}
