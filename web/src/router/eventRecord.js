import Layout from '@/layout'

export default process.env.VUE_APP_EVENT_RECORD === 'true' ? [{
  path: '/eventRecord',
  component: Layout,
  children: [{
    path: '',
    name: 'EventRecord',
    component: () => import('@/views/eventRecord/index'),
    meta: { title: '事件录像', icon: 'el-icon-video-camera' }
  }]
}] : []
