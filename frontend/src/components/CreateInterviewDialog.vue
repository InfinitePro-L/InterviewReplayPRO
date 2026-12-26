<template>
  <Teleport to="body">
    <div
      v-if="visible"
      class="fixed inset-0 z-40 bg-[#1A1918]/36 backdrop-blur-[3px] flex items-center justify-center p-4"
      @click="handleClose"
    >
      <div
        class="pop-in bench-card w-full max-w-[610px] !shadow-2xl flex flex-col max-h-[90vh]"
        @click.stop
      >
        <!-- Modal Header -->
        <div class="shrink-0 px-7 pt-6 pb-4 flex items-center justify-between gap-3">
          <h2 class="m-0 text-[17px] font-bold tracking-[-0.02em] text-[#191C24]">
            新建面试档案
          </h2>
          <button
            type="button"
            :disabled="submitting"
            class="w-8 h-8 rounded-[10px] hover:bg-[#F1EFE9] text-[#5E6370] hover:text-[#191C24] flex items-center justify-center transition cursor-pointer disabled:opacity-40"
            @click="handleClose"
          >
            <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
              <path stroke-linecap="round" d="M6 18L18 6M6 6l12 12" />
            </svg>
          </button>
        </div>

        <!-- Recessed 3-Key Scenario Tray -->
        <div class="shrink-0 px-7 pb-4">
          <div class="recessed-tray p-1 grid grid-cols-3 gap-1 text-[13px]">
            <button
              v-for="key in sceneKeys"
              :key="key"
              type="button"
              :disabled="submitting"
              class="py-2 rounded-[10px] transition cursor-pointer disabled:opacity-60"
              :class="
                createScene === key
                  ? 'bg-white text-[#191C24] font-bold shadow-sm ring-1 ring-[#E5E2DA]'
                  : 'text-[#5E6370] hover:text-[#191C24]'
              "
              @click="switchScene(key)"
            >
              {{ SCENE_PRESETS[key].title }}
            </button>
          </div>
        </div>

        <!-- Scrollable Form Body -->
        <div class="flex-1 overflow-y-auto px-7 pb-5 space-y-5">
          <!-- JOB FIELDS -->
          <div v-if="createScene === 'JOB'" class="space-y-3.5">
            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs font-semibold text-[#343844] mb-1">
                  公司名称 <span class="text-[#BC3A3A]">*</span>
                </label>
                <input
                  v-model="form.company"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  :class="{ err: errors.company }"
                  placeholder="如：字节跳动"
                  @input="delete errors.company"
                />
                <div v-if="errors.company" class="mt-1 text-[11px] text-[#BC3A3A]">
                  {{ errors.company }}
                </div>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">部门 / 团队</label>
                <input
                  v-model="form.department"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：基础架构"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs font-semibold text-[#343844] mb-1">
                  岗位名称 <span class="text-[#BC3A3A]">*</span>
                </label>
                <input
                  v-model="form.position"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  :class="{ err: errors.position }"
                  placeholder="如：Java 后端开发实习生"
                  @input="delete errors.position"
                />
                <div v-if="errors.position" class="mt-1 text-[11px] text-[#BC3A3A]">
                  {{ errors.position }}
                </div>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">岗位方向</label>
                <input
                  v-model="form.jobDirection"
                  :disabled="submitting"
                  maxlength="64"
                  class="bench-input"
                  placeholder="选填，如：分布式存储"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">招聘类型</label>
                <select v-model="form.recruitmentType" :disabled="submitting" class="bench-input">
                  <option v-for="o in RECRUITMENT_TYPE_OPTIONS" :key="o.value" :value="o.value">
                    {{ o.label }}
                  </option>
                </select>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">工作地点</label>
                <input
                  v-model="form.workLocation"
                  :disabled="submitting"
                  maxlength="64"
                  class="bench-input"
                  placeholder="选填，如：北京 / 杭州"
                />
              </div>
            </div>
          </div>

          <!-- COLLEGE FIELDS -->
          <div v-else-if="createScene === 'COLLEGE'" class="space-y-3.5">
            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs font-semibold text-[#343844] mb-1">
                  院校名称 <span class="text-[#BC3A3A]">*</span>
                </label>
                <input
                  v-model="form.university"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  :class="{ err: errors.university }"
                  placeholder="如：清华大学"
                  @input="delete errors.university"
                />
                <div v-if="errors.university" class="mt-1 text-[11px] text-[#BC3A3A]">
                  {{ errors.university }}
                </div>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">学院 / 院系</label>
                <input
                  v-model="form.school"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：计算机系"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">专业名称</label>
                <input
                  v-model="form.major"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：计算机科学与技术"
                />
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">研究方向</label>
                <input
                  v-model="form.researchDirection"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：系统结构"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">学位类型</label>
                <select v-model="form.degreeType" :disabled="submitting" class="bench-input">
                  <option v-for="o in DEGREE_TYPE_OPTIONS" :key="o.value" :value="o.value">
                    {{ o.label }}
                  </option>
                </select>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">推免阶段</label>
                <select v-model="form.admissionStage" :disabled="submitting" class="bench-input">
                  <option v-for="o in ADMISSION_STAGE_OPTIONS" :key="o.value" :value="o.value">
                    {{ o.label }}
                  </option>
                </select>
              </div>
            </div>

            <div>
              <button
                type="button"
                class="text-xs text-[#868B97] hover:text-[#3849B8] cursor-pointer"
                @click="collegeSecondaryOpen = !collegeSecondaryOpen"
              >
                {{ collegeSecondaryOpen ? '− 收起意向导师与实验室' : '+ 补充意向导师或实验室（选填）' }}
              </button>
              <div v-if="collegeSecondaryOpen" class="grid grid-cols-1 sm:grid-cols-2 gap-3.5 pt-2.5">
                <input
                  v-model="form.mentorName"
                  :disabled="submitting"
                  maxlength="64"
                  class="bench-input"
                  placeholder="意向导师姓名"
                />
                <input
                  v-model="form.labName"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="意向实验室 / 课题组"
                />
              </div>
            </div>
          </div>

          <!-- MENTOR FIELDS -->
          <div v-else class="space-y-3.5">
            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs font-semibold text-[#343844] mb-1">
                  院校名称 <span class="text-[#BC3A3A]">*</span>
                </label>
                <input
                  v-model="form.university"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  :class="{ err: errors.university }"
                  placeholder="如：北京大学"
                  @input="delete errors.university"
                />
                <div v-if="errors.university" class="mt-1 text-[11px] text-[#BC3A3A]">
                  {{ errors.university }}
                </div>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">学院 / 院系</label>
                <input
                  v-model="form.school"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：计算机学院"
                />
              </div>
            </div>

            <div class="recessed-well !bg-[#FCF7F2] !border-[#F0D9C6] p-3.5 space-y-2.5">
              <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
                <span class="font-semibold text-[#B55E22]">导师与课题组</span>
                <span class="text-[#868B97]">兼容导师 1v1 与导师+师兄师姐共同参与</span>
              </div>
              <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <input
                  v-model="form.mentorName"
                  :disabled="submitting"
                  maxlength="64"
                  class="bench-input"
                  placeholder="导师姓名（如：陈教授）"
                />
                <input
                  v-model="form.labName"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="实验室 / 课题组"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">专业名称</label>
                <input
                  v-model="form.major"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，未定可留空"
                />
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">研究方向</label>
                <input
                  v-model="form.researchDirection"
                  :disabled="submitting"
                  maxlength="128"
                  class="bench-input"
                  placeholder="选填，如：大模型推理优化"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">学位类型</label>
                <select v-model="form.degreeType" :disabled="submitting" class="bench-input">
                  <option v-for="o in DEGREE_TYPE_OPTIONS" :key="o.value" :value="o.value">
                    {{ o.label }}
                  </option>
                </select>
              </div>
              <div>
                <label class="block text-xs text-[#5E6370] mb-1">推免阶段</label>
                <select v-model="form.admissionStage" :disabled="submitting" class="bench-input">
                  <option v-for="o in ADMISSION_STAGE_OPTIONS" :key="o.value" :value="o.value">
                    {{ o.label }}
                  </option>
                </select>
              </div>
            </div>
          </div>

          <hr class="dash-line m-0" />

          <!-- Common Fields -->
          <div class="grid grid-cols-1 sm:grid-cols-3 gap-3.5">
            <div>
              <label class="block text-xs font-semibold text-[#343844] mb-1">
                轮次 / 环节 <span class="text-[#BC3A3A]">*</span>
              </label>
              <input
                v-model="form.roundName"
                :disabled="submitting"
                maxlength="64"
                class="bench-input"
                :class="{ err: errors.roundName }"
                :placeholder="currentPreset.defaultRound"
                @input="handleRoundInput"
              />
              <div v-if="errors.roundName" class="mt-1 text-[11px] text-[#BC3A3A]">
                {{ errors.roundName }}
              </div>
              <div v-if="currentPreset.quickRounds.length > 0" class="mt-1.5 flex flex-wrap gap-1.5">
                <button
                  v-for="r in currentPreset.quickRounds"
                  :key="r"
                  type="button"
                  :disabled="submitting"
                  class="rounded-[6px] px-1.5 py-0.5 text-[10.5px] border transition cursor-pointer"
                  :class="
                    form.roundName === r
                      ? 'bg-[#EEF1FC] border-[#C8D3F8] text-[#3849B8] font-semibold'
                      : 'bg-[#FAF9F6] border-[#E5E2DA] text-[#5E6370] hover:text-[#191C24]'
                  "
                  @click="pickQuickRound(r)"
                >
                  {{ r }}
                </button>
              </div>
            </div>

            <div>
              <label class="block text-xs font-semibold text-[#343844] mb-1">
                面试时间 <span class="text-[#BC3A3A]">*</span>
              </label>
              <input
                v-model="form.interviewTime"
                type="datetime-local"
                :disabled="submitting"
                class="bench-input mono !text-xs"
                :class="{ err: errors.interviewTime }"
                @change="delete errors.interviewTime"
              />
              <div v-if="errors.interviewTime" class="mt-1 text-[11px] text-[#BC3A3A]">
                {{ errors.interviewTime }}
              </div>
            </div>

            <div>
              <label class="block text-xs text-[#5E6370] mb-1">面试结果</label>
              <select v-model="form.resultStatus" :disabled="submitting" class="bench-input">
                <option value="PENDING">{{ currentPreset.resultLabels.PENDING }}</option>
                <option value="PASSED">{{ currentPreset.resultLabels.PASSED }}</option>
                <option value="FAILED">{{ currentPreset.resultLabels.FAILED }}</option>
              </select>
            </div>
          </div>

          <!-- Recessed Audio Dropzone (Preserves full M1 Multipart + Resumable Upload) -->
          <div
            class="recessed-well !border-dashed !border-[#CFCBC0] px-4 py-3 transition hover:!border-[#3849B8]/60"
            @dragover.prevent
            @drop.prevent="handleDrop"
          >
            <input
              ref="fileInputRef"
              type="file"
              accept=".mp3,.m4a,.wav,.aac,.flac,.ogg"
              class="hidden"
              @change="handleFileChange"
            />
            <div v-if="!selectedFile" class="flex items-center justify-between gap-3 text-xs">
              <div class="flex items-center gap-2.5 text-[#343844]">
                <span class="w-8 h-8 rounded-[9px] bg-white border border-[#E5E2DA] text-[#3849B8] flex items-center justify-center shadow-sm shrink-0">
                  <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.7" viewBox="0 0 24 24">
                    <path stroke-linecap="round" stroke-linejoin="round" d="M12 16V4m0 0l-4 4m4-4l4 4M4 16v2a2 2 0 002 2h12a2 2 0 002-2v-2" />
                  </svg>
                </span>
                <div>
                  <div>
                    拖拽录音至此，或
                    <button
                      type="button"
                      class="font-semibold text-[#3849B8] hover:underline cursor-pointer"
                      @click="fileInputRef?.click()"
                    >
                      选择音频文件
                    </button>
                  </div>
                  <div class="mono text-[10.5px] text-[#868B97]">
                    MP3 / M4A / WAV / FLAC · MAX 2GB · 分片直传支持断点续传
                  </div>
                </div>
              </div>
            </div>

            <div v-else class="space-y-2.5 text-xs">
              <div class="flex items-center justify-between gap-3">
                <span class="font-semibold text-[#191C24] truncate">
                  {{ selectedFile.name }}
                  <span class="mono font-normal text-[#868B97]">({{ formatMb(selectedFile.size) }} MB)</span>
                </span>
                <button
                  v-if="!submitting"
                  type="button"
                  class="text-[#868B97] hover:text-[#BC3A3A] shrink-0 cursor-pointer"
                  @click="clearFile"
                >
                  移除
                </button>
              </div>

              <!-- Real-time Upload Progress -->
              <div
                v-if="submitting"
                class="rounded-[10px] border border-[#D4DCFA] bg-[#F5F7FE] px-3 py-2.5 space-y-1.5"
              >
                <div class="flex items-center justify-between gap-2 text-xs">
                  <span class="font-medium text-[#2A3791]">{{ uploadStatusText }}</span>
                  <span class="shrink-0 mono font-semibold text-[#3849B8]">{{ uploadPercent }}%</span>
                </div>
                <div class="w-full h-1.5 rounded-full bg-[#DCE2F9] overflow-hidden">
                  <div
                    class="h-full bg-[#3849B8] rounded-full transition-all duration-200"
                    :style="{ width: `${uploadPercent}%` }"
                  ></div>
                </div>
                <div class="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[#4C58A6] mono">
                  <span>
                    {{ formatMb(uploadedBytes) }} / {{ formatMb(uploadTotalBytes || selectedFile.size) }} MB
                    <template v-if="uploadPhase === 'uploading' && totalParts > 0">
                      （已传 {{ uploadedParts }}/{{ totalParts }} 片{{ resumedUpload ? '，已续传' : '' }}）
                    </template>
                  </span>
                  <span>上传期间已锁定弹窗，请勿关闭页面</span>
                </div>
              </div>

              <!-- Resumable Error Hint -->
              <div
                v-else-if="uploadInterruptedError"
                class="rounded-[10px] border border-[#F0CFCB] bg-[#FDF4F3] px-3 py-2 text-xs text-[#9E2E2E] space-y-0.5"
              >
                <div class="font-medium">上传中断：{{ uploadInterruptedError }}</div>
                <div class="text-[11px] text-[#8E3535]">
                  已上传的分片已保存在云端，点击下方「继续上传（断点续传）」将仅补传剩余分片。
                </div>
              </div>
            </div>
          </div>

          <!-- Optional Summary Notes -->
          <div>
            <label class="block text-xs text-[#5E6370] mb-1">补充备注</label>
            <textarea
              v-model="form.summaryNotes"
              :disabled="submitting"
              rows="2"
              class="bench-input"
              placeholder="选填，记录整体体感、反问要点或后续跟进..."
            ></textarea>
          </div>

          <!-- Collapsible Advanced Settings -->
          <div class="pt-1 border-t border-dashed border-[#DFDBD1]">
            <button
              type="button"
              class="w-full py-1.5 flex items-center justify-between text-xs text-[#5E6370] hover:text-[#191C24] cursor-pointer"
              @click="advancedOpen = !advancedOpen"
            >
              <span>
                高级设置 · ASR 说话人数（{{ speakerMode === 'auto' ? '自动识别' : `${manualSpeakerCount} 人` }}）
                <strong
                  v-if="createScene !== 'JOB' && gradSubtypeOtherOverride"
                  class="text-[#3849B8] font-semibold"
                >
                  · 形式：其他 (OTHER)
                </strong>
              </span>
              <svg
                class="w-3.5 h-3.5 transition"
                :class="{ 'rotate-180': advancedOpen }"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
                viewBox="0 0 24 24"
              >
                <path stroke-linecap="round" stroke-linejoin="round" d="M6 9l6 6 6-6" />
              </svg>
            </button>

            <div v-if="advancedOpen" class="pt-2.5 space-y-3 text-xs">
              <div class="flex items-center justify-between gap-3">
                <span class="text-[#343844]">预期说话人数（建档后不可改）</span>
                <div class="flex items-center gap-2">
                  <div class="recessed-tray !rounded-[9px] p-0.5 inline-flex text-[11px]">
                    <button
                      type="button"
                      :disabled="submitting"
                      class="px-2.5 py-0.5 rounded-[7px] cursor-pointer"
                      :class="
                        speakerMode === 'auto'
                          ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                          : 'text-[#5E6370]'
                      "
                      @click="speakerMode = 'auto'"
                    >
                      自动
                    </button>
                    <button
                      type="button"
                      :disabled="submitting"
                      class="px-2.5 py-0.5 rounded-[7px] cursor-pointer"
                      :class="
                        speakerMode === 'manual'
                          ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                          : 'text-[#5E6370]'
                      "
                      @click="speakerMode = 'manual'"
                    >
                      手动
                    </button>
                  </div>
                  <input
                    v-if="speakerMode === 'manual'"
                    v-model.number="manualSpeakerCount"
                    type="number"
                    min="2"
                    max="20"
                    :disabled="submitting"
                    class="w-16 bench-input !h-7 mono text-center"
                    @change="clampSpeakerCount"
                  />
                </div>
              </div>

              <label
                v-if="createScene !== 'JOB'"
                class="flex items-center justify-between text-[#5E6370] cursor-pointer select-none"
              >
                <span>改为「其他面试形式 (OTHER)」</span>
                <input
                  v-model="gradSubtypeOtherOverride"
                  type="checkbox"
                  :disabled="submitting"
                  class="accent-[#3849B8] cursor-pointer"
                />
              </label>

              <p class="m-0 text-[11px] text-[#868B97] leading-relaxed">
                录音仅存于个人私有阿里云 OSS，经短期签名交由阿里云百炼 Paraformer-v2 转写、DeepSeek 增量校对；支持随时彻底删除。
              </p>
            </div>
          </div>
        </div>

        <!-- Modal Footer -->
        <div class="shrink-0 px-7 py-4 border-t border-[#EFECE4] bg-[#FAF9F6] flex items-center justify-end gap-2.5">
          <button
            type="button"
            :disabled="submitting"
            class="btn-tactile-ghost px-4 py-2 text-xs font-medium cursor-pointer disabled:opacity-50"
            @click="handleClose"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="submitting"
            class="btn-tactile-accent disabled:opacity-60 px-4 py-2 text-xs font-semibold cursor-pointer"
            @click="handleSubmit"
          >
            {{ submitButtonText }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index'
import { interviewApi, isDemoMode } from '@/api/interviews'
import type {
  AdmissionStage,
  CreateInterviewPayload,
  CreateScenePreset,
  DegreeType,
  GradInterviewSubtype,
  RecruitmentType,
  ResultStatus,
} from '@/types/interview'
import {
  ADMISSION_STAGE_OPTIONS,
  DEGREE_TYPE_OPTIONS,
  RECRUITMENT_TYPE_OPTIONS,
  SCENE_PRESETS,
  validateAudioFile,
} from '@/utils/format'
import { uploadAudioMultipart } from '@/utils/multipartUploader'

const props = defineProps<{
  visible: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void
  (e: 'created', interviewId: number): void
}>()

const sceneKeys: CreateScenePreset[] = ['JOB', 'COLLEGE', 'MENTOR']

const fileInputRef = ref<HTMLInputElement | null>(null)
const selectedFile = ref<File | null>(null)
const submitting = ref(false)
const uploadPhase = ref<'idle' | 'creating' | 'hashing' | 'initializing' | 'uploading' | 'completing'>('idle')
const uploadPercent = ref(0)
const uploadedBytes = ref(0)
const uploadTotalBytes = ref(0)
const uploadedParts = ref(0)
const totalParts = ref(0)
const resumedUpload = ref(false)
const uploadInterruptedError = ref<string | null>(null)
const createdInterviewId = ref<number | null>(null)

const createScene = ref<CreateScenePreset>('JOB')
const collegeSecondaryOpen = ref(false)
const advancedOpen = ref(false)
const gradSubtypeOtherOverride = ref(false)
const speakerMode = ref<'auto' | 'manual'>('auto')
const manualSpeakerCount = ref(2)
const roundTouched = ref(false)

const errors = reactive<Record<string, string>>({})

function defaultNowLocal(): string {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

const form = reactive({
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
  mentorName: '',
  labName: '',

  roundName: '一面',
  interviewTime: defaultNowLocal(),
  resultStatus: 'PENDING' as ResultStatus,
  summaryNotes: '',
})

const currentPreset = computed(() => SCENE_PRESETS[createScene.value])

function formatMb(bytes: number): string {
  return (bytes / 1024 / 1024).toFixed(2)
}

const uploadStatusText = computed(() => {
  if (uploadPhase.value === 'creating') return '正在创建面试档案...'
  if (uploadPhase.value === 'hashing') return '正在计算文件指纹（MD5）...'
  if (uploadPhase.value === 'initializing') return '正在初始化分片上传会话...'
  if (uploadPhase.value === 'completing') return '正在合并云端分片并启动异步转码...'
  if (totalParts.value > 0) {
    return `正在分片直传 OSS（已传 ${uploadedParts.value}/${totalParts.value} 片）...`
  }
  return '正在上传面试录音...'
})

const submitButtonText = computed(() => {
  if (submitting.value && selectedFile.value) {
    if (uploadPhase.value === 'creating') return '创建档案中...'
    if (uploadPhase.value === 'hashing') return `计算指纹 ${uploadPercent.value}%`
    if (uploadPhase.value === 'initializing') return '初始化会话...'
    if (uploadPhase.value === 'completing') return '合并文件中...'
    return `直传中 ${uploadPercent.value}%`
  }
  if (submitting.value) return '创建中...'
  if (createdInterviewId.value !== null && selectedFile.value && uploadInterruptedError.value) {
    return '继续上传（断点续传）'
  }
  return selectedFile.value ? '创建并上传解析' : '创建面试档案'
})

function handleBeforeUnload(e: BeforeUnloadEvent) {
  if (!submitting.value) return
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

function clearErrors() {
  for (const k of Object.keys(errors)) delete errors[k]
}

function switchScene(key: CreateScenePreset) {
  if (submitting.value) return
  createScene.value = key
  gradSubtypeOtherOverride.value = false
  clearErrors()
  const defaults = new Set(['一面', '综合面试', '初面', ''])
  if (!roundTouched.value || defaults.has(form.roundName.trim())) {
    form.roundName = SCENE_PRESETS[key].defaultRound
    roundTouched.value = false
  }
}

function handleRoundInput() {
  roundTouched.value = true
  delete errors.roundName
}

function pickQuickRound(r: string) {
  form.roundName = r
  roundTouched.value = true
  delete errors.roundName
}

function clampSpeakerCount() {
  manualSpeakerCount.value = Math.max(2, Math.min(20, Number(manualSpeakerCount.value) || 2))
}

function resetAll() {
  createScene.value = 'JOB'
  collegeSecondaryOpen.value = false
  advancedOpen.value = false
  gradSubtypeOtherOverride.value = false
  speakerMode.value = 'auto'
  manualSpeakerCount.value = 2
  roundTouched.value = false
  clearErrors()
  Object.assign(form, {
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
    mentorName: '',
    labName: '',
    roundName: '一面',
    interviewTime: defaultNowLocal(),
    resultStatus: 'PENDING' as ResultStatus,
    summaryNotes: '',
  })
  selectedFile.value = null
  uploadPhase.value = 'idle'
  uploadPercent.value = 0
  uploadedBytes.value = 0
  uploadTotalBytes.value = 0
  uploadedParts.value = 0
  totalParts.value = 0
  resumedUpload.value = false
  uploadInterruptedError.value = null
  createdInterviewId.value = null
}

watch(
  () => props.visible,
  (val) => {
    if (val) resetAll()
  }
)

function acceptFile(file: File | undefined) {
  if (submitting.value || !file) return
  const err = validateAudioFile(file)
  if (err) {
    ElMessage.error(err)
    return
  }
  selectedFile.value = file
  uploadInterruptedError.value = null
}

function handleFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  acceptFile(input.files?.[0])
  input.value = ''
}

function handleDrop(e: DragEvent) {
  acceptFile(e.dataTransfer?.files?.[0])
}

function clearFile() {
  if (submitting.value) return
  selectedFile.value = null
  uploadInterruptedError.value = null
}

function handleClose() {
  if (submitting.value) {
    ElMessage.warning('录音正在上传中，请勿关闭弹窗')
    return
  }
  emit('update:visible', false)
}

function trimOrNull(s: string): string | null {
  const t = s.trim()
  return t ? t : null
}

function normalizeIsoTime(val: string): string {
  if (!val) return ''
  return val.length === 16 ? `${val}:00` : val
}

function buildPayload(): CreateInterviewPayload {
  const preset = currentPreset.value
  const base: CreateInterviewPayload = {
    interviewType: preset.interviewType,
    roundName: form.roundName.trim() || preset.defaultRound,
    interviewTime: normalizeIsoTime(form.interviewTime),
    resultStatus: form.resultStatus,
    expectedSpeakerCount: speakerMode.value === 'manual' ? manualSpeakerCount.value : null,
    summaryNotes: trimOrNull(form.summaryNotes),
  }

  if (preset.interviewType === 'TECH_JOB') {
    return {
      ...base,
      jobProfile: {
        company: form.company.trim(),
        department: trimOrNull(form.department),
        position: form.position.trim(),
        jobDirection: trimOrNull(form.jobDirection),
        workLocation: trimOrNull(form.workLocation),
        recruitmentType: form.recruitmentType,
      },
    }
  }

  const subtype: GradInterviewSubtype = gradSubtypeOtherOverride.value
    ? 'OTHER'
    : (preset.gradSubtype as GradInterviewSubtype)

  return {
    ...base,
    gradProfile: {
      university: form.university.trim(),
      school: trimOrNull(form.school),
      major: trimOrNull(form.major),
      researchDirection: trimOrNull(form.researchDirection),
      degreeType: form.degreeType,
      admissionStage: form.admissionStage,
      interviewSubtype: subtype,
      mentorName: trimOrNull(form.mentorName),
      labName: trimOrNull(form.labName),
    },
  }
}

function validate(): boolean {
  clearErrors()
  if (createScene.value === 'JOB') {
    if (!form.company.trim()) errors.company = '请输入公司名称'
    if (!form.position.trim()) errors.position = '请输入岗位名称'
  } else {
    if (!form.university.trim()) errors.university = '请输入院校名称'
  }
  if (!form.roundName.trim()) errors.roundName = '请输入轮次 / 环节'
  if (!form.interviewTime) errors.interviewTime = '请选择面试时间'
  return Object.keys(errors).length === 0
}

async function handleSubmit() {
  if (!validate()) {
    ElMessage.warning('请先填写标 * 的必填项')
    return
  }

  submitting.value = true
  uploadInterruptedError.value = null
  uploadPhase.value = createdInterviewId.value === null ? 'creating' : 'hashing'
  uploadPercent.value = 0
  uploadedBytes.value = 0
  uploadTotalBytes.value = selectedFile.value?.size ?? 0
  uploadedParts.value = 0
  totalParts.value = 0
  resumedUpload.value = false
  setUnloadGuard(Boolean(selectedFile.value))

  try {
    let id = createdInterviewId.value
    if (id === null) {
      const created = await interviewApi.createInterview(buildPayload())
      id = created.id
      createdInterviewId.value = id
    }

    if (selectedFile.value) {
      if (isDemoMode()) {
        uploadPhase.value = 'uploading'
        await interviewApi.uploadAudio(id, selectedFile.value, (progress) => {
          uploadPercent.value = progress.percent
          uploadedBytes.value = progress.loaded
          uploadTotalBytes.value = progress.total
        })
      } else {
        await uploadAudioMultipart(id, selectedFile.value, {
          onProgress: (progress) => {
            uploadPhase.value = progress.stage
            uploadPercent.value = progress.percent
            uploadedBytes.value = progress.loadedBytes
            uploadTotalBytes.value = progress.totalBytes
            uploadedParts.value = progress.uploadedParts
            totalParts.value = progress.totalParts
            resumedUpload.value = progress.resumed
          },
        })
      }
      ElMessage.success('已创建档案并开始异步转码与转写')
    } else {
      ElMessage.success('面试档案已创建')
    }

    createdInterviewId.value = null
    uploadInterruptedError.value = null
    emit('update:visible', false)
    emit('created', id)
  } catch (err) {
    const message = err instanceof Error ? err.message : '创建失败'
    if (createdInterviewId.value !== null && selectedFile.value) {
      uploadInterruptedError.value = message
    }
    ElMessage.error(message)
  } finally {
    submitting.value = false
    uploadPhase.value = 'idle'
    setUnloadGuard(false)
  }
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && props.visible && !submitting.value) {
    handleClose()
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onUnmounted(() => {
  setUnloadGuard(false)
  window.removeEventListener('keydown', onKeydown)
})
</script>
