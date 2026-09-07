package jabaclass.settlement.infrastructure.config;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.service.payout.PayoutPolicy;
import jabaclass.settlement.common.error.BusinessException;

@Configuration
public class TransferExecutionConfig {

	@Bean
	public HttpComponentsClientHttpRequestFactory transferRequestFactory(
		@Value("${clients.transfer.connect-timeout-ms:1000}") int connect,
		@Value("${clients.transfer.read-timeout-ms:5000}") int read,
		@Value("${settlement.batch.payout.max-parallelism:" + PayoutPolicy.DEFAULT_MAX_PARALLELISM + "}")
		int maxParallelism
	) {
		if (connect <= 0 || read <= 0) {
			throw new BusinessException(SettlementBatchErrorCode.TRANSFER_CONFIGURATION_INVALID,
				"송금 API 타임아웃은 0보다 커야 합니다.");
		}
		Timeout connectTimeout = Timeout.ofMilliseconds(connect);
		PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
			.setMaxConnPerRoute(maxParallelism)
			.setMaxConnTotal(Math.max(PoolingHttpClientConnectionManager.DEFAULT_MAX_TOTAL_CONNECTIONS, maxParallelism))
			.setDefaultConnectionConfig(ConnectionConfig.custom()
				.setConnectTimeout(connectTimeout)
				.setSocketTimeout(Timeout.ofMilliseconds(read))
				.build())
			.build();
		HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(
			HttpClients.custom()
				.setConnectionManager(connections)
				.disableAutomaticRetries()
				.disableRedirectHandling()
				.build()
		);
		factory.setReadTimeout(read);
		factory.setConnectionRequestTimeout(connect);
		return factory;
	}

	@Bean
	public RestTemplate transferRestTemplate(HttpComponentsClientHttpRequestFactory transferRequestFactory) {
		return new RestTemplate(transferRequestFactory);
	}
}
