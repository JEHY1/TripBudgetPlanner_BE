package com.ssafy.planner.config;

import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * local 프로필에서만 테스트용 관광지·지역·관광지 유형을 넣는다.
 * attractions에 이미 데이터가 있으면 건너뛴다. Flyway migration이 아니라 운영/기본 DB 이력에는 남지 않는다.
 */
@Component
@Profile("local")
@ConditionalOnProperty(prefix = "ssafy.local-seed", name = "enabled", havingValue = "true")
public class LocalSeedDataLoader implements ApplicationRunner {
    static final String SCRIPT = "db/local-seed/local_attractions.sql";
    private static final Logger log = LoggerFactory.getLogger(LocalSeedDataLoader.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    LocalSeedDataLoader(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedIfEmpty();
    }

    /** 시드를 넣었으면 true, 이미 데이터가 있어 건너뛰었으면 false. */
    @Transactional
    public boolean seedIfEmpty() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attractions", Long.class);
        if (count != null && count > 0) {
            log.info("local seed skipped: attractions already has {} rows", count);
            return false;
        }
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(new ClassPathResource(SCRIPT));
        populator.setSqlScriptEncoding("UTF-8");
        populator.execute(dataSource);
        log.info("local seed applied from {}", SCRIPT);
        return true;
    }
}
