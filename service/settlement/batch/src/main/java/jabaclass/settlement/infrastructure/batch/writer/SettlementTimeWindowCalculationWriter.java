package jabaclass.settlement.infrastructure.batch.writer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.application.service.calculation.SettlementCalculationChunk;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders.Candidate;
import lombok.RequiredArgsConstructor;

/** Stores results and exception states in the step's chunk transaction. */
@RequiredArgsConstructor
public class SettlementTimeWindowCalculationWriter implements ItemWriter<Candidate> {

	private final SettlementCalculationRepository repository;
	private final Function<List<SettlementCalculationInput>, SettlementCalculationChunk.Result> calculateAndSave;
	private final UUID runId;

	@Override
	public void write(Chunk<? extends Candidate> chunk) {
		List<SettlementCalculationInput> inputs = new ArrayList<>(chunk.size());
		Set<UUID> heldIds = new HashSet<>();
		for (Candidate candidate : chunk) {
			inputs.add(candidate.input());
			if (candidate.onHold()) {
				heldIds.add(candidate.input().id());
			}
		}

		SettlementCalculationChunk.Result result = calculateAndSave.apply(inputs);
		if (heldIds.isEmpty() && result.failures().isEmpty()) {
			return;
		}

		List<SettlementTargetUpdate> updates = new ArrayList<>(result.failures());
		for (SettlementTargetCalculation row : result.calculations()) {
			if (heldIds.contains(row.getSettlementTargetId())) {
				updates.add(SettlementTargetUpdate.calculated(row.getSettlementTargetId()));
			}
		}
		repository.updateTargets(updates, runId);
	}
}
