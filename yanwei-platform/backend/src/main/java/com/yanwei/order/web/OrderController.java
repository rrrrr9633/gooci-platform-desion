package com.yanwei.order.web;

import com.yanwei.order.service.OrderService;
import com.yanwei.order.web.dto.LineReq;
import com.yanwei.order.web.dto.LineView;
import com.yanwei.order.web.dto.OrderBoardView;
import com.yanwei.order.web.dto.OrderCreateReq;
import com.yanwei.order.web.dto.OrderView;
import com.yanwei.order.web.dto.ParseReq;
import com.yanwei.order.web.dto.PayReq;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName OrderController
 * @Description 销售订单。路径挂在 /api/order，旁挂时整段切走
 */
@RestController
@RequestMapping("/api/order")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping("/orders")
    public ApiResult<OrderBoardView> board(
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String cust,
            @RequestParam(required = false) String year,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String pay,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String urgent) {
        return ApiResult.ok(orderService.board(kw, cust, year, from, to, pay, type, status, urgent));
    }

    @GetMapping("/orders/{id}")
    public ApiResult<OrderView> one(@PathVariable Long id) {
        return ApiResult.ok(orderService.get(id));
    }

    @PostMapping("/orders")
    public ApiResult<OrderView> create(@RequestBody OrderCreateReq req) {
        return ApiResult.ok(orderService.create(req));
    }

    @PutMapping("/orders/{id}")
    public ApiResult<OrderView> update(@PathVariable Long id, @RequestBody OrderCreateReq req) {
        return ApiResult.ok(orderService.update(id, req));
    }

    @PostMapping("/orders/parse")
    public ApiResult<List<LineView>> parse(@RequestBody ParseReq req) {
        return ApiResult.ok(orderService.parse(req == null ? null : req.getRawText()));
    }

    @PostMapping("/orders/{id}/lines")
    public ApiResult<OrderView> addLine(@PathVariable Long id, @RequestBody LineReq req) {
        return ApiResult.ok(orderService.addLine(id, req));
    }

    @DeleteMapping("/orders/{id}/lines/{lineId}")
    public ApiResult<OrderView> removeLine(@PathVariable Long id, @PathVariable Long lineId) {
        return ApiResult.ok(orderService.removeLine(id, lineId));
    }

    @PutMapping("/orders/{id}/pay")
    public ApiResult<OrderView> pay(@PathVariable Long id, @RequestBody PayReq req) {
        return ApiResult.ok(orderService.pay(id, req == null ? null : req.getPayStatus()));
    }

    @PutMapping("/orders/{id}/issue")
    public ApiResult<OrderView> issue(@PathVariable Long id) {
        return ApiResult.ok(orderService.issue(id));
    }

    @PutMapping("/orders/{id}/close")
    public ApiResult<OrderView> close(@PathVariable Long id) {
        return ApiResult.ok(orderService.close(id));
    }
}
