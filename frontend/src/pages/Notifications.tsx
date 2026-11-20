import { useState } from 'react';
import { Ticket, Send } from 'lucide-react';
import Jira from './Jira';
import TelegramNotifications from './TelegramNotifications';

type Tab = 'jira' | 'telegram';

// Página combinada "Notificaciones": un solo ítem de menú con dos pestañas (Jira y Telegram),
// con el mismo diseño que las pestañas SSH/API de Proxy / API.
export default function Notifications({ initialTab = 'jira' }: { initialTab?: Tab }) {
    const [tab, setTab] = useState<Tab>(initialTab);
    const tabStyle = (active: boolean): React.CSSProperties => ({
        display: 'flex', alignItems: 'center', gap: 8, padding: '12px 22px', border: 0,
        borderBottom: active ? '3px solid #0284c7' : '3px solid transparent',
        background: 'none', cursor: 'pointer', fontSize: 15,
        fontWeight: active ? 700 : 500, color: active ? '#0f172a' : '#64748b',
    });
    return (
        <div style={{ display: 'flex', flexDirection: 'column', minHeight: '100%' }}>
            <div role="tablist" aria-label="Canales de notificación" style={{ display: 'flex', gap: 4, padding: '16px 32px 0', background: '#f8fafc', borderBottom: '1px solid #e2e8f0', flexWrap: 'wrap' }}>
                <button role="tab" aria-selected={tab === 'jira'} style={tabStyle(tab === 'jira')} onClick={() => setTab('jira')}><Ticket size={18} /> Jira</button>
                <button role="tab" aria-selected={tab === 'telegram'} style={tabStyle(tab === 'telegram')} onClick={() => setTab('telegram')}><Send size={18} /> Telegram</button>
            </div>
            <div style={{ flex: 1 }}>
                {tab === 'jira' ? <Jira /> : <TelegramNotifications />}
            </div>
        </div>
    );
}
