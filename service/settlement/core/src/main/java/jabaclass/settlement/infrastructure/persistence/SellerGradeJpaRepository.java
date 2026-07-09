package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.settlement.domain.model.grade.SellerGrade;

public interface SellerGradeJpaRepository extends JpaRepository<SellerGrade, UUID> {

	Optional<SellerGrade> findBySellerIdAndCalculatedMonth(
		UUID sellerId,
		String calculatedMonth
	);

	List<SellerGrade> findAllBySellerIdInAndCalculatedMonthIn(
		Set<UUID> sellerIds,
		Set<String> calculatedMonths
	);
}
