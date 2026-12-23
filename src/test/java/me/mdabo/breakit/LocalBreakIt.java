package me.mdabo.breakit;

import org.springframework.boot.SpringApplication;

/** Runs the app with a throwaway database: ./mvnw spring-boot:test-run */
public class LocalBreakIt {

    public static void main(String[] args) {
        SpringApplication.from(BreakItApplication::main).with(TestDatabase.class).run(args);
    }
}
