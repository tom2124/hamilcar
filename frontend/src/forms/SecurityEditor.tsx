import {
  UserRow, parseSecurityForm, serializeSecurityForm, validateSecurityForm
} from './model'
import { useExternalModel, Field, RowBox, IssueSummary, RawFallback, errLookup } from './common'

export default function SecurityEditor({ value, onChange, supported }: {
  value: string
  onChange: (next: string) => void
  supported: string[]
}) {
  const { model, error, update } = useExternalModel(value, onChange, parseSecurityForm, serializeSecurityForm)
  if (!model) return <RawFallback value={value} onChange={onChange} error={error ?? 'unknown parse error'} />

  const issues = validateSecurityForm(model, supported)
  const err = errLookup(issues)

  const setUsers = (users: UserRow[]) => update({ ...model, users })
  const setUser = (index: number, patch: Partial<UserRow>) =>
    setUsers(model.users.map((row, i) => i === index ? { ...row, ...patch } : row))

  const togglePolicy = (policy: string) => {
    const policies = model.policies.includes(policy)
      ? model.policies.filter(p => p !== policy)
      : [...model.policies, policy]
    update({ ...model, policies })
  }

  return (
    <div className="col">
      <IssueSummary issues={issues} />

      <div>
        <div style={{ fontSize: 12, color: 'var(--muted)', marginBottom: '0.35rem' }}>Endpoint security policies</div>
        <div className="row">
          {supported.map(policy => (
            <label key={policy} className="row" style={{ gap: 6, fontSize: 13 }}>
              <input
                type="checkbox"
                style={{ width: 'auto' }}
                checked={model.policies.includes(policy)}
                onChange={() => togglePolicy(policy)}
              />
              {policy}
            </label>
          ))}
        </div>
        {err('policies') && <span style={{ color: 'var(--danger)', fontSize: 12 }}>{err('policies')}</span>}
      </div>

      <Field label="Certificate directory (optional; empty = data dir default)">
        <input placeholder="${dataDir}/certs/server" value={model.certDir}
          onChange={e => update({ ...model, certDir: e.target.value })} />
      </Field>

      <div>
        <div style={{ fontSize: 12, color: 'var(--muted)', marginBottom: '0.35rem' }}>Username accounts</div>
        {model.users.map((row, i) => (
          <RowBox key={i}>
            <div className="grid-4">
              <Field label="Name" error={err(`u${i}.name`)}>
                <input value={row.name} onChange={e => setUser(i, { name: e.target.value })} />
              </Field>
              <Field label="Password" error={err(`u${i}.password`)}>
                <input type="password" value={row.password}
                  onChange={e => setUser(i, { password: e.target.value })} />
              </Field>
              <Field label="Roles (comma separated)">
                <input placeholder="admin, operator" value={row.roles}
                  onChange={e => setUser(i, { roles: e.target.value })} />
              </Field>
              <div style={{ display: 'flex', alignItems: 'flex-end' }}>
                <button className="small danger"
                  onClick={() => setUsers(model.users.filter((_, k) => k !== i))}>×</button>
              </div>
            </div>
          </RowBox>
        ))}
        <button className="small"
          onClick={() => setUsers([...model.users, { name: '', password: '', roles: '' }])}>
          + User
        </button>
      </div>

      <div style={{ fontSize: 12, color: 'var(--muted)' }}>
        Anonymous access stays enabled; these accounts are used for username authentication.
        Anonymous and X.509 clients are trusted by the default server certificate validator.
      </div>
    </div>
  )
}
