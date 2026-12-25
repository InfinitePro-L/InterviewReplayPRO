package com.interviewreplay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface AudioUploadSessionMapper extends BaseMapper<AudioUploadSession> {

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE interview_id = #{interviewId}
            ORDER BY id ASC
            """)
    List<AudioUploadSession> findAllByInterviewId(@Param("interviewId") Long interviewId);

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE interview_id = #{interviewId}
              AND status IN ('UPLOADING', 'COMPLETING')
            LIMIT 1
            """)
    AudioUploadSession findActiveByInterviewId(@Param("interviewId") Long interviewId);

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE interview_id = #{interviewId}
              AND upload_id = #{uploadId}
            LIMIT 1
            """)
    AudioUploadSession findByInterviewIdAndUploadId(
            @Param("interviewId") Long interviewId,
            @Param("uploadId") String uploadId);

    @Update("""
            UPDATE audio_upload_session
            SET status = #{toStatus}, updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = #{fromStatus}
            """)
    int compareAndSetStatus(
            @Param("uploadId") String uploadId,
            @Param("fromStatus") UploadSessionStatus fromStatus,
            @Param("toStatus") UploadSessionStatus toStatus);

    @Update("""
            UPDATE audio_upload_session
            SET status = 'COMPLETED', completed_at = #{completedAt}, updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'COMPLETING'
            """)
    int markCompleted(
            @Param("uploadId") String uploadId,
            @Param("completedAt") LocalDateTime completedAt);

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE status = 'COMPLETING'
              AND updated_at <= #{cutoff}
            ORDER BY id ASC
            """)
    List<AudioUploadSession> findStuckCompletingSessions(@Param("cutoff") LocalDateTime cutoff);

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE status = 'UPLOADING'
              AND expires_at <= CURRENT_TIMESTAMP
            ORDER BY expires_at ASC, id ASC
            LIMIT #{limit}
            """)
    List<AudioUploadSession> findExpiredUploadingSessions(@Param("limit") int limit);

    @Update("""
            UPDATE audio_upload_session
            SET status = 'EXPIRED', updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'UPLOADING'
              AND expires_at <= CURRENT_TIMESTAMP
            """)
    int expireUploadingSessionIfExpired(@Param("uploadId") String uploadId);

    @Update("""
            UPDATE audio_upload_session
            SET status = 'COMPLETING', updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'UPLOADING'
              AND expires_at > CURRENT_TIMESTAMP
            """)
    int claimUploadingForCompleting(@Param("uploadId") String uploadId);

    @Update("""
            UPDATE audio_upload_session
            SET status = #{toStatus}, updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'COMPLETING'
              AND updated_at > TIMESTAMPADD(SECOND, -#{timeoutSeconds}, CURRENT_TIMESTAMP)
            """)
    int compareAndSetCompletingIfNotTimedOut(
            @Param("uploadId") String uploadId,
            @Param("toStatus") UploadSessionStatus toStatus,
            @Param("timeoutSeconds") long timeoutSeconds);

    @Update("""
            UPDATE audio_upload_session
            SET status = #{toStatus}, updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'COMPLETING'
              AND updated_at <= TIMESTAMPADD(SECOND, -#{timeoutSeconds}, CURRENT_TIMESTAMP)
            """)
    int compareAndSetCompletingIfTimedOut(
            @Param("uploadId") String uploadId,
            @Param("toStatus") UploadSessionStatus toStatus,
            @Param("timeoutSeconds") long timeoutSeconds);

    @Update("""
            UPDATE audio_upload_session
            SET status = 'EXPIRED', updated_at = CURRENT_TIMESTAMP
            WHERE upload_id = #{uploadId}
              AND status = 'COMPLETING'
              AND updated_at <= TIMESTAMPADD(SECOND, -#{timeoutSeconds}, CURRENT_TIMESTAMP)
              AND expires_at <= CURRENT_TIMESTAMP
            """)
    int expireTimedOutCompletingSession(
            @Param("uploadId") String uploadId,
            @Param("timeoutSeconds") long timeoutSeconds);

    @Select("""
            SELECT id, user_id, original_audio_key, analysis_status, deleted, audio_md5
            FROM interview_record
            WHERE id = #{interviewId}
            FOR UPDATE
            """)
    InterviewRecord lockInterviewRecordForUpdate(@Param("interviewId") Long interviewId);

    @Select("""
            SELECT * FROM audio_upload_session
            WHERE interview_id = #{interviewId}
              AND upload_id = #{uploadId}
            LIMIT 1
            FOR UPDATE
            """)
    AudioUploadSession findByInterviewIdAndUploadIdForUpdate(
            @Param("interviewId") Long interviewId,
            @Param("uploadId") String uploadId);
}
