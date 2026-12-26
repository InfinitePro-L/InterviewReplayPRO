import { createApp } from 'vue'
import { ElSkeleton } from 'element-plus/es/components/skeleton/index'
import { ElTag } from 'element-plus/es/components/tag/index'
import 'element-plus/es/components/base/style/css'
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/skeleton/style/css'
import 'element-plus/es/components/skeleton-item/style/css'
import 'element-plus/es/components/tag/style/css'
import '@/styles/main.css'
import App from './App.vue'
import router from './router'

const app = createApp(App)
app.use(router)
app.component('ElSkeleton', ElSkeleton)
app.component('ElTag', ElTag)
app.mount('#app')
