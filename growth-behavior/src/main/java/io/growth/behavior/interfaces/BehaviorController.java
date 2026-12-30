package io.growth.behavior.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.behavior.application.BehaviorRewards;
import io.growth.shared.web.EventResponse;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class BehaviorController {
    private final BehaviorRewards rewards;

    public BehaviorController(BehaviorRewards rewards) {
        this.rewards = rewards;
    }

    @GetMapping("/users/{user}/checkin")
    public Map<String, Boolean> checkinStatus(@PathVariable String user) {
        return Map.of("checkedIn", rewards.checkedInToday(valid(user)));
    }

    @PostMapping("/users/{user}/checkin")
    public EventResponse checkin(@PathVariable String user) {
        return new EventResponse(rewards.checkin(valid(user)));
    }
}
