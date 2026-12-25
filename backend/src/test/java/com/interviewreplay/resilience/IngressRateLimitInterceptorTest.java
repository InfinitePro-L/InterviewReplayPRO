package com.interviewreplay.resilience;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.GlobalExceptionHandler;
import com.interviewreplay.config.AnalysisRateLimitProperties;
import com.interviewreplay.config.WebConfig;
import com.interviewreplay.controller.AnalysisJobController;
import com.interviewreplay.controller.AudioController;
import com.interviewreplay.entity.dto.AnalysisStatusView;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.entity.dto.SignedPartUrl;
import com.interviewreplay.service.AnalysisPipelineService;
import com.interviewreplay.service.AudioService;
import com.interviewreplay.service.MultipartAudioUploadService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = IngressRateLimitInterceptorTest.Config.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "analysis.rate-limit.enabled=true",
        "analysis.rate-limit.key-prefix=rl",
        "analysis.rate-limit.ingress.capacity=10",
        "analysis.rate-limit.ingress.refill-tokens-per-second=2.0",
        "analysis.rate-limit.ingress.upload-capacity=30",
        "analysis.rate-limit.ingress.upload-refill-tokens-per-second=5.0"
})
class IngressRateLimitInterceptorTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @EnableConfigurationProperties(AnalysisRateLimitProperties.class)
    @Import({
            GlobalExceptionHandler.class,
            WebConfig.class,
            IngressRateLimitInterceptor.class,
            AudioController.class,
            AnalysisJobController.class
    })
    static class Config {
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private TokenBucketRateLimiter rateLimiter;
    @MockitoBean
    private AudioService audioService;
    @MockitoBean
    private MultipartAudioUploadService multipartAudioUploadService;
    @MockitoBean
    private AnalysisPipelineService analysisPipelineService;

    @BeforeEach
    void setUp() {
        reset(rateLimiter, audioService, multipartAudioUploadService, analysisPipelineService);
    }

    @Test
    void returns429WithCode42901OnAllFourJobSubmissionEndpointsWhenLimited() throws Exception {
        when(rateLimiter.tryAcquire(eq("rl:ingress:user:1"), eq(10.0), eq(2.0))).thenReturn(false);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2});
        mvc.perform(multipart("/api/v1/interviews/10/audio").file(file))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        mvc.perform(post("/api/v1/interviews/10/audio/multipart/up-1/complete"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        mvc.perform(post("/api/v1/interviews/10/jobs/retry"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        mvc.perform(post("/api/v1/interviews/10/jobs/extract-qa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmedOverwrite\":true}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        verifyNoInteractions(audioService, multipartAudioUploadService, analysisPipelineService);
    }

    @Test
    void allowsSubmissionEndpointsWhenBucketHasTokens() throws Exception {
        when(rateLimiter.tryAcquire(eq("rl:ingress:user:1"), eq(10.0), eq(2.0))).thenReturn(true);
        when(analysisPipelineService.extractQa(10L, true))
                .thenReturn(new JobAccepted(99L, AnalysisStatus.EXTRACTING));

        mvc.perform(post("/api/v1/interviews/10/jobs/extract-qa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmedOverwrite\":true}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.jobId").value(99));

        verify(rateLimiter).tryAcquire("rl:ingress:user:1", 10.0, 2.0);
    }

    @Test
    void doesNotRateLimitStatusPolling() throws Exception {
        when(rateLimiter.tryAcquire(anyString(), anyDouble(), anyDouble())).thenReturn(false);
        when(analysisPipelineService.getAnalysisStatus(10L)).thenReturn(new AnalysisStatusView(
                10L, AnalysisStatus.TRANSCODING, null, 0, 0, 0, false, null));

        mvc.perform(get("/api/v1/interviews/10/analysis-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verifyNoInteractions(rateLimiter);
    }

    @Test
    void ignoresForgedUserIdHeaderAndPinsSingleUserSubject() throws Exception {
        // C-12: forged X-User-Id cannot switch bucket key or bypass single-user rate limiting.
        when(rateLimiter.tryAcquire(eq("rl:ingress:user:1"), eq(10.0), eq(2.0))).thenReturn(false);
        when(rateLimiter.tryAcquire(eq("rl:ingress:upload:user:1"), eq(30.0), eq(5.0))).thenReturn(false);

        mvc.perform(post("/api/v1/interviews/10/jobs/retry")
                        .header("X-User-Id", "999999"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        mvc.perform(post("/api/v1/interviews/10/audio/multipart/up-1/sign-parts")
                        .header("X-User-Id", "888888")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partNumbers\":[1]}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        verify(rateLimiter).tryAcquire("rl:ingress:user:1", 10.0, 2.0);
        verify(rateLimiter).tryAcquire("rl:ingress:upload:user:1", 30.0, 5.0);
        verifyNoInteractions(analysisPipelineService, multipartAudioUploadService);
    }

    @Test
    void uploadSignBucketAccommodatesMax2GiBUploadAndResignsThenLimitsOverflow() throws Exception {
        // C-12: 2 GiB / 5 MiB = 410 parts = 1 init + 5 sign-parts batches (6 tokens) + 10 re-signs (16 <= 30)
        // all succeed under rl:ingress:upload:user:1 (capacity=30, refill=5/s), then 31st burst request gets 429.
        AtomicInteger remaining = new AtomicInteger(30);
        when(rateLimiter.tryAcquire(eq("rl:ingress:upload:user:1"), eq(30.0), eq(5.0)))
                .thenAnswer(inv -> remaining.getAndDecrement() > 0);
        when(multipartAudioUploadService.init(eq(10L), any())).thenReturn(new MultipartInitResponse(
                "up-2gib",
                "interviews/10/original/big.mp3",
                5 * 1024 * 1024,
                410,
                false,
                OffsetDateTime.parse("2026-12-07T12:00:00Z"),
                List.of()));
        when(multipartAudioUploadService.signParts(eq(10L), eq("up-2gib"), any())).thenReturn(new SignPartsResponse(
                OffsetDateTime.parse("2026-12-07T12:00:00Z"),
                List.of(new SignedPartUrl(1, "https://oss.example/part1"))));

        // 1 init
        mvc.perform(post("/api/v1/interviews/10/audio/multipart/init")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fileName\":\"big.mp3\",\"fileSize\":2147483648,\"fileMd5\":\"0123456789abcdef0123456789abcdef\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        // 5 initial batches + 10 single-part 403 re-signs + 14 extra burst calls = 29 sign-parts calls (total 30)
        for (int i = 0; i < 29; i++) {
            mvc.perform(post("/api/v1/interviews/10/audio/multipart/up-2gib/sign-parts")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"partNumbers\":[1]}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
        }

        // 31st request exhausts upload bucket -> 42901
        mvc.perform(post("/api/v1/interviews/10/audio/multipart/up-2gib/sign-parts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partNumbers\":[2]}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));
    }
}
