package io.growth.integration;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.lang.annotation.*;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        properties = {
            "growth.poll=3600000",
            "growth.outbox.immediate=false",
            "growth.jdbc=jdbc:h2:mem:test_{db};MODE=MySQL;DATABASE_TO_LOWER=TRUE"
        })
@AutoConfigureMockMvc
@interface LocalPlatformTest {}
