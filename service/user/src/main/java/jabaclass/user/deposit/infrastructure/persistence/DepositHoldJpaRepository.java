package jabaclass.user.deposit.infrastructure.persistence;

import jabaclass.user.deposit.domain.DepositHold;

import org.springframework.data.jpa.repository.*;

import java.util.*;

public interface DepositHoldJpaRepository extends JpaRepository<DepositHold, UUID> {}
