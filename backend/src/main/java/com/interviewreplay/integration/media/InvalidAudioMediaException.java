package com.interviewreplay.integration.media;

/**
 * Deterministic non-retryable failure indicating invalid, corrupted, unsupported,
 * or audio-stream-less media input.
 */
public class InvalidAudioMediaException extends MediaProcessingException {

    public InvalidAudioMediaException(String message) {
        super(FailureKind.INVALID_MEDIA, null, null, message, null);
    }

    public InvalidAudioMediaException(String message, Throwable cause) {
        super(FailureKind.INVALID_MEDIA, null, null, message, cause);
    }

    public InvalidAudioMediaException(String tool, Integer exitCode, String message) {
        super(FailureKind.INVALID_MEDIA, tool, exitCode, message, null);
    }

    public InvalidAudioMediaException(String tool, Integer exitCode, String message, Throwable cause) {
        super(FailureKind.INVALID_MEDIA, tool, exitCode, message, cause);
    }
}
