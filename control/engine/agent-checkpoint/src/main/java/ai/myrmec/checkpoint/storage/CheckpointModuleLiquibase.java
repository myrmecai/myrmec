// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.storage; import javax.sql.DataSource; import liquibase.integration.spring.SpringLiquibase;
public final class CheckpointModuleLiquibase {     public static final String CHANGE_LOG = "classpath:db/changelog/agent-checkpoints.xml";
    public static final String CHANGE_LOG_TABLE = "agent_checkpoint_changelog";
    public static final String CHANGE_LOG_LOCK_TABLE = "agent_checkpoint_changelog_lock";     private CheckpointModuleLiquibase() {     }
    public static SpringLiquibase create(DataSource dataSource) {         SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);         liquibase.setChangeLog(CHANGE_LOG);
        liquibase.setDatabaseChangeLogTable(CHANGE_LOG_TABLE);         liquibase.setDatabaseChangeLogLockTable(CHANGE_LOG_LOCK_TABLE);
        liquibase.setShouldRun(true);         return liquibase;     } }
