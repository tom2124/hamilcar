import { useEffect, useState, useCallback } from 'react'
import { get } from './api'

export function usePolling<T>(path: string, intervalMs = 2000, deps: any[] = []): [T | null, (r: T) => void, () => void] {
  const [data, setData] = useState<T | null>(null)
  const set = useCallback((r: T) => setData(r), [])
  const refresh = useCallback(async () => {
    try { setData(await get<T>(path)) } catch {}
  }, [path, ...deps])
  useEffect(() => {
    refresh()
    const t = setInterval(refresh, intervalMs)
    return () => clearInterval(t)
  }, [path, intervalMs, ...deps])
  return [data, set, refresh]
}