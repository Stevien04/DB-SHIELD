import { useCallback, useEffect, useState } from 'react';
import { RefreshCcw, ShieldCheck, LogOut, Trash2, Database, History } from 'lucide-react';
import { useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import api from '../services/api';

type SessionInfo = { id: string; issuedAtEpochMs: number; expiresAtEpochMs: number };
type AuditSummary = { totalRecords: number; loginEvents: number; googleLoginEvents: number; calculatedAtEpochMs: number };
type AccessEvent = { id: number; timestamp: string; action: string; details: string };
const timestamp = (value: number) => new Date(value).toLocaleString('es-PE');
const actionLabel: Record<string, [string, string]> = {
    LOGIN: ['Inicio de sesión', '#15803d'], GOOGLE_LOGIN: ['Inicio con Google', '#15803d'],
    LOGIN_FAILED: ['Intento fallido', '#b91c1c'], LOGOUT_PRE: ['Cierre de sesión', '#475569'],
    LOGOUT_ALL_PRE: ['Cierre de todas las sesiones', '#475569'], SESSION_REVOKE_PRE: ['Sesión revocada', '#b45309'],
};

export default function Sessions() {
    const { role, logout, token } = useAuth();
    const navigate = useNavigate();
    const isAdmin = role === 'ADMIN_DBA' || role === 'ROLE_ADMIN_DBA';
    const [sessions, setSessions] = useState<SessionInfo[]>([]);
    const [summary, setSummary] = useState<AuditSummary | null>(null);
    const [history, setHistory] = useState<AccessEvent[]>([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const myId = (() => { try { return JSON.parse(atob((token || '').split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).jti as string; } catch { return ''; } })();

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try {
            const { data } = await api.get<SessionInfo[]>('/auth/sessions');
            setSessions(data);
            setHistory((await api.get<AccessEvent[]>('/auth/sessions/history')).data);
            if (isAdmin) {
                const result = await api.get<AuditSummary>('/audit-log/summary');
                setSummary(result.data);
            }
        } catch (e: any) {
            setError(e.response?.data?.message || 'No se pudieron consultar las sesiones. Revisa la conexión.');
            if (e.response?.status === 401) { logout(false); navigate('/login'); }
        } finally { setLoading(false); }
    }, [isAdmin]);

    useEffect(() => { void reload(); }, [reload]);

    async function revoke(id: string) {
        setBusy(true); setError('');
        try {
            await api.delete(`/auth/sessions/${encodeURIComponent(id)}`);
            if (id === myId) { logout(false); navigate('/login'); return; }
            await reload();
        } catch (e: any) { setError(e.response?.data?.message || 'No se pudo revocar esa sesión.'); }
        finally { setBusy(false); }
    }
    async function revokeAll() {
        if (!window.confirm('¿Cerrar todas las sesiones de tu cuenta, incluida esta?')) return;
        setBusy(true); setError('');
        try {
            await api.post('/auth/logout-all');
            logout(false); navigate('/login');
        } catch (e: any) { setError(e.response?.data?.message || 'No se pudieron revocar las sesiones.'); }
        finally { setBusy(false); }
    }

    return <div style={{ padding: '30px', color: '#17233a', maxWidth: '980px' }}>
        <h1 style={{ fontSize: '1.9rem', marginBottom: 8 }}>Mis sesiones activas</h1>
        <p style={{ color: '#64748b', marginBottom: 20 }}>Sesiones vigentes registradas en el servidor. Puedes cerrar una sesión específica o todas las sesiones de tu cuenta.</p>
        <div style={{ display: 'flex', gap: 12, marginBottom: 18, flexWrap: 'wrap' }}>
            <button disabled={loading || busy} onClick={() => void reload()} style={{ padding: '10px 14px', border: '1px solid #cbd5e1', borderRadius: 8, cursor: 'pointer', display: 'flex', gap: 8, alignItems: 'center' }}><RefreshCcw size={16}/> Actualizar</button>
            <button disabled={loading || busy || sessions.length === 0} onClick={() => void revokeAll()} style={{ padding: '10px 14px', background: '#991b1b', color: 'white', border: 'none', borderRadius: 8, cursor: 'pointer', display: 'flex', gap: 8, alignItems: 'center' }}><LogOut size={16}/> Cerrar todas</button>
        </div>
        {error && <p role="alert" style={{ padding: 12, background: '#fee2e2', color: '#991b1b', borderRadius: 8 }}>{error}</p>}
        {loading ? <p>Consultando sesiones…</p> : sessions.length === 0 ? <p>No hay sesiones registradas.</p> : <div style={{ display: 'grid', gap: 12 }}>
            {sessions.map(s => <div key={s.id} style={{ background: '#f8fafc', border: '1px solid #e2e8f0', borderRadius: 12, padding: 18, display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 16, flexWrap: 'wrap' }}>
                <div><div style={{ fontWeight: 700, display: 'flex', gap: 8, alignItems: 'center' }}><ShieldCheck size={18} color="#15803d" /> Sesión {s.id === myId ? '(actual)' : '(otro dispositivo)'}</div>
                    <div style={{ fontSize: 13, color: '#475569', marginTop: 6 }}>Creada: {timestamp(s.issuedAtEpochMs)} · Vence: {timestamp(s.expiresAtEpochMs)}</div>
                    <div style={{ fontSize: 12, color: '#94a3b8' }}>ID: {s.id}</div></div>
                <button disabled={busy} onClick={() => void revoke(s.id)} style={{ border: '1px solid #fecaca', background: '#fff', color: '#991b1b', padding: '9px 12px', borderRadius: 8, display: 'flex', alignItems: 'center', gap: 6, cursor: 'pointer' }}><Trash2 size={15}/> Revocar</button>
            </div>)}
        </div>}
        <section style={{ marginTop: 28, borderTop: '1px solid #e2e8f0', paddingTop: 22 }}>
            <h2 style={{ display: 'flex', gap: 10, alignItems: 'center', fontSize: '1.25rem' }}><History size={21}/> Historial de accesos de tu cuenta</h2>
            <p style={{ color: '#64748b', fontSize: 14 }}>Últimos 50 eventos de inicio, cierre, revocación e intentos fallidos, tomados de la bitácora de auditoría encadenada.</p>
            {history.length === 0 ? <p style={{ color: '#64748b' }}>Sin eventos registrados.</p> :
                <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 14 }}>
                    <thead><tr style={{ textAlign: 'left', borderBottom: '2px solid #e2e8f0' }}><th style={{ padding: 8 }}>Fecha</th><th style={{ padding: 8 }}>Evento</th><th style={{ padding: 8 }}>Detalle</th></tr></thead>
                    <tbody>{history.map(h => { const [label, color] = actionLabel[h.action] || [h.action, '#475569']; return <tr key={h.id} style={{ borderBottom: '1px solid #f1f5f9' }}>
                        <td style={{ padding: 8, whiteSpace: 'nowrap' }}>{new Date(h.timestamp).toLocaleString('es-PE')}</td>
                        <td style={{ padding: 8, color, fontWeight: 600 }}>{label}</td>
                        <td style={{ padding: 8, color: '#475569' }}>{h.details}</td>
                    </tr>; })}</tbody>
                </table>}
        </section>
        {isAdmin && <section style={{ marginTop: 28, borderTop: '1px solid #e2e8f0', paddingTop: 22 }}>
            <h2 style={{ display: 'flex', gap: 10, alignItems: 'center', fontSize: '1.25rem' }}><Database size={21}/> Resumen de auditoría (caché Redis)</h2>
            <p style={{ color: '#64748b', fontSize: 14 }}>La primera lectura consulta PostgreSQL; durante 30 segundos las siguientes lecturas reutilizan el valor cacheado. Este resumen no contiene datos personales.</p>
            {summary && <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 12, marginTop: 14 }}>
                {([['Total de auditorías', summary.totalRecords], ['Inicios de sesión', summary.loginEvents], ['Accesos con Google', summary.googleLoginEvents]] as [string, number][]).map(([label, n]) => <div key={label} style={{ border: '1px solid #e2e8f0', padding: 16, borderRadius: 10, background: '#f8fafc' }}><div style={{ color: '#64748b', fontSize: 13 }}>{label}</div><strong style={{ fontSize: 28 }}>{n}</strong></div>)}
                <p style={{ gridColumn: '1/-1', fontSize: 12, color: '#64748b' }}>Último cálculo en PostgreSQL: {timestamp(summary.calculatedAtEpochMs)}. Actualiza la página dos veces seguidas para comprobar que la hora no cambia hasta que vence el TTL.</p>
            </div>}
        </section>}
    </div>;
}
