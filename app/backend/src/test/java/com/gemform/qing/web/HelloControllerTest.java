package com.gemform.qing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 单元测试：{@link HelloController} 的 /api/hello 返回体契约。
 *
 * <p>不连接真实 PostgreSQL，JdbcTemplate 由 Mockito 提供替身。
 */
class HelloControllerTest {

    private static final String GIT_COMMIT = "abc1234";

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

    @Test
    void helloReturnsGitCommitAndDatabaseVersionWhenDatabaseIsUp() {
        when(jdbcTemplate.queryForObject("select current_setting('server_version')", String.class))
                .thenReturn("17.2");

        Map<String, Object> body = new HelloController(jdbcTemplate, GIT_COMMIT).hello();

        assertThat(body)
                .containsEntry("message", "Hello from Qing")
                .containsEntry("database", "PostgreSQL 17.2")
                .containsEntry("gitCommit", GIT_COMMIT)
                .containsKey("timestamp");
        assertThat(body.get("timestamp")).isInstanceOf(String.class);
        assertThat((String) body.get("timestamp")).isNotBlank();
    }

    @Test
    void helloKeepsGitCommitAndDegradesDatabaseWhenDatabaseIsDown() {
        when(jdbcTemplate.queryForObject("select current_setting('server_version')", String.class))
                .thenThrow(
                        new DataAccessException("connection refused") {
                            private static final long serialVersionUID = 1L;
                        });

        Map<String, Object> body = new HelloController(jdbcTemplate, GIT_COMMIT).hello();

        assertThat(body)
                .containsEntry("message", "Hello from Qing")
                .containsEntry("database", "unavailable")
                .containsEntry("gitCommit", GIT_COMMIT)
                .containsKey("timestamp");
    }

    @Test
    void helloExposesExactlyTheDocumentedKeys() {
        when(jdbcTemplate.queryForObject("select current_setting('server_version')", String.class))
                .thenReturn("17.2");

        Map<String, Object> body = new HelloController(jdbcTemplate, GIT_COMMIT).hello();

        assertThat(body.keySet())
                .containsExactlyInAnyOrder("message", "database", "timestamp", "gitCommit");
    }
}
