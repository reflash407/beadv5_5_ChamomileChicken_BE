package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import jabaclass.settlement.application.port.external.PayoutPort.Page;
import jabaclass.settlement.common.error.PayoutErrorCode;
import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.exception.PayoutLookupException;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PayoutPages {

	private static final int PAGE_SIZE = 1000;

	private final PayoutPort provider;
	private final PayoutPolicy policy;
	private final TransferRetryDelayPort delay;

	public void readAll(LocalDate from, LocalDate to, Consumer<Page> consumer) {
		String cursor = null;
		Set<String> visited = new HashSet<>();
		do {
			delay.pause(policy.lookupInterval());
			Page page = provider.list(from, to, cursor, PAGE_SIZE);
			if (page.items() == null || page.size() != page.items().size() || page.items().stream().anyMatch(Objects::isNull)
				|| (page.hasMore() && (page.nextCursor() == null || !visited.add(page.nextCursor())))) {
				throw new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_INVALID_RESPONSE, Duration.ZERO, null);
			}
			consumer.accept(page);
			cursor = page.hasMore() ? page.nextCursor() : null;
		} while (cursor != null);
	}
}
