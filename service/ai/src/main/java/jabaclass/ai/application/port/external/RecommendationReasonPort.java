package jabaclass.ai.application.port.external;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jabaclass.ai.application.dto.CandidateClassDto;

public interface RecommendationReasonPort {

	Map<UUID, String> generateRecommendationReasons(List<CandidateClassDto> candidates);
}
