package com.interviewreplay.integration.storage;

import com.aliyun.oss.OSSException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * 屏蔽底层对象存储实现（阿里云 OSS / MinIO）的异常差异，
 * 让调用方用统一方式判断 NoSuchUpload / NoSuchKey。
 */
public final class StorageErrors {

    private StorageErrors() {
    }

    public static boolean isNoSuchUpload(Throwable ex) {
        return hasErrorCode(ex, "NoSuchUpload");
    }

    public static boolean isNoSuchKey(Throwable ex) {
        return hasErrorCode(ex, "NoSuchKey");
    }

    private static boolean hasErrorCode(Throwable ex, String code) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof OSSException oss) {
                return code.equals(oss.getErrorCode());
            }
            if (current instanceof S3Exception s3) {
                String awsCode = s3.awsErrorDetails() == null ? null : s3.awsErrorDetails().errorCode();
                if (code.equals(awsCode)) {
                    return true;
                }
                // MinIO 对部分错误只返回 HTTP 状态码，没有错误码
                if (code.equals("NoSuchKey") && s3.statusCode() == 404) {
                    return true;
                }
                if (code.equals("NoSuchUpload") && s3.statusCode() == 404) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}
