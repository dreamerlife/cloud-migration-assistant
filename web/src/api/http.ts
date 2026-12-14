import axios from 'axios'
import { ElMessage } from 'element-plus'

export const http = axios.create({ baseURL: '/api/v1', timeout: 20000 })

http.interceptors.response.use(
  (res) => res.data?.data ?? res.data,
  (err) => {
    ElMessage.error(err.response?.data?.message ?? '请求失败')
    return Promise.reject(err)
  }
)
