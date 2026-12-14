package com.cma;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class CmaApplication {

    public static void main(String[] args) {
        SpringApplication.run(CmaApplication.class, args);
    }
}
