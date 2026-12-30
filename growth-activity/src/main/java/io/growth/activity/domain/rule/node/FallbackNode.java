package io.growth.activity.domain.rule.node;

import io.growth.activity.domain.rule.*;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

public record FallbackNode(long prize) implements RuleNode {
    @Override
    public long decide(RuleContext context) {
        return prize;
    }

    @Component
    public static final class Factory implements RuleNodeFactory {
        @Override
        public Set<String> kinds() {
            return Set.of("FALLBACK");
        }

        @Override
        public RuleNode create(RuleConfig config, RuleNode pass, RuleNode fail, Map<Long, RuleNode> unlimited) {
            if (pass != null || fail != null) throw new IllegalArgumentException("unexpected fallback branch");
            RuleNode leaf = unlimited.get(config.argument());
            if (leaf == null) throw new IllegalArgumentException("unsafe fallback " + config.argument());
            return leaf;
        }
    }
}
