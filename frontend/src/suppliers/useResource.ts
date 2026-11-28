import { useCallback, useEffect, useState } from 'react'
import { api } from './api'

export function useResource<T>(path: string | null) {
  const [attempt, setAttempt] = useState(0)
  const [result, setResult] = useState<{ path: string; attempt: number; data?: T; error?: unknown }>()
  useEffect(() => {
    if (!path) return
    const controller = new AbortController()
    void api<T>(path, { signal: controller.signal }).then(
      data => { if (!controller.signal.aborted) setResult({ path, attempt, data }) },
      error => { if (!controller.signal.aborted) setResult({ path, attempt, error }) },
    )
    return () => controller.abort()
  }, [path, attempt])
  const current = result?.path === path && result.attempt === attempt ? result : undefined
  const reload = useCallback(() => setAttempt(value => value + 1), [])
  return { ...current, reload }
}
