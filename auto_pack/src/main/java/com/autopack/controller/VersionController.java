package com.autopack.controller;

import com.autopack.dto.VersionInfo;
import com.autopack.util.ReleaseVersion;
import org.springframework.web.bind.annotation.*;

/** Frontends may call this endpoint when a version field changes. */
@RestController
@RequestMapping("/api/version")
public class VersionController {
    @GetMapping("/parse")
    public VersionInfo parse(@RequestParam("version") String version) {
        return ReleaseVersion.parse(version);
    }
}
