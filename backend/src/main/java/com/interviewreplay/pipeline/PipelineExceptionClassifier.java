package com.interviewreplay.pipeline;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.integration.ExternalApiException;
import com.interviewreplay.integration.media.MediaProcessingException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.file.NoSuchFileException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Classifies pipeline execution failures into retryable (transient network/5xx/timeout)
 * vs non-retryable (invalid media, missing file, invalid state/arguments, deleted interview, schema error).
 */
public final class PipelineExceptionClassifier {

    private static final int MAX_CAUSE_DEPTH = 10;

    private PipelineExceptionClassifier() {
    }

    public static boolean isRetryable(Throwable ex) {
        if (ex == null) {
            return false;
        }
        // MediaProcessingException (including InvalidAudioMediaException) always takes precedence
        // over generic IOException wrappers/causes or transient keyword matching.
        Boolean mediaDecision = findExplicitMediaDecision(ex);
        if (mediaDecision != null) {
            return mediaDecision;
        }
        // Existing single-pass classification for all non-media exceptions (preserved for compatibility).
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (cursor instanceof RetryablePipelineException) {
                return true;
            }
            if (cursor instanceof ExternalApiException apiEx) {
                return apiEx.isRetryable();
            }
            if (cursor instanceof BusinessException
                    || cursor instanceof IllegalArgumentException
                    || cursor instanceof NoSuchFileException) {
                return false;
            }
            if (cursor instanceof SocketTimeoutException
                    || cursor instanceof ConnectException
                    || cursor instanceof HttpTimeoutException
                    || cursor instanceof TimeoutException
                    || cursor instanceof ResourceAccessException
                    || cursor instanceof TransientDataAccessException
                    || cursor instanceof IOException) {
                return true;
            }
            String msg = cursor.getMessage();
            if (msg != null && isTransientMessage(msg)) {
                return true;
            }
            Throwable next = cursor.getCause();
            if (next == cursor) {
                break;
            }
            cursor = next;
            depth++;
        }
        return false;
    }

    private static Boolean findExplicitMediaDecision(Throwable ex) {
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (cursor instanceof MediaProcessingException mediaEx) {
                return mediaEx.isRetryable();
            }
            Throwable next = cursor.getCause();
            if (next == cursor) {
                break;
            }
            cursor = next;
            depth++;
        }
        return null;
    }

    private static boolean isTransientMessage(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("connection reset")
                || lower.contains("connection refused")
                || lower.contains("temporarily unavailable")
                || lower.contains("too many requests")
                || lower.contains("429")
                || lower.contains("http 500")
                || lower.contains("500 internal server error")
                || lower.contains("502")
                || lower.contains("503")
                || lower.contains("504");
    }
}
