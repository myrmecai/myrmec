// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

class CheckpointModuleLiquibaseTest {

	@Test
	void freshV2ChangelogUsesNewIdsAndNoOwnerHostIdAndIsIdempotent() throws Exception {
		String changelog = new String(new ClassPathResource(
				"db/changelog/agent-checkpoints.xml").getInputStream().readAllBytes(),
				StandardCharsets.UTF_8);
		assertThat(changelog).contains("20261220-v2-01", "20261220-v2-02",
				"20261220-v2-03", "20261220-v2-04");
		assertThat(changelog).doesNotContain("owner_host_id");
		assertThat(changelog).doesNotContain("20261220-01-agent-checkpoints",
				"20261220-02-agent-checkpoint-writes",
				"20261220-03-agent-checkpoint-migrations",
				"20261220-04-agent-checkpoint-schema-version");

		EmbeddedDatabase database = new EmbeddedDatabaseBuilder()
				.setType(EmbeddedDatabaseType.H2)
				.generateUniqueName(true)
				.setName("checkpoint-liquibase;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
				.build();
		try {
			DataSource dataSource = database;
			SpringLiquibase first = CheckpointModuleLiquibase.create(dataSource);
			assertThat(first.getChangeLog()).isEqualTo("classpath:db/changelog/agent-checkpoints.xml");
			assertThat(first.getDatabaseChangeLogTable()).isEqualTo("agent_checkpoint_changelog");
			assertThat(first.getDatabaseChangeLogLockTable())
					.isEqualTo("agent_checkpoint_changelog_lock");
			first.afterPropertiesSet();
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement()) {
				Set<String> tables = new LinkedHashSet<>();
				try (ResultSet rows = statement.executeQuery(
						"SELECT table_name FROM information_schema.tables "
								+ "WHERE LOWER(table_schema) = 'public'")) {
					while (rows.next()) {
						String name = rows.getString(1).toLowerCase();
						if (name.startsWith("agent_checkpoint")) {
							tables.add(name);
						}
					}
				}
				assertThat(tables).containsExactlyInAnyOrder(
						"agent_checkpoints",
						"agent_checkpoint_writes",
						"agent_checkpoint_migrations",
						"agent_checkpoint_changelog",
						"agent_checkpoint_changelog_lock");
				try (ResultSet columns = statement.executeQuery(
						"SELECT column_name FROM information_schema.columns "
								+ "WHERE LOWER(table_schema) = 'public' AND LOWER(column_name) = 'owner_host_id'")) {
					assertThat(columns.next()).isFalse();
				}
				try (ResultSet columns = statement.executeQuery(
						"SELECT column_name FROM information_schema.columns "
								+ "WHERE LOWER(table_schema) = 'public' "
								+ "AND LOWER(table_name) = 'agent_checkpoints' "
								+ "AND LOWER(column_name) IN ('parent_checkpoint_id', 'step', 'source')")) {
					Set<String> names = new LinkedHashSet<>();
					while (columns.next()) {
						names.add(columns.getString(1).toLowerCase());
					}
					assertThat(names).containsExactlyInAnyOrder(
							"parent_checkpoint_id", "step", "source");
				}
				try (ResultSet rows = statement.executeQuery(
						"SELECT module_key, schema_version FROM agent_checkpoint_migrations")) {
					assertThat(rows.next()).isTrue();
					assertThat(rows.getString(1)).isEqualTo("ai.myrmec.checkpoint");
					assertThat(rows.getInt(2)).isEqualTo(2);
					assertThat(rows.next()).isFalse();
				}
			}
			SpringLiquibase second = CheckpointModuleLiquibase.create(dataSource);
			second.afterPropertiesSet();
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement();
					ResultSet rows = statement.executeQuery(
							"SELECT COUNT(*) FROM agent_checkpoint_migrations")) {
				assertThat(rows.next()).isTrue();
				assertThat(rows.getInt(1)).isEqualTo(1);
			}
		} finally {
			database.shutdown();
		}
	}

	@Test
	void newV2ChangesetsReplaceAlreadyRanV1Tables() throws Exception {
		EmbeddedDatabase database = new EmbeddedDatabaseBuilder()
				.setType(EmbeddedDatabaseType.H2)
				.generateUniqueName(true)
				.setName("checkpoint-v1-upgrade;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
				.build();
		try {
			DataSource dataSource = database;
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("CREATE TABLE agent_checkpoints (owner_host_id UUID NOT NULL, "
						+ "thread_id VARCHAR(255) NOT NULL, PRIMARY KEY (owner_host_id, thread_id))");
				statement.execute("CREATE TABLE agent_checkpoint_writes (owner_host_id UUID NOT NULL, "
						+ "thread_id VARCHAR(255) NOT NULL, PRIMARY KEY (owner_host_id, thread_id))");
				statement.execute("CREATE TABLE agent_checkpoint_migrations (module_key VARCHAR(255) NOT NULL, "
						+ "schema_version INT NOT NULL, installed_at TIMESTAMP WITH TIME ZONE NOT NULL, "
						+ "PRIMARY KEY (module_key, schema_version))");
				statement.execute("INSERT INTO agent_checkpoint_migrations "
						+ "(module_key, schema_version, installed_at) VALUES "
						+ "('ai.myrmec.checkpoint', 1, CURRENT_TIMESTAMP)");
				statement.execute("CREATE TABLE " + CheckpointModuleLiquibase.CHANGE_LOG_TABLE
						+ " (id VARCHAR(255) NOT NULL, author VARCHAR(255) NOT NULL, "
						+ "filename VARCHAR(255) NOT NULL, dateexecuted TIMESTAMP NOT NULL, "
						+ "orderexecuted INT NOT NULL, exectype VARCHAR(10) NOT NULL, "
						+ "md5sum VARCHAR(35), description VARCHAR(255), comments VARCHAR(255), "
						+ "tag VARCHAR(255), liquibase VARCHAR(20), contexts VARCHAR(255), "
						+ "labels VARCHAR(255), deployment_id VARCHAR(10))");
				for (int i = 1; i <= 4; i += 1) {
					statement.execute("INSERT INTO " + CheckpointModuleLiquibase.CHANGE_LOG_TABLE
							+ " (id, author, filename, dateexecuted, orderexecuted, exectype) "
							+ "VALUES ('20261220-0" + i + "', 'myrmec', "
							+ "'db/changelog/agent-checkpoints.xml', CURRENT_TIMESTAMP, "
							+ i + ", 'EXECUTED')");
				}
			}
			CheckpointModuleLiquibase.create(dataSource).afterPropertiesSet();
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement();
					ResultSet columns = statement.executeQuery(
							"SELECT LOWER(column_name) FROM information_schema.columns "
									+ "WHERE LOWER(table_name) = 'agent_checkpoints'")) {
				boolean hasOwner = false;
				boolean hasCheckpointBlob = false;
				while (columns.next()) {
					String name = columns.getString(1);
					hasOwner |= name.equals("owner_host_id");
					hasCheckpointBlob |= name.equals("checkpoint_blob");
				}
				assertThat(hasOwner).isFalse();
				assertThat(hasCheckpointBlob).isTrue();
			}
		} finally {
			database.shutdown();
		}
	}
}