package com.daka.serve.infrastructure.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

@Configuration
public class WebConfiguration implements WebMvcConfigurer {
    private final String[] allowedOrigins;

    public WebConfiguration(@Value("${daka.cors.allowed-origins:}") String origins) {
        this.allowedOrigins = Arrays.stream(origins.split(","))
            .map(String::trim)
            .filter(origin -> !origin.isBlank())
            .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
            .allowedOrigins(allowedOrigins)
            .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
            .allowedHeaders(
                "Authorization",
                "Content-Type",
                "Accept",
                "Mcp-Protocol-Version",
                "Mcp-Session-Id",
                "Last-Event-ID"
            )
            .maxAge(3600);
        registry.addMapping("/mcp")
            .allowedOrigins(allowedOrigins)
            .allowedMethods("POST", "OPTIONS")
            .allowedHeaders(
                "Authorization",
                "Content-Type",
                "Accept",
                "Mcp-Protocol-Version",
                "Mcp-Session-Id",
                "Last-Event-ID"
            )
            .maxAge(3600);
    }
}
