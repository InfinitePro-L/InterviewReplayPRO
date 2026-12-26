<template>
  <div class="min-h-screen flex flex-col">
    <!-- Sticky Frosted Topbar -->
    <header class="sticky top-0 z-20 topbar-glass">
      <div class="max-w-[1060px] mx-auto px-6 h-[62px] flex items-center justify-between gap-4">
        <div class="flex items-center gap-3 min-w-0">
          <div class="w-9 h-9 rounded-[11px] bg-[#3849B8] text-white flex items-center justify-center shadow-sm shrink-0">
            <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="1.9" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" d="M4 13v-1a8 8 0 0116 0v1" />
              <rect x="3" y="13" width="4" height="7" rx="2" />
              <rect x="17" y="13" width="4" height="7" rx="2" />
            </svg>
          </div>
          <div class="min-w-0">
            <div class="text-[15.5px] font-bold tracking-[-0.02em] text-[#191C24] leading-tight">
              InterviewReplay
            </div>
            <div class="text-[11px] text-[#7D828F] hidden sm:block truncate">
              面试录音结构化复盘 · 求职 / 推免
            </div>
          </div>
        </div>

        <div class="flex items-center gap-2.5 shrink-0">
          <span
            v-if="staticDemoBuild"
            title="当前为静态在线 Demo（内置脱敏面试样例与模拟音频），所有修改仅保留在本次浏览器会话中"
            class="hidden md:inline-flex items-center gap-1.5 h-8 rounded-full border px-2.5 text-[11px] font-medium bg-[#FCF6EC] border-[#EDD3A8] text-[#9A570E]"
          >
            <span class="w-1.5 h-1.5 rounded-full bg-[#C27218]"></span>
            <span>在线 Demo</span>
          </span>

          <button
            v-else
            type="button"
            title="切换内置模拟数据（?demo）与本地真实后端"
            class="hidden md:inline-flex items-center gap-1.5 h-8 rounded-full border px-2.5 text-[11px] font-medium transition cursor-pointer"
            :class="
              demoActive
                ? 'bg-[#FCF6EC] border-[#EDD3A8] text-[#9A570E]'
                : 'bg-white border-[#E5E2DA] text-[#5E6370] hover:text-[#191C24]'
            "
            @click="toggleDemoMode"
          >
            <span
              class="w-1.5 h-1.5 rounded-full"
              :class="demoActive ? 'bg-[#C27218]' : 'bg-[#1F7A5C]'"
            ></span>
            <span>{{ demoActive ? 'Demo 模拟' : '本地后端' }}</span>
          </button>

          <div class="relative hidden sm:block w-56 lg:w-64">
            <span class="absolute left-3 top-1/2 -translate-y-1/2 text-[#868B97] pointer-events-none">
              <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
                <circle cx="11" cy="11" r="7" />
                <path stroke-linecap="round" d="M20 20l-3.5-3.5" />
              </svg>
            </span>
            <input
              v-model="filters.keyword"
              type="text"
              placeholder="检索公司、导师、实验室、院校..."
              class="w-full h-9 rounded-[10px] bg-white/90 border border-[#E5E2DA] pl-8 pr-7 text-xs text-[#191C24] placeholder-[#A2A6B0] focus:bg-white focus:outline-none focus:border-[#3849B8] transition"
              @input="scheduleKeywordSearch"
              @keyup.enter="handleSearch"
            />
            <button
              v-if="filters.keyword"
              type="button"
              class="absolute right-2 top-1/2 -translate-y-1/2 text-[#9A9EA8] hover:text-[#191C24] cursor-pointer"
              @click="clearKeyword"
            >
              ×
            </button>
          </div>

          <button
            type="button"
            class="btn-tactile-accent inline-flex items-center gap-1.5 px-3.5 py-2 text-xs font-semibold cursor-pointer"
            @click="createVisible = true"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="2.1" viewBox="0 0 24 24">
              <path stroke-linecap="round" d="M12 5v14M5 12h14" />
            </svg>
            <span>新建面试</span>
          </button>

          <el-dropdown v-if="!staticDemoBuild && currentUser" trigger="click" @command="handleUserCommand">
            <span class="flex cursor-pointer items-center gap-1 text-sm text-slate-600">
              {{ currentUser.nickname || currentUser.username }}
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </header>

    <!-- Main Archive Workspace -->
    <main class="max-w-[1060px] w-full mx-auto px-6 py-6 space-y-5 flex-1">
      <!-- Mobile Search Input -->
      <div class="relative sm:hidden">
        <span class="absolute left-3 top-1/2 -translate-y-1/2 text-[#868B97] pointer-events-none">
          <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
            <circle cx="11" cy="11" r="7" />
            <path stroke-linecap="round" d="M20 20l-3.5-3.5" />
          </svg>
        </span>
        <input
          v-model="filters.keyword"
          type="text"
          placeholder="检索公司、导师、实验室、院校..."
          class="bench-input !pl-8 !text-xs"
          @input="scheduleKeywordSearch"
          @keyup.enter="handleSearch"
        />
      </div>

      <!-- 2-Level Filter Bar -->
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex flex-wrap items-center gap-3">
          <div class="recessed-tray !rounded-full p-1 inline-flex items-center gap-0.5 text-xs">
            <button
              v-for="tab in sceneTabs"
              :key="tab.value"
              type="button"
              class="px-3.5 py-1 rounded-full transition cursor-pointer"
              :class="
                filters.interviewType === tab.value
                  ? 'bg-white text-[#191C24] font-semibold shadow-sm'
                  : 'text-[#5E6370] hover:text-[#191C24]'
              "
              @click="setSceneFilter(tab.value)"
            >
              {{ tab.label }}
            </button>
          </div>
          <span class="text-xs text-[#868B97]">
            共 <span class="mono font-semibold text-[#343844]">{{ total }}</span> 场
          </span>
        </div>

        <!-- Context-aware secondary filters -->
        <div class="flex flex-wrap items-center gap-2 text-xs">
          <select
            v-if="filters.interviewType === 'TECH_JOB'"
            v-model="filters.recruitmentType"
            class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
            @change="handleSearch"
          >
            <option value="">招聘类型：全部</option>
            <option v-for="o in RECRUITMENT_TYPE_OPTIONS" :key="o.value" :value="o.value">
              {{ o.label }}
            </option>
          </select>

          <template v-else-if="filters.interviewType === 'GRAD_RECOMMENDATION'">
            <select
              v-model="filters.interviewSubtype"
              class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
              @change="handleSearch"
            >
              <option value="">面试形式：全部</option>
              <option v-for="o in GRAD_SUBTYPE_OPTIONS" :key="o.value" :value="o.value">
                {{ o.label }}
              </option>
            </select>
            <select
              v-model="filters.admissionStage"
              class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
              @change="handleSearch"
            >
              <option value="">阶段：全部</option>
              <option v-for="o in ADMISSION_STAGE_OPTIONS" :key="o.value" :value="o.value">
                {{ o.label }}
              </option>
            </select>
            <select
              v-model="filters.degreeType"
              class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
              @change="handleSearch"
            >
              <option value="">学位：全部</option>
              <option v-for="o in DEGREE_TYPE_OPTIONS" :key="o.value" :value="o.value">
                {{ o.label }}
              </option>
            </select>
          </template>

          <select
            v-model="filters.resultStatus"
            class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
            @change="handleSearch"
          >
            <option value="">结果：全部</option>
            <option value="PENDING">等待结果 / 待跟进</option>
            <option value="PASSED">通过 / 积极意向</option>
            <option value="FAILED">未通过</option>
          </select>

          <select
            v-model="filters.analysisStatus"
            class="bench-input !h-8 !w-auto !text-xs !py-0 !pl-2.5 !pr-7"
            @change="handleSearch"
          >
            <option value="">状态：全部</option>
            <option v-for="(meta, key) in ANALYSIS_STATUS_META" :key="key" :value="key">
              {{ meta.label }}
            </option>
          </select>

          <button
            v-if="total > 0 || manageMode"
            type="button"
            class="inline-flex items-center gap-1.5 h-8 px-3 rounded-[10px] border text-xs font-medium transition cursor-pointer"
            :class="
              manageMode
                ? 'bg-[#EEF1FC] border-[#C8D3F8] text-[#3849B8] font-semibold'
                : 'btn-tactile-ghost'
            "
            @click="toggleManageMode"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
              <rect x="4" y="5" width="4" height="4" rx="1" />
              <path stroke-linecap="round" d="M11 7h9" />
              <rect x="4" y="13" width="4" height="4" rx="1" />
              <path stroke-linecap="round" d="M11 15h9" />
            </svg>
            <span>{{ manageMode ? '退出管理' : '批量管理' }}</span>
          </button>
        </div>
      </div>

      <!-- In-place Batch Management Toolbar -->
      <div
        v-if="manageMode"
        class="pop-in recessed-well !bg-[#F8F9FD] !border-[#D4DCFA] px-4 py-2.5 flex flex-wrap items-center justify-between gap-3 text-xs"
      >
        <div class="flex items-center gap-3">
          <button
            type="button"
            class="inline-flex items-center gap-2 font-medium text-[#191C24] hover:text-[#3849B8] cursor-pointer"
            @click="toggleSelectAllPage"
          >
            <span
              class="w-4 h-4 rounded-[5px] border flex items-center justify-center transition"
              :class="
                allPageSelected
                  ? 'bg-[#3849B8] border-[#3849B8] text-white'
                  : 'bg-white border-[#CFCBC0]'
              "
            >
              <svg v-if="allPageSelected" class="w-3 h-3" fill="none" stroke="currentColor" stroke-width="2.6" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" d="M5 13l4 4L19 7" />
              </svg>
            </span>
            <span>全选本页（{{ items.length }}）</span>
          </button>
          <span class="text-[#D4DCFA]">|</span>
          <span class="text-[#5E6370]">
            已选 <span class="mono font-bold text-[#3849B8]">{{ selectedIds.length }}</span> 场
          </span>
          <button
            v-if="selectedIds.length > 0"
            type="button"
            class="text-[#868B97] hover:text-[#191C24] cursor-pointer"
            @click="clearSelection"
          >
            清空
          </button>
        </div>
        <div class="flex items-center gap-2">
          <button
            type="button"
            :disabled="selectedIds.length === 0"
            class="inline-flex items-center gap-1.5 rounded-[9px] px-3 py-1.5 text-xs font-semibold transition"
            :class="
              selectedIds.length > 0
                ? 'bg-[#BC3A3A] hover:bg-[#A63131] text-white shadow-sm cursor-pointer'
                : 'bg-[#EFECE5] text-[#A2A6B0] cursor-not-allowed'
            "
            @click="openBatchDeleteConfirm"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="1.8" viewBox="0 0 24 24">
              <path stroke-linecap="round" stroke-linejoin="round" d="M4 7h16M10 11v6M14 11v6M6 7l1 12a2 2 0 002 2h6a2 2 0 002-2l1-12M9 7V5a1 1 0 011-1h4a1 1 0 011 1v2" />
            </svg>
            <span>彻底删除{{ selectedIds.length > 0 ? ` (${selectedIds.length})` : '' }}</span>
          </button>
          <button
            type="button"
            class="btn-tactile-ghost px-3 py-1.5 text-xs font-medium cursor-pointer"
            @click="toggleManageMode"
          >
            完成
          </button>
        </div>
      </div>

      <!-- Backend Offline Friendly Banner -->
      <div
        v-if="loadError"
        class="rounded-[12px] bg-[#FCF6EC] border border-[#F0D9B5] px-4 py-3 flex flex-wrap items-center justify-between gap-2 text-xs text-[#8F530F]"
      >
        <span>{{ loadError }}</span>
        <button
          v-if="!demoActive && !staticDemoBuild"
          type="button"
          class="rounded-[8px] bg-white border border-[#E5C18A] px-3 py-1 text-xs font-semibold text-[#9A570E] hover:bg-[#FEF8EE] cursor-pointer"
          @click="toggleDemoMode"
        >
          立即切入 Demo 模式预览
        </button>
      </div>

      <!-- Loading Skeleton -->
      <div v-if="loading" class="space-y-2.5">
        <div v-for="i in 3" :key="i" class="archive-strip px-6 py-5">
          <el-skeleton :rows="1" animated />
        </div>
      </div>

      <!-- Empty State -->
      <div v-else-if="items.length === 0" class="bench-card p-16 text-center space-y-3">
        <div class="text-sm font-medium text-[#5E6370]">
          {{ hasActiveFilter ? '没有匹配的面试档案，试试放宽筛选条件' : '还没有面试档案，点击右上角「新建面试」开始第一场复盘' }}
        </div>
        <div class="flex items-center justify-center gap-2.5">
          <button
            v-if="hasActiveFilter"
            type="button"
            class="btn-tactile-ghost px-4 py-2 text-xs font-medium cursor-pointer"
            @click="resetAllFilters"
          >
            重置筛选
          </button>
          <button
            type="button"
            class="btn-tactile-accent inline-flex items-center gap-1.5 px-4 py-2 text-xs font-semibold cursor-pointer"
            @click="createVisible = true"
          >
            <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" stroke-width="2.1" viewBox="0 0 24 24">
              <path stroke-linecap="round" d="M12 5v14M5 12h14" />
            </svg>
            <span>新建一场面试</span>
          </button>
        </div>
      </div>

      <!-- Single-Column Independent Horizontal Strips -->
      <template v-else>
        <div class="space-y-2.5">
          <article
            v-for="item in items"
            :key="item.id"
            :style="{ '--strip-accent': displayInfo(item).stripAccent }"
            class="archive-strip group px-5 py-3.5 pl-6 cursor-pointer"
            :class="{
              '!border-[#3849B8]/55 !bg-[#F7F9FE]': manageMode && selectedIds.includes(item.id),
              'z-20': openMenuId === item.id,
            }"
            @click="manageMode ? toggleSelectRecord(item.id) : goDetail(item.id)"
          >
            <div class="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
              <!-- Left Primary Block -->
              <div class="min-w-0 flex-1 flex items-center gap-3.5">
                <div
                  v-if="manageMode"
                  class="shrink-0"
                  @click.stop="toggleSelectRecord(item.id)"
                >
                  <span
                    class="w-[18px] h-[18px] rounded-[5px] border flex items-center justify-center transition"
                    :class="
                      selectedIds.includes(item.id)
                        ? 'bg-[#3849B8] border-[#3849B8] text-white'
                        : 'bg-white border-[#CFCBC0] group-hover:border-[#3849B8]'
                    "
                  >
                    <svg
                      v-if="selectedIds.includes(item.id)"
                      class="w-3 h-3"
                      fill="none"
                      stroke="currentColor"
                      stroke-width="2.6"
                      viewBox="0 0 24 24"
                    >
                      <path stroke-linecap="round" stroke-linejoin="round" d="M5 13l4 4L19 7" />
                    </svg>
                  </span>
                </div>

                <div class="min-w-0 flex-1 space-y-1.5">
                  <!-- Row 1 -->
                  <div class="flex flex-wrap items-center gap-2">
                    <span
                      class="shrink-0 rounded-[6px] border px-1.5 py-0.5 text-[11px] font-semibold leading-none"
                      :style="displayInfo(item).badgeStyle"
                    >
                      {{ displayInfo(item).sceneBadgeLabel }}
                    </span>
                    <h2
                      class="m-0 text-[15.5px] font-bold tracking-[-0.015em] text-[#191C24] transition truncate"
                      :class="{ 'group-hover:text-[#3849B8]': !manageMode }"
                    >
                      {{ displayInfo(item).mainTitle }}
                    </h2>
                    <span
                      v-if="displayInfo(item).subTitle"
                      class="text-[13px] font-medium text-[#525663] truncate"
                    >
                      {{ displayInfo(item).subTitle }}
                    </span>
                    <span
                      v-for="pill in displayInfo(item).primaryPills"
                      :key="pill"
                      class="rounded-[6px] bg-[#F3F1EB] border border-[#E6E3DA] px-1.5 py-0.5 text-[11px] font-medium text-[#4F5461]"
                    >
                      {{ pill }}
                    </span>
                  </div>

                  <!-- Row 2 -->
                  <div class="flex flex-wrap items-center gap-x-3.5 gap-y-1 text-[12px] text-[#7D828F]">
                    <span class="mono">{{ formatDateTime(item.interviewTime) }}</span>
                    <span class="inline-flex items-center gap-1.5 mono" title="音频时长">
                      <span class="wave-bars">
                        <span></span><span></span><span></span><span></span>
                      </span>
                      {{ item.audioDurationMs ? formatMs(item.audioDurationMs) : '--:--' }}
                    </span>
                    <span class="mono">{{ item.qaCount }} 题问答</span>
                    <span
                      v-for="m in displayInfo(item).extraMeta"
                      :key="m"
                      class="text-[#6E7380]"
                    >
                      · {{ m }}
                    </span>
                  </div>
                </div>
              </div>

              <!-- Right Status & Action Rail -->
              <div class="shrink-0 flex items-center gap-2.5 sm:pl-4" @click.stop>
                <span
                  class="inline-flex items-center gap-1.5 text-xs font-medium"
                  :style="{ color: ANALYSIS_STATUS_META[item.analysisStatus].fg }"
                >
                  <span
                    class="w-1.5 h-1.5 rounded-full"
                    :class="{ 'animate-pulse': ANALYSIS_STATUS_META[item.analysisStatus].pulse }"
                    :style="{ background: ANALYSIS_STATUS_META[item.analysisStatus].dot }"
                  ></span>
                  {{ ANALYSIS_STATUS_META[item.analysisStatus].label }}
                </span>

                <span
                  class="rounded-full border px-2.5 py-0.5 text-[11px] font-medium"
                  :style="resultPillStyle(item.resultStatus)"
                >
                  {{ getResultStatusLabel(item.resultStatus, item.interviewType, item.gradProfile?.interviewSubtype) }}
                </span>

                <template v-if="!manageMode">
                  <button
                    type="button"
                    class="pl-1 text-xs font-semibold text-[#5E6370] group-hover:text-[#3849B8] transition cursor-pointer"
                    @click="goDetail(item.id)"
                  >
                    复盘 →
                  </button>

                  <div class="relative">
                    <button
                      type="button"
                      title="更多操作"
                      class="w-7 h-7 rounded-[8px] flex items-center justify-center text-[#868B97] hover:text-[#191C24] hover:bg-[#F1EFE9] transition cursor-pointer"
                      :class="{ 'bg-[#F1EFE9] text-[#191C24]': openMenuId === item.id }"
                      @click.stop="toggleRowMenu(item.id)"
                    >
                      <svg class="w-4 h-4" fill="currentColor" viewBox="0 0 24 24">
                        <circle cx="6" cy="12" r="1.6" />
                        <circle cx="12" cy="12" r="1.6" />
                        <circle cx="18" cy="12" r="1.6" />
                      </svg>
                    </button>

                    <div
                      v-if="openMenuId === item.id"
                      class="pop-in absolute right-0 top-8 z-30 w-36 rounded-[12px] bg-white border border-[#E5E2DA] shadow-xl py-1 text-xs"
                    >
                      <button
                        type="button"
                        class="w-full px-3 py-2 text-left text-[#343844] hover:bg-[#FAF9F6] hover:text-[#3849B8] transition cursor-pointer"
                        @click="goDetailMeta(item.id)"
                      >
                        编辑场次信息
                      </button>
                      <button
                        type="button"
                        class="w-full px-3 py-2 text-left text-[#343844] hover:bg-[#FAF9F6] hover:text-[#3849B8] transition cursor-pointer"
                        @click="handleExportOne(item)"
                      >
                        导出 Markdown
                      </button>
                      <div class="my-1 border-t border-[#EFECE4]"></div>
                      <button
                        type="button"
                        class="w-full px-3 py-2 text-left text-[#BC3A3A] hover:bg-[#FDF4F3] font-medium transition cursor-pointer"
                        @click="openSingleDeleteConfirm(item)"
                      >
                        彻底删除…
                      </button>
                    </div>
                  </div>
                </template>
              </div>
            </div>

            <!-- Inline Failure Banner -->
            <div
              v-if="isFailedStatus(item.analysisStatus) && item.lastErrorMessage"
              class="mt-2.5 rounded-[10px] bg-[#FDF4F3] border border-[#F0CFCB] px-3 py-2 flex flex-wrap items-center justify-between gap-2 text-xs text-[#9E2E2E]"
              @click.stop
            >
              <span class="min-w-0 flex-1 leading-snug">{{ item.lastErrorMessage }}</span>
              <div class="flex items-center gap-2 shrink-0">
                <button
                  type="button"
                  :disabled="retryingId === item.id"
                  class="rounded-[7px] bg-[#BC3A3A] hover:bg-[#A63131] text-white px-2.5 py-1 text-[11px] font-medium cursor-pointer disabled:opacity-60"
                  @click="handleRetry(item)"
                >
                  {{ retryingId === item.id ? '重试中...' : '断点重试' }}
                </button>
                <button
                  type="button"
                  class="rounded-[7px] bg-white border border-[#E6C1BC] px-2.5 py-1 text-[11px] text-[#9E2E2E] hover:bg-[#FFF9F8] cursor-pointer"
                  @click="goDetail(item.id)"
                >
                  进入查看
                </button>
              </div>
            </div>
          </article>
        </div>

        <!-- Warm Paper Tactile Pagination Bar -->
        <div class="pt-3 pb-4 flex flex-wrap items-center justify-between gap-3 text-xs text-[#6E7380]">
          <div class="flex items-center gap-3">
            <span>
              第 <span class="mono font-semibold text-[#191C24]">{{ rangeStart }}–{{ rangeEnd }}</span> 条，共
              <span class="mono font-semibold text-[#191C24]">{{ total }}</span> 场
            </span>
            <select
              v-model.number="pageSize"
              class="bench-input !h-7 !w-auto !text-[11.5px] !py-0 !pl-2.5 !pr-7"
              title="每页显示条数"
              @change="handlePageSizeChange"
            >
              <option :value="5">每页 5 场</option>
              <option :value="10">每页 10 场</option>
              <option :value="20">每页 20 场</option>
            </select>
          </div>

          <div
            v-if="totalPages > 1"
            class="recessed-tray !rounded-full p-1 inline-flex items-center gap-1"
          >
            <button
              type="button"
              :disabled="currentPage <= 1"
              class="px-2.5 py-1 rounded-full text-xs font-medium transition"
              :class="
                currentPage <= 1
                  ? 'text-[#B0B4BE] cursor-not-allowed'
                  : 'text-[#343844] hover:bg-white cursor-pointer'
              "
              @click="goToPage(currentPage - 1)"
            >
              ‹ 上一页
            </button>
            <button
              v-for="p in visiblePages"
              :key="p"
              type="button"
              class="min-w-[28px] h-7 px-2 rounded-full mono text-xs transition cursor-pointer"
              :class="
                p === currentPage
                  ? 'bg-[#3849B8] text-white font-semibold shadow-sm'
                  : 'text-[#5E6370] hover:bg-white hover:text-[#191C24]'
              "
              @click="goToPage(p)"
            >
              {{ p }}
            </button>
            <button
              type="button"
              :disabled="currentPage >= totalPages"
              class="px-2.5 py-1 rounded-full text-xs font-medium transition"
              :class="
                currentPage >= totalPages
                  ? 'text-[#B0B4BE] cursor-not-allowed'
                  : 'text-[#343844] hover:bg-white cursor-pointer'
              "
              @click="goToPage(currentPage + 1)"
            >
              下一页 ›
            </button>
          </div>
          <span v-else class="text-[11.5px] text-[#9A9EA8]">已显示全部档案</span>
        </div>
      </template>
    </main>

    <CreateInterviewDialog v-model:visible="createVisible" @created="handleCreated" />

    <ConfirmModal
      v-model:visible="deleteModalVisible"
      :title="deleteModalTitle"
      subtitle="此操作不可撤销，请确认目标档案"
      :items="deletePreviewLabels"
      :extra-count="deleteExtraCount"
      notice="确认后将阻断在途解析任务，并永久清理对应的逐字稿、结构化问答、个人复盘笔记及私有 OSS 录音文件。"
      tone="danger"
      :confirm-text="deleteConfirmButtonText"
      loading-text="正在彻底删除..."
      :loading="deleting"
      @confirm="executeDelete"
    />

    <ConfirmModal
      v-model:visible="retryOverwriteModalVisible"
      title="需要确认覆盖人工问答"
      subtitle="该场次存在已人工编辑或补充的复盘记录"
      :items="retryOverwriteTarget ? [getRecordDisplayInfo(retryOverwriteTarget).compactLabel] : []"
      notice="重新提取结构化问答将覆盖现有问答列表与笔记。建议先前往详情页核对或导出 Markdown 备份，再确认覆盖。"
      tone="warning"
      confirm-text="前往详情确认"
      @confirm="confirmNavigateToDetailOverwrite"
      @cancel="retryOverwriteTarget = null"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index'
import { ApiError } from '@/api/http'
import { interviewApi, isDemoMode, isStaticDemoBuild, setDemoMode } from '@/api/interviews'
import { authApi } from '@/api/auth'
import { clearAuth, getStoredUser } from '@/utils/authToken'
import ConfirmModal from '@/components/ConfirmModal.vue'
import CreateInterviewDialog from '@/components/CreateInterviewDialog.vue'
import {
  ERROR_CODES,
  type AdmissionStage,
  type AnalysisStatus,
  type DegreeType,
  type GradInterviewSubtype,
  type InterviewSummary,
  type InterviewType,
  type RecruitmentType,
  type ResultStatus,
} from '@/types/interview'
import {
  ADMISSION_STAGE_OPTIONS,
  ANALYSIS_STATUS_META,
  DEGREE_TYPE_OPTIONS,
  formatDateTime,
  formatMs,
  getRecordDisplayInfo,
  getResultStatusLabel,
  GRAD_SUBTYPE_OPTIONS,
  isFailedStatus,
  isRunningStatus,
  RECRUITMENT_TYPE_OPTIONS,
} from '@/utils/format'

const router = useRouter()

const staticDemoBuild = isStaticDemoBuild()
const demoActive = ref(isDemoMode())
const currentUser = ref(getStoredUser())

function handleUserCommand(command: string) {
  if (command === 'logout') {
    authApi.logout()
    clearAuth()
    router.replace('/login')
  }
}
const loading = ref(false)
const loadError = ref<string | null>(null)
const items = ref<InterviewSummary[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(10)
const createVisible = ref(false)
const retryingId = ref<number | null>(null)

const manageMode = ref(false)
const selectedIds = ref<number[]>([])
const selectedLabelMap = reactive<Record<number, string>>({})
const openMenuId = ref<number | null>(null)

const deleteModalVisible = ref(false)
const deleteTargetIds = ref<number[]>([])
const deleting = ref(false)

const retryOverwriteModalVisible = ref(false)
const retryOverwriteTarget = ref<InterviewSummary | null>(null)

const sceneTabs: Array<{ value: InterviewType | ''; label: string }> = [
  { value: '', label: '全部' },
  { value: 'TECH_JOB', label: '求职面试' },
  { value: 'GRAD_RECOMMENDATION', label: '推免面试' },
]

const filters = reactive({
  keyword: '',
  interviewType: '' as InterviewType | '',
  recruitmentType: '' as RecruitmentType | '',
  interviewSubtype: '' as GradInterviewSubtype | '',
  admissionStage: '' as AdmissionStage | '',
  degreeType: '' as DegreeType | '',
  resultStatus: '' as ResultStatus | '',
  analysisStatus: '' as AnalysisStatus | '',
})

const hasActiveFilter = computed(
  () =>
    Boolean(
      filters.keyword.trim() ||
        filters.interviewType ||
        filters.recruitmentType ||
        filters.interviewSubtype ||
        filters.admissionStage ||
        filters.degreeType ||
        filters.resultStatus ||
        filters.analysisStatus
    )
)

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))
const rangeStart = computed(() => (total.value === 0 ? 0 : (currentPage.value - 1) * pageSize.value + 1))
const rangeEnd = computed(() => Math.min((currentPage.value - 1) * pageSize.value + items.value.length, total.value))

const visiblePages = computed(() => {
  const tp = totalPages.value
  const cp = currentPage.value
  if (tp <= 7) return Array.from({ length: tp }, (_, i) => i + 1)
  const start = Math.max(1, Math.min(cp - 2, tp - 4))
  const end = Math.min(tp, start + 4)
  return Array.from({ length: end - start + 1 }, (_, i) => start + i)
})

const allPageSelected = computed(
  () => items.value.length > 0 && items.value.every((i) => selectedIds.value.includes(i.id))
)

const deleteModalTitle = computed(() =>
  deleteTargetIds.value.length > 1
    ? `批量彻底删除 ${deleteTargetIds.value.length} 场档案？`
    : '彻底删除此面试档案？'
)

const deleteConfirmButtonText = computed(() =>
  deleteTargetIds.value.length > 1
    ? `确认彻底删除 (${deleteTargetIds.value.length})`
    : '确认彻底删除'
)

const deletePreviewLabels = computed(() =>
  deleteTargetIds.value.slice(0, 3).map((id) => {
    const found = items.value.find((i) => i.id === id)
    if (found) return getRecordDisplayInfo(found).compactLabel
    return selectedLabelMap[id] || `档案 #${id}`
  })
)

const deleteExtraCount = computed(() => Math.max(0, deleteTargetIds.value.length - 3))

let pollTimer: ReturnType<typeof setInterval> | null = null
let keywordTimer: ReturnType<typeof setTimeout> | null = null

function displayInfo(item: InterviewSummary) {
  return getRecordDisplayInfo(item)
}

function resultPillStyle(status: ResultStatus) {
  if (status === 'PASSED') {
    return {
      background: 'rgba(31,122,92,0.09)',
      color: '#1F7A5C',
      borderColor: 'rgba(31,122,92,0.22)',
    }
  }
  if (status === 'FAILED') {
    return {
      background: 'rgba(188,58,58,0.08)',
      color: '#BC3A3A',
      borderColor: 'rgba(188,58,58,0.22)',
    }
  }
  return {
    background: '#F4F2EC',
    color: '#5E6370',
    borderColor: '#E5E2DA',
  }
}

async function fetchList(silent = false) {
  if (!silent) loading.value = true
  loadError.value = null
  try {
    const res = await interviewApi.listInterviews({
      keyword: filters.keyword.trim() || undefined,
      interviewType: filters.interviewType || undefined,
      recruitmentType: filters.interviewType === 'TECH_JOB' ? filters.recruitmentType || undefined : undefined,
      interviewSubtype:
        filters.interviewType === 'GRAD_RECOMMENDATION' ? filters.interviewSubtype || undefined : undefined,
      admissionStage:
        filters.interviewType === 'GRAD_RECOMMENDATION' ? filters.admissionStage || undefined : undefined,
      degreeType:
        filters.interviewType === 'GRAD_RECOMMENDATION' ? filters.degreeType || undefined : undefined,
      resultStatus: filters.resultStatus || undefined,
      analysisStatus: filters.analysisStatus || undefined,
      page: currentPage.value,
      size: pageSize.value,
    })

    // If current page is beyond the valid last page (e.g. after deleting last item on last page), clamp back
    const maxPage = Math.max(1, Math.ceil(res.total / pageSize.value))
    if (currentPage.value > maxPage) {
      currentPage.value = maxPage
      await fetchList(silent)
      return
    }

    items.value = res.items
    total.value = res.total
    for (const item of res.items) {
      selectedLabelMap[item.id] = getRecordDisplayInfo(item).compactLabel
    }
    syncPolling()
  } catch (err) {
    loadError.value =
      err instanceof Error
        ? `无法连接后端服务（${err.message}）。请确认后端服务已正常启动，或切换 Demo 模式体验。`
        : '加载面试列表失败'
  } finally {
    if (!silent) loading.value = false
  }
}

function syncPolling() {
  const hasRunning = items.value.some((i) => isRunningStatus(i.analysisStatus))
  if (hasRunning && !pollTimer) {
    pollTimer = setInterval(() => fetchList(true), 2500)
  } else if (!hasRunning && pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function setSceneFilter(val: InterviewType | '') {
  filters.interviewType = val
  filters.recruitmentType = ''
  filters.interviewSubtype = ''
  filters.admissionStage = ''
  filters.degreeType = ''
  currentPage.value = 1
  openMenuId.value = null
  fetchList()
}

function handleSearch() {
  if (keywordTimer) {
    clearTimeout(keywordTimer)
    keywordTimer = null
  }
  currentPage.value = 1
  openMenuId.value = null
  fetchList()
}

function scheduleKeywordSearch() {
  if (keywordTimer) clearTimeout(keywordTimer)
  keywordTimer = setTimeout(() => {
    currentPage.value = 1
    fetchList()
  }, 240)
}

function clearKeyword() {
  filters.keyword = ''
  handleSearch()
}

function resetAllFilters() {
  filters.keyword = ''
  filters.interviewType = ''
  filters.recruitmentType = ''
  filters.interviewSubtype = ''
  filters.admissionStage = ''
  filters.degreeType = ''
  filters.resultStatus = ''
  filters.analysisStatus = ''
  currentPage.value = 1
  fetchList()
}

function goToPage(page: number) {
  if (page < 1 || page > totalPages.value || page === currentPage.value) return
  currentPage.value = page
  openMenuId.value = null
  fetchList()
}

function handlePageSizeChange() {
  currentPage.value = 1
  openMenuId.value = null
  fetchList()
}

function toggleDemoMode() {
  if (staticDemoBuild) return
  demoActive.value = !demoActive.value
  setDemoMode(demoActive.value)
  ElMessage.info(demoActive.value ? '已切换到 Demo 模拟数据模式' : '已切换到真实后端模式')
  manageMode.value = false
  selectedIds.value = []
  currentPage.value = 1
  fetchList()
}

function goDetail(id: number) {
  openMenuId.value = null
  router.push({ name: 'interview-detail', params: { id } })
}

function goDetailMeta(id: number) {
  openMenuId.value = null
  router.push({ name: 'interview-detail', params: { id }, query: { tab: 'meta' } })
}

function handleCreated(interviewId: number) {
  goDetail(interviewId)
}

function toggleRowMenu(id: number) {
  openMenuId.value = openMenuId.value === id ? null : id
}

function toggleManageMode() {
  manageMode.value = !manageMode.value
  selectedIds.value = []
  openMenuId.value = null
}

function toggleSelectRecord(id: number) {
  if (selectedIds.value.includes(id)) {
    selectedIds.value = selectedIds.value.filter((x) => x !== id)
  } else {
    selectedIds.value = [...selectedIds.value, id]
  }
}

function toggleSelectAllPage() {
  const pageIds = items.value.map((i) => i.id)
  if (allPageSelected.value) {
    selectedIds.value = selectedIds.value.filter((id) => !pageIds.includes(id))
  } else {
    selectedIds.value = Array.from(new Set([...selectedIds.value, ...pageIds]))
  }
}

function clearSelection() {
  selectedIds.value = []
}

async function handleExportOne(item: InterviewSummary) {
  openMenuId.value = null
  try {
    const info = getRecordDisplayInfo(item)
    await interviewApi.exportMarkdown(item.id, info.exportFilename)
    ElMessage.success(`已导出「${info.compactLabel}」Markdown`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '导出失败')
  }
}

async function handleRetry(item: InterviewSummary) {
  retryingId.value = item.id
  try {
    await interviewApi.retryJob(item.id)
    ElMessage.success('已发起断点重试')
    await fetchList(true)
  } catch (err) {
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFIRM_OVERWRITE_REQUIRED) {
      retryOverwriteTarget.value = item
      retryOverwriteModalVisible.value = true
      return
    }
    if (err instanceof ApiError && err.code === ERROR_CODES.CONFLICT_STATE) {
      await fetchList(true)
    }
    ElMessage.error(err instanceof Error ? err.message : '重试失败')
  } finally {
    retryingId.value = null
  }
}

function confirmNavigateToDetailOverwrite() {
  const target = retryOverwriteTarget.value
  retryOverwriteModalVisible.value = false
  retryOverwriteTarget.value = null
  if (!target) return
  router.push({
    name: 'interview-detail',
    params: { id: target.id },
    query: { confirmOverwriteQa: '1' },
  })
}

function openSingleDeleteConfirm(item: InterviewSummary) {
  openMenuId.value = null
  selectedLabelMap[item.id] = getRecordDisplayInfo(item).compactLabel
  deleteTargetIds.value = [item.id]
  deleteModalVisible.value = true
}

function openBatchDeleteConfirm() {
  if (selectedIds.value.length === 0) return
  deleteTargetIds.value = [...selectedIds.value]
  deleteModalVisible.value = true
}

async function executeDelete() {
  if (deleteTargetIds.value.length === 0 || deleting.value) return
  deleting.value = true
  const targets = [...deleteTargetIds.value]
  let succeeded = 0
  let failed = 0
  const deletedSet = new Set<number>()

  try {
    // Serially reuse single DELETE /api/v1/interviews/{id}
    for (const id of targets) {
      try {
        await interviewApi.deleteInterview(id)
        succeeded++
        deletedSet.add(id)
      } catch {
        failed++
      }
    }

    selectedIds.value = selectedIds.value.filter((id) => !deletedSet.has(id))
    deleteModalVisible.value = false
    deleteTargetIds.value = []

    if (failed === 0) {
      ElMessage.success(succeeded > 1 ? `已彻底删除 ${succeeded} 场面试档案` : '已彻底删除面试档案')
    } else if (succeeded > 0) {
      ElMessage.warning(`已删除 ${succeeded} 场，${failed} 场删除失败，请刷新确认`)
    } else {
      ElMessage.error('删除失败，请检查后端服务状态')
    }

    await fetchList()
    if (manageMode.value && total.value === 0) {
      manageMode.value = false
    }
  } finally {
    deleting.value = false
  }
}

function handleGlobalClick() {
  if (openMenuId.value !== null) {
    openMenuId.value = null
  }
}

function handleGlobalKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (openMenuId.value !== null) {
      openMenuId.value = null
      return
    }
    if (manageMode.value && !deleteModalVisible.value && !createVisible.value) {
      manageMode.value = false
      selectedIds.value = []
    }
  }
}

onMounted(() => {
  fetchList()
  window.addEventListener('click', handleGlobalClick)
  window.addEventListener('keydown', handleGlobalKeydown)
})

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer)
  if (keywordTimer) clearTimeout(keywordTimer)
  window.removeEventListener('click', handleGlobalClick)
  window.removeEventListener('keydown', handleGlobalKeydown)
})
</script>
