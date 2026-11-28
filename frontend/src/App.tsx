import { ToastProvider } from './toast'
import { AppShell } from './AppShell'

export default function App() {
  return (
    <ToastProvider>
      <AppShell />
    </ToastProvider>
  )
}