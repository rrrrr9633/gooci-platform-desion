package com.yanwei.order.web;

import com.yanwei.order.domain.OdCustomer;
import com.yanwei.order.service.CustomerService;
import com.yanwei.order.service.OrderService;
import com.yanwei.order.web.dto.CustomerNodeView;
import com.yanwei.order.web.dto.OrderView;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName CustomerController
 * @Description 客户归档。路径挂在 /api/order/customers
 */
@RestController
@RequestMapping("/api/order/customers")
public class CustomerController {

    private final CustomerService customerService;
    private final OrderService orderService;

    public CustomerController(CustomerService customerService, OrderService orderService) {
        this.customerService = customerService;
        this.orderService = orderService;
    }

    @GetMapping
    public ApiResult<List<OdCustomer>> list() {
        return ApiResult.ok(customerService.list());
    }

    @GetMapping("/tree")
    public ApiResult<List<CustomerNodeView>> tree() {
        return ApiResult.ok(customerService.tree());
    }

    @GetMapping("/{code}/orders")
    public ApiResult<List<OrderView>> orders(@PathVariable String code) {
        return ApiResult.ok(orderService.byCustomer(code));
    }
}
