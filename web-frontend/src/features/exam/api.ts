import { api } from '../../api/client'

export interface ExamPolicy {
  blockedDomains: string[]
  blockedProcesses: string[]
  blockedUrls: string[]
  allowedAddresses: string[]
  warningTitle: string
  warningMessage: string
  version: number
  updatedBy?: string | null
  updatedAt?: string | null
}

export type ExamPolicyInput = Pick<ExamPolicy, 'blockedDomains' | 'blockedProcesses' | 'blockedUrls' | 'allowedAddresses' | 'warningTitle' | 'warningMessage'>

export interface ClassroomExamSummary {
  groupId: number
  name: string
  aiActivityEnabled: boolean
  internetLockdownEnabled: boolean
  studentPcs: number
  onlinePcs: number
  aiLockedPcs: number
  lockdownStates: Record<string, number>
  teacherResetEnabled: boolean
  usbBlockEnabled: boolean
  usbBlockStates: Record<string, number>
}

export interface PcExamStatus {
  macAddress: string
  pcName?: string | null
  ipAddress?: string | null
  status?: string | null
  lockdownState?: string | null
  lockdownDetail?: string | null
  aiLocked: boolean
  usbBlockState?: string | null
  usbBlockDetail?: string | null
}

export type ClassroomExamUpdate = { aiActivityEnabled?: boolean; internetLockdownEnabled?: boolean; teacherResetEnabled?: boolean; usbBlockEnabled?: boolean }

export const examApi = {
  policy: () => api.get<ExamPolicy>('/exam/policy'),
  savePolicy: (input: ExamPolicyInput) => api.put<ExamPolicy>('/exam/policy', input),
  classrooms: () => api.get<ClassroomExamSummary[]>('/exam/classrooms'),
  updateClassroom: (groupId: number, input: ClassroomExamUpdate) => api.put<unknown>(`/exam/classrooms/${groupId}`, input),
  pcs: (groupId: number) => api.get<PcExamStatus[]>(`/exam/classrooms/${groupId}/pcs`),
  teacherPanel: () => api.get<{ passwordConfigured: boolean }>('/exam/teacher-panel'),
  setTeacherPanelPassword: (password: string) => api.put<void>('/exam/teacher-panel/password', { password }),
}
