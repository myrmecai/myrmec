// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import static org.assertj.core.api.Assertions.assertThat; import java.sql.Connection;
import java.sql.ResultSet; import java.sql.Statement; import java.util.LinkedHashSet; import java.util.Set; import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase; import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType; class CheckpointModuleLiquibaseTest {     @Test
    void createsThreeTablesAndOneMigrationRowTwice() throws Exception {         EmbeddedDatabase database = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)                 .generateUniqueName(true)
                .setName("checkpoint-liquibase;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")                 .build();
        try {             DataSource dataSource = database;
            SpringLiquibase first = CheckpointModuleLiquibase.create(dataSource);
            assertThat(first.getChangeLog()).isEqualTo("classpath:db/changelog/agent-checkpoints.xml");
            assertThat(first.getDatabaseChangeLogTable()).isEqualTo("agent_checkpoint_changelog");
            assertThat(first.getDatabaseChangeLogLockTable()).isEqualTo("agent_checkpoint_changelog_lock");
            first.afterPropertiesSet();
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                Set<String> tables = new LinkedHashSet<>();                 try (ResultSet rows = statement.executeQuery(
                        "SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC'")) {
                    while (rows.next()) {                         String name = rows.getString(1).toLowerCase();
                        if (name.startsWith("agent_checkpoint")) tables.add(name);                     }                 }
                assertThat(tables).containsExactlyInAnyOrder(                         "agent_checkpoints",
                        "agent_checkpoint_writes",                         "agent_checkpoint_migrations",
                        "agent_checkpoint_changelog",                         "agent_checkpoint_changelog_lock");
                try (ResultSet rows = statement.executeQuery(
                        "SELECT module_key, schema_version FROM agent_checkpoint_migrations")) {
                    assertThat(rows.next()).isTrue();                     assertThat(rows.getString(1)).isEqualTo("ai.myrmec.checkpoint");
                    assertThat(rows.getInt(2)).isEqualTo(1);                     assertThat(rows.next()).isFalse();                 }
            }             SpringLiquibase second = CheckpointModuleLiquibase.create(dataSource);             second.afterPropertiesSet();
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(                          "SELECT COUNT(*) FROM agent_checkpoint_migrations")) {
                assertThat(rows.next()).isTrue();                 assertThat(rows.getInt(1)).isEqualTo(1);             }         } finally {
            database.shutdown();         }     } }
