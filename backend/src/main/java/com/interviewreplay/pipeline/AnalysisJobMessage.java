package com.interviewreplay.pipeline;

import com.interviewreplay.common.JobType;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class AnalysisJobMessage {
    private Long jobId;
    private Long interviewId;
    private JobType jobType;
    private boolean resumeAsrPolling;
    private Integer dispatchGeneration;
    /** 发起任务的 HTTP 请求 traceId，消费者据此恢复 MDC，实现跨 MQ 的链路串联 */
    private String traceId;

    public AnalysisJobMessage(Long jobId, Long interviewId, JobType jobType, boolean resumeAsrPolling) {
        this(jobId, interviewId, jobType, resumeAsrPolling, null, null);
    }

    public AnalysisJobMessage(Long jobId, Long interviewId, JobType jobType, boolean resumeAsrPolling,
            Integer dispatchGeneration) {
        this(jobId, interviewId, jobType, resumeAsrPolling, dispatchGeneration, null);
    }

    public AnalysisJobMessage(Long jobId, Long interviewId, JobType jobType, boolean resumeAsrPolling,
            Integer dispatchGeneration, String traceId) {
        this.jobId = jobId;
        this.interviewId = interviewId;
        this.jobType = jobType;
        this.resumeAsrPolling = resumeAsrPolling;
        this.dispatchGeneration = dispatchGeneration;
        this.traceId = traceId;
    }
}
