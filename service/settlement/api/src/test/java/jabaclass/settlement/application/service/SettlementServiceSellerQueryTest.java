package jabaclass.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementFeeStatement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.repository.SellerFeeStatementQuery;
import jabaclass.settlement.domain.repository.SettlementRepository;
import jabaclass.settlement.domain.repository.SettlementTargetCalculationRepository;
import jabaclass.settlement.domain.repository.SettlementTargetRepository;
import jabaclass.settlement.presentation.dto.response.SellerSettlementDetailPageResponse;
import jabaclass.settlement.presentation.dto.response.SellerSettlementPageResponse;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(ReplaceUnderscores.class)
@SuppressWarnings("NonAsciiCharacters")
class SettlementServiceSellerQueryTest {

	@Mock
	private SettlementRepository settlementRepository;

	@Mock
	private SettlementTargetCalculationRepository settlementTargetCalculationRepository;

	@Mock
	private SettlementTargetRepository settlementTargetRepository;

	@Mock
	private SellerFeeStatementQuery feeStatements;

	@InjectMocks
	private SettlementService settlementService;

	@Test
	void 판매자_정산_목록을_페이지로_조회한다() {
		UUID sellerId = UUID.randomUUID();
		Settlement settlement = settlement(sellerId, "2026-03");

		given(settlementRepository.findBySellerId(ArgumentMatchers.eq(sellerId), ArgumentMatchers.any()))
			.willReturn(new PageImpl<>(List.of(settlement), PageRequest.of(0, 20), 1));

		SellerSettlementPageResponse response = settlementService.getSellerSettlements(sellerId, 0, 20);

		assertThat(response.items()).hasSize(1);
		assertThat(response.items().get(0).sellerId()).isEqualTo(sellerId);
		assertThat(response.page()).isEqualTo(0);
		assertThat(response.totalElements()).isEqualTo(1);
	}

	@Test
	void 판매자_정산_상세_항목을_페이지로_조회한다() {
		UUID sellerId = UUID.randomUUID();
		Settlement settlement = settlement(sellerId, "2026-03");
		UUID settlementId = UUID.randomUUID();
		ReflectionTestUtils.setField(settlement, "id", settlementId);

		SettlementTarget target = SettlementTarget.forPayment(
			UUID.randomUUID(),
			"2026-03",
			sellerId,
			UUID.randomUUID(),
			UUID.randomUUID(),
			UUID.randomUUID(),
			new BigDecimal("15000"),
			LocalDateTime.of(
				2026,
				3,
				10,
				10,
				0
			)
		);
		assignId(target);

		SettlementTargetCalculation calculation = SettlementTargetCalculation.forPayment(
			target.getId(),
			target.getSettlementMonth(),
			target.getSellerId(),
			target.getSettlementBaseAmount(),
			UUID.randomUUID(),
			"NEW_SELLER",
			new BigDecimal("0.0100")
		);
		assignId(calculation);

		given(settlementRepository.findById(settlementId)).willReturn(Optional.of(settlement));
		given(settlementTargetCalculationRepository.findBySettlementIdAndSellerId(
			ArgumentMatchers.eq(settlementId),
			ArgumentMatchers.eq(sellerId),
			ArgumentMatchers.any()
		)).willReturn(new PageImpl<>(List.of(calculation), PageRequest.of(0, 20), 1));
		given(settlementTargetRepository.findAllByIds(List.of(target.getId()))).willReturn(List.of(target));

		SellerSettlementDetailPageResponse response = settlementService.getSellerSettlementDetails(
			sellerId,
			settlementId,
			0,
			20
		);

		assertThat(response.settlement().id()).isEqualTo(settlementId);
		assertThat(response.items()).hasSize(1);
		assertThat(response.items().get(0).settlementTargetId()).isEqualTo(target.getId());
		assertThat(response.items().get(0).orderId()).isEqualTo(target.getOrderId());
	}

	@Test
	void 다른_판매자의_정산상세를_조회하면_예외가_발생한다() {
		UUID sellerId = UUID.randomUUID();
		UUID otherSellerId = UUID.randomUUID();
		UUID settlementId = UUID.randomUUID();

		given(settlementRepository.findById(settlementId)).willReturn(
			Optional.of(settlement(otherSellerId, "2026-03")));

		assertThatThrownBy(() -> settlementService.getSellerSettlementDetails(
			sellerId,
			settlementId,
			0,
			20
		))
			.isInstanceOf(BusinessException.class)
			.hasMessage(SettlementErrorCode.SETTLEMENT_NOT_FOUND.getMessage());
	}

	@Test
	void 수수료_명세는_정산_소유자가_적용받은_요율로_조회한다() {
		UUID sellerId = UUID.randomUUID();
		UUID id = UUID.randomUUID();
		SettlementFeeStatement line = new SettlementFeeStatement();
		ReflectionTestUtils.setField(line, "rateMicros", 40000L);
		ReflectionTestUtils.setField(line, "feeAmount", new BigDecimal("480"));
		given(settlementRepository.findById(id)).willReturn(Optional.of(settlement(sellerId, "2026-03")));
		given(feeStatements.findBySettlementIdOrderByRateMicros(id)).willReturn(List.of(line));

		assertThat(settlementService.getSellerFeeStatements(sellerId, id)).singleElement().satisfies(result -> {
			assertThat(result.appliedFeeRate()).isEqualByComparingTo("0.04");
			assertThat(result.feeAmount()).isEqualByComparingTo("480");
		});
		assertThatThrownBy(() -> settlementService.getSellerFeeStatements(UUID.randomUUID(), id))
			.isInstanceOf(BusinessException.class)
			.hasMessage(SettlementErrorCode.SETTLEMENT_NOT_FOUND.getMessage());
	}

	@Test
	void 저장된_JSON_명세도_같은_응답으로_조회한다() {
		UUID sellerId = UUID.randomUUID();
		UUID id = UUID.randomUUID();
		Settlement stored = settlement(sellerId, "2026-03");
		ReflectionTestUtils.setField(stored, "feeStatementLines", List.of(
			new SettlementFeeLine(60_000, new BigDecimal("-50.00"), new BigDecimal("-3.00"), 1),
			new SettlementFeeLine(40_000, new BigDecimal("100.25"), new BigDecimal("4.01"), 1)
		));
		given(settlementRepository.findById(id)).willReturn(Optional.of(stored));

		assertThat(settlementService.getSellerFeeStatements(sellerId, id)).satisfiesExactly(first -> {
			assertThat(first.appliedFeeRate()).isEqualByComparingTo("0.04");
			assertThat(first.feeAmount()).isEqualByComparingTo("4.01");
		}, second -> {
			assertThat(second.appliedFeeRate()).isEqualByComparingTo("0.06");
			assertThat(second.feeAmount()).isEqualByComparingTo("-3.00");
		});
		assertThatThrownBy(() -> settlementService.getSellerFeeStatements(UUID.randomUUID(), id))
			.isInstanceOf(BusinessException.class)
			.hasMessage(SettlementErrorCode.SETTLEMENT_NOT_FOUND.getMessage());
	}

	private Settlement settlement(UUID sellerId, String settlementMonth) {
		return new Settlement(
			sellerId,
			settlementMonth,
			new BigDecimal("15000"),
			new BigDecimal("900"),
			new BigDecimal("0.0600"),
			new BigDecimal("14100"),
			SettlementStatus.CREATED
		);
	}

	private void assignId(Object entity) {
		ReflectionTestUtils.setField(entity, "id", UUID.randomUUID());
	}
}
