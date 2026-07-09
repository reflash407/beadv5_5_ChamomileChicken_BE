package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.UUID;

import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.domain.model.LegacySettlementCalculationLink;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

public interface SettlementCalculationRepository {

	void linkLegacyCalculations(List<? extends LegacySettlementCalculationLink> links);

	void insertCalculations(List<SettlementTargetCalculation> calculations);

	void insertCalculations(List<SettlementTargetCalculation> calculations, UUID runId);

	void updateTargets(List<SettlementTargetUpdate> updates);

	void updateTargets(List<SettlementTargetUpdate> updates, UUID runId);
}
