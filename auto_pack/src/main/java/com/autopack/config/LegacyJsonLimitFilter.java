package com.autopack.config;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * The legacy JSON endpoints hold the whole Base64 body, decoded bytes and the response in memory.
 * multipart limits do not apply to them, so the body size is checked here before Jackson reads it.
 */
@Component
public class LegacyJsonLimitFilter extends OncePerRequestFilter {
    public static final long MAX_BYTES = 50L * 1024 * 1024;
    private static final List<String> PATHS = Arrays.asList("/api/pack/execute", "/api/tsf/pack");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equalsIgnoreCase(request.getMethod()) || !PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (length < 0) {
            reject(response, HttpStatus.LENGTH_REQUIRED, "旧 JSON 打包接口必须带 Content-Length 请求头");
            return;
        }
        if (length > MAX_BYTES) {
            reject(response, HttpStatus.PAYLOAD_TOO_LARGE,
                    "旧 JSON 打包接口的请求体不能超过 50 MB；大制品请使用页面或 /api/release/prepare 上传");
            return;
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
    }
}
