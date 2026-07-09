package jabaclass.settlement.application.usecase;

import java.util.List;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;

public interface SettlementCalculationUseCase {
	void calculate(String settlementMonth, List<? extends SettlementCalculationInput> items);
}
