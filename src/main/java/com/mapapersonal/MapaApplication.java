package com.mapapersonal;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class MapaApplication {
    public static void main(String[] args) {
        if (com.mapapersonal.storage.OperatorCommands.handles(args)) System.exit(com.mapapersonal.storage.OperatorCommands.run(args));
        SpringApplication.run(MapaApplication.class, args);
    }
}
