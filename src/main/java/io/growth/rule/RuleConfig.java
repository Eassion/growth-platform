package io.growth.rule;

public record RuleConfig(String kind, long argument, Long passId, Long failId) {}
