package io.growth.activity.infrastructure.jobs;

import io.growth.activity.application.DrawService;
import io.growth.activity.domain.DrawTemplate.Request;
import io.growth.infrastructure.datasource.Shards;

import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;


@Component
public class Recovery {
    private static final Logger log = LoggerFactory.getLogger(Recovery.class);
    private final Shards shards;
    private final DrawService draws;

    public Recovery(Shards shards, DrawService draws) {
        this.shards = shards;
        this.draws = draws;
    }

    @Scheduled(fixedDelayString = "${growth.poll}")
    public void resume() {
        for (int db = 1; db <= 2; db++)
            for (int t = 0; t < 4; t++) {
                String table = "draw_order" + new Shards.Route(db, t).suffix();
                var requests =
                        shards.sql(db)
                                .query(
                                        "select user_id,activity_id,request_id from "
                                                + table
                                                + " where result_id is null and created_at<? order"
                                                + " by created_at limit 50",
                                        (r, n) ->
                                                new Request(
                                                        r.getString(1),
                                                        r.getLong(2),
                                                        r.getString(3)),
                                        System.currentTimeMillis() - 5000);
                for (Request request : requests) {
                    try {
                        draws.draw(request);
                    } catch (Exception ex) {
                        log.error("pending order {}", request, ex);
                    }
                }
            }
    }
}
