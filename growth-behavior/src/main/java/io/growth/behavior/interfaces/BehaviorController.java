package io.growth.behavior.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.behavior.application.BehaviorRewards;
import io.growth.shared.web.EventResponse;

import org.springframework.web.bind.annotation.*;

@RestController
public class BehaviorController {
    private final BehaviorRewards rewards;

    public BehaviorController(BehaviorRewards rewards) {
        this.rewards = rewards;
    }

    @PostMapping("/users/{user}/checkin")
    public EventResponse checkin(@PathVariable String user) {
        return new EventResponse(rewards.checkin(valid(user)));
    }
}
