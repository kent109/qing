package com.gemform.qing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class QingApplication {

    public static void main(String[] args) {
        SpringApplication.run(QingApplication.class, args);
    }
}
