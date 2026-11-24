package com.examplatform;

import java.time.ZoneOffset;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ExamPlatformApplication {

    public static void main(String[] args) {
        // All times are UTC end to end (ARCHITECTURE §5.1); the JDBC driver sends the JVM zone as the session zone.
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC));
        SpringApplication.run(ExamPlatformApplication.class, args);
    }
}
