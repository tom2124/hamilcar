import { createContext, useContext, useState, useCallback, ReactNode } from 'react'

type Toast = { id: number; msg: string; kind: 'ok' | 'err' | 'info' }
type Ctx = { toasts: Toast[]; push: (msg: string, kind?: Toast['kind']) => void; clear: () => void }
const ToastCtx = createContext<Ctx>({ toasts: [], push: () => {}, clear: () => {} })

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([])
  const push = useCallback((msg: string, kind: Toast['kind'] = 'info') => {
    const id = Date.now() + Math.random()
    setToasts(t => [...t, { id, msg, kind }])
    setTimeout(() => setToasts(t => t.filter(x => x.id !== id)), 4000)
  }, [])
  const clear = useCallback(() => setToasts([]), [])
  return (
    <ToastCtx.Provider value={{ toasts, push, clear }}>
      {children}
      <div style={{ position: 'fixed', bottom: 16, right: 16, display: 'grid', gap: 8, zIndex: 1000 }}>
        {toasts.map(t => (
          <div key={t.id} style={{
            background: t.kind === 'err' ? '#dc3545' : t.kind === 'ok' ? '#28a745' : '#0d6efd',
            color: '#fff', padding: '0.5rem 1rem', borderRadius: 6, boxShadow: '0 2px 8px rgba(0,0,0,.25)',
            fontSize: 14, maxWidth: 420
          }}>
            {t.msg}
          </div>
        ))}
      </div>
    </ToastCtx.Provider>
  )
}

export const useToast = () => useContext(ToastCtx)