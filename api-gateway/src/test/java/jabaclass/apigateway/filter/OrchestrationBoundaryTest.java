package jabaclass.apigateway.filter;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

class OrchestrationBoundaryTest {
    JwtAuthenticationFilter filter() {
        return new JwtAuthenticationFilter(
                null, null, new ObjectMapper(), null, null, null, null, null);
    }

    @Test
    void externalRequestsCannotMutateInternalFinancialAndStockResources() {
        for (String path :
                List.of(
                        "/api/v1/payments/internal/prepare",
                        "/api/v1/products/internal/stock-reservations",
                        "/api/v1/deposits/internal/holds",
                        "/api/v1/deposits/use",
                        "/api/v1/products/reservations")) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path));
            var called = new AtomicBoolean();
            filter().filter(
                            exchange,
                            e -> {
                                called.set(true);
                                return Mono.empty();
                            })
                    .block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(called).isFalse();
        }
    }

    @Test
    void providerWebhookRequiresNoUserJwtAndDoesNotForwardForgedUserHeaders() {
        var exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/api/v1/payments/webhooks")
                                .header("X-User-Id", "forged")
                                .header("X-User-Role", "ADMIN"));
        var called = new AtomicBoolean();
        filter().filter(
                        exchange,
                        e -> {
                            called.set(true);
                            assertThat(e.getRequest().getHeaders().getFirst("X-User-Id")).isNull();
                            assertThat(e.getRequest().getHeaders().getFirst("X-User-Role"))
                                    .isNull();
                            return Mono.empty();
                        })
                .block();
        assertThat(called).isTrue();
    }
}
