package io.growth.activity.domain.rule;

public record RuleContext(
        long candidate, int completed, int dayDrawNo, String order, StockReservation stock) {
    @FunctionalInterface
    public interface StockReservation {
        boolean reserve(long prize, String order);
    }
}
