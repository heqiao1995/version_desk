package com.autopack.controller;

import com.autopack.dto.VersionInfo;
import com.autopack.service.SystemSettings;
import com.autopack.util.ReleaseVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Frontends may call this endpoint when a version field changes. */
@RestController
@RequestMapping("/api/version")
@RequiredArgsConstructor
public class VersionController {
    private final SystemSettings settings;
    @GetMapping("/parse")
    public VersionInfo parse(@RequestParam("version") String version) {
        return settings.describe(ReleaseVersion.parse(version));
    }
}
