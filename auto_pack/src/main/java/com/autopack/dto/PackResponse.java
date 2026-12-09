package com.autopack.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 打包响应 DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PackResponse {

    /**
     * 打包结果列表（支持同时生成 SQL 包和 TSF 包）
     */
    private List<PackResult> results;

    /**
     * 单个打包结果
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PackResult {
        /**
         * 包类型: sql / tsf，失败项同样标明对应包类型
         */
        private String type;

        /**
         * 下载文件名
         */
        private String fileName;

        /**
         * 文件大小（字节）
         */
        private long fileSize;

        /**
         * Base64 编码的 ZIP 文件内容
         */
        private String base64Content;

        /**
         * 生成状态: success / error
         */
        private String status;

        /**
         * 错误信息（如果失败）
         */
        private String errorMessage;
    }
}
