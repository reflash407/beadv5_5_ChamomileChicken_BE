package jabaclass.settlement.domain.model;

import java.util.UUID;

public record LegacySettlementCalculationLink(UUID calculationId, UUID settlementId) {
}
