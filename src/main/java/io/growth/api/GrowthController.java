package io.growth.api;

import io.growth.activity.*;
import io.growth.behavior.BehaviorRewards;
import io.growth.wallet.PointsWallet;
import io.growth.domain.*;
import io.growth.domain.DrawTemplate.*;
import io.growth.infra.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class GrowthController {
    private final Accounts accounts;
    private final DrawService draws;
    private static final String ACTIVITY = "/activities/{activity}/users/{user}";
    private final BehaviorRewards rewards;
    private final PointsWallet wallets;
    private final Campaigns catalog;

    public GrowthController(Accounts accounts, DrawService draws, Campaigns catalog,
                            BehaviorRewards rewards, PointsWallet wallets) {
        this.rewards = rewards;
        this.wallets = wallets;
        this.accounts = accounts;
        this.draws = draws;
        this.catalog = catalog;
    }

    private String valid(String id) {
        Failure.require(id.matches("[a-z0-9_-]{1,64}"), "INVALID_ID");
        return id;
    }

    @GetMapping(ACTIVITY)
    public Accounts.Balance balance(@PathVariable long activity, @PathVariable String user) {
        return accounts.balance(valid(user), activity);
    }

    @GetMapping(ACTIVITY + "/awards/{order}")
    public Accounts.Award award(@PathVariable long activity, @PathVariable String user,
                                @PathVariable String order) {
        return accounts.award(valid(user), activity, valid(order));
    }

    @GetMapping("/users/{user}/wallet")
    public Map<String, Long> wallet(@PathVariable String user) {
        return Map.of("points", wallets.balance(valid(user)));
    }

    @GetMapping("/users/{user}/awards")
    public List<Accounts.HistoryEntry> recentAwards(@PathVariable String user) {
        return accounts.recentAwards(valid(user));
    }

    @GetMapping("/users/{user}/checkin")
    public Map<String, Boolean> checkinStatus(@PathVariable String user) {
        return Map.of("checkedIn", rewards.checkedInToday(valid(user)));
    }

    @PostMapping("/users/{user}/checkin")
    public Map<String, String> checkin(@PathVariable String user) {
        return Map.of("event", rewards.checkin(valid(user)));
    }

    @PostMapping(ACTIVITY + "/exchange")
    public Map<String, String> exchange(
            @PathVariable long activity,
            @PathVariable String user,
            @RequestHeader("Idempotency-Key") String key) {
        return Map.of("event", accounts.exchange(valid(user), catalog.get(activity), valid(key)));
    }

    @TrafficGuard
    @PostMapping(ACTIVITY + "/draw")
    public Result draw(
            @PathVariable long activity,
            @PathVariable String user,
            @RequestHeader("Idempotency-Key") String key) {
        return draws.draw(new Request(valid(user), activity, valid(key)));
    }

    @ExceptionHandler(Failure.class)
    ResponseEntity<?> error(Failure failure) {
        int status =
                switch (failure.getMessage()) {
                    case "DEGRADED" -> 503;
                    case "RATE_LIMITED" -> 429;
                    case "INVALID_ID" -> 400;
                    case "ACTIVITY_NOT_FOUND", "AWARD_NOT_FOUND" -> 404;
                    case "BLOCKED" -> 403;
                    default -> 409;
                };
        return ResponseEntity.status(status).body(Map.of("code", failure.getMessage()));
    }
}
