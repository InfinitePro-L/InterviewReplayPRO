<template>
  <div class="flex min-h-screen items-center justify-center bg-slate-50 px-4">
    <div class="w-full max-w-md rounded-2xl border border-slate-200/80 bg-white p-8 shadow-sm">
      <div class="mb-6 flex items-center gap-3">
        <div class="flex h-10 w-10 items-center justify-center rounded-xl bg-indigo-600 text-lg font-bold text-white">
          IR
        </div>
        <div>
          <h1 class="m-0 text-lg font-semibold text-slate-900">InterviewReplay</h1>
          <p class="m-0 text-xs text-slate-500">面试录音结构化复盘 · 登录后使用</p>
        </div>
      </div>

      <div class="mb-5 flex gap-2 rounded-lg bg-slate-100 p-1">
        <button
          type="button"
          class="flex-1 rounded-md px-3 py-1.5 text-sm font-medium transition"
          :class="mode === 'login' ? 'bg-white text-indigo-600 shadow-sm' : 'text-slate-500'"
          @click="mode = 'login'"
        >
          登录
        </button>
        <button
          type="button"
          class="flex-1 rounded-md px-3 py-1.5 text-sm font-medium transition"
          :class="mode === 'register' ? 'bg-white text-indigo-600 shadow-sm' : 'text-slate-500'"
          @click="mode = 'register'"
        >
          注册
        </button>
      </div>

      <form class="space-y-4" @submit.prevent="handleSubmit">
        <div>
          <label class="mb-1 block text-sm text-slate-600">用户名</label>
          <input
            v-model.trim="username"
            autocomplete="username"
            class="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-indigo-500"
            placeholder="demo"
            required
          />
        </div>
        <div v-if="mode === 'register'">
          <label class="mb-1 block text-sm text-slate-600">昵称（可选）</label>
          <input
            v-model.trim="nickname"
            class="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-indigo-500"
            placeholder="面试复盘者"
          />
        </div>
        <div>
          <label class="mb-1 block text-sm text-slate-600">密码</label>
          <input
            v-model="password"
            type="password"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
            class="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm outline-none focus:border-indigo-500"
            placeholder="至少 6 位"
            minlength="6"
            required
          />
        </div>

        <p v-if="error" class="m-0 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-600">{{ error }}</p>

        <button
          type="submit"
          :disabled="submitting"
          class="w-full rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white transition hover:bg-indigo-700 disabled:opacity-60"
        >
          {{ submitting ? '处理中...' : mode === 'login' ? '登录' : '注册并登录' }}
        </button>
      </form>

      <p class="mt-5 text-center text-xs text-slate-400">
        本地演示账号：demo / demo1234（首次启动自动创建）
      </p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { authApi } from '@/api/auth'

const router = useRouter()
const mode = ref<'login' | 'register'>('login')
const username = ref('')
const password = ref('')
const nickname = ref('')
const error = ref('')
const submitting = ref(false)

async function handleSubmit() {
  if (submitting.value) return
  error.value = ''
  submitting.value = true
  try {
    if (mode.value === 'login') {
      await authApi.login(username.value, password.value)
    } else {
      await authApi.register(username.value, password.value, nickname.value || undefined)
    }
    await router.replace('/')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '登录失败'
  } finally {
    submitting.value = false
  }
}
</script>
