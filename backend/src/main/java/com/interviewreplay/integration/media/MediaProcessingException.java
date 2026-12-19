package com.interviewreplay.integration.media;

import java.util.Objects;

/**
 * Structured exception for local audio probing/transcoding failures (ffprobe/ffmpeg).
 * Explicitly carries failure category, tool name, exit code, and retryability metadata
 * so pipeline exception classification does not fall back to coarse IOException matching.
 */
public class MediaProcessingException extends RuntimeException {

    public enum FailureKind {
        /** Deterministic corrupted/unsupported media, missing audio stream, invalid duration, or empty output. */
        INVALID_MEDIA(false),
        /** Missing or non-executable ffprobe/ffmpeg binary in the runtime environment. */
        TOOL_UNAVAILABLE(false),
        /** Subprocess terminated by fatal/resource signal (e.g. SIGKILL/OOM 137, SIGABRT 134, SIGSEGV 139). */
        PROCESS_KILLED(false),
        /** Local ffprobe/ffmpeg execution timed out; avoid blind MQ retry amplification. */
        TIMEOUT(false),
        /** Execution thread interrupted or subprocess received graceful stop signal (SIGTERM/SIGINT/FFmpeg 255). */
        INTERRUPTED(true),
        /** Transient local filesystem, disk space, or process-spawning I/O error. */
        TRANSIENT_IO(true),
        /** Unclassified non-zero ffprobe/ffmpeg exit without invalid-media or transient-I/O evidence. */
        PROCESS_FAILED(false);

        private final boolean retryable;

        FailureKind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    private final FailureKind failureKind;
    private final String tool;
    private final Integer exitCode;
    private final boolean retryable;

    public MediaProcessingException(FailureKind failureKind, String tool, Integer exitCode, String message) {
        this(failureKind, tool, exitCode, message, null);
    }

    public MediaProcessingException(
            FailureKind failureKind,
            String tool,
            Integer exitCode,
            String message,
            Throwable cause) {
        super(message, cause);
        this.failureKind = Objects.requireNonNull(failureKind, "failureKind must not be null");
        this.tool = tool;
        this.exitCode = exitCode;
        this.retryable = failureKind.isRetryable();
    }

    public FailureKind getFailureKind() {
        return failureKind;
    }

    public String getTool() {
        return tool;
    }

    public Integer getExitCode() {
        return exitCode;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
