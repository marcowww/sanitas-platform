package com.healthcare.staffing.viewmaintenance;

import com.healthcare.staffing.viewmaintenance.eventhandler.BookingEventHandler;
import com.healthcare.staffing.viewmaintenance.eventhandler.CarerEventHandler;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=6379"
})
class ViewMaintenanceContextTest {

    @Autowired
    private LettuceConnectionFactory redisConnectionFactory;

    @Autowired
    private ViewProjectionService viewProjectionService;

    @Autowired
    private BookingEventHandler bookingEventHandler;

    @Autowired
    private CarerEventHandler carerEventHandler;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void loadsSpringBoot4ContextAndBindsKafkaAndRedisProperties() {
        assertNotNull(redisConnectionFactory);
        assertEquals("localhost", redisConnectionFactory.getHostName());
        assertEquals(6379, redisConnectionFactory.getPort());
        assertNotNull(viewProjectionService);
        assertNotNull(bookingEventHandler);
        assertNotNull(carerEventHandler);
        assertNotNull(objectMapper);
    }
}
