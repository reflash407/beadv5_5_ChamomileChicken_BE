package jabaclass.user.deposit.domain.repository;

import jabaclass.user.deposit.domain.DepositHold;

import java.util.*;

public interface DepositHoldRepository {
    DepositHold save(DepositHold entity);

    Optional<DepositHold> findById(UUID id);
}
