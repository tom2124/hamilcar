import { ReactNode, useEffect, useRef, useState } from 'react'
import { FormIssue } from './model'

/**
 * Keeps an editable row model derived from a JSON string. The editor emits a
 * normalized JSON string on every change; external changes (DB refresh, raw
 * editor) are re-parsed only when they differ from what this editor emitted.
 */
export function useExternalModel<T>(
  value: string,
  onChange: (next: string) => void,
  parse: (text: string) => T,
  serialize: (model: T) => string
) {
  const load = (text: string): { model: T | null; error: string | null } => {
    try {
      return { model: parse(text), error: null }
    } catch (e: unknown) {
      return { model: null, error: e instanceof Error ? e.message : String(e) }
    }
  }

  const [state, setState] = useState(() => load(value))
  const emitted = useRef(value)

  useEffect(() => {
    if (value !== emitted.current) {
      emitted.current = value
      setState(load(value))
    }
    // parse/serialize are module-stable functions
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value])

  const update = (model: T) => {
    const next = serialize(model)
    emitted.current = next
    setState({ model, error: null })
    onChange(next)
  }

  return { model: state.model, error: state.error, update }
}

export function Field({ label, error, children }: {
  label: string
  error?: string
  children: ReactNode
}) {
  return (
    <div className="field">
      {label && <label>{label}</label>}
      {children}
      {error && <span style={{ color: 'var(--danger)', fontSize: 12 }}>{error}</span>}
    </div>
  )
}

export function RowBox({ children }: { children: ReactNode }) {
  return (
    <div style={{
      border: '1px solid var(--border)',
      borderRadius: 8,
      padding: '0.6rem 0.7rem',
      marginBottom: '0.5rem'
    }}>
      {children}
    </div>
  )
}

export function IssueSummary({ issues }: { issues: FormIssue[] }) {
  if (issues.length === 0) return null
  const shown = issues.slice(0, 3).map(i => i.message).join('; ')
  return (
    <div className="warn-box" style={{ marginBottom: '0.5rem' }}>
      {issues.length} validation issue{issues.length === 1 ? '' : 's'}: {shown}
      {issues.length > 3 ? '…' : ''}
    </div>
  )
}

export function RawFallback({ value, onChange, error }: {
  value: string
  onChange: (next: string) => void
  error: string
}) {
  return (
    <div className="col">
      <div className="error-box">Structured editor unavailable: {error}</div>
      <Field label="Raw JSON">
        <textarea rows={14} value={value} onChange={e => onChange(e.target.value)} />
      </Field>
    </div>
  )
}

export function errLookup(issues: FormIssue[]): (key: string) => string | undefined {
  return (key: string) => issues.find(issue => issue.key === key)?.message
}
