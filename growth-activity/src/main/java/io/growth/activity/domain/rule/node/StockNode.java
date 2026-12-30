package io.growth.activity.domain.rule.node;

import io.growth.activity.domain.rule.*;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

public record StockNode(RuleNode empty) implements RuleNode {
    public StockNode {
        if (empty == null) throw new IllegalArgumentException("missing stock fallback");
    }

    @Override
    public long decide(RuleContext context) {
        return context.stock().reserve(context.candidate(), context.order())
                ? context.candidate()
                : empty.decide(context);
    }

    @Component
    public static final class Factory implements RuleNodeFactory {
        @Override
        public Set<String> kinds() {
            return Set.of("STOCK");
        }

        @Override
        public RuleNode create(RuleConfig config, RuleNode pass, RuleNode fail, Map<Long, RuleNode> unlimited) {
            if (pass != null) throw new IllegalArgumentException("unexpected stock pass branch");
            return new StockNode(fail);
        }
    }
}
