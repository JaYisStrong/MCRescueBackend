package com.group3.mcrescue.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class McRescueBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(McRescueBackendApplication.class, args);
    }
}
