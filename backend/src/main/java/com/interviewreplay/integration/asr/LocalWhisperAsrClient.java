package com.interviewreplay.integration.asr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.config.WhisperProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 本地 Whisper 转写实现：把预签名音频 URL 交给本地 whisper_server.py 转写。
 * 不依赖公网可访问的音频地址，离线也能跑。
 * 通过 interview-replay.asr.type=whisper 切换。
 */
@Service
@ConditionalOnProperty(name = "interview-replay.asr.type", havingValue = "whisper")
public class LocalWhisperAsrClient implements AsrClient {
    private final RestClient http;
    private final ObjectMapper json;
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "local-whisper");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, AsrTaskResult> results = new ConcurrentHashMap<>();

    @Autowired
    public LocalWhisperAsrClient(WhisperProperties properties, ObjectMapper json) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofMinutes(30));
        this.http = RestClient.builder().requestFactory(factory).baseUrl(properties.getBaseUrl()).build();
        this.json = json;
    }

    @Override
    public String submitTask(String audioPresignedUrl) {
        String taskId = "local-" + UUID.randomUUID();
        results.put(taskId, new AsrTaskResult(AsrTaskStatus.RUNNING, List.of(), null));
        pool.submit(() -> {
            try {
                byte[] raw = http.post().uri("/transcribe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("url", audioPresignedUrl))
                        .retrieve().body(byte[].class);
                JsonNode root = json.readTree(raw);
                List<AsrSegment> segments = new ArrayList<>();
                int seq = 1;
                for (JsonNode node : root.path("segments")) {
                    String text = node.path("text").asText("");
                    if (text.isBlank()) {
                        continue;
                    }
                    segments.add(new AsrSegment(seq++, "0",
                            node.path("startMs").asLong(), node.path("endMs").asLong(), text));
                }
                results.put(taskId, new AsrTaskResult(AsrTaskStatus.SUCCEEDED, List.copyOf(segments), null));
            } catch (Exception ex) {
                results.put(taskId, new AsrTaskResult(AsrTaskStatus.FAILED, List.of(),
                        "本地 Whisper 转写失败: " + ex.getMessage()));
            }
        });
        return taskId;
    }

    @Override
    public AsrTaskResult queryTask(String externalTaskId) {
        AsrTaskResult result = results.get(externalTaskId);
        if (result == null) {
            return new AsrTaskResult(AsrTaskStatus.FAILED, List.of(), "未知的本地转写任务");
        }
        return result;
    }
}
