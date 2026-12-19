package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonParseException;
import com.interviewreplay.integration.ExternalApiException;
import com.interviewreplay.integration.media.InvalidAudioMediaException;
import com.interviewreplay.integration.media.MediaProcessingException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.file.NoSuchFileException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class PipelineExceptionClassifierTest {

    @Test
    void respectsExternalApiExceptionRetryabilityEvenWhenCauseIsSocketTimeout() {
        ResourceAccessException readTimeout = new ResourceAccessException(
                "I/O error", new SocketTimeoutException("Read timed out"));
        ExternalApiException nonRetryableSubmitTimeout = new ExternalApiException(
                "dashscope", "submitTask", null, false, "DashScope 请求超时", readTimeout);
        ExternalApiException retryableQueryTimeout = new ExternalApiException(
                "dashscope", "queryTask", null, true, "DashScope 请求超时", readTimeout);

        assertThat(PipelineExceptionClassifier.isRetryable(nonRetryableSubmitTimeout)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(retryableQueryTimeout)).isTrue();
    }

    @Test
    void classifiesExternalApiHttpAndJsonErrorsAccurately() {
        ExternalApiException http500Retryable = new ExternalApiException(
                "deepseek", "extractQaList", 500, true, "DeepSeek HTTP 500", null);
        ExternalApiException http401NonRetryable = new ExternalApiException(
                "deepseek", "extractQaList", 401, false, "DeepSeek HTTP 401", null);
        ExternalApiException jsonError = new ExternalApiException(
                "deepseek", "extractQaList", null, false, "DeepSeek 返回无效 JSON",
                new JsonParseException(null, "unexpected char"));
        ExternalApiException connectError = new ExternalApiException(
                "dashscope", "submitTask", null, true, "DashScope 请求失败",
                new ResourceAccessException("connect", new ConnectException("Connection refused")));

        assertThat(PipelineExceptionClassifier.isRetryable(http500Retryable)).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(http401NonRetryable)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(jsonError)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(connectError)).isTrue();
    }

    @Test
    void recognizesHttp500InPlainMessageAndRetryablePipelineException() {
        assertThat(PipelineExceptionClassifier.isRetryable(new IllegalStateException("DeepSeek HTTP 500"))).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(new RetryablePipelineException("rate limited"))).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(new IllegalStateException("segment 500 invalid"))).isFalse();
    }

    @Test
    void classifiesMediaProcessingFailureKindsAccurately() {
        assertThat(PipelineExceptionClassifier.isRetryable(
                new InvalidAudioMediaException("ffprobe", 1, "音频损坏"))).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.TOOL_UNAVAILABLE, "ffmpeg", 127, "工具缺失"))).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.PROCESS_KILLED, "ffmpeg", 137, "OOM killed"))).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.TIMEOUT, "ffmpeg", null, "ffmpeg timeout"))).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.PROCESS_FAILED, "ffmpeg", 42, "执行失败"))).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.INTERRUPTED, "ffmpeg", 255, "terminated"))).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(
                new MediaProcessingException(
                        MediaProcessingException.FailureKind.TRANSIENT_IO, "ffmpeg", 228, "disk full"))).isTrue();
    }

    @Test
    void mediaExceptionsTakePrecedenceOverIoWrappersWhilePreservingNonMediaClassification() {
        InvalidAudioMediaException invalidWithIoCause = new InvalidAudioMediaException(
                "ffprobe", 1, "bad audio timeout 503", new IOException("underlying io failure"));
        IOException ioWrappingInvalid = new IOException("wrapper io", new InvalidAudioMediaException("corrupt"));
        UncheckedIOException uncheckedWrappingInvalid = new UncheckedIOException("outer", ioWrappingInvalid);
        RetryablePipelineException retryableWrappingInvalid = new RetryablePipelineException(
                "wrapped", new InvalidAudioMediaException("corrupt"));
        UncheckedIOException uncheckedNoSuchFile = new UncheckedIOException(
                "missing", new NoSuchFileException("/tmp/missing.mp3"));
        UncheckedIOException plainTransientIo = new UncheckedIOException("oss download", new IOException("reset"));
        IOException outerIoWithInnerIllegalArg = new IOException(
                "temporary failure", new IllegalArgumentException("internal"));

        assertThat(PipelineExceptionClassifier.isRetryable(invalidWithIoCause)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(ioWrappingInvalid)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(uncheckedWrappingInvalid)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(retryableWrappingInvalid)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(uncheckedNoSuchFile)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(plainTransientIo)).isTrue();
        // Non-media outer IOException semantics remain unchanged for Stage Two / Summary / External API callers.
        assertThat(PipelineExceptionClassifier.isRetryable(outerIoWithInnerIllegalArg)).isTrue();
    }

    @Test
    void handlesDeepCauseChainsAndSelfReferencingThrowablesSafely() {
        Throwable deep = new IllegalStateException("leaf");
        for (int i = 0; i < 15; i++) {
            deep = new RuntimeException("level-" + i, deep);
        }
        assertThat(PipelineExceptionClassifier.isRetryable(deep)).isFalse();

        Throwable selfCycle = new RuntimeException("self") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };
        assertThat(PipelineExceptionClassifier.isRetryable(selfCycle)).isFalse();
    }
}
