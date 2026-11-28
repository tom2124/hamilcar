import { Fragment } from 'react'
import {
  VAR_TYPES, VarType, VarRow, FolderRow, MethodRow, MethodParamRow,
  SimFunctionName, SIM_LABELS, emptySim, simNamesForType,
  parseNamespaceForm, serializeNamespaceForm, validateNamespaceForm,
  baseType, isArrayType
} from './model'
import { useExternalModel, Field, RowBox, IssueSummary, RawFallback, errLookup } from './common'

function typeSelect(current: string, onChange: (type: string) => void) {
  const known = VAR_TYPES.includes(current as VarType)
  return (
    <select value={current} onChange={e => onChange(e.target.value)}>
      {VAR_TYPES.map(t => <option key={t} value={t}>{t}</option>)}
      {!known && <option value={current}>{current} (unknown)</option>}
    </select>
  )
}

function InitialEditor({ row, error, onChange, label = 'Initial value' }: {
  row: VarRow
  error?: string
  onChange: (patch: Partial<VarRow>) => void
  label?: string
}) {
  if (isArrayType(row.type)) {
    return (
      <Field label={label ? `${label} (JSON array)` : ''} error={error}>
        <input
          value={row.initial}
          placeholder={baseType(row.type) === 'string' ? '["a", "b"]' : '[1, 2, 3]'}
          style={{ fontFamily: 'ui-monospace, monospace' }}
          onChange={e => onChange({ initial: e.target.value })}
        />
      </Field>
    )
  }

  if (baseType(row.type) === 'bool') {
    return (
      <Field label={label} error={error}>
        <select value={row.initial} onChange={e => onChange({ initial: e.target.value })}>
          <option value="">(unset)</option>
          <option value="true">true</option>
          <option value="false">false</option>
        </select>
      </Field>
    )
  }

  return (
    <Field label={label} error={error}>
      <input
        type={baseType(row.type) === 'string' ? 'text' : 'number'}
        value={row.initial}
        placeholder={baseType(row.type) === 'string' ? 'empty string' : 'unset'}
        onChange={e => onChange({ initial: e.target.value })}
      />
    </Field>
  )
}

const tableHead = { padding: '0.25rem 0.4rem', color: 'var(--muted)', fontWeight: 500 } as const
const tableCell = { padding: '0.3rem 0.4rem', verticalAlign: 'top' } as const

export default function NamespaceEditor({ value, onChange }: {
  value: string
  onChange: (next: string) => void
}) {
  const { model, error, update } = useExternalModel(value, onChange, parseNamespaceForm, serializeNamespaceForm)
  if (!model) return <RawFallback value={value} onChange={onChange} error={error ?? 'unknown parse error'} />

  const issues = validateNamespaceForm(model)
  const err = errLookup(issues)

  const setFolders = (folders: FolderRow[]) => update({ ...model, folders })
  const setVars = (vars: VarRow[]) => update({ ...model, vars })
  const setMethods = (methods: MethodRow[]) => update({ ...model, methods })

  const setVar = (index: number, patch: Partial<VarRow>) =>
    setVars(model.vars.map((row, i) => i === index ? { ...row, ...patch } : row))
  const setMethod = (index: number, patch: Partial<MethodRow>) =>
    setMethods(model.methods.map((row, i) => i === index ? { ...row, ...patch } : row))
  const setParam = (methodIndex: number, paramIndex: number, patch: Partial<MethodParamRow>) => {
    const row = model.methods[methodIndex]
    setMethod(methodIndex, {
      params: row.params.map((p, i) => i === paramIndex ? { ...p, ...patch } : p)
    })
  }

  const changeType = (index: number, type: string) => {
    const row = model.vars[index]
    const sameShape = isArrayType(row.type) === isArrayType(type)
    setVar(index, sameShape ? { type } : { type, initial: '' })
  }

  const changeSim = (index: number, value: string) => {
    const row = model.vars[index]
    if (value === '') {
      setVar(index, { sim: emptySim() })
      return
    }
    if (value === '__custom') return
    const name = value as SimFunctionName
    const base = baseType(row.type)
    const list = name === 'randOf'
      ? (base === 'string' ? '["idle", "running"]' : base === 'bool' ? '[true, false]' : '[1, 2, 3]')
      : row.sim.list
    setVar(index, { sim: { ...row.sim, name, raw: undefined, list } })
  }

  const listPlaceholder = (type: string) => {
    const base = baseType(type)
    return base === 'string' ? '["idle", "running"]' : base === 'bool' ? '[true, false]' : '[1, 2, 3]'
  }

  const simHint = (row: VarRow) => {
    if (row.sim.name === 'randOf') return 'Picks one value at random every period.'
    if (row.sim.name === 'random') return 'A random value between min and max, refreshed every period.'
    if (row.sim.name === 'ramp') return 'Linear ramp from min to max over each period.'
    if (row.sim.name) return 'Updates continuously; period is the seconds per full cycle.'
    return ''
  }

  return (
    <div className="col">
      <IssueSummary issues={issues} />

      <h3>Folders and variables</h3>
      <div style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', minWidth: 760, borderCollapse: 'collapse', tableLayout: 'fixed', fontSize: 13 }}>
          <colgroup>
            <col style={{ width: '18%' }} />
            <col style={{ width: '11%' }} />
            <col style={{ width: '16%' }} />
            <col style={{ width: '13%' }} />
            <col style={{ width: '34%' }} />
            <col style={{ width: '8%' }} />
          </colgroup>
          <thead>
            <tr style={{ textAlign: 'left' }}>
              <th style={tableHead}>Path</th>
              <th style={tableHead}>Type</th>
              <th style={tableHead}>Description</th>
              <th style={tableHead}>Initial value</th>
              <th style={tableHead}>Simulation</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {model.folders.map((row, i) => (
              <tr key={`folder-${i}`} style={{ borderTop: '1px solid var(--border)' }}>
                <td style={tableCell}>
                  <input placeholder="app" value={row.path}
                    onChange={e => setFolders(model.folders.map((r, k) => k === i ? { ...r, path: e.target.value } : r))} />
                  {err(`f${i}.path`) && <div style={{ color: 'var(--danger)', fontSize: 12 }}>{err(`f${i}.path`)}</div>}
                </td>
                <td style={tableCell}><span className="badge neutral">folder</span></td>
                <td style={tableCell}>
                  <input placeholder="Application folder" value={row.description}
                    onChange={e => setFolders(model.folders.map((r, k) => k === i ? { ...r, description: e.target.value } : r))} />
                </td>
                <td style={{ ...tableCell, color: 'var(--muted)' }}>—</td>
                <td style={{ ...tableCell, textAlign: 'right' }}>
                  <button className="small danger" onClick={() => setFolders(model.folders.filter((_, k) => k !== i))}>
                    Remove
                  </button>
                </td>
              </tr>
            ))}
            {model.vars.map((row, i) => (
              <Fragment key={`var-${i}`}>
                <tr style={{ borderTop: '1px solid var(--border)' }}>
                  <td style={tableCell}>
                    <input placeholder="app/temp" value={row.path}
                      onChange={e => setVar(i, { path: e.target.value })} />
                    {err(`v${i}.path`) && <div style={{ color: 'var(--danger)', fontSize: 12 }}>{err(`v${i}.path`)}</div>}
                  </td>
                  <td style={tableCell}>
                    {typeSelect(row.type, type => changeType(i, type))}
                    {err(`v${i}.type`) && <div style={{ color: 'var(--danger)', fontSize: 12 }}>{err(`v${i}.type`)}</div>}
                  </td>
                  <td style={tableCell}>
                    <input placeholder="ambient temperature" value={row.description}
                      onChange={e => setVar(i, { description: e.target.value })} />
                  </td>
                  <td style={tableCell}>
                    {row.sim.name || row.sim.raw !== undefined
                      ? <span className="badge neutral">simulated</span>
                      : <InitialEditor row={row} label=""
                          error={err(`v${i}.initial`)}
                          onChange={patch => setVar(i, patch)} />}
                  </td>
                  <td style={tableCell}>
                    <select value={row.sim.raw !== undefined ? '__custom' : row.sim.name}
                      onChange={e => changeSim(i, e.target.value)}>
                      <option value="">None</option>
                      {simNamesForType(row.type).map(name => (
                        <option key={name} value={name}>{SIM_LABELS[name]}</option>
                      ))}
                      {row.sim.raw !== undefined && <option value="__custom">custom (invalid)</option>}
                    </select>
                    {err(`v${i}.sim`) && <div style={{ color: 'var(--danger)', fontSize: 12 }}>{err(`v${i}.sim`)}</div>}
                  </td>
                  <td style={{ ...tableCell, textAlign: 'right' }}>
                    <button className="small danger" onClick={() => setVars(model.vars.filter((_, k) => k !== i))}>
                      Remove
                    </button>
                  </td>
                </tr>
                {(row.sim.name || row.sim.raw !== undefined) && (
                  <tr style={{ background: 'var(--bg)' }}>
                    <td colSpan={6} style={{ ...tableCell, paddingTop: 0 }}>
                      {row.sim.raw !== undefined ? (
                        <div style={{ color: 'var(--muted)', fontSize: 13 }}>
                          Stored expression <code>{row.sim.raw}</code> is not supported. Select a function or None.
                        </div>
                      ) : (
                        <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.6rem', alignItems: 'flex-end' }}>
                          {row.sim.name === 'randOf' ? (
                            <>
                              <div style={{ flex: '1 1 280px', minWidth: 220 }}>
                                <Field label="Values (JSON array)">
                                  <input value={row.sim.list} placeholder={listPlaceholder(row.type)}
                                    style={{ fontFamily: 'ui-monospace, monospace' }}
                                    onChange={e => setVar(i, { sim: { ...row.sim, list: e.target.value } })} />
                                </Field>
                              </div>
                              <div style={{ width: 140 }}>
                                <Field label="Period (s)">
                                  <input type="number" min="0.1" step="0.1" value={row.sim.period}
                                    onChange={e => setVar(i, { sim: { ...row.sim, period: e.target.value } })} />
                                </Field>
                              </div>
                            </>
                          ) : (
                            <>
                              <div style={{ width: 120 }}>
                                <Field label="Min">
                                  <input type="number" value={row.sim.min}
                                    onChange={e => setVar(i, { sim: { ...row.sim, min: e.target.value } })} />
                                </Field>
                              </div>
                              <div style={{ width: 120 }}>
                                <Field label="Max">
                                  <input type="number" value={row.sim.max}
                                    onChange={e => setVar(i, { sim: { ...row.sim, max: e.target.value } })} />
                                </Field>
                              </div>
                              <div style={{ width: 140 }}>
                                <Field label="Period (s)">
                                  <input type="number" min="0.1" step="0.1" value={row.sim.period}
                                    onChange={e => setVar(i, { sim: { ...row.sim, period: e.target.value } })} />
                                </Field>
                              </div>
                            </>
                          )}
                          <div style={{ flex: '1 1 220px', color: 'var(--muted)', fontSize: 12 }}>
                            {simHint(row)}
                          </div>
                        </div>
                      )}
                    </td>
                  </tr>
                )}
              </Fragment>
            ))}
          </tbody>
        </table>
      </div>
      <div className="row">
        <button className="small" onClick={() => setFolders([...model.folders, { path: '', description: '' }])}>+ Folder</button>
        <button className="small" onClick={() => setVars([...model.vars, {
          path: '', type: 'double', description: '', initial: '', sim: emptySim()
        }])}>+ Variable</button>
      </div>

      <h3 style={{ marginTop: '0.5rem' }}>Methods</h3>
      {model.methods.map((row, i) => (
        <RowBox key={i}>
          <div className="grid-2">
            <Field label="Path" error={err(`m${i}.path`)}>
              <input placeholder="app/echo" value={row.path}
                onChange={e => setMethod(i, { path: e.target.value })} />
            </Field>
            <Field label="Description">
              <input placeholder="Echo a message" value={row.description}
                onChange={e => setMethod(i, { description: e.target.value })} />
            </Field>
          </div>

          <div style={{ marginTop: '0.5rem' }}>
            <div style={{ fontSize: 12, color: 'var(--muted)', marginBottom: '0.25rem' }}>Input parameters</div>
            {row.params.map((param, j) => (
              <div className="grid-4" key={j} style={{ marginBottom: '0.35rem' }}>
                <Field label="Name" error={err(`m${i}.p${j}.name`)}>
                  <input placeholder="msg" value={param.name}
                    onChange={e => setParam(i, j, { name: e.target.value })} />
                </Field>
                <Field label="Type" error={err(`m${i}.p${j}.type`)}>
                  {typeSelect(param.type, type => setParam(i, j, { type }))}
                </Field>
                <Field label="Description">
                  <input value={param.description}
                    onChange={e => setParam(i, j, { description: e.target.value })} />
                </Field>
                <div style={{ display: 'flex', alignItems: 'flex-end' }}>
                  <button className="small danger"
                    onClick={() => setMethod(i, { params: row.params.filter((_, k) => k !== j) })}>×</button>
                </div>
              </div>
            ))}
            <button className="small"
              onClick={() => setMethod(i, { params: [...row.params, { name: '', type: 'string', description: '' }] })}>
              + Parameter
            </button>
          </div>

          <div style={{ marginTop: '0.5rem' }}>
            <button className="small danger" onClick={() => setMethods(model.methods.filter((_, k) => k !== i))}>
              Remove method
            </button>
          </div>
        </RowBox>
      ))}
      <div>
        <button className="small" onClick={() => setMethods([...model.methods, {
          path: '', description: '', params: []
        }])}>+ Method</button>
      </div>
    </div>
  )
}
