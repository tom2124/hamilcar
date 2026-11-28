import { useEffect, useState } from 'react'
import './styles.css'
import ServerPanel from './ServerPanel'
import ClientsPanel from './ClientsPanel'
import LogsPanel from './LogsPanel'

type Tab = 'Server' | 'Clients' | 'Logs'
type Theme = 'light' | 'dark'
const THEME_KEY = 'hamilcar-theme'

function initialTheme(): Theme {
  const current = document.documentElement.dataset.theme
  if (current === 'dark' || current === 'light') return current
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}
const tabs: { key: Tab; label: string; icon: string }[] = [
  { key: 'Server', label: 'Server', icon: '⚙' },
  { key: 'Clients', label: 'Clients', icon: '🔌' },
  { key: 'Logs', label: 'Logs', icon: '📋' },
]

export function AppShell() {
  const [tab, setTab] = useState<Tab>('Server')
  const [theme, setTheme] = useState<Theme>(initialTheme)

  useEffect(() => {
    document.documentElement.dataset.theme = theme
  }, [theme])

  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)')
    const onChange = (event: MediaQueryListEvent) => {
      let stored: string | null = null
      try { stored = localStorage.getItem(THEME_KEY) } catch (_) {}
      if (stored !== 'light' && stored !== 'dark') {
        setTheme(event.matches ? 'dark' : 'light')
      }
    }
    media.addEventListener('change', onChange)
    return () => media.removeEventListener('change', onChange)
  }, [])

  const switchTheme = () => {
    const next: Theme = theme === 'dark' ? 'light' : 'dark'
    setTheme(next)
    try { localStorage.setItem(THEME_KEY, next) } catch (_) {}
  }

  return (
    <div style={{ display: 'flex', height: '100vh', overflow: 'hidden' }}>
      <aside style={{
        width: 220, height: '100vh', background: '#0f172a', color: '#e2e8f0',
        display: 'flex', flexDirection: 'column', padding: '1.25rem 0.75rem'
      }}>
        <div style={{ padding: '0 0.75rem 1.5rem' }}>
          <div style={{ fontSize: '1.25rem', fontWeight: 700, color: '#fff' }}>Hamilcar</div>
          <div style={{ fontSize: 11, color: '#94a3b8', marginTop: 2, letterSpacing: '.04em' }}>
            OPC-UA DIAGNOSTICS
          </div>
        </div>
        <nav style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
          {tabs.map(t => (
            <button key={t.key} onClick={() => setTab(t.key)}
              style={{
                display: 'flex', alignItems: 'center', gap: 10,
                padding: '0.6rem 0.75rem', borderRadius: 6, border: 'none', cursor: 'pointer',
                background: tab === t.key ? 'rgba(79,70,229,.85)' : 'transparent',
                color: tab === t.key ? '#fff' : '#cbd5e1', textAlign: 'left', fontWeight: 500, fontSize: 14
              }}>
              <span style={{ width: 18, textAlign: 'center', fontSize: 15 }}>{t.icon}</span>
              {t.label}
            </button>
          ))}
        </nav>
        <div style={{ marginTop: 'auto', padding: '0.75rem', display: 'flex', alignItems: 'center', gap: 6 }}>
          <span style={{ fontSize: 11, color: '#64748b' }}>v0.1.0</span>
          <span style={{ flex: 1 }} />
          <button className="theme-toggle" onClick={switchTheme}
            title={`Switch to ${theme === 'dark' ? 'light' : 'dark'} theme`}
            aria-label={`Switch to ${theme === 'dark' ? 'light' : 'dark'} theme`}>
            {theme === 'dark' ? 'Light' : 'Dark'}
          </button>
        </div>
      </aside>
      <main style={{ flex: 1, height: '100vh', padding: '1.5rem 2rem', overflowY: 'auto', overflowX: 'hidden' }}>
        {tab === 'Server' && <ServerPanel />}
        {tab === 'Clients' && <ClientsPanel />}
        {tab === 'Logs' && <LogsPanel />}
      </main>
    </div>
  )
}