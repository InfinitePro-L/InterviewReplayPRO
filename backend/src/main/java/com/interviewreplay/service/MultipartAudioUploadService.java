package com.interviewreplay.service;

import com.aliyun.oss.OSSException;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitRequest;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.SignPartsRequest;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.entity.dto.SignedPartUrl;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.integration.storage.UploadedPartInfo;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MultipartAudioUploadService {
    private static final Logger log = LoggerFactory.getLogger(MultipartAudioUploadService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("mp3", "m4a", "wav", "aac", "flac", "ogg");
    private static final Pattern MD5_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
    private static final int MAX_SIGN_PARTS_BATCH = 100;
    private static final int MAX_ACTIVE_RESOLUTION_ATTEMPTS = 3;
    private static final long MIN_COMPLETING_TIMEOUT_SECONDS = 5L;
    private static final long DEFAULT_COMPLETING_TIMEOUT_SECONDS = 120L;
    private static final long OWNER_WINDOW_SAFETY_MARGIN_SECONDS = 2L;
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private enum CompletingRecoveryResult {
        COMPLETED,
        ROLLED_BACK_TO_UPLOADING,
        EXPIRED_OR_ABORTED,
        STILL_PENDING
    }

    private enum BindOutcome {
        BOUND,
        ALREADY_BOUND_SAME_OBJECT,
        UNBOUND_NEEDS_DELETE,
        SESSION_LOST,
        INCONSISTENT_BOUND_SESSION
    }

    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final AnalysisJobMapper analysisJobMapper;
    private final AudioUploadSessionMapper sessionMapper;
    private final AudioStorageService audioStorageService;
    private final AnalysisDispatcher analysisDispatcher;
    private final OssProperties ossProperties;
    private final TransactionTemplate transactionTemplate;
    private LongSupplier nanoTimeSupplier = System::nanoTime;

    public MultipartAudioUploadService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            AudioUploadSessionMapper sessionMapper,
            AudioStorageService audioStorageService,
            AnalysisDispatcher analysisDispatcher,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.sessionMapper = sessionMapper;
        this.audioStorageService = audioStorageService;
        this.analysisDispatcher = analysisDispatcher;
        this.ossProperties = ossProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    void setNanoTimeSupplier(LongSupplier nanoTimeSupplier) {
        this.nanoTimeSupplier = nanoTimeSupplier != null ? nanoTimeSupplier : System::nanoTime;
    }

    public MultipartInitResponse init(Long interviewId, MultipartInitRequest request) {
        if (request == null || request.fileSize() == null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String extension = extractAndValidateExtension(request.fileName());
        long maxSize = ossProperties.getMaxMultipartFileSize();
        long fileSize = request.fileSize();
        if (fileSize < 1 || fileSize > maxSize) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件大小超出允许范围");
        }
        String normalizedMd5 = normalizeAndValidateMd5(request.fileMd5());
        String contentType = hasText(request.contentType()) ? request.contentType().trim() : DEFAULT_CONTENT_TYPE;

        InterviewRecord record = requireUploadableInterview(interviewId);

        int partSize = ossProperties.getPartSize();
        int totalParts = calculateTotalParts(fileSize, partSize);
        LocalDateTime now = LocalDateTime.now();

        boolean resolvedActive = false;
        boolean stateChanged = false;
        for (int attempt = 0; attempt < MAX_ACTIVE_RESOLUTION_ATTEMPTS; attempt++) {
            now = LocalDateTime.now();
            AudioUploadSession active = sessionMapper.findActiveByInterviewId(interviewId);
            if (active == null) {
                resolvedActive = true;
                break;
            }
            if (active.getStatus() == UploadSessionStatus.COMPLETING) {
                if (!isCompletingTimedOut(active, now)) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "文件正在合并中，请稍候");
                }
                CompletingRecoveryResult recovery = recoverStuckCompletingSessionInternal(active);
                stateChanged = true;
                if (recovery == CompletingRecoveryResult.COMPLETED) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "音频已完成合并，无需重复上传");
                }
                continue;
            }
            if (isExpired(active, now)) {
                stateChanged = true;
                if (expireSessionAndAbort(active)) {
                    resolvedActive = true;
                    break;
                }
                checkSessionDidNotComplete(interviewId, active.getUploadId());
                continue;
            }
            if (!isSameFileSession(active, normalizedMd5, fileSize, partSize)) {
                stateChanged = true;
                if (abortSession(active)) {
                    resolvedActive = true;
                    break;
                }
                checkSessionDidNotComplete(interviewId, active.getUploadId());
                continue;
            }
            try {
                List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                        active.getObjectKey(), active.getUploadId());
                return toInitResponse(active, true, uploadedParts);
            } catch (OSSException ex) {
                if (isNoSuchUpload(ex)) {
                    stateChanged = true;
                    // F1: OSS uploadId disappeared — probe whether a late merge actually created the object
                    if (audioStorageService.doesObjectExist(active.getObjectKey())) {
                        int claimedForBind = sessionMapper.compareAndSetStatus(
                                active.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING);
                        if (claimedForBind == 1) {
                            CompletingRecoveryResult recovery = recoverConfirmedMergedObject(active);
                            if (recovery == CompletingRecoveryResult.COMPLETED) {
                                throw new BusinessException(ErrorCode.INVALID_STATE, "音频已完成合并，无需重复上传");
                            }
                            continue;
                        }
                        checkSessionDidNotComplete(interviewId, active.getUploadId());
                        continue;
                    }
                    int expired = sessionMapper.compareAndSetStatus(
                            active.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED);
                    if (expired == 1) {
                        cleanupUnboundLateObjectIfExists(interviewId, active.getObjectKey());
                        resolvedActive = true;
                        break;
                    }
                    checkSessionDidNotComplete(interviewId, active.getUploadId());
                    continue;
                }
                throw ex;
            }
        }
        if (!resolvedActive) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态已变更，请重试");
        }
        if (stateChanged) {
            record = requireUploadableInterview(interviewId);
        }

        String objectKey = buildOriginalObjectKey(interviewId, extension);
        String uploadId = audioStorageService.initiateMultipartUpload(objectKey, contentType);
        Duration sessionTtl = ossProperties.getSessionTtl() != null
                ? ossProperties.getSessionTtl()
                : Duration.ofHours(24);

        AudioUploadSession session = new AudioUploadSession();
        session.setUserId(record.getUserId() != null ? record.getUserId() : 1L);
        session.setInterviewId(interviewId);
        session.setFileName(request.fileName().trim());
        session.setContentType(contentType);
        session.setFileMd5(normalizedMd5);
        session.setFileSize(fileSize);
        session.setPartSize(partSize);
        session.setTotalParts(totalParts);
        session.setObjectKey(objectKey);
        session.setUploadId(uploadId);
        session.setStatus(UploadSessionStatus.UPLOADING);
        session.setExpiresAt(now.plus(sessionTtl));

        // F4: Insert inside a short transaction locking interview_record FOR UPDATE (global order: record -> session)
        // so concurrent delete or legacy upload binding cannot interleave with active session creation.
        try {
            transactionTemplate.executeWithoutResult(txStatus -> {
                InterviewRecord locked = sessionMapper.lockInterviewRecordForUpdate(interviewId);
                if (locked == null || Boolean.TRUE.equals(locked.getDeleted())) {
                    throw new BusinessException(ErrorCode.NOT_FOUND, "记录不存在或已删除");
                }
                if ((locked.getAnalysisStatus() != null && locked.getAnalysisStatus() != AnalysisStatus.PENDING)
                        || hasText(locked.getOriginalAudioKey())) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许上传音频");
                }
                sessionMapper.insert(session);
            });
            return toInitResponse(session, false, List.of());
        } catch (BusinessException ex) {
            safeAbortMultipartUpload(objectKey, uploadId);
            throw ex;
        } catch (DuplicateKeyException ex) {
            safeAbortMultipartUpload(objectKey, uploadId);
            AudioUploadSession winner = sessionMapper.findActiveByInterviewId(interviewId);
            if (winner != null
                    && winner.getStatus() == UploadSessionStatus.UPLOADING
                    && isSameFileSession(winner, normalizedMd5, fileSize, partSize)) {
                List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                        winner.getObjectKey(), winner.getUploadId());
                return toInitResponse(winner, true, uploadedParts);
            }
            throw new BusinessException(ErrorCode.INVALID_STATE, "存在并发上传会话，请重试");
        } catch (RuntimeException ex) {
            // B2: Never abort solely based on a plain SELECT returning null (original insert may still be committing).
            // Only abort if a locked current-read proves the insert can no longer succeed.
            if (canSafelyAbortUncommittedInit(interviewId, uploadId)) {
                safeAbortMultipartUpload(objectKey, uploadId);
            } else {
                log.warn("Ambiguous DB error inserting upload session uploadId={}, objectKey={}; skipped blind OSS abort",
                        uploadId, objectKey);
            }
            throw ex;
        }
    }

    public SignPartsResponse signParts(Long interviewId, String uploadId, SignPartsRequest request) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        if ((record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING)
                || hasText(record.getOriginalAudioKey())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许签发分片链接");
        }
        if (request == null || request.partNumbers() == null || request.partNumbers().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "分片编号列表不能为空");
        }

        AudioUploadSession session = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        if (session == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
        }
        if (session.getStatus() != UploadSessionStatus.UPLOADING) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态不允许签发分片链接");
        }
        if (isExpired(session, LocalDateTime.now())) {
            if (expireSessionAndAbort(session)) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
            }
            AudioUploadSession latest = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
            if (latest != null && latest.getStatus() == UploadSessionStatus.COMPLETING) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "文件正在合并中，请稍候");
            }
            if (latest != null && latest.getStatus() == UploadSessionStatus.COMPLETED) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已完成");
            }
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
        }

        LinkedHashSet<Integer> distinctParts = new LinkedHashSet<>();
        for (Integer partNumber : request.partNumbers()) {
            if (partNumber == null || partNumber < 1 || partNumber > session.getTotalParts()) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "分片编号超出范围");
            }
            distinctParts.add(partNumber);
        }
        if (distinctParts.size() > MAX_SIGN_PARTS_BATCH) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "单次签发分片数量不能超过 100");
        }

        Duration ttl = ossProperties.getPartSignedUrlTtl();
        List<SignedPartUrl> urls = new ArrayList<>(distinctParts.size());
        OffsetDateTime expiresAt = null;
        for (Integer partNumber : distinctParts) {
            PresignedUrlResult signed = audioStorageService.generatePresignedPartUploadUrl(
                    session.getObjectKey(), session.getUploadId(), partNumber, ttl);
            if (expiresAt == null) {
                expiresAt = signed.expiresAt();
            }
            urls.add(new SignedPartUrl(partNumber, signed.url()));
        }
        return new SignPartsResponse(expiresAt, urls);
    }

    public JobAccepted complete(Long interviewId, String uploadId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        AudioUploadSession session = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        if (session == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
        }

        long timeoutSeconds = resolveCompletingTimeoutSeconds();
        long claimedAtNanos = nanoTimeSupplier.getAsLong();
        int claimed = sessionMapper.claimUploadingForCompleting(uploadId);
        if (claimed == 0) {
            AudioUploadSession current = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
            if (current == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
            }
            if (current.getStatus() == UploadSessionStatus.COMPLETED) {
                return buildIdempotentAccepted(interviewId);
            }
            if (current.getStatus() == UploadSessionStatus.UPLOADING) {
                if (isExpired(current, LocalDateTime.now())) {
                    expireSessionAndAbort(current);
                    throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
                }
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态已变更，请重试");
            }
            if (current.getStatus() == UploadSessionStatus.COMPLETING) {
                if (!isCompletingTimedOut(current, LocalDateTime.now())) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "文件正在合并中，请稍候");
                }
                CompletingRecoveryResult recovery = recoverStuckCompletingSessionInternal(current);
                if (recovery == CompletingRecoveryResult.COMPLETED) {
                    return buildIdempotentAccepted(interviewId);
                }
                if (recovery == CompletingRecoveryResult.EXPIRED_OR_ABORTED) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已失效，请重新初始化");
                }
                claimedAtNanos = nanoTimeSupplier.getAsLong();
                int reclaimed = sessionMapper.claimUploadingForCompleting(uploadId);
                if (reclaimed == 0) {
                    AudioUploadSession latest = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
                    if (latest != null && latest.getStatus() == UploadSessionStatus.COMPLETED) {
                        return buildIdempotentAccepted(interviewId);
                    }
                    if (latest != null && latest.getStatus() == UploadSessionStatus.UPLOADING
                            && isExpired(latest, LocalDateTime.now())) {
                        expireSessionAndAbort(latest);
                        throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
                    }
                    throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态已变更，请重试");
                }
                session = current;
            } else {
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已结束或已取消");
            }
        }

        if ((record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING)
                || hasText(record.getOriginalAudioKey())) {
            // F8: If interview already bound THIS session's object, reconcile idempotently;
            // otherwise this session permanently lost binding eligibility — abort only if still owning COMPLETING.
            if (session.getObjectKey().equals(record.getOriginalAudioKey())) {
                BindOutcome reconcile = bindObjectAndMarkSession(session);
                if (reconcile == BindOutcome.ALREADY_BOUND_SAME_OBJECT) {
                    return buildIdempotentAccepted(interviewId);
                }
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态异常，请稍后重试");
            }
            if (isWithinOwnerWindow(claimedAtNanos, timeoutSeconds)
                    && sessionMapper.compareAndSetCompletingIfNotTimedOut(
                            uploadId, UploadSessionStatus.ABORTED, timeoutSeconds) == 1) {
                safeAbortMultipartUpload(session.getObjectKey(), uploadId);
                cleanupUnboundLateObjectIfExists(interviewId, session.getObjectKey());
            }
            throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许合并音频");
        }

        boolean alreadyMergedInOss = false;
        List<UploadedPartInfo> validatedParts = null;
        try {
            List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                    session.getObjectKey(), uploadId);
            validatedParts = validateParts(session, uploadedParts);
        } catch (OSSException ex) {
            if (isNoSuchUpload(ex)) {
                boolean exists;
                try {
                    exists = audioStorageService.doesObjectExist(session.getObjectKey());
                } catch (RuntimeException probeEx) {
                    log.warn("Probe doesObjectExist failed after NoSuchUpload during listUploadedParts for uploadId={}: {}",
                            uploadId, probeEx.getMessage());
                    throw ex;
                }
                if (exists) {
                    alreadyMergedInOss = true;
                } else {
                    transitionOwnedCompletingIfStillValid(
                            uploadId, UploadSessionStatus.EXPIRED, claimedAtNanos, timeoutSeconds);
                    throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
                }
            } else {
                transitionOwnedCompletingIfStillValid(
                        uploadId, UploadSessionStatus.UPLOADING, claimedAtNanos, timeoutSeconds);
                throw ex;
            }
        } catch (RuntimeException ex) {
            transitionOwnedCompletingIfStillValid(
                    uploadId, UploadSessionStatus.UPLOADING, claimedAtNanos, timeoutSeconds);
            throw ex;
        }

        if (!alreadyMergedInOss) {
            try {
                audioStorageService.completeMultipartUpload(session.getObjectKey(), uploadId, validatedParts);
            } catch (RuntimeException ex) {
                boolean exists;
                try {
                    exists = audioStorageService.doesObjectExist(session.getObjectKey());
                } catch (RuntimeException probeEx) {
                    log.warn("Probe doesObjectExist failed after completeMultipartUpload error for uploadId={}, objectKey={}; "
                            + "keeping session in COMPLETING: {}",
                            uploadId, session.getObjectKey(), probeEx.getMessage());
                    throw ex;
                }
                if (!exists) {
                    log.warn("completeMultipartUpload failed and object not yet confirmed for uploadId={}, objectKey={}; "
                            + "keeping session in COMPLETING for delayed recovery: {}",
                            uploadId, session.getObjectKey(), ex.getMessage());
                    throw ex;
                }
                log.info("completeMultipartUpload threw {}, but OSS object {} exists; proceeding to bind",
                        ex.getClass().getSimpleName(), session.getObjectKey());
            }
        }

        BindOutcome bindOutcome = bindObjectAndMarkSession(session);
        if (bindOutcome == BindOutcome.BOUND) {
            return dispatchBoundUploadIdempotently(interviewId, session.getObjectKey());
        }
        if (bindOutcome == BindOutcome.ALREADY_BOUND_SAME_OBJECT) {
            return buildIdempotentAccepted(interviewId);
        }
        if (bindOutcome == BindOutcome.INCONSISTENT_BOUND_SESSION) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态异常，请稍后重试");
        }
        if (bindOutcome == BindOutcome.UNBOUND_NEEDS_DELETE) {
            audioStorageService.deleteIfExists(session.getObjectKey());
            sessionMapper.compareAndSetStatus(
                    uploadId, UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
            throw new BusinessException(ErrorCode.INVALID_STATE, "档案已删除或状态已变更");
        }

        AudioUploadSession latestSession = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        InterviewRecord latestRecord = interviewRecordMapper.selectById(interviewId);
        if (latestSession != null
                && latestSession.getStatus() == UploadSessionStatus.COMPLETED
                && latestRecord != null
                && !Boolean.TRUE.equals(latestRecord.getDeleted())
                && session.getObjectKey().equals(latestRecord.getOriginalAudioKey())) {
            return buildIdempotentAccepted(interviewId);
        }
        if (latestSession != null && latestSession.getStatus() == UploadSessionStatus.UPLOADING) {
            // F2 defense-in-depth: if session was unexpectedly rolled back to UPLOADING after OSS merge succeeded,
            // reclaim COMPLETING and converge binding or cleanup so the merged object is never orphaned.
            if (sessionMapper.compareAndSetStatus(
                    uploadId, UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING) == 1) {
                CompletingRecoveryResult recovery = recoverConfirmedMergedObject(session);
                if (recovery == CompletingRecoveryResult.COMPLETED) {
                    return buildIdempotentAccepted(interviewId);
                }
            }
        }
        if ((latestRecord == null
                || Boolean.TRUE.equals(latestRecord.getDeleted())
                || !session.getObjectKey().equals(latestRecord.getOriginalAudioKey()))
                && (latestSession == null
                || latestSession.getStatus() == UploadSessionStatus.ABORTED
                || latestSession.getStatus() == UploadSessionStatus.EXPIRED)) {
            safeDeleteObjectIfExists(session.getObjectKey());
        }
        throw new BusinessException(ErrorCode.INVALID_STATE, "档案已删除或上传会话状态已变更");
    }

    /**
     * Scan and recover all upload sessions stuck in COMPLETING beyond completingTimeout.
     */
    public int recoverStuckCompletingSessions() {
        LocalDateTime cutoff = LocalDateTime.now().minus(resolveCompletingTimeout());
        List<AudioUploadSession> stuckSessions = sessionMapper.findStuckCompletingSessions(cutoff);
        if (stuckSessions == null || stuckSessions.isEmpty()) {
            return 0;
        }
        int recovered = 0;
        for (AudioUploadSession session : stuckSessions) {
            try {
                CompletingRecoveryResult result = recoverStuckCompletingSessionInternal(session);
                if (result != CompletingRecoveryResult.STILL_PENDING) {
                    recovered++;
                }
            } catch (Exception ex) {
                log.warn("Failed to recover stuck COMPLETING upload session {}: {}",
                        session.getUploadId(), ex.getMessage());
            }
        }
        return recovered;
    }

    /**
     * Recover a session stuck in COMPLETING state beyond completingTimeout.
     *
     * @return true if the merged OSS object exists and session was compensated to COMPLETED;
     *         false otherwise (rolled back to UPLOADING or terminated as EXPIRED/ABORTED).
     */
    public boolean recoverStuckCompletingSession(AudioUploadSession session) {
        return recoverStuckCompletingSessionInternal(session) == CompletingRecoveryResult.COMPLETED;
    }

    private CompletingRecoveryResult recoverStuckCompletingSessionInternal(AudioUploadSession session) {
        LocalDateTime now = LocalDateTime.now();
        if (session == null || !isCompletingTimedOut(session, now)) {
            return CompletingRecoveryResult.STILL_PENDING;
        }
        long timeoutSeconds = resolveCompletingTimeoutSeconds();

        boolean exists = audioStorageService.doesObjectExist(session.getObjectKey());
        if (exists) {
            return recoverConfirmedMergedObject(session);
        }

        InterviewRecord record = interviewRecordMapper.selectById(session.getInterviewId());
        if (record == null
                || Boolean.TRUE.equals(record.getDeleted())
                || hasText(record.getOriginalAudioKey())
                || (record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING)) {
            if (record != null
                    && !Boolean.TRUE.equals(record.getDeleted())
                    && session.getObjectKey().equals(record.getOriginalAudioKey())) {
                return recoverConfirmedMergedObject(session);
            }
            // B1 + F3: Acquire timed-out DB ownership BEFORE destructive OSS abort/delete so a stale snapshot
            // can never interfere with a fresh COMPLETING attempt. Then abort + clean any late-merged object.
            int aborted = sessionMapper.compareAndSetCompletingIfTimedOut(
                    session.getUploadId(), UploadSessionStatus.ABORTED, timeoutSeconds);
            if (aborted == 1) {
                safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
                cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
                log.info("Aborted stuck COMPLETING upload session {} (interviewId={}) because interview is deleted or already bound",
                        session.getUploadId(), session.getInterviewId());
                return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
            }
            return CompletingRecoveryResult.STILL_PENDING;
        }

        try {
            audioStorageService.listUploadedParts(session.getObjectKey(), session.getUploadId());
        } catch (OSSException ex) {
            if (isNoSuchUpload(ex)) {
                if (audioStorageService.doesObjectExist(session.getObjectKey())) {
                    return recoverConfirmedMergedObject(session);
                }
                int expired = sessionMapper.compareAndSetCompletingIfTimedOut(
                        session.getUploadId(), UploadSessionStatus.EXPIRED, timeoutSeconds);
                if (expired == 1) {
                    cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
                    log.info("Expired stuck COMPLETING upload session {} (interviewId={}) after OSS confirmed NoSuchUpload",
                            session.getUploadId(), session.getInterviewId());
                    return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
                }
                return CompletingRecoveryResult.STILL_PENDING;
            }
            throw ex;
        }

        if (isExpired(session, LocalDateTime.now())) {
            // B1 + F3: Acquire atomic DB ownership (timed-out COMPLETING AND expired in DB clock)
            // BEFORE calling OSS abortMultipartUpload so a stale recovery thread can never abort a fresh C2.
            int expired = sessionMapper.expireTimedOutCompletingSession(session.getUploadId(), timeoutSeconds);
            if (expired == 1) {
                safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
                cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
                log.info("Expired timed-out COMPLETING upload session {} (interviewId={}) beyond session TTL",
                        session.getUploadId(), session.getInterviewId());
                return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
            }
            return CompletingRecoveryResult.STILL_PENDING;
        }

        // F2: Guard rollback with DB-side timeout predicate so a stale recovery thread cannot roll back a fresh COMPLETING attempt.
        int rolledBack = sessionMapper.compareAndSetCompletingIfTimedOut(
                session.getUploadId(), UploadSessionStatus.UPLOADING, timeoutSeconds);
        if (rolledBack == 1) {
            log.info("Rolled back stuck COMPLETING upload session {} (interviewId={}) to UPLOADING",
                    session.getUploadId(), session.getInterviewId());
            return CompletingRecoveryResult.ROLLED_BACK_TO_UPLOADING;
        }
        return CompletingRecoveryResult.STILL_PENDING;
    }

    private CompletingRecoveryResult recoverConfirmedMergedObject(AudioUploadSession session) {
        BindOutcome bindOutcome = bindObjectAndMarkSession(session);
        if (bindOutcome == BindOutcome.BOUND || bindOutcome == BindOutcome.ALREADY_BOUND_SAME_OBJECT) {
            dispatchPendingInterviewIfNeeded(session.getInterviewId());
            log.info("Compensated stuck COMPLETING upload session {} (interviewId={}) to COMPLETED",
                    session.getUploadId(), session.getInterviewId());
            return CompletingRecoveryResult.COMPLETED;
        }
        if (bindOutcome == BindOutcome.INCONSISTENT_BOUND_SESSION) {
            return CompletingRecoveryResult.STILL_PENDING;
        }
        if (bindOutcome == BindOutcome.UNBOUND_NEEDS_DELETE) {
            audioStorageService.deleteIfExists(session.getObjectKey());
            int aborted = sessionMapper.compareAndSetStatus(
                    session.getUploadId(), UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
            log.info("Deleted unbound merged OSS object {} and aborted upload session {} (cas={})",
                    session.getObjectKey(), session.getUploadId(), aborted);
            return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
        }

        AudioUploadSession latestSession = sessionMapper.findByInterviewIdAndUploadId(
                session.getInterviewId(), session.getUploadId());
        InterviewRecord latestRecord = interviewRecordMapper.selectById(session.getInterviewId());
        if (latestSession != null
                && latestSession.getStatus() == UploadSessionStatus.COMPLETED
                && latestRecord != null
                && !Boolean.TRUE.equals(latestRecord.getDeleted())
                && session.getObjectKey().equals(latestRecord.getOriginalAudioKey())) {
            dispatchPendingInterviewIfNeeded(session.getInterviewId());
            return CompletingRecoveryResult.COMPLETED;
        }
        if (latestSession != null && latestSession.getStatus() == UploadSessionStatus.UPLOADING) {
            // Reclaim unexpectedly rolled-back UPLOADING session so confirmed merged OSS object converges immediately.
            if (sessionMapper.compareAndSetStatus(
                    session.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING) == 1) {
                BindOutcome retryOutcome = bindObjectAndMarkSession(session);
                if (retryOutcome == BindOutcome.BOUND || retryOutcome == BindOutcome.ALREADY_BOUND_SAME_OBJECT) {
                    dispatchPendingInterviewIfNeeded(session.getInterviewId());
                    return CompletingRecoveryResult.COMPLETED;
                }
                if (retryOutcome == BindOutcome.UNBOUND_NEEDS_DELETE) {
                    audioStorageService.deleteIfExists(session.getObjectKey());
                    sessionMapper.compareAndSetStatus(
                            session.getUploadId(), UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
                    return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
                }
            }
            return CompletingRecoveryResult.STILL_PENDING;
        }
        if ((latestRecord == null
                || Boolean.TRUE.equals(latestRecord.getDeleted())
                || !session.getObjectKey().equals(latestRecord.getOriginalAudioKey()))
                && (latestSession == null
                || latestSession.getStatus() == UploadSessionStatus.ABORTED
                || latestSession.getStatus() == UploadSessionStatus.EXPIRED)) {
            safeDeleteObjectIfExists(session.getObjectKey());
            return CompletingRecoveryResult.EXPIRED_OR_ABORTED;
        }
        return CompletingRecoveryResult.STILL_PENDING;
    }

    private BindOutcome bindObjectAndMarkSession(AudioUploadSession session) {
        return transactionTemplate.execute(txStatus -> {
            int updated = interviewRecordMapper.update(
                    null,
                    Wrappers.<InterviewRecord>lambdaUpdate()
                            .eq(InterviewRecord::getId, session.getInterviewId())
                            .eq(InterviewRecord::getDeleted, false)
                            .eq(InterviewRecord::getAnalysisStatus, AnalysisStatus.PENDING)
                            .isNull(InterviewRecord::getOriginalAudioKey)
                            .set(InterviewRecord::getOriginalAudioKey, session.getObjectKey())
                            .set(InterviewRecord::getNormalizedAudioKey, null)
                            .set(InterviewRecord::getAudioDurationMs, null)
                            .set(InterviewRecord::getAudioFileSize, session.getFileSize())
                            .set(InterviewRecord::getAudioMd5, session.getFileMd5())
                            .set(InterviewRecord::getLastErrorMessage, null));
            if (updated == 1) {
                int marked = sessionMapper.markCompleted(session.getUploadId(), LocalDateTime.now());
                if (marked == 1) {
                    return BindOutcome.BOUND;
                }
                txStatus.setRollbackOnly();
                return BindOutcome.SESSION_LOST;
            }

            // Explicit current-read lock (preserving global lock order: interview_record -> audio_upload_session)
            // so REPEATABLE READ snapshots can never misclassify binding ownership.
            InterviewRecord current = sessionMapper.lockInterviewRecordForUpdate(session.getInterviewId());
            if (current != null
                    && !Boolean.TRUE.equals(current.getDeleted())
                    && session.getObjectKey().equals(current.getOriginalAudioKey())) {
                int marked = sessionMapper.markCompleted(session.getUploadId(), LocalDateTime.now());
                if (marked == 1) {
                    return BindOutcome.ALREADY_BOUND_SAME_OBJECT;
                }
                AudioUploadSession currentSession = sessionMapper.findByInterviewIdAndUploadIdForUpdate(
                        session.getInterviewId(), session.getUploadId());
                if (currentSession != null && currentSession.getStatus() == UploadSessionStatus.COMPLETED) {
                    return BindOutcome.ALREADY_BOUND_SAME_OBJECT;
                }
                log.error("Inconsistent upload session state: interviewId={} bound objectKey={}, "
                        + "but session uploadId={} has status={}",
                        session.getInterviewId(), session.getObjectKey(), session.getUploadId(),
                        currentSession != null ? currentSession.getStatus() : null);
                return BindOutcome.INCONSISTENT_BOUND_SESSION;
            }
            return BindOutcome.UNBOUND_NEEDS_DELETE;
        });
    }

    private JobAccepted dispatchBoundUploadIdempotently(Long interviewId, String boundObjectKey) {
        try {
            Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
            return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == ErrorCode.INVALID_STATE) {
                InterviewRecord latest = interviewRecordMapper.selectById(interviewId);
                if (latest != null
                        && !Boolean.TRUE.equals(latest.getDeleted())
                        && boundObjectKey.equals(latest.getOriginalAudioKey())
                        && latest.getAnalysisStatus() != null
                        && latest.getAnalysisStatus() != AnalysisStatus.PENDING) {
                    log.info("StageOne already dispatched concurrently for interviewId={} after binding {}",
                            interviewId, boundObjectKey);
                    return buildIdempotentAccepted(interviewId);
                }
            }
            throw ex;
        }
    }

    private void dispatchPendingInterviewIfNeeded(Long interviewId) {
        InterviewRecord latest = interviewRecordMapper.selectById(interviewId);
        if (latest != null
                && !Boolean.TRUE.equals(latest.getDeleted())
                && latest.getAnalysisStatus() == AnalysisStatus.PENDING) {
            try {
                analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != ErrorCode.INVALID_STATE) {
                    throw ex;
                }
                log.info("StageOne already dispatched for interviewId={} during upload recovery", interviewId);
            }
        }
    }

    private JobAccepted buildIdempotentAccepted(Long interviewId) {
        InterviewRecord latest = interviewService.requireActiveInterview(interviewId);
        if (latest.getAnalysisStatus() == AnalysisStatus.PENDING) {
            try {
                Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
                return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != ErrorCode.INVALID_STATE) {
                    throw ex;
                }
                latest = interviewService.requireActiveInterview(interviewId);
            }
        }
        AnalysisJob latestJob = analysisJobMapper.selectOne(
                Wrappers.<AnalysisJob>lambdaQuery()
                        .eq(AnalysisJob::getInterviewId, interviewId)
                        .orderByDesc(AnalysisJob::getId)
                        .last("LIMIT 1"));
        if (latestJob == null || latestJob.getId() == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "分析任务尚未就绪，请稍后重试");
        }
        AnalysisStatus status = latest.getAnalysisStatus() != null
                ? latest.getAnalysisStatus()
                : AnalysisStatus.TRANSCODING;
        return new JobAccepted(latestJob.getId(), status);
    }

    private List<UploadedPartInfo> validateParts(
            AudioUploadSession session, List<UploadedPartInfo> uploadedParts) {
        Map<Integer, UploadedPartInfo> byPartNumber = uploadedParts.stream()
                .collect(Collectors.toMap(
                        UploadedPartInfo::partNumber,
                        Function.identity(),
                        (a, b) -> b));

        int totalParts = session.getTotalParts();
        int partSize = session.getPartSize();
        long fileSize = session.getFileSize();

        List<Integer> missingParts = new ArrayList<>();
        List<Integer> invalidSizeParts = new ArrayList<>();
        List<UploadedPartInfo> validated = new ArrayList<>(totalParts);

        for (int partNumber = 1; partNumber <= totalParts; partNumber++) {
            UploadedPartInfo part = byPartNumber.get(partNumber);
            if (part == null) {
                missingParts.add(partNumber);
                continue;
            }
            long expectedSize = expectedPartSize(partNumber, totalParts, partSize, fileSize);
            if (part.size() != expectedSize) {
                invalidSizeParts.add(partNumber);
                continue;
            }
            validated.add(part);
        }

        if (!missingParts.isEmpty() || !invalidSizeParts.isEmpty()) {
            StringBuilder detail = new StringBuilder("分片校验失败");
            if (!missingParts.isEmpty()) {
                detail.append("，缺失分片: ").append(missingParts);
            }
            if (!invalidSizeParts.isEmpty()) {
                detail.append("，大小不符分片: ").append(invalidSizeParts);
            }
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, detail.toString());
        }
        return validated;
    }

    private long expectedPartSize(int partNumber, int totalParts, int partSize, long fileSize) {
        if (partNumber < totalParts) {
            return partSize;
        }
        return fileSize - (long) (totalParts - 1) * partSize;
    }

    private boolean expireSessionAndAbort(AudioUploadSession session) {
        int updated = sessionMapper.compareAndSetStatus(
                session.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED);
        if (updated == 1) {
            safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
            cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
            return true;
        }
        return false;
    }

    private boolean abortSession(AudioUploadSession session) {
        int updated = sessionMapper.compareAndSetStatus(
                session.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.ABORTED);
        if (updated == 1) {
            safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
            cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
            return true;
        }
        return false;
    }

    /**
     * F1 defense: if an earlier timed-out merge completed late in OSS right before abort/expire,
     * abortMultipartUpload silently receives NoSuchUpload. Verify object absence and delete it
     * only after confirming the interview does not reference this key.
     */
    private void cleanupUnboundLateObjectIfExists(Long interviewId, String objectKey) {
        try {
            if (!audioStorageService.doesObjectExist(objectKey)) {
                return;
            }
            InterviewRecord latest = interviewRecordMapper.selectById(interviewId);
            if (latest != null
                    && !Boolean.TRUE.equals(latest.getDeleted())
                    && objectKey.equals(latest.getOriginalAudioKey())) {
                return;
            }
            audioStorageService.deleteIfExists(objectKey);
            log.info("Deleted late-merged unbound OSS object {} for interviewId={}", objectKey, interviewId);
        } catch (RuntimeException ex) {
            log.warn("Best-effort cleanup check for late-merged objectKey={} failed: {}", objectKey, ex.getMessage());
        }
    }

    /**
     * B2: Only abort the freshly created OSS multipart upload when a locked current-read proves
     * the original insert transaction cannot possibly have committed or commit later.
     */
    private boolean canSafelyAbortUncommittedInit(Long interviewId, String uploadId) {
        try {
            return Boolean.TRUE.equals(transactionTemplate.execute(txStatus -> {
                InterviewRecord locked = sessionMapper.lockInterviewRecordForUpdate(interviewId);
                if (locked == null
                        || Boolean.TRUE.equals(locked.getDeleted())
                        || hasText(locked.getOriginalAudioKey())
                        || (locked.getAnalysisStatus() != null && locked.getAnalysisStatus() != AnalysisStatus.PENDING)) {
                    return true;
                }
                AudioUploadSession active = sessionMapper.findActiveByInterviewId(interviewId);
                if (active != null && !uploadId.equals(active.getUploadId())) {
                    return true;
                }
                // Interview is still PENDING+NULL and no other active session exists; original insert may still be in flight.
                return false;
            }));
        } catch (RuntimeException ex) {
            log.warn("Failed to lock interviewId={} for uncommitted init verification (uploadId={}): {}",
                    interviewId, uploadId, ex.getMessage());
            return false;
        }
    }

    /**
     * B1: Only roll back or expire a COMPLETING session from the originating complete() request
     * while it is strictly inside its local ownership window (before any timeout recovery could reclaim it),
     * AND enforce the matching non-timed-out DB predicate.
     */
    private void transitionOwnedCompletingIfStillValid(
            String uploadId,
            UploadSessionStatus targetStatus,
            long claimedAtNanos,
            long timeoutSeconds) {
        if (!isWithinOwnerWindow(claimedAtNanos, timeoutSeconds)) {
            log.warn("Skipped {} transition for uploadId={}: local ownership window elapsed; deferring to recovery",
                    targetStatus, uploadId);
            return;
        }
        int updated = sessionMapper.compareAndSetCompletingIfNotTimedOut(uploadId, targetStatus, timeoutSeconds);
        if (updated == 0) {
            log.warn("Skipped {} transition for uploadId={}: COMPLETING ownership already moved",
                    targetStatus, uploadId);
        }
    }

    private boolean isWithinOwnerWindow(long claimedAtNanos, long timeoutSeconds) {
        long ownerWindowSeconds = timeoutSeconds > OWNER_WINDOW_SAFETY_MARGIN_SECONDS * 2
                ? timeoutSeconds - OWNER_WINDOW_SAFETY_MARGIN_SECONDS
                : Math.max(1L, timeoutSeconds / 2);
        long elapsedNanos = Math.max(0L, nanoTimeSupplier.getAsLong() - claimedAtNanos);
        return elapsedNanos < Duration.ofSeconds(ownerWindowSeconds).toNanos();
    }

    private Duration resolveCompletingTimeout() {
        return Duration.ofSeconds(resolveCompletingTimeoutSeconds());
    }

    private long resolveCompletingTimeoutSeconds() {
        Duration configured = ossProperties.getCompletingTimeout();
        if (configured == null || configured.isZero() || configured.isNegative()) {
            return DEFAULT_COMPLETING_TIMEOUT_SECONDS;
        }
        return Math.max(MIN_COMPLETING_TIMEOUT_SECONDS, configured.getSeconds());
    }

    private void checkSessionDidNotComplete(Long interviewId, String uploadId) {
        AudioUploadSession latest = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        if (latest != null && latest.getStatus() == UploadSessionStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "音频已完成合并，无需重复上传");
        }
    }

    private InterviewRecord requireUploadableInterview(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        if ((record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING)
                || hasText(record.getOriginalAudioKey())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许上传音频");
        }
        return record;
    }

    private void safeDeleteObjectIfExists(String objectKey) {
        try {
            audioStorageService.deleteIfExists(objectKey);
        } catch (RuntimeException ex) {
            log.warn("Best-effort deleteIfExists failed for objectKey={}: {}", objectKey, ex.getMessage());
        }
    }

    private boolean isNoSuchUpload(OSSException ex) {
        return ex != null && "NoSuchUpload".equals(ex.getErrorCode());
    }

    private void safeAbortMultipartUpload(String objectKey, String uploadId) {
        try {
            audioStorageService.abortMultipartUpload(objectKey, uploadId);
        } catch (RuntimeException ex) {
            log.warn("Best-effort abortMultipartUpload failed for uploadId={}, objectKey={}: {}",
                    uploadId, objectKey, ex.getMessage());
        }
    }

    private boolean isExpired(AudioUploadSession session, LocalDateTime now) {
        return session.getExpiresAt() != null && !session.getExpiresAt().isAfter(now);
    }

    public boolean isCompletingSessionTimedOut(AudioUploadSession session, LocalDateTime now) {
        if (session == null || session.getStatus() != UploadSessionStatus.COMPLETING) {
            return false;
        }
        return isCompletingTimedOut(session, now != null ? now : LocalDateTime.now());
    }

    /**
     * Scans expired UPLOADING sessions in batches using idx_expires_status (status, expires_at),
     * claims ownership via CAS (status='UPLOADING' AND expires_at <= CURRENT_TIMESTAMP -> EXPIRED),
     * then aborts the OSS multipart upload and cleans any late-merged unbound object.
     */
    public int cleanupExpiredUploadingSessions() {
        return cleanupExpiredUploadingSessions(100);
    }

    public int cleanupExpiredUploadingSessions(int batchLimit) {
        int effectiveLimit = Math.max(1, batchLimit);
        List<AudioUploadSession> expiredSessions = sessionMapper.findExpiredUploadingSessions(effectiveLimit);
        if (expiredSessions == null || expiredSessions.isEmpty()) {
            return 0;
        }
        int cleaned = 0;
        for (AudioUploadSession session : expiredSessions) {
            if (session == null || session.getUploadId() == null) {
                continue;
            }
            int cas = sessionMapper.expireUploadingSessionIfExpired(session.getUploadId());
            if (cas == 1) {
                safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
                cleanupUnboundLateObjectIfExists(session.getInterviewId(), session.getObjectKey());
                cleaned++;
                log.info("Expired and aborted stale UPLOADING session uploadId={} for interviewId={}",
                        session.getUploadId(), session.getInterviewId());
            }
        }
        return cleaned;
    }

    private boolean isCompletingTimedOut(AudioUploadSession session, LocalDateTime now) {
        Duration timeout = resolveCompletingTimeout();
        LocalDateTime reference = session.getUpdatedAt() != null ? session.getUpdatedAt() : session.getCreatedAt();
        return reference != null && !reference.plus(timeout).isAfter(now);
    }

    private boolean isSameFileSession(
            AudioUploadSession session, String normalizedMd5, long fileSize, int partSize) {
        return normalizedMd5.equals(session.getFileMd5())
                && Long.valueOf(fileSize).equals(session.getFileSize())
                && Integer.valueOf(partSize).equals(session.getPartSize());
    }

    private int calculateTotalParts(long fileSize, int partSize) {
        return (int) ((fileSize + partSize - 1L) / partSize);
    }

    private MultipartInitResponse toInitResponse(
            AudioUploadSession session, boolean resumed, List<UploadedPartInfo> uploadedParts) {
        OffsetDateTime expiresAt = session.getExpiresAt() == null
                ? null
                : session.getExpiresAt()
                        .atZone(ZoneId.systemDefault())
                        .toOffsetDateTime()
                        .withOffsetSameInstant(ZoneOffset.UTC);
        return new MultipartInitResponse(
                session.getUploadId(),
                session.getObjectKey(),
                session.getPartSize(),
                session.getTotalParts(),
                resumed,
                expiresAt,
                uploadedParts);
    }

    private String extractAndValidateExtension(String fileName) {
        if (!hasText(fileName)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件名不能为空");
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件缺少扩展名");
        }
        String ext = fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "不支持的音频格式: " + ext);
        }
        return ext;
    }

    private String normalizeAndValidateMd5(String fileMd5) {
        if (!hasText(fileMd5)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件 MD5 不能为空");
        }
        String normalized = fileMd5.trim().toLowerCase(Locale.ROOT);
        if (!MD5_PATTERN.matcher(normalized).matches()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件 MD5 格式非法");
        }
        return normalized;
    }

    private String buildOriginalObjectKey(Long interviewId, String extension) {
        return "interviews/" + interviewId + "/original/" + UUID.randomUUID() + "." + extension;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
