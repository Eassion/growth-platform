package io.growth.activity.domain.rule;

import static org.junit.jupiter.api.Assertions.*;

import io.growth.activity.domain.rule.node.FallbackNode;
import io.growth.activity.domain.rule.node.StockNode;
import io.growth.activity.domain.rule.node.UnlockNode;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.*;

class RuleTreeBuilderTest {
    private final RuleTreeBuilder builder = new RuleTreeBuilder(
            List.of(new UnlockNode.Factory(), new StockNode.Factory(), new FallbackNode.Factory()));
    private final Set<Long> unlimited = Set.of(101L);

    @Test
    void springDiscoversAnAdditionalFactoryAndBuildsEachNodeOnce() {
        class CountingFactory implements RuleNodeFactory {
            int calls;

            public Set<String> kinds() {
                return Set.of("TEST");
            }

            public RuleNode create(RuleConfig config, RuleNode pass, RuleNode fail, Map<Long, RuleNode> leaves) {
                calls++;
                return context -> config.argument();
            }
        }
        var factory = new CountingFactory();
        try (var spring = new AnnotationConfigApplicationContext()) {
            spring.registerBean(CountingFactory.class, () -> factory);
            spring.scan("io.growth.activity.domain.rule");
            spring.refresh();
            var trees = spring.getBean(RuleTreeBuilder.class).forActivity(Map.of(
                    1L, new RuleConfig("UNLOCK", 2, 2L, 2L),
                    2L, new RuleConfig("TEST", 101, null, null)), unlimited);
            var root = assertInstanceOf(UnlockNode.class, trees.rootFor(103, 1L));
            assertSame(root.pass(), root.fail());
            assertSame(root.pass(), trees.rootFor(102, 2L));
            assertEquals(1, factory.calls);
        }
    }

    @Test
    void rejectsDuplicateFactories() {
        assertThrows(IllegalArgumentException.class, () -> new RuleTreeBuilder(
                List.of(new StockNode.Factory(), new StockNode.Factory())));
    }

    @Test
    void checksDepthEvenWhenTheEntireSubtreeIsCached() {
        Map<Long, RuleConfig> configs = new HashMap<>();
        configs.put(33L, new RuleConfig("FALLBACK", 101, null, null));
        for (long id = 1; id <= 32; id++)
            configs.put(id, new RuleConfig("STOCK", 0, null, id + 1));
        var trees = builder.forActivity(configs, unlimited);
        var root = trees.rootFor(102, 2L);
        assertThrows(IllegalArgumentException.class, () -> trees.rootFor(103, 1L));
        assertSame(root, trees.rootFor(102, 2L));
        assertThrows(IllegalArgumentException.class, () -> builder.forActivity(configs, unlimited).rootFor(103, 1L));
    }

    @Test
    void onlyUnlimitedPrizesCanOmitTheRoot() {
        var trees = builder.forActivity(Map.of(1L, new RuleConfig("FALLBACK", 101, null, null)), unlimited);
        assertSame(trees.rootFor(101, null), trees.rootFor(102, 1L));
        assertThrows(IllegalArgumentException.class, () -> trees.rootFor(102, null));
        assertThrows(IllegalArgumentException.class, () -> trees.rootFor(101, 1L));
    }

    @Test
    void rejectsInvalidRulesBeforeDrawing() {
        var leaf = new RuleConfig("FALLBACK", 101, null, null);
        for (var invalid : List.of(
                new RuleConfig("UNKNOWN", 0, null, null),
                new RuleConfig("FALLBACK", 102, null, null),
                new RuleConfig("STOCK", 0, null, null),
                new RuleConfig("STOCK", 0, null, 99L),
                new RuleConfig("UNLOCK", 1, null, 2L),
                new RuleConfig("DAILY_UNLOCK", 0, 2L, 2L))) {
            var trees = builder.forActivity(Map.of(1L, invalid, 2L, leaf), unlimited);
            assertThrows(IllegalArgumentException.class, () -> trees.rootFor(102, 1L), invalid.toString());
        }
    }
}
