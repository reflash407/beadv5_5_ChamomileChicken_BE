package jabaclass.user.deposit.infrastructure.persistence;

import jabaclass.user.deposit.domain.DepositHold;
import jabaclass.user.deposit.domain.repository.DepositHoldRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
@RequiredArgsConstructor
public class DepositHoldRepositoryAdapter implements DepositHoldRepository {
    private final DepositHoldJpaRepository repository;

    public DepositHold save(DepositHold entity) {
        return repository.saveAndFlush(entity);
    }

    public Optional<DepositHold> findById(UUID id) {
        return repository.findById(id);
    }
}
