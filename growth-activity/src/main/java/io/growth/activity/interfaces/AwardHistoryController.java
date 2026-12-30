package io.growth.activity.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.activity.domain.Accounts;
import io.growth.award.domain.AwardRepository.HistoryEntry;

import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class AwardHistoryController {
    private final Accounts accounts;

    public AwardHistoryController(Accounts accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/users/{user}/awards")
    public List<HistoryEntry> recentAwards(@PathVariable String user) {
        return accounts.recentAwards(valid(user));
    }
}
