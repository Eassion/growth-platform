package io.growth.activity.infrastructure.stock;

import io.growth.activity.domain.Campaign.Stock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
@ConditionalOnProperty(name = "growth.external", havingValue = "true")
public class RedisStock implements Stock {
    private final StringRedisTemplate redis;
    private final String prefix;
    private static final DefaultRedisScript<Long> HOLD =
            new DefaultRedisScript<>(
                    """
                    local answer = redis.call('GET', KEYS[2])
                    if answer then return tonumber(answer) end
                    local left = redis.call('GET',KEYS[1])
                    if not left or not string.match(left, '^%d+$') then return -1 end
                    if left == '0' then return 0 end
                    if string.sub(left,1,1) == '0' or tonumber(left) > 2147483647 then return -1 end
                    -- Redis scripts do not roll back runtime errors. Validate the queue before writing.
                    redis.call('ZCARD',KEYS[3])
                    if redis.call('SETNX',KEYS[2],1) == 0 then return -1 end
                    redis.call('DECR',KEYS[1])
                    redis.call('ZADD',KEYS[3],ARGV[1],ARGV[2])
                    return 1
                    """,
                    Long.class);

    public RedisStock(StringRedisTemplate redis, @Value("${growth.namespace}") String name) {
        this.redis = redis;
        this.prefix = "{" + name + "}:";
    }

    public void prepare(long prize, int count) {
        // Live stock is seeded explicitly before opening sales. Never refill from a lagging SQL
        // mirror.
        if (!Boolean.TRUE.equals(redis.hasKey(prefix + "left:" + prize)))
            throw new IllegalStateException("uninitialized stock " + prize);
    }

    public boolean reserve(long prize, String order) {
        Long result =
                redis.execute(
                        HOLD,
                        List.of(prefix + "left:" + prize, prefix + "held:" + order, prefix + "due"),
                        Long.toString(System.currentTimeMillis() + 1500),
                        prize + ":" + order);
        if (result == null || result < 0) throw new IllegalStateException("stock unavailable");
        return result == 1;
    }

    public List<String> due(int limit) {
        return List.copyOf(
                redis.opsForZSet()
                        .rangeByScore(prefix + "due", 0, System.currentTimeMillis(), 0, limit));
    }

    public void acknowledge(List<String> items) {
        if (!items.isEmpty()) redis.opsForZSet().remove(prefix + "due", items.toArray());
    }
}
