package jabaclass.settlement.application.dto.calculation;

import java.util.Map;
import java.util.UUID;

public record SettlementPaymentPolicySelection(
	Map<UUID, SettlementPaymentPolicy> policies,
	Map<UUID, String> holdReasons
) {
}
