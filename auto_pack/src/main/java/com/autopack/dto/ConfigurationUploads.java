package com.autopack.dto;

import lombok.Value;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

/** Explicit multipart slot names associate uploads with their level, component and node. */
@Value
public class ConfigurationUploads {
    String version;
    Map<String, MultipartFile> files;
    MultipartFile customization;
    boolean validateNames;
    public static ConfigurationUploads empty() { return new ConfigurationUploads(null,Collections.emptyMap(),null,false); }
}
