package com.gemform.qing.web;

import java.time.OffsetDateTime;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HelloController {

    private static final Logger log = LoggerFactory.getLogger(HelloController.class);

    private final JdbcTemplate jdbcTemplate;
    private final String gitCommit;

    public HelloController(
            JdbcTemplate jdbcTemplate, @Value("${qing.git.commit:unknown}") String gitCommit) {
        this.jdbcTemplate = jdbcTemplate;
        this.gitCommit = gitCommit;
    }

    @GetMapping("/hello")
    public Map<String, Object> hello() {
        try {
            String version =
                    jdbcTemplate.queryForObject(
                            "select current_setting('server_version')", String.class);
            return Map.of(
                    "message",
                    "Hello from Qing",
                    "database",
                    "PostgreSQL " + version,
                    "timestamp",
                    OffsetDateTime.now().toString(),
                    "gitCommit",
                    gitCommit);
        } catch (DataAccessException e) {
            log.warn(
                    "Database unavailable, degrading /api/hello response: {} - {}",
                    e.getClass().getName(),
                    e.getMessage());
            return Map.of(
                    "message",
                    "Hello from Qing",
                    "database",
                    "unavailable",
                    "timestamp",
                    OffsetDateTime.now().toString(),
                    "gitCommit",
                    gitCommit);
        }
    }
}
