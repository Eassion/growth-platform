package io.growth.infrastructure.datasource;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.util.*;
import javax.sql.DataSource;

@Configuration
public class Shards {
    public record Route(int db, int table) {
        public String suffix() {
            return "_00" + table;
        }
    }

    private static final ThreadLocal<Route> CURRENT = new ThreadLocal<>();

    public static Route locate(String user) {
        int h = user.hashCode();
        int slot = (h ^ (h >>> 16)) & 7;
        return new Route(1 + (slot >>> 2), slot & 3);
    }

    private final Map<Object, Object> sources = new HashMap<>();

    public Shards(
            @Value("${growth.jdbc}") String url,
            @Value("${growth.username}") String username,
            @Value("${growth.password}") String password,
            @Value("${growth.demo}") boolean demo)
            throws Exception {
        if (!url.contains("{db}")) throw new IllegalArgumentException("missing {db}");
        for (int db = 0; db <= 2; db++) {
            HikariDataSource source = new HikariDataSource();
            source.setJdbcUrl(url.replace("{db}", Integer.toString(db)));
            source.setUsername(username);
            source.setPassword(password);
            source.setMaximumPoolSize(12);
            source.setMinimumIdle(1);
            sources.put(db, source);
            JdbcTemplate sql = sql(db);
            SchemaInitializer.initialize(source, sql, db, demo);
        }
    }

    public JdbcTemplate sql(int db) {
        return new JdbcTemplate((DataSource) sources.get(db));
    }

    @PreDestroy
    void close() {
        sources.values().forEach(s -> ((HikariDataSource) s).close());
    }

    @Bean
    DataSource dataSource() {
        var router =
                new AbstractRoutingDataSource() {
                    @Override
                    protected Object determineCurrentLookupKey() {
                        Route route = CURRENT.get();
                        return route == null ? 0 : route.db();
                    }
                };
        router.setTargetDataSources(sources);
        router.setLenientFallback(false);
        return router;
    }

    @Aspect
    @Component
    public static class RoutingAspect {
        @Around("@annotation(io.growth.infrastructure.datasource.Routed)")
        public Object route(ProceedingJoinPoint join) throws Throwable {
            Route next = locate((String) join.getArgs()[0]);
            Route old = CURRENT.get();
            if (!next.equals(old) && TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("cannot switch shard inside transaction");
            CURRENT.set(next);
            try {
                return join.proceed();
            } finally {
                if (old == null) CURRENT.remove();
                else CURRENT.set(old);
            }
        }
    }

    @Intercepts(
            @Signature(
                    type = StatementHandler.class,
                    method = "prepare",
                    args = {Connection.class, Integer.class}))
    @Component
    public static class TablePlugin implements Interceptor {
        public Object intercept(Invocation call) throws Throwable {
            var bound = ((StatementHandler) call.getTarget()).getBoundSql();
            if (bound.getSql().contains("draw_order_SUFFIX")) {
                Route route = Objects.requireNonNull(CURRENT.get(), "route required");
                SystemMetaObject.forObject(bound)
                        .setValue(
                                "sql",
                                bound.getSql()
                                        .replace(
                                                "draw_order_SUFFIX",
                                                "draw_order" + route.suffix()));
            }
            return call.proceed();
        }
    }
}
