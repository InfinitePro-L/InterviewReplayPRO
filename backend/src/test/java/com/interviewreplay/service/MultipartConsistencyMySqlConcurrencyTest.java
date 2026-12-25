package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.MultipartInitRequest;
import com.interviewreplay.entity.dto.SignPartsRequest;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.UploadedPartInfo;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import com.interviewreplay.pipeline.AnalysisRecoveryRunner;
import com.interviewreplay.pipeline.MyBatisPipelineStore;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deterministic real MySQL 8 InnoDB concurrency & recovery tests for multipart consistency.
 *
 * <p>During parallel offline development without local MySQL, tests are skipped via Assumptions.
 * During serial integration gating, pass {@code -Drequire.mysql.tests=true} (or env
 * {@code REQUIRE_MYSQL_TESTS=true}) so unreachable MySQL fails loudly instead of skipping.
 */
class MultipartConsistencyMySqlConcurrencyTest {

    private static final String VALID_MD5 = "d41d8cd98f00b204e9800998ecf8427e";
    private static final String PREEXISTING_MD5 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final int PART_SIZE = 5 * 1024 * 1024;

    private static HikariDataSource dataSource;
    private static PlatformTransactionManager txManager;
    private static InterviewRecordMapper interviewRecordMapper;
    private static AnalysisJobMapper analysisJobMapper;
    private static AudioUploadSessionMapper sessionMapper;
    private static MyBatisPipelineStore pipelineStore;
    private static boolean mysqlAvailable = false;
    private static String mysqlUnavailableReason = "";

    @BeforeAll
    static void setUpDatabase() throws Exception {
        Map<String, String> env = loadDotEnv();
        String host = resolve("MYSQL_HOST", env, "127.0.0.1");
        String port = resolve("MYSQL_PORT", env, "3306");
        String database = resolve("MYSQL_DATABASE", env, "interview_replay");
        String username = resolve("MYSQL_USERNAME", env, "root");
        String password = resolve("MYSQL_PASSWORD", env, "");

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai"
                + "&connectTimeout=2000&socketTimeout=5000");
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(20);
        config.setConnectionTimeout(3000);

        try {
            dataSource = new HikariDataSource(config);
            try (Connection ignored = dataSource.getConnection()) {
                mysqlAvailable = true;
            }
        } catch (Exception ex) {
            if (dataSource != null) {
                dataSource.close();
                dataSource = null;
            }
            mysqlAvailable = false;
            mysqlUnavailableReason = ex.getMessage();
            return;
        }

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setTransactionFactory(new SpringManagedTransactionFactory());
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(InterviewRecordMapper.class);
        configuration.addMapper(AnalysisJobMapper.class);
        configuration.addMapper(AudioUploadSessionMapper.class);
        factoryBean.setConfiguration(configuration);

        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        SqlSessionTemplate sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);
        interviewRecordMapper = sqlSessionTemplate.getMapper(InterviewRecordMapper.class);
        analysisJobMapper = sqlSessionTemplate.getMapper(AnalysisJobMapper.class);
        sessionMapper = sqlSessionTemplate.getMapper(AudioUploadSessionMapper.class);
        txManager = new DataSourceTransactionManager(dataSource);
        pipelineStore = new MyBatisPipelineStore(interviewRecordMapper, analysisJobMapper, null, null);
    }

    @AfterAll
    static void tearDownDatabase() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void deterministicRaceLegacyWinsClearsPreexistingMd5AndMultipartDeletesLosingObject() throws Exception {
        assumeOrRequireMysql();

        // Pre-populate a non-null audio_md5 to prove legacy winner genuinely clears it to NULL in MySQL.
        Long interviewId = insertTestInterview(AnalysisStatus.PENDING, null, PREEXISTING_MD5, false);
        String uploadId = "up-det-legacy-" + UUID.randomUUID();
        String multipartKey = "interviews/" + interviewId + "/original/multipart.mp3";
        insertSession(interviewId, uploadId, multipartKey, UploadSessionStatus.UPLOADING,
                LocalDateTime.now().plusHours(1), LocalDateTime.now());

        Set<String> ossObjects = ConcurrentHashMap.newKeySet();
        CountDownLatch multipartMerged = new CountDownLatch(1);
        CountDownLatch legacyBound = new CountDownLatch(1);
        AtomicReference<String> legacyKeyRef = new AtomicReference<>();

        AudioStorageService storage = mock(AudioStorageService.class);
        doAnswer(inv -> {
            String key = inv.getArgument(0);
            legacyKeyRef.set(key);
            ossObjects.add(key);
            return null;
        }).when(storage).upload(anyString(), any(), anyLong(), anyString());
        when(storage.listUploadedParts(multipartKey, uploadId))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));
        doAnswer(inv -> {
            ossObjects.add(inv.getArgument(0));
            multipartMerged.countDown();
            // Hold multipart after OSS merge until legacy upload completes DB binding
            assertThat(legacyBound.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(storage).completeMultipartUpload(anyString(), anyString(), any());
        doAnswer(inv -> {
            ossObjects.remove(inv.getArgument(0));
            return null;
        }).when(storage).deleteIfExists(anyString());
        when(storage.doesObjectExist(anyString())).thenAnswer(inv -> ossObjects.contains(inv.getArgument(0)));

        InterviewService interviewService = mock(InterviewService.class);
        when(interviewService.requireActiveInterview(interviewId))
                .thenAnswer(inv -> interviewRecordMapper.selectById(interviewId));
        AnalysisDispatcher dispatcher = mock(AnalysisDispatcher.class);
        when(dispatcher.dispatchTranscribeAndProofread(interviewId)).thenReturn(5101L);

        OssProperties ossProperties = defaultOssProperties();
        AudioService audioService = new AudioService(
                interviewService, interviewRecordMapper, storage, dispatcher, ossProperties);
        MultipartAudioUploadService multipartService = new MultipartAudioUploadService(
                interviewService, interviewRecordMapper, analysisJobMapper, sessionMapper,
                storage, dispatcher, ossProperties, txManager);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> multipartFuture = pool.submit(() -> assertThatThrownBy(() -> multipartService.complete(interviewId, uploadId))
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE));

            assertThat(multipartMerged.await(10, TimeUnit.SECONDS)).isTrue();

            MockMultipartFile file = new MockMultipartFile("file", "legacy.mp3", "audio/mpeg", new byte[] {1, 2, 3});
            audioService.uploadAudio(interviewId, file);
            legacyBound.countDown();

            multipartFuture.get(10, TimeUnit.SECONDS);

            InterviewRecord finalRecord = interviewRecordMapper.selectById(interviewId);
            assertThat(finalRecord.getOriginalAudioKey()).isEqualTo(legacyKeyRef.get());
            assertThat(finalRecord.getAudioMd5()).isNull();
            assertThat(sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId).getStatus())
                    .isEqualTo(UploadSessionStatus.ABORTED);
            assertThat(ossObjects).containsExactly(legacyKeyRef.get());
        } finally {
            pool.shutdownNow();
            cleanupInterview(interviewId);
        }
    }

    @Test
    void deterministicRaceMultipartWinsPreservesMd5AndLegacyDeletesLosingObject() throws Exception {
        assumeOrRequireMysql();

        Long interviewId = insertTestInterview(AnalysisStatus.PENDING, null, null, false);
        String uploadId = "up-det-mp-" + UUID.randomUUID();
        String multipartKey = "interviews/" + interviewId + "/original/multipart-win.mp3";
        insertSession(interviewId, uploadId, multipartKey, UploadSessionStatus.UPLOADING,
                LocalDateTime.now().plusHours(1), LocalDateTime.now());

        Set<String> ossObjects = ConcurrentHashMap.newKeySet();
        CountDownLatch legacyUploaded = new CountDownLatch(1);
        CountDownLatch multipartBound = new CountDownLatch(1);

        AudioStorageService storage = mock(AudioStorageService.class);
        doAnswer(inv -> {
            ossObjects.add(inv.getArgument(0));
            legacyUploaded.countDown();
            // Hold legacy upload right after PUT until multipart finishes DB binding
            assertThat(multipartBound.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(storage).upload(anyString(), any(), anyLong(), anyString());
        when(storage.listUploadedParts(multipartKey, uploadId))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));
        doAnswer(inv -> {
            ossObjects.add(inv.getArgument(0));
            return null;
        }).when(storage).completeMultipartUpload(anyString(), anyString(), any());
        doAnswer(inv -> {
            ossObjects.remove(inv.getArgument(0));
            return null;
        }).when(storage).deleteIfExists(anyString());

        InterviewService interviewService = mock(InterviewService.class);
        when(interviewService.requireActiveInterview(interviewId))
                .thenAnswer(inv -> interviewRecordMapper.selectById(interviewId));
        AnalysisDispatcher dispatcher = mock(AnalysisDispatcher.class);
        when(dispatcher.dispatchTranscribeAndProofread(interviewId)).thenReturn(5102L);

        OssProperties ossProperties = defaultOssProperties();
        AudioService audioService = new AudioService(
                interviewService, interviewRecordMapper, storage, dispatcher, ossProperties);
        MultipartAudioUploadService multipartService = new MultipartAudioUploadService(
                interviewService, interviewRecordMapper, analysisJobMapper, sessionMapper,
                storage, dispatcher, ossProperties, txManager);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> legacyFuture = pool.submit(() -> {
                MockMultipartFile file = new MockMultipartFile("file", "legacy.mp3", "audio/mpeg", new byte[] {1, 2, 3});
                assertThatThrownBy(() -> audioService.uploadAudio(interviewId, file))
                        .isInstanceOf(BusinessException.class)
                        .extracting(ex -> ((BusinessException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.INVALID_STATE);
            });

            assertThat(legacyUploaded.await(10, TimeUnit.SECONDS)).isTrue();
            multipartService.complete(interviewId, uploadId);
            multipartBound.countDown();

            legacyFuture.get(10, TimeUnit.SECONDS);

            InterviewRecord finalRecord = interviewRecordMapper.selectById(interviewId);
            assertThat(finalRecord.getOriginalAudioKey()).isEqualTo(multipartKey);
            assertThat(finalRecord.getAudioMd5()).isEqualTo(VALID_MD5);
            assertThat(sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId).getStatus())
                    .isEqualTo(UploadSessionStatus.COMPLETED);
            assertThat(ossObjects).containsExactly(multipartKey);
        } finally {
            pool.shutdownNow();
            cleanupInterview(interviewId);
        }
    }

    @Test
    void markCompletedZeroRollsBackInterviewRecordBindingInRealMySqlTransaction() {
        assumeOrRequireMysql();

        Long interviewId = insertTestInterview(AnalysisStatus.PENDING, null, null, false);
        String uploadId = "up-rollback-" + UUID.randomUUID();
        String objectKey = "interviews/" + interviewId + "/original/rollback.mp3";
        insertSession(interviewId, uploadId, objectKey, UploadSessionStatus.UPLOADING,
                LocalDateTime.now().plusHours(1), LocalDateTime.now());

        Set<String> ossObjects = ConcurrentHashMap.newKeySet();
        AudioStorageService storage = mock(AudioStorageService.class);
        when(storage.listUploadedParts(objectKey, uploadId))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));
        doAnswer(inv -> {
            ossObjects.add(inv.getArgument(0));
            return null;
        }).when(storage).completeMultipartUpload(anyString(), anyString(), any());
        doAnswer(inv -> {
            ossObjects.remove(inv.getArgument(0));
            return null;
        }).when(storage).deleteIfExists(anyString());

        // Intercept markCompleted in a REQUIRES_NEW transaction to flip session -> ABORTED first,
        // forcing the real SQL markCompleted() to return 0 AFTER interview_record was updated in the outer tx.
        TransactionTemplate requiresNewTx = new TransactionTemplate(txManager);
        requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        AtomicBoolean injectedAbort = new AtomicBoolean(false);
        AudioUploadSessionMapper interceptingMapper = (AudioUploadSessionMapper) Proxy.newProxyInstance(
                AudioUploadSessionMapper.class.getClassLoader(),
                new Class<?>[] {AudioUploadSessionMapper.class},
                (proxy, method, args) -> {
                    if ("markCompleted".equals(method.getName()) && injectedAbort.compareAndSet(false, true)) {
                        requiresNewTx.executeWithoutResult(status -> sessionMapper.compareAndSetStatus(
                                uploadId, UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED));
                    }
                    return method.invoke(sessionMapper, args);
                });

        InterviewService interviewService = mock(InterviewService.class);
        when(interviewService.requireActiveInterview(interviewId))
                .thenAnswer(inv -> interviewRecordMapper.selectById(interviewId));
        AnalysisDispatcher dispatcher = mock(AnalysisDispatcher.class);

        MultipartAudioUploadService service = new MultipartAudioUploadService(
                interviewService, interviewRecordMapper, analysisJobMapper, interceptingMapper,
                storage, dispatcher, defaultOssProperties(), txManager);

        try {
            assertThatThrownBy(() -> service.complete(interviewId, uploadId))
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE);

            // Re-read in independent query: interview_record binding MUST have rolled back cleanly!
            InterviewRecord after = interviewRecordMapper.selectById(interviewId);
            assertThat(after.getOriginalAudioKey()).isNull();
            assertThat(after.getAudioMd5()).isNull();
            assertThat(sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId).getStatus())
                    .isEqualTo(UploadSessionStatus.ABORTED);
            assertThat(ossObjects).doesNotContain(objectKey);
            verify(dispatcher, never()).dispatchTranscribeAndProofread(anyLong());
        } finally {
            cleanupInterview(interviewId);
        }
    }

    @Test
    void staleRecoveryCannotRollBackFreshCompletingAndExpiredClaimIsRejectedInRealMySql() {
        assumeOrRequireMysql();

        Long interviewId = insertTestInterview(AnalysisStatus.PENDING, null, null, false);
        String uploadId = "up-aba-mysql-" + UUID.randomUUID();
        String objectKey = "interviews/" + interviewId + "/original/aba.mp3";
        insertSession(interviewId, uploadId, objectKey, UploadSessionStatus.COMPLETING,
                LocalDateTime.now().plusHours(1), LocalDateTime.now().minusMinutes(5));

        try {
            // R2 rolls C1 (updated 5 min ago) back to UPLOADING via DB clock
            assertThat(sessionMapper.compareAndSetCompletingIfTimedOut(
                    uploadId, UploadSessionStatus.UPLOADING, 120L)).isEqualTo(1);
            // Fresh complete() claims UPLOADING -> C2 (checks expires_at > CURRENT_TIMESTAMP & refreshes updated_at)
            assertThat(sessionMapper.claimUploadingForCompleting(uploadId)).isEqualTo(1);
            // Stale R1 wakes up and tries timed-out rollback OR timed-out expire -> MUST return 0!
            assertThat(sessionMapper.compareAndSetCompletingIfTimedOut(
                    uploadId, UploadSessionStatus.UPLOADING, 120L)).isZero();
            assertThat(sessionMapper.expireTimedOutCompletingSession(uploadId, 120L)).isZero();
            assertThat(sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId).getStatus())
                    .isEqualTo(UploadSessionStatus.COMPLETING);

            // Within active timeout window, non-timed-out rollback succeeds
            assertThat(sessionMapper.compareAndSetCompletingIfNotTimedOut(
                    uploadId, UploadSessionStatus.UPLOADING, 120L)).isEqualTo(1);

            // P2-1: Once expires_at <= CURRENT_TIMESTAMP, claimUploadingForCompleting MUST return 0!
            sessionMapper.update(null, Wrappers.<AudioUploadSession>lambdaUpdate()
                    .eq(AudioUploadSession::getUploadId, uploadId)
                    .set(AudioUploadSession::getExpiresAt, LocalDateTime.now().minusSeconds(5)));
            assertThat(sessionMapper.claimUploadingForCompleting(uploadId)).isZero();
        } finally {
            cleanupInterview(interviewId);
        }
    }

    @Test
    void realCasFailureRaceInInitAndSignPartsNeverCallsAbortMultipartUpload() throws Exception {
        assumeOrRequireMysql();

        Long interviewId = insertTestInterview(AnalysisStatus.PENDING, null, null, false);
        String uploadId = "up-cas0-mysql-" + UUID.randomUUID();
        String objectKey = "interviews/" + interviewId + "/original/cas0.mp3";
        insertSession(interviewId, uploadId, objectKey, UploadSessionStatus.UPLOADING,
                LocalDateTime.now().minusMinutes(1), LocalDateTime.now().minusMinutes(5));

        AtomicInteger abortCount = new AtomicInteger();
        AtomicInteger casAttemptCount = new AtomicInteger();
        AtomicInteger casZeroCount = new AtomicInteger();

        AudioStorageService storage = mock(AudioStorageService.class);
        doAnswer(inv -> {
            abortCount.incrementAndGet();
            return null;
        }).when(storage).abortMultipartUpload(anyString(), anyString());

        // Proxy pauses right AFTER init/signParts reads UPLOADING, lets complete() flip UPLOADING->COMPLETING in MySQL,
        // then resumes so compareAndSetStatus(UPLOADING -> EXPIRED/ABORTED) genuinely executes and returns 0!
        AtomicBoolean flipBeforeNextCas = new AtomicBoolean(false);
        AudioUploadSessionMapper raceProxy = (AudioUploadSessionMapper) Proxy.newProxyInstance(
                AudioUploadSessionMapper.class.getClassLoader(),
                new Class<?>[] {AudioUploadSessionMapper.class},
                (proxy, method, args) -> {
                    if ("compareAndSetStatus".equals(method.getName())
                            && args[1] == UploadSessionStatus.UPLOADING
                            && (args[2] == UploadSessionStatus.EXPIRED || args[2] == UploadSessionStatus.ABORTED)) {
                        casAttemptCount.incrementAndGet();
                        if (flipBeforeNextCas.compareAndSet(true, false)) {
                            int claimed = sessionMapper.compareAndSetStatus(
                                    uploadId, UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING);
                            assertThat(claimed).isEqualTo(1);
                        }
                        int result = (int) method.invoke(sessionMapper, args);
                        if (result == 0) {
                            casZeroCount.incrementAndGet();
                        }
                        return result;
                    }
                    return method.invoke(sessionMapper, args);
                });

        InterviewService interviewService = mock(InterviewService.class);
        when(interviewService.requireActiveInterview(interviewId))
                .thenAnswer(inv -> interviewRecordMapper.selectById(interviewId));
        MultipartAudioUploadService service = new MultipartAudioUploadService(
                interviewService, interviewRecordMapper, analysisJobMapper, raceProxy,
                storage, mock(AnalysisDispatcher.class), defaultOssProperties(), txManager);

        try {
            // 1) Expired init() reads UPLOADING -> concurrent complete() flips to COMPLETING -> CAS U->E returns 0
            flipBeforeNextCas.set(true);
            assertThatThrownBy(() -> service.init(
                    interviewId, new MultipartInitRequest("same.mp3", (long) PART_SIZE, VALID_MD5, "audio/mpeg")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("合并")
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE);

            // Reset to non-expired UPLOADING for file-switch race (CAS U->A returns 0)
            sessionMapper.update(null, Wrappers.<AudioUploadSession>lambdaUpdate()
                    .eq(AudioUploadSession::getUploadId, uploadId)
                    .set(AudioUploadSession::getStatus, UploadSessionStatus.UPLOADING)
                    .set(AudioUploadSession::getExpiresAt, LocalDateTime.now().plusHours(1)));
            flipBeforeNextCas.set(true);
            String differentMd5 = "22222222222222222222222222222222";
            assertThatThrownBy(() -> service.init(
                    interviewId, new MultipartInitRequest("other.mp3", (long) PART_SIZE, differentMd5, "audio/mpeg")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("合并")
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE);

            // Reset to expired UPLOADING for signParts() race (CAS U->E returns 0)
            sessionMapper.update(null, Wrappers.<AudioUploadSession>lambdaUpdate()
                    .eq(AudioUploadSession::getUploadId, uploadId)
                    .set(AudioUploadSession::getStatus, UploadSessionStatus.UPLOADING)
                    .set(AudioUploadSession::getExpiresAt, LocalDateTime.now().minusMinutes(1)));
            flipBeforeNextCas.set(true);
            assertThatThrownBy(() -> service.signParts(interviewId, uploadId, new SignPartsRequest(List.of(1))))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("合并")
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE);

            assertThat(casAttemptCount.get()).isEqualTo(3);
            assertThat(casZeroCount.get()).isEqualTo(3);
            assertThat(abortCount.get()).isZero();
        } finally {
            cleanupInterview(interviewId);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void recoverPendingInterviewsWithAudioRespectsGracePeriodAndSkipsExistingJobsInRealMySql() {
        assumeOrRequireMysql();

        Long eligibleOldId = insertTestInterview(AnalysisStatus.PENDING, "interviews/test/original/old.mp3", null, false);
        interviewRecordMapper.update(null, Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, eligibleOldId)
                .set(InterviewRecord::getUpdatedAt, LocalDateTime.now().minusMinutes(2)));

        Long freshWithinGraceId = insertTestInterview(AnalysisStatus.PENDING, "interviews/test/original/fresh.mp3", null, false);
        Long withExistingJobId = insertTestInterview(AnalysisStatus.PENDING, "interviews/test/original/hasjob.mp3", null, false);
        interviewRecordMapper.update(null, Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, withExistingJobId)
                .set(InterviewRecord::getUpdatedAt, LocalDateTime.now().minusMinutes(2)));
        AnalysisJob historicalJob = new AnalysisJob();
        historicalJob.setInterviewId(withExistingJobId);
        historicalJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        historicalJob.setStatus(JobStatus.FAILED);
        historicalJob.setCurrentStage(JobStage.TRANSCODING);
        historicalJob.setMqSendStatus(MqSendStatus.SENT);
        historicalJob.setExecutionVersion(1);
        historicalJob.setRecoveryCount(0);
        analysisJobMapper.insert(historicalJob);

        Long failedId = insertTestInterview(AnalysisStatus.TRANSCRIBE_FAILED, "interviews/test/original/failed.mp3", null, false);
        Long deletedId = insertTestInterview(AnalysisStatus.PENDING, "interviews/test/original/deleted.mp3", null, true);

        List<Long> dispatchedIds = new CopyOnWriteArrayList<>();
        AnalysisDispatcher dispatcher = mock(AnalysisDispatcher.class);
        when(dispatcher.dispatchTranscribeAndProofreadIfPending(anyLong())).thenAnswer(inv -> {
            dispatchedIds.add(inv.getArgument(0));
            return 8001L;
        });

        ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
        when(recordMapperProvider.getIfAvailable()).thenReturn(interviewRecordMapper);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                pipelineStore,
                dispatcher,
                txManager,
                null,
                null,
                null,
                recordMapperProvider,
                "rocketmq",
                30L);

        try {
            runner.recoverPendingInterviewsWithAudio();
            assertThat(dispatchedIds)
                    .contains(eligibleOldId)
                    .doesNotContain(freshWithinGraceId, withExistingJobId, failedId, deletedId);
        } finally {
            analysisJobMapper.deleteById(historicalJob.getId());
            cleanupInterview(eligibleOldId);
            cleanupInterview(freshWithinGraceId);
            cleanupInterview(withExistingJobId);
            cleanupInterview(failedId);
            cleanupInterview(deletedId);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void recoverPendingInterviewsNeverStarves101stRecordWhenFirst100HaveJobsInRealMySql() {
        assumeOrRequireMysql();

        List<Long> createdInterviewIds = new java.util.ArrayList<>(101);
        List<Long> createdJobIds = new java.util.ArrayList<>(100);
        LocalDateTime oldUpdatedAt = LocalDateTime.now().minusMinutes(3);
        try {
            for (int i = 0; i < 100; i++) {
                Long id = insertTestInterview(AnalysisStatus.PENDING, "interviews/starve/original/" + i + ".mp3", null, false);
                interviewRecordMapper.update(null, Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, id)
                        .set(InterviewRecord::getUpdatedAt, oldUpdatedAt));
                createdInterviewIds.add(id);

                AnalysisJob job = new AnalysisJob();
                job.setInterviewId(id);
                job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
                job.setStatus(JobStatus.FAILED);
                job.setCurrentStage(JobStage.TRANSCODING);
                job.setMqSendStatus(MqSendStatus.SENT);
                job.setExecutionVersion(1);
                job.setRecoveryCount(0);
                analysisJobMapper.insert(job);
                createdJobIds.add(job.getId());
            }

            Long eligible101Id = insertTestInterview(AnalysisStatus.PENDING, "interviews/starve/original/101.mp3", null, false);
            interviewRecordMapper.update(null, Wrappers.<InterviewRecord>lambdaUpdate()
                    .eq(InterviewRecord::getId, eligible101Id)
                    .set(InterviewRecord::getUpdatedAt, oldUpdatedAt));
            createdInterviewIds.add(eligible101Id);

            List<Long> dispatchedIds = new CopyOnWriteArrayList<>();
            AnalysisDispatcher dispatcher = mock(AnalysisDispatcher.class);
            when(dispatcher.dispatchTranscribeAndProofreadIfPending(anyLong())).thenAnswer(inv -> {
                dispatchedIds.add(inv.getArgument(0));
                return 9101L;
            });

            ObjectProvider<InterviewRecordMapper> recordMapperProvider = mock(ObjectProvider.class);
            when(recordMapperProvider.getIfAvailable()).thenReturn(interviewRecordMapper);

            AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                    pipelineStore,
                    dispatcher,
                    txManager,
                    null,
                    null,
                    null,
                    recordMapperProvider,
                    "rocketmq",
                    30L);

            runner.recoverPendingInterviewsWithAudio();
            assertThat(dispatchedIds).contains(eligible101Id);
            for (int i = 0; i < 100; i++) {
                assertThat(dispatchedIds).doesNotContain(createdInterviewIds.get(i));
            }
        } finally {
            for (Long jobId : createdJobIds) {
                analysisJobMapper.deleteById(jobId);
            }
            for (Long id : createdInterviewIds) {
                cleanupInterview(id);
            }
        }
    }

    private static void assumeOrRequireMysql() {
        boolean required = "true".equalsIgnoreCase(System.getProperty("require.mysql.tests"))
                || "true".equalsIgnoreCase(System.getenv("REQUIRE_MYSQL_TESTS"));
        if (required && !mysqlAvailable) {
            throw new AssertionError("MySQL concurrency tests are REQUIRED (-Drequire.mysql.tests=true), "
                    + "but local MySQL is unreachable: " + mysqlUnavailableReason);
        }
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL concurrency test");
    }

    private static OssProperties defaultOssProperties() {
        OssProperties ossProperties = new OssProperties();
        ossProperties.setPartSize(PART_SIZE);
        ossProperties.setCompletingTimeout(Duration.ofMinutes(2));
        return ossProperties;
    }

    private Long insertTestInterview(AnalysisStatus status, String originalAudioKey, String audioMd5, boolean deleted) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(1L);
        record.setCompany("MultipartConcurrencyTest");
        record.setPosition("Backend");
        record.setRoundName("一面");
        record.setInterviewTime(LocalDateTime.now());
        record.setResultStatus(ResultStatus.PENDING);
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey(originalAudioKey);
        record.setAudioMd5(audioMd5);
        record.setDeleted(deleted);
        interviewRecordMapper.insert(record);
        return record.getId();
    }

    private void insertSession(
            Long interviewId,
            String uploadId,
            String objectKey,
            UploadSessionStatus status,
            LocalDateTime expiresAt,
            LocalDateTime updatedAt) {
        AudioUploadSession session = new AudioUploadSession();
        session.setUserId(1L);
        session.setInterviewId(interviewId);
        session.setFileName("test.mp3");
        session.setContentType("audio/mpeg");
        session.setFileMd5(VALID_MD5);
        session.setFileSize((long) PART_SIZE);
        session.setPartSize(PART_SIZE);
        session.setTotalParts(1);
        session.setObjectKey(objectKey);
        session.setUploadId(uploadId);
        session.setStatus(status);
        session.setExpiresAt(expiresAt);
        session.setCreatedAt(updatedAt);
        session.setUpdatedAt(updatedAt);
        sessionMapper.insert(session);
        if (updatedAt != null) {
            sessionMapper.update(
                    null,
                    Wrappers.<AudioUploadSession>lambdaUpdate()
                            .eq(AudioUploadSession::getUploadId, uploadId)
                            .set(AudioUploadSession::getUpdatedAt, updatedAt));
        }
    }

    private void cleanupInterview(Long interviewId) {
        if (interviewId == null) {
            return;
        }
        sessionMapper.delete(Wrappers.<AudioUploadSession>lambdaQuery()
                .eq(AudioUploadSession::getInterviewId, interviewId));
        interviewRecordMapper.deleteById(interviewId);
    }

    private static Map<String, String> loadDotEnv() {
        Map<String, String> map = new HashMap<>();
        Path[] candidates = {Path.of(".env"), Path.of("../.env")};
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                try {
                    for (String line : Files.readAllLines(p)) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                            continue;
                        }
                        int eq = trimmed.indexOf('=');
                        if (eq > 0) {
                            map.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
                        }
                    }
                } catch (IOException ignored) {
                }
                break;
            }
        }
        return map;
    }

    private static String resolve(String key, Map<String, String> envFile, String fallback) {
        String sys = System.getenv(key);
        if (sys != null && !sys.isBlank()) {
            return sys;
        }
        String fromFile = envFile.get(key);
        if (fromFile != null && !fromFile.isBlank()) {
            return fromFile;
        }
        return fallback;
    }
}
