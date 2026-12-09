package com.autopack.dto;

import lombok.Data;
import java.util.List;

/** Replays a source deletion after a given number of supplemental uploads. */
@Data
public class SourceRemoval {
    private int afterSupplement;
    private List<String> names;
}
