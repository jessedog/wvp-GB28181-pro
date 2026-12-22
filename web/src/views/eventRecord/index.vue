<template>
  <div class="app-container event-record">
    <el-form :inline="true" size="small" @submit.native.prevent="refresh(true)">
      <el-form-item label="通道 ID">
        <el-input v-model.trim="channel" placeholder="数据库编号" clearable style="width: 132px" />
      </el-form-item>
      <el-form-item label="事件 ID">
        <el-input v-model.trim="event" placeholder="精确匹配" clearable />
      </el-form-item>
      <el-form-item>
        <el-button native-type="submit" icon="el-icon-search">查询</el-button>
        <el-button type="primary" icon="el-icon-video-camera" :loading="loadingDefaults" @click="openCapture">截取实时流</el-button>
      </el-form-item>
    </el-form>
    <el-alert v-if="error" type="error" :title="error" :closable="false" />
    <el-table v-loading="loading" :data="rows" row-key="recordId" empty-text="当前账号暂无匹配的事件录像">
      <el-table-column label="事件时间" width="178">
        <template slot-scope="{ row }">{{ new Date(row.eventTimeMs).toLocaleString() }}</template>
      </el-table-column>
      <el-table-column prop="channelId" label="通道 ID" width="90" />
      <el-table-column prop="eventId" label="事件 ID" min-width="180" show-overflow-tooltip />
      <el-table-column prop="eventType" label="事件类型" width="128" show-overflow-tooltip />
      <el-table-column label="前录 / 后录" width="118">
        <template slot-scope="{ row }">{{ row.preSeconds }} / {{ row.postSeconds }} 秒</template>
      </el-table-column>
      <el-table-column label="实际时长" width="110">
        <template slot-scope="{ row }">{{ row.durationMs ? (row.durationMs / 1000).toFixed(2) + ' 秒' : '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" min-width="142">
        <template slot-scope="{ row }">
          <el-tag :type="colors[row.status] || 'info'" size="small" :title="row.reason || ''">{{ labels[row.status] || row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template slot-scope="{ row }">
          <el-button type="text" :disabled="!row.playUrl" @click="play(row)">播放</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div class="pages">
      <el-button size="small" :disabled="page === 1 || loading" @click="change(-1)">上一页</el-button>
      第 {{ page }} 页
      <el-button size="small" :disabled="!more || loading" @click="change(1)">下一页</el-button>
    </div>
    <el-dialog title="截取实时流" :visible.sync="capture" width="440px" append-to-body>
      <p>请先保持该通道的实时流在线。缓存不足时，片段可能短于设定时长。</p>
      <el-form label-width="110px">
        <el-form-item label="通道 ID"><el-input-number v-model="target" :min="1" :max="2147483647" :precision="0" /></el-form-item>
        <el-form-item label="前录（秒）"><el-input-number v-model="pre" :min="0" :max="120" :precision="0" /></el-form-item>
        <el-form-item label="后录（秒）"><el-input-number v-model="post" :min="1" :max="120" :precision="0" /></el-form-item>
      </el-form>
      <div slot="footer">
        <el-button @click="capture = false">取消</el-button>
        <el-button type="primary" :loading="submitting" :disabled="!target || !post || pre == null" @click="submit">以现在为事件时间</el-button>
      </div>
    </el-dialog>
    <el-dialog title="事件录像" :visible.sync="preview" width="65%" append-to-body @close="release">
      <div v-loading="!src" class="video"><video v-if="src" :src="src" controls autoplay muted playsinline /></div>
    </el-dialog>
  </div>
</template>

<script>
import { createEventRecord, getRecordDefaults, loadEventRecord, queryEventRecords } from '@/api/eventRecord'

const size = 20
export default {
  name: 'EventRecord',
  data() {
    return {
      channel: '', event: '', page: 1, more: false, rows: [], loading: false, error: '',
      filter: {}, timer: null, generation: 0, capture: false, target: undefined,
      pre: undefined, post: undefined, loadingDefaults: false, submitting: false, preview: false, src: '', playerId: 0,
      labels: { SUBMITTING: '提交中', RECORDING: '录制中', VERIFYING: '核验中', COMPLETED: '已完成', PARTIAL: '时长不足', FAILED: '失败' },
      colors: { PARTIAL: 'warning', COMPLETED: 'success', FAILED: 'danger' }
    }
  },
  mounted() { this.refresh(true) },
  beforeDestroy() {
    this.generation++
    clearTimeout(this.timer)
    this.release()
  },
  methods: {
    change(delta) {
      this.page += delta
      this.refresh()
    },
    async refresh(reset = false, silent = false) {
      if (reset) {
        if (this.channel && !/^[1-9]\d*$/.test(this.channel)) return this.$message.warning('请输入通道数据库编号')
        this.page = 1
        this.filter = { channelId: this.channel || undefined, eventId: this.event || undefined }
      }
      // 切换页码或筛选条件后，忽略上一轮轮询的迟到响应。
      const id = ++this.generation
      clearTimeout(this.timer)
      this.loading = !silent
      try {
        const result = await queryEventRecords({ ...this.filter, page: this.page, count: size })
        if (id !== this.generation) return
        if (!result || !Array.isArray(result.data)) throw new Error()
        this.error = ''
        this.rows = result.data
        this.more = this.rows.length === size
        if (this.rows.some(row => ['SUBMITTING', 'RECORDING', 'VERIFYING'].includes(row.status))) {
          this.timer = setTimeout(() => this.refresh(false, true), 3000)
        }
      } catch (e) {
        if (id === this.generation) this.error = typeof e === 'string' ? e : '无法获取事件录像，请检查扩展开关和用户权限'
      } finally {
        if (id === this.generation) this.loading = false
      }
    },
    async openCapture() {
      this.loadingDefaults = true
      try {
        const result = await getRecordDefaults()
        if (!result || !result.data) throw new Error()
        this.pre = result.data.preSeconds
        this.post = result.data.postSeconds
        this.target = Number(this.channel) || undefined
        this.capture = true
      } catch (e) {
        this.$message.error(typeof e === 'string' ? e : '无法读取事件录像默认时长')
      } finally {
        this.loadingDefaults = false
      }
    },
    async submit() {
      if (this.submitting) return
      this.submitting = true
      try {
        const eventId = 'manual-' + Date.now() + '-' + crypto.getRandomValues(new Uint32Array(1))[0]
        const result = await createEventRecord({
          channelId: this.target, eventId, eventType: 'MANUAL', eventTime: new Date().toISOString(),
          preSeconds: this.pre, postSeconds: this.post
        })
        if (!result || !result.data) throw new Error()
        this.capture = false
        this.channel = String(this.target)
        this.event = ''
        this.refresh(true)
      } catch (e) {
        this.$message.error(typeof e === 'string' ? e : '提交结果未知，请先查询列表')
      } finally {
        this.submitting = false
      }
    },
    async play(row) {
      this.release()
      const id = this.playerId
      this.preview = true
      try {
        const file = await loadEventRecord(row.recordId)
        if (id !== this.playerId) return
        if (!file || !file.type.startsWith('video/mp4')) throw new Error()
        this.src = URL.createObjectURL(file)
      } catch (e) {
        if (id === this.playerId) {
          this.preview = false
          this.$message.error('片段读取失败，请检查原媒体节点和文件状态')
        }
      }
    },
    // 关闭弹窗或切换片段后，废弃在途下载并释放浏览器持有的 Blob。
    release() {
      this.playerId++
      if (this.src) URL.revokeObjectURL(this.src)
      this.src = ''
    }
  }
}
</script>

<style scoped>
.event-record { padding: 20px; }
.pages { display: flex; align-items: center; justify-content: flex-end; gap: 12px; margin-top: 16px; font-size: 13px; }
.video { min-height: 180px; }
video { display: block; width: 100%; max-height: 66vh; background: black; }
</style>
