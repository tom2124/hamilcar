import { Fragment, useEffect, useState, useCallback, useRef } from 'react'
import { get, post, put, del } from './api'
import { useToast } from './toast'
import ClientConfigEditor from './forms/ClientConfigEditor'
import { Modal } from './Modal'
import { copyText } from './clipboard'
import { SUPPORTED_POLICIES_FALLBACK, parseClientForm, validateClientForm } from './forms/model'

type Client = { name: string; endpoint: string; config: string; status: string; lastError: string | null; managed?: boolean }
type BrowseRow = { browseName: string; nodeId: string; nodeClass: string; dataType?: string; hasChildren?: string; eventNotifier?: string }

function StatusBadge({ status }: { status: string }) {
  const kind = status === 'running' ? 'ok' : status === 'error' ? 'err' : status === 'reconnecting' ? 'warn' : status === 'connecting' ? 'info' : 'neutral'
  return <span className={`badge ${kind}`}><span className="dot" />{status}</span>
}

type TreeNode = { name: string; nodeId: string; nodeClass: string; parentId?: string; dataType?: string; eventNotifier?: string; children?: TreeNode[]; loaded?: boolean; expanded?: boolean; loading?: boolean; hasChildren?: boolean }

type SelectedNode = { nodeId: string; nodeClass: string; parentId?: string }

function BrowseTree({ clientName, onRead, onWrite, onSubscribe, onInvoke, onEvents }: {
  clientName: string
  onRead: (nodeId: string) => void
  onWrite: (nodeId: string) => void
  onSubscribe: (nodeId: string) => void
  onInvoke: (node: SelectedNode) => void
  onEvents: (nodeId: string) => void
}) {
  const [roots, setRoots] = useState<TreeNode[]>([])
  const [loading, setLoading] = useState(false)
  const [filter, setFilter] = useState('')
  const [selected, setSelected] = useState<TreeNode | null>(null)
  const { push } = useToast()
  const pushRef = useRef(push)
  pushRef.current = push

  const loadRoot = useCallback(async () => {
    setLoading(true)
    try {
      const r = await get<BrowseRow[]>(`/api/clients/${encodeURIComponent(clientName)}/browse`)
      setRoots(r.map(x => ({ name: x.browseName, nodeId: x.nodeId, nodeClass: x.nodeClass, parentId: 'i=85', dataType: x.dataType, eventNotifier: x.eventNotifier, hasChildren: x.hasChildren === undefined ? undefined : x.hasChildren === 'true', children: [], loaded: false, expanded: false })))
      setSelected(null)
    } catch (e: any) { pushRef.current('Browse failed: ' + String(e), 'err') }
    finally { setLoading(false) }
  }, [clientName])

  useEffect(() => { loadRoot() }, [loadRoot])

  const toggle = async (node: TreeNode) => {
    if (node.expanded) { node.expanded = false; setRoots([...roots]); return }
    if (!node.loaded) {
      node.loading = true; setRoots([...roots])
      try {
        const r = await get<BrowseRow[]>(`/api/clients/${encodeURIComponent(clientName)}/browse?nodeId=${encodeURIComponent(node.nodeId)}`)
        node.children = r.map(x => ({ name: x.browseName, nodeId: x.nodeId, nodeClass: x.nodeClass, parentId: node.nodeId, dataType: x.dataType, hasChildren: x.hasChildren === undefined ? undefined : x.hasChildren === 'true', loaded: false, expanded: false }))
        node.loaded = true
        node.hasChildren = (node.children?.length ?? 0) > 0
      } catch (e: any) { pushRef.current('Browse failed: ' + String(e), 'err'); node.children = []; node.hasChildren = false }
      finally { node.loading = false }
    }
    node.expanded = true
    setRoots([...roots])
  }

  const query = filter.trim().toLowerCase()
  // Filter loaded nodes only: matching nodes stay visible together with their ancestors.
  const matches = (node: TreeNode): boolean => {
    if (!query) return true
    if (node.name.toLowerCase().includes(query) || node.nodeId.toLowerCase().includes(query)) return true
    return (node.children ?? []).some(matches)
  }

  const copySelectedId = async () => {
    if (!selected) return
    if (await copyText(selected.nodeId)) push('Node id copied', 'ok')
    else push('Copy blocked by the browser', 'err')
  }

  const action = (label: string, title: string, onClick: () => void, muted = false) => (
    <button className={muted ? 'tree-action muted' : 'tree-action'} title={title}
      onClick={event => { event.stopPropagation(); onClick() }}>{label}</button>
  )

  const renderNode = (node: TreeNode, depth: number): JSX.Element => {
    // hasChildren is probed by the backend (ground truth); the node-class check is only a
    // fallback for when the probe failed and the flag is absent.
    const expandable = node.hasChildren ?? (node.nodeClass === 'Object' || node.nodeClass === 'Folder' || node.nodeClass === 'ObjectType' || node.nodeClass === 'Method')
    // Any Object/View may be a notifier: EventNotifier is advisory (some servers emit
    // from nodes that report 0), so [E] is offered and the server's answer is shown.
    const eventCandidate = node.nodeClass === 'Object' || node.nodeClass === 'View'
    const advertisesEvents = ((Number(node.eventNotifier ?? 0)) & 0x01) !== 0
    const children = (node.children ?? []).filter(matches)
    // While filtering, matching subtrees are shown expanded.
    const expanded = query ? children.length > 0 : node.expanded
    return (
      <div key={node.nodeId}>
        <div className={selected?.nodeId === node.nodeId ? 'tree-row selected' : 'tree-row'}
          style={{ paddingLeft: depth * 14 + 4 }}
          onClick={() => setSelected(node)}>
          {expandable ? (
            <span className="tree-toggle" onClick={e => { e.stopPropagation(); toggle(node) }}>
              {node.loading ? '…' : expanded ? '▾' : '▸'}
            </span>
          ) : (
            <span className="tree-toggle" />
          )}
          <span className="tree-name" title={`${node.name} (${node.nodeClass})\n${node.nodeId}`}>{node.name}</span>
          {node.nodeClass === 'Variable' && node.dataType && (
            <span className="tree-type">{node.dataType}</span>
          )}
          <span className="tree-actions">
            {eventCandidate && action('[E]',
              advertisesEvents
                ? 'Subscribe to events from this notifier'
                : 'EventNotifier=0: this node does not advertise events. Some servers still deliver them; others reject the subscription and show the error.',
              () => onEvents(node.nodeId), !advertisesEvents)}
            {node.nodeClass === 'Method' && action('[I]', 'Invoke this method',
              () => onInvoke({ nodeId: node.nodeId, nodeClass: node.nodeClass, parentId: node.parentId }))}
            {node.nodeClass === 'Variable' && <>
              {action('[R]', 'Read this node', () => onRead(node.nodeId))}
              {action('[W]', 'Write to this node', () => onWrite(node.nodeId))}
              {action('[S]', 'Subscribe to this node', () => onSubscribe(node.nodeId))}
            </>}
          </span>
        </div>
        {expanded && children.map(c => renderNode(c, depth + 1))}
      </div>
    )
  }

  return (
    <div className="browser-body">
      <div className="browser-toolbar">
        <input placeholder="Filter loaded nodes" value={filter} onChange={e => setFilter(e.target.value)} />
        <button className="small" onClick={loadRoot} title="Reload the root folder">↻</button>
        {loading && <span style={{ color: 'var(--muted)', fontSize: 12 }}>Loading…</span>}
      </div>
      <div className="browser-tree">
        {roots.length === 0 && !loading && <div style={{ color: 'var(--muted)', fontSize: 13 }}>No nodes found.</div>}
        {roots.filter(matches).map(n => renderNode(n, 0))}
      </div>
      <div className="browser-legend"
        title="Dimmed [E]: the node reports EventNotifier=0; the server may still accept the subscription and will say so.">
        [R] read · [W] write · [S] subscribe · [E] events · [I] invoke
      </div>
      <div className="tree-footer">
        <span className="tree-footer-id" title={selected?.nodeId ?? ''}>
          {selected ? selected.nodeId : 'Click a row to select it'}
        </span>
        <button className="small" disabled={!selected} onClick={copySelectedId}>Copy id</button>
      </div>
    </div>
  )
}




type SubscriptionRow = { nodeId: string; publishingIntervalMs: string; latestValue: string }
type DeclaredEventType = { nodeId: string; browseName: string }
type EventSubscriptionRow = {
  notifierNodeId: string
  publishingIntervalMs: number
  eventCount: number
  declaredEventTypes?: DeclaredEventType[]
}
type ClientEventRow = {
  sequence: number
  receivedAt: string
  notifierNodeId: string
  eventId?: string | null
  eventType?: string | null
  sourceNode?: string | null
  sourceName?: string | null
  time?: string | null
  severity: number
  message?: string | null
  conditionName?: string | null
  active?: boolean | null
  activeText?: string | null
  acked?: boolean | null
  ackedText?: string | null
  retain?: boolean | null
}
type ClientEventBatch = { events: ClientEventRow[]; cursor: number; dropped: number }
const REFRESH_EVENT_TYPES = new Set(['i=2787', 'i=2788', 'i=2789'])
const hidesRefreshByDefault = (config: string): boolean => {
  try {
    const root = JSON.parse(config)
    return root?.hideRefreshEvents !== false
  } catch {
    return true
  }
}
const subscriptionGrid = {
  display: 'grid',
  gridTemplateColumns: 'minmax(0, 2fr) 110px minmax(0, 2fr) 90px',
  alignItems: 'start',
  fontSize: 13
} as const
const subscriptionHead = { padding: '0.25rem 0.4rem', color: 'var(--muted)' } as const
const subscriptionCell = {
  padding: '0.3rem 0.4rem',
  minWidth: 0,
  overflowWrap: 'anywhere',
  wordBreak: 'break-word'
} as const
type ClientLog = { id: number; level: string; message: string; createdAt: string }

function ClientLogPanel({ clientName }: { clientName: string }) {
  const [entries, setEntries] = useState<ClientLog[]>([])
  const offsetRef = useRef(0)

  useEffect(() => {
    let live = true
    offsetRef.current = 0
    setEntries([])
    const load = async () => {
      try {
        const rows = await get<ClientLog[]>(
          `/api/logs?target=${encodeURIComponent(`client/${clientName}`)}&offset=${offsetRef.current}`
        )
        if (live && rows.length > 0) {
          offsetRef.current = rows[rows.length - 1].id
          setEntries(prev => [...prev, ...rows].slice(-1000))
        }
      } catch {}
    }
    load()
    const timer = setInterval(load, 1000)
    return () => { live = false; clearInterval(timer) }
  }, [clientName])

  const levelColor = (level: string) =>
    level === 'error' ? 'var(--danger)' : level === 'warn' ? 'var(--warning)' : 'var(--success)'

  return (
    <div style={{
      position: 'fixed', left: 220, right: 0, bottom: 0, height: 220, zIndex: 500,
      background: 'var(--surface)', borderTop: '1px solid var(--border)',
      display: 'flex', flexDirection: 'column',
      boxShadow: '0 -6px 18px rgba(15, 23, 42, .08)'
    }}>
      <div className="row" style={{ padding: '0.35rem 1rem', borderBottom: '1px solid var(--border)' }}>
        <strong style={{ fontSize: 13 }}>Client log</strong>
        <span style={{ color: 'var(--muted)', fontSize: 12 }}>client/{clientName}</span>
        <div className="spacer" />
        <button className="small" onClick={() => setEntries([])}>Clear view</button>
      </div>
      <div style={{
        flex: 1, overflow: 'auto', padding: '0.4rem 1rem',
        fontFamily: 'ui-monospace, monospace', fontSize: 12, lineHeight: 1.55
      }}>
        {[...entries].reverse().map(entry => (
          <div key={entry.id}>
            <span style={{ color: '#94a3b8' }}>{new Date(entry.createdAt).toLocaleTimeString()} </span>
            <span style={{ color: levelColor(entry.level), fontWeight: 600 }}>{entry.level.toUpperCase()} </span>
            <span>{entry.message}</span>
          </div>
        ))}
        {entries.length === 0 && <span style={{ color: 'var(--muted)' }}>No log entries yet.</span>}
      </div>
    </div>
  )
}

type MethodArg = { name: string; dataType: string; valueRank: string; description: string }
const NUMERIC_TYPES = ['SByte', 'Byte', 'Int16', 'UInt16', 'Int32', 'UInt32', 'Int64', 'UInt64', 'Float', 'Double']

function MethodInvoker({ clientName, methodNodeId, objectNodeId }: {
  clientName: string
  methodNodeId: string
  objectNodeId: string
}) {
  const [signature, setSignature] = useState<MethodArg[] | null>(null)
  const [values, setValues] = useState<string[]>([])
  const [outputs, setOutputs] = useState<string[] | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const { push } = useToast()

  useEffect(() => {
    let live = true
    setSignature(null); setValues([]); setOutputs(null); setError('')
    get<MethodArg[]>(`/api/clients/${encodeURIComponent(clientName)}/method?methodNodeId=${encodeURIComponent(methodNodeId)}`)
      .then(sig => {
        if (live) {
          setSignature(sig)
          setValues(sig.map(arg => arg.dataType === 'Boolean' ? 'false' : ''))
        }
      })
      .catch(e => { if (live) setError(String(e)) })
    return () => { live = false }
  }, [clientName, methodNodeId])

  const parseArgument = (arg: MethodArg, raw: string): unknown => {
    if (arg.dataType.endsWith('[]')) {
      let parsed: unknown
      try { parsed = JSON.parse(raw) } catch { throw new Error(`${arg.name}: enter a JSON array`) }
      if (!Array.isArray(parsed)) throw new Error(`${arg.name}: enter a JSON array`)
      return parsed
    }
    if (arg.dataType === 'Boolean') {
      if (raw !== 'true' && raw !== 'false') throw new Error(`${arg.name}: select true or false`)
      return raw === 'true'
    }
    if (NUMERIC_TYPES.includes(arg.dataType)) {
      if (raw.trim() === '') throw new Error(`${arg.name}: enter a number`)
      const value = Number(raw)
      if (!Number.isFinite(value)) throw new Error(`${arg.name}: enter a number`)
      return value
    }
    return raw
  }

  const invoke = async () => {
    if (!signature) return
    setBusy(true); setError(''); setOutputs(null)
    try {
      const args = signature.map((arg, i) => parseArgument(arg, values[i] ?? ''))
      const result = await post<{ outputs: string[] }>(
        `/api/clients/${encodeURIComponent(clientName)}/call?objectNodeId=${encodeURIComponent(objectNodeId)}&methodNodeId=${encodeURIComponent(methodNodeId)}`,
        { args }
      )
      setOutputs(result.outputs)
    } catch (e) {
      setError(String(e))
      push('Invoke failed: ' + String(e), 'err')
    } finally {
      setBusy(false)
    }
  }

  if (!signature) {
    return <div className="error-box">{error || 'Loading method signature…'}</div>
  }

  const editor = (arg: MethodArg, index: number) => {
    if (arg.dataType.endsWith('[]')) {
      return <input placeholder={arg.dataType === 'String[]' ? '["a", "b"]' : '[1, 2, 3]'}
        value={values[index] ?? ''}
        onChange={e => setValues(v => v.map((x, i) => i === index ? e.target.value : x))} />
    }
    if (arg.dataType === 'Boolean') {
      return <select value={values[index] ?? 'false'}
        onChange={e => setValues(v => v.map((x, i) => i === index ? e.target.value : x))}>
        <option value="false">false</option>
        <option value="true">true</option>
      </select>
    }
    return <input type={NUMERIC_TYPES.includes(arg.dataType) ? 'number' : 'text'}
      value={values[index] ?? ''}
      onChange={e => setValues(v => v.map((x, i) => i === index ? e.target.value : x))} />
  }

  return (
    <div className="col">
      {signature.length > 0 && (
        <div className="grid-2">
          {signature.map((arg, i) => (
            <div className="field" key={arg.name}>
              <label>{arg.name} <span style={{ color: 'var(--muted)', fontWeight: 400 }}>{arg.dataType}</span></label>
              {editor(arg, i)}
              {arg.description && <span style={{ color: 'var(--muted)', fontSize: 12 }}>{arg.description}</span>}
            </div>
          ))}
        </div>
      )}
      {signature.length === 0 && <div style={{ color: 'var(--muted)', fontSize: 13 }}>This method declares no input arguments.</div>}
      <div className="row">
        <button className="primary" onClick={invoke} disabled={busy}>Invoke</button>
        {busy && <span style={{ color: 'var(--muted)', fontSize: 12 }}>Calling…</span>}
      </div>
      {error && <div className="error-box">{error}</div>}
      {outputs && (
        <div className="field">
          <label>Outputs</label>
          <pre className="code">{outputs.length > 0 ? outputs.map((o, i) => `[${i}] ${o}`).join('\n') : '(no outputs)'}</pre>
        </div>
      )}
    </div>
  )
}

export default function ClientsPanel() {
  const [clients, setClients] = useState<Client[]>([])
  const [selected, setSelected] = useState<string | null>(null)
  const { push } = useToast()

  const [newName, setNewName] = useState('')
  const [newEndpoint, setNewEndpoint] = useState('')
  const [newConfig, setNewConfig] = useState('{"securityPolicy":"None"}')
  const [policies, setPolicies] = useState<string[]>(SUPPORTED_POLICIES_FALLBACK)

  const [writeTarget, setWriteTarget] = useState<string | null>(null)
  const [writeDraft, setWriteDraft] = useState('')
  const [subscribeTarget, setSubscribeTarget] = useState<string | null>(null)
  const [intervalDraft, setIntervalDraft] = useState('1000')
  const [subscriptions, setSubscriptions] = useState<SubscriptionRow[]>([])
  const [eventSubscriptions, setEventSubscriptions] = useState<EventSubscriptionRow[]>([])
  const [events, setEvents] = useState<ClientEventRow[]>([])
  const [eventDropped, setEventDropped] = useState(0)
  const [eventSubscribeTarget, setEventSubscribeTarget] = useState<string | null>(null)
  const [eventIntervalDraft, setEventIntervalDraft] = useState('1000')
  const [eventsPaused, setEventsPaused] = useState(false)
  const [eventTypeFilter, setEventTypeFilter] = useState('')
  const [eventNotifierFilter, setEventNotifierFilter] = useState('')
  const [eventSeverityFilter, setEventSeverityFilter] = useState('0')
  const [eventSearch, setEventSearch] = useState('')
  const [alarmsOnly, setAlarmsOnly] = useState(false)
  const [hideRefreshEvents, setHideRefreshEvents] = useState(true)
  const eventCursor = useRef(0)
  const [invokeTarget, setInvokeTarget] = useState<SelectedNode | null>(null)
  const [createOpen, setCreateOpen] = useState(false)
  const [editTarget, setEditTarget] = useState<Client | null>(null)
  const [editEndpoint, setEditEndpoint] = useState('')
  const [editConfig, setEditConfig] = useState('{}')

  const load = async () => {
    try { setClients(await get<Client[]>('/api/clients')) } catch (e: any) { push(String(e), 'err') }
  }
  useEffect(() => { load(); const t = setInterval(load, 2000); return () => clearInterval(t) }, [])
  useEffect(() => { get<string[]>('/api/server/policies').then(setPolicies).catch(() => {}) }, [])

  useEffect(() => {
    if (selected == null) { setSubscriptions([]); setEventSubscriptions([]); return }
    let live = true
    const loadSubscriptions = async () => {
      try {
        const rows = await get<SubscriptionRow[]>(`/api/clients/${encodeURIComponent(selected)}/subscriptions`)
        if (live) setSubscriptions(rows)
      } catch {}
    }
    const loadEventSubscriptions = async () => {
      try {
        const rows = await get<EventSubscriptionRow[]>(`/api/clients/${encodeURIComponent(selected)}/event-subscriptions`)
        if (live) setEventSubscriptions(rows)
      } catch {}
    }
    loadSubscriptions()
    loadEventSubscriptions()
    const timer = setInterval(() => { loadSubscriptions(); loadEventSubscriptions() }, 1000)
    return () => { live = false; clearInterval(timer) }
  }, [selected])

  useEffect(() => {
    const client = clients.find(c => c.name === selected)
    if (client) setHideRefreshEvents(hidesRefreshByDefault(client.config))
  }, [selected, clients])

  useEffect(() => {
    eventCursor.current = 0
    setEvents([])
    setEventDropped(0)
    setEventTypeFilter('')
    setEventNotifierFilter('')
    setEventSeverityFilter('0')
    setEventSearch('')
    setAlarmsOnly(false)
    setEventsPaused(false)
  }, [selected])

  useEffect(() => {
    if (selected == null || eventsPaused) return
    let live = true
    const load = async () => {
      try {
        const batch = await get<ClientEventBatch>(
          `/api/clients/${encodeURIComponent(selected)}/events?since=${eventCursor.current}&limit=200`
        )
        if (!live) return
        if (batch.events.length > 0) {
          eventCursor.current = batch.cursor
          setEvents(prev => [...prev, ...batch.events].slice(-1000))
        }
        setEventDropped(batch.dropped)
      } catch {}
    }
    load()
    const timer = setInterval(load, 1000)
    return () => { live = false; clearInterval(timer) }
  }, [selected, eventsPaused])

  const create = async () => {
    if (!newName.trim() || !newEndpoint.trim()) {
      push('Name and endpoint are required', 'err')
      return
    }
    let config: unknown
    try {
      config = JSON.parse(newConfig)
    } catch {
      push('Config is not valid JSON', 'err')
      return
    }
    const issues = validateClientForm(parseClientForm(newConfig), policies)
    if (issues.length > 0) {
      push(issues[0].message, 'err')
      return
    }
    try {
      const created = await post<Client>('/api/clients', { name: newName.trim(), endpoint: newEndpoint.trim(), config })
      push(`Client "${newName}" created`, 'ok')
      setCreateOpen(false)
      setSelected(created.name)
      setNewName(''); setNewEndpoint(''); setNewConfig('{"securityPolicy":"None"}')
      await load()
    } catch (e: any) { push('Create failed: ' + String(e), 'err') }
  }
  const connect = async (name: string) => {
    try {
      const r = await post<{ ok: boolean; reason?: string }>(`/api/clients/${encodeURIComponent(name)}/connect`)
      if (r.ok) push('Connected', 'ok')
      else push('Connect failed: ' + (r.reason || 'unknown'), 'err')
      await load()
    } catch (e: any) { push('Connect failed: ' + String(e), 'err'); await load() }
  }
  const disconnect = async (name: string) => {
    try { await post(`/api/clients/${encodeURIComponent(name)}/disconnect`); await load() }
    catch (e: any) { push(String(e), 'err') }
  }
  const removeClient = async (name: string) => {
    if (!confirm(`Delete client "${name}"? This cannot be undone.`)) return
    try { await del(`/api/clients/${encodeURIComponent(name)}`); push('Client deleted', 'info'); if (selected === name) setSelected(null); await load() }
    catch (e: any) { push('Delete failed: ' + String(e), 'err') }
  }

  const openEdit = (client: Client) => {
    setEditTarget(client)
    setEditEndpoint(client.endpoint)
    setEditConfig(client.config)
  }
  const saveEdit = async () => {
    if (!editTarget) return
    if (!editEndpoint.trim()) {
      push('Endpoint is required', 'err')
      return
    }
    let config: unknown
    try {
      config = JSON.parse(editConfig)
    } catch {
      push('Config is not valid JSON', 'err')
      return
    }
    const issues = validateClientForm(parseClientForm(editConfig), policies)
    if (issues.length > 0) {
      push(issues[0].message, 'err')
      return
    }
    try {
      await put(`/api/clients/${encodeURIComponent(editTarget.name)}`, {
        endpoint: editEndpoint.trim(), config
      })
      push('Client updated', 'ok')
      setEditTarget(null)
      await load()
    } catch (e) {
      push('Update failed: ' + String(e), 'err')
    }
  }

  const sel = clients.find(c => c.name === selected)

  const readNodeNow = async (nodeId: string) => {
    if (!sel) return
    try { await get(`/api/clients/${encodeURIComponent(sel.name)}/read?nodeId=${encodeURIComponent(nodeId)}`) }
    catch (e: any) { push('Read failed: ' + String(e), 'err') }
  }

  const openWrite = (nodeId: string) => {
    setWriteTarget(nodeId)
    setWriteDraft('')
  }

  const submitWrite = async () => {
    if (!sel || !writeTarget) return
    try {
      await post(`/api/clients/${encodeURIComponent(sel.name)}/write`, { nodeId: writeTarget, value: writeDraft })
      setWriteTarget(null)
    } catch (e: any) {
      push('Write failed: ' + String(e), 'err')
    }
  }

  const openSubscribe = (nodeId: string) => {
    setSubscribeTarget(nodeId)
    setIntervalDraft('1000')
  }

  const submitSubscribe = async () => {
    if (!sel || !subscribeTarget) return
    const interval = Number(intervalDraft)
    if (!Number.isInteger(interval) || interval < 100) {
      push('Publishing interval must be an integer >= 100 ms', 'err')
      return
    }
    try {
      await post(`/api/clients/${encodeURIComponent(sel.name)}/subscribe`,
        { nodeId: subscribeTarget, publishingIntervalMs: interval })
      setSubscribeTarget(null)
    } catch (e: any) {
      push('Subscribe failed: ' + String(e), 'err')
    }
  }

  const removeSubscription = async (nodeId: string) => {
    if (!sel) return
    try {
      await del(`/api/clients/${encodeURIComponent(sel.name)}/subscribe?nodeId=${encodeURIComponent(nodeId)}`)
      setSubscriptions(prev => prev.filter(sub => sub.nodeId !== nodeId))
    } catch (e: any) {
      push('Unsubscribe failed: ' + String(e), 'err')
    }
  }

  const openEventSubscribe = (nodeId: string) => {
    setEventSubscribeTarget(nodeId)
    setEventIntervalDraft('1000')
  }

  const refreshEventSubscriptions = async () => {
    if (!sel) return
    try {
      setEventSubscriptions(await get<EventSubscriptionRow[]>(
        `/api/clients/${encodeURIComponent(sel.name)}/event-subscriptions`
      ))
    } catch {}
  }

  const submitEventSubscribe = async () => {
    if (!sel || !eventSubscribeTarget) return
    const interval = Number(eventIntervalDraft)
    if (!Number.isInteger(interval) || interval < 100) {
      push('Publishing interval must be an integer >= 100 ms', 'err')
      return
    }
    try {
      await post(`/api/clients/${encodeURIComponent(sel.name)}/event-subscribe`,
        { notifierNodeId: eventSubscribeTarget, publishingIntervalMs: interval })
      setEventNotifierFilter(eventSubscribeTarget)
      setEventSubscribeTarget(null)
      setEventTypeFilter('')
      await refreshEventSubscriptions()
    } catch (e: any) {
      push('Event subscribe failed: ' + String(e), 'err')
    }
  }

  const removeEventSubscription = async (notifierNodeId: string) => {
    if (!sel) return
    try {
      await del(`/api/clients/${encodeURIComponent(sel.name)}/event-subscribe?notifierNodeId=${encodeURIComponent(notifierNodeId)}`)
      if (eventNotifierFilter === notifierNodeId) setEventNotifierFilter('')
      await refreshEventSubscriptions()
    } catch (e: any) {
      push('Remove event subscription failed: ' + String(e), 'err')
    }
  }

  const toggleHideRefreshEvents = async (checked: boolean) => {
    if (!sel) return
    setHideRefreshEvents(checked)
    try {
      const updated = await put<Client>(
        `/api/clients/${encodeURIComponent(sel.name)}/event-preferences`,
        { hideRefreshEvents: checked }
      )
      setClients(prev => prev.map(c => c.name === sel.name ? { ...c, config: updated.config } : c))
    } catch (e: any) {
      setHideRefreshEvents(!checked)
      push('Save event preference failed: ' + String(e), 'err')
    }
  }

  const clearEventView = async () => {
    if (!sel) return
    try { await del(`/api/clients/${encodeURIComponent(sel.name)}/events`) } catch {}
    eventCursor.current = 0
    setEvents([])
    setEventDropped(0)
  }

  const declaredEventTypeNames = new Map<string, string>()
  for (const subscription of eventSubscriptions) {
    for (const type of subscription.declaredEventTypes ?? []) {
      declaredEventTypeNames.set(type.nodeId, type.browseName)
    }
  }
  for (const event of events) {
    if (event.eventType && !declaredEventTypeNames.has(event.eventType)) {
      declaredEventTypeNames.set(event.eventType, event.eventType)
    }
  }
  const eventTypeChoices = [...declaredEventTypeNames.entries()].sort((a, b) => a[1].localeCompare(b[1]))
  const eventTypeLabel = (nodeId?: string | null) =>
    nodeId ? (declaredEventTypeNames.get(nodeId) ?? nodeId) : '—'
  const minSeverity = Number(eventSeverityFilter) || 0
  const normalizedSearch = eventSearch.trim().toLowerCase()
  const visibleEvents = events.filter(event => {
    if (event.severity < minSeverity) return false
    if (eventTypeFilter && event.eventType !== eventTypeFilter) return false
    if (eventNotifierFilter && event.notifierNodeId !== eventNotifierFilter) return false
    if (hideRefreshEvents && event.eventType && REFRESH_EVENT_TYPES.has(event.eventType)) return false
    if (alarmsOnly && !(event.conditionName || event.activeText || event.ackedText || event.active != null || event.acked != null)) return false
    if (normalizedSearch) {
      const haystack = [event.message, event.conditionName, event.sourceName, event.sourceNode, event.eventType]
        .filter(Boolean).join(' ').toLowerCase()
      if (!haystack.includes(normalizedSearch)) return false
    }
    return true
  }).slice().reverse()

  const severityClass = (severity: number) =>
    severity >= 800 ? 'err' : severity >= 600 ? 'warn' : severity >= 400 ? 'info' : 'neutral'
  const severityText = (severity: number) =>
    severity >= 800 ? 'critical' : severity >= 600 ? 'high' : severity >= 400 ? 'medium' : severity > 0 ? 'low' : 'info'

  return (
    <div className={sel ? 'clients-page with-log' : 'col'}>
      <header className="row">
        <div>
          <h1>Clients</h1>
          {!sel && (
            <p style={{ color: 'var(--muted)', margin: '0.25rem 0 0', fontSize: 14 }}>
              Connect embedded Milo clients to OPC-UA servers.
            </p>
          )}
        </div>
        <div className="spacer" />
        <span className="badge neutral">{clients.length} client{clients.length !== 1 ? 's' : ''}</span>
      </header>

      <div className="card" style={{ padding: '0.5rem 0.6rem' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 6, overflowX: 'auto', whiteSpace: 'nowrap' }}>
          {clients.map(c => (
            <button key={c.name}
              onClick={() => { setSelected(c.name) }}
              className={selected === c.name ? 'primary' : ''}
              title={c.endpoint}
              style={{ display: 'flex', alignItems: 'center', gap: 8, whiteSpace: 'nowrap' }}>
              {c.name} <StatusBadge status={c.status} />
            </button>
          ))}
          <button onClick={() => setCreateOpen(true)} style={{ whiteSpace: 'nowrap' }}>+ New client</button>
        </div>
      </div>

      {!sel && (
        <div className="card" style={{ color: 'var(--muted)' }}>
          {clients.length === 0
            ? 'No clients yet. Add one to get started.'
            : 'Select a client tab to view it.'}
        </div>
      )}

      {sel && (
        <div className="card client-bar">
          <div className="row">
            <h2>{sel.name}</h2>
            <StatusBadge status={sel.status} />
            {sel.managed && (
              <span className="badge info" title="Follows the embedded server: name, endpoint and security are managed automatically">managed</span>
            )}
            <span className="client-endpoint">{sel.endpoint}</span>
            <div className="spacer" />
            {sel.managed ? (
              <span style={{ color: 'var(--muted)', fontSize: 12 }}>Connects and disconnects with the server</span>
            ) : (
              <>
                <button className="primary" onClick={() => connect(sel.name)} disabled={sel.status === 'running' || sel.status === 'reconnecting' || sel.status === 'connecting'}>Connect</button>
                <button onClick={() => disconnect(sel.name)} disabled={sel.status === 'stopped' || sel.status === 'created' || sel.status === 'error'}>Disconnect</button>
                <button
                  onClick={() => openEdit(sel)}
                  disabled={sel.status === 'running' || sel.status === 'reconnecting' || sel.status === 'connecting'}
                  title={sel.status === 'running' || sel.status === 'reconnecting' || sel.status === 'connecting'
                    ? 'Disconnect to edit the connection settings'
                    : 'Edit endpoint and connection config'}
                >✎ Edit</button>
                <button className="danger" onClick={() => removeClient(sel.name)}>🗑 Delete</button>
              </>
            )}
          </div>
          {sel.lastError && <div className="error-box" style={{ marginTop: '0.5rem' }}>⚠ {sel.lastError}</div>}
        </div>
      )}

      {sel && (
        <div className="client-split">
          <aside className="card browser-pane">
            <div className="row">
              <h3>Browse</h3>
              <div className="spacer" />
              <span style={{ color: 'var(--muted)', fontSize: 11 }} title={sel.endpoint}>{sel.name}</span>
            </div>
            {sel.status === 'running' || sel.status === 'reconnecting' ? (
              <BrowseTree clientName={sel.name}
                onRead={readNodeNow}
                onWrite={openWrite}
                onSubscribe={openSubscribe}
                onInvoke={setInvokeTarget}
                onEvents={openEventSubscribe} />
            ) : (
              <div className="warn-box">Connect the client to browse its address space.</div>
            )}
          </aside>
          <div className="details-pane">
          <div className="card">
            <h3 style={{ marginBottom: '0.5rem' }}>Subscriptions</h3>
            {subscriptions.length === 0 ? (
              <div style={{ color: 'var(--muted)', fontSize: 13 }}>No subscriptions. Use [S] on a node.</div>
            ) : (
              <div style={subscriptionGrid}>
                <div style={subscriptionHead}>Node</div>
                <div style={subscriptionHead}>Interval</div>
                <div style={subscriptionHead}>Latest</div>
                <div />
                {subscriptions.map(sub => (
                  <Fragment key={sub.nodeId}>
                    <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', fontFamily: 'monospace' }}>{sub.nodeId}</div>
                    <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', whiteSpace: 'nowrap' }}>{sub.publishingIntervalMs} ms</div>
                    <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', fontFamily: 'monospace' }}>{sub.latestValue || '—'}</div>
                    <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', textAlign: 'right' }}>
                      <button className="small danger" onClick={() => removeSubscription(sub.nodeId)}>Delete</button>
                    </div>
                  </Fragment>
                ))}
              </div>
            )}
          </div>

          <div className="card">
            <h3 style={{ marginBottom: '0.5rem' }}>Event subscriptions</h3>
            {eventSubscriptions.length === 0 ? (
              <div style={{ color: 'var(--muted)', fontSize: 13 }}>
                No event subscriptions. Use [E] on an Object that advertises events.
              </div>
            ) : (
              <div style={{ overflowX: 'auto' }}>
                <div style={{
                  display: 'grid',
                  gridTemplateColumns: 'minmax(0, 2fr) 100px 80px minmax(140px, 2fr) 80px',
                  alignItems: 'start', fontSize: 13, minWidth: 620
                }}>
                  <div style={subscriptionHead}>Notifier</div>
                  <div style={subscriptionHead}>Interval</div>
                  <div style={subscriptionHead}>Received</div>
                  <div style={subscriptionHead}>Declared event types</div>
                  <div />
                  {eventSubscriptions.map(sub => (
                    <Fragment key={sub.notifierNodeId}>
                      <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', fontFamily: 'monospace' }}>{sub.notifierNodeId}</div>
                      <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', whiteSpace: 'nowrap' }}>{sub.publishingIntervalMs} ms</div>
                      <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)' }}>{sub.eventCount}</div>
                      <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', color: 'var(--muted)' }}>
                        {sub.declaredEventTypes?.length
                          ? sub.declaredEventTypes.map(t => t.browseName).join(', ')
                          : '—'}
                      </div>
                      <div style={{ ...subscriptionCell, borderTop: '1px solid var(--border)', textAlign: 'right' }}>
                        <button className="small danger" onClick={() => removeEventSubscription(sub.notifierNodeId)}>Delete</button>
                      </div>
                    </Fragment>
                  ))}
                </div>
              </div>
            )}
          </div>

          <div className="card">
            <div className="row" style={{ marginBottom: '0.5rem' }}>
              <h3>Live events</h3>
              {eventDropped > 0 && (
                <span className="badge warn" title="The client-side event buffer evicted older events">
                  {eventDropped} dropped
                </span>
              )}
              <div className="spacer" />
              <button className="small" onClick={() => setEventsPaused(p => !p)}>
                {eventsPaused ? 'Resume' : 'Pause'}
              </button>
              <button className="small" onClick={clearEventView}>Clear</button>
            </div>

            <div className="row" style={{ marginBottom: '0.5rem' }}>
              <select value={eventTypeFilter} onChange={e => setEventTypeFilter(e.target.value)}
                style={{ maxWidth: 260 }}>
                <option value="">All event types</option>
                {eventTypeChoices.map(([nodeId, label]) => (
                  <option key={nodeId} value={nodeId}>{label}</option>
                ))}
              </select>
              <select value={eventNotifierFilter} onChange={e => setEventNotifierFilter(e.target.value)}
                style={{ maxWidth: 230 }}>
                <option value="">All notifiers</option>
                {eventSubscriptions.map(sub => (
                  <option key={sub.notifierNodeId} value={sub.notifierNodeId}>{sub.notifierNodeId}</option>
                ))}
              </select>
              <select value={eventSeverityFilter} onChange={e => setEventSeverityFilter(e.target.value)}
                style={{ width: 130 }}>
                <option value="0">All severities</option>
                <option value="400">≥ 400</option>
                <option value="600">≥ 600</option>
                <option value="800">≥ 800</option>
              </select>
              <label style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 13, whiteSpace: 'nowrap' }}>
                <input type="checkbox" checked={alarmsOnly} style={{ width: 'auto' }}
                  onChange={e => setAlarmsOnly(e.target.checked)} />
                Alarms only
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 13, whiteSpace: 'nowrap' }}
                title="Hide RefreshStart, RefreshEnd, and RefreshRequired subscription markers">
                <input type="checkbox" checked={hideRefreshEvents} style={{ width: 'auto' }}
                  onChange={e => toggleHideRefreshEvents(e.target.checked)} />
                Hide refresh events
              </label>
              <input placeholder="Search events" value={eventSearch}
                onChange={e => setEventSearch(e.target.value)} style={{ flex: 1, minWidth: 160 }} />
            </div>

            <div style={{
              border: '1px solid var(--border)', borderRadius: 6, maxHeight: 320, overflow: 'auto',
              fontFamily: 'ui-monospace, monospace', fontSize: 12
            }}>
              {visibleEvents.length === 0 ? (
                <div style={{ padding: '0.6rem', color: 'var(--muted)' }}>
                  {events.length === 0
                    ? (eventSubscriptions.length === 0 ? 'Subscribe to an event notifier to see events.' : 'Waiting for events…')
                    : 'No events match the current filters.'}
                </div>
              ) : visibleEvents.map(event => (
                <div key={event.sequence} style={{
                  display: 'grid',
                  gridTemplateColumns: '90px 70px minmax(110px, 1fr) minmax(180px, 2.5fr) 120px',
                  gap: '0.4rem', padding: '0.3rem 0.45rem',
                  borderTop: event.sequence === visibleEvents[0].sequence ? 'none' : '1px solid var(--border)',
                  alignItems: 'start'
                }}>
                  <span style={{ color: 'var(--muted)' }} title={event.receivedAt}>
                    {new Date(event.time || event.receivedAt).toLocaleTimeString()}
                  </span>
                  <span><span className={`badge ${severityClass(event.severity)}`}>{severityText(event.severity)}</span></span>
                  <span style={{ overflowWrap: 'anywhere' }} title={event.sourceNode || event.notifierNodeId}>
                    {event.sourceName || event.sourceNode || event.notifierNodeId}
                    <span style={{ display: 'block', color: 'var(--muted)', fontSize: 11 }}>
                      via {event.notifierNodeId}
                    </span>
                  </span>
                  <span style={{ overflowWrap: 'anywhere' }}>
                    {event.message || event.conditionName || '(event)'}
                    <span style={{ display: 'block', color: 'var(--muted)', fontSize: 11 }}>
                      {event.conditionName && event.conditionName !== event.message ? `${event.conditionName} · ` : ''}
                      {eventTypeLabel(event.eventType)}
                    </span>
                  </span>
                  <span>
                    {event.active !== null && event.active !== undefined && (
                      <span className={`badge ${event.active ? 'warn' : 'neutral'}`}>{event.active ? 'active' : 'inactive'}</span>
                    )}
                    {event.active == null && event.activeText && (
                      <span className="badge neutral">{event.activeText}</span>
                    )}
                    {event.acked === true && <span className="badge neutral" style={{ marginLeft: 3 }}>acked</span>}
                  </span>
                </div>
              ))}
            </div>
          </div>
          </div>
        </div>
      )}
      {createOpen && (
      <Modal
        title="New client"
        onClose={() => setCreateOpen(false)}
        footer={(
          <>
            <button onClick={() => setCreateOpen(false)}>Cancel</button>
            <button className="primary" onClick={create}>Create client</button>
          </>
        )}
      >
        <div className="grid-2">
          <div className="field"><label>Name</label><input placeholder="prod-client" value={newName} onChange={e => setNewName(e.target.value)} /></div>
          <div className="field"><label>Endpoint</label><input placeholder="opc.tcp://localhost:4840/default" value={newEndpoint} onChange={e => setNewEndpoint(e.target.value)} /></div>
        </div>
        <ClientConfigEditor value={newConfig} onChange={setNewConfig} supported={policies} />
      </Modal>
      )}

      {editTarget && (
        <Modal
          title={`Edit client ${editTarget.name}`}
          onClose={() => setEditTarget(null)}
          footer={(
            <>
              <button onClick={() => setEditTarget(null)}>Cancel</button>
              <button className="primary" onClick={saveEdit}>Save changes</button>
            </>
          )}
        >
          <div className="grid-2">
            <div className="field"><label>Name</label><input value={editTarget.name} readOnly /></div>
            <div className="field"><label>Endpoint</label><input value={editEndpoint} onChange={e => setEditEndpoint(e.target.value)} /></div>
          </div>
          <ClientConfigEditor value={editConfig} onChange={setEditConfig} supported={policies} />
        </Modal>
      )}
      {sel && <ClientLogPanel clientName={sel.name} />}

      {writeTarget && (
        <Modal
          title="Write node"
          onClose={() => setWriteTarget(null)}
          footer={(
            <>
              <button onClick={() => setWriteTarget(null)}>Cancel</button>
              <button className="primary" onClick={submitWrite}>Write</button>
            </>
          )}
        >
          <div className="field">
            <label>Node</label>
            <input value={writeTarget} readOnly style={{ fontFamily: 'monospace' }} />
          </div>
          <div className="field">
            <label>Value</label>
            <input autoFocus placeholder="42, 3.14, true, or text" value={writeDraft}
              onChange={e => setWriteDraft(e.target.value)} />
          </div>
        </Modal>
      )}

      {subscribeTarget && (
        <Modal
          title="Subscribe to node"
          onClose={() => setSubscribeTarget(null)}
          footer={(
            <>
              <button onClick={() => setSubscribeTarget(null)}>Cancel</button>
              <button className="primary" onClick={submitSubscribe}>Subscribe</button>
            </>
          )}
        >
          <div className="field">
            <label>Node</label>
            <input value={subscribeTarget} readOnly style={{ fontFamily: 'monospace' }} />
          </div>
          <div className="field">
            <label>Publishing interval (ms)</label>
            <input type="number" min={100} value={intervalDraft}
              onChange={e => setIntervalDraft(e.target.value)} />
          </div>
        </Modal>
      )}

      {eventSubscribeTarget && (
        <Modal
          title="Subscribe to events"
          onClose={() => setEventSubscribeTarget(null)}
          footer={(
            <>
              <button onClick={() => setEventSubscribeTarget(null)}>Cancel</button>
              <button className="primary" onClick={submitEventSubscribe}>Subscribe</button>
            </>
          )}
        >
          <div className="field">
            <label>Event notifier</label>
            <input value={eventSubscribeTarget} readOnly style={{ fontFamily: 'monospace' }} />
          </div>
          <div className="field">
            <label>Publishing interval (ms)</label>
            <input type="number" min={100} value={eventIntervalDraft}
              onChange={e => setEventIntervalDraft(e.target.value)} />
          </div>
          <div style={{ color: 'var(--muted)', fontSize: 12 }}>
            Uses a standard BaseEventType filter, so it works with any event-capable OPC UA server.
            Declared event types are shown when the server publishes GeneratesEvent metadata.
          </div>
        </Modal>
      )}

      {invokeTarget && sel && (
        <Modal title="Invoke method" onClose={() => setInvokeTarget(null)}>
          <div style={{ color: 'var(--muted)', fontSize: 12, fontFamily: 'monospace', marginBottom: '0.5rem' }}>
            {invokeTarget.nodeId}
          </div>
          {invokeTarget.parentId ? (
            <MethodInvoker clientName={sel.name} methodNodeId={invokeTarget.nodeId} objectNodeId={invokeTarget.parentId} />
          ) : (
            <div className="warn-box">Re-expand the method's parent node to resolve its owning object.</div>
          )}
        </Modal>
      )}

    </div>
  )

}