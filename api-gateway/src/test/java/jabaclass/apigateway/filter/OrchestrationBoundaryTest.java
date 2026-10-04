package jabaclass.apigateway.filter;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.apigateway.application.service.RbacService;
import jabaclass.apigateway.application.service.WhitelistService;
import jabaclass.apigateway.config.GatewayRulesProperties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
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

    @Test
    void payoutRoutesRequireTheConfiguredRoles() throws IOException {
        GatewayRulesProperties rules = payoutRules();
        RbacService access = new RbacService(rules);
        String adminPath = "/api/v1/internal-batch/settlements/settlement-id";

        for (String action : List.of("/transfer-check", "/transfer-retry")) {
            assertThat(access.isAllowed(adminPath + action, HttpMethod.POST, "SELLER").block()).isFalse();
            assertThat(access.isAllowed(adminPath + action, HttpMethod.POST, "ADMIN").block()).isTrue();
        }
        assertThat(access.isAllowed(adminPath + "/transfer-attempts", HttpMethod.GET, "SELLER").block()).isFalse();
        assertThat(access.isAllowed(adminPath + "/transfer-attempts", HttpMethod.GET, "ADMIN").block()).isTrue();

        for (String path : List.of("/report", "/report/rows", "/settlement-id/fees")) {
            assertThat(access.isAllowed("/api/v1/settlements/me" + path, HttpMethod.GET, "USER").block()).isFalse();
            assertThat(access.isAllowed("/api/v1/settlements/me" + path, HttpMethod.GET, "SELLER").block()).isTrue();
        }
    }

    @Test
    void onlyThePayoutCallbackPostIsExemptFromUserAuthentication() throws IOException {
        WhitelistService whitelist = new WhitelistService(payoutRules());
        String callback = "/api/v1/settlements/webhooks/toss-payout";

        assertThat(whitelist.isWhitelisted(callback, HttpMethod.POST).block()).isTrue();
        assertThat(whitelist.isWhitelisted(callback, HttpMethod.GET).block()).isFalse();
        assertThat(whitelist.isWhitelisted(callback + "/other", HttpMethod.POST).block()).isFalse();
    }

    private static GatewayRulesProperties payoutRules() throws IOException {
        return new Binder(ConfigurationPropertySources.from(
                new YamlPropertySourceLoader().load("gateway-rules", new ClassPathResource("gateway-rules.yml"))))
                .bind("gateway", GatewayRulesProperties.class)
                .get();
    }
}
