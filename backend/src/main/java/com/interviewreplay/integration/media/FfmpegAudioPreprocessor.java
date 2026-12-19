package com.interviewreplay.integration.media;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class FfmpegAudioPreprocessor implements AudioPreprocessor {
    private static final Logger log = LoggerFactory.getLogger(FfmpegAudioPreprocessor.class);
    private static final String FORMATS = "mp3,mov,wav,aac,flac,ogg";
    private static final Duration DEFAULT_PROBE_TIMEOUT = Duration.ofMinutes(1);
    private static final Duration DEFAULT_TRANSCODE_TIMEOUT = Duration.ofMinutes(30);
    private static final Duration FORCE_DESTROY_WAIT = Duration.ofSeconds(5);
    private static final Duration STDERR_DRAIN_JOIN_WAIT = Duration.ofSeconds(1);
    private static final Duration FALLBACK_CLEANUP_WAIT_STEP = Duration.ofMillis(200);
    private static final Duration FALLBACK_CLEANUP_MAX_WAIT = Duration.ofMinutes(5);
    private static final int MAX_STDERR_HEAD_BYTES = 4096;
    private static final int MAX_STDERR_TAIL_BYTES = 4096;
    private static final Pattern POSITIVE_DECIMAL_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)?$");
    private static final Pattern WINDOWS_CREATE_PROCESS_ERRNO = Pattern.compile("createprocess\\s+error=(\\d+)\\b");
    private static final Pattern UNIX_ERRNO = Pattern.compile("(?<![a-z0-9])error=(\\d+)\\b");
    private static final Set<Integer> UNIX_TOOL_UNAVAILABLE_ERRNOS = Set.of(2, 8, 13, 20);
    private static final Set<Integer> WINDOWS_TOOL_UNAVAILABLE_ERRNOS = Set.of(2, 3, 5, 193);

    @FunctionalInterface
    interface ProcessStarter {
        Process start(ProcessBuilder builder) throws IOException;
    }

    private final ObjectMapper json;
    private final String ffprobe;
    private final String ffmpeg;
    private final Path tempDirectory;
    private final Duration probeTimeout;
    private final Duration transcodeTimeout;
    private final Duration forceDestroyWait;
    private final ProcessStarter processStarter;

    @Autowired
    public FfmpegAudioPreprocessor(ObjectMapper json) {
        this(json, "ffprobe", "ffmpeg", Path.of(System.getProperty("java.io.tmpdir")));
    }

    FfmpegAudioPreprocessor(ObjectMapper json, String ffprobe, String ffmpeg, Path tempDirectory) {
        this(json, ffprobe, ffmpeg, tempDirectory, DEFAULT_PROBE_TIMEOUT, DEFAULT_TRANSCODE_TIMEOUT,
                FORCE_DESTROY_WAIT, ProcessBuilder::start);
    }

    FfmpegAudioPreprocessor(
            ObjectMapper json,
            String ffprobe,
            String ffmpeg,
            Path tempDirectory,
            Duration probeTimeout,
            Duration transcodeTimeout) {
        this(json, ffprobe, ffmpeg, tempDirectory, probeTimeout, transcodeTimeout,
                FORCE_DESTROY_WAIT, ProcessBuilder::start);
    }

    FfmpegAudioPreprocessor(
            ObjectMapper json,
            String ffprobe,
            String ffmpeg,
            Path tempDirectory,
            Duration probeTimeout,
            Duration transcodeTimeout,
            Duration forceDestroyWait,
            ProcessStarter processStarter) {
        this.json = Objects.requireNonNull(json, "json must not be null");
        this.ffprobe = Objects.requireNonNull(ffprobe, "ffprobe must not be null");
        this.ffmpeg = Objects.requireNonNull(ffmpeg, "ffmpeg must not be null");
        this.tempDirectory = Objects.requireNonNull(tempDirectory, "tempDirectory must not be null");
        this.probeTimeout = Objects.requireNonNull(probeTimeout, "probeTimeout must not be null");
        this.transcodeTimeout = Objects.requireNonNull(transcodeTimeout, "transcodeTimeout must not be null");
        this.forceDestroyWait = Objects.requireNonNull(forceDestroyWait, "forceDestroyWait must not be null");
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter must not be null");
    }

    @Override
    public AudioProcessResult normalizeToMono16kMp3(Path inputFile) {
        if (inputFile == null) {
            throw new IllegalArgumentException("输入音频文件路径不能为空");
        }
        verifyReadableRegularFile(inputFile);

        String input = inputFile.toAbsolutePath().toString();
        var audio = probe(inputFile, input);
        if (audio.standard()) {
            return new AudioProcessResult(inputFile, audio.durationMs(), audio.channels(), false);
        }

        Path output = createTempFile("interview-normalized-", ".mp3", ffmpeg);
        boolean complete = false;
        AtomicBoolean cleanupDeferred = new AtomicBoolean(false);
        try {
            run(ffmpeg, List.of(ffmpeg, "-nostdin", "-v", "error", "-xerror", "-y", "-protocol_whitelist", "file",
                    "-format_whitelist", FORMATS, "-i", input, "-map", "0:a:0", "-map_metadata", "-1",
                    "-ac", "1", "-ar", "16000", "-c:a", "libmp3lame", output.toString()),
                    ProcessBuilder.Redirect.DISCARD, transcodeTimeout, inputFile, output, cleanupDeferred);
            if (readFileSize(output, ffmpeg) <= 0) {
                throw new InvalidAudioMediaException(ffmpeg, 0, "FFmpeg 输出文件为空，输入音频可能无效或已损坏");
            }
            complete = true;
            return new AudioProcessResult(output, audio.durationMs(), audio.channels(), true);
        } finally {
            if (!complete && !cleanupDeferred.get()) {
                deleteTempFileQuietly(output);
            }
        }
    }

    private void verifyReadableRegularFile(Path inputFile) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(inputFile, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) {
                throw new InvalidAudioMediaException("输入路径不是有效的音频文件");
            }
        } catch (NoSuchFileException ex) {
            throw new UncheckedIOException("输入音频文件不存在", ex);
        } catch (IOException ex) {
            throw new MediaProcessingException(
                    MediaProcessingException.FailureKind.TRANSIENT_IO,
                    null,
                    null,
                    "读取输入音频文件属性失败",
                    ex);
        }
    }

    private AudioInfo probe(Path inputFile, String input) {
        Path metadata = createTempFile("interview-probe-", ".json", ffprobe);
        AtomicBoolean cleanupDeferred = new AtomicBoolean(false);
        try {
            run(ffprobe, List.of(ffprobe, "-v", "error", "-protocol_whitelist", "file", "-format_whitelist", FORMATS,
                    "-select_streams", "a:0", "-show_entries",
                    "stream=codec_name,channels,sample_rate,duration:format=format_name,duration", "-of", "json", input),
                    ProcessBuilder.Redirect.to(metadata.toFile()), probeTimeout, inputFile, metadata, cleanupDeferred);
            JsonNode result = readProbeJson(metadata);
            if (result == null || !result.isObject()) {
                throw new InvalidAudioMediaException(ffprobe, 0, "音频元数据为空或格式异常");
            }
            JsonNode stream = result.path("streams").path(0);
            JsonNode format = result.path("format");
            int channels = stream.path("channels").asInt(0);
            if (stream.isMissingNode() || !stream.isObject() || channels < 1) {
                throw new InvalidAudioMediaException(ffprobe, 0, "音频文件缺少有效音频流");
            }
            Long duration = parseDurationMs(format.path("duration"));
            if (duration == null) {
                duration = parseDurationMs(stream.path("duration"));
            }
            if (duration == null || duration <= 0) {
                throw new InvalidAudioMediaException(ffprobe, 0, "音频文件时长缺失或无效");
            }
            boolean standard = channels == 1 && stream.path("sample_rate").asInt(0) == 16000
                    && "mp3".equals(stream.path("codec_name").asText())
                    && "mp3".equals(format.path("format_name").asText());
            return new AudioInfo(duration, channels, standard);
        } finally {
            if (!cleanupDeferred.get()) {
                deleteTempFileQuietly(metadata);
            }
        }
    }

    private Path createTempFile(String prefix, String suffix, String tool) {
        try {
            return Files.createTempFile(tempDirectory, prefix, suffix);
        } catch (IOException ex) {
            throw new MediaProcessingException(
                    MediaProcessingException.FailureKind.TRANSIENT_IO,
                    tool,
                    null,
                    "创建音频处理临时文件失败",
                    ex);
        }
    }

    private long readFileSize(Path path, String tool) {
        try {
            return Files.size(path);
        } catch (IOException ex) {
            throw new MediaProcessingException(
                    MediaProcessingException.FailureKind.TRANSIENT_IO,
                    tool,
                    null,
                    "读取转码输出文件大小失败",
                    ex);
        }
    }

    private JsonNode readProbeJson(Path metadata) {
        try {
            return json.readTree(metadata.toFile());
        } catch (JsonProcessingException ex) {
            throw new InvalidAudioMediaException(ffprobe, 0, "ffprobe 返回无效的媒体元数据", ex);
        } catch (IOException ex) {
            throw new MediaProcessingException(
                    MediaProcessingException.FailureKind.TRANSIENT_IO,
                    ffprobe,
                    null,
                    "读取 ffprobe 元数据临时文件失败",
                    ex);
        }
    }

    private static Long parseDurationMs(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String raw = node.asText("").trim();
        if (raw.isEmpty() || raw.length() > 32 || !POSITIVE_DECIMAL_PATTERN.matcher(raw).matches()) {
            return null;
        }
        try {
            long millis = new BigDecimal(raw)
                    .movePointRight(3)
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();
            return millis > 0 ? millis : null;
        } catch (ArithmeticException | NumberFormatException ex) {
            return null;
        }
    }

    private void run(
            String tool,
            List<String> command,
            ProcessBuilder.Redirect stdout,
            Duration timeout,
            Path inputFile,
            Path tempOutputFile,
            AtomicBoolean cleanupDeferred) {
        Process process = null;
        BoundedStreamDrainer stderrDrainer = null;
        Thread stderrThread = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command)
                    .redirectOutput(stdout)
                    .redirectError(ProcessBuilder.Redirect.PIPE);
            try {
                process = processStarter.start(builder);
            } catch (IOException ex) {
                if (isToolUnavailableError(ex)) {
                    throw new MediaProcessingException(
                            MediaProcessingException.FailureKind.TOOL_UNAVAILABLE,
                            tool,
                            null,
                            "音频处理工具不可用: " + tool,
                            ex);
                }
                throw new MediaProcessingException(
                        MediaProcessingException.FailureKind.TRANSIENT_IO,
                        tool,
                        null,
                        "启动音频处理进程失败: " + tool,
                        ex);
            }

            stderrDrainer = new BoundedStreamDrainer(
                    process.getErrorStream(), MAX_STDERR_HEAD_BYTES, MAX_STDERR_TAIL_BYTES);
            stderrThread = new Thread(stderrDrainer, "media-stderr-drain-" + tool);
            stderrThread.setDaemon(true);
            stderrThread.start();

            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new MediaProcessingException(
                        MediaProcessingException.FailureKind.TIMEOUT,
                        tool,
                        null,
                        tool + " 执行超时");
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                joinDrainerBounded(stderrThread, tool);
                String stderrDiagnostic = stderrDrainer.diagnosticText();
                throw classifyNonZeroExitCode(tool, exitCode, stderrDiagnostic, inputFile);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new MediaProcessingException(
                    MediaProcessingException.FailureKind.INTERRUPTED,
                    tool,
                    null,
                    "音频处理被中断: " + tool,
                    ex);
        } finally {
            if (process != null && process.isAlive()) {
                boolean stillAlive = terminateProcessTreeWithDeferredCleanup(process, tool, tempOutputFile);
                if (stillAlive) {
                    cleanupDeferred.set(true);
                }
            }
            if (stderrThread != null && stderrThread.isAlive()) {
                if (process != null) {
                    closeQuietly(process.getErrorStream());
                }
                joinDrainerBounded(stderrThread, tool);
                if (stderrThread.isAlive()) {
                    stderrThread.interrupt();
                }
            }
        }
    }

    private boolean terminateProcessTreeWithDeferredCleanup(
            Process process,
            String tool,
            Path tempOutputFile) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException ignored) {
            // Custom/mock Process implementations in unit tests may not support ProcessHandle descendants.
        }
        process.destroyForcibly();
        CompletableFuture<Process> exitFuture = process.onExit();
        try {
            exitFuture.copy()
                    .orTimeout(forceDestroyWait.toMillis(), TimeUnit.MILLISECONDS)
                    .join();
        } catch (RuntimeException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof TimeoutException) {
                log.warn("Forced termination timed out after {}ms; media subprocess is still alive: tool={}",
                        forceDestroyWait.toMillis(), tool);
            } else {
                log.warn("Waiting for forced media subprocess exit failed: tool={}, errorType={}",
                        tool, (cause != null ? cause : ex).getClass().getSimpleName());
            }
        }

        if (process.isAlive()) {
            if (tempOutputFile != null) {
                exitFuture.whenComplete((ignored, err) -> {
                    if (err != null) {
                        log.warn("Media subprocess exit future completed abnormally: tool={}, errorType={}",
                                tool, err.getClass().getSimpleName());
                    }
                    if (process.isAlive()) {
                        log.warn("Deferring temp cleanup to fallback exit monitor while subprocess is alive: tool={}, file={}",
                                tool, tempOutputFile.getFileName());
                        scheduleFallbackExitCleanup(process, tool, tempOutputFile);
                        return;
                    }
                    deleteTempFileQuietly(tempOutputFile);
                });
            }
            return true;
        }
        return false;
    }

    private static void scheduleFallbackExitCleanup(Process process, String tool, Path tempOutputFile) {
        Thread monitor = new Thread(() -> {
            long deadline = System.nanoTime() + FALLBACK_CLEANUP_MAX_WAIT.toNanos();
            try {
                while (process.isAlive() && System.nanoTime() < deadline) {
                    process.waitFor(FALLBACK_CLEANUP_WAIT_STEP.toMillis(), TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!process.isAlive()) {
                deleteTempFileQuietly(tempOutputFile);
            } else {
                log.warn("Fallback exit cleanup monitor timed out while subprocess remained alive: tool={}, file={}",
                        tool, tempOutputFile.getFileName());
            }
        }, "media-deferred-cleanup-" + tool);
        monitor.setDaemon(true);
        monitor.start();
    }

    private static void joinDrainerBounded(Thread drainerThread, String tool) {
        if (drainerThread == null) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            drainerThread.join(STDERR_DRAIN_JOIN_WAIT.toMillis());
            if (drainerThread.isAlive()) {
                log.warn("Bounded stderr drain thread did not finish within {}ms: tool={}",
                        STDERR_DRAIN_JOIN_WAIT.toMillis(), tool);
            }
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // Best-effort pipe unblock during forced shutdown.
        }
    }

    static RuntimeException classifyNonZeroExitCode(
            String tool,
            int exitCode,
            String stderrDiagnostic,
            Path inputFile) {
        String lower = stderrDiagnostic == null ? "" : stderrDiagnostic.toLowerCase(Locale.ROOT);
        boolean blankStderr = lower.isBlank();

        // 1. Missing binary or missing FFmpeg codec/encoder/option capability.
        if (exitCode == 126 || exitCode == 127 || hasToolCapabilityMissingSignature(lower)) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.TOOL_UNAVAILABLE,
                    tool,
                    exitCode,
                    "音频处理工具或编码器不可用: " + tool + "（退出码 " + exitCode + "）");
        }

        // 2. Fatal or resource-exhaustion signals (e.g., OOMKiller SIGKILL=137, SIGABRT=134, SIGSEGV=139).
        if (exitCode == 137) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.PROCESS_KILLED,
                    tool,
                    exitCode,
                    tool + " 进程被系统强杀（退出码 137，可能因内存不足）");
        }
        if (exitCode == 132 || exitCode == 134 || exitCode == 135 || exitCode == 136 || exitCode == 139) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.PROCESS_KILLED,
                    tool,
                    exitCode,
                    tool + " 进程异常终止（退出码 " + exitCode + "）");
        }

        // 3. Graceful termination signals: POSIX SIGINT(130)/SIGTERM(143) or FFmpeg's own signal exit code 255.
        //    Explicit termination evidence or clean empty-stderr 255 always takes precedence over I/O or media keywords.
        if (exitCode == 130
                || exitCode == 143
                || (exitCode == 255 && (blankStderr || hasSignalTerminationSignature(lower)))) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.INTERRUPTED,
                    tool,
                    exitCode,
                    tool + " 进程收到终止信号（退出码 " + exitCode + "）");
        }

        // 4. Transient runtime filesystem/disk/resource I/O errors reported by ffmpeg/ffprobe.
        if (hasTransientIoSignature(lower)) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.TRANSIENT_IO,
                    tool,
                    exitCode,
                    "音频处理遇到磁盘或文件系统 I/O 错误（" + tool + " 退出码 " + exitCode + "）");
        }

        // 5. Input file disappeared between pre-check and subprocess execution (TOCTOU) or local access/permission error.
        if (lower.contains("no such file or directory")) {
            if (inputFile != null && Files.notExists(inputFile)) {
                return new UncheckedIOException("输入音频文件不存在", new NoSuchFileException(inputFile.toString()));
            }
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.PROCESS_FAILED,
                    tool,
                    exitCode,
                    "音频处理无法访问输入文件（" + tool + " 退出码 " + exitCode + "）");
        }
        if (lower.contains("permission denied") || lower.contains("operation not permitted")) {
            return new MediaProcessingException(
                    MediaProcessingException.FailureKind.PROCESS_FAILED,
                    tool,
                    exitCode,
                    "音频处理访问文件权限不足（" + tool + " 退出码 " + exitCode + "）");
        }

        // 6. Deterministic corrupted, unsupported, or un-decodable media.
        if (hasInvalidMediaSignature(lower) || exitCode == 183) {
            return new InvalidAudioMediaException(
                    tool,
                    exitCode,
                    "音频文件损坏或格式不受支持（" + tool + " 退出码 " + exitCode + "）");
        }

        // 7. Unknown/unclassified non-zero exit: do NOT falsely label as corrupted media,
        //    and keep non-retryable to avoid blind 7x download amplification.
        log.warn("Unclassified media subprocess failure: tool={}, exitCode={}, diagnosticPresent={}",
                tool, exitCode, !blankStderr);
        return new MediaProcessingException(
                MediaProcessingException.FailureKind.PROCESS_FAILED,
                tool,
                exitCode,
                "音频处理执行失败（" + tool + " 退出码 " + exitCode + "）");
    }

    private static boolean hasToolCapabilityMissingSignature(String lower) {
        return lower.contains("unknown encoder")
                || lower.contains("encoder not found")
                || lower.contains("unknown decoder")
                || lower.contains("decoder not found")
                || lower.contains("unrecognized option")
                || lower.contains("option not found")
                || lower.contains("error while loading shared libraries");
    }

    private static boolean hasTransientIoSignature(String lower) {
        return lower.contains("no space left on device")
                || lower.contains("input/output error")
                || lower.contains("read-only file system")
                || lower.contains("disk quota exceeded")
                || lower.contains("too many open files")
                || lower.contains("resource temporarily unavailable")
                || lower.contains("cannot allocate memory")
                || lower.contains("broken pipe")
                || lower.contains("stale file handle");
    }

    private static boolean hasSignalTerminationSignature(String lower) {
        return lower.contains("received signal")
                || lower.contains("exiting normally")
                || lower.contains("immediate exit requested");
    }

    private static boolean hasInvalidMediaSignature(String lower) {
        return lower.contains("invalid data found when processing input")
                || lower.contains("format not on whitelist")
                || lower.contains("protocol not on whitelist")
                || lower.contains("corrupt input packet")
                || lower.contains("could not find codec parameters")
                || lower.contains("does not contain any stream")
                || lower.contains("matches no streams")
                || lower.contains("failed to read frame size")
                || lower.contains("moov atom not found")
                || lower.contains("header missing")
                || lower.contains("end of file")
                || lower.contains("error while decoding")
                || lower.contains("unsupported codec")
                || lower.contains("file ended prematurely")
                || (lower.contains("invalid argument")
                        && (lower.contains("failed to read frame")
                                || lower.contains("format not on whitelist")
                                || lower.contains("protocol not on whitelist")));
    }

    static boolean isToolUnavailableError(IOException ex) {
        boolean hasExecFailureContext = false;
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < 5) {
            String message = cursor.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("too many open files")
                        || lower.contains("no space left on device")
                        || lower.contains("cannot allocate memory")
                        || lower.contains("resource temporarily unavailable")) {
                    return false;
                }
                if (lower.contains("cannot run program") || lower.contains("createprocess")) {
                    hasExecFailureContext = true;
                }
            }
            Throwable next = cursor.getCause();
            if (next == cursor) {
                break;
            }
            cursor = next;
            depth++;
        }
        if (!hasExecFailureContext) {
            return false;
        }

        cursor = ex;
        depth = 0;
        while (cursor != null && depth < 5) {
            String message = cursor.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                Matcher winMatcher = WINDOWS_CREATE_PROCESS_ERRNO.matcher(lower);
                if (winMatcher.find()) {
                    return WINDOWS_TOOL_UNAVAILABLE_ERRNOS.contains(parseErrno(winMatcher.group(1)));
                }
                Matcher unixMatcher = UNIX_ERRNO.matcher(lower);
                if (unixMatcher.find()) {
                    return UNIX_TOOL_UNAVAILABLE_ERRNOS.contains(parseErrno(unixMatcher.group(1)));
                }
                if (lower.contains("no such file or directory")
                        || lower.contains("permission denied")
                        || lower.contains("exec format error")
                        || lower.contains("not a directory")
                        || lower.contains("cannot find the file")
                        || lower.contains("access is denied")) {
                    return true;
                }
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

    private static int parseErrno(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    static void deleteTempFileQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Failed to clean up media temporary file: file={}, errorType={}",
                    path.getFileName(), ex.getClass().getSimpleName());
        }
    }

    /**
     * Continuously drains a subprocess stream while keeping only bounded head+tail bytes in memory.
     * Prevents both OS pipe deadlocks and unbounded disk/RAM growth on noisy subprocesses.
     */
    static final class BoundedStreamDrainer implements Runnable {
        private final InputStream source;
        private final int maxHeadBytes;
        private final int maxTailBytes;
        private final ByteArrayOutputStream head;
        private final byte[] tailRing;
        private int tailWritePos = 0;
        private int tailCount = 0;
        private long totalBytesRead = 0;

        BoundedStreamDrainer(InputStream source, int maxHeadBytes, int maxTailBytes) {
            this.source = source;
            this.maxHeadBytes = maxHeadBytes;
            this.maxTailBytes = maxTailBytes;
            this.head = new ByteArrayOutputStream(Math.min(maxHeadBytes, 1024));
            this.tailRing = new byte[maxTailBytes];
        }

        @Override
        public void run() {
            if (source == null) {
                return;
            }
            byte[] buf = new byte[2048];
            try (InputStream in = source) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    record(buf, read);
                }
            } catch (IOException ignored) {
                // Pipe closed during forced termination or EOF; keep bytes collected so far.
            }
        }

        private synchronized void record(byte[] buf, int length) {
            totalBytesRead += length;
            int offset = 0;
            int headRemaining = maxHeadBytes - head.size();
            if (headRemaining > 0) {
                int toHead = Math.min(headRemaining, length);
                head.write(buf, 0, toHead);
                offset += toHead;
            }
            if (offset < length && maxTailBytes > 0) {
                int remaining = length - offset;
                if (remaining >= maxTailBytes) {
                    System.arraycopy(buf, length - maxTailBytes, tailRing, 0, maxTailBytes);
                    tailWritePos = 0;
                    tailCount = maxTailBytes;
                } else {
                    for (int i = offset; i < length; i++) {
                        tailRing[tailWritePos] = buf[i];
                        tailWritePos = (tailWritePos + 1) % maxTailBytes;
                        if (tailCount < maxTailBytes) {
                            tailCount++;
                        }
                    }
                }
            }
        }

        synchronized String diagnosticText() {
            if (tailCount == 0) {
                return head.toString(StandardCharsets.UTF_8);
            }
            byte[] orderedTail = new byte[tailCount];
            int start = (tailWritePos - tailCount + maxTailBytes) % maxTailBytes;
            int firstPart = Math.min(tailCount, maxTailBytes - start);
            System.arraycopy(tailRing, start, orderedTail, 0, firstPart);
            if (firstPart < tailCount) {
                System.arraycopy(tailRing, 0, orderedTail, firstPart, tailCount - firstPart);
            }
            boolean truncated = totalBytesRead > (long) maxHeadBytes + maxTailBytes;
            if (!truncated) {
                byte[] headBytes = head.toByteArray();
                byte[] combined = new byte[headBytes.length + orderedTail.length];
                System.arraycopy(headBytes, 0, combined, 0, headBytes.length);
                System.arraycopy(orderedTail, 0, combined, headBytes.length, orderedTail.length);
                return new String(combined, StandardCharsets.UTF_8);
            }
            return head.toString(StandardCharsets.UTF_8) + "\n" + new String(orderedTail, StandardCharsets.UTF_8);
        }

        synchronized long totalBytesRead() {
            return totalBytesRead;
        }
    }

    private record AudioInfo(long durationMs, int channels, boolean standard) {}
}
