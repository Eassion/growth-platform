package io.growth.activity.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.activity.domain.Accounts;
import io.growth.activity.domain.Campaigns;
import io.growth.award.domain.Award;
import io.growth.shared.web.EventResponse;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/activities/{activity}/users/{user}")
public class ActivityController {
    private final Accounts accounts;
    private final Campaigns catalog;

    public ActivityController(Accounts accounts, Campaigns catalog) {
        this.accounts = accounts;
        this.catalog = catalog;
    }

    @GetMapping
    public Accounts.Balance balance(@PathVariable long activity, @PathVariable String user) {
        return accounts.balance(valid(user), activity);
    }

    @GetMapping("/awards/{order}")
    public Award award(@PathVariable long activity, @PathVariable String user,
                                @PathVariable String order) {
        return accounts.award(valid(user), activity, valid(order));
    }

    @PostMapping("/exchange")
    public EventResponse exchange(
            @PathVariable long activity,
            @PathVariable String user,
            @RequestHeader("Idempotency-Key") String key) {
        return new EventResponse(accounts.exchange(valid(user), catalog.get(activity), valid(key)));
    }
}
