<template>
  <div class="flex min-h-screen lg:h-screen flex-col lg:overflow-hidden relative">
    <!-- Sticky Frosted Topbar -->
    <header class="sticky top-0 z-20 lg:static shrink-0 h-[56px] topbar-glass px-5 flex items-center justify-between gap-3">
      <div class="flex items-center gap-3 min-w-0">
        <button
          type="button"
          class="btn-tactile-ghost inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium cursor-pointer shrink-0"
          @click="goBack"
        >
          <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M15 19l-7-7 7-7" />
          </svg>
          <span>档案库</span>
        </button>

        <div v-if="detail && displayInfo" class="flex items-center gap-2.5 min-w-0">
          <span
            class="rounded-[6px] border px-1.5 py-0.5 text-[11px] font-semibold shrink-0"
            :style="displayInfo.badgeStyle"
          >
            {{ displayInfo.sceneBadgeLabel }}
          </span>
          <h1 class="m-0 text-[15px] font-bold tracking-[-0.02em] text-[#191C24] truncate">
            {{ displayInfo.headerTitle }}
          </h1>
          <span
            v-if="displayInfo.headerSub"
            class="text-xs text-[#5E6370] truncate hidden sm:inline"
          >
            {{ displayInfo.headerSub }}
          </span>
          <span
            class="shrink-0 inline-flex items-center gap-1.5 text-xs font-medium pl-1"
            :style="{ color: ANALYSIS_STATUS_META[detail.analysisStatus].fg }"
          >
            <span
              class="w-1.5 h-1.5 rounded-full"
              :class="{ 'animate-pulse': ANALYSIS_STATUS_META[detail.analysisStatus].pulse }"
              :style="{ background: ANALYSIS_STATUS_META[detail.analysisStatus].dot }"
            ></span>
            <span class="hidden md:inline">{{ ANALYSIS_STATUS_META[detail.analysisStatus].label }}</span>
          </span>
          <span
            v-if="demoActive"
            class="hidden lg:inline-flex items-center rounded-full bg-[#FCF6EC] border border-[#EDD3A8] px-2 py-0.5 text-[10.5px] font-medium text-[#9A570E] shrink-0"
          >
            Demo
          </span>
        </div>
      </div>

      <div v-if="detail" class="flex items-center gap-2 shrink-0">
        <button
          type="button"
          class="btn-tactile-ghost hidden lg:inline-flex items-center gap-1.5 px-2.5 py-1.5 text-xs font-medium cursor-pointer"
          @click="leftCollapsed = !leftCollapsed"
        >
          <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
            <rect x="3" y="4" width="18" height="16" rx="2" />
            <path d="M9 4v16" />
          </svg>
          <span>{{ leftCollapsed ? '展开逐字稿' : '专注模式' }}</span>
        </button>

        <button
          type="button"
          class="btn-tactile-ink inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-medium cursor-pointer"
          @click="handleExportMarkdown"
        >
          <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M12 3v12m0 0l-4-4m4 4l4-4M4 19h16" />
          </svg>
          <span>导出 MD</span>
        </button>
      </div>
    </header>

    <!-- Dual-Card Workspace -->
    <main
      ref="wsMainRef"
      class="flex-1 min-h-0 flex flex-col lg:flex-row px-5 pt-4 pb-24 max-w-[1440px] w-full mx-auto lg:overflow-hidden gap-3 lg:gap-0"
    >
      <div v-if="loading" class="w-full bench-card p-6">
        <el-skeleton :rows="8" animated />
      </div>

      <template v-else-if="detail && displayInfo">
        <!-- Left Card: Transcript -->
        <div
          v-if="!leftCollapsed"
          :style="isDesktop ? { width: `${splitRatio}%` } : undefined"
          class="min-h-[260px] max-h-[42vh] lg:max-h-none lg:min-h-0 lg:min-w-[310px] flex flex-col shrink-0"
        >
          <TranscriptPane
            ref="transcriptPaneRef"
            :segments="segments"
            :speaker-mapping="speakerMapping"
            :interview-type="detail.interviewType"
            :grad-subtype="detail.gradProfile?.interviewSubtype"
            :has-audio="detail.hasAudio"
            :last-error-message="detail.lastErrorMessage"
            :is-failed="isFailedStatus(detail.analysisStatus)"
            :is-proofread-failed="detail.analysisStatus === 'PROOFREAD_FAILED'"
            :action-loading="actionLoading"
            :transcript-version="transcriptVersion"
            :qa-source-version="qaSourceVersion"
            :transcript-stale="transcriptStale"
            :current-audio-ms="currentAudioMs"
            :highlight-range="highlightRange"
            :disabled-edit="isRunningStatus(detail.analysisStatus)"
            :saving="savingTranscript"
            @seek="handleSeekFromTranscript"
            @save="handleSaveTranscript"
            @request-reextract="requestExtractQa(false)"
            @retry="handleRetry"
            @skip-proofread="handleSkipProofread"
            @request-upload-audio="jumpToUploadAudio"
          />
        </div>

        <!-- Draggable Split Handle (Desktop) -->
        <div
          v-if="!leftCollapsed"
          class="split-handle hidden lg:flex"
          :class="{ dragging: draggingSplit }"
          title="拖拽调整双栏宽度"
          @mousedown="startDragSplit"
        />

        <!-- Right Card: QA / Smart Summary / Meta -->
        <section class="bench-card flex-1 min-w-0 min-h-[460px] lg:min-h-0 flex flex-col">
          <!-- Recessed Tab Header -->
          <div class="shrink-0 px-6 py-3 border-b border-[#EFECE4] bg-[#FAF9F6] flex flex-wrap items-center justify-between gap-2">
            <div class="recessed-tray !rounded-full p-1 inline-flex items-center gap-0.5 text-xs">
              <button
                type="button"
                class="px-3.5 py-1 rounded-full transition cursor-pointer"
                :class="
                  activeTab === 'qas'
                    ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                    : 'text-[#5E6370] hover:text-[#191C24]'
                "
                @click="activeTab = 'qas'"
              >
                问答复盘 ({{ detail.qaCount }})
              </button>
              <button
                type="button"
                class="px-3.5 py-1 rounded-full transition cursor-pointer inline-flex items-center gap-1.5"
                :class="
                  activeTab === 'ai-summary'
                    ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                    : 'text-[#5E6370] hover:text-[#191C24]'
                "
                @click="activeTab = 'ai-summary'"
              >
                <span>智能摘要</span>
                <span
                  v-if="smartSummary?.status === 'GENERATING'"
                  class="w-1.5 h-1.5 rounded-full bg-[#3849B8] animate-pulse"
                  title="正在生成"
                />
                <span
                  v-else-if="smartSummary?.status === 'FAILED'"
                  class="w-1.5 h-1.5 rounded-full bg-[#BC3A3A]"
                  title="生成失败"
                />
                <span
                  v-else-if="smartSummary?.hasContent && smartSummary.summaryStale"
                  class="w-1.5 h-1.5 rounded-full bg-[#B86B14]"
                  title="逐字稿已更新，摘要待更新"
                />
              </button>
              <button
                type="button"
                class="px-3.5 py-1 rounded-full transition cursor-pointer inline-flex items-center gap-1.5"
                :class="
                  activeTab === 'meta'
                    ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                    : 'text-[#5E6370] hover:text-[#191C24]'
                "
                @click="activeTab = 'meta'"
              >
                <span>场次元数据与笔记</span>
                <span
                  v-if="isLegacyUnknownGrad"
                  class="w-1.5 h-1.5 rounded-full bg-[#B86B14]"
                  title="历史记录，可补全面试形式"
                />
              </button>
            </div>
          </div>

          <!-- Tab 1: QAs -->
          <div v-if="activeTab === 'qas'" class="flex-1 min-h-0 flex flex-col overflow-hidden">
            <!-- QA Filter & Action Bar -->
            <div class="shrink-0 px-6 py-2.5 border-b border-[#EFECE4] bg-[#FAF9F6]/60 flex flex-wrap items-center justify-between gap-2 text-xs">
              <div class="flex flex-wrap items-center gap-2">
                <label class="inline-flex items-center gap-1.5 text-[#5E6370] cursor-pointer select-none">
                  <input
                    v-model="qaFilters.starredOnly"
                    type="checkbox"
                    class="accent-[#3849B8] cursor-pointer"
                    @change="fetchQas()"
                  />
                  <span>仅看标星</span>
                </label>

                <select
                  v-model="qaFilters.masteryStatus"
                  class="bench-input !h-7 !w-auto !text-[11.5px] !py-0 !pl-2.5 !pr-7"
                  @change="fetchQas()"
                >
                  <option value="">掌握状态：全部</option>
                  <option value="TODO">待复盘</option>
                  <option value="ORGANIZED">已整理</option>
                  <option value="MASTERED">已掌握</option>
                </select>

                <select
                  v-model="qaFilters.category"
                  class="bench-input !h-7 !w-auto !text-[11.5px] !py-0 !pl-2.5 !pr-7"
                  @change="fetchQas()"
                >
                  <option value="">环节分类：全部</option>
                  <option v-for="cat in sceneMeta.categories" :key="cat" :value="cat">
                    {{ cat }}
                  </option>
                </select>

                <button
                  v-if="qaFilters.starredOnly || qaFilters.masteryStatus || qaFilters.category"
                  type="button"
                  class="text-[11px] text-[#3849B8] hover:underline cursor-pointer"
                  @click="resetQaFilters"
                >
                  重置
                </button>
              </div>

              <div class="flex items-center gap-2">
                <button
                  type="button"
                  :disabled="qaReadonly"
                  :title="qaReadonly ? '问答正在提取中，暂不支持新增或编辑' : undefined"
                  class="btn-tactile-ghost inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px] font-medium cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
                  @click="openCreateQa"
                >
                  <svg class="w-3 h-3" fill="none" stroke="currentColor" stroke-width="2.1" viewBox="0 0 24 24">
                    <path stroke-linecap="round" d="M12 5v14M5 12h14" />
                  </svg>
                  <span>手动新增问答</span>
                </button>

                <button
                  v-if="canExtractQa && detail.qaCount > 0"
                  type="button"
                  :disabled="actionLoading || detail.analysisStatus === 'EXTRACTING'"
                  class="btn-tactile-ghost px-2.5 py-1 text-[11.5px] font-medium text-[#3849B8] cursor-pointer disabled:opacity-50"
                  @click="requestExtractQa(false)"
                >
                  {{ detail.analysisStatus === 'EXTRACTING' ? '提取中...' : '重新提取问答' }}
                </button>
              </div>
            </div>

            <!-- QA Scrollable List -->
            <div class="flex-1 overflow-y-auto p-6 space-y-4">
              <div
                v-if="qas.length === 0 && detail.analysisStatus === 'READY_FOR_EXTRACT'"
                class="recessed-well p-10 text-center space-y-3 max-w-md mx-auto mt-4"
              >
                <div class="text-sm font-semibold text-[#191C24]">尚未提取结构化问答</div>
                <p class="m-0 text-xs text-[#5E6370] leading-relaxed">
                  核对完左侧逐字稿后，即可触发 Stage 2 结构化问答提取。
                </p>
                <button
                  type="button"
                  :disabled="actionLoading"
                  class="btn-tactile-accent px-4 py-2 text-xs font-semibold cursor-pointer disabled:opacity-60"
                  @click="requestExtractQa(false)"
                >
                  {{ actionLoading ? '提交中...' : '提取结构化问答' }}
                </button>
              </div>

              <div
                v-else-if="qas.length === 0"
                class="py-16 text-center text-xs text-[#868B97]"
              >
                {{
                  detail.analysisStatus === 'EXTRACTING'
                    ? '正在提取整场结构化问答，请稍候...'
                    : '暂无符合条件的问答记录'
                }}
              </div>

              <div
                v-if="qaReadonly && qas.length > 0"
                class="rounded-[10px] bg-[#EEF1FB] border border-[#CFD7F5] px-3.5 py-2 text-xs text-[#2B3B96]"
              >
                正在提取结构化问答，旧列表与笔记暂为只读，提取完成后将自动刷新。
              </div>

              <QaCard
                v-for="qa in qas"
                :key="qa.id"
                :qa="qa"
                :active="activeQaId === qa.id"
                :readonly="qaReadonly"
                @jump="handleJumpFromQa"
                @toggle-star="handleToggleStar"
                @change-mastery="handleChangeMastery"
                @save-notes="handleSaveQaNotes"
                @edit="openEditQa"
                @delete="openDeleteQaConfirm"
              />
            </div>
          </div>

          <!-- Tab 2: Smart Summary -->
          <SmartSummaryPane
            v-else-if="activeTab === 'ai-summary'"
            :summary="smartSummary"
            :scene-label="displayInfo.preset.title"
            :can-generate="canGenerateSummary"
            :generating="summaryActionLoading"
            :saving="savingSummary"
            @generate="requestGenerateSummary"
            @update="handleUpdateSummary"
            @jump-anchor="handleJumpFromSummaryAnchor"
          />

          <!-- Tab 3: Metadata & Notes -->
          <div v-else class="flex-1 overflow-y-auto p-6">
            <div class="max-w-xl space-y-5">
              <div class="flex items-center justify-between gap-3">
                <div class="space-y-0.5">
                  <div class="text-xs font-bold text-[#191C24]">
                    场次元数据 · {{ displayInfo.preset.title }}
                  </div>
                  <div class="text-[11px] text-[#868B97]">
                    ASR 说话人数：{{ formatSpeakerCount(detail.expectedSpeakerCount) }}（顶层场景与说话人数建档后不可修改）
                  </div>
                </div>
                <button
                  type="button"
                  :disabled="savingMeta"
                  class="btn-tactile-ink px-3.5 py-1.5 text-xs font-medium cursor-pointer disabled:opacity-60 shrink-0"
                  @click="handleSaveMeta"
                >
                  {{ savingMeta ? '保存中...' : '保存修改' }}
                </button>
              </div>

              <!-- Legacy UNKNOWN Grad Record Guidance -->
              <div
                v-if="isLegacyUnknownGrad"
                class="rounded-[10px] bg-[#FCF6EC] border border-[#F0D9B5] px-3.5 py-2.5 text-xs text-[#8F530F] leading-relaxed"
              >
                该档案为历史版本无损迁移记录，当前面试形式为「历史未知」。你可在下方「面试形式」中补全为学院统一面试或导师单独面试。
              </div>

              <!-- TECH_JOB Metadata Form -->
              <div v-if="detail.interviewType === 'TECH_JOB'" class="grid grid-cols-1 sm:grid-cols-2 gap-3.5 text-xs">
                <div>
                  <label class="block text-[#5E6370] mb-1">
                    公司名称 <span class="text-[#BC3A3A]">*</span>
                  </label>
                  <input v-model="metaForm.company" maxlength="128" class="bench-input" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">部门 / 团队</label>
                  <input v-model="metaForm.department" maxlength="128" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">
                    岗位名称 <span class="text-[#BC3A3A]">*</span>
                  </label>
                  <input v-model="metaForm.position" maxlength="128" class="bench-input" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">岗位方向</label>
                  <input v-model="metaForm.jobDirection" maxlength="64" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">招聘类型</label>
                  <select v-model="metaForm.recruitmentType" class="bench-input">
                    <option v-for="o in RECRUITMENT_TYPE_OPTIONS" :key="o.value" :value="o.value">
                      {{ o.label }}
                    </option>
                  </select>
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">工作地点</label>
                  <input v-model="metaForm.workLocation" maxlength="64" class="bench-input" placeholder="选填" />
                </div>
              </div>

              <!-- GRAD_RECOMMENDATION Metadata Form -->
              <div v-else class="grid grid-cols-1 sm:grid-cols-2 gap-3.5 text-xs">
                <div>
                  <label class="block text-[#5E6370] mb-1">
                    院校名称 <span class="text-[#BC3A3A]">*</span>
                  </label>
                  <input v-model="metaForm.university" maxlength="128" class="bench-input" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">学院 / 院系</label>
                  <input v-model="metaForm.school" maxlength="128" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">面试形式</label>
                  <select v-model="metaForm.interviewSubtype" class="bench-input">
                    <option
                      v-for="o in editableGradSubtypes"
                      :key="o.value"
                      :value="o.value"
                    >
                      {{ o.label }}
                    </option>
                  </select>
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">推免阶段</label>
                  <select v-model="metaForm.admissionStage" class="bench-input">
                    <option v-for="o in ADMISSION_STAGE_OPTIONS" :key="o.value" :value="o.value">
                      {{ o.label }}
                    </option>
                  </select>
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">导师姓名</label>
                  <input v-model="metaForm.mentorName" maxlength="64" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">实验室 / 课题组</label>
                  <input v-model="metaForm.labName" maxlength="128" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">专业名称</label>
                  <input v-model="metaForm.major" maxlength="128" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">研究方向</label>
                  <input v-model="metaForm.researchDirection" maxlength="128" class="bench-input" placeholder="选填" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">学位类型</label>
                  <select v-model="metaForm.degreeType" class="bench-input">
                    <option v-for="o in DEGREE_TYPE_OPTIONS" :key="o.value" :value="o.value">
                      {{ o.label }}
                    </option>
                  </select>
                </div>
              </div>

              <hr class="dash-line" />

              <!-- Common Editable Fields -->
              <div class="grid grid-cols-1 sm:grid-cols-3 gap-3.5 text-xs">
                <div>
                  <label class="block text-[#5E6370] mb-1">
                    轮次 / 环节 <span class="text-[#BC3A3A]">*</span>
                  </label>
                  <input v-model="metaForm.roundName" maxlength="64" class="bench-input" />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">面试时间</label>
                  <input
                    v-model="metaForm.interviewTime"
                    type="datetime-local"
                    class="bench-input mono !text-xs"
                  />
                </div>
                <div>
                  <label class="block text-[#5E6370] mb-1">面试结果</label>
                  <select v-model="metaForm.resultStatus" class="bench-input">
                    <option value="PENDING">{{ currentResultLabels.PENDING }}</option>
                    <option value="PASSED">{{ currentResultLabels.PASSED }}</option>
                    <option value="FAILED">{{ currentResultLabels.FAILED }}</option>
                  </select>
                </div>
              </div>

              <hr class="dash-line" />

              <div>
                <label class="block text-xs text-[#5E6370] mb-1.5">{{ sceneMeta.summaryLabel }}</label>
                <textarea
                  v-model="metaForm.summaryNotes"
                  rows="4"
                  class="bench-input"
                  :placeholder="sceneMeta.summaryPlaceholder"
                />
              </div>

              <!-- Re-upload Audio Section -->
              <div
                v-if="!detail.hasAudio"
                class="recessed-well p-4 space-y-3"
              >
                <div class="text-xs font-bold text-[#191C24]">补传面试录音</div>
                <p class="m-0 text-[11.5px] text-[#5E6370]">
                  录音将通过分片直传至私有阿里云 OSS，并交由百炼 Paraformer-v2 转写、DeepSeek 增量校对。
                </p>
                <input
                  ref="reuploadInputRef"
                  type="file"
                  class="hidden"
                  accept=".mp3,.m4a,.wav,.aac,.flac,.ogg"
                  @change="handleUploadAudioInDetail"
                />
                <button
                  type="button"
                  :disabled="uploadingAudio"
                  class="btn-tactile-accent px-3.5 py-1.5 text-xs font-semibold cursor-pointer disabled:opacity-60"
                  @click="reuploadInputRef?.click()"
                >
                  {{ uploadingAudio ? `上传中 ${uploadPercent}%` : '选择录音文件并开始解析' }}
                </button>

                <div
                  v-if="uploadingAudio"
                  class="rounded-[10px] border border-[#D4DCFA] bg-[#F5F7FE] px-3.5 py-2.5 space-y-1.5 text-xs"
                >
                  <div class="flex items-center justify-between gap-2">
                    <span class="truncate font-medium text-[#2A3791]">
                      {{ uploadDetailStatusText }}
                    </span>
                    <span class="shrink-0 mono font-semibold text-[#3849B8]">{{ uploadPercent }}%</span>
                  </div>
                  <div class="w-full h-1.5 rounded-full bg-[#DCE2F9] overflow-hidden">
                    <div
                      class="h-full bg-[#3849B8] rounded-full transition-all duration-200"
                      :style="{ width: `${uploadPercent}%` }"
                    ></div>
                  </div>
                  <div class="flex items-center justify-between text-[11px] text-[#4C58A6] mono">
                    <span>
                      {{ (uploadedBytes / 1024 / 1024).toFixed(2) }} /
                      {{ (uploadTotalBytes / 1024 / 1024).toFixed(2) }} MB
                    </span>
                    <span>上传期间请勿离开或刷新页面</span>
                  </div>
                </div>
              </div>

              <!-- Analysis & Version Info -->
              <div class="recessed-well p-4 text-xs text-[#5E6370] space-y-1.5">
                <div class="font-semibold text-[#191C24]">解析与版本信息</div>
                <div>
                  当前状态：{{ ANALYSIS_STATUS_META[detail.analysisStatus].label }}
                  <span class="mono text-[#868B97]">({{ detail.analysisStatus }})</span>
                </div>
                <div class="mono">
                  逐字稿版本：v{{ transcriptVersion }} ｜ 问答基于：{{ qaSourceVersion != null ? `v${qaSourceVersion}` : '尚未提取' }}
                </div>
                <div v-if="latestJob" class="mono text-[11.5px]">
                  最近任务：#{{ latestJob.id }} · {{ latestJob.jobType }} · {{ latestJob.status }}
                  <span v-if="latestJob.errorMessage" class="text-[#BC3A3A]">（{{ latestJob.errorMessage }}）</span>
                </div>
              </div>

              <hr class="dash-line" />

              <!-- Danger Zone -->
              <div class="rounded-[12px] bg-[#FDF6F5] border border-[#F0D3CF] p-4 flex flex-wrap items-center justify-between gap-3">
                <div class="space-y-0.5">
                  <div class="text-xs font-semibold text-[#9E2E2E]">危险操作 · 彻底删除本场档案</div>
                  <p class="m-0 text-[11.5px] text-[#7D4B4B]">
                    将中断在途解析任务，并永久清理逐字稿、问答笔记与私有 OSS 录音，不可恢复。
                  </p>
                </div>
                <button
                  type="button"
                  class="shrink-0 inline-flex items-center gap-1.5 rounded-[9px] bg-white border border-[#E6B8B2] px-3 py-1.5 text-xs font-semibold text-[#BC3A3A] hover:bg-[#BC3A3A] hover:text-white transition cursor-pointer"
                  @click="openDeleteInterviewConfirm"
                >
                  <span>彻底删除</span>
                </button>
              </div>
            </div>
          </div>
        </section>
      </template>
    </main>

    <!-- Floating Audio Deck -->
    <AudioPlayerBar
      v-if="detail"
      ref="playerRef"
      :interview-id="detail.id"
      :has-audio="detail.hasAudio"
      :duration-ms="detail.audioDurationMs"
      :markers="audioDeckMarkers"
      @time-update="currentAudioMs = $event"
      @jump-marker="handleJumpFromDeckMarker"
      @request-upload="jumpToUploadAudio"
    />

    <!-- QA Create / Edit Modal -->
    <QaFormDialog
      v-model:visible="qaDialogVisible"
      :editing-qa="editingQa"
      :interview-type="detail?.interviewType"
      :grad-subtype="detail?.gradProfile?.interviewSubtype"
      :saving="savingQa"
      :readonly="qaReadonly"
      @create="handleCreateQa"
      @update="handleUpdateQa"
    />

    <!-- Unified Confirm: Delete Interview Archive -->
    <ConfirmModal
      v-model:visible="deleteInterviewModalVisible"
      title="彻底删除此面试档案？"
      subtitle="此操作不可撤销，请确认目标档案"
      :items="displayInfo ? [displayInfo.compactLabel] : []"
      notice="确认后将阻断在途解析任务，并永久清理对应的逐字稿、结构化问答、个人复盘笔记及私有 OSS 录音文件。"
      tone="danger"
      confirm-text="确认彻底删除"
      loading-text="正在删除..."
      :loading="deletingInterview"
      @confirm="executeDeleteInterview"
      @cancel="deleteInterviewTarget = null"
    />

    <!-- Unified Confirm: Delete Single QA -->
    <ConfirmModal
      v-model:visible="deleteQaModalVisible"
      title="删除这条结构化问答？"
      subtitle="删除后不可撤销，不影响左侧原始逐字稿"
      :items="pendingDeleteQa ? [`Q${String(pendingDeleteQa.sortOrder).padStart(2, '0')} · ${pendingDeleteQa.question}`] : []"
      :notice="
        pendingDeleteQa && (pendingDeleteQa.userNotes?.trim() || pendingDeleteQa.userReference?.trim())
          ? '该问答包含你手动编写的复盘笔记或参考思路，删除后将一并永久移除。'
          : undefined
      "
      tone="danger"
      confirm-text="确认删除问答"
      :loading="deletingQa"
      @confirm="executeDeleteQa"
      @cancel="pendingDeleteQa = null; deleteQaTarget = null"
    />

    <!-- Unified Confirm: Re-extract QA Overwrite -->
    <ConfirmModal
      v-model:visible="overwriteDialogVisible"
      title="重新提取结构化问答？"
      :subtitle="`将基于当前逐字稿 v${transcriptVersion} 重新生成`"
      notice="检测到当前问答包含你手动编辑、笔记、标星或状态标记。提取期间旧内容保持可读，新结果校验通过后将原子替换旧问答列表（失败不会丢失旧资产）。"
      tone="warning"
      confirm-text="确认覆盖并重新提取"
      :loading="actionLoading"
      @confirm="confirmOverwriteExtract"
      @cancel="overwriteTarget = null"
    >
      <button
        type="button"
        class="text-xs font-medium text-[#3849B8] hover:underline cursor-pointer"
        @click="handleExportMarkdown"
      >
        先导出 Markdown 备份 →
      </button>
    </ConfirmModal>

    <!-- Unified Confirm: Regenerate Smart Summary -->
    <ConfirmModal
      v-model:visible="summaryOverwriteDialogVisible"
      :title="summaryConfirmIsStrong ? '确认覆盖已人工修改的智能摘要？' : '重新生成智能摘要？'"
      :subtitle="`将基于当前逐字稿 v${transcriptVersion} 重新生成`"
      :notice="
        summaryConfirmIsStrong
          ? '检测到你已对当前智能摘要进行过人工编辑或条目删除。重新生成期间旧摘要保持只读可见，仅在新结果校验通过后原子替换（失败不会丢失旧内容）。'
          : '将重新调用大模型替换当前摘要（生成期间旧摘要保持只读，失败不会丢失）。'
      "
      tone="warning"
      :confirm-text="summaryConfirmIsStrong ? '确认覆盖并重新生成' : '确认重新生成'"
      :loading="summaryActionLoading"
      @confirm="confirmOverwriteSummary"
      @cancel="summaryOverwriteTarget = null"
    >
      <button
        v-if="summaryConfirmIsStrong"
        type="button"
        class="text-xs font-medium text-[#3849B8] hover:underline cursor-pointer"
        @click="handleExportMarkdown"
      >
        先导出 Markdown 备份 →
      </button>
    </ConfirmModal>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ApiError } from '@/api/http'
import { interviewApi, isDemoMode } from '@/api/interviews'
import AudioPlayerBar, { type AudioDeckMarker } from '@/components/AudioPlayerBar.vue'
import ConfirmModal from '@/components/ConfirmModal.vue'
import QaCard from '@/components/QaCard.vue'
import QaFormDialog from '@/components/QaFormDialog.vue'
import SmartSummaryPane from '@/components/SmartSummaryPane.vue'
import TranscriptPane from '@/components/TranscriptPane.vue'
import {
  ERROR_CODES,
  type AdmissionStage,
  type CreateQaPayload,
  type DegreeType,
  type GradInterviewSubtype,
  type InterviewDetail,
  type LatestJobInfo,
  type MasteryStatus,
  type QaCategory,
  type QaItem,
  type RecruitmentType,
  type ResultStatus,
  type SmartSummaryView,
  type TranscriptSegment,
  type UpdateQaPayload,
  type UpdateSummaryPayload,
  type UpdateTranscriptPayload,
} from '@/types/interview'
import {
  ADMISSION_STAGE_OPTIONS,
  ANALYSIS_STATUS_META,
  DEGREE_TYPE_OPTIONS,
  formatSpeakerCount,
  getRecordDisplayInfo,
  getSceneMeta,
  getScenePreset,
  GRAD_SUBTYPE_OPTIONS,
  isFailedStatus,
  isRunningStatus,
  RECRUITMENT_TYPE_OPTIONS,
  validateAudioFile,
} from '@/utils/format'
import { uploadAudioMultipart } from '@/utils/multipartUploader'

const props = defineProps<{
  id: number
}>()

const route = useRoute()
const router = useRouter()
const demoActive = ref(isDemoMode())

const wsMainRef = ref<HTMLElement | null>(null)
const playerRef = ref<InstanceType<typeof AudioPlayerBar> | null>(null)
const transcriptPaneRef = ref<InstanceType<typeof TranscriptPane> | null>(null)
const reuploadInputRef = ref<HTMLInputElement | null>(null)

const loading = ref(true)
const detail = ref<InterviewDetail | null>(null)
const latestJob = ref<LatestJobInfo | null>(null)

const segments = ref<TranscriptSegment[]>([])
const speakerMapping = ref<Record<string, string>>({})
const transcriptVersion = ref(0)
const qaSourceVersion = ref<number | null>(null)
const transcriptStale = ref(false)

const qas = ref<QaItem[]>([])
const smartSummary = ref<SmartSummaryView | null>(null)
const activeTab = ref<'qas' | 'ai-summary' | 'meta'>('qas')
const currentAudioMs = ref(0)
const activeQaId = ref<number | null>(null)
const highlightRange = ref<{ startSeqId: number; endSeqId: number } | null>(null)

// Split Pane state
const splitRatio = ref(43)
const leftCollapsed = ref(false)
const draggingSplit = ref(false)
const isDesktop = ref(typeof window !== 'undefined' ? window.innerWidth >= 1024 : true)

const actionLoading = ref(false)
const summaryActionLoading = ref(false)
const savingSummary = ref(false)
const savingTranscript = ref(false)
const savingMeta = ref(false)
const savingQa = ref(false)
const uploadingAudio = ref(false)
const uploadDetailPhase = ref<'hashing' | 'initializing' | 'uploading' | 'completing'>('uploading')
const uploadPercent = ref(0)
const uploadedBytes = ref(0)
const uploadTotalBytes = ref(0)
const uploadingFileName = ref('')

const qaDialogVisible = ref(false)
const editingQa = ref<QaItem | null>(null)

const overwriteDialogVisible = ref(false)
const overwriteTarget = ref<{ interviewId: number; epoch: number } | null>(null)
const summaryOverwriteDialogVisible = ref(false)
const summaryOverwriteTarget = ref<{
  interviewId: number
  epoch: number
  forceRegenerate: boolean
  isStrong: boolean
} | null>(null)
const summaryConfirmIsStrong = ref(false)
const pendingSummaryForceRegenerate = ref(false)

const deleteInterviewModalVisible = ref(false)
const deleteInterviewTarget = ref<{ interviewId: number; epoch: number } | null>(null)
const deletingInterview = ref(false)

const deleteQaModalVisible = ref(false)
const pendingDeleteQa = ref<QaItem | null>(null)
const deleteQaTarget = ref<{ interviewId: number; epoch: number; qa: QaItem } | null>(null)
const deletingQa = ref(false)

const qaFilters = reactive({
  starredOnly: false,
  masteryStatus: '' as MasteryStatus | '',
  category: '' as QaCategory | '',
})

const metaForm = reactive({
  company: '',
  department: '',
  position: '',
  jobDirection: '',
  workLocation: '',
  recruitmentType: 'UNKNOWN' as RecruitmentType,

  university: '',
  school: '',
  major: '',
  researchDirection: '',
  degreeType: 'UNDECIDED' as DegreeType,
  admissionStage: 'UNKNOWN' as AdmissionStage,
  interviewSubtype: 'UNKNOWN' as GradInterviewSubtype,
  mentorName: '',
  labName: '',

  roundName: '',
  interviewTime: '',
  resultStatus: 'PENDING' as ResultStatus,
  summaryNotes: '',
})

const displayInfo = computed(() => (detail.value ? getRecordDisplayInfo(detail.value) : null))

const sceneMeta = computed(() =>
  getSceneMeta(detail.value?.interviewType, detail.value?.gradProfile?.interviewSubtype)
)

const isLegacyUnknownGrad = computed(
  () =>
    detail.value?.interviewType === 'GRAD_RECOMMENDATION' &&
    detail.value?.gradProfile?.interviewSubtype === 'UNKNOWN'
)

const editableGradSubtypes = computed(() =>
  GRAD_SUBTYPE_OPTIONS.filter(
    (o) => o.value !== 'UNKNOWN' || detail.value?.gradProfile?.interviewSubtype === 'UNKNOWN'
  )
)

const currentResultLabels = computed(() => {
  const subtype =
    detail.value?.interviewType === 'GRAD_RECOMMENDATION' ? metaForm.interviewSubtype : null
  return getScenePreset(detail.value?.interviewType, subtype).resultLabels
})

const audioDeckMarkers = computed<AudioDeckMarker[]>(() => {
  const qaMarkers: AudioDeckMarker[] = qas.value
    .filter((q) => q.startMs !== null)
    .map((q) => ({
      ms: q.startMs as number,
      label: `Q${q.sortOrder} · ${q.question}`,
      sub: q.category,
      startSeqId: q.startSeqId,
      endSeqId: q.endSeqId,
    }))
  if (qaMarkers.length > 0) return qaMarkers

  const chapters = smartSummary.value?.content?.chapters || []
  return chapters
    .filter((c) => c.startMs !== null)
    .map((c) => ({
      ms: c.startMs as number,
      label: c.title,
      sub: '章节',
      startSeqId: c.startSeqId,
      endSeqId: c.endSeqId,
    }))
})

const uploadDetailStatusText = computed(() => {
  if (uploadDetailPhase.value === 'hashing') return '正在计算文件指纹（MD5）...'
  if (uploadDetailPhase.value === 'initializing') return '正在初始化分片上传会话...'
  if (uploadDetailPhase.value === 'completing') return '正在合并分片并启动异步转码...'
  return `正在上传：${uploadingFileName.value}`
})

const canExtractQa = computed(() => {
  if (!detail.value) return false
  const s = detail.value.analysisStatus
  return s === 'READY_FOR_EXTRACT' || s === 'COMPLETED' || s === 'EXTRACTING'
})

const qaReadonly = computed(() => detail.value?.analysisStatus === 'EXTRACTING')

const canGenerateSummary = computed(() => {
  if (!detail.value) return false
  const s = detail.value.analysisStatus
  return (
    transcriptVersion.value >= 1 &&
    (s === 'READY_FOR_EXTRACT' ||
      s === 'EXTRACTING' ||
      s === 'EXTRACT_FAILED' ||
      s === 'COMPLETED')
  )
})

let pollTimer: ReturnType<typeof setInterval> | null = null
let pollInFlight = false
let pollGeneration = 0
let viewEpoch = 0

function isCurrentView(targetId: number, epoch: number): boolean {
  return props.id === targetId && viewEpoch === epoch
}

function openOverwriteQaModal(targetId: number, epoch: number) {
  if (!isCurrentView(targetId, epoch)) return
  overwriteTarget.value = { interviewId: targetId, epoch }
  overwriteDialogVisible.value = true
}

function openSummaryOverwriteModal(
  targetId: number,
  epoch: number,
  forceRegenerate: boolean,
  isStrong: boolean
) {
  if (!isCurrentView(targetId, epoch)) return
  pendingSummaryForceRegenerate.value = forceRegenerate
  summaryConfirmIsStrong.value = isStrong
  summaryOverwriteTarget.value = { interviewId: targetId, epoch, forceRegenerate, isStrong }
  summaryOverwriteDialogVisible.value = true
}

function openDeleteInterviewConfirm() {
  if (!detail.value) return
  deleteInterviewTarget.value = { interviewId: props.id, epoch: viewEpoch }
  deleteInterviewModalVisible.value = true
}

function closeAllOperationModals() {
  overwriteDialogVisible.value = false
  overwriteTarget.value = null
  summaryOverwriteDialogVisible.value = false
  summaryOverwriteTarget.value = null
  deleteQaModalVisible.value = false
  pendingDeleteQa.value = null
  deleteQaTarget.value = null
  deleteInterviewModalVisible.value = false
  deleteInterviewTarget.value = null
  qaDialogVisible.value = false
  editingQa.value = null
}

function toDatetimeLocalValue(iso: string | null | undefined): string {
  if (!iso) return ''
  return iso.slice(0, 16)
}

function normalizeIsoTime(val: string): string {
  if (!val) return ''
  return val.length === 16 ? `${val}:00` : val
}

function syncMetaForm(d: InterviewDetail) {
  metaForm.roundName = d.roundName
  metaForm.interviewTime = toDatetimeLocalValue(d.interviewTime)
  metaForm.resultStatus = d.resultStatus
  metaForm.summaryNotes = d.summaryNotes || ''

  if (d.interviewType === 'TECH_JOB') {
    const j = d.jobProfile
    metaForm.company = j?.company || d.company || ''
    metaForm.department = j?.department || ''
    metaForm.position = j?.position || d.position || ''
    metaForm.jobDirection = j?.jobDirection || ''
    metaForm.workLocation = j?.workLocation || ''
    metaForm.recruitmentType = j?.recruitmentType || 'UNKNOWN'
  } else {
    const g = d.gradProfile
    metaForm.university = g?.university || d.company || ''
    metaForm.school = g?.school || ''
    metaForm.major = g?.major || ''
    metaForm.researchDirection = g?.researchDirection || ''
    metaForm.degreeType = g?.degreeType || 'UNDECIDED'
    metaForm.admissionStage = g?.admissionStage || 'UNKNOWN'
    metaForm.interviewSubtype = g?.interviewSubtype || 'UNKNOWN'
    metaForm.mentorName = g?.mentorName || ''
    metaForm.labName = g?.labName || ''
  }
}

async function fetchTranscript(targetId = props.id, epoch = viewEpoch) {
  const res = await interviewApi.getTranscript(targetId)
  if (!isCurrentView(targetId, epoch)) return
  segments.value = res.segments
  speakerMapping.value = res.speakerMapping || {}
  transcriptVersion.value = res.transcriptVersion
  qaSourceVersion.value = res.qaSourceVersion
  transcriptStale.value = res.transcriptStale
}

async function fetchQas(targetId = props.id, epoch = viewEpoch) {
  const res = await interviewApi.listQas(targetId, {
    category: qaFilters.category || undefined,
    starredOnly: qaFilters.starredOnly || undefined,
    masteryStatus: qaFilters.masteryStatus || undefined,
  })
  if (!isCurrentView(targetId, epoch)) return
  qas.value = res.items
  if (detail.value) {
    detail.value.qaCount = res.qaCount
    detail.value.qaManuallyModified = res.qaManuallyModified
  }
}

async function fetchSummary(targetId = props.id, epoch = viewEpoch) {
  try {
    const res = await interviewApi.getSummary(targetId)
    if (!isCurrentView(targetId, epoch)) return
    smartSummary.value = res
  } catch {
    // Ignore transient summary load failure
  }
}

async function fetchAll() {
  const targetId = props.id
  const epoch = viewEpoch
  loading.value = true
  try {
    const [d, statusRes] = await Promise.all([
      interviewApi.getInterview(targetId),
      interviewApi.getAnalysisStatus(targetId),
    ])
    if (!isCurrentView(targetId, epoch)) return
    detail.value = d
    latestJob.value = statusRes.latestJob
    syncMetaForm(d)

    await Promise.all([
      fetchTranscript(targetId, epoch),
      fetchQas(targetId, epoch),
      fetchSummary(targetId, epoch),
    ])
    if (!isCurrentView(targetId, epoch)) return

    consumeConfirmOverwriteQuery(targetId, epoch)
    syncPolling()
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    ElMessage.error(err instanceof Error ? err.message : '加载面试详情失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      loading.value = false
    }
  }
}

function syncPolling() {
  const mainRunning = detail.value ? isRunningStatus(detail.value.analysisStatus) : false
  const summaryRunning = smartSummary.value?.status === 'GENERATING'
  const running = mainRunning || summaryRunning
  if (running && !pollTimer) {
    pollTimer = setInterval(async () => {
      if (!detail.value || pollInFlight) return
      const targetId = props.id
      const epoch = viewEpoch
      const gen = pollGeneration
      pollInFlight = true
      try {
        const prevStatus = detail.value.analysisStatus
        const prevSummaryStatus = smartSummary.value?.status
        const [statusSettled, summarySettled] = await Promise.allSettled([
          interviewApi.getAnalysisStatus(targetId),
          interviewApi.getSummary(targetId),
        ])
        if (!isCurrentView(targetId, epoch) || gen !== pollGeneration || !detail.value) {
          return
        }

        if (statusSettled.status === 'fulfilled') {
          const statusRes = statusSettled.value
          detail.value.analysisStatus = statusRes.analysisStatus
          detail.value.lastErrorMessage = statusRes.lastErrorMessage
          detail.value.qaCount = statusRes.qaCount
          detail.value.transcriptVersion = statusRes.transcriptVersion
          detail.value.qaSourceVersion = statusRes.qaSourceVersion
          detail.value.transcriptStale = statusRes.transcriptStale
          transcriptVersion.value = statusRes.transcriptVersion
          qaSourceVersion.value = statusRes.qaSourceVersion
          transcriptStale.value = statusRes.transcriptStale
          latestJob.value = statusRes.latestJob

          if (prevStatus !== statusRes.analysisStatus && !isRunningStatus(statusRes.analysisStatus)) {
            await Promise.all([fetchTranscript(targetId, epoch), fetchQas(targetId, epoch)])
            if (!isCurrentView(targetId, epoch) || gen !== pollGeneration) return
            if (statusRes.analysisStatus === 'READY_FOR_EXTRACT') {
              ElMessage.success('转写与 AI 预校对完成，请在左侧查看或精校文稿后提取问答')
            } else if (statusRes.analysisStatus === 'COMPLETED') {
              ElMessage.success('结构化问答提取完成')
            }
          }
        }

        if (summarySettled.status === 'fulfilled') {
          const summaryRes = summarySettled.value
          smartSummary.value = summaryRes
          if (prevSummaryStatus === 'GENERATING' && summaryRes.status !== 'GENERATING') {
            if (summaryRes.status === 'READY') {
              ElMessage.success('智能摘要已就绪')
            } else if (summaryRes.status === 'FAILED') {
              ElMessage.error(summaryRes.lastErrorMessage || '智能摘要生成失败')
            }
          }
        }
        syncPolling()
      } catch {
        // Ignore polling jitter
      } finally {
        if (gen === pollGeneration) {
          pollInFlight = false
        }
      }
    }, 2000)
  } else if (!running && pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function handleBeforeUnload(e: BeforeUnloadEvent) {
  if (!uploadingAudio.value) return
  e.preventDefault()
  e.returnValue = ''
}

function setUnloadGuard(enabled: boolean) {
  if (typeof window === 'undefined') return
  if (enabled) {
    window.addEventListener('beforeunload', handleBeforeUnload)
  } else {
    window.removeEventListener('beforeunload', handleBeforeUnload)
  }
}

function goBack() {
  if (uploadingAudio.value) {
    ElMessage.warning('录音正在上传中，请等待上传完成后再离开当前页面')
    return
  }
  router.push({ name: 'interview-list' })
}

onBeforeRouteLeave(() => {
  if (uploadingAudio.value) {
    ElMessage.warning('录音正在上传中，请等待上传完成后再离开当前页面')
    return false
  }
  return true
})

function startDragSplit(e: MouseEvent) {
  if (!wsMainRef.value) return
  e.preventDefault()
  draggingSplit.value = true
  const rect = wsMainRef.value.getBoundingClientRect()
  const onMove = (ev: MouseEvent) => {
    const pct = ((ev.clientX - rect.left - 20) / Math.max(rect.width - 40, 1)) * 100
    splitRatio.value = Math.max(26, Math.min(62, pct))
  }
  const onUp = () => {
    draggingSplit.value = false
    window.removeEventListener('mousemove', onMove)
    window.removeEventListener('mouseup', onUp)
  }
  window.addEventListener('mousemove', onMove)
  window.addEventListener('mouseup', onUp)
}

function handleResize() {
  isDesktop.value = window.innerWidth >= 1024
}

function handleSeekFromTranscript(ms: number) {
  playerRef.value?.seekToMs(ms, true)
}

function handleJumpFromQa(qa: QaItem) {
  activeQaId.value = qa.id
  if (qa.startMs !== null) {
    playerRef.value?.seekToMs(qa.startMs, true)
  }
  if (qa.startSeqId !== null) {
    highlightRange.value = {
      startSeqId: qa.startSeqId,
      endSeqId: qa.endSeqId ?? qa.startSeqId,
    }
    transcriptPaneRef.value?.scrollToSeq(qa.startSeqId)
  }
}

function handleJumpFromSummaryAnchor(anchor: {
  startMs: number | null
  startSeqId: number
  endSeqId: number
}) {
  if (anchor.startMs !== null) {
    playerRef.value?.seekToMs(anchor.startMs, true)
  }
  highlightRange.value = {
    startSeqId: anchor.startSeqId,
    endSeqId: anchor.endSeqId,
  }
  transcriptPaneRef.value?.scrollToSeq(anchor.startSeqId)
}

function handleJumpFromDeckMarker(marker: AudioDeckMarker) {
  if (marker.startSeqId !== null) {
    highlightRange.value = {
      startSeqId: marker.startSeqId,
      endSeqId: marker.endSeqId ?? marker.startSeqId,
    }
    transcriptPaneRef.value?.scrollToSeq(marker.startSeqId)
  }
}

async function jumpToUploadAudio() {
  activeTab.value = 'meta'
  await nextTick()
  reuploadInputRef.value?.click()
}

async function requestGenerateSummary(
  options: { forceRegenerate: boolean; isRetry?: boolean },
  confirmedOverwrite = false,
  targetId = props.id,
  epoch = viewEpoch,
  strongOverwrite?: boolean
) {
  if (!detail.value || !isCurrentView(targetId, epoch)) return
  const { forceRegenerate, isRetry = false } = options
  const effectiveStrong = strongOverwrite ?? summaryConfirmIsStrong.value

  if (smartSummary.value?.manuallyModified && !confirmedOverwrite) {
    openSummaryOverwriteModal(targetId, epoch, forceRegenerate, true)
    return
  }

  if (
    !confirmedOverwrite &&
    !isRetry &&
    forceRegenerate &&
    smartSummary.value?.hasContent &&
    !smartSummary.value.manuallyModified
  ) {
    openSummaryOverwriteModal(targetId, epoch, forceRegenerate, false)
    return
  }

  summaryActionLoading.value = true
  try {
    const res = await interviewApi.generateSummary(targetId, {
      forceRegenerate,
      confirmedOverwrite: effectiveStrong ? confirmedOverwrite : false,
      expectedSummaryVersion:
        effectiveStrong && confirmedOverwrite
          ? (smartSummary.value?.summaryVersion ?? null)
          : null,
    })
    if (!isCurrentView(targetId, epoch)) return
    summaryOverwriteDialogVisible.value = false
    summaryOverwriteTarget.value = null
    if (res.reused && res.summary) {
      smartSummary.value = res.summary
      ElMessage.success('已复用当前逐字稿版本的智能摘要')
      return
    }
    pollGeneration += 1
    pollInFlight = false
    await fetchSummary(targetId, epoch)
    if (!isCurrentView(targetId, epoch)) return
    ElMessage.success(
      res.alreadyRunning
        ? '智能摘要正在生成中，请稍候'
        : '已启动智能摘要生成，旧摘要在完成前保持只读可见'
    )
    syncPolling()
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      await fetchSummary(targetId, epoch)
      if (!isCurrentView(targetId, epoch)) return
      openSummaryOverwriteModal(targetId, epoch, forceRegenerate, true)
      return
    }
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFLICT_STATE) {
      summaryOverwriteDialogVisible.value = false
      summaryOverwriteTarget.value = null
      await fetchSummary(targetId, epoch)
    }
    ElMessage.error(err instanceof Error ? err.message : '触发智能摘要生成失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      summaryActionLoading.value = false
    }
  }
}

function confirmOverwriteSummary() {
  const target = summaryOverwriteTarget.value
  if (!target || !isCurrentView(target.interviewId, target.epoch)) {
    summaryOverwriteDialogVisible.value = false
    summaryOverwriteTarget.value = null
    return
  }
  requestGenerateSummary(
    { forceRegenerate: target.forceRegenerate, isRetry: true },
    true,
    target.interviewId,
    target.epoch,
    target.isStrong
  )
}

async function handleUpdateSummary(payload: UpdateSummaryPayload) {
  savingSummary.value = true
  try {
    smartSummary.value = await interviewApi.updateSummary(props.id, payload)
    ElMessage.success('智能摘要已更新')
  } catch (err) {
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFLICT_STATE) {
      await fetchSummary()
    }
    ElMessage.error(err instanceof Error ? err.message : '更新智能摘要失败')
  } finally {
    savingSummary.value = false
  }
}

async function handleSaveTranscript(payload: UpdateTranscriptPayload) {
  savingTranscript.value = true
  try {
    const res = await interviewApi.updateTranscript(props.id, payload)
    transcriptVersion.value = res.transcriptVersion
    qaSourceVersion.value = res.qaSourceVersion
    transcriptStale.value = res.transcriptStale
    if (detail.value) {
      detail.value.transcriptVersion = res.transcriptVersion
      detail.value.qaSourceVersion = res.qaSourceVersion
      detail.value.transcriptStale = res.transcriptStale
    }
    await Promise.all([fetchTranscript(), fetchSummary()])
    ElMessage.success(`逐字稿精校已保存（v${res.transcriptVersion}）`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存逐字稿失败')
  } finally {
    savingTranscript.value = false
  }
}

async function requestExtractQa(
  confirmedOverwrite: boolean,
  targetId = props.id,
  epoch = viewEpoch
) {
  if (!detail.value || !isCurrentView(targetId, epoch)) return
  if (detail.value.qaManuallyModified && !confirmedOverwrite) {
    openOverwriteQaModal(targetId, epoch)
    return
  }

  actionLoading.value = true
  try {
    const res = await interviewApi.extractQa(targetId, confirmedOverwrite)
    if (!isCurrentView(targetId, epoch) || !detail.value) return
    detail.value.analysisStatus = res.analysisStatus
    detail.value.lastErrorMessage = null
    overwriteDialogVisible.value = false
    overwriteTarget.value = null
    pollGeneration += 1
    pollInFlight = false
    ElMessage.success('已启动结构化问答提取，旧列表在完成前仍保持可读')
    syncPolling()
  } catch (err) {
    if (!isCurrentView(targetId, epoch) || !detail.value) return
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      detail.value.qaManuallyModified = true
      openOverwriteQaModal(targetId, epoch)
      return
    }
    ElMessage.error(err instanceof Error ? err.message : '触发问答提取失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      actionLoading.value = false
    }
  }
}

function confirmOverwriteExtract() {
  const target = overwriteTarget.value
  if (!target || !isCurrentView(target.interviewId, target.epoch)) {
    overwriteDialogVisible.value = false
    overwriteTarget.value = null
    return
  }
  requestExtractQa(true, target.interviewId, target.epoch)
}

async function handleRetry() {
  if (!detail.value) return
  const targetId = props.id
  const epoch = viewEpoch
  actionLoading.value = true
  try {
    const res = await interviewApi.retryJob(targetId)
    if (!isCurrentView(targetId, epoch) || !detail.value) return
    detail.value.analysisStatus = res.analysisStatus
    detail.value.lastErrorMessage = null
    pollGeneration += 1
    pollInFlight = false
    ElMessage.success('已从失败阶段发起断点重试')
    syncPolling()
  } catch (err) {
    if (!isCurrentView(targetId, epoch) || !detail.value) return
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      detail.value.qaManuallyModified = true
      openOverwriteQaModal(targetId, epoch)
      return
    }
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '重试失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      actionLoading.value = false
    }
  }
}

async function handleSkipProofread() {
  if (!detail.value) return
  actionLoading.value = true
  try {
    const res = await interviewApi.skipProofread(props.id)
    detail.value.analysisStatus = res.analysisStatus
    detail.value.lastErrorMessage = null
    await fetchTranscript()
    ElMessage.success('已跳过 AI 校对，可直接查看并精校原始逐字稿')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '操作失败')
  } finally {
    actionLoading.value = false
  }
}

async function handleExportMarkdown() {
  if (!detail.value || !displayInfo.value) return
  try {
    await interviewApi.exportMarkdown(props.id, displayInfo.value.exportFilename)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '导出失败')
  }
}

function resetQaFilters() {
  qaFilters.starredOnly = false
  qaFilters.masteryStatus = ''
  qaFilters.category = ''
  fetchQas()
}

async function refreshStatusOnConflict(err: unknown, targetId: number, epoch: number) {
  if (
    !(err instanceof ApiError) ||
    err.code !== ERROR_CODES.CONFLICT_STATE ||
    !isCurrentView(targetId, epoch) ||
    !detail.value
  ) {
    return
  }
  try {
    const statusRes = await interviewApi.getAnalysisStatus(targetId)
    if (!isCurrentView(targetId, epoch) || !detail.value) {
      return
    }
    detail.value.analysisStatus = statusRes.analysisStatus
    detail.value.lastErrorMessage = statusRes.lastErrorMessage
    detail.value.qaCount = statusRes.qaCount
    detail.value.transcriptVersion = statusRes.transcriptVersion
    detail.value.qaSourceVersion = statusRes.qaSourceVersion
    detail.value.transcriptStale = statusRes.transcriptStale
    transcriptVersion.value = statusRes.transcriptVersion
    qaSourceVersion.value = statusRes.qaSourceVersion
    transcriptStale.value = statusRes.transcriptStale
    latestJob.value = statusRes.latestJob
    if (!isRunningStatus(statusRes.analysisStatus)) {
      await fetchQas(targetId, epoch)
      if (!isCurrentView(targetId, epoch)) return
    }
    syncPolling()
  } catch {
    // 忽略状态刷新异常，优先保留原错误提示
  }
}

function openCreateQa() {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  editingQa.value = null
  qaDialogVisible.value = true
}

function openEditQa(qa: QaItem) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  editingQa.value = qa
  qaDialogVisible.value = true
}

async function handleCreateQa(payload: CreateQaPayload) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  const targetId = props.id
  const epoch = viewEpoch
  savingQa.value = true
  try {
    await interviewApi.createQa(targetId, payload)
    if (!isCurrentView(targetId, epoch)) return
    qaDialogVisible.value = false
    await fetchQas(targetId, epoch)
    if (!isCurrentView(targetId, epoch)) return
    ElMessage.success('已新增问答记录')
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '新增失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      savingQa.value = false
    }
  }
}

async function handleUpdateQa(qaId: number, payload: UpdateQaPayload) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  const targetId = props.id
  const epoch = viewEpoch
  savingQa.value = true
  try {
    await interviewApi.updateQa(targetId, qaId, payload)
    if (!isCurrentView(targetId, epoch)) return
    qaDialogVisible.value = false
    await fetchQas(targetId, epoch)
    if (!isCurrentView(targetId, epoch)) return
    ElMessage.success('问答已更新')
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '更新失败')
  } finally {
    if (isCurrentView(targetId, epoch)) {
      savingQa.value = false
    }
  }
}

async function handleToggleStar(qa: QaItem) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  const targetId = props.id
  const epoch = viewEpoch
  try {
    await interviewApi.updateQa(targetId, qa.id, { isStarred: !qa.isStarred })
    if (!isCurrentView(targetId, epoch)) return
    await fetchQas(targetId, epoch)
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '更新标星失败')
  }
}

async function handleChangeMastery(qa: QaItem, status: MasteryStatus) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  const targetId = props.id
  const epoch = viewEpoch
  try {
    await interviewApi.updateQa(targetId, qa.id, { masteryStatus: status })
    if (!isCurrentView(targetId, epoch)) return
    await fetchQas(targetId, epoch)
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '更新掌握状态失败')
  }
}

async function handleSaveQaNotes(
  qa: QaItem,
  payload: { userNotes: string; userReference: string },
  done?: (succeeded: boolean) => void
) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    done?.(false)
    return
  }
  const targetId = props.id
  const epoch = viewEpoch
  try {
    await interviewApi.updateQa(targetId, qa.id, payload)
    if (!isCurrentView(targetId, epoch)) {
      done?.(true)
      return
    }
    await fetchQas(targetId, epoch)
    done?.(true)
    if (isCurrentView(targetId, epoch)) {
      ElMessage.success('复盘笔记已保存')
    }
  } catch (err) {
    done?.(false)
    if (!isCurrentView(targetId, epoch)) return
    await refreshStatusOnConflict(err, targetId, epoch)
    ElMessage.error(err instanceof Error ? err.message : '保存笔记失败')
  }
}

function openDeleteQaConfirm(qa: QaItem) {
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    return
  }
  pendingDeleteQa.value = qa
  deleteQaTarget.value = { interviewId: props.id, epoch: viewEpoch, qa }
  deleteQaModalVisible.value = true
}

async function executeDeleteQa() {
  const target = deleteQaTarget.value
  if (!target || deletingQa.value) return
  if (!isCurrentView(target.interviewId, target.epoch)) {
    deleteQaModalVisible.value = false
    pendingDeleteQa.value = null
    deleteQaTarget.value = null
    return
  }
  if (qaReadonly.value) {
    ElMessage.warning('问答正在提取中，暂不支持编辑')
    deleteQaModalVisible.value = false
    pendingDeleteQa.value = null
    deleteQaTarget.value = null
    return
  }
  deletingQa.value = true
  try {
    await interviewApi.deleteQa(target.interviewId, target.qa.id)
    if (!isCurrentView(target.interviewId, target.epoch)) return
    deleteQaModalVisible.value = false
    pendingDeleteQa.value = null
    deleteQaTarget.value = null
    await fetchQas(target.interviewId, target.epoch)
    if (!isCurrentView(target.interviewId, target.epoch)) return
    ElMessage.success('已删除该条问答')
  } catch (err) {
    if (!isCurrentView(target.interviewId, target.epoch)) return
    await refreshStatusOnConflict(err, target.interviewId, target.epoch)
    ElMessage.error(err instanceof Error ? err.message : '删除失败')
  } finally {
    if (isCurrentView(target.interviewId, target.epoch)) {
      deletingQa.value = false
    }
  }
}

async function handleSaveMeta() {
  if (!detail.value) return
  const rn = metaForm.roundName.trim()
  if (!rn) {
    ElMessage.warning('轮次 / 环节不能为空')
    return
  }

  if (detail.value.interviewType === 'TECH_JOB') {
    if (!metaForm.company.trim() || !metaForm.position.trim()) {
      ElMessage.warning('公司名称与岗位名称不能为空')
      return
    }
  } else if (!metaForm.university.trim()) {
    ElMessage.warning('院校名称不能为空')
    return
  }

  savingMeta.value = true
  try {
    const payload =
      detail.value.interviewType === 'TECH_JOB'
        ? {
            roundName: rn,
            interviewTime: normalizeIsoTime(metaForm.interviewTime),
            resultStatus: metaForm.resultStatus,
            summaryNotes: metaForm.summaryNotes.trim(),
            jobProfile: {
              company: metaForm.company.trim(),
              department: metaForm.department.trim(),
              position: metaForm.position.trim(),
              jobDirection: metaForm.jobDirection.trim(),
              workLocation: metaForm.workLocation.trim(),
              recruitmentType: metaForm.recruitmentType,
            },
          }
        : {
            roundName: rn,
            interviewTime: normalizeIsoTime(metaForm.interviewTime),
            resultStatus: metaForm.resultStatus,
            summaryNotes: metaForm.summaryNotes.trim(),
            gradProfile: {
              university: metaForm.university.trim(),
              school: metaForm.school.trim(),
              major: metaForm.major.trim(),
              researchDirection: metaForm.researchDirection.trim(),
              degreeType: metaForm.degreeType,
              admissionStage: metaForm.admissionStage,
              interviewSubtype: metaForm.interviewSubtype,
              mentorName: metaForm.mentorName.trim(),
              labName: metaForm.labName.trim(),
            },
          }

    const updated = await interviewApi.updateInterview(props.id, payload)
    detail.value = updated
    syncMetaForm(updated)
    ElMessage.success('场次元数据与备注已保存')
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '保存失败')
  } finally {
    savingMeta.value = false
  }
}

async function handleUploadAudioInDetail(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !detail.value) return
  const errMsg = validateAudioFile(file)
  if (errMsg) {
    ElMessage.error(errMsg)
    return
  }

  const targetId = props.id
  const epoch = viewEpoch
  uploadingAudio.value = true
  uploadingFileName.value = file.name
  uploadDetailPhase.value = isDemoMode() ? 'uploading' : 'hashing'
  uploadPercent.value = 0
  uploadedBytes.value = 0
  uploadTotalBytes.value = file.size
  setUnloadGuard(true)

  try {
    let res
    if (isDemoMode()) {
      res = await interviewApi.uploadAudio(targetId, file, (progress) => {
        if (!isCurrentView(targetId, epoch)) return
        uploadPercent.value = progress.percent
        uploadedBytes.value = progress.loaded
        uploadTotalBytes.value = progress.total
      })
    } else {
      res = await uploadAudioMultipart(targetId, file, {
        onProgress: (progress) => {
          if (!isCurrentView(targetId, epoch)) return
          uploadDetailPhase.value = progress.stage
          uploadPercent.value = progress.percent
          uploadedBytes.value = progress.loadedBytes
          uploadTotalBytes.value = progress.totalBytes
        },
      })
    }
    if (!isCurrentView(targetId, epoch) || !detail.value) return
    detail.value.hasAudio = true
    detail.value.analysisStatus = res.analysisStatus
    pollGeneration += 1
    pollInFlight = false
    ElMessage.success('录音已上传并开始异步转码与转写')
    syncPolling()
  } catch (err) {
    if (!isCurrentView(targetId, epoch)) return
    ElMessage.error(err instanceof Error ? err.message : '上传失败')
  } finally {
    uploadingAudio.value = false
    uploadingFileName.value = ''
    uploadPercent.value = 0
    uploadedBytes.value = 0
    uploadTotalBytes.value = 0
    setUnloadGuard(false)
  }
}

async function executeDeleteInterview() {
  const target = deleteInterviewTarget.value
  if (!detail.value || !target || deletingInterview.value) return
  if (!isCurrentView(target.interviewId, target.epoch)) {
    deleteInterviewModalVisible.value = false
    deleteInterviewTarget.value = null
    return
  }
  deletingInterview.value = true
  try {
    await interviewApi.deleteInterview(target.interviewId)
    if (!isCurrentView(target.interviewId, target.epoch)) return
    deleteInterviewModalVisible.value = false
    deleteInterviewTarget.value = null
    ElMessage.success('已彻底删除该面试档案')
    goBack()
  } catch (err) {
    if (!isCurrentView(target.interviewId, target.epoch)) return
    ElMessage.error(err instanceof Error ? err.message : '删除失败')
  } finally {
    if (isCurrentView(target.interviewId, target.epoch)) {
      deletingInterview.value = false
    }
  }
}

function consumeConfirmOverwriteQuery(targetId: number, epoch: number) {
  if (route.query.confirmOverwriteQa !== '1') return
  const nextQuery = { ...route.query }
  delete nextQuery.confirmOverwriteQa
  router.replace({ query: nextQuery })
  if (
    detail.value &&
    detail.value.qaManuallyModified &&
    (detail.value.analysisStatus === 'EXTRACT_FAILED' ||
      detail.value.analysisStatus === 'COMPLETED' ||
      detail.value.analysisStatus === 'READY_FOR_EXTRACT')
  ) {
    openOverwriteQaModal(targetId, epoch)
  }
}

function syncTabFromRoute() {
  const t = route.query.tab
  if (t === 'meta' || t === 'ai-summary' || t === 'qas') {
    activeTab.value = t
  }
}

watch(
  () => route.query.confirmOverwriteQa,
  (val) => {
    if (val === '1' && !loading.value && detail.value) {
      consumeConfirmOverwriteQuery(props.id, viewEpoch)
    }
  }
)

watch(
  () => props.id,
  () => {
    viewEpoch += 1
    pollGeneration += 1
    pollInFlight = false
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
    closeAllOperationModals()
    actionLoading.value = false
    summaryActionLoading.value = false
    savingQa.value = false
    deletingQa.value = false
    deletingInterview.value = false
    highlightRange.value = null
    activeQaId.value = null
    syncTabFromRoute()
    fetchAll()
  }
)

onMounted(() => {
  syncTabFromRoute()
  fetchAll()
  window.addEventListener('resize', handleResize)
})

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
  setUnloadGuard(false)
  window.removeEventListener('resize', handleResize)
})
</script>
