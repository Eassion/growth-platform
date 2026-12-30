package io.growth.activity.domain.rule;

import io.growth.activity.domain.rule.node.FallbackNode;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public final class RuleTreeBuilder {
    private static final int MAX_DEPTH = 32;
    private final Map<String, RuleNodeFactory> factories;

    public RuleTreeBuilder(List<RuleNodeFactory> factories) {
        Map<String, RuleNodeFactory> registry = new HashMap<>();
        for (var factory : factories) {
            for (String kind : factory.kinds()) {
                if (registry.putIfAbsent(kind, factory) != null)
                    throw new IllegalArgumentException("duplicate rule factory " + kind);
            }
        }
        this.factories = Map.copyOf(registry);
    }

    public BuildSession forActivity(Map<Long, RuleConfig> configs, Set<Long> unlimitedPrizes) {
        Map<Long, RuleNode> leaves = new HashMap<>();
        for (long prize : unlimitedPrizes) leaves.put(prize, new FallbackNode(prize));
        return new BuildSession(Map.copyOf(configs), Map.copyOf(leaves));
    }

    private record Built(RuleNode node, int height) {}

    /** One session per activity load. Node IDs are unique only within an activity. */
    public final class BuildSession {
        private final Map<Long, RuleConfig> configs;
        private final Map<Long, RuleNode> unlimited;
        private final Map<Long, Built> built = new HashMap<>();
        private final Set<Long> visiting = new LinkedHashSet<>();

        private BuildSession(Map<Long, RuleConfig> configs, Map<Long, RuleNode> unlimited) {
            this.configs = configs;
            this.unlimited = unlimited;
        }

        public RuleNode rootFor(long prize, Long rootId) {
            RuleNode leaf = unlimited.get(prize);
            if (leaf != null) {
                if (rootId != null) throw new IllegalArgumentException("unexpected rule root for prize " + prize);
                return leaf;
            }
            if (rootId == null) throw new IllegalArgumentException("missing rule root for prize " + prize);
            return resolve(rootId).node();
        }

        private Built resolve(Long id) {
            if (id == null) return new Built(null, 0);
            Built cached = built.get(id);
            // A shared subtree can be reached through a longer path on a later visit.
            if (visiting.size() + (cached == null ? 1 : cached.height()) > MAX_DEPTH)
                throw new IllegalArgumentException("rule depth exceeds " + MAX_DEPTH + " at " + id);
            if (cached != null) return cached;
            if (!visiting.add(id))
                throw new IllegalArgumentException("rule cycle " + visiting + " -> " + id);
            try {
                RuleConfig config = configs.get(id);
                if (config == null) throw new IllegalArgumentException("missing rule node " + id);
                RuleNodeFactory factory = factories.get(config.kind());
                if (factory == null)
                    throw new IllegalArgumentException("unknown rule kind " + config.kind());
                Built pass = resolve(config.passId());
                Built fail = resolve(config.failId());
                RuleNode node = factory.create(config, pass.node(), fail.node(), unlimited);
                int height = 1 + Math.max(pass.height(), fail.height());
                Built result = new Built(Objects.requireNonNull(node), height);
                built.put(id, result);
                return result;
            } finally {
                visiting.remove(id);
            }
        }
    }
}
