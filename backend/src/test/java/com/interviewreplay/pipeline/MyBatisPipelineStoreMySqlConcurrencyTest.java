package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.CreateQaRequest;
import com.interviewreplay.entity.dto.GenerateSummaryRequest;
import com.interviewreplay.entity.dto.GenerateSummaryResponse;
import com.interviewreplay.entity.dto.UpdateQaRequest;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.SummaryService;
import com.interviewreplay.service.InterviewService;
import com.interviewreplay.service.QaService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies real MySQL 8 InnoDB row-lock CAS semantics for MyBatisPipelineStore:
 * - Concurrent claimQueuedJob (strict QUEUED -> RUNNING) allows strictly 1 winner.
 * - releaseRunningJobToQueued (strict RUNNING -> QUEUED) rejects non-RUNNING/terminal states.
 * - MQ send status transitions, retry attempt increments, pending scan, and latest-job DLQ guard.
 */
class MyBatisPipelineStoreMySqlConcurrencyTest {

    private static HikariDataSource dataSource;
    private static InterviewRecordMapper interviewRecordMapper;
    private static AnalysisJobMapper analysisJobMapper;
    private static TranscriptSegmentMapper transcriptSegmentMapper;
    private static InterviewQaMapper interviewQaMapper;
    private static InterviewSummaryMapper interviewSummaryMapper;
    private static DataSourceTransactionManager transactionManager;
    private static TransactionTemplate transactionTemplate;
    private static MyBatisPipelineStore store;
    private static boolean mysqlAvailable = false;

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
                + "?characterEncoding=UTF-8&connectTimeout=2000&socketTimeout=5000");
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
            return;
        }

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setTransactionFactory(new SpringManagedTransactionFactory());
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(InterviewRecordMapper.class);
        configuration.addMapper(AnalysisJobMapper.class);
        configuration.addMapper(TranscriptSegmentMapper.class);
        configuration.addMapper(InterviewQaMapper.class);
        configuration.addMapper(InterviewSummaryMapper.class);
        factoryBean.setConfiguration(configuration);

        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        SqlSessionTemplate sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);
        interviewRecordMapper = sqlSessionTemplate.getMapper(InterviewRecordMapper.class);
        analysisJobMapper = sqlSessionTemplate.getMapper(AnalysisJobMapper.class);
        transcriptSegmentMapper = sqlSessionTemplate.getMapper(TranscriptSegmentMapper.class);
        interviewQaMapper = sqlSessionTemplate.getMapper(InterviewQaMapper.class);
        interviewSummaryMapper = sqlSessionTemplate.getMapper(InterviewSummaryMapper.class);
        transactionManager = new DataSourceTransactionManager(dataSource);
        transactionTemplate = new TransactionTemplate(transactionManager);
        store = new MyBatisPipelineStore(
                interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper, interviewQaMapper,
                interviewSummaryMapper, null, transactionManager);
    }

    @AfterAll
    static void tearDownDatabase() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void concurrentClaimQueuedJobAllowsStrictlyOneWinnerInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL CAS test");

        Long interviewId = insertTestInterview(AnalysisStatus.TRANSCODING);
        Long jobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, LocalDateTime.now());

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())) {
                        winners.incrementAndGet();
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            assertThat(winners.get()).isEqualTo(1);
            AnalysisJob claimed = store.findJobById(jobId);
            assertThat(claimed.getStatus()).isEqualTo(JobStatus.RUNNING);

            // Second claim on RUNNING must fail.
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();

            // Release RUNNING -> QUEUED succeeds once, then rejects second release.
            assertThat(store.releaseRunningJobToQueued(jobId, "transient timeout")).isTrue();
            assertThat(store.releaseRunningJobToQueued(jobId, "duplicate release")).isFalse();
            assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.QUEUED);

            // Re-claim after release succeeds, then mark SUCCEEDED; release must reject terminal state.
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isTrue();
            assertThat(store.markJobSucceeded(jobId, 10, 20, LocalDateTime.now())).isTrue();
            assertThat(store.releaseRunningJobToQueued(jobId, "should not rollback terminal")).isFalse();
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();
        } finally {
            pool.shutdownNow();
            cleanup(interviewId, List.of(jobId));
        }
    }

    @Test
    void c01ConcurrentClaimQueuedJobWithLeaseReturnsExactDbVersionAndMarksSentInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL C-01 test");

        Long interviewId = insertTestInterview(AnalysisStatus.TRANSCODING);
        Long jobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, LocalDateTime.now());

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> claimedVersions = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    LocalDateTime now = LocalDateTime.now();
                    Integer version = store.claimQueuedJobWithLease(
                            jobId, 1, JobStage.TRANSCODING, now, now.plusMinutes(5));
                    if (version != null) {
                        claimedVersions.add(version);
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            assertThat(claimedVersions).hasSize(1);
            AnalysisJob claimed = store.findJobById(jobId);
            assertThat(claimed.getStatus()).isEqualTo(JobStatus.RUNNING);
            assertThat(claimed.getExecutionVersion()).isEqualTo(claimedVersions.getFirst());
            assertThat(claimed.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
            assertThat(claimed.getDispatchGeneration()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            cleanup(interviewId, List.of(jobId));
        }
    }

    @Test
    void c02C04C05GenerationFencingLegacyPromoteAndCoalesceStagePreservationInRealMySql() {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL generation test");

        Long interviewId = insertTestInterview(AnalysisStatus.PROOFREADING);
        LocalDateTime originalStartedAt = LocalDateTime.of(2026, 12, 10, 8, 30, 0);
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(JobStage.PROOFREADING);
        job.setMqSendStatus(MqSendStatus.PENDING);
        job.setMqSendRetryCount(0);
        job.setDispatchGeneration(1);
        job.setStartedAt(originalStartedAt);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        store.insertJob(job);
        Long jobId = job.getId();

        try {
            // C-05: claim with fallback TRANSCODING must preserve PROOFREADING & originalStartedAt, and set SENT.
            LocalDateTime t1 = LocalDateTime.now();
            Integer v1 = store.claimQueuedJobWithLease(jobId, 1, JobStage.TRANSCODING, t1, t1.plusSeconds(30));
            assertThat(v1).isEqualTo(1);
            AnalysisJob afterClaim = store.findJobById(jobId);
            assertThat(afterClaim.getCurrentStage()).isEqualTo(JobStage.PROOFREADING);
            assertThat(afterClaim.getStartedAt()).isEqualTo(originalStartedAt);
            assertThat(afterClaim.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);

            // C-02: Lease reclaim increments dispatch_generation 1 -> 2 and resets mq_send_status=PENDING.
            LocalDateTime afterLease = t1.plusSeconds(60);
            assertThat(store.reclaimExpiredRunningJob(jobId, v1, 1, afterLease, afterLease)).isTrue();
            AnalysisJob reclaimed = store.findJobById(jobId);
            assertThat(reclaimed.getDispatchGeneration()).isEqualTo(2);
            assertThat(reclaimed.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);

            // Stale gen-1 callback cannot mark gen-2 PENDING as SENT; stale gen-1 claim & DLQ are rejected.
            assertThat(store.markJobMqSent(jobId, 1, "LATE-GEN1", afterLease)).isFalse();
            assertThat(store.findJobById(jobId).getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
            assertThat(store.claimQueuedJobWithLease(jobId, 1, JobStage.TRANSCODING, afterLease, afterLease.plusMinutes(5)))
                    .isNull();
            assertThat(store.markQueuedJobFailedByGeneration(jobId, 1, "stale dlq", afterLease)).isFalse();
            assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.QUEUED);

            // Gen-2 claim succeeds and still preserves PROOFREADING & originalStartedAt.
            Integer v2 = store.claimQueuedJobWithLease(jobId, 2, JobStage.TRANSCODING, afterLease, afterLease.plusMinutes(5));
            assertThat(v2).isEqualTo(3);
            assertThat(store.findJobById(jobId).getCurrentStage()).isEqualTo(JobStage.PROOFREADING);
            assertThat(store.findJobById(jobId).getStartedAt()).isEqualTo(originalStartedAt);

            // C-04: Legacy QUEUED+SENT+gen=1 job promotes once to gen=2+PENDING, never twice.
            Long legacyJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.SENT, LocalDateTime.now());
            try {
                assertThat(store.promoteLegacyQueuedJobForRedelivery(legacyJobId, afterLease)).isTrue();
                AnalysisJob promoted = store.findJobById(legacyJobId);
                assertThat(promoted.getDispatchGeneration()).isEqualTo(2);
                assertThat(promoted.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
                assertThat(promoted.getMqSendRetryCount()).isZero();
                assertThat(store.promoteLegacyQueuedJobForRedelivery(legacyJobId, afterLease)).isFalse();
            } finally {
                analysisJobMapper.deleteById(legacyJobId);
            }
        } finally {
            cleanup(interviewId, List.of(jobId));
        }
    }

    @Test
    void c06ConcurrentDeleteAndFailureCascadesHaveZeroDeadlocksAndConsistentStateInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL C-06 test");

        InterviewCleanupService cleanupService = new InterviewCleanupService(
                interviewRecordMapper,
                analysisJobMapper,
                transcriptSegmentMapper,
                interviewQaMapper,
                Mockito.mock(AudioStorageService.class));
        AnalysisDlqConsumer dlqConsumer = new AnalysisDlqConsumer(store, transactionManager);

        com.interviewreplay.config.AnalysisMqProperties mqProps = new com.interviewreplay.config.AnalysisMqProperties();
        mqProps.setCompensateDelaySeconds(0);
        mqProps.setCompensateMaxRetries(1);
        mqProps.setCompensateBatchSize(50);
        RocketMqAnalysisDispatcher mockDispatcher = Mockito.mock(RocketMqAnalysisDispatcher.class);
        AnalysisJobMqCompensator compensator = new AnalysisJobMqCompensator(
                store, mockDispatcher, mqProps, transactionManager);

        com.interviewreplay.config.AnalysisRecoveryProperties recoveryProps =
                new com.interviewreplay.config.AnalysisRecoveryProperties();
        recoveryProps.setLeaseEnabled(true);
        recoveryProps.setMaxRecoveryAttempts(1);
        recoveryProps.setReaperBatchSize(50);
        AnalysisJobLeaseReaper reaper = new AnalysisJobLeaseReaper(
                store, mockDispatcher, recoveryProps, transactionManager);

        StageOneExecutor failingStageOne = Mockito.mock(StageOneExecutor.class);
        Mockito.doThrow(new IllegalStateException("fatal media error"))
                .when(failingStageOne).executeTranscribeAndProofread(Mockito.anyLong(), Mockito.eq(true), Mockito.any());
        StageOneMqConsumer stageOneConsumer = new StageOneMqConsumer(
                store, failingStageOne, mqProps, recoveryProps, transactionManager);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Long> allInterviewIds = new ArrayList<>();
        List<Long> allJobIds = new ArrayList<>();
        try {
            int roundsPerMode = 5;
            for (int mode = 0; mode < 4; mode++) {
                final int currentMode = mode;
                for (int round = 0; round < roundsPerMode; round++) {
                    AnalysisStatus initialStatus = currentMode == 2
                            ? AnalysisStatus.PROOFREADING
                            : AnalysisStatus.TRANSCODING;
                    AnalysisStatus expectedFailedStatus = currentMode == 2
                            ? AnalysisStatus.PROOFREAD_FAILED
                            : AnalysisStatus.TRANSCRIBE_FAILED;
                    Long iid = insertTestInterview(initialStatus);
                    allInterviewIds.add(iid);

                    LocalDateTime now = LocalDateTime.now();
                    AnalysisJob job = new AnalysisJob();
                    job.setInterviewId(iid);
                    job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
                    job.setDispatchGeneration(1);
                    job.setCreatedAt(now.minusMinutes(5));
                    if (currentMode == 0) {
                        job.setStatus(JobStatus.QUEUED);
                        job.setCurrentStage(JobStage.TRANSCODING);
                        job.setMqSendStatus(MqSendStatus.SENT);
                        job.setMqSendRetryCount(0);
                    } else if (currentMode == 1) {
                        job.setStatus(JobStatus.QUEUED);
                        job.setCurrentStage(JobStage.TRANSCODING);
                        job.setMqSendStatus(MqSendStatus.PENDING);
                        job.setMqSendRetryCount(1);
                    } else if (currentMode == 2) {
                        job.setStatus(JobStatus.RUNNING);
                        job.setCurrentStage(JobStage.PROOFREADING);
                        job.setExecutionVersion(2);
                        job.setRecoveryCount(1);
                        job.setLeaseExpireAt(now.minusMinutes(2));
                        job.setMqSendStatus(MqSendStatus.SENT);
                        job.setMqSendRetryCount(0);
                    } else {
                        job.setStatus(JobStatus.QUEUED);
                        job.setCurrentStage(JobStage.TRANSCODING);
                        job.setMqSendStatus(MqSendStatus.SENT);
                        job.setMqSendRetryCount(0);
                    }
                    store.insertJob(job);
                    Long jid = job.getId();
                    allJobIds.add(jid);

                    CountDownLatch ready = new CountDownLatch(2);
                    CountDownLatch start = new CountDownLatch(1);
                    Future<?> deleteFuture = pool.submit(() -> {
                        ready.countDown();
                        awaitOrFail(start, "c06-delete");
                        transactionTemplate.execute(status -> cleanupService.markDeletedAndCancelJobs(iid));
                    });
                    Future<?> cascadeFuture = pool.submit(() -> {
                        ready.countDown();
                        awaitOrFail(start, "c06-cascade");
                        if (currentMode == 0) {
                            dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                                    jid, iid, JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));
                        } else if (currentMode == 1) {
                            compensator.compensatePendingJobs(now);
                        } else if (currentMode == 2) {
                            reaper.reapExpiredJobs(now);
                        } else {
                            stageOneConsumer.onMessage(new AnalysisJobMessage(
                                    jid, iid, JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));
                        }
                    });

                    assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                    start.countDown();
                    deleteFuture.get(10, TimeUnit.SECONDS);
                    cascadeFuture.get(10, TimeUnit.SECONDS);

                    InterviewRecord finalRecord = store.findInterviewById(iid);
                    AnalysisJob finalJob = store.findJobById(jid);
                    assertThat(finalRecord.getDeleted()).isTrue();
                    assertThat(finalJob.getStatus()).isIn(JobStatus.CANCELLED, JobStatus.FAILED);
                    if (finalJob.getStatus() == JobStatus.CANCELLED) {
                        assertThat(finalRecord.getAnalysisStatus()).isEqualTo(initialStatus);
                    } else {
                        assertThat(finalRecord.getAnalysisStatus()).isEqualTo(expectedFailedStatus);
                    }
                }
            }
        } finally {
            pool.shutdownNow();
            cleanupAll(allInterviewIds, allJobIds);
        }
    }

    @Test
    void mqSendStatusTransitionsAndPendingScanWorkInRealMySql() {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL MQ store test");

        Long interviewId = insertTestInterview(AnalysisStatus.TRANSCODING);
        LocalDateTime oldTime = LocalDateTime.now().minusMinutes(5);
        LocalDateTime recentTime = LocalDateTime.now().plusSeconds(30);
        Long oldPendingJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, oldTime);
        Long freshPendingJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, recentTime);
        Long failExhaustedJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, oldTime);

        try {
            List<AnalysisJob> overdue = store.findPendingMqJobsCreatedBefore(LocalDateTime.now().minusSeconds(15), 100);
            assertThat(overdue).extracting(AnalysisJob::getId)
                    .contains(oldPendingJobId, failExhaustedJobId)
                    .doesNotContain(freshPendingJobId);

            assertThat(store.recordJobMqSendAttempt(oldPendingJobId, LocalDateTime.now())).isTrue();
            assertThat(store.findJobById(oldPendingJobId).getMqSendRetryCount()).isEqualTo(1);

            assertThat(store.markJobMqSent(oldPendingJobId, "RMQ-MSG-123", LocalDateTime.now())).isTrue();
            AnalysisJob sentJob = store.findJobById(oldPendingJobId);
            assertThat(sentJob.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
            assertThat(sentJob.getMqMsgId()).isEqualTo("RMQ-MSG-123");
            // Idempotent guard: already SENT returns false
            assertThat(store.markJobMqSent(oldPendingJobId, "RMQ-MSG-999", LocalDateTime.now())).isFalse();

            assertThat(store.markJobMqSendFailed(failExhaustedJobId, "broker unreachable", LocalDateTime.now())).isTrue();
            AnalysisJob failedJob = store.findJobById(failExhaustedJobId);
            assertThat(failedJob.getMqSendStatus()).isEqualTo(MqSendStatus.FAILED);
            assertThat(failedJob.getStatus()).isEqualTo(JobStatus.FAILED);

            // Stale job cannot overwrite interview status; latest job (freshPendingJobId by created_at) can.
            assertThat(store.markInterviewFailedIfLatestJob(
                    interviewId, oldPendingJobId, AnalysisStatus.TRANSCRIBE_FAILED, "stale")).isFalse();
            assertThat(store.markInterviewFailedIfLatestJob(
                    interviewId, freshPendingJobId, AnalysisStatus.TRANSCRIBE_FAILED, "latest failed")).isTrue();
            assertThat(store.findInterviewById(interviewId).getAnalysisStatus())
                    .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        } finally {
            cleanup(interviewId, List.of(oldPendingJobId, freshPendingJobId, failExhaustedJobId));
        }
    }

    @Test
    void concurrentQaFirstWriteAndOverwriteHaveZeroDeadlocksInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL QA concurrency test");

        int concurrency = 8;
        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            Long iid = insertTestInterview(AnalysisStatus.EXTRACTING);
            interviewIds.add(iid);
            jobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            // Phase 1: Concurrent first-time QA write (0 existing rows per interview)
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<InterviewQa> firstBatch = List.of(
                        buildQa(iid, 1, "Q1-first-" + idx),
                        buildQa(iid, 2, "Q2-first-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.atomicallyReplaceQasIfNotDeleted(iid, jid, 1, firstBatch, 100, 40, LocalDateTime.now())));
                assertThat(ok).isTrue();
            });

            for (Long iid : interviewIds) {
                List<InterviewQa> saved = interviewQaMapper.selectList(
                        new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid));
                assertThat(saved).hasSize(2);
                assertThat(store.findInterviewById(iid).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
                assertThat(store.findInterviewById(iid).getQaCount()).isEqualTo(2);
            }

            // Phase 2: Concurrent overwrite (re-extraction replacing 2 old QAs with 3 new QAs)
            List<Long> secondJobIds = new ArrayList<>();
            for (Long iid : interviewIds) {
                assertThat(store.casTransitionInterview(
                        iid, AnalysisStatus.COMPLETED, AnalysisStatus.EXTRACTING, null, true)).isTrue();
                secondJobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
            }
            jobIds.addAll(secondJobIds);

            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = secondJobIds.get(idx);
                List<InterviewQa> secondBatch = List.of(
                        buildQa(iid, 1, "Q1-overwrite-" + idx),
                        buildQa(iid, 2, "Q2-overwrite-" + idx),
                        buildQa(iid, 3, "Q3-overwrite-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.atomicallyReplaceQasIfNotDeleted(iid, jid, 2, secondBatch, 120, 60, LocalDateTime.now())));
                assertThat(ok).isTrue();
            });

            for (int i = 0; i < concurrency; i++) {
                Long iid = interviewIds.get(i);
                List<InterviewQa> replaced = interviewQaMapper.selectList(
                        new LambdaQueryWrapper<InterviewQa>()
                                .eq(InterviewQa::getInterviewId, iid)
                                .orderByAsc(InterviewQa::getSortOrder));
                assertThat(replaced).hasSize(3);
                assertThat(replaced).extracting(InterviewQa::getQuestion)
                        .containsExactly("Q1-overwrite-" + i, "Q2-overwrite-" + i, "Q3-overwrite-" + i);
                assertThat(store.findInterviewById(iid).getQaCount()).isEqualTo(3);
                assertThat(store.findInterviewById(iid).getQaSourceVersion()).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, jobIds);
        }
    }

    @Test
    void concurrentTranscriptFirstWriteAndOverwriteHaveZeroDeadlocksInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL transcript concurrency test");

        int concurrency = 8;
        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            Long iid = insertTestInterview(AnalysisStatus.TRANSCRIBING);
            interviewIds.add(iid);
            jobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            // Phase 1: Concurrent first-time transcript segment write
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<TranscriptSegment> firstSegments = List.of(
                        buildSegment(iid, 1, "first-seg-1-" + idx),
                        buildSegment(iid, 2, "first-seg-2-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.saveTranscriptSegmentsIfNotDeleted(iid, jid, firstSegments)));
                assertThat(ok).isTrue();
            });

            for (Long iid : interviewIds) {
                assertThat(store.listTranscriptSegments(iid)).hasSize(2);
                assertThat(store.findInterviewById(iid).getAnalysisStatus()).isEqualTo(AnalysisStatus.PROOFREADING);
            }

            // Phase 2: Concurrent overwrite of existing transcript segments
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<TranscriptSegment> updatedSegments = List.of(
                        buildSegment(iid, 1, "overwrite-seg-1-" + idx),
                        buildSegment(iid, 2, "overwrite-seg-2-" + idx),
                        buildSegment(iid, 3, "overwrite-seg-3-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.saveTranscriptSegmentsIfNotDeleted(iid, jid, updatedSegments)));
                assertThat(ok).isTrue();
            });

            for (int i = 0; i < concurrency; i++) {
                List<TranscriptSegment> saved = store.listTranscriptSegments(interviewIds.get(i));
                assertThat(saved).hasSize(3);
                assertThat(saved).extracting(TranscriptSegment::getEditedText)
                        .containsExactly("overwrite-seg-1-" + i, "overwrite-seg-2-" + i, "overwrite-seg-3-" + i);
            }
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, jobIds);
        }
    }

    @Test
    void concurrentQaUpdateAndExtractQaDispatchAreSerializedByForUpdateInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL QA lock test");

        QaService qaService = new QaService(
                Mockito.mock(InterviewService.class),
                interviewRecordMapper,
                interviewQaMapper,
                transcriptSegmentMapper);
        ThreadPoolAnalysisDispatcher dispatcher = new ThreadPoolAnalysisDispatcher(
                store,
                runnable -> {
                    // Keep job QUEUED without running LLM so we assert dispatch transaction exclusivity directly.
                },
                Mockito.mock(StageOneExecutor.class),
                Mockito.mock(StageTwoExecutor.class),
                transactionManager);

        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // Deterministic Interleaving A: QA update holds FOR UPDATE lock and pauses before commit;
            // dispatchExtractQa(false) MUST block on the parent row lock until QA commits, then reject with 40902.
            Long iidA = insertTestInterview(AnalysisStatus.COMPLETED);
            interviewIds.add(iidA);
            InterviewQa seedA = buildQa(iidA, 1, "Q-deterministic-A");
            seedA.setUserNotes("initial-note-A");
            interviewQaMapper.insert(seedA);

            CountDownLatch qaUpdatedBeforeCommit = new CountDownLatch(1);
            CountDownLatch releaseQaCommit = new CountDownLatch(1);
            CountDownLatch dispatchEnteredLockReadA = new CountDownLatch(1);
            PipelineStore signaledStoreA = wrapStoreBeforeLockRead(store, dispatchEnteredLockReadA);
            ThreadPoolAnalysisDispatcher signaledDispatcherA = new ThreadPoolAnalysisDispatcher(
                    signaledStoreA,
                    runnable -> { },
                    Mockito.mock(StageOneExecutor.class),
                    Mockito.mock(StageTwoExecutor.class),
                    transactionManager);
            AtomicBoolean dispatchFinishedBeforeQaCommit = new AtomicBoolean(false);
            AtomicReference<Throwable> dispatchErrorA = new AtomicReference<>();

            Future<?> qaFutureA = pool.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                qaService.updateQa(
                        iidA,
                        seedA.getId(),
                        new UpdateQaRequest(null, null, null, "precious-note-A", null, true, null, null));
                qaUpdatedBeforeCommit.countDown();
                awaitOrFail(releaseQaCommit, "releaseQaCommit-A");
            }));

            assertThat(qaUpdatedBeforeCommit.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> dispatchFutureA = pool.submit(() -> {
                try {
                    Long jid = signaledDispatcherA.dispatchExtractQa(iidA, false);
                    jobIds.add(jid);
                } catch (Throwable ex) {
                    dispatchErrorA.set(ex);
                } finally {
                    if (releaseQaCommit.getCount() > 0) {
                        dispatchFinishedBeforeQaCommit.set(true);
                    }
                }
            });

            // Wait until competitor thread has actually entered lockActiveInterviewForUpdate, then verify it blocks.
            assertThat(dispatchEnteredLockReadA.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(dispatchFinishedBeforeQaCommit.get()).isFalse();
            releaseQaCommit.countDown();

            qaFutureA.get(10, TimeUnit.SECONDS);
            dispatchFutureA.get(10, TimeUnit.SECONDS);

            assertThat(dispatchErrorA.get())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);
            assertThat(store.findInterviewById(iidA).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
            assertThat(store.findInterviewById(iidA).getQaManuallyModified()).isTrue();
            assertThat(interviewQaMapper.selectById(seedA.getId()).getUserNotes()).isEqualTo("precious-note-A");

            // Deterministic Interleaving B: dispatchExtractQa(false) holds FOR UPDATE lock and pauses before commit;
            // QA update MUST block until dispatch commits EXTRACTING, then reject with 40901.
            Long iidB = insertTestInterview(AnalysisStatus.COMPLETED);
            interviewIds.add(iidB);
            InterviewQa seedB = buildQa(iidB, 1, "Q-deterministic-B");
            seedB.setUserNotes("initial-note-B");
            interviewQaMapper.insert(seedB);

            CountDownLatch dispatchInsertedJobBeforeCommit = new CountDownLatch(1);
            CountDownLatch releaseDispatchCommit = new CountDownLatch(1);
            CountDownLatch qaEnteredLockReadB = new CountDownLatch(1);
            PipelineStore pausingStore = wrapStoreWithPostInsertJobPause(
                    store, dispatchInsertedJobBeforeCommit, releaseDispatchCommit);
            ThreadPoolAnalysisDispatcher pausingDispatcher = new ThreadPoolAnalysisDispatcher(
                    pausingStore,
                    runnable -> { },
                    Mockito.mock(StageOneExecutor.class),
                    Mockito.mock(StageTwoExecutor.class),
                    transactionManager);
            QaService signaledQaServiceB = new QaService(
                    Mockito.mock(InterviewService.class),
                    wrapRecordMapperBeforeLockRead(interviewRecordMapper, qaEnteredLockReadB),
                    interviewQaMapper,
                    transcriptSegmentMapper);

            AtomicBoolean qaFinishedBeforeDispatchCommit = new AtomicBoolean(false);
            AtomicReference<Throwable> qaErrorB = new AtomicReference<>();
            AtomicReference<Long> dispatchedJobIdB = new AtomicReference<>();

            Future<?> dispatchFutureB = pool.submit(() -> dispatchedJobIdB.set(
                    pausingDispatcher.dispatchExtractQa(iidB, false)));

            assertThat(dispatchInsertedJobBeforeCommit.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> qaFutureB = pool.submit(() -> {
                try {
                    transactionTemplate.executeWithoutResult(status -> signaledQaServiceB.updateQa(
                            iidB,
                            seedB.getId(),
                            new UpdateQaRequest(null, null, null, "must-not-be-lost-B", null, true, null, null)));
                } catch (Throwable ex) {
                    qaErrorB.set(ex);
                } finally {
                    if (releaseDispatchCommit.getCount() > 0) {
                        qaFinishedBeforeDispatchCommit.set(true);
                    }
                }
            });

            assertThat(qaEnteredLockReadB.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(qaFinishedBeforeDispatchCommit.get()).isFalse();
            releaseDispatchCommit.countDown();

            dispatchFutureB.get(10, TimeUnit.SECONDS);
            qaFutureB.get(10, TimeUnit.SECONDS);
            jobIds.add(dispatchedJobIdB.get());

            assertThat(qaErrorB.get())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.INVALID_STATE);
            assertThat(store.findInterviewById(iidB).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);
            assertThat(interviewQaMapper.selectById(seedB.getId()).getUserNotes()).isEqualTo("initial-note-B");

            // Deterministic Interleaving C: EXTRACT_FAILED retry concurrent with QA update.
            Long iidC = insertTestInterview(AnalysisStatus.EXTRACT_FAILED);
            interviewIds.add(iidC);
            InterviewQa seedC = buildQa(iidC, 1, "Q-deterministic-C");
            seedC.setUserNotes("initial-note-C");
            interviewQaMapper.insert(seedC);

            CountDownLatch qaLockedC = new CountDownLatch(1);
            CountDownLatch releaseQaC = new CountDownLatch(1);
            CountDownLatch retryEnteredLockReadC = new CountDownLatch(1);
            ThreadPoolAnalysisDispatcher signaledDispatcherC = new ThreadPoolAnalysisDispatcher(
                    wrapStoreBeforeLockRead(store, retryEnteredLockReadC),
                    runnable -> { },
                    Mockito.mock(StageOneExecutor.class),
                    Mockito.mock(StageTwoExecutor.class),
                    transactionManager);
            AtomicReference<Throwable> retryErrorC = new AtomicReference<>();

            Future<?> qaFutureC = pool.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                qaService.updateQa(
                        iidC,
                        seedC.getId(),
                        new UpdateQaRequest(null, null, null, "retry-race-note-C", null, true, null, null));
                qaLockedC.countDown();
                awaitOrFail(releaseQaC, "releaseQaC");
            }));

            assertThat(qaLockedC.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> retryFutureC = pool.submit(() -> {
                try {
                    Long jid = signaledDispatcherC.dispatchRetry(iidC);
                    jobIds.add(jid);
                } catch (Throwable ex) {
                    retryErrorC.set(ex);
                }
            });

            assertThat(retryEnteredLockReadC.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            releaseQaC.countDown();
            qaFutureC.get(10, TimeUnit.SECONDS);
            retryFutureC.get(10, TimeUnit.SECONDS);

            assertThat(retryErrorC.get())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);
            assertThat(store.findInterviewById(iidC).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACT_FAILED);
            assertThat(interviewQaMapper.selectById(seedC.getId()).getUserNotes()).isEqualTo("retry-race-note-C");
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, jobIds);
        }
    }

    @Test
    void concurrentInterviewDeleteAndCreateQaLeavesZeroOrphanQasAndRollsBackInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL delete/QA test");

        QaService qaService = new QaService(
                Mockito.mock(InterviewService.class),
                interviewRecordMapper,
                interviewQaMapper,
                transcriptSegmentMapper);
        InterviewCleanupService cleanupService = new InterviewCleanupService(
                interviewRecordMapper,
                analysisJobMapper,
                transcriptSegmentMapper,
                interviewQaMapper,
                Mockito.mock(AudioStorageService.class));

        List<Long> interviewIds = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // Deterministic Case 1: Delete holds parent lock and pauses before commit; createQa blocks then fails 404.
            Long iid1 = insertTestInterview(AnalysisStatus.COMPLETED);
            interviewIds.add(iid1);
            CountDownLatch deleteLocked = new CountDownLatch(1);
            CountDownLatch releaseDelete = new CountDownLatch(1);
            CountDownLatch createEnteredLockRead1 = new CountDownLatch(1);
            QaService signaledQaService1 = new QaService(
                    Mockito.mock(InterviewService.class),
                    wrapRecordMapperBeforeLockRead(interviewRecordMapper, createEnteredLockRead1),
                    interviewQaMapper,
                    transcriptSegmentMapper);
            AtomicReference<Throwable> createError1 = new AtomicReference<>();

            Future<?> deleteFuture1 = pool.submit(() -> {
                InterviewRecord deleted = transactionTemplate.execute(status -> {
                    InterviewRecord r = cleanupService.markDeletedAndCancelJobs(iid1);
                    deleteLocked.countDown();
                    awaitOrFail(releaseDelete, "releaseDelete-1");
                    return r;
                });
                cleanupService.cleanupDeletedInterview(deleted);
            });

            assertThat(deleteLocked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> createFuture1 = pool.submit(() -> {
                try {
                    transactionTemplate.executeWithoutResult(status -> signaledQaService1.createQa(
                            iid1,
                            new CreateQaRequest(
                                    QaCategory.PROJECT, "Orphan-1", null, null, null, null, null, false,
                                    MasteryStatus.TODO)));
                } catch (Throwable ex) {
                    createError1.set(ex);
                }
            });

            assertThat(createEnteredLockRead1.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            releaseDelete.countDown();
            deleteFuture1.get(10, TimeUnit.SECONDS);
            createFuture1.get(10, TimeUnit.SECONDS);

            assertThat(createError1.get())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.NOT_FOUND);
            assertThat(interviewQaMapper.selectList(
                    new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid1))).isEmpty();

            // Deterministic Case 2: createQa holds parent lock and pauses before commit; delete waits, then cleans all QAs.
            Long iid2 = insertTestInterview(AnalysisStatus.COMPLETED);
            interviewIds.add(iid2);
            CountDownLatch createLocked = new CountDownLatch(1);
            CountDownLatch releaseCreate = new CountDownLatch(1);
            CountDownLatch deleteEnteredLockRead2 = new CountDownLatch(1);
            InterviewCleanupService signaledCleanup2 = new InterviewCleanupService(
                    wrapRecordMapperBeforeLockRead(interviewRecordMapper, deleteEnteredLockRead2),
                    analysisJobMapper,
                    transcriptSegmentMapper,
                    interviewQaMapper,
                    Mockito.mock(AudioStorageService.class));

            Future<?> createFuture2 = pool.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                qaService.createQa(
                        iid2,
                        new CreateQaRequest(
                                QaCategory.PROJECT, "Orphan-2", null, null, null, null, null, false,
                                MasteryStatus.TODO));
                createLocked.countDown();
                awaitOrFail(releaseCreate, "releaseCreate-2");
            }));

            assertThat(createLocked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> deleteFuture2 = pool.submit(() -> {
                InterviewRecord deleted = transactionTemplate.execute(
                        status -> signaledCleanup2.markDeletedAndCancelJobs(iid2));
                cleanupService.cleanupDeletedInterview(deleted);
            });

            assertThat(deleteEnteredLockRead2.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            releaseCreate.countDown();
            createFuture2.get(10, TimeUnit.SECONDS);
            deleteFuture2.get(10, TimeUnit.SECONDS);

            assertThat(store.isInterviewDeleted(iid2)).isTrue();
            assertThat(interviewQaMapper.selectList(
                    new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid2))).isEmpty();

            // Deterministic Case 3: Real InnoDB transaction rollback when parent UPDATE affects 0 rows.
            Long iid3 = insertTestInterview(AnalysisStatus.COMPLETED);
            interviewIds.add(iid3);
            InterviewRecordMapper zeroUpdateRecordMapper = (InterviewRecordMapper) Proxy.newProxyInstance(
                    InterviewRecordMapper.class.getClassLoader(),
                    new Class<?>[] {InterviewRecordMapper.class},
                    (proxy, method, args) -> {
                        if ("update".equals(method.getName())) {
                            return 0;
                        }
                        try {
                            return method.invoke(interviewRecordMapper, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        }
                    });
            QaService rollbackQaService = new QaService(
                    Mockito.mock(InterviewService.class),
                    zeroUpdateRecordMapper,
                    interviewQaMapper,
                    transcriptSegmentMapper);

            Throwable rollbackEx = null;
            try {
                transactionTemplate.executeWithoutResult(status -> rollbackQaService.createQa(
                        iid3,
                        new CreateQaRequest(
                                QaCategory.PROJECT, "Must-Rollback", null, null, null, null, null, false,
                                MasteryStatus.TODO)));
            } catch (Throwable ex) {
                rollbackEx = ex;
            }
            assertThat(rollbackEx)
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.NOT_FOUND);
            // Verify real MySQL rolled back the earlier INSERT into interview_qa.
            assertThat(interviewQaMapper.selectList(
                    new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid3))).isEmpty();
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, List.of());
        }
    }

    @Test
    void atomicallyReplaceQasRejectsWhenInterviewStatusIsNotExtractingInRealMySql() {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL status guard test");

        Long iid = insertTestInterview(AnalysisStatus.EXTRACT_FAILED);
        Long jid = insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now());
        InterviewQa existing = buildQa(iid, 1, "Manual-QA");
        existing.setUserNotes("do-not-overwrite");
        interviewQaMapper.insert(existing);

        try {
            boolean replaced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                boolean ok = store.atomicallyReplaceQasIfNotDeleted(
                        iid, jid, 1, List.of(buildQa(iid, 1, "Stale-AI-QA")), 50, 20, LocalDateTime.now());
                if (!ok) {
                    status.setRollbackOnly();
                }
                return ok;
            }));

            assertThat(replaced).isFalse();
            List<InterviewQa> remaining = interviewQaMapper.selectList(
                    new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid));
            assertThat(remaining).hasSize(1);
            assertThat(remaining.getFirst().getUserNotes()).isEqualTo("do-not-overwrite");
            assertThat(store.findInterviewById(iid).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACT_FAILED);
        } finally {
            cleanupAll(List.of(iid), List.of(jid));
        }
    }

    private static PipelineStore wrapStoreWithPostInsertJobPause(
            PipelineStore delegate,
            CountDownLatch insertedLatch,
            CountDownLatch releaseLatch) {
        return (PipelineStore) Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(),
                new Class<?>[] {PipelineStore.class},
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(delegate, args);
                        if ("insertJob".equals(method.getName())) {
                            insertedLatch.countDown();
                            awaitOrFail(releaseLatch, "postInsertJobPause");
                        }
                        return result;
                    } catch (InvocationTargetException ex) {
                        throw ex.getTargetException();
                    }
                });
    }

    private static PipelineStore wrapStoreBeforeLockRead(
            PipelineStore delegate,
            CountDownLatch enteredLockReadLatch) {
        return (PipelineStore) Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(),
                new Class<?>[] {PipelineStore.class},
                (proxy, method, args) -> {
                    if ("lockActiveInterviewForUpdate".equals(method.getName())) {
                        enteredLockReadLatch.countDown();
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getTargetException();
                    }
                });
    }

    @Test
    void concurrentSummaryGenerationAndInterviewDeleteSerializesUnderParentLockWithoutOrphansInRealMySql()
            throws Exception {
        // C-09: SummaryService.generateSummary serializes initialization under interview_record FOR UPDATE;
        // concurrent generateSummary callers and concurrent deleteInterview never deadlock or leave orphan rows.
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL C-09 test");

        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            // Case 1: 4 concurrent generateSummary callers on a fresh interview with no summary row yet
            Long iid1 = insertTestInterview(AnalysisStatus.READY_FOR_EXTRACT);
            interviewIds.add(iid1);
            interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                    .eq(InterviewRecord::getId, iid1)
                    .set(InterviewRecord::getTranscriptVersion, 1));
            transcriptSegmentMapper.insert(buildSegment(iid1, 1, "项目亮点与难点"));

            AtomicInteger dispatchedCount = new AtomicInteger(0);
            AnalysisDispatcher mockDispatcher = Mockito.mock(AnalysisDispatcher.class);
            Mockito.doAnswer(inv -> {
                dispatchedCount.incrementAndGet();
                return null;
            }).when(mockDispatcher).dispatchSummaryJob(Mockito.anyLong(), Mockito.anyLong());

            SummaryService summaryService = new SummaryService(store, mockDispatcher, transactionManager);
            List<GenerateSummaryResponse> responses = new CopyOnWriteArrayList<>();

            runConcurrentTransactions(pool, 4, idx -> {
                GenerateSummaryResponse resp = summaryService.generateSummary(
                        iid1, new GenerateSummaryRequest(false, false, null));
                responses.add(resp);
            });

            assertThat(responses).hasSize(4);
            assertThat(dispatchedCount.get()).isEqualTo(1);
            long freshCount = responses.stream().filter(r -> !r.alreadyRunning()).count();
            long runningCount = responses.stream().filter(GenerateSummaryResponse::alreadyRunning).count();
            assertThat(freshCount).isEqualTo(1);
            assertThat(runningCount).isEqualTo(3);

            List<AnalysisJob> jobs1 = analysisJobMapper.selectList(
                    new LambdaQueryWrapper<AnalysisJob>().eq(AnalysisJob::getInterviewId, iid1));
            assertThat(jobs1).hasSize(1);
            jobs1.forEach(j -> jobIds.add(j.getId()));
            assertThat(interviewSummaryMapper.selectOne(
                    new LambdaQueryWrapper<InterviewSummary>().eq(InterviewSummary::getInterviewId, iid1)))
                    .isNotNull();

            // Case 2: deleteInterview holds parent lock while generateSummary arrives -> generateSummary gets NOT_FOUND,
            // zero orphan interview_summary and zero orphan analysis_job rows.
            Long iid2 = insertTestInterview(AnalysisStatus.READY_FOR_EXTRACT);
            interviewIds.add(iid2);
            interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                    .eq(InterviewRecord::getId, iid2)
                    .set(InterviewRecord::getTranscriptVersion, 1));
            transcriptSegmentMapper.insert(buildSegment(iid2, 1, "并发删档测试"));

            InterviewCleanupService cleanupService = new InterviewCleanupService(
                    interviewRecordMapper,
                    analysisJobMapper,
                    transcriptSegmentMapper,
                    interviewQaMapper,
                    interviewSummaryMapper,
                    Mockito.mock(AudioStorageService.class));

            CountDownLatch deleteLocked = new CountDownLatch(1);
            CountDownLatch releaseDelete = new CountDownLatch(1);
            CountDownLatch summaryEnteredLock = new CountDownLatch(1);
            MyBatisPipelineStore signaledStore = new MyBatisPipelineStore(
                    wrapRecordMapperBeforeLockRead(interviewRecordMapper, summaryEnteredLock),
                    analysisJobMapper,
                    transcriptSegmentMapper,
                    interviewQaMapper,
                    interviewSummaryMapper,
                    null,
                    transactionManager);
            SummaryService signaledSummaryService = new SummaryService(signaledStore, mockDispatcher, transactionManager);

            Future<?> deleteFuture = pool.submit(() -> {
                InterviewRecord deleted = transactionTemplate.execute(status -> {
                    InterviewRecord rec = cleanupService.markDeletedAndCancelJobs(iid2);
                    deleteLocked.countDown();
                    awaitOrFail(releaseDelete, "releaseDelete-c09");
                    return rec;
                });
                cleanupService.cleanupDeletedInterview(deleted);
            });

            assertThat(deleteLocked.await(5, TimeUnit.SECONDS)).isTrue();
            AtomicReference<Throwable> summaryErr = new AtomicReference<>();
            Future<?> summaryFuture = pool.submit(() -> {
                try {
                    signaledSummaryService.generateSummary(iid2, new GenerateSummaryRequest(false, false, null));
                } catch (Throwable ex) {
                    summaryErr.set(ex);
                }
            });

            assertThat(summaryEnteredLock.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            releaseDelete.countDown();
            deleteFuture.get(10, TimeUnit.SECONDS);
            summaryFuture.get(10, TimeUnit.SECONDS);

            assertThat(summaryErr.get())
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.NOT_FOUND);
            assertThat(interviewSummaryMapper.selectOne(
                    new LambdaQueryWrapper<InterviewSummary>().eq(InterviewSummary::getInterviewId, iid2)))
                    .isNull();
            assertThat(analysisJobMapper.selectList(
                    new LambdaQueryWrapper<AnalysisJob>().eq(AnalysisJob::getInterviewId, iid2))).isEmpty();
        } finally {
            pool.shutdownNow();
            for (Long iid : interviewIds) {
                interviewSummaryMapper.delete(
                        new LambdaQueryWrapper<InterviewSummary>().eq(InterviewSummary::getInterviewId, iid));
            }
            cleanupAll(interviewIds, jobIds);
        }
    }

    private static InterviewRecordMapper wrapRecordMapperBeforeLockRead(
            InterviewRecordMapper delegate,
            CountDownLatch enteredLockReadLatch) {
        return (InterviewRecordMapper) Proxy.newProxyInstance(
                InterviewRecordMapper.class.getClassLoader(),
                new Class<?>[] {InterviewRecordMapper.class},
                (proxy, method, args) -> {
                    if ("selectActiveByIdForUpdate".equals(method.getName())) {
                        enteredLockReadLatch.countDown();
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getTargetException();
                    }
                });
    }

    private static InterviewRecordMapper wrapRecordMapperBeforeUpdate(
            InterviewRecordMapper delegate,
            CountDownLatch enteredUpdateLatch) {
        return (InterviewRecordMapper) Proxy.newProxyInstance(
                InterviewRecordMapper.class.getClassLoader(),
                new Class<?>[] {InterviewRecordMapper.class},
                (proxy, method, args) -> {
                    if ("update".equals(method.getName())) {
                        enteredUpdateLatch.countDown();
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getTargetException();
                    }
                });
    }

    private static void awaitOrFail(CountDownLatch latch, String label) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Barrier timed out waiting for: " + label);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Barrier interrupted waiting for: " + label, ex);
        }
    }

    private void runConcurrentTransactions(
            ExecutorService pool,
            int threads,
            java.util.function.IntConsumer task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    task.accept(idx);
                } catch (Throwable ex) {
                    errors.add(ex);
                }
            }));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        assertThat(errors).isEmpty();
    }

    private static InterviewQa buildQa(Long interviewId, int sortOrder, String question) {
        InterviewQa qa = new InterviewQa();
        qa.setInterviewId(interviewId);
        qa.setSortOrder(sortOrder);
        qa.setCategory(QaCategory.FUNDAMENTALS);
        qa.setQuestion(question);
        qa.setAnswerSummary("summary for " + question);
        qa.setStartSeqId(1);
        qa.setEndSeqId(2);
        qa.setStartMs(0L);
        qa.setEndMs(5000L);
        qa.setIsStarred(false);
        qa.setMasteryStatus(MasteryStatus.TODO);
        qa.setSource(QaSource.AI);
        return qa;
    }

    private static TranscriptSegment buildSegment(Long interviewId, int seqId, String text) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(interviewId);
        seg.setSeqId(seqId);
        seg.setStartMs((seqId - 1) * 1000L);
        seg.setEndMs(seqId * 1000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText(text);
        seg.setEditedText(text);
        seg.setEditSource(EditSource.RAW);
        seg.setStatus(SegmentStatus.ACTIVE);
        return seg;
    }

    private void cleanupAll(List<Long> interviewIds, List<Long> jobIds) {
        for (Long iid : interviewIds) {
            interviewQaMapper.delete(new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid));
            transcriptSegmentMapper.delete(
                    new LambdaQueryWrapper<TranscriptSegment>().eq(TranscriptSegment::getInterviewId, iid));
        }
        for (Long jid : jobIds) {
            if (jid != null) {
                analysisJobMapper.deleteById(jid);
            }
        }
        for (Long iid : interviewIds) {
            if (iid != null) {
                interviewRecordMapper.deleteById(iid);
            }
        }
    }

    private Long insertTestInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(1L);
        record.setCompany("M2aCasTestCo");
        record.setPosition("Backend");
        record.setRoundName("一面");
        record.setInterviewTime(LocalDateTime.now());
        record.setResultStatus(ResultStatus.PENDING);
        record.setOriginalAudioKey("audio/test-cas.mp3");
        record.setAnalysisStatus(status);
        record.setTranscriptVersion(0);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setDeleted(false);
        interviewRecordMapper.insert(record);
        return record.getId();
    }

    private Long insertTestJob(Long interviewId, JobStatus status, MqSendStatus mqSendStatus, LocalDateTime createdAt) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(status);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setMqSendStatus(mqSendStatus);
        job.setMqSendRetryCount(0);
        job.setCreatedAt(createdAt);
        store.insertJob(job);
        return job.getId();
    }

    private void cleanup(Long interviewId, List<Long> jobIds) {
        for (Long jobId : jobIds) {
            if (jobId != null) {
                analysisJobMapper.deleteById(jobId);
            }
        }
        if (interviewId != null) {
            interviewRecordMapper.deleteById(interviewId);
        }
    }

    private static Map<String, String> loadDotEnv() {
        Map<String, String> map = new HashMap<>();
        List<Path> candidates = List.of(Path.of("../.env"), Path.of(".env"));
        for (Path path : candidates) {
            if (!Files.exists(path)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(path)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int idx = trimmed.indexOf('=');
                    if (idx > 0) {
                        String key = trimmed.substring(0, idx).trim();
                        String value = trimmed.substring(idx + 1).trim();
                        map.putIfAbsent(key, value);
                    }
                }
            } catch (IOException ignored) {
                // ignore unreadable .env
            }
        }
        return map;
    }

    private static String resolve(String key, Map<String, String> dotEnv, String fallback) {
        String envVal = System.getenv(key);
        if (envVal != null && !envVal.isBlank()) {
            return envVal;
        }
        String fileVal = dotEnv.get(key);
        if (fileVal != null && !fileVal.isBlank()) {
            return fileVal;
        }
        return fallback;
    }
}
