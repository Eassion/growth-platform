package io.growth.award.domain;

public record Award(String orderId, long prize, String title, Reward.Type type, long value, String status) {}
