import { useEffect, useState, useCallback, useRef } from 'react'
import { get, put, post } from './api'
import { useToast } from './toast'
import { usePolling } from './usePolling'
import { copyText, selectElementText } from './clipboard'
import NamespaceEditor from './forms/NamespaceEditor'
import AlarmsEditor from './forms/AlarmsEditor'
import SecurityEditor from './forms/SecurityEditor'
import PresetsTab from './forms/PresetsTab'
import {
  SUPPORTED_POLICIES_FALLBACK, parseNamespaceForm, validateNamespaceForm,
  parseAlarmsForm, validateAlarmsForm, parseSecurityForm, validateSecurityForm
} from './forms/model'

type ServerConfig = {
  id: number; name: string; port: number; security: string; namespaces: string;
  status: string; errorText: string | null; alarms: string; createdAt: string | null; updatedAt: string | null
}
type Diag = { running: boolean; startedAt: string | null }

function Badge({ status }: { status: string }) {
  const kind = status === 'running' ? 'ok' : status === 'error' ? 'err' : status === 'stopped' ? 'neutral' : 'info'
  return <span className={`badge ${kind}`}><span className="dot" />{status}</span>
}

export default function ServerPanel() {
  const [cfg, setCfg] = useState<ServerConfig | null>(null)
  const [state] = usePolling<any>('/api/server/state', 2000)
  const [diag] = usePolling<Diag>('/api/server/diagnostics', 2000)
  const [summary] = usePolling<{
    addresses: string[]; port: number | null
    configs: { securityPolicyUri: string; securityMode: string; path: string }[]
  }>('/api/server/endpoints/summary', 3000)
  const [endpointHost, setEndpointHost] = useState('')
  const { push } = useToast()
  const [busy, setBusy] = useState(false)
  const [tab, setTab] = useState<'security' | 'namespaces' | 'alarms' | 'presets'>('namespaces')
  // Unsaved local edits. While dirty, server refreshes must not overwrite the form,
  // otherwise a Start/Stop round-trip silently reverts the user's name/port edits.
  const [dirty, setDirty] = useState(false)
  const dirtyRef = useRef(false)
  const [policies, setPolicies] = useState<string[]>(SUPPORTED_POLICIES_FALLBACK)
  const [raw, setRaw] = useState(false)

  useEffect(() => { get<ServerConfig>('/api/server').then(setCfg).catch(e => push(String(e), 'err')) }, [])
  useEffect(() => { get<string[]>('/api/server/policies').then(setPolicies).catch(() => {}) }, [])

  useEffect(() => {
    if (!summary || summary.addresses.length === 0) return
    if (!summary.addresses.includes(endpointHost)) {
      setEndpointHost(summary.addresses.includes('127.0.0.1') ? '127.0.0.1' : summary.addresses[0])
    }
  }, [summary, endpointHost])

  const update = (field: keyof ServerConfig, value: any) => {
    dirtyRef.current = true
    setDirty(true)
    setCfg(c => c ? { ...c, [field]: value } : c)
  }
  /** Persist the current form. Returns false if the save failed. */
  const saveConfig = async (): Promise<boolean> => {
    if (!cfg) return false
    const issues: string[] = []
    let variablePaths: string[] | undefined
    try {
      const model = parseNamespaceForm(cfg.namespaces)
      variablePaths = model.vars.map(v => v.path.trim()).filter(Boolean)
      issues.push(...validateNamespaceForm(model).map(i => `Namespaces: ${i.message}`))
    } catch {
      issues.push('Namespaces: malformed JSON')
    }
    try {
      issues.push(...validateAlarmsForm(parseAlarmsForm(cfg.alarms), variablePaths).map(i => `Alarms: ${i.message}`))
    } catch {
      issues.push('Alarms: malformed JSON')
    }
    try {
      issues.push(...validateSecurityForm(parseSecurityForm(cfg.security), policies).map(i => `Security: ${i.message}`))
    } catch {
      issues.push('Security: malformed JSON')
    }
    if (issues.length > 0) {
      push(issues.slice(0, 3).join(' • '), 'err')
      return false
    }
    try {
      await put('/api/server', { name: cfg.name, port: cfg.port, security: cfg.security, namespaces: cfg.namespaces, alarms: cfg.alarms })
      dirtyRef.current = false
      setDirty(false)
      return true
    } catch (e: any) {
      push('Save failed: ' + String(e), 'err')
      return false
    }
  }
  const save = async () => {
    setBusy(true)
    try { if (await saveConfig()) push('Configuration saved', 'ok') }
    finally { setBusy(false) }
  }
  const start = async () => {
    setBusy(true)
    try {
      // Flush pending edits first: the server name is the endpoint path, so starting
      // with an unsaved name would publish the old one.
      if (dirtyRef.current && !(await saveConfig())) return
      const r = await post<{ ok: boolean; reason?: string }>('/api/server/start')
      if (r.ok) push('Server started', 'ok'); else push('Start failed: ' + (r.reason || 'unknown'), 'err')
      await refresh()
    } catch (e: any) { push('Start failed: ' + String(e), 'err') }
    finally { setBusy(false) }
  }
  const stop = async () => {
    setBusy(true)
    try { await post('/api/server/stop'); push('Server stopped', 'info'); await refresh() }
    catch (e: any) { push('Stop failed: ' + String(e), 'err') }
    finally { setBusy(false) }
  }
  const refresh = useCallback(async () => {
    if (dirtyRef.current) return // don't clobber unsaved edits
    try { setCfg(await get<ServerConfig>('/api/server')) } catch {}
  }, [])

  const reloadFromDb = useCallback(async () => {
    dirtyRef.current = false
    setDirty(false)
    try { setCfg(await get<ServerConfig>('/api/server')) } catch {}
  }, [])

  if (!cfg) return <div style={{ padding: '2rem', color: 'var(--muted)' }}>Loading server…</div>

  const running = state?.running ?? false
  // Prefer the polled DB row for status/error so they stay live even when the form has edits.
  const status = state?.db?.status ?? cfg.status
  const errorText = state?.db?.errorText ?? cfg.errorText

  const namespaceVarPaths = (() => {
    try {
      return parseNamespaceForm(cfg.namespaces).vars.map(v => v.path.trim()).filter(Boolean)
    } catch {
      return []
    }
  })()

  return (
    <div className="col" style={{ maxWidth: 1100 }}>
      <header className="row" style={{ marginBottom: '0.25rem' }}>
        <div>
          <h1>Embedded OPC-UA Server</h1>
          <p style={{ color: 'var(--muted)', margin: '0.25rem 0 0', fontSize: 14 }}>
            Configure and run the Milo-based server.
          </p>
        </div>
        <div className="spacer" />
        <Badge status={status} />
        <button className="primary" onClick={start} disabled={busy || running}>▶ Start</button>
        <button className="danger" onClick={stop} disabled={busy || !running}>■ Stop</button>
      </header>

      {errorText && <div className="error-box">⚠ {errorText}</div>}
      {dirty && <div className="warn-box">Unsaved changes — Start will save them first.</div>}

      <div className="grid-4">
        <div className="stat"><span className="label">Name</span><span className="value">{cfg.name}</span></div>
        <div className="stat"><span className="label">Port</span><span className="value">{cfg.port}</span></div>
        <div className="stat"><span className="label">Running</span><span className="value">{running ? 'Yes' : 'No'}</span></div>
        <div className="stat"><span className="label">Started</span><span className="value" style={{ fontSize: 13 }}>
          {diag?.startedAt ? new Date(diag.startedAt).toLocaleTimeString() : '—'}
        </span></div>
      </div>

      <div className="card">
        <div className="card-title">Connection</div>
        <div className="grid-2">
          <div className="field"><label>Name</label><input value={cfg.name} onChange={e => update('name', e.target.value)} /></div>
          <div className="field"><label>Port</label><input type="number" value={cfg.port} onChange={e => update('port', Number(e.target.value))} /></div>
        </div>
        <div style={{ marginTop: '0.75rem' }}>
          <div style={{ fontWeight: 600, marginBottom: '0.4rem' }}>OPC-UA endpoints</div>
          {summary && summary.addresses.length > 0 && (
            <>
              <div className="row" style={{ gap: 6, marginBottom: '0.6rem' }}>
                <span style={{ fontSize: 11, color: 'var(--muted)', letterSpacing: '.04em' }}>HOST</span>
                {summary.addresses.map(a => (
                  <button key={a}
                    className={endpointHost === a ? 'small primary' : 'small'}
                    style={{ fontFamily: 'monospace', fontSize: 12 }}
                    onClick={() => setEndpointHost(a)}
                    title={`Show endpoint URLs for ${a}`}>
                    {a}
                  </button>
                ))}
              </div>
              <ul className="list-clean" style={{ maxHeight: 240, overflow: 'auto', background: 'var(--subtle-bg)', borderRadius: 6, padding: '0.25rem' }}>
                {summary.configs.map((c, i) => {
                  const url = `opc.tcp://${endpointHost}:${summary.port ?? cfg.port}${c.path}`
                  return (
                    <li key={i} style={{ display: 'flex', flexDirection: 'column', padding: '0.35rem 0.5rem' }}>
                      <span style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 }}>
                        <span style={{ fontFamily: 'monospace', fontSize: 12, overflowWrap: 'anywhere' }}>{url}</span>
                        <button className="small" style={{ padding: '0 6px', fontSize: 11 }}
                          title="Copy endpoint URL"
                          onClick={async (event) => {
                            // React clears currentTarget after dispatch: keep the node now.
                            const urlNode = event.currentTarget.previousElementSibling
                            if (await copyText(url)) {
                              push('Endpoint URL copied', 'ok')
                            } else {
                              // Last resort: select the URL so the user just presses Ctrl+C.
                              selectElementText(urlNode)
                              push('Copy blocked by the browser — the URL is selected, press Ctrl+C', 'err')
                            }
                          }}>⧉</button>
                      </span>
                      <span style={{ color: 'var(--muted)', fontSize: 11 }}>{c.securityPolicyUri} · {c.securityMode}</span>
                    </li>
                  )
                })}
              </ul>
            </>
          )}
        </div>
      </div>

      <div className="card">
        <div className="card-title" style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <span>Configuration</span>
          <span className="spacer" />
          {tab !== 'presets' && (
            <label style={{
              textTransform: 'none', letterSpacing: 0, fontWeight: 400,
              fontSize: 12, color: 'var(--muted)', display: 'flex', alignItems: 'center', gap: 4
            }}>
              <input type="checkbox" style={{ width: 'auto' }} checked={raw}
                onChange={e => setRaw(e.target.checked)} />
              Raw JSON
            </label>
          )}
        </div>
        <div className="tabbar" style={{ margin: '-.5rem 0 .75rem' }}>
          {(['namespaces', 'security', 'alarms', 'presets'] as const).map(t => (
            <button key={t} className={tab === t ? 'active' : ''} onClick={() => setTab(t)}>
              {t === 'namespaces' ? 'Namespaces / Node model'
                : t === 'security' ? 'Security'
                : t === 'alarms' ? 'Alarms'
                : 'Presets'}
            </button>
          ))}
        </div>
        {tab === 'presets' ? (
          <PresetsTab current={cfg} onApplied={reloadFromDb} />
        ) : raw ? (
          <div className="field">
            <textarea rows={14}
              value={tab === 'security' ? cfg.security : tab === 'alarms' ? cfg.alarms : cfg.namespaces}
              onChange={e => update(tab === 'security' ? 'security' : tab === 'alarms' ? 'alarms' : 'namespaces', e.target.value)} />
          </div>
        ) : tab === 'namespaces' ? (
          <NamespaceEditor value={cfg.namespaces} onChange={v => update('namespaces', v)} />
        ) : tab === 'alarms' ? (
          <AlarmsEditor value={cfg.alarms} onChange={v => update('alarms', v)} varPaths={namespaceVarPaths} />
        ) : (
          <SecurityEditor value={cfg.security} onChange={v => update('security', v)} supported={policies} />
        )}
        {tab !== 'presets' && (
          <div className="row" style={{ marginTop: '0.75rem' }}>
            <button className="primary" onClick={save} disabled={busy}>💾 Save configuration</button>
          </div>
        )}
      </div>

      {diag && (
        <details className="card">
          <summary style={{ cursor: 'pointer', fontWeight: 600 }}>Diagnostics</summary>
          <pre className="code">{JSON.stringify(diag, null, 2)}</pre>
        </details>
      )}
      {state?.db && (
        <details className="card">
          <summary style={{ cursor: 'pointer', fontWeight: 600 }}>Database state</summary>
          <pre className="code">{JSON.stringify(state.db, null, 2)}</pre>
        </details>
      )}
    </div>
  )
}