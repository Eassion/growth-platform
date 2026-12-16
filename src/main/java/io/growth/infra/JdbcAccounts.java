package io.growth.infra;

import static io.growth.domain.Failure.require;

import io.growth.application.*;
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
    private final AwardDispatcher dispatcher;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public JdbcAccounts(JdbcTemplate sql, TransactionTemplate tx, Orders orders, AwardDispatcher dispatcher) {
        this.dispatcher = dispatcher;
        this.sql = sql;
        this.tx = tx;
        this.orders = orders;
    }

    // Only check-in and exchange can open accounts.
    private Player openAndLock(String user, long activity) {
        sql.update(
                "insert into wallet values(?,0,false) on duplicate key update user_id=user_id",
                user);
        Player wallet = lockWallet(user);
        sql.update(
                "insert ignore into account values(?,?,0,0,0,CURRENT_DATE,0,'0000-00',0)",
                user,
                activity);
        return wallet;
    }

    @Routed
    public Balance balance(String user, long activity) {
        return sql.query(
                """
                select w.points,a.tickets,a.used_total,a.completed from wallet w left join account a
                on w.user_id=a.user_id and a.activity_id=? where w.user_id=?
                """,
                rs ->
                        rs.next()
                                ? new Balance(
                                        rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getInt(4))
                                : new Balance(0, 0, 0, 0),
                activity,
                user);
    }

    private String key(String user, long activity, String kind, String request) {
        String input = user + ":" + activity + ":" + kind + ":" + request;
        return kind + "-" + UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    private void enqueue(Event event) {
        sql.update(
                "insert into outbox values(?,?,?,?,?,false,0,0)",
                event.id(),
                event.user(),
                event.activity(),
                event.kind(),
                event.amount());
    }

    @Routed
    public String earn(String user, Campaign campaign, String request, boolean exchange) {
        long activity = campaign.id();
        String kind = exchange ? "QUOTA" : "REBATE";
        String id = key(user, activity, kind, exchange ? request : LocalDate.now(ZONE).toString());
        return tx.execute(
                s -> {
                    Player wallet = openAndLock(user, activity);
                    if (sql.queryForObject(
                                    "select count(*) from outbox where event_id=?",
                                    Integer.class,
                                    id)
                            > 0) return id;
                    require(!wallet.blocked(), "BLOCKED");
                    Instant now = Instant.now();
                    require(
                            !now.isBefore(campaign.opens()) && now.isBefore(campaign.closes()),
                            "CLOSED");
                    if (exchange) {
                        require(wallet.points() >= campaign.cost(), "INSUFFICIENT_POINTS");
                        sql.update(
                                "update wallet set points=points-? where user_id=?",
                                campaign.cost(),
                                user);
                        sql.update(
                                "insert into ledger values(?,?,?,'SPEND',?,0,CURRENT_TIMESTAMP)",
                                "SPEND-" + id,
                                user,
                                activity,
                                -campaign.cost());
                    }
                    enqueue(
                            new Event(
                                    id,
                                    user,
                                    activity,
                                    kind,
                                    exchange ? campaign.tickets() : campaign.rebate()));
                    return id;
                });
    }

    private Player lockWallet(String user) {
        return sql.query(
                "select blocked,points from wallet where user_id=? for update",
                r -> r.next() ? new Player(r.getBoolean(1), r.getLong(2), 0)
                        : new Player(false, 0, 0),
                user);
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
                    Player wallet = lockWallet(user);
                    Order old = orders.find(user, activity, request);
                    if (old != null) return old;
                    long pool = campaign.select(wallet, now);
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
                    enqueue(new Event(id, user, activity, "AWARD", credits));
                    return prize.id();
                });
    }

    @Routed
    public Award award(String user, long activity, String order) {
        Award result = dispatcher.find(user, activity, order);
        require(result != null, "AWARD_NOT_FOUND");
        return result;
    }

    @Routed
    public void consume(String user, Event event) {
        tx.executeWithoutResult(
                s -> {
                    // Lock the event, not every account belonging to the same user.
                    Event saved =
                            sql.queryForObject(
                                    "select * from outbox where event_id=? for update",
                                    Event::read,
                                    event.id());
                    require(event.equals(saved) && event.user().equals(user), "INVALID_EVENT");
                    // Includes credit receipts created before award_record was introduced.
                    if (sql.queryForObject("select count(*) from ledger where event_id=?",
                            Integer.class, event.id()) > 0) return;
                    if (event.kind().equals("AWARD")) {
                        dispatcher.dispatch(event);
                    } else {
                        switch (event.kind()) {
                            case "REBATE" -> dispatcher.asset(event, event.amount(), 0);
                            case "QUOTA" -> dispatcher.asset(event, 0, event.amount());
                            default -> throw new Failure("UNKNOWN_EVENT");
                        }
                    }
                    sql.update("update outbox set sent=true,retry_at=? where event_id=?",
                            Long.MAX_VALUE, event.id());
                });
    }
}
