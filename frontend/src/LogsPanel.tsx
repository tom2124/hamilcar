import { useEffect, useRef, useState } from 'react'
import { get } from './api'

type LogEntry = { id: number; target: string; level: string; message: string; createdAt: string }

function levelColor(l: string): string {
  switch (l) {
    case 'error': return '#f87171'
    case 'warn': return '#fbbf24'
    case 'info': return '#86efac'
    case 'debug': return '#94a3b8'
    case 'trace': return '#cbd5e1'
    default: return '#e2e8f0'
  }
}

export default function LogsPanel() {
  const [target, setTarget] = useState('server')
  const [clients, setClients] = useState<{ name: string }[]>([])
  const [logs, setLogs] = useState<LogEntry[]>([])
  const offsetRef = useRef(0)
  const effective = target

  useEffect(() => {
    get<{ name: string }[]>('/api/clients').then(setClients).catch(() => {})
  }, [])

  useEffect(() => {
    let live = true
    offsetRef.current = 0
    setLogs([])
    const load = async () => {
      try {
        const r = await get<LogEntry[]>(`/api/logs?target=${encodeURIComponent(effective)}&offset=${offsetRef.current}`)
        if (!live || r.length === 0) return
        offsetRef.current = r[r.length - 1].id
        setLogs(prev => [...prev, ...r].slice(-1000))
      } catch {}
    }
    load()
    const timer = setInterval(load, 2000)
    return () => { live = false; clearInterval(timer) }
  }, [effective])

  return (
    <div className="col" style={{ maxWidth: 1100 }}>
      <header className="row">
        <div>
          <h1>Logs</h1>
          <p style={{ color: 'var(--muted)', margin: '0.25rem 0 0', fontSize: 14 }}>
            Live diagnostics from the embedded server and clients.
          </p>
        </div>
        <div className="spacer" />
        <span className="badge neutral">{logs.length} entries</span>
        <button onClick={() => setLogs([])} className="small">Clear</button>
      </header>

      <div className="card" style={{ padding: '0.75rem' }}>
        <div className="row">
          <div className="field" style={{ flexDirection: 'row', alignItems: 'center', gap: '0.5rem', flex: 1 }}>
            <label style={{ minWidth: 60, marginBottom: 0 }}>Target</label>
            <select value={target} onChange={e => setTarget(e.target.value)} style={{ flex: 1 }}>
              <option value="server">server</option>
              {clients.map(c => (
                <option key={c.name} value={`client/${c.name}`}>client: {c.name}</option>
              ))}
            </select>
          </div>
        </div>
      </div>

      <div style={{
        background: '#0f172a', borderRadius: 'var(--radius)', padding: '0.75rem 1rem',
        fontFamily: 'ui-monospace, monospace', fontSize: 13, maxHeight: 520, overflow: 'auto', lineHeight: 1.6
      }}>
        {logs.map(l => (
          <div key={l.id}>
            <span style={{ color: '#64748b' }}>{new Date(l.createdAt).toLocaleTimeString()}</span>
            <span style={{ color: levelColor(l.level), fontWeight: 600, marginLeft: 8, width: 50, display: 'inline-block' }}>{l.level.toUpperCase()}</span>
            <span style={{ color: '#94a3b8', marginRight: 6 }}>{l.target}</span>
            <span style={{ color: '#e2e8f0' }}>{l.message}</span>
          </div>
        ))}
        {logs.length === 0 && <div style={{ color: '#64748b', fontStyle: 'italic' }}>No logs yet…</div>}
      </div>
    </div>
  )
}