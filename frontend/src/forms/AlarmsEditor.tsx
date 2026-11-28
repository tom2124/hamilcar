import {
  AlarmRow, parseAlarmsForm, serializeAlarmsForm, validateAlarmsForm
} from './model'
import { useExternalModel, Field, RowBox, IssueSummary, RawFallback, errLookup } from './common'

type NumericKey = keyof Pick<AlarmRow,
  'highHighLimit' | 'highHighSeverity' | 'highLimit' | 'highSeverity' |
  'lowLimit' | 'lowSeverity' | 'lowLowLimit' | 'lowLowSeverity' |
  'deadband' | 'highDeadband' | 'lowDeadband'>

export default function AlarmsEditor({ value, onChange, varPaths }: {
  value: string
  onChange: (next: string) => void
  varPaths: string[]
}) {
  const { model, error, update } = useExternalModel(value, onChange, parseAlarmsForm, serializeAlarmsForm)
  if (!model) return <RawFallback value={value} onChange={onChange} error={error ?? 'unknown parse error'} />

  const issues = validateAlarmsForm(model, varPaths)
  const err = errLookup(issues)

  const setAlarm = (index: number, patch: Partial<AlarmRow>) =>
    update(model.map((row, i) => i === index ? { ...row, ...patch } : row))

  const numberField = (index: number, row: AlarmRow, field: NumericKey, label: string) => (
    <Field label={label} error={err(`a${index}.${field}`)}>
      <input type="number" value={row[field]} placeholder="optional"
        onChange={e => setAlarm(index, { [field]: e.target.value } as Partial<AlarmRow>)} />
    </Field>
  )

  return (
    <div className="col">
      <IssueSummary issues={issues} />

      {model.map((row, i) => (
        <RowBox key={i}>
          <div className="grid-2">
            <Field label="Source variable" error={err(`a${i}.source`)}>
              <input list="hamilcar-alarm-sources" placeholder="app/temp" value={row.source}
                onChange={e => setAlarm(i, { source: e.target.value })} />
            </Field>
            <Field label="Type" error={err(`a${i}.type`)}>
              <select value={row.type} onChange={e => setAlarm(i, { type: e.target.value })}>
                <option value="exclusive-level">exclusive-level</option>
              </select>
            </Field>
          </div>

          <div className="grid-4" style={{ marginTop: '0.4rem' }}>
            {numberField(i, row, 'highHighLimit', 'High-high limit')}
            {numberField(i, row, 'highHighSeverity', 'High-high severity')}
            {numberField(i, row, 'highLimit', 'High limit')}
            {numberField(i, row, 'highSeverity', 'High severity')}
          </div>
          <div className="grid-4" style={{ marginTop: '0.4rem' }}>
            {numberField(i, row, 'lowLimit', 'Low limit')}
            {numberField(i, row, 'lowSeverity', 'Low severity')}
            {numberField(i, row, 'lowLowLimit', 'Low-low limit')}
            {numberField(i, row, 'lowLowSeverity', 'Low-low severity')}
          </div>
          <div className="grid-3" style={{ marginTop: '0.4rem' }}>
            {numberField(i, row, 'deadband', 'Deadband (both)')}
            {numberField(i, row, 'highDeadband', 'High deadband')}
            {numberField(i, row, 'lowDeadband', 'Low deadband')}
          </div>

          <div style={{ marginTop: '0.4rem' }}>
            <button className="small danger" onClick={() => update(model.filter((_, k) => k !== i))}>
              Remove alarm
            </button>
          </div>
        </RowBox>
      ))}

      <div>
        <button className="small" onClick={() => update([...model, {
          source: '', type: 'exclusive-level',
          highHighLimit: '', highHighSeverity: '', highLimit: '', highSeverity: '',
          lowLimit: '', lowSeverity: '', lowLowLimit: '', lowLowSeverity: '',
          deadband: '', highDeadband: '', lowDeadband: ''
        }])}>+ Alarm</button>
      </div>

      <datalist id="hamilcar-alarm-sources">
        {varPaths.map(path => <option key={path} value={path} />)}
      </datalist>
    </div>
  )
}
