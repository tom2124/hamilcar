/**
 * Form <-> JSON models for server and client configuration.
 *
 * The backend persists JSON strings; these helpers translate them into editable
 * row arrays and validate them before submit. Unknown/extra JSON keys are dropped
 * when a structured editor rewrites a section (the raw-JSON toggle preserves them
 * only if the user keeps editing raw).
 */

export const SUPPORTED_POLICIES_FALLBACK = [
  'None', 'Basic128Rsa15', 'Basic256', 'Basic256Sha256', 'Aes128Sha256', 'Aes256Sha256'
]

export const VAR_TYPES = [
  'double', 'float', 'int16', 'uint16', 'int', 'uint', 'long', 'uint64', 'byte', 'sbyte', 'bool', 'string',
  'double[]', 'float[]', 'int16[]', 'uint16[]', 'int[]', 'uint[]', 'long[]', 'uint64[]', 'byte[]', 'sbyte[]', 'bool[]', 'string[]'
] as const

export type VarType = (typeof VAR_TYPES)[number]
export type FormIssue = { key: string; message: string }

export const isArrayType = (type: string): boolean => type.endsWith('[]')
export const baseType = (type: string): string => type.replace(/\[\]$/, '')

function asObject(value: unknown): Record<string, unknown> {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    throw new Error('expected a JSON object')
  }
  return value as Record<string, unknown>
}

function asString(value: unknown): string {
  if (value === null || value === undefined) return ''
  return typeof value === 'string' ? value : String(value)
}

function parseJsonObject(text: string): Record<string, unknown> {
  const parsed = text.trim() === '' ? {} : JSON.parse(text)
  return asObject(parsed)
}

/* ---------------------------------------------------------------- namespaces */

export const SIM_WAVES = ['sin', 'cosine', 'square', 'triangle', 'random', 'ramp'] as const
export type SimFunctionName = (typeof SIM_WAVES)[number] | 'randOf'
export type SimRow = {
  name: SimFunctionName | ''
  min: string
  max: string
  period: string
  list: string
  /** Original expression when it is not one of the supported signatures. */
  raw?: string
}

export const SIM_LABELS: Record<SimFunctionName, string> = {
  sin: 'Sine', cosine: 'Cosine', square: 'Square', triangle: 'Triangle',
  random: 'Random', ramp: 'Ramp', randOf: 'Random choice'
}

export const emptySim = (): SimRow => ({ name: '', min: '0', max: '100', period: '10', list: '' })

export const isNumericBaseType = (type: string): boolean => !['bool', 'boolean', 'string'].includes(baseType(type))
export const simNamesForType = (type: string): SimFunctionName[] =>
  isArrayType(type) ? [] : isNumericBaseType(type)
    ? [...SIM_WAVES, 'randOf']
    : ['randOf']

function splitSimArguments(text: string): string[] {
  const out: string[] = []
  let current = ''
  let depth = 0
  let quoted = false
  let escaped = false
  for (const c of text) {
    if (quoted) {
      current += c
      if (escaped) escaped = false
      else if (c === '\\') escaped = true
      else if (c === '"') quoted = false
      continue
    }
    if (c === '"') { quoted = true; current += c }
    else if (c === '[' || c === '{' || c === '(') { depth++; current += c }
    else if (c === ']' || c === '}' || c === ')') { depth--; current += c }
    else if (c === ',' && depth === 0) { out.push(current); current = '' }
    else current += c
  }
  out.push(current)
  return out
}

function parseSim(value: unknown): SimRow {
  const empty = emptySim()
  if (value === undefined || value === null || value === '') return empty
  const text = asString(value).trim()
  const match = /^([A-Za-z][A-Za-z0-9]*)\s*\(([\s\S]*)\)$/.exec(text)
  if (!match) return { ...empty, raw: text }
  const name = match[1]
  const args = splitSimArguments(match[2])
  if (name === 'randOf' && args.length === 2) {
    return { ...empty, name: 'randOf', list: args[0].trim(), period: args[1].trim() }
  }
  if ((SIM_WAVES as readonly string[]).includes(name) && args.length === 3) {
    return {
      ...empty, name: name as SimFunctionName,
      min: args[0].trim(), max: args[1].trim(), period: args[2].trim()
    }
  }
  return { ...empty, raw: text }
}

function serializeSim(sim: SimRow): string | undefined {
  if (!sim.name) return sim.raw?.trim() || undefined
  if (sim.name === 'randOf') return `randOf(${sim.list.trim()}, ${sim.period.trim()})`
  return `${sim.name}(${sim.min.trim()}, ${sim.max.trim()}, ${sim.period.trim()})`
}

function validateSim(key: string, row: VarRow): string | null {
  const sim = row.sim
  if (sim.raw !== undefined) {
    return `Unsupported simulation function '${sim.raw}'`
  }
  if (!sim.name) return null
  if (isArrayType(row.type)) return 'Simulation functions require a scalar variable'
  const period = Number(sim.period)
  if (sim.period.trim() === '' || !Number.isFinite(period) || period <= 0) {
    return 'Period must be a number greater than zero (seconds)'
  }
  if (sim.name === 'randOf') {
    let parsed: unknown
    try { parsed = JSON.parse(sim.list) } catch {
      return 'Values must be a valid JSON array'
    }
    if (!Array.isArray(parsed) || parsed.length === 0) {
      return 'Values must be a non-empty JSON array'
    }
    if (parsed.some(element => !coerceArrayElement(baseType(row.type), element).ok)) {
      return `Every value must be a ${baseType(row.type)}`
    }
    return null
  }
  if (!isNumericBaseType(row.type)) return `${sim.name} requires a numeric variable type`
  const min = Number(sim.min)
  const max = Number(sim.max)
  if (sim.min.trim() === '' || !Number.isFinite(min)) return 'Min must be a number'
  if (sim.max.trim() === '' || !Number.isFinite(max)) return 'Max must be a number'
  if (min > max) return 'Min must not be greater than max'
  return null
}

export type FolderRow = { path: string; description: string }
export type VarRow = { path: string; type: string; description: string; initial: string; sim: SimRow }
export type MethodParamRow = { name: string; type: string; description: string }
export type MethodRow = { path: string; description: string; params: MethodParamRow[] }
export type NamespaceForm = { folders: FolderRow[]; vars: VarRow[]; methods: MethodRow[] }

export function parseNamespaceForm(text: string): NamespaceForm {
  const root = parseJsonObject(text)
  const foldersObj = root.folders === undefined ? {} : asObject(root.folders)
  const varsObj = root.vars === undefined ? {} : asObject(root.vars)
  const methodsObj = root.methods === undefined ? {} : asObject(root.methods)

  const folders: FolderRow[] = Object.entries(foldersObj).map(([path, description]) => ({
    path, description: asString(description)
  }))

  const vars: VarRow[] = Object.entries(varsObj).map(([path, rawSpec]) => {
    const spec = asObject(rawSpec)
    const type = asString(spec.type) || 'double'
    const rawInitial = spec.initial
    const isArray = isArrayType(type)
    return {
      path,
      type,
      description: asString(spec.description),
      initial: rawInitial === undefined || rawInitial === null
        ? ''
        : isArray
          ? (Array.isArray(rawInitial) ? JSON.stringify(rawInitial) : asString(rawInitial))
          : asString(rawInitial),
      sim: parseSim(spec.function)
    }
  })

  const methods: MethodRow[] = Object.entries(methodsObj).map(([path, rawSpec]) => {
    const spec = asObject(rawSpec)
    const params: MethodParamRow[] = Array.isArray(spec.params)
      ? spec.params.map(rawParam => {
        const param = asObject(rawParam)
        return {
          name: asString(param.name),
          type: asString(param.type) || 'string',
          description: asString(param.description)
        }
      })
      : []
    return { path, description: asString(spec.description), params }
  })

  return { folders, vars, methods }
}

function scalarValue(type: string, value: string): unknown {
  switch (baseType(type)) {
    case 'bool': return value === 'true'
    case 'string': return value
    default: return Number(value)
  }
}

/** Coerce one JSON array element to the declared base type. */
function coerceArrayElement(base: string, value: unknown): { ok: boolean; value?: unknown } {
  if (base === 'string') {
    if (value === null || typeof value === 'object') return { ok: false }
    return { ok: true, value: String(value) }
  }
  if (base === 'bool') {
    if (value === true || value === 'true') return { ok: true, value: true }
    if (value === false || value === 'false') return { ok: true, value: false }
    return { ok: false }
  }
  if (value === null || typeof value === 'boolean' || typeof value === 'object') return { ok: false }
  const number = Number(value)
  return Number.isFinite(number) ? { ok: true, value: number } : { ok: false }
}

function coerceArrayInitial(row: VarRow): unknown[] | undefined {
  const raw = row.initial.trim()
  if (raw === '') return undefined
  let parsed: unknown
  try { parsed = JSON.parse(raw) } catch { return undefined }
  if (!Array.isArray(parsed)) return undefined
  const result: unknown[] = []
  for (const element of parsed) {
    const coerced = coerceArrayElement(baseType(row.type), element)
    if (!coerced.ok) return undefined
    result.push(coerced.value)
  }
  return result
}

function serializedInitial(row: VarRow): unknown | undefined {
  if (isArrayType(row.type)) return coerceArrayInitial(row)
  if (row.initial === '' && baseType(row.type) !== 'string') return undefined
  return scalarValue(row.type, row.initial)
}

export function serializeNamespaceForm(form: NamespaceForm): string {
  const folders: Record<string, string> = {}
  for (const row of form.folders) {
    const path = row.path.trim()
    if (path) folders[path] = row.description
  }

  const vars: Record<string, unknown> = {}
  for (const row of form.vars) {
    const path = row.path.trim()
    if (!path) continue
    const spec: Record<string, unknown> = { type: row.type }
    if (row.description.trim()) spec.description = row.description
    const simulation = serializeSim(row.sim)
    if (simulation) {
      // The function supplies values; a stale/static initial would be misleading.
      spec.function = simulation
    } else if (isArrayType(row.type)) {
      if (row.initial.trim() !== '') {
        // Keep invalid JSON text as a string so save-time validation can still see and reject it.
        spec.initial = coerceArrayInitial(row) ?? row.initial
      }
    } else {
      const initial = serializedInitial(row)
      if (initial !== undefined) spec.initial = initial
    }
    vars[path] = spec
  }

  const methods: Record<string, unknown> = {}
  for (const row of form.methods) {
    const path = row.path.trim()
    if (!path) continue
    const spec: Record<string, unknown> = {}
    if (row.description.trim()) spec.description = row.description
    const params = row.params
      .filter(p => p.name.trim())
      .map(p => ({
        name: p.name.trim(),
        type: p.type,
        ...(p.description.trim() ? { description: p.description } : {})
      }))
    if (params.length) spec.params = params
    methods[path] = spec
  }

  return JSON.stringify({ folders, vars, methods }, null, 2)
}

function initialIssue(type: string, value: string, allowBlank: boolean): string | null {
  if (value === '' && allowBlank) return null
  if (baseType(type) === 'string') return null
  if (baseType(type) === 'bool') {
    return value === 'true' || value === 'false' ? null : 'Value must be true or false'
  }
  return Number.isFinite(Number(value)) ? null : 'Value must be a number'
}

export function validateNamespaceForm(form: NamespaceForm): FormIssue[] {
  const issues: FormIssue[] = []
  const paths = new Map<string, string>()

  const checkPath = (key: string, raw: string, kind: string) => {
    const path = raw.trim()
    if (!path) {
      issues.push({ key, message: `${kind} path is required` })
      return
    }
    if (path.startsWith('/') || path.endsWith('/') || path.includes('//')) {
      issues.push({ key, message: `${kind} path '${path}' must not start/end with '/' or contain '//'` })
    }
    const previous = paths.get(path)
    if (previous) {
      issues.push({ key, message: `Duplicate path '${path}' (also used by ${previous})` })
    } else {
      paths.set(path, kind.toLowerCase())
    }
  }

  form.folders.forEach((row, i) => checkPath(`f${i}.path`, row.path, 'Folder'))

  form.vars.forEach((row, i) => {
    checkPath(`v${i}.path`, row.path, 'Variable')
    if (!VAR_TYPES.includes(row.type as VarType)) {
      issues.push({ key: `v${i}.type`, message: `Unknown type '${row.type}'` })
    }
    const simulationIssue = validateSim(`v${i}.sim`, row)
    if (simulationIssue) issues.push({ key: `v${i}.sim`, message: simulationIssue })
    const hasSimulation = row.sim.name !== '' || row.sim.raw !== undefined
    if (hasSimulation) {
      // A simulated variable gets its value from the function; the stored initial is a fallback.
      return
    }
    if (isArrayType(row.type)) {
      const raw = row.initial.trim()
      if (raw !== '') {
        let parsed: unknown
        try {
          parsed = JSON.parse(raw)
        } catch {
          issues.push({ key: `v${i}.initial`, message: 'Initial value must be a valid JSON array' })
          parsed = undefined
        }
        if (parsed !== undefined) {
          if (!Array.isArray(parsed)) {
            issues.push({ key: `v${i}.initial`, message: 'Initial value must be a JSON array' })
          } else if (parsed.some(element => !coerceArrayElement(baseType(row.type), element).ok)) {
            issues.push({ key: `v${i}.initial`, message: `Every array element must be a ${baseType(row.type)}` })
          }
        }
      }
    } else {
      const message = initialIssue(row.type, row.initial, true)
      if (message) issues.push({ key: `v${i}.initial`, message })
    }
  })

  form.methods.forEach((row, i) => {
    checkPath(`m${i}.path`, row.path, 'Method')
    const names = new Set<string>()
    row.params.forEach((param, j) => {
      const name = param.name.trim()
      if (!name) {
        issues.push({ key: `m${i}.p${j}.name`, message: 'Parameter name is required' })
      } else if (names.has(name)) {
        issues.push({ key: `m${i}.p${j}.name`, message: `Duplicate parameter '${name}'` })
      } else {
        names.add(name)
      }
      if (!VAR_TYPES.includes(param.type as VarType)) {
        issues.push({ key: `m${i}.p${j}.type`, message: `Unknown type '${param.type}'` })
      }
    })
  })

  return issues
}

/* -------------------------------------------------------------------- alarms */

export type AlarmRow = {
  source: string
  type: string
  highHighLimit: string
  highHighSeverity: string
  highLimit: string
  highSeverity: string
  lowLimit: string
  lowSeverity: string
  lowLowLimit: string
  lowLowSeverity: string
  deadband: string
  highDeadband: string
  lowDeadband: string
}
export type AlarmsForm = AlarmRow[]

const LIMIT_FIELDS = [
  'highHighLimit', 'highLimit', 'lowLimit', 'lowLowLimit'
] as const
const NUMERIC_FIELDS = [
  ...LIMIT_FIELDS, 'deadband', 'highDeadband', 'lowDeadband'
] as const
const SEVERITY_FIELDS = [
  'highHighSeverity', 'highSeverity', 'lowSeverity', 'lowLowSeverity'
] as const

export function parseAlarmsForm(text: string): AlarmsForm {
  const root = parseJsonObject(text)
  return Object.entries(root)
    .filter(([path]) => !path.startsWith('_'))
    .map(([source, rawSpec]) => {
      const spec = asObject(rawSpec)
      const row: AlarmRow = {
        source,
        type: asString(spec.type) || 'exclusive-level',
        highHighLimit: '', highHighSeverity: '', highLimit: '', highSeverity: '',
        lowLimit: '', lowSeverity: '', lowLowLimit: '', lowLowSeverity: '',
        deadband: '', highDeadband: '', lowDeadband: ''
      }
      for (const field of NUMERIC_FIELDS) row[field] = asString(spec[field])
      for (const field of SEVERITY_FIELDS) row[field] = asString(spec[field])
      return row
    })
}

export function serializeAlarmsForm(form: AlarmsForm): string {
  const root: Record<string, unknown> = {}
  for (const row of form) {
    const source = row.source.trim()
    if (!source) continue
    const spec: Record<string, unknown> = { type: row.type || 'exclusive-level' }
    for (const field of NUMERIC_FIELDS) {
      if (row[field].trim() !== '') spec[field] = Number(row[field])
    }
    for (const field of SEVERITY_FIELDS) {
      if (row[field].trim() !== '') spec[field] = Number(row[field])
    }
    root[source] = spec
  }
  return JSON.stringify(root, null, 2)
}

export function validateAlarmsForm(form: AlarmsForm, variablePaths?: string[]): FormIssue[] {
  const issues: FormIssue[] = []
  const seen = new Set<string>()
  form.forEach((row, i) => {
    const source = row.source.trim()
    if (!source) {
      issues.push({ key: `a${i}.source`, message: 'Alarm source is required' })
    } else if (seen.has(source)) {
      issues.push({ key: `a${i}.source`, message: `Duplicate alarm for '${source}'` })
    } else {
      seen.add(source)
      if (variablePaths && variablePaths.length > 0 && !variablePaths.includes(source)) {
        issues.push({ key: `a${i}.source`, message: `'${source}' is not a configured variable` })
      }
    }
    if (row.type !== 'exclusive-level') {
      issues.push({ key: `a${i}.type`, message: `Unsupported alarm type '${row.type}'` })
    }
    for (const field of NUMERIC_FIELDS) {
      const value = row[field].trim()
      if (value !== '' && !Number.isFinite(Number(value))) {
        issues.push({ key: `a${i}.${field}`, message: `${field} must be a number` })
      }
    }
    for (const field of SEVERITY_FIELDS) {
      const value = row[field].trim()
      if (value === '') continue
      const n = Number(value)
      if (!Number.isInteger(n) || n < 0 || n > 1000) {
        issues.push({ key: `a${i}.${field}`, message: `${field} must be an integer 0..1000` })
      }
    }
    if (!LIMIT_FIELDS.some(field => row[field].trim() !== '')) {
      issues.push({ key: `a${i}.source`, message: 'Configure at least one limit' })
    }
  })
  return issues
}

/* ------------------------------------------------------------------ security */

export type UserRow = { name: string; password: string; roles: string }
export type SecurityForm = { policies: string[]; users: UserRow[]; certDir: string }

export function parseSecurityForm(text: string): SecurityForm {
  const root = parseJsonObject(text)
  const policies = Array.isArray(root.policies) ? root.policies.map(asString).filter(Boolean) : []
  const users = Array.isArray(root.users)
    ? root.users.map(rawUser => {
      const user = asObject(rawUser)
      const roles = Array.isArray(user.roles) ? user.roles.map(asString) : []
      return { name: asString(user.name), password: asString(user.password), roles: roles.join(', ') }
    })
    : []
  return {
    policies: policies.length ? policies : ['None'],
    users,
    certDir: asString(root.certDir)
  }
}

export function serializeSecurityForm(form: SecurityForm): string {
  const root: Record<string, unknown> = {
    policies: form.policies,
    users: form.users
      .filter(u => u.name.trim())
      .map(u => ({
        name: u.name.trim(),
        password: u.password,
        roles: u.roles.split(',').map(r => r.trim()).filter(Boolean)
      }))
  }
  if (form.certDir.trim()) root.certDir = form.certDir.trim()
  return JSON.stringify(root, null, 2)
}

export function validateSecurityForm(form: SecurityForm, supported: string[]): FormIssue[] {
  const issues: FormIssue[] = []
  if (form.policies.length === 0) {
    issues.push({ key: 'policies', message: 'Select at least one security policy' })
  }
  for (const policy of form.policies) {
    if (!supported.includes(policy)) {
      issues.push({ key: 'policies', message: `Unsupported security policy '${policy}'` })
    }
  }
  const names = new Set<string>()
  form.users.forEach((row, i) => {
    const name = row.name.trim()
    if (!name) {
      issues.push({ key: `u${i}.name`, message: 'User name is required' })
    } else if (names.has(name)) {
      issues.push({ key: `u${i}.name`, message: `Duplicate user '${name}'` })
    } else {
      names.add(name)
    }
    if (!row.password) {
      issues.push({ key: `u${i}.password`, message: 'Password is required for username auth' })
    }
  })
  return issues
}

/* -------------------------------------------------------------------- client */

export type ClientForm = {
  securityPolicy: string
  username: string
  password: string
  requestTimeoutMs: string
  /** Keys the editor does not surface (e.g. hideRefreshEvents), preserved on save. */
  extra: Record<string, unknown>
}

const CLIENT_KEYS: Record<string, true> = {
  securityPolicy: true, username: true, password: true, requestTimeoutMs: true
}

export function parseClientForm(text: string): ClientForm {
  const root = parseJsonObject(text)
  const extra: Record<string, unknown> = {}
  for (const [key, value] of Object.entries(root)) {
    if (!CLIENT_KEYS[key]) extra[key] = value
  }
  return {
    securityPolicy: asString(root.securityPolicy) || 'None',
    username: asString(root.username),
    password: asString(root.password),
    requestTimeoutMs: asString(root.requestTimeoutMs),
    extra
  }
}

export function serializeClientForm(form: ClientForm): string {
  const root: Record<string, unknown> = { ...form.extra, securityPolicy: form.securityPolicy }
  if (form.username.trim()) {
    root.username = form.username.trim()
    root.password = form.password
  }
  if (form.requestTimeoutMs.trim()) root.requestTimeoutMs = Number(form.requestTimeoutMs)
  return JSON.stringify(root, null, 2)
}

export function validateClientForm(form: ClientForm, supported: string[]): FormIssue[] {
  const issues: FormIssue[] = []
  if (!supported.includes(form.securityPolicy)) {
    issues.push({ key: 'securityPolicy', message: `Unsupported security policy '${form.securityPolicy}'` })
  }
  if (form.username.trim() && !form.password) {
    issues.push({ key: 'password', message: 'Password is required when a username is set' })
  }
  const timeout = form.requestTimeoutMs.trim()
  if (timeout !== '') {
    const n = Number(timeout)
    if (!Number.isInteger(n) || n < 100 || n > 600000) {
      issues.push({ key: 'requestTimeoutMs', message: 'Request timeout must be 100..600000 ms' })
    }
  }
  return issues
}
