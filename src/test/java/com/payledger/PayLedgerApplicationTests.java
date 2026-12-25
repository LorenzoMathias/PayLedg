package com.payledger;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class PayLedgerApplicationTests extends AbstractIntegrationTest {

    @Test
    void contextLoadsAndSchemaValidates() {
        // Verifies Spring context starts, Flyway applies V1__init_schema.sql,
        // and Hibernate ddl-auto=validate confirms all JPA entity mappings match PostgreSQL 16.
    }
}
