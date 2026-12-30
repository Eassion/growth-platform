package io.growth.activity.interfaces;

import static io.growth.shared.web.Identifiers.valid;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.DrawTemplate.Request;
import io.growth.activity.domain.DrawTemplate.Result;
import io.growth.infrastructure.ratelimit.TrafficGuard;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/activities/{activity}/users/{user}")
public class DrawController {
    private final DrawService draws;

    public DrawController(DrawService draws) {
        this.draws = draws;
    }

    @TrafficGuard
    @PostMapping("/draw")
    public Result draw(
            @PathVariable long activity,
            @PathVariable String user,
            @RequestHeader("Idempotency-Key") String key) {
        return draws.draw(new Request(valid(user), activity, valid(key)));
    }
}
