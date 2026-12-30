package io.growth.infra;

import static io.growth.domain.Failure.require;

import io.growth.activity.Accounts;
import io.growth.application.Event;
import io.growth.wallet.PointsWallet;
import io.growth.domain.*;
import io.growth.domain.Campaign.*;
import io.growth.domain.DrawTemplate.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

@Service
public class JdbcAccounts implements Accounts {
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final Orders orders;
    private final PointsWallet wallets;
    private final Event.Outbox events;
    private final AwardDispatcher dispatcher;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public JdbcAccounts(JdbcTemplate sql, TransactionTemplate tx, Orders orders,
                        AwardDispatcher dispatcher, PointsWallet wallets, Event.Outbox events) {
        this.wallets = wallets;
        this.events = events;
        this.dispatcher = dispatcher;
        this.sql = sql;
        this.tx = tx;
        this.orders = orders;
    }

    @Routed
    public Balance balance(String user, long activity) {
        return sql.query("select tickets,used_total,completed from account where user_id=? and activity_id=?",
                r -> r.next() ? new Balance(r.getInt(1), r.getInt(2), r.getInt(3))
                        : new Balance(0, 0, 0), user, activity);
    }

    @Routed
    public String exchange(String user, Campaign campaign, String request) {
        long activity = campaign.id();
        String input = user + ":" + activity + ":QUOTA:" + request;
        String id = "QUOTA-" + UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8));
        return tx.execute(s -> {
            var wallet = wallets.lock(user);
            if (sql.queryForObject("select count(*) from outbox where event_id=?", Integer.class, id) > 0)
                return id;
            require(!wallet.blocked(), "BLOCKED");
            Instant now = Instant.now();
            require(!now.isBefore(campaign.opens()) && now.isBefore(campaign.closes()), "CLOSED");
            wallets.debit(user, activity, id, campaign.cost());
            sql.update("insert ignore into account values(?,?,0,0,0,CURRENT_DATE,0,'0000-00',0)",
                    user, activity);
            events.enqueue(new Event(id, user, activity, "QUOTA", campaign.tickets()));
            return id;
        });
    }

    private record Quota(int completed, int tickets, int used, LocalDate day, int daily,
                         String month, int monthly) {}

    private Quota lockQuota(String user, long activity) {
        // Keep the locking read single-table. Outer joins may return a stale child row on H2.
        return sql.query(
                """
                select completed,tickets,used_total,day_key,used_day,month_key,used_month
                from account where user_id=? and activity_id=? for update
                """,
                r -> r.next() ? new Quota(r.getInt("completed"), r.getInt("tickets"),
                        r.getInt("used_total"), r.getObject("day_key", LocalDate.class),
                        r.getInt("used_day"), r.getString("month_key"), r.getInt("used_month"))
                        : new Quota(0, 0, 0, null, 0, null, 0),
                user, activity);
    }

    @Routed
    public Order claim(String user, Campaign campaign, String request, Instant now) {
        long activity = campaign.id();
        return tx.execute(
                s -> {
                    // Serialize first. A snapshot read before this lock can miss a concurrent retry.
                    var wallet = wallets.lock(user);
                    Order old = orders.find(user, activity, request);
                    if (old != null) return old;
                    long pool = campaign.select(new Player(wallet.blocked(), wallet.points()), now);
                    Quota quota = lockQuota(user, activity);
                    LocalDate date = now.atZone(ZONE).toLocalDate();
                    String month = YearMonth.from(date).toString();
                    int daily = date.equals(quota.day()) ? quota.daily() : 0;
                    int monthly = month.equals(quota.month()) ? quota.monthly() : 0;
                    require(quota.tickets() > 0, "NO_TICKETS");
                    require(
                            daily < campaign.daily()
                                    && monthly < campaign.monthly()
                                    && quota.used() < campaign.lifetime(),
                            "LIMIT_REACHED");
                    int changed = sql.update(
                            """
                            update account set tickets=tickets-1,used_total=used_total+1,day_key=?,used_day=?,
                            month_key=?,used_month=? where user_id=? and activity_id=? and tickets>0
                            """,
                            date,
                            daily + 1,
                            month,
                            monthly + 1,
                            user,
                            activity);
                    require(changed == 1, "NO_TICKETS");
                    Order order =
                            new Order(
                                    UUID.randomUUID().toString(),
                                    pool,
                                    campaign.pools().get(pool).draw(),
                                    quota.completed(),
                                    daily + 1,
                                    null);
                    orders.insert(order, user, activity, request, now.toEpochMilli());
                    return order;
                });
    }

    @Routed
    public long finish(String user, long activity, String request, Order order, Prize prize) {
        return tx.execute(
                s -> {
                    if (orders.complete(order.id(), prize.id()) == 0)
                        return orders.find(user, activity, request).result();
                    sql.update(
                            "update account set completed=completed+1 where user_id=? and"
                                + " activity_id=?",
                            user,
                            activity);
                    String id = "AWARD-" + order.id();
                    long value = prize.reward().resolve();
                    sql.update("""
                            insert into award_record
                            (event_id,order_id,user_id,activity_id,prize_id,title,award_type,award_value,status,created_at)
                            values(?,?,?,?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP)
                            """, id, order.id(), user, activity, prize.id(), prize.title(),
                            prize.reward().type().name(), value);
                    // Keep the original credits payload for existing readers. Other handlers use the snapshot.
                    int credits = prize.reward().type() == Reward.Type.CREDIT ? Math.toIntExact(value) : 0;
                    events.enqueue(new Event(id, user, activity, "AWARD", credits));
                    return prize.id();
                });
    }

    @Routed
    public List<HistoryEntry> recentAwards(String user) {
        return sql.query("""
                select * from award_record where user_id=?
                order by created_at desc, order_id desc limit 50
                """, (r, i) -> new HistoryEntry(r.getLong("activity_id"),
                r.getTimestamp("created_at").toLocalDateTime(), AwardDispatcher.readAward(r)), user);
    }

    @Routed
    public Award award(String user, long activity, String order) {
        Award result = dispatcher.find(user, activity, order);
        require(result != null, "AWARD_NOT_FOUND");
        return result;
    }
}
