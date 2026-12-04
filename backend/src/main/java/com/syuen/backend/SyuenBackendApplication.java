package com.syuen.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class SyuenBackendApplication {
    public static void main(String[] args) {
        SpringApplication.run(SyuenBackendApplication.class, args);
    }
}
