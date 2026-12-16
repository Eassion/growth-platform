package io.growth.api;

import io.growth.application.*;
import io.growth.domain.*;
import io.growth.domain.DrawTemplate.*;
import io.growth.infra.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/activities/{activity}/users/{user}")
public class GrowthController {
    private final Accounts accounts;
    private final DrawService draws;
    private final Catalog catalog;

    public GrowthController(Accounts accounts, DrawService draws, Catalog catalog) {
        this.accounts = accounts;
        this.draws = draws;
        this.catalog = catalog;
    }

    private String valid(String id) {
        Failure.require(id.matches("[a-z0-9_-]{1,64}"), "INVALID_ID");
        return id;
    }

    @GetMapping
    public Accounts.Balance balance(@PathVariable long activity, @PathVariable String user) {
        return accounts.balance(valid(user), activity);
    }

    @GetMapping("/awards/{order}")
    public Accounts.Award award(@PathVariable long activity, @PathVariable String user,
                                @PathVariable String order) {
        return accounts.award(valid(user), activity, valid(order));
    }

    @PostMapping("/checkin")
    public Map<String, String> checkin(@PathVariable long activity, @PathVariable String user) {
        return Map.of("event", accounts.earn(valid(user), catalog.get(activity), "", false));
    }

    @PostMapping("/exchange")
    public Map<String, String> exchange(
            @PathVariable long activity,
            @PathVariable String user,
            @RequestHeader("Idempotency-Key") String key) {
        return Map.of("event", accounts.earn(valid(user), catalog.get(activity), valid(key), true));
    }

    @TrafficGuard
    @PostMapping("/draw")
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
