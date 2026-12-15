package com.shopmanagement.gstservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI gstOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("SugamFlow GST Service API")
                        .description("Enterprise GST calculation, validation, and compliance snapshots. "
                                + "GSTR-1/3B endpoints return incomplete prep packs (filingReady=false) — "
                                + "not GSTN-validated returns and not portal auto-submit. "
                                + "RCM liability is unused. Purchase/GRN posts feed books ITC only.")
                        .version("2.1"))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));
    }
}
