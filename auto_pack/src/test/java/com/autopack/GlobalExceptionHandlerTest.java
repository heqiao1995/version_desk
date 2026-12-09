package com.autopack;

import com.autopack.config.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private String missing(String part) {
        return handler.handleMissingPart(new MissingServletRequestPartException(part)).getBody().get("error");
    }

    @Test
    void missingUploadPartsNameWhatIsMissing() {
        assertEquals("请上传执行码 ZIP 压缩包", missing("executionArchive"));
        assertEquals("请选择补充文件", missing("supplements"));
        assertEquals("请选择要导入的文件", missing("file"));
        assertEquals("缺少上传项 deployFlow", missing("deployFlow"));
    }

    @Test
    void badRequestWithoutMessageStillExplainsItself() {
        assertEquals("请求参数无效，请检查后重试", handler.handleBadRequest(new IllegalArgumentException()).getBody().get("error"));
        assertEquals("原因", handler.handleBadRequest(new IllegalArgumentException("原因")).getBody().get("error"));
    }
}
