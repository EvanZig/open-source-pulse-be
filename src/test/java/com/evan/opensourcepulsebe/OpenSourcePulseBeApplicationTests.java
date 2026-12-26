package com.evan.opensourcepulsebe;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "app.scheduling.enabled=false")
class OpenSourcePulseBeApplicationTests {

    @Test
    void contextLoads() {
    }

}
