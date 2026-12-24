package com.example.apm.order;

import com.example.apm.common.Side;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    /** price、qty 是定点整数；source 为 STRATEGY 表示策略下单。 */
    public record OrderRequest(String clientOrderId, String symbol, Side side, long price, long qty, String source) {
    }

    public record Trade(long tradeId, long makerOrderId, long price, long qty) {
    }

    public record OrderResult(long orderId, String status, long remaining, List<Trade> trades) {
    }

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    public OrderResult place(@RequestBody OrderRequest request, HttpServletResponse response) throws TimeoutException {
        // 出错时同样返回，便于用户报障时直接定位 trace
        response.setHeader("X-Trace-Id", TraceContext.traceId());
        if (request.clientOrderId() == null || request.side() == null || request.price() <= 0 || request.qty() <= 0) {
            throw new IllegalArgumentException("clientOrderId, side, positive price and qty are required");
        }
        return orders.place(request);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable("id") long id, HttpServletResponse response) {
        response.setHeader("X-Trace-Id", TraceContext.traceId());
        return orders.get(id);
    }

    @ExceptionHandler
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler
    ProblemDetail notFound(EmptyResultDataAccessException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "order not found");
    }

    @ExceptionHandler
    ProblemDetail matchingTimeout(TimeoutException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, "matching engine did not respond");
    }
}
