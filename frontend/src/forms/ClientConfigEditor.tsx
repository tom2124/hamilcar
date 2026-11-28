import {
  ClientForm, parseClientForm, serializeClientForm, validateClientForm
} from './model'
import { useExternalModel, Field, IssueSummary, RawFallback, errLookup } from './common'

export default function ClientConfigEditor({ value, onChange, supported }: {
  value: string
  onChange: (next: string) => void
  supported: string[]
}) {
  const { model, error, update } = useExternalModel(value, onChange, parseClientForm, serializeClientForm)
  if (!model) return <RawFallback value={value} onChange={onChange} error={error ?? 'unknown parse error'} />

  const issues = validateClientForm(model, supported)
  const err = errLookup(issues)

  const setField = (patch: Partial<ClientForm>) => update({ ...model, ...patch })
  const policyOptions = supported.includes(model.securityPolicy)
    ? supported
    : [...supported, model.securityPolicy]

  return (
    <div className="col">
      <IssueSummary issues={issues} />
      <div className="grid-2">
        <Field label="Security policy" error={err('securityPolicy')}>
          <select value={model.securityPolicy}
            onChange={e => setField({ securityPolicy: e.target.value })}>
            {policyOptions.map(policy => <option key={policy} value={policy}>{policy}</option>)}
          </select>
        </Field>
        <Field label="Request timeout (ms)" error={err('requestTimeoutMs')}>
          <input type="number" placeholder="3000" value={model.requestTimeoutMs}
            onChange={e => setField({ requestTimeoutMs: e.target.value })} />
        </Field>
      </div>
      <div className="grid-2">
        <Field label="Username (optional)">
          <input placeholder="anonymous" value={model.username}
            onChange={e => setField({ username: e.target.value })} />
        </Field>
        <Field label="Password" error={err('password')}>
          <input type="password" value={model.password}
            onChange={e => setField({ password: e.target.value })} />
        </Field>
      </div>
    </div>
  )
}
