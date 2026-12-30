package io.growth.infrastructure.datasource;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.sql.DataSource;

final class SchemaInitializer {
    private SchemaInitializer() {}

    static void initialize(DataSource source, JdbcTemplate sql, int db, boolean demo) throws IOException {
        init(source, db == 0 ? "db/schema/catalog.sql" : "db/schema/user.sql");
        if (db == 0) {
            if (demo && sql.queryForObject("select count(*) from behavior_reward", Integer.class) == 0)
                init(source, "db/demo/behavior-demo.sql");
            if (demo && sql.queryForObject("select count(*) from activity", Integer.class) == 0) {
                init(source, "db/demo/demo.sql");
                init(source, "db/demo/rewards-demo.sql");
            }
        } else {
            if (sql.queryForObject("""
                    select count(*) from information_schema.columns
                    where table_schema=database() and table_name='outbox' and column_name='sent'
                    """, Integer.class) > 0) {
                throw new IllegalStateException("Legacy outbox: migrate both user shards with scripts/upgrade-outbox.sql");
            }
            String ddl =
                    new ClassPathResource("db/schema/order.sql")
                            .getContentAsString(StandardCharsets.UTF_8);
            for (int t = 0; t < 4; t++)
                sql.execute(ddl.replace("_SUFFIX", new Shards.Route(db, t).suffix()));
        }
    }

    private static void init(DataSource source, String file) {
        ResourceDatabasePopulator scripts =
                new ResourceDatabasePopulator(new ClassPathResource(file));
        scripts.setSqlScriptEncoding("UTF-8");
        scripts.execute(source);
    }
}
