package com.autopack.service;

import java.io.IOException;
import java.nio.file.Files;
import javax.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;

/** Synchronous disk-to-response transfer also works with the existing MVC API tests. */
public final class ReleaseControllerSupport {
    private ReleaseControllerSupport() { }
    public static void write(ReleasePackService.ReleaseFile file,HttpServletResponse response) throws IOException {
        response.setStatus(200); response.setContentType("application/zip");
        response.setHeader("Content-Disposition",ContentDisposition.attachment().filename(file.getName()).build().toString());
        response.setHeader("Cache-Control","no-store"); response.setContentLengthLong(Files.size(file.getPath()));
        Files.copy(file.getPath(),response.getOutputStream());
    }
}
