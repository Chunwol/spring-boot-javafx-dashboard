import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useAuth } from '../../auth/AuthProvider'
import { useToast } from '../../components/ui/ToastProvider'
import { helpDeskApi } from './api'

const SOUND_KEY = 'helpDesk.sound'
const BLINK_KEY = 'helpDesk.blink'
export const HELP_DESK_POLL_MS = 15_000

interface HelpDeskAlerts {
  openCount: number
  /** 아직 확인하지 않은 새 접수 ID. 목록과 메뉴가 깜빡인다. */
  fresh: ReadonlySet<number>
  acknowledge: (ids?: number[]) => void
  sound: boolean
  setSound: (enabled: boolean) => void
  blink: boolean
  setBlink: (enabled: boolean) => void
  /** 브라우저가 아직 소리를 막고 있으면 true. 화면을 한 번 누르면 풀린다. */
  soundBlocked: boolean
  playSound: () => void
}

const HelpDeskAlertContext = createContext<HelpDeskAlerts>({
  openCount: 0,
  fresh: new Set(),
  acknowledge: () => undefined,
  sound: false,
  setSound: () => undefined,
  blink: false,
  setBlink: () => undefined,
  soundBlocked: false,
  playSound: () => undefined,
})

export function useHelpDeskAlerts() {
  return useContext(HelpDeskAlertContext)
}

function readFlag(key: string) {
  try {
    return localStorage.getItem(key) !== 'off'
  } catch {
    return true
  }
}

function writeFlag(key: string, enabled: boolean) {
  try {
    localStorage.setItem(key, enabled ? 'on' : 'off')
  } catch {
    // 저장하지 못해도 이번 화면에서는 바꾼 값으로 동작한다.
  }
}

type AudioContextClass = typeof AudioContext

/** 짧은 두 음 알림. 파일 없이 브라우저에서 만든다. */
function chime(context: AudioContext) {
  const start = context.currentTime
  ;[880, 1320].forEach((frequency, index) => {
    const oscillator = context.createOscillator()
    const gain = context.createGain()
    const at = start + index * 0.18
    oscillator.type = 'sine'
    oscillator.frequency.value = frequency
    gain.gain.setValueAtTime(0.0001, at)
    gain.gain.exponentialRampToValueAtTime(0.25, at + 0.02)
    gain.gain.exponentialRampToValueAtTime(0.0001, at + 0.32)
    oscillator.connect(gain).connect(context.destination)
    oscillator.start(at)
    oscillator.stop(at + 0.34)
  })
}

/**
 * 처리 전 문의·고장 접수를 15초마다(새 알림이 오면 바로) 확인해 새 접수가 오면 소리, 깜빡임, 토스트로 알린다.
 * 브라우저는 사용자가 화면을 누르기 전에는 소리를 막으므로 첫 클릭이나 키 입력 때 소리를 준비한다.
 */
export function HelpDeskAlertProvider({ children }: { children: ReactNode }) {
  const { hasPermission } = useAuth()
  const { showToast } = useToast()
  const enabled = hasPermission('BROKEN_PC_VIEW')
  const [sound, setSoundState] = useState(() => readFlag(SOUND_KEY))
  const [blink, setBlinkState] = useState(() => readFlag(BLINK_KEY))
  const [fresh, setFresh] = useState<ReadonlySet<number>>(new Set())
  const [soundBlocked, setSoundBlocked] = useState(false)
  const seenRef = useRef<Set<number> | null>(null)
  const audioRef = useRef<AudioContext | null>(null)
  const query = useQuery({
    queryKey: ['help-desk', 'OPEN'],
    queryFn: () => helpDeskApi.list('OPEN'),
    enabled,
    refetchInterval: HELP_DESK_POLL_MS,
    refetchIntervalInBackground: true,
  })

  useEffect(() => {
    const AudioClass = (window.AudioContext || (window as unknown as { webkitAudioContext?: AudioContextClass }).webkitAudioContext)
    if (!AudioClass) return
    const unlock = () => {
      if (!audioRef.current) audioRef.current = new AudioClass()
      void audioRef.current.resume().then(() => setSoundBlocked(false)).catch(() => undefined)
    }
    window.addEventListener('pointerdown', unlock)
    window.addEventListener('keydown', unlock)
    return () => {
      window.removeEventListener('pointerdown', unlock)
      window.removeEventListener('keydown', unlock)
    }
  }, [])

  const playSound = useCallback(() => {
    const context = audioRef.current
    if (!context || context.state !== 'running') {
      setSoundBlocked(true)
      return
    }
    chime(context)
  }, [])

  useEffect(() => {
    const data = query.data
    if (!data) return
    if (!seenRef.current) {
      seenRef.current = new Set(data.map((item) => item.id))
      return
    }
    const seen = seenRef.current
    const incoming = data.filter((item) => !seen.has(item.id))
    if (!incoming.length) return
    incoming.forEach((item) => seen.add(item.id))
    setFresh((current) => new Set([...current, ...incoming.map((item) => item.id)]))
    if (sound) playSound()
    const first = incoming[0]
    const place = [first.groupName, first.pcName || first.macAddress].filter(Boolean).join(' ')
    showToast(`새 ${first.source === 'AUTO' ? '고장 감지' : '문의'}: ${place} ${first.categoryLabel}${incoming.length > 1 ? ` 외 ${incoming.length - 1}건` : ''}`)
  }, [query.data, sound, playSound, showToast])

  // 다른 탭을 보고 있어도 알 수 있게 창 제목에 새 접수 수를 붙인다.
  useEffect(() => {
    if (!fresh.size) return
    const original = document.title
    document.title = `(${fresh.size}) 새 접수 · ${original}`
    return () => { document.title = original }
  }, [fresh.size])

  const acknowledge = useCallback((ids?: number[]) => {
    setFresh((current) => {
      if (!current.size) return current
      if (!ids) return new Set()
      const next = new Set(current)
      ids.forEach((id) => next.delete(id))
      return next
    })
  }, [])

  const value = useMemo<HelpDeskAlerts>(() => ({
    openCount: enabled ? query.data?.length || 0 : 0,
    fresh,
    acknowledge,
    sound,
    setSound: (next) => { writeFlag(SOUND_KEY, next); setSoundState(next) },
    blink,
    setBlink: (next) => { writeFlag(BLINK_KEY, next); setBlinkState(next) },
    soundBlocked,
    playSound,
  }), [enabled, query.data, fresh, acknowledge, sound, blink, soundBlocked, playSound])

  return <HelpDeskAlertContext.Provider value={value}>{children}</HelpDeskAlertContext.Provider>
}

/** 사이드 메뉴의 처리 전 건수. 새 접수가 있으면 깜빡인다. */
export function HelpDeskNavBadge() {
  const { openCount, fresh, blink } = useHelpDeskAlerts()
  if (!openCount) return null
  return <b className={`nav-badge${fresh.size && blink ? ' blink' : ''}`} aria-label={`처리 전 ${openCount}건`}>{openCount > 99 ? '99+' : openCount}</b>
}
