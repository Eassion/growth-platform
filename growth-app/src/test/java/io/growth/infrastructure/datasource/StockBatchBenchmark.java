package io.growth.infrastructure.datasource;

import io.growth.activity.infrastructure.stock.RedisStock;
import io.growth.activity.infrastructure.stock.StockSync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Explicitly opt in with -Dtest=StockBatchBenchmark on dedicated local test databases. */
@EnabledIfEnvironmentVariable(named = "STOCK_BENCH", matches = "true")
class StockBatchBenchmark {
    private static final int COUNT = 4096;
    private static final int ROUNDS = 3;
    private final String namespace = "stockbench" + UUID.randomUUID();
    private final String queue = "{" + namespace + "}:due";
    private final long base = 1000 + new Random().nextLong(1_000_000_000L) * 100;
    private final Optional<ProcessHandle> mysql = Optional.ofNullable(System.getenv("MYSQL_PID"))
            .flatMap(pid -> ProcessHandle.of(Long.parseLong(pid)));
    private Shards shards;
    private JdbcTemplate db;
    private StringRedisTemplate redis;

    private class TimedStock extends RedisStock {
        private final List<Long> samples = new ArrayList<>();
        private long start;
        private int confirmed;

        TimedStock() {
            super(redis, namespace);
        }

        @Override
        public List<String> due(int limit) {
            start = System.nanoTime();
            return super.due(limit);
        }

        @Override
        public void acknowledge(List<String> items) {
            super.acknowledge(items);
            samples.add(System.nanoTime() - start);
            confirmed += items.size();
        }
    }

    @Test
    void compare() throws Exception {
        var env = System.getenv();
        var factory = new LettuceConnectionFactory("127.0.0.1",
                Integer.parseInt(env.getOrDefault("SPRING_DATA_REDIS_PORT", "6379")));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        try {
            shards = new Shards("jdbc:mysql://127.0.0.1:" + env.getOrDefault("MYSQL_PORT", "3306")
                    + "/growth_stock_bench_{db}?connectionTimeZone=%2B08:00",
                    env.getOrDefault("MYSQL_USER", "root"), env.getOrDefault("MYSQL_PASSWORD", ""), true);
            db = shards.sql(0);
            for (int prizes : List.of(1, 10, 100)) {
                run(prizes, 256, 1024, new ArrayList<>());
                var sizes = new ArrayList<>(List.of(64, 128, 256, 512, 1024));
                Map<Integer, List<Long>> timings = new TreeMap<>();
                for (int round = 0; round < ROUNDS; round++) {
                    Collections.shuffle(sizes, new Random(420 + round));
                    for (int size : sizes)
                        run(prizes, size, COUNT, timings.computeIfAbsent(size, k -> new ArrayList<>()));
                }
                timings.forEach((size, samples) -> {
                    Collections.sort(samples);
                    long p99 = samples.get((int) Math.ceil(samples.size() * .99) - 1);
                    System.out.printf(Locale.ROOT, "BATCH_P99,%d,%d,%d,%.3f%n",
                            prizes, size, samples.size(), p99 / 1e6);
                });
            }
        } finally {
            if (shards != null) shards.close();
            factory.destroy();
        }
    }

    private long cpuNanos() {
        return mysql.flatMap(p -> p.info().totalCpuDuration()).map(d -> d.toNanos()).orElse(0L);
    }

    private void run(int prizes, int size, int count, List<Long> timings) {
        Set<TypedTuple<String>> tasks = new HashSet<>();
        int[] amounts = new int[prizes];
        for (int i = 0; i < count; i++) {
            amounts[i % prizes]++;
            tasks.add(TypedTuple.of((base + i % prizes) + ":" + UUID.randomUUID(), (double) i));
        }
        String range = " between " + base + " and " + (base + prizes - 1);
        db.batchUpdate("insert into activity_award values(?,1,1,?,?,null)",
                java.util.stream.IntStream.range(0, prizes)
                        .mapToObj(i -> new Object[]{base + i, amounts[i], amounts[i]}).toList());
        try {
            assertEquals(count, redis.opsForZSet().add(queue, tasks));
            var stock = new TimedStock();
            var sync = new StockSync(stock, shards, size, 8, 1000);
            int calls = 0;
            long cpu = cpuNanos();
            long start = System.nanoTime();
            while (stock.confirmed < count) {
                int before = stock.confirmed;
                sync.flush();
                calls++;
                assertTrue(stock.confirmed > before, "no progress");
            }
            long elapsed = System.nanoTime() - start;
            long used = cpuNanos() - cpu;
            assertEquals(0L, redis.opsForZSet().size(queue));
            assertEquals(count, db.queryForObject("select count(*) from stock_receipt where prize_id"
                    + range, Integer.class));
            assertEquals(prizes, db.queryForObject("select count(*) from activity_award where remaining=0 and id"
                    + range, Integer.class));
            assertEquals(count / size, stock.samples.size());
            timings.addAll(stock.samples);
            System.out.printf(Locale.ROOT, "BATCH_RUN,%d,%d,%d,%d,%.3f,%.3f%n",
                    prizes, size, count, calls, elapsed / 1e6, used / 1e6);
        } finally {
            redis.delete(queue);
            db.update("delete from stock_receipt where prize_id" + range);
            db.update("delete from activity_award where id" + range);
        }
    }
}
