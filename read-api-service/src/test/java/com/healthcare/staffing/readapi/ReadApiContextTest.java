package com.healthcare.staffing.readapi;

import com.healthcare.staffing.readapi.service.ReadProjectionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=6379"
})
class ReadApiContextTest {

    @Autowired
    private LettuceConnectionFactory redisConnectionFactory;

    @Autowired
    private ReadProjectionService readProjectionService;

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void loadsSpringBoot4ContextAndWiresJackson3AndRedisBeans() {
        assertNotNull(redisConnectionFactory);
        assertEquals("localhost", redisConnectionFactory.getHostName());
        assertEquals(6379, redisConnectionFactory.getPort());
        assertNotNull(readProjectionService);
        assertNotNull(redisTemplate);
        assertNotNull(objectMapper);
    }
}
