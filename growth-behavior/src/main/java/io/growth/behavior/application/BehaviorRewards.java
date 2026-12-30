package io.growth.behavior.application;

import static io.growth.shared.exception.Failure.require;

import io.growth.behavior.domain.BehaviorRepository;
import io.growth.infrastructure.datasource.Routed;
import io.growth.shared.event.Event;
import io.growth.wallet.application.PointsWallet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

@Service
public class BehaviorRewards {
    private final BehaviorRepository records;
    private final TransactionTemplate tx;
    private final PointsWallet wallets;

    public BehaviorRewards(BehaviorRepository records, TransactionTemplate tx,
                           PointsWallet wallets) {
        this.records = records;
        this.tx = tx;
        this.wallets = wallets;
    }

    @Routed
    public boolean checkedInToday(String user) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        return records.count(user, "CHECK_IN", today) > 0;
    }

    @Routed
    public String checkin(String user) {
        return reward(user, "CHECK_IN", null);
    }

    // Only trusted callers supply business IDs. Check-in always uses the server date.
    @Routed
    public String reward(String user, String code, String businessId) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        if ("CHECK_IN".equals(code)) businessId = today.toString();
        require(code != null && code.matches("[A-Z_]{1,32}") && businessId != null
                && !businessId.isBlank(), "INVALID_BEHAVIOR");
        String key = user + ":" + code + ":" + businessId;
        String id = "REBATE-" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        var rule = records.rule(code);
        return tx.execute(status -> {
            // Serialize before the first snapshot read, including concurrent first-time users.
            var wallet = wallets.openAndLock(user);
            if (records.exists(id)) return id;
            require(rule != null && rule.enabled(), "BEHAVIOR_DISABLED");
            require(!wallet.blocked(), "BLOCKED");
            int used = records.count(user, code, rule.daily() ? today : null);
            require(used < rule.limit(), "BEHAVIOR_LIMIT");
            records.insert(id, user, code, today);
            wallets.credit(new Event(id, user, null, "REBATE", rule.points()), rule.points());
            return id;
        });
    }
}
