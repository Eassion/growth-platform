package io.growth.activity.domain;

import static io.growth.activity.domain.Campaign.*;

import io.growth.award.domain.Reward;

import io.growth.activity.domain.rule.RuleContext;

import java.time.Instant;

public abstract class DrawTemplate {
    public record Request(String user, long activity, String requestId) {}

    public record Order(String id, long pool, long candidate, int completed, int dayDrawNo, Long result) {}

    public record Result(String orderId, long pool, long prize, String title, Reward.Type awardType) {}

    protected abstract Campaign campaign(long activity);

    protected abstract Order claim(Request request, Campaign campaign, Instant now);

    protected abstract Stock stock();

    protected abstract long finish(Request request, Order order, Prize prize);

    public final Result draw(Request request) {
        Campaign activity = campaign(request.activity);
        Order order = claim(request, activity, Instant.now());
        long winner;
        if (order.result != null) {
            winner = order.result;
        } else {
            Prize candidate = activity.prizes().get(order.candidate);
            long selected =
                    candidate
                            .root()
                            .decide(
                                    new RuleContext(
                                            order.candidate, order.completed, order.dayDrawNo, order.id, stock()));
            winner = finish(request, order, activity.prizes().get(selected));
        }
        Prize prize = activity.prizes().get(winner);
        return new Result(order.id, order.pool, winner, prize.title(), prize.reward().type());
    }
}
