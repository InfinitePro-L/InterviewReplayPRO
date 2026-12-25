package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnalysisDlqConsumerTest {

    private InMemoryPipelineStore store;
    private AnalysisDlqConsumer dlqConsumer;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        dlqConsumer = new AnalysisDlqConsumer(store, InMemoryPipelineStore.newTransactionManager());
    }

    @Test
    void marksLatestNonTerminalJobAndInterviewFailed() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCODING);

        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    @Test
    void staleDeadLetterNeverOverwritesNewerJobOrCompletedInterview() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACTING);
        AnalysisJob oldJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCODING);
        AnalysisJob newerJob = insertJob(record.getId(), JobType.EXTRACT_QA, JobStatus.RUNNING, JobStage.EXTRACTING);

        // Delayed DLQ for oldJob arrives while newerJob is active.
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                oldJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));

        assertThat(store.findJobById(oldJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findJobById(newerJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);

        // Now interview completes; delayed DLQ for newerJob must also NOT overwrite COMPLETED.
        record.setAnalysisStatus(AnalysisStatus.COMPLETED);
        newerJob.setStatus(JobStatus.SUCCEEDED);
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                newerJob.getId(), record.getId(), JobType.EXTRACT_QA, false, 1));

        assertThat(store.findJobById(newerJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
    }

    @Test
    void c03StaleGenerationDlqDoesNotFailReclaimedGenerationTwoOrRunningJob() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCRIBING);
        job.setDispatchGeneration(2);
        job.setMqSendStatus(MqSendStatus.PENDING);

        // Gen-1 DLQ arrives after lease reaper bumped job to gen-2 QUEUED -> must be ignored.
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(store.findJobById(job.getId()).getDispatchGeneration()).isEqualTo(2);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.TRANSCRIBING);

        // Same-generation DLQ arriving while job is RUNNING must also be ignored (only QUEUED can be dead-lettered).
        job.setStatus(JobStatus.RUNNING);
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 2));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.TRANSCRIBING);
    }

    @Test
    void c04LegacyNullGenerationDlqPromotesQueuedSentJobOnceInsteadOfFailingOrSticking() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCODING);
        job.setDispatchGeneration(1);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setMqSendRetryCount(3);

        // Legacy V2 DLQ message (dispatchGeneration == null) must NOT fail the job; promotes to gen=2 + PENDING.
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        AnalysisJob promoted = store.findJobById(job.getId());
        assertThat(promoted.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(promoted.getDispatchGeneration()).isEqualTo(2);
        assertThat(promoted.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
        assertThat(promoted.getMqSendRetryCount()).isZero();
        assertThat(promoted.getMqLastSendAt()).isNotNull();
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);

        // Duplicate legacy DLQ message is safely ignored once generation == 2.
        promoted.setMqSendRetryCount(1);
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));
        assertThat(store.findJobById(job.getId()).getDispatchGeneration()).isEqualTo(2);
        assertThat(store.findJobById(job.getId()).getMqSendRetryCount()).isEqualTo(1);
    }

    @Test
    void c05ProofreadingStageDlqSetsProofreadFailedInsteadOfTranscribeFailed() {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.PROOFREADING);

        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false, 1));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);
    }

    @Test
    void cancelsJobWhenInterviewDeleted() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobType.EXTRACT_QA, JobStatus.QUEUED, JobStage.EXTRACTING);
        record.setDeleted(true);

        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(
                job.getId(), record.getId(), JobType.EXTRACT_QA, false, 1));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("DlqCo");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(Long interviewId, JobType type, JobStatus status, JobStage stage) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(status);
        job.setCurrentStage(stage);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }
}
