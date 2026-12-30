package io.growth.activity.domain.rule;

import java.util.Map;
import java.util.Set;

public interface RuleNodeFactory {
    Set<String> kinds();

    /** A missing branch is null. Each factory validates the branches its rule requires. */
    RuleNode create(RuleConfig config, RuleNode pass, RuleNode fail, Map<Long, RuleNode> unlimited);
}
