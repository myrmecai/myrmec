// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.autoconfigure; import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock; import ai.myrmec.checkpoint.security.HostJwtVerifier;
import ai.myrmec.checkpoint.storage.CheckpointStorage; import ai.myrmec.checkpoint.storage.JdbcCheckpointStorage;
import ai.myrmec.checkpoint.web.AgentCheckpointController; import ai.myrmec.checkpoint.web.CheckpointExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper; import java.sql.Connection; import java.sql.ResultSet; import java.sql.Statement; import java.util.UUID;
import javax.sql.DataSource; import liquibase.integration.spring.SpringLiquibase; import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner; import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan; import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain; class CheckpointAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(                     DataSourceAutoConfiguration.class,
                    DataSourceTransactionManagerAutoConfiguration.class,                     TransactionAutoConfiguration.class,
                    JacksonAutoConfiguration.class,                     LiquibaseAutoConfiguration.class,
                    CheckpointAutoConfiguration.class))             .withPropertyValues(
                    "spring.datasource.generate-unique-name=true",
                    "spring.datasource.username=sa",
                    "spring.datasource.password=",                     "spring.datasource.driver-class-name=org.h2.Driver",
                    "spring.liquibase.enabled=false",                     "jwt.secret=0123456789abcdef0123456789abcdef",
                    "myrmec.auth.issuer=https://myrmec.ai/engine");
    @Test     void createsNoCheckpointBeansWithoutDataSource() {         new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(                         CheckpointAutoConfiguration.class))
                .run(context -> {                     assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(CheckpointStorage.class);
                    assertThat(context).doesNotHaveBean(AgentCheckpointController.class);
                    assertThat(context).doesNotHaveBean(HostJwtVerifier.class);                 });     }     @Test
    void usesOneDefaultDataSourceAndRegistersEveryBean() throws Exception {         runner.run(context -> {
            assertThat(context).hasNotFailed();             assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
            assertThat(context).hasSingleBean(ObjectMapper.class);             assertThat(context).hasSingleBean(CheckpointStorage.class);
            assertThat(context.getBean(CheckpointStorage.class))                     .isInstanceOf(JdbcCheckpointStorage.class);
            assertThat(context).hasSingleBean(AgentCheckpointController.class);
            assertThat(context).hasSingleBean(CheckpointExceptionHandler.class);
            assertThat(context).hasSingleBean(HostJwtVerifier.class);             assertThat(context).hasBean("checkpointLiquibase");
            assertThat(CheckpointAutoConfiguration.class                     .isAnnotationPresent(ComponentScan.class)).isFalse();
            DataSource dataSource = context.getBean(DataSource.class);
            try (Connection connection = dataSource.getConnection();                  Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(                          "SELECT COUNT(*) FROM agent_checkpoint_migrations")) {
                assertThat(rows.next()).isTrue();                 assertThat(rows.getInt(1)).isEqualTo(1);
            }         });     }     @Test
    void moduleLiquibaseHasIsolatedChangeLogAndLockTables() {         runner.run(context -> {
            SpringLiquibase liquibase = context.getBean(                     "checkpointLiquibase", SpringLiquibase.class);
            assertThat(liquibase.getChangeLog())                     .isEqualTo("classpath:db/changelog/agent-checkpoints.xml");
            assertThat(liquibase.getDatabaseChangeLogTable())                     .isEqualTo("agent_checkpoint_changelog");
            assertThat(liquibase.getDatabaseChangeLogLockTable())                     .isEqualTo("agent_checkpoint_changelog_lock");
        });     }     @Test     void userBeanOverridesWin() {         CheckpointStorage customStorage = mock(CheckpointStorage.class);
        HostJwtVerifier customVerifier = mock(HostJwtVerifier.class);         runner.withBean(CheckpointStorage.class, () -> customStorage)
                .withBean(HostJwtVerifier.class, () -> customVerifier)
                .run(context -> {                     assertThat(context).hasNotFailed();
                    assertThat(context.getBean(CheckpointStorage.class))                             .isSameAs(customStorage);
                    assertThat(context.getBean(HostJwtVerifier.class))                             .isSameAs(customVerifier);
                    assertThat(context).hasSingleBean(AgentCheckpointController.class);                 });     }     @Test
    void standaloneFallbackSecurityChainIsCreatedWhenHostHasNoChain() {         runner.withUserConfiguration(StandaloneWebSecurity.class)
                .run(context -> {                     assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("checkpointSecurityFilterChain");
                    assertThat(context.getBeanNamesForType(SecurityFilterChain.class))
                            .containsExactly("checkpointSecurityFilterChain");                 });     }     @Test
    void embeddedHostSecurityChainMakesFallbackBackOff() {         runner.withUserConfiguration(HostWebSecurity.class)
                .run(context -> {                     assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("hostSecurityFilterChain");
                    assertThat(context).doesNotHaveBean("checkpointSecurityFilterChain");                 });     }
    @Configuration(proxyBeanMethods = false)     static class UserBeans {         private final CheckpointStorage storage;
        private final HostJwtVerifier verifier;         UserBeans(CheckpointStorage storage, HostJwtVerifier verifier) {
            this.storage = storage;             this.verifier = verifier;         }         @Bean
        CheckpointStorage checkpointStorage() {             return storage;         }         @Bean
        HostJwtVerifier hostJwtVerifier() {             return verifier;         }     }     @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity     static class StandaloneWebSecurity {     }     @Configuration(proxyBeanMethods = false)     @EnableWebSecurity
    static class HostWebSecurity {         @Bean         SecurityFilterChain hostSecurityFilterChain() {
            return mock(SecurityFilterChain.class);         }     } }
