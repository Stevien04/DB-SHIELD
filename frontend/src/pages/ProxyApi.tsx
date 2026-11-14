import { useState } from 'react';
import { Network, ShieldCheck } from 'lucide-react';
import ProxyPanel from './ProxyPanel';
import ApiIntegration from './ApiIntegration';

// Página combinada: un solo ítem de menú con dos módulos (pestañas): SSH y API.
export default function ProxyApi({ initialTab = 'ssh' }: { initialTab?: 'ssh' | 'api' }) {
    const [tab, setTab] = useState<'ssh' | 'api'>(initialTab);
    const tabStyle = (active: boolean): React.CSSProperties => ({
        display: 'flex', alignItems: 'center', gap: 8, padding: '12px 22px', border: 0,
        borderBottom: active ? '3px solid #0284c7' : '3px solid transparent',
        background: 'none', cursor: 'pointer', fontSize: 15,
        fontWeight: active ? 700 : 500, color: active ? '#0f172a' : '#64748b',
    });
    return (
        <div style={{ display: 'flex', flexDirection: 'column', minHeight: '100%' }}>
            <div style={{ display: 'flex', gap: 4, padding: '16px 32px 0', background: '#f8fafc', borderBottom: '1px solid #e2e8f0' }}>
                <button style={tabStyle(tab === 'ssh')} onClick={() => setTab('ssh')}><Network size={18} /> SSH</button>
                <button style={tabStyle(tab === 'api')} onClick={() => setTab('api')}><ShieldCheck size={18} /> API</button>
            </div>
            <div style={{ flex: 1 }}>
                {tab === 'ssh' ? <ProxyPanel /> : <ApiIntegration />}
            </div>
        </div>
    );
}
