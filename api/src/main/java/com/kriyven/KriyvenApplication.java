package com.kriyven;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class KriyvenApplication {

    public static void main(String[] args) {
        SpringApplication.run(KriyvenApplication.class, args);
    }
}
