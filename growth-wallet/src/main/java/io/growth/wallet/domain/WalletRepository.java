package io.growth.wallet.domain;

import io.growth.shared.event.Event;

public interface WalletRepository {
    record State(boolean blocked, long points) {}

    long balance(String user);
    void createIfAbsent(String user);
    State lock(String user);
    boolean subtractIfSufficient(String user, int cost);
    boolean add(String user, int points);
    void recordSpend(String id, String user, long activity, int cost);
    void recordCredit(Event event, int points);
}
