package io.growth.award.application;

import static io.growth.shared.exception.Failure.require;

import io.growth.award.domain.AwardRepository;
import io.growth.award.domain.Reward.Type;
import io.growth.shared.event.Event;
import io.growth.wallet.application.PointsWallet;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;

/** Invoked inside the consumer's user-shard transaction, with the outbox row locked. */
@Component
public class AwardDispatcher {
    @FunctionalInterface
    private interface Handler {
        String grant(Event event, long value);
    }

    private final AwardRepository awards;
    private final Map<Type, Handler> handlers;

    public AwardDispatcher(AwardRepository awards, PointsWallet wallets) {
        this.awards = awards;
        handlers = Map.of(
                Type.CREDIT, (e, v) -> {
                    wallets.credit(e, Math.toIntExact(v));
                    return "ISSUED";
                },
                Type.TICKET, (e, v) -> tickets(e, Math.toIntExact(v)),
                Type.MEMBER, this::extendMembership,
                // The order is the unique local coupon instance or fulfillment reference.
                Type.COUPON, (e, v) -> "ISSUED",
                Type.PHYSICAL, (e, v) -> "AWAITING_SHIPMENT");
    }

    public void dispatch(Event event) {
        var award = awards.lock(event);
        if (!award.status().equals("PENDING")) return;
        String status = handlers.get(award.type()).grant(event, award.value());
        require(awards.complete(event.id(), status), "AWARD_CONFLICT");
    }

    private String extendMembership(Event event, long days) {
        awards.extendMembership(event.user(), Duration.ofDays(days).toMillis());
        return "ISSUED";
    }

    public String tickets(Event event, int tickets) {
        awards.recordTickets(event, tickets);
        require(awards.addTickets(event.user(), event.activity(), tickets), "ACCOUNT_MISSING");
        return "ISSUED";
    }
}
