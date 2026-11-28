import { useCallback, useEffect, useState } from 'react'
import { del, get, post } from '../api'
import { useToast } from '../toast'

type PresetSummary = { name: string; builtIn: boolean; updatedAt: string | null }
type ServerConfig = {
  name: string
  port: number
  security: string
  namespaces: string
  alarms: string
}

const presetGrid = {
  display: 'grid',
  gridTemplateColumns: 'minmax(0, 2fr) 160px 170px',
  alignItems: 'center',
  fontSize: 13
} as const
const presetHead = { padding: '0.25rem 0.4rem', color: 'var(--muted)', fontWeight: 500 } as const
const presetCell = { padding: '0.35rem 0.4rem', minWidth: 0, overflowWrap: 'anywhere' } as const

export default function PresetsTab({ current, onApplied }: {
  current: ServerConfig
  onApplied: () => void
}) {
  const [presets, setPresets] = useState<PresetSummary[]>([])
  const [presetName, setPresetName] = useState('')
  const [busy, setBusy] = useState(false)
  const { push } = useToast()

  const load = useCallback(async () => {
    try {
      setPresets(await get<PresetSummary[]>('/api/server/presets'))
    } catch (e) {
      push('Preset list failed: ' + String(e), 'err')
    }
  }, [push])

  useEffect(() => { load() }, [load])

  const save = async () => {
    const name = presetName.trim()
    if (!name) {
      push('Preset name is required', 'err')
      return
    }
    setBusy(true)
    try {
      await post('/api/server/presets', {
        name,
        port: current.port,
        security: current.security,
        namespaces: current.namespaces,
        alarms: current.alarms
      })
      push(`Preset "${name}" saved`, 'ok')
      setPresetName('')
      await load()
    } catch (e) {
      push('Save preset failed: ' + String(e), 'err')
    } finally {
      setBusy(false)
    }
  }

  const apply = async (name: string) => {
    setBusy(true)
    try {
      const result = await post<{ ok: boolean; restarted: boolean; reason?: string }>(
        `/api/server/presets/${encodeURIComponent(name)}/apply`
      )
      if (!result.ok) {
        push(`Preset loaded, but server restart failed: ${result.reason ?? 'unknown'}`, 'err')
      } else if (result.restarted) {
        push(`Preset "${name}" loaded; server restarted`, 'ok')
      } else {
        push(`Preset "${name}" loaded — start the server to apply`, 'ok')
      }
      onApplied()
    } catch (e) {
      push('Load preset failed: ' + String(e), 'err')
    } finally {
      setBusy(false)
    }
  }

  const remove = async (name: string) => {
    if (!confirm(`Delete preset "${name}"?`)) return
    setBusy(true)
    try {
      await del(`/api/server/presets/${encodeURIComponent(name)}`)
      push('Preset deleted', 'info')
      await load()
    } catch (e) {
      push('Delete preset failed: ' + String(e), 'err')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="col">
      <div style={{ color: 'var(--muted)', fontSize: 13 }}>
        Save the current server configuration (port, security, node model, alarms) as a preset,
        then load it to switch scenarios. Loading applies the saved config and restarts the running server automatically.
      </div>

      <div className="row">
        <input style={{ flex: 1 }} placeholder="preset name" value={presetName}
          onChange={e => setPresetName(e.target.value)} />
        <button className="primary" onClick={save} disabled={busy}>Save current as preset</button>
      </div>

      {presets.length === 0 ? (
        <div className="warn-box">No presets yet.</div>
      ) : (
        <div style={presetGrid}>
          <div style={presetHead}>Name</div>
          <div style={presetHead}>Updated</div>
          <div />
          {presets.map(preset => (
            <div key={preset.name} style={{ display: 'contents' }}>
              <div style={{ ...presetCell, borderTop: '1px solid var(--border)' }}>
                {preset.name} {preset.builtIn && <span className="badge neutral" style={{ marginLeft: 6 }}>built-in</span>}
              </div>
              <div style={{ ...presetCell, borderTop: '1px solid var(--border)', color: 'var(--muted)' }}>
                {preset.updatedAt ? new Date(preset.updatedAt).toLocaleString() : '—'}
              </div>
              <div style={{ ...presetCell, borderTop: '1px solid var(--border)', textAlign: 'right' }}>
                <button className="small" onClick={() => apply(preset.name)} disabled={busy}>Load</button>{' '}
                <button className="small danger" onClick={() => remove(preset.name)}
                  disabled={busy || preset.builtIn}
                  title={preset.builtIn ? 'Built-in presets cannot be deleted' : 'Delete preset'}>
                  Delete
                </button>
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
