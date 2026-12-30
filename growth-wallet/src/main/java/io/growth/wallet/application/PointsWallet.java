package io.growth.wallet.application;

import static io.growth.shared.exception.Failure.require;

import io.growth.infrastructure.datasource.Routed;
import io.growth.shared.event.Event;
import io.growth.wallet.domain.WalletRepository.State;
import io.growth.wallet.domain.WalletRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PointsWallet {
    private final WalletRepository repository;

    public PointsWallet(WalletRepository repository) {
        this.repository = repository;
    }

    @Routed
    public long balance(String user) {
        return repository.balance(user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public State openAndLock(String user) {
        repository.createIfAbsent(user);
        return lock(user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public State lock(String user) {
        return repository.lock(user);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void debit(String user, long activity, String eventId, int cost) {
        require(cost > 0, "INVALID_COST");
        require(repository.subtractIfSufficient(user, cost), "INSUFFICIENT_POINTS");
        repository.recordSpend("SPEND-" + eventId, user, activity, cost);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void credit(Event event, int points) {
        require(points > 0, "INVALID_POINTS");
        repository.recordCredit(event, points);
        require(repository.add(event.user(), points), "ACCOUNT_MISSING");
    }
}
