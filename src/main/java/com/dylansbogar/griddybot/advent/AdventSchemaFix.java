package com.dylansbogar.griddybot.advent;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

/**
 * One schema change that ddl-auto: update can't make by itself. advent_posts used to have a unique constraint on
 * post_date alone (one post a day). Now there are two or three posts a day, so the unique key is (post_date, slot),
 * which Hibernate adds, but Hibernate never drops the old constraint, and while it is there the 12pm post would be
 * refused. This drops it. Runs at startup, before AdventService can post; does nothing once it is gone, and nothing
 * on databases other than Postgres (the tests use H2, where the table is created fresh).
 */
@Slf4j
@Component
public class AdventSchemaFix {
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    public AdventSchemaFix(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @PostConstruct
    public void dropOldOnePostADayConstraint() {
        try {
            try (Connection connection = dataSource.getConnection()) {
                if (!connection.getMetaData().getDatabaseProductName().toLowerCase().contains("postgres")) return;
            }
            // Unique constraints on advent_posts whose only column is post_date.
            List<String> names = jdbc.queryForList("""
                    SELECT con.conname
                    FROM pg_constraint con
                    JOIN pg_class rel ON rel.oid = con.conrelid
                    JOIN pg_attribute att ON att.attrelid = rel.oid AND att.attnum = con.conkey[1]
                    WHERE rel.relname = 'advent_posts' AND con.contype = 'u'
                      AND array_length(con.conkey, 1) = 1 AND att.attname = 'post_date'
                    """, String.class);
            for (String name : names) {
                jdbc.execute("ALTER TABLE advent_posts DROP CONSTRAINT \"" + name.replace("\"", "\"\"") + "\"");
                log.info("Advent Calendar: dropped the old one-post-a-day constraint {} on advent_posts, so the 12pm "
                        + "post can be saved.", name);
            }
        } catch (Exception e) {
            log.error("Advent Calendar: couldn't drop the old unique constraint on advent_posts.post_date. Until it is "
                    + "dropped by hand, only one post a day can be saved and the 12pm post will fail.", e);
        }
    }
}
