package io.growth.rule;

/** A node may be shared by multiple prizes and concurrent draws. */
@FunctionalInterface
public interface RuleNode {
    long decide(RuleContext context);
}
