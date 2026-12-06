package com.ecommerce.orderservice;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Upgrading a database that Hibernate created before Flyway was introduced: it has the tables
 * (and data) but no Flyway history. With the application's own configuration, Flyway must record
 * it as version 1 without running V1, apply the later migrations, keep the data, and Hibernate's
 * validation must accept the result.
 */
@SpringBootTest(classes = {OrderServiceApplication.class, FlywayBaselineTest.KafkaOnly.class})
class FlywayBaselineTest {

    private static final MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.4"));

    static {
        mysql.start();
        var dataSource = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/hibernate-era-schema.sql"));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        new JdbcTemplate(dataSource).update("""
                insert into t_orders (order_number, user_id, status, order_date, total_amount)
                values ('before-flyway', '42', 'CONFIRMED', now(), 9.99)""");
    }

    /** Kafka from Testcontainers; the datasource is the pre-populated MySQL above. */
    @TestConfiguration(proxyBeanMethods = false)
    static class KafkaOnly {
        @Bean
        @ServiceConnection
        KafkaContainer kafkaContainer() {
            return new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.2"));
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @AfterAll
    static void stop() {
        mysql.stop();
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void existingSchemaIsBaselinedAtVersion1AndLaterMigrationsAreApplied() {
        List<Map<String, Object>> history = jdbc.queryForList(
                "select version, type, success from flyway_schema_history order by installed_rank");
        assertThat(history).extracting(row -> row.get("version"), row -> row.get("type"), row -> row.get("success"))
                .containsExactly(
                        tuple("1", "BASELINE", true),
                        tuple("2", "SQL", true),
                        tuple("3", "SQL", true),
                        tuple("4", "SQL", true),
                        tuple("5", "SQL", true));
    }

    @Test
    void laterMigrationReachedTheExistingSchema() {
        Integer indexColumns = jdbc.queryForObject("""
                select count(*) from information_schema.statistics
                where table_schema = database() and table_name = 't_orders' and index_name = 'idx_orders_user_date'""",
                Integer.class);
        assertThat(indexColumns).isEqualTo(2);
    }

    @Test
    void existingDataIsKept() {
        assertThat(jdbc.queryForObject("select user_id from t_orders where order_number = 'before-flyway'", String.class))
                .isEqualTo("42");
    }

    @Test
    void ordersFromBeforeTheEmailColumnHaveNoAddress() {
        assertThat(jdbc.queryForObject("select user_email from t_orders where order_number = 'before-flyway'", String.class))
                .isNull();
    }
}
