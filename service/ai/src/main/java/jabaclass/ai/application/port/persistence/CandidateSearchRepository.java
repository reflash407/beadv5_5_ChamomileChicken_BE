package jabaclass.ai.application.port.persistence;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import jabaclass.ai.application.dto.CandidateClassDto;
import jabaclass.ai.domain.model.UserVector;

public interface CandidateSearchRepository {

	List<CandidateClassDto> findTopK(UserVector userVector, Set<UUID> excludedProductIds, int k);

	List<CandidateClassDto> findPopular(Set<UUID> excludedProductIds, int k);
}
