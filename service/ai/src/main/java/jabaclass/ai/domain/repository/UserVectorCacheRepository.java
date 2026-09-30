package jabaclass.ai.domain.repository;

import java.util.Set;
import java.util.UUID;

import jabaclass.ai.domain.model.UserVectorProfile;

public interface UserVectorCacheRepository {

	UserVectorProfile getProfile(UUID userId);

	void saveProfile(UUID userId, UserVectorProfile profile);

	Set<UUID> getExcludedProductIds(UUID userId);

	void saveExcludedProductIds(UUID userId, Set<UUID> excludedProductIds);

	void addExcludedProductId(UUID userId, UUID productId);

	void deleteAllProfiles();
}
