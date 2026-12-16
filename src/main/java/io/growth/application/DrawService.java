package io.growth.application;

import io.growth.domain.*;
import io.growth.domain.Campaign.*;

import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class DrawService extends DrawTemplate {
    private final Accounts accounts;
    private final Campaigns catalog;
    private final Stock stock;

    public DrawService(Accounts accounts, Campaigns catalog, Stock stock) {
        this.accounts = accounts;
        this.catalog = catalog;
        this.stock = stock;
    }

    protected Campaign campaign(long activity) {
        return catalog.get(activity);
    }

    protected Stock stock() {
        return stock;
    }

    protected Order claim(Request r, Campaign c, Instant now) {
        return accounts.claim(r.user(), c, r.requestId(), now);
    }

    protected long finish(Request r, Order order, Prize prize) {
        return accounts.finish(r.user(), r.activity(), r.requestId(), order, prize);
    }
}
