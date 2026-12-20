// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.app; import static org.assertj.core.api.Assertions.assertThat;
import ai.myrmec.checkpoint.autoconfigure.CheckpointAutoConfiguration; import ai.myrmec.checkpoint.web.AgentCheckpointController;
import liquibase.integration.spring.SpringLiquibase; import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest; import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ApplicationContext; @SpringBootTest(         classes = CheckpointApplication.class,
        webEnvironment = WebEnvironment.MOCK,         properties = {                 "spring.datasource.url=jdbc:h2:mem:checkpoint-app;"
                        + "MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",                 "spring.datasource.username=sa",
                "spring.datasource.password=",                 "spring.datasource.driver-class-name=org.h2.Driver",
                "jwt.secret=0123456789abcdef0123456789abcdef",
                "myrmec.auth.issuer=https://myrmec.ai/engine",
                "spring.autoconfigure.exclude=org.springframework.boot"
                        + ".autoconfigure.security.servlet.SecurityAutoConfiguration"         }) class CheckpointApplicationTest {
    private final ApplicationContext context;     CheckpointApplicationTest(ApplicationContext context) {         this.context = context;
    }     @Test     void startsCheckpointApplicationWithImportedAutoConfiguration() {         assertThat(org.springframework.boot.context.annotation.ImportCandidates
                .load(org.springframework.boot.autoconfigure.AutoConfiguration.class,
                        getClass().getClassLoader()).getCandidates())
                .contains(CheckpointAutoConfiguration.class.getName());
        assertThat(context.getBean(AgentCheckpointController.class)).isNotNull();
        assertThat(context.getBean(ai.myrmec.checkpoint.service.CheckpointService.class)).isNotNull();
        assertThat(context.getBean(ai.myrmec.checkpoint.security.HostJwtVerifier.class)).isNotNull();         assertThat(context.getBean("checkpointLiquibase"))
                .isInstanceOf(SpringLiquibase.class);         assertThat(context.getEnvironment().getProperty(
                "spring.liquibase.enabled")).isEqualTo("false");         assertThat(context.getEnvironment().getProperty(
                "server.port", Integer.class)).isEqualTo(9091);     } }
