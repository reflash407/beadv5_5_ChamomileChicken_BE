package jabaclass.settlement.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import jabaclass.settlement.domain.repository.SettlementFeeStatementRepository;

@SpringBootTest(properties = "settlement.batch.aggregate.fee-storage=json")
@ActiveProfiles("test")
@DirtiesContext
class SettlementJsonAggregationStorageTest {

	private static final String MONTH = "2026-03";

	@Autowired
	private SettlementAggregationUseCase aggregation;
	@Autowired
	private SettlementAggregationRepository selectedRepository;
	@Autowired
	private SettlementAggregationJdbcRepository tableRepository;
	@Autowired
	private SettlementFeeStatementRepository feeStatements;
	@Autowired
	private SettlementJpaRepository settlements;
	@Autowired
	private NamedParameterJdbcTemplate jdbc;
	@Autowired
	private PlatformTransactionManager transactions;

	@Test
	void persistsOneJsonDocumentAndPreservesBothStorageFormatsDuringLateAdjustments() {
		Settlement json = prepare(MONTH);
		Settlement legacy = prepare(MONTH);
		Settlement differentMonth = prepare("2026-04");
		SettlementFeeLine standard = feeLine(40_000, "100.25", "4.01");
		SettlementFeeLine refund = feeLine(60_000, "-50.00", "-3.00");
		SettlementAggregationTotals jsonTotal = totals(json, List.of(standard, refund));
		SettlementAggregationTotals legacyTotal = totals(legacy, List.of(standard));

		assertThat(aggregation.finalizeSettlements(MONTH, List.of(jsonTotal, totals(differentMonth, List.of(standard)))))
			.isEqualTo(1);
		assertThat(aggregation.finalizeSettlements(MONTH, List.of(jsonTotal))).isZero();
		assertThat(settlements.findById(json.getId()).orElseThrow().getFeeStatementLines())
			.containsExactly(standard, refund);
		assertThat(settlements.findById(differentMonth.getId()).orElseThrow().getFeeStatementLines()).isNull();
		assertThat(tableFeeRows(json)).isZero();

		TransactionTemplate transaction = new TransactionTemplate(transactions);
		transaction.executeWithoutResult(status -> assertThat(tableRepository.finalizeSettlements(
			MONTH, List.of(legacyTotal), SettlementStatus.PREPARING, SettlementStatus.CREATED
		)).isEqualTo(1));

		SettlementFeeLine jsonDelta = feeLine(40_000, "25.00", "1.00");
		SettlementFeeLine newRate = feeLine(80_000, "10.00", "0.80");
		SettlementFeeLine legacyDelta = feeLine(40_000, "50.00", "2.00");
		// Late adjustment writes the updated totals and then merges only the new calculation rows.
		transaction.executeWithoutResult(status -> {
			SettlementAggregationTotals updated = totals(json, List.of(standard, refund, jsonDelta, newRate));
			SettlementAggregationTotals updatedLegacy = totals(legacy, List.of(standard, legacyDelta));
			List<SettlementAggregationTotals> amounts = List.of(updated, updatedLegacy).stream()
				.map(total -> new SettlementAggregationTotals(
					total.settlementId(), total.gross(), total.fee(), total.net(), total.count()
				))
				.toList();
			assertThat(selectedRepository.finalizeSettlements(
				MONTH, amounts, SettlementStatus.CREATED, SettlementStatus.CREATED
			)).isEqualTo(2);
			feeStatements.addFromCalculations(List.of(
				addCalculation(json, jsonDelta), addCalculation(json, newRate), addCalculation(legacy, legacyDelta)
			));
		});

		Settlement updated = settlements.findById(json.getId()).orElseThrow();
		assertThat(updated.getFeeStatementLines()).containsExactly(
			new SettlementFeeLine(40_000, new BigDecimal("125.25"), new BigDecimal("5.01"), 2),
			refund, newRate
		);
		assertThat(updated.getSettlementAmount()).isEqualByComparingTo("82.44");
		assertThat(tableFeeRows(json)).isZero();
		assertThat(settlements.findById(legacy.getId()).orElseThrow().getFeeStatementLines()).isNull();
		assertThat(tableFeeRows(legacy)).isEqualTo(1);
		assertThat(jdbc.queryForObject("""
			SELECT fee_amount FROM settlement_fee_statements WHERE settlement_id = :id AND rate_micros = 40000
			""", Map.of("id", legacy.getId()), BigDecimal.class)).isEqualByComparingTo("6.01");
	}

	@Test
	void rollsBackTheMonthlySummaryAndJsonTogetherWhenAFirstLateAdjustmentFails() {
		Settlement newcomer = prepare(MONTH);
		SettlementFeeLine line = feeLine(40_000, "100.25", "4.01");
		SettlementAggregationTotals amount = new SettlementAggregationTotals(
			newcomer.getId(), line.base(), line.fee(), line.base().subtract(line.fee()), 1
		);
		TransactionTemplate transaction = new TransactionTemplate(transactions);
		transaction.executeWithoutResult(status -> {
			applyFirstAdjustment(newcomer, amount, line);
			status.setRollbackOnly();
		});

		Settlement beforeRetry = settlements.findById(newcomer.getId()).orElseThrow();
		assertThat(beforeRetry.getStatus()).isEqualTo(SettlementStatus.PREPARING);
		assertThat(beforeRetry.getFeeStatementLines()).isNull();
		transaction.executeWithoutResult(status -> applyFirstAdjustment(newcomer, amount, line));
		Settlement finished = settlements.findById(newcomer.getId()).orElseThrow();
		assertThat(finished.getStatus()).isEqualTo(SettlementStatus.CREATED);
		assertThat(finished.getFeeStatementLines()).containsExactly(line);
		assertThat(tableFeeRows(newcomer)).isZero();
	}

	private void applyFirstAdjustment(
		Settlement settlement, SettlementAggregationTotals amounts, SettlementFeeLine line
	) {
		assertThat(selectedRepository.finalizeSettlements(
			MONTH, List.of(amounts), SettlementStatus.PREPARING, SettlementStatus.CREATED
		)).isEqualTo(1);
		feeStatements.addFromCalculations(List.of(addCalculation(settlement, line)));
	}

	private Settlement prepare(String month) {
		return settlements.saveAndFlush(new Settlement(
			UUID.randomUUID(), month, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
			SettlementStatus.PREPARING
		));
	}

	private SettlementFeeLine feeLine(long micros, String base, String fee) {
		return new SettlementFeeLine(micros, new BigDecimal(base), new BigDecimal(fee), 1);
	}

	private SettlementAggregationTotals totals(Settlement settlement, List<SettlementFeeLine> lines) {
		BigDecimal gross = lines.stream().map(SettlementFeeLine::base).reduce(BigDecimal.ZERO, BigDecimal::add);
		BigDecimal fee = lines.stream().map(SettlementFeeLine::fee).reduce(BigDecimal.ZERO, BigDecimal::add);
		return new SettlementAggregationTotals(settlement.getId(), gross, fee, gross.subtract(fee), lines.size(), lines);
	}

	private UUID addCalculation(Settlement settlement, SettlementFeeLine line) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
			INSERT INTO settlement_target_calculations
			    (id, settlement_id, settlement_target_id, seller_id, settlement_month, settlement_base_amount,
			     applied_fee_rate, fee_amount, net_amount, calculated_at, created_at, updated_at)
			VALUES (:id, :settlement, :target, :seller, :month, :base, :rate, :fee, :net, now(), now(), now())
			""", Map.of(
				"id", id, "settlement", settlement.getId(), "target", UUID.randomUUID(), "seller", settlement.getSellerId(),
				"month", MONTH, "base", line.base(), "rate", SettlementFeeLine.appliedRate(line.rateMicros()),
				"fee", line.fee(), "net", line.base().subtract(line.fee())
			));
		return id;
	}

	private long tableFeeRows(Settlement settlement) {
		return jdbc.queryForObject(
			"SELECT count(*) FROM settlement_fee_statements WHERE settlement_id = :id",
			Map.of("id", settlement.getId()), Long.class
		);
	}
}
