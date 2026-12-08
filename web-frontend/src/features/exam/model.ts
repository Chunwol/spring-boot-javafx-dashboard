import type { ClassroomExamUpdate } from './api'
import type { AiActivityEvent } from '../aiActivity/api'

export type BadgeTone = 'online' | 'running' | 'warning' | 'offline'
export interface StatusChip { tone: BadgeTone; label: string }

const LOCKDOWN_STATE_LABELS: Record<string, string> = {
  OFF: '꺼짐',
  APPLYING: '적용 중',
  ACTIVE: '차단 중',
  FAILED: '적용 실패',
  RELEASING: '해제 중',
  RELEASED_BY_WATCHDOG: '서버 연결 끊김으로 자동 해제',
  UNSUPPORTED: '지원하지 않는 OS',
  UNKNOWN: '보고 없음',
}

const LOCKDOWN_DETAIL_LABELS: Record<string, string> = {
  FIREWALL_SERVICE_STOPPED: 'Windows 방화벽 서비스가 실행되지 않습니다.',
  GPO_FIREWALL_DISABLED: '그룹 정책이 방화벽을 끄고 있습니다.',
  GPO_BLOCKS_LOCAL_RULES: '그룹 정책이 로컬 방화벽 규칙을 막고 있습니다.',
  PROFILE_DISABLED: '방화벽 프로필을 켜지 못했습니다.',
  RULE_MISSING: '차단 규칙이 없습니다.',
  RULE_MISMATCH: '차단 규칙이 최신 정책과 다릅니다.',
  RULE_REMOVE_FAILED: '차단 규칙을 지우지 못했습니다.',
  EXTERNAL_REACHABLE: '차단 후에도 외부 인터넷에 연결됩니다.',
  SNAPSHOT_INVALID: '복구용 방화벽 기록이 손상되었습니다.',
  SCRIPT_TIMEOUT: '방화벽 작업 시간이 초과되었습니다.',
  SCRIPT_NO_RESULT: '방화벽 작업 결과를 받지 못했습니다.',
  SCRIPT_TOO_LARGE: '차단 범위가 너무 많아 적용하지 못했습니다.',
  USBSTOR_NOT_DISABLED: 'USB 저장장치 드라이버를 차단하지 못했습니다.',
  UASP_NOT_DISABLED: '외장 USB 스토리지 드라이버를 차단하지 못했습니다.',
  POLICY_MISSING: '이동식 저장장치 차단 정책이 적용되지 않았습니다.',
  POLICY_REMOVE_FAILED: '이동식 저장장치 차단 정책을 제거하지 못했습니다.',
  ACTIVE_USB_DEVICE_PRESENT: '연결된 USB 저장장치 비활성화를 완료하지 못했습니다.',
}

const FAILED_STATES = new Set(['FAILED', 'UNSUPPORTED'])
const PENDING_STATES = new Set(['APPLYING', 'RELEASING', 'UNKNOWN', 'OFF'])

export function lockdownStateLabel(state?: string | null) {
  return LOCKDOWN_STATE_LABELS[state || 'UNKNOWN'] || state || '보고 없음'
}

export function lockdownDetailLabel(detail?: string | null) {
  if (!detail) return ''
  return LOCKDOWN_DETAIL_LABELS[detail] || detail
}

export function lockdownStateTone(state?: string | null): BadgeTone {
  if (state === 'ACTIVE') return 'online'
  if (state && FAILED_STATES.has(state)) return 'offline'
  if (state === 'RELEASED_BY_WATCHDOG') return 'warning'
  return 'running'
}

/**
 * 온라인 학생 PC가 보고한 상태로 강의실의 적용 현황을 요약한다.
 * 차단을 켠 강의실은 "차단 중"이 아닌 PC를, 끈 강의실은 아직 "꺼짐"이 아닌 PC를 눈에 띄게 보여 준다.
 */
export function lockdownSummary(enabled: boolean, states: Record<string, number>): StatusChip[] {
  const count = (predicate: (state: string) => boolean) =>
    Object.entries(states).filter(([state]) => predicate(state)).reduce((sum, [, value]) => sum + value, 0)
  const failed = count((state) => FAILED_STATES.has(state))
  const watchdog = count((state) => state === 'RELEASED_BY_WATCHDOG')
  const chips: StatusChip[] = []
  if (enabled) {
    const active = count((state) => state === 'ACTIVE')
    const pending = count((state) => PENDING_STATES.has(state))
    if (active) chips.push({ tone: 'online', label: `차단 중 ${active}` })
    if (pending) chips.push({ tone: 'running', label: `적용 대기 ${pending}` })
  } else {
    const releasing = count((state) => state === 'ACTIVE' || state === 'APPLYING' || state === 'RELEASING')
    if (releasing) chips.push({ tone: 'running', label: `해제 대기 ${releasing}` })
  }
  if (watchdog) chips.push({ tone: 'warning', label: `자동 해제 ${watchdog}` })
  if (failed) chips.push({ tone: 'offline', label: `실패 ${failed}` })
  return chips
}

/** 줄바꿈·쉼표로 구분한 입력을 정리한다. 형식 검증은 서버가 전체를 한 번에 한다. */
export function parseLines(text: string) {
  return [...new Set(text.split(/[\n,]/).map((line) => line.trim()).filter(Boolean))]
}

export function eventReason(event: AiActivityEvent) {
  if (event.eventType === 'LOCAL_AI_PROCESS') return `AI 프로그램 실행 · ${event.processName || '-'}`
  if (event.eventType === 'BROWSER_AI_DOMAIN') return `AI 사이트 접속 · ${event.domain || '-'}`
  if (event.eventType === 'SEARCH_QUERY') return `검색 · ${event.domain || '-'}`
  return event.eventType
}

export function eventStatus(event: AiActivityEvent): StatusChip {
  if (event.agentReleasedAt) return { tone: 'online', label: '해제 완료' }
  if (event.releaseRequestedAt) return { tone: 'running', label: '해제 대기' }
  if (event.lockActive) return { tone: 'offline', label: '잠김' }
  return { tone: 'warning', label: '기록' }
}

export function toggleDialogCopy(name: string, field: keyof ClassroomExamUpdate, enabled: boolean) {
  if (field === 'teacherResetEnabled') {
    return enabled
      ? { title: `${name} 교수PC 초기화`, confirmLabel: '초기화 켜기', description: '교수PC에 로그온할 때마다 크롬·Edge의 로그인, 방문 기록, 즐겨찾기, 저장한 비밀번호를 모두 지우고 다운로드 폴더를 비웁니다. 지운 브라우저 데이터는 되돌릴 수 없고, 다운로드 파일은 그 계정의 숨김 폴더(AppData\\Local\\PCAgent\\download-hold)에 7일 보관합니다.' }
      : { title: `${name} 교수PC 초기화 끄기`, confirmLabel: '초기화 끄기', description: '다음 로그온부터 지우지 않습니다.' }
  }
  if (field === 'usbBlockEnabled') {
    return enabled
      ? { title: `${name} USB 외장 드라이브 차단`, confirmLabel: 'USB 차단 켜기', description: '학생 PC의 USB 메모리·외장하드·휴대폰 파일 전송(MTP)을 차단하고, 이미 꽂혀 있는 USB 저장장치도 즉시 비활성화합니다. 키보드·마우스·헤드셋과 교사 PC는 정상 동작하며, 끄기 전까지 재부팅 후에도 유지됩니다.' }
      : { title: `${name} USB 외장 드라이브 차단 해제`, confirmLabel: 'USB 차단 끄기', description: '학생 PC의 USB 저장장치 차단 정책을 해제하고 비활성화된 USB 드라이브를 재부팅 없이 다시 인식되도록 복구합니다.' }
  }
  if (field === 'internetLockdownEnabled') {
    return enabled
      ? { title: `${name} 인터넷 차단`, confirmLabel: '차단 켜기', description: '학생 PC의 Windows 방화벽을 켜고 관제 서버·SCMATE·DNS/DHCP·강의실 내부망과 허용 주소를 제외한 외부 연결을 막습니다. 기존 방화벽 규칙은 그대로 두며, 끄기 전까지 재부팅 후에도 다시 적용됩니다.' }
      : { title: `${name} 인터넷 차단 해제`, confirmLabel: '차단 끄기', description: '에이전트가 추가한 차단 규칙만 지우고 방화벽을 차단 전 상태로 되돌립니다.' }
  }
  return enabled
    ? { title: `${name} AI 사용 감지`, confirmLabel: '감지 켜기', description: '차단 목록의 AI 사이트 접속이나 AI 프로그램 실행이 감지되면 해당 학생 PC 화면을 잠급니다. 잠금은 웹에서 해제할 때까지 유지됩니다.' }
    : { title: `${name} AI 사용 감지 끄기`, confirmLabel: '감지 끄기', description: '새 감지와 사이트 차단을 멈춥니다. 이미 잠긴 PC는 AI 잠금 열에서 해제해야 합니다.' }
}
