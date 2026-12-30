package io.growth.activity.domain.rule.node;

import io.growth.activity.domain.rule.*;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

public record UnlockNode(int minimum, boolean daily, RuleNode pass, RuleNode fail) implements RuleNode {
    public UnlockNode {
        if (minimum < 1) throw new IllegalArgumentException("invalid unlock threshold");
        if (pass == null || fail == null) throw new IllegalArgumentException("missing unlock branch");
    }

    @Override
    public long decide(RuleContext context) {
        int count = daily ? context.dayDrawNo() : context.completed();
        return (count >= minimum ? pass : fail).decide(context);
    }

    @Component
    public static final class Factory implements RuleNodeFactory {
        @Override
        public Set<String> kinds() {
            return Set.of("UNLOCK", "DAILY_UNLOCK");
        }

        @Override
        public RuleNode create(RuleConfig config, RuleNode pass, RuleNode fail, Map<Long, RuleNode> unlimited) {
            return new UnlockNode(Math.toIntExact(config.argument()), config.kind().equals("DAILY_UNLOCK"), pass, fail);
        }
    }
}
