import request from '@/utils/request'

const base = '/api/event/record'

// 只读取手动截取所需的时长，不向页面下发用户白名单或媒体节点配置。
export function getRecordDefaults() {
  return request({
    url: base + '/defaults',
    method: 'get'
  })
}

export function queryEventRecords(params) {
  return request({
    url: base,
    method: 'get',
    params
  })
}

export function createEventRecord(data) {
  return request({
    url: base,
    method: 'post',
    data
  })
}

// 走 WVP 登录鉴权获取短片，避免在 video 地址中拼接凭据。
export function loadEventRecord(recordId) {
  return request({
    url: base + '/' + recordId + '/play',
    method: 'get',
    responseType: 'blob',
    timeout: 60000
  })
}
