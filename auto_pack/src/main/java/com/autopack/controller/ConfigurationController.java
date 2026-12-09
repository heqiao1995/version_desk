package com.autopack.controller;

import com.autopack.service.ConfigurationCatalogService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/configuration")
@RequiredArgsConstructor
public class ConfigurationController {
    private final ConfigurationCatalogService catalog;
    @GetMapping("/catalog")
    public JsonNode catalog(@RequestParam("version") String version) { return catalog.forVersion(version); }
}
