package me.mdabo.breakit;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@OpenAPIDefinition(info = @Info(title = "Break It", version = "1",
        description = "Place an order, break the systems behind it, and watch it still finish."))
@ConfigurationPropertiesScan
public class BreakItApplication {

    public static void main(String[] args) {
        SpringApplication.run(BreakItApplication.class, args);
    }
}
