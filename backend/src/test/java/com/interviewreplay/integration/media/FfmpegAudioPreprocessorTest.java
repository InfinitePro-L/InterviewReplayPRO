package com.interviewreplay.integration.media;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.pipeline.PipelineExceptionClassifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

class FfmpegAudioPreprocessorTest {
    private static final String VALID_STEREO_PROBE_JSON =
            "{\"streams\":[{\"codec_name\":\"pcm_s16le\",\"channels\":2,\"sample_rate\":\"44100\",\"duration\":\"1.000\"}],"
                    + "\"format\":{\"format_name\":\"wav\",\"duration\":\"1.000\"}}";

    @TempDir Path directory;
    @TempDir Path auxDirectory;

    private Path wave(int channels) throws Exception {
        var format = new AudioFormat(44100, 16, channels, true, false);
        byte[] samples = new byte[44100 * format.getFrameSize()];
        Path input = directory.resolve("synthetic recording.wav");
        try (var audio = new AudioInputStream(new ByteArrayInputStream(samples), format, 44100)) {
            AudioSystem.write(audio, AudioFileFormat.Type.WAVE, input.toFile());
        }
        return input;
    }

    private FfmpegAudioPreprocessor processor(String ffmpeg) {
        return new FfmpegAudioPreprocessor(new ObjectMapper(), "ffprobe", ffmpeg, directory);
    }

    private FfmpegAudioPreprocessor processorWithStarter(
            FfmpegAudioPreprocessor.ProcessStarter starter,
            Duration probeTimeout,
            Duration transcodeTimeout,
            Duration forceDestroyWait) {
        return new FfmpegAudioPreprocessor(
                new ObjectMapper(), "ffprobe", "ffmpeg", directory,
                probeTimeout, transcodeTimeout, forceDestroyWait, starter);
    }

    private static void writeRedirectedFile(ProcessBuilder.Redirect redirect, String content) throws IOException {
        File file = redirect.file();
        if (file != null && content != null) {
            Files.writeString(file.toPath(), content);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void normalizesWaveAndReusesAlreadyNormalizedAudio(int channels) throws Exception {
        Path input = wave(channels);
        var media = processor("ffmpeg");
        var result = media.normalizeToMono16kMp3(input);
        assertThat(result.transcoded()).isTrue();
        assertThat(result.originalChannels()).isEqualTo(channels);
        assertThat(result.durationMs()).isEqualTo(1000);
        assertThat(result.outputFile()).isNotEqualTo(input);
        var next = processor("unused-ffmpeg").normalizeToMono16kMp3(result.outputFile());
        assertThat(next.outputFile()).isEqualTo(result.outputFile());
        assertThat(next.originalChannels()).isOne();
        assertThat(next.transcoded()).isFalse();
        Files.delete(result.outputFile());
        assertOnlyInputRemains(input);
    }

    @Test
    void probeFailureThrowsNonRetryableInvalidMediaAndCleansMetadata() throws Exception {
        Path input = Files.writeString(directory.resolve("invalid.mp3"), "invalid audio");
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(input))
                .isInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    InvalidAudioMediaException mediaEx = (InvalidAudioMediaException) ex;
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.INVALID_MEDIA);
                    assertThat(mediaEx.getTool()).isEqualTo("ffprobe");
                    assertThat(mediaEx.getExitCode()).isNotNull().isGreaterThan(0);
                    assertThat(mediaEx.getMessage()).doesNotContain(directory.toString());
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void damagedLastAudioFrameThrowsInvalidMediaAndCleansPartialMp3AndProbeMetadata() throws Exception {
        Path input = wave(2);
        // The valid header lets probing succeed; decoding fails after the encoder has started.
        try (var channel = java.nio.channels.FileChannel.open(input, java.nio.file.StandardOpenOption.WRITE)) {
            channel.truncate(channel.size() - 1);
        }
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(input))
                .isInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    InvalidAudioMediaException mediaEx = (InvalidAudioMediaException) ex;
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.INVALID_MEDIA);
                    assertThat(mediaEx.getTool()).isEqualTo("ffmpeg");
                    assertThat(mediaEx.getExitCode()).isNotNull().isGreaterThan(0);
                    assertThat(mediaEx.getMessage()).contains("ffmpeg 退出码");
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void videoOnlyContainerWithoutAudioStreamThrowsInvalidMediaAndCleansTempFiles() throws Exception {
        Path videoOnly = directory.resolve("video-only.mov");
        var generator = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=64x64:d=1",
                "-c:v", "mpeg4", videoOnly.toString()).inheritIO().start();
        assertThat(generator.waitFor()).isZero();

        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(videoOnly))
                .isInstanceOf(InvalidAudioMediaException.class)
                .hasMessageContaining("缺少有效音频流");
        assertOnlyInputRemains(videoOnly);
    }

    @Test
    void unsupportedContainerFormatThrowsInvalidMediaAndCleansTempFiles() throws Exception {
        Path source = wave(2);
        Path avi = directory.resolve("unsupported.avi");
        var encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error",
                "-i", source.toString(), "-c:a", "pcm_s16le", avi.toString()).inheritIO().start();
        assertThat(encoder.waitFor()).isZero();
        Files.delete(source);

        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(avi))
                .isInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> assertThat(((InvalidAudioMediaException) ex).isRetryable()).isFalse());
        assertOnlyInputRemains(avi);
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void realFfmpegSigtermAfterEncodingStartsReturns255AndClassifiesAsRetryableInterrupted() throws Exception {
        Path longWave = directory.resolve("long-recording.wav");
        var generator = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=180:sample_rate=48000",
                "-ac", "2", longWave.toString()).inheritIO().start();
        assertThat(generator.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(generator.exitValue()).isZero();

        AtomicBoolean signaledAfterOutputStarted = new AtomicBoolean(false);
        AtomicBoolean destroyReturnedTrue = new AtomicBoolean(false);
        FfmpegAudioPreprocessor media = processorWithStarter(
                builder -> {
                    Process started = builder.start();
                    if ("ffmpeg".equals(builder.command().getFirst())) {
                        Path outputMp3 = Path.of(builder.command().getLast());
                        Thread killer = new Thread(() -> {
                            try {
                                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                                while (started.isAlive() && System.nanoTime() < deadline) {
                                    if (Files.exists(outputMp3) && Files.size(outputMp3) > 0) {
                                        signaledAfterOutputStarted.set(true);
                                        destroyReturnedTrue.set(started.toHandle().destroy());
                                        return;
                                    }
                                    Thread.sleep(10);
                                }
                            } catch (Exception ignored) {
                                Thread.currentThread().interrupt();
                            }
                        });
                        killer.setDaemon(true);
                        killer.start();
                    }
                    return started;
                },
                Duration.ofSeconds(30),
                Duration.ofSeconds(60),
                Duration.ofSeconds(5));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(longWave))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(signaledAfterOutputStarted.get()).isTrue();
                    assertThat(destroyReturnedTrue.get()).isTrue();
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.INTERRUPTED);
                    assertThat(mediaEx.getExitCode()).isEqualTo(255);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isTrue();
                });
        assertOnlyInputRemains(longWave);
    }

    @Test
    void fallsBackToStreamDurationWhenFormatDurationIsMissingOrNa() throws Exception {
        Path input = Files.writeString(directory.resolve("standard.mp3"), "fake-standard-mp3");
        var media = processorWithStarter(builder -> {
            writeRedirectedFile(builder.redirectOutput(),
                    "{\"streams\":[{\"codec_name\":\"mp3\",\"channels\":1,\"sample_rate\":\"16000\",\"duration\":\"12.345\"}],"
                            + "\"format\":{\"format_name\":\"mp3\",\"duration\":\"N/A\"}}");
            return FakeProcess.completed(0);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        AudioProcessResult result = media.normalizeToMono16kMp3(input);
        assertThat(result.outputFile()).isEqualTo(input);
        assertThat(result.durationMs()).isEqualTo(12345L);
        assertThat(result.originalChannels()).isEqualTo(1);
        assertThat(result.transcoded()).isFalse();
        assertOnlyInputRemains(input);
    }

    @Test
    void missingOrInvalidDurationThrowsInvalidMediaInsteadOfNumberFormatException() throws Exception {
        Path input = Files.writeString(directory.resolve("no-duration.mp3"), "dummy");
        var media = processorWithStarter(builder -> {
            writeRedirectedFile(builder.redirectOutput(),
                    "{\"streams\":[{\"codec_name\":\"mp3\",\"channels\":2,\"sample_rate\":\"44100\",\"duration\":\"N/A\"}],"
                            + "\"format\":{\"format_name\":\"mp3\",\"duration\":\"invalid\"}}");
            return FakeProcess.completed(0);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(InvalidAudioMediaException.class)
                .hasMessageContaining("时长缺失或无效");
        assertOnlyInputRemains(input);
    }

    @Test
    void malformedProbeJsonThrowsInvalidMediaAndCleansMetadata() throws Exception {
        Path input = Files.writeString(directory.resolve("bad-json.mp3"), "dummy");
        var media = processorWithStarter(builder -> {
            writeRedirectedFile(builder.redirectOutput(), "{not-json");
            return FakeProcess.completed(0);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(InvalidAudioMediaException.class)
                .hasMessageContaining("无效的媒体元数据");
        assertOnlyInputRemains(input);
    }

    @Test
    void emptyTranscodeOutputThrowsInvalidMediaAndDeletesOutputTempFile() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(0);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(InvalidAudioMediaException.class)
                .hasMessageContaining("输出文件为空");
        assertOnlyInputRemains(input);
    }

    @Test
    void missingToolBinaryClassifiesAsNonRetryableToolUnavailableAndCleansTempFiles() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        Path missingBinary = auxDirectory.resolve("does-not-exist-ffprobe");
        var media = new FfmpegAudioPreprocessor(new ObjectMapper(), missingBinary.toString(), "ffmpeg", directory);

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TOOL_UNAVAILABLE);
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void missingEncoderStderrClassifiesAsToolUnavailableNotInvalidMedia() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(8,
                    "[aost#0:0] Unknown encoder 'libmp3lame'\nError opening output files: Encoder not found\nRAW_STDERR_SECRET_MARKER\n");
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TOOL_UNAVAILABLE);
                    assertThat(mediaEx.getExitCode()).isEqualTo(8);
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(mediaEx.getMessage()).doesNotContain("RAW_STDERR_SECRET_MARKER");
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void diskFullStderrClassifiesAsRetryableTransientIoNotInvalidMedia() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(228,
                    "[out#0/mp3] Error writing trailer: No space left on device\nRAW_STDERR_SECRET_MARKER\n");
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TRANSIENT_IO);
                    assertThat(mediaEx.getExitCode()).isEqualTo(228);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(mediaEx.getMessage()).doesNotContain("RAW_STDERR_SECRET_MARKER");
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isTrue();
                });
        assertOnlyInputRemains(input);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "228 | [out#0/mp3] Error writing trailer: No space left on device | TRANSIENT_IO  | true",
            "255 | Immediate exit requested                                   | INTERRUPTED   | true",
            "1   | Invalid data found when processing input                   | INVALID_MEDIA | false"
    })
    void stderrDiagnosticCrossingHeadTailBoundaryWithoutTruncationIsPreservedContiguously(
            int exitCode,
            String signature,
            MediaProcessingException.FailureKind expectedKind,
            boolean expectedRetryable) throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        // Place the signature so it spans directly across the 4096-byte head/tail boundary,
        // while keeping total stderr length well under 8192 bytes (no truncation).
        int prefixLength = 4096 - Math.min(10, signature.length() / 2);
        byte[] prefix = new byte[prefixLength];
        Arrays.fill(prefix, (byte) 'a');
        byte[] sigBytes = signature.getBytes(StandardCharsets.UTF_8);
        byte[] payload = Arrays.copyOf(prefix, prefix.length + sigBytes.length);
        System.arraycopy(sigBytes, 0, payload, prefix.length, sigBytes.length);
        assertThat(payload.length).isGreaterThan(4096).isLessThan(8192);

        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completedWithStderrStream(exitCode, new ByteArrayInputStream(payload));
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(expectedKind);
                    assertThat(mediaEx.isRetryable()).isEqualTo(expectedRetryable);
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isEqualTo(expectedRetryable);
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void highVolumeStderrStreamDrainsWithoutDiskSpillOrPipeDeadlockAndPreservesTailDiagnostic() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        // 2 MiB of repetitive noise followed by a decisive ENOSPC trailer error at the end.
        byte[] headAndNoise = new byte[2 * 1024 * 1024];
        Arrays.fill(headAndNoise, (byte) 'x');
        byte[] tail = "\n[out#0/mp3] Error writing trailer: No space left on device\n".getBytes(StandardCharsets.UTF_8);
        byte[] payload = Arrays.copyOf(headAndNoise, headAndNoise.length + tail.length);
        System.arraycopy(tail, 0, payload, headAndNoise.length, tail.length);

        var media = processorWithStarter(builder -> {
            assertThat(builder.redirectError()).isEqualTo(ProcessBuilder.Redirect.PIPE);
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completedWithStderrStream(228, new ByteArrayInputStream(payload));
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TRANSIENT_IO);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(mediaEx.getMessage()).doesNotContain("xxxx");
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void realSubprocessHighVolumeStderrDrainsAcrossOsPipeWithoutDeadlock() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        String javaBin = ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classpath = System.getProperty("java.class.path");

        var media = processorWithStarter(builder -> {
            assertThat(builder.redirectError()).isEqualTo(ProcessBuilder.Redirect.PIPE);
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return new ProcessBuilder(javaBin, "-cp", classpath, NoisyStderrSubprocess.class.getName())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.PIPE)
                    .start();
        }, Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TRANSIENT_IO);
                    assertThat(mediaEx.getExitCode()).isEqualTo(228);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(mediaEx.getMessage()).doesNotContain("NOISE_");
                });
        assertOnlyInputRemains(input);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1   | Error opening input file /secret/host/a.mp3: Permission denied          | PROCESS_FAILED | false",
            "1   | Error opening input file /secret/host/a.mp3: No such file or directory | PROCESS_FAILED | false",
            "1   | Error opening output file /secret/host/a.mp3: Permission denied         | PROCESS_FAILED | false",
            "1   | Error opening output files: Invalid argument                            | PROCESS_FAILED | false",
            "255 | Error writing trailer: Immediate exit requested                         | INTERRUPTED    | true",
            "255 | Exiting normally, received signal 15. Error while decoding stream       | INTERRUPTED    | true",
            "255 | received signal 15: Invalid argument                                    | INTERRUPTED    | true",
            "228 | [out#0/mp3] Error writing trailer: No space left on device              | TRANSIENT_IO   | true",
            "1   | /secret/host/a.mp3: Invalid data found when processing input            | INVALID_MEDIA  | false",
            "1   | Format not on whitelist 'mp3,mov,wav,aac,flac,ogg'                      | INVALID_MEDIA  | false"
    })
    void classifyNonZeroExitCodeRespectsSignalPrecedenceAndAvoidsBroadInvalidMediaFalsePositives(
            int exitCode,
            String stderr,
            MediaProcessingException.FailureKind expectedKind,
            boolean expectedRetryable) throws Exception {
        Path existingInput = Files.writeString(directory.resolve("existing-input.mp3"), "bytes");
        RuntimeException classified = FfmpegAudioPreprocessor.classifyNonZeroExitCode(
                "ffmpeg", exitCode, stderr, existingInput);

        assertThat(classified).isInstanceOf(MediaProcessingException.class);
        MediaProcessingException mediaEx = (MediaProcessingException) classified;
        assertThat(mediaEx.getFailureKind()).isEqualTo(expectedKind);
        assertThat(mediaEx.isRetryable()).isEqualTo(expectedRetryable);
        assertThat(mediaEx.getMessage()).doesNotContain("/secret/host");
        assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isEqualTo(expectedRetryable);
    }

    @Test
    void unknownNonZeroExitWithoutMediaDiagnosticClassifiesAsProcessFailedNotInvalidMedia() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(42);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.PROCESS_FAILED);
                    assertThat(mediaEx.getExitCode()).isEqualTo(42);
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void exitCode137ClassifiesAsNonRetryableProcessKilledAndCleansOutput() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(137);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.PROCESS_KILLED);
                    assertThat(mediaEx.getExitCode()).isEqualTo(137);
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertOnlyInputRemains(input);
    }

    @ParameterizedTest
    @ValueSource(ints = {130, 143, 255})
    void gracefulTerminationExitCodesClassifyAsRetryableInterruptedAndCleanOutput(int exitCode) throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return FakeProcess.completed(exitCode);
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.INTERRUPTED);
                    assertThat(mediaEx.getExitCode()).isEqualTo(exitCode);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isTrue();
                });
        assertOnlyInputRemains(input);
    }

    @Test
    void probeTimeoutClassifiesAsNonRetryableTimeoutAndCleansTempFiles() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess hangingProbe = FakeProcess.hanging();
        var media = processorWithStarter(
                builder -> hangingProbe,
                Duration.ofMillis(50),
                Duration.ofSeconds(5),
                Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TIMEOUT);
                    assertThat(mediaEx.getTool()).isEqualTo("ffprobe");
                    assertThat(mediaEx.isRetryable()).isFalse();
                });
        assertThat(hangingProbe.wasForciblyDestroyed()).isTrue();
        assertThat(hangingProbe.isAlive()).isFalse();
        assertOnlyInputRemains(input);
    }

    @Test
    void transcodeTimeoutClassifiesAsNonRetryableTimeoutAndCleansTempFiles() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess hangingFfmpeg = FakeProcess.hanging();
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return hangingFfmpeg;
        }, Duration.ofSeconds(5), Duration.ofMillis(50), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .isNotInstanceOf(InvalidAudioMediaException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TIMEOUT);
                    assertThat(mediaEx.getTool()).isEqualTo("ffmpeg");
                    assertThat(mediaEx.isRetryable()).isFalse();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isFalse();
                });
        assertThat(hangingFfmpeg.wasForciblyDestroyed()).isTrue();
        assertThat(hangingFfmpeg.isAlive()).isFalse();
        assertOnlyInputRemains(input);
    }

    @Test
    void interruptedWorkerThreadSynchronizedWithLatchClassifiesAsRetryableInterruptedAndCleansTempFiles() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        CountDownLatch enteredWaitFor = new CountDownLatch(1);
        FakeProcess blockingFfmpeg = FakeProcess.blockingUntilInterrupted(enteredWaitFor);
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            return blockingFfmpeg;
        }, Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(1));

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean interruptedFlagPreserved = new AtomicBoolean(false);
        Thread worker = new Thread(() -> {
            try {
                media.normalizeToMono16kMp3(input);
            } catch (Throwable ex) {
                thrown.set(ex);
                interruptedFlagPreserved.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        assertThat(enteredWaitFor.await(5, TimeUnit.SECONDS)).isTrue();
        worker.interrupt();
        worker.join(5000);

        assertThat(worker.isAlive()).isFalse();
        assertThat(blockingFfmpeg.wasForciblyDestroyed()).isTrue();
        assertThat(blockingFfmpeg.isAlive()).isFalse();
        assertThat(thrown.get()).isInstanceOf(MediaProcessingException.class);
        MediaProcessingException mediaEx = (MediaProcessingException) thrown.get();
        assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.INTERRUPTED);
        assertThat(mediaEx.isRetryable()).isTrue();
        assertThat(interruptedFlagPreserved.get()).isTrue();
        assertOnlyInputRemains(input);
    }

    @Test
    void forceDestroyTimeoutTransfersOutputOwnershipToDeferredCleanupUntilSubprocessExits() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess stubbornFfmpeg = FakeProcess.stubborn();
        AtomicReference<Path> capturedOutput = new AtomicReference<>();
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            capturedOutput.set(Path.of(builder.command().getLast()));
            return stubbornFfmpeg;
        }, Duration.ofSeconds(5), Duration.ofMillis(30), Duration.ofMillis(40));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> assertThat(((MediaProcessingException) ex).getFailureKind())
                        .isEqualTo(MediaProcessingException.FailureKind.TIMEOUT));

        // While subprocess is still alive, outer finally MUST NOT delete output prematurely.
        Path outputTarget = capturedOutput.get();
        assertThat(outputTarget).isNotNull();
        assertThat(Files.exists(outputTarget)).isTrue();

        stubbornFfmpeg.finishLate(137);
        assertThat(Files.exists(outputTarget)).isFalse();
        assertOnlyInputRemains(input);
    }

    @Test
    void forceDestroyTimeoutTransfersProbeMetadataOwnershipToDeferredCleanupUntilSubprocessExits() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess stubbornProbe = FakeProcess.stubborn();
        AtomicReference<Path> capturedMetadata = new AtomicReference<>();
        var media = processorWithStarter(builder -> {
            capturedMetadata.set(builder.redirectOutput().file().toPath());
            return stubbornProbe;
        }, Duration.ofMillis(30), Duration.ofSeconds(5), Duration.ofMillis(40));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> assertThat(((MediaProcessingException) ex).getFailureKind())
                        .isEqualTo(MediaProcessingException.FailureKind.TIMEOUT));

        // While ffprobe is still alive, outer finally MUST NOT delete metadata prematurely.
        Path metadataTarget = capturedMetadata.get();
        assertThat(metadataTarget).isNotNull();
        assertThat(Files.exists(metadataTarget)).isTrue();

        stubbornProbe.finishLate(137);
        assertThat(Files.exists(metadataTarget)).isFalse();
        assertOnlyInputRemains(input);
    }

    @Test
    void abnormalExitFutureOnTranscodeOutputWaitsUntilProcessExitsThenCleansUpAutomatically() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess failedFutureAliveProcess = FakeProcess.failedExitFutureWhileAlive();
        AtomicReference<Path> capturedOutput = new AtomicReference<>();
        var media = processorWithStarter(builder -> {
            if ("ffprobe".equals(builder.command().getFirst())) {
                writeRedirectedFile(builder.redirectOutput(), VALID_STEREO_PROBE_JSON);
                return FakeProcess.completed(0);
            }
            capturedOutput.set(Path.of(builder.command().getLast()));
            return failedFutureAliveProcess;
        }, Duration.ofSeconds(5), Duration.ofMillis(30), Duration.ofMillis(40));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> assertThat(((MediaProcessingException) ex).getFailureKind())
                        .isEqualTo(MediaProcessingException.FailureKind.TIMEOUT));

        Path outputTarget = capturedOutput.get();
        assertThat(outputTarget).isNotNull();
        // While subprocess is still alive, production code MUST NOT delete output prematurely.
        assertThat(Files.exists(outputTarget)).isTrue();

        // Once subprocess actually exits, fallback cleanup monitor MUST delete output automatically.
        failedFutureAliveProcess.finishLate(137);
        awaitFileDeleted(outputTarget);
        assertOnlyInputRemains(input);
    }

    @Test
    void abnormalExitFutureOnProbeMetadataWaitsUntilProcessExitsThenCleansUpAutomatically() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        FakeProcess failedFutureAliveProbe = FakeProcess.failedExitFutureWhileAlive();
        AtomicReference<Path> capturedMetadata = new AtomicReference<>();
        var media = processorWithStarter(builder -> {
            capturedMetadata.set(builder.redirectOutput().file().toPath());
            return failedFutureAliveProbe;
        }, Duration.ofMillis(30), Duration.ofSeconds(5), Duration.ofMillis(40));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> assertThat(((MediaProcessingException) ex).getFailureKind())
                        .isEqualTo(MediaProcessingException.FailureKind.TIMEOUT));

        Path metadataTarget = capturedMetadata.get();
        assertThat(metadataTarget).isNotNull();
        // While probe is still alive, production code MUST NOT delete metadata prematurely.
        assertThat(Files.exists(metadataTarget)).isTrue();

        // Once probe actually exits, fallback cleanup monitor MUST delete metadata automatically.
        failedFutureAliveProbe.finishLate(137);
        awaitFileDeleted(metadataTarget);
        assertOnlyInputRemains(input);
    }

    private static void awaitFileDeleted(Path target) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (Files.exists(target) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(Files.exists(target)).isFalse();
    }

    @Test
    void deleteTempFileQuietlyRedactsHostAbsolutePathFromWarningLogs() throws Exception {
        Path nonEmptyDir = Files.createDirectory(auxDirectory.resolve("secret-host-dir-sentinel"));
        Files.writeString(nonEmptyDir.resolve("nested.txt"), "keep");

        Logger logger = (Logger) LoggerFactory.getLogger(FfmpegAudioPreprocessor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            FfmpegAudioPreprocessor.deleteTempFileQuietly(nonEmptyDir);
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.getFirst();
        assertThat(event.getFormattedMessage()).contains("secret-host-dir-sentinel");
        assertThat(event.getFormattedMessage()).contains("DirectoryNotEmptyException");
        assertThat(event.getFormattedMessage()).doesNotContain(auxDirectory.toString());
        assertThat(event.getThrowableProxy()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing.mp3", "recording-503.mp3", "audio-429.wav", "timeout.mp3"})
    void missingInputFileNeverTriggersKeywordRetryAndDoesNotExposeFilename(String fileName) {
        Path missing = directory.resolve(fileName);
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(missing))
                .isInstanceOf(UncheckedIOException.class)
                .hasCauseInstanceOf(NoSuchFileException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).isEqualTo("输入音频文件不存在");
                    assertThat(ex.getMessage()).doesNotContain(fileName);
                    assertThat(ex.getMessage()).doesNotContain(directory.toString());
                    assertThat(PipelineExceptionClassifier.isRetryable(ex)).isFalse();
                });
    }

    @Test
    void directoryInputThrowsInvalidMedia() {
        assertThatThrownBy(() -> processor("ffmpeg").normalizeToMono16kMp3(directory))
                .isInstanceOf(InvalidAudioMediaException.class)
                .hasMessageContaining("不是有效的音频文件");
    }

    @Test
    void tempDirectoryIoErrorClassifiesAsRetryableTransientIo() throws Exception {
        Path input = Files.writeString(directory.resolve("input.mp3"), "dummy");
        Path notADirectory = Files.writeString(auxDirectory.resolve("not-a-dir"), "x");
        var media = new FfmpegAudioPreprocessor(new ObjectMapper(), "ffprobe", "ffmpeg", notADirectory);

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TRANSIENT_IO);
                    assertThat(mediaEx.isRetryable()).isTrue();
                    assertThat(PipelineExceptionClassifier.isRetryable(mediaEx)).isTrue();
                });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Cannot run program \"ffprobe\": error=2, No such file or directory | true",
            "Cannot run program \"ffmpeg\": error=8, Exec format error | true",
            "Cannot run program \"ffmpeg\": error=13, Permission denied | true",
            "Cannot run program \"ffmpeg\": error=20, Not a directory | true",
            "Cannot run program \"ffmpeg\": error=11, Resource temporarily unavailable | false",
            "Cannot run program \"ffmpeg\": error=12, Cannot allocate memory | false",
            "Cannot run program \"ffmpeg\": error=23, Too many open files in system | false",
            "Cannot run program \"ffmpeg\": error=24, Too many open files | false",
            "Cannot run program \"ffmpeg\": error=28, No space left on device | false",
            "Cannot run program \"ffmpeg\": CreateProcess error=2, The system cannot find the file specified | true",
            "Cannot run program \"ffmpeg\": CreateProcess error=5, Access is denied | true",
            "Cannot run program \"ffmpeg\": CreateProcess error=193, %1 is not a valid Win32 application | true",
            "Cannot run program \"ffmpeg\": CreateProcess error=1455, The paging file is too small | false",
            "/tmp/redirect.log (No such file or directory) | false"
    })
    void isToolUnavailableErrorMatchesExactErrnoBoundariesAcrossPlatforms(String message, boolean expected) {
        assertThat(FfmpegAudioPreprocessor.isToolUnavailableError(new IOException(message))).isEqualTo(expected);
    }

    @Test
    void processStartEmfileErrorClassifiesAsRetryableTransientIo() throws Exception {
        Path input = Files.writeString(directory.resolve("input.wav"), "dummy");
        var media = processorWithStarter(builder -> {
            throw new IOException("Cannot run program \"ffprobe\": error=24, Too many open files");
        }, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));

        assertThatThrownBy(() -> media.normalizeToMono16kMp3(input))
                .isInstanceOf(MediaProcessingException.class)
                .satisfies(ex -> {
                    MediaProcessingException mediaEx = (MediaProcessingException) ex;
                    assertThat(mediaEx.getFailureKind()).isEqualTo(MediaProcessingException.FailureKind.TRANSIENT_IO);
                    assertThat(mediaEx.isRetryable()).isTrue();
                });
        assertOnlyInputRemains(input);
    }

    @ParameterizedTest
    @ValueSource(strings = {"m4a", "mp3", "flac", "aac", "ogg"})
    void acceptsSupportedContainersAndNormalizesNonstandardAudio(String extension) throws Exception {
        Path source = wave(2);
        Path encoded = directory.resolve("recording." + extension);
        var encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-loglevel", "error", "-i", source.toString(),
                encoded.toString()).inheritIO().start();
        assertThat(encoder.waitFor()).isZero();
        Files.delete(source);
        var result = processor("ffmpeg").normalizeToMono16kMp3(encoded);
        assertThat(result.transcoded()).isTrue();
        assertThat(result.originalChannels()).isEqualTo(2);
        Files.delete(result.outputFile());
        assertOnlyInputRemains(encoded);
    }

    private void assertOnlyInputRemains(Path input) throws Exception {
        try (var files = Files.list(directory)) {
            assertThat(files).containsExactly(input);
        }
    }

    private static final class FakeProcess extends Process {
        private final boolean completeImmediately;
        private final boolean finishOnDestroy;
        private final CountDownLatch enteredWaitFor;
        private final CountDownLatch exitLatch = new CountDownLatch(1);
        private final InputStream stderrStream;
        private final CompletableFuture<Process> exitFuture = new CompletableFuture<>();
        private final AtomicBoolean alive;
        private final AtomicBoolean forciblyDestroyed = new AtomicBoolean(false);
        private volatile int exitCode;

        private FakeProcess(
                boolean completeImmediately,
                boolean finishOnDestroy,
                int initialExitCode,
                CountDownLatch enteredWaitFor,
                InputStream stderrStream) {
            this.completeImmediately = completeImmediately;
            this.finishOnDestroy = finishOnDestroy;
            this.exitCode = initialExitCode;
            this.enteredWaitFor = enteredWaitFor;
            this.stderrStream = stderrStream != null ? stderrStream : InputStream.nullInputStream();
            this.alive = new AtomicBoolean(!completeImmediately);
            if (completeImmediately) {
                exitLatch.countDown();
                exitFuture.complete(this);
            }
        }

        static FakeProcess completed(int exitCode) {
            return new FakeProcess(true, true, exitCode, null, InputStream.nullInputStream());
        }

        static FakeProcess completed(int exitCode, String stderr) {
            return new FakeProcess(
                    true, true, exitCode, null,
                    new ByteArrayInputStream(stderr.getBytes(StandardCharsets.UTF_8)));
        }

        static FakeProcess completedWithStderrStream(int exitCode, InputStream stderrStream) {
            return new FakeProcess(true, true, exitCode, null, stderrStream);
        }

        static FakeProcess hanging() {
            return new FakeProcess(false, true, 137, null, InputStream.nullInputStream());
        }

        static FakeProcess blockingUntilInterrupted(CountDownLatch enteredWaitFor) {
            return new FakeProcess(false, true, 137, enteredWaitFor, InputStream.nullInputStream());
        }

        static FakeProcess stubborn() {
            return new FakeProcess(false, false, 137, null, InputStream.nullInputStream());
        }

        static FakeProcess failedExitFutureWhileAlive() {
            FakeProcess proc = new FakeProcess(false, false, 137, null, InputStream.nullInputStream());
            proc.exitFuture.completeExceptionally(new IllegalStateException("onExit monitor failed"));
            return proc;
        }

        boolean wasForciblyDestroyed() {
            return forciblyDestroyed.get();
        }

        void finishLate(int code) {
            this.exitCode = code;
            this.alive.set(false);
            exitLatch.countDown();
            exitFuture.complete(this);
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return stderrStream;
        }

        @Override
        public int waitFor() throws InterruptedException {
            if (completeImmediately || !alive.get()) {
                return exitCode;
            }
            if (enteredWaitFor != null) {
                enteredWaitFor.countDown();
            }
            exitLatch.await();
            return exitCode;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            if (completeImmediately || !alive.get()) {
                return true;
            }
            if (enteredWaitFor != null) {
                enteredWaitFor.countDown();
            }
            return exitLatch.await(timeout, unit);
        }

        @Override
        public int exitValue() {
            if (alive.get()) {
                throw new IllegalThreadStateException("process has not exited");
            }
            return exitCode;
        }

        @Override
        public void destroy() {
            destroyForcibly();
        }

        @Override
        public Process destroyForcibly() {
            forciblyDestroyed.set(true);
            if (finishOnDestroy && alive.compareAndSet(true, false)) {
                exitLatch.countDown();
                exitFuture.complete(this);
            }
            return this;
        }

        @Override
        public boolean isAlive() {
            return alive.get();
        }

        @Override
        public CompletableFuture<Process> onExit() {
            return exitFuture;
        }
    }

    /**
     * Portable Java subprocess helper that writes >256 KiB to stderr (exceeding typical 64 KiB OS pipe buffers)
     * followed by a deterministic ENOSPC trailer error, verifying real OS pipe draining without deadlock.
     */
    public static final class NoisyStderrSubprocess {
        public static void main(String[] args) {
            byte[] chunk = new byte[4096];
            Arrays.fill(chunk, (byte) 'N');
            for (int i = 0; i < 64; i++) {
                System.err.write(chunk, 0, chunk.length);
            }
            System.err.println("\n[out#0/mp3] Error writing trailer: No space left on device");
            System.err.flush();
            System.exit(228);
        }
    }
}
