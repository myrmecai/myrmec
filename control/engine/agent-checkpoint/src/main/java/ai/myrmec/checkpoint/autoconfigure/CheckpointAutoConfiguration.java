// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.autoconfigure; import ai.myrmec.checkpoint.security.HostJwtVerifier;
import ai.myrmec.checkpoint.service.CheckpointService; import ai.myrmec.checkpoint.storage.CheckpointModuleLiquibase;
import ai.myrmec.checkpoint.storage.CheckpointStorage; import ai.myrmec.checkpoint.storage.JdbcCheckpointStorage;
import ai.myrmec.checkpoint.validation.CheckpointRequestValidator; import ai.myrmec.checkpoint.web.AgentCheckpointController;
import ai.myrmec.checkpoint.web.CheckpointExceptionHandler; import com.fasterxml.jackson.databind.ObjectMapper; import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase; import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter; import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration; import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration; import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered; import org.springframework.core.annotation.Order; import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient; import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy; import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement; @AutoConfiguration(after = {
        DataSourceAutoConfiguration.class,         LiquibaseAutoConfiguration.class,         TransactionAutoConfiguration.class,
        JacksonAutoConfiguration.class,         SecurityAutoConfiguration.class})
@ConditionalOnClass({JdbcClient.class, DataSource.class, SpringLiquibase.class}) @ConditionalOnBean(DataSource.class)
@EnableTransactionManagement @Import(CheckpointAutoConfiguration.CheckpointWebSecurityConfiguration.class)
public class CheckpointAutoConfiguration {     @Bean     @ConditionalOnMissingBean(ObjectMapper.class)
    public ObjectMapper checkpointObjectMapper() {         return new ObjectMapper();     }
    @Bean     @ConditionalOnMissingBean(CheckpointRequestValidator.class)     @ConditionalOnBean(ObjectMapper.class)
    public CheckpointRequestValidator checkpointRequestValidator(             ObjectMapper objectMapper) {
        return new CheckpointRequestValidator(objectMapper);     }     @Bean     @ConditionalOnMissingBean(CheckpointStorage.class)
    @ConditionalOnBean({DataSource.class, ObjectMapper.class})     public CheckpointStorage checkpointStorage(
            DataSource dataSource,             ObjectMapper objectMapper) {
        return new JdbcCheckpointStorage(dataSource, objectMapper);     }     @Bean     @ConditionalOnMissingBean(HostJwtVerifier.class)
    public HostJwtVerifier hostJwtVerifier(Environment environment) {         return new HostJwtVerifier(environment);     }
    @Bean(name = "checkpointLiquibase")     @ConditionalOnMissingBean(name = "checkpointLiquibase")
    public SpringLiquibase checkpointLiquibase(DataSource dataSource) {
        return CheckpointModuleLiquibase.create(dataSource);     }     @Bean     @ConditionalOnMissingBean(CheckpointService.class)
    @ConditionalOnBean({             CheckpointStorage.class,             CheckpointRequestValidator.class,             ObjectMapper.class,
            PlatformTransactionManager.class})     public CheckpointService checkpointService(             CheckpointStorage storage,
            CheckpointRequestValidator validator,             ObjectMapper objectMapper) {
        return new CheckpointService(storage, validator, objectMapper);     }     @Bean
    @ConditionalOnMissingBean(AgentCheckpointController.class)
    @ConditionalOnBean({CheckpointService.class, HostJwtVerifier.class,             CheckpointRequestValidator.class})
    public AgentCheckpointController agentCheckpointController(             CheckpointService service,             HostJwtVerifier verifier,
            CheckpointRequestValidator validator) {         return new AgentCheckpointController(service, verifier, validator);     }
    @Bean     @ConditionalOnMissingBean(CheckpointExceptionHandler.class)
    public CheckpointExceptionHandler checkpointExceptionHandler() {         return new CheckpointExceptionHandler();     }
    @Configuration(proxyBeanMethods = false)     @EnableWebSecurity     @ConditionalOnClass(SecurityFilterChain.class)
    @ConditionalOnMissingBean(SecurityFilterChain.class)     public static class CheckpointWebSecurityConfiguration {         @Bean
        @Order(Ordered.HIGHEST_PRECEDENCE)         public SecurityFilterChain checkpointSecurityFilterChain(
                HttpSecurity http) throws Exception {             http                     .csrf(AbstractHttpConfigurer::disable)
                    .sessionManagement(session -> session
                            .sessionCreationPolicy(SessionCreationPolicy.STATELESS))                     .authorizeHttpRequests(auth -> auth
                            .requestMatchers(                                     "/api/v1/agent/checkpoints",
                                    "/api/v1/agent/checkpoints/**",
                                    "/api/v1/agent/checkpoint-writes")                             .permitAll()
                            .anyRequest().denyAll());             return http.build();         }     } }
