import { useCallback, useEffect, useRef, useState } from 'react';
import { CheckCircle2, AlertTriangle, Send, Trash2, Link2, ExternalLink, RefreshCcw, UserPlus, X } from 'lucide-react';
import api from '../services/api';
import { useAuth } from '../context/AuthContext';
import TelegramIntegration from './TelegramIntegration';
import GuideButton from '../components/GuideButton';

// Notificaciones → Telegram: cada usuario vincula su propio Telegram con el bot oficial de DB-Shield.
// Los administradores además ven la integración global, los usuarios vinculados, los responsables y el historial.
type Db = { id: number; nombre: string; rol: 'PROPIETARIO' | 'RESPONSABLE' };
type Me = {
    botAvailable: boolean; botUsername: string | null; linkingAvailable: boolean; linked: boolean;
    chat?: string; telegramUser?: string; personalAlerts?: boolean; databaseAlerts?: boolean; linkedAt?: string; databases: Db[];
};
type Pending = { deepLink: string; code: string; botUsername: string; expiresAt: string };
type HistoryRow = { id: number; tipo: string; gravedad: string; destino: string; destinatario: string | null; base: string | null; estado: string; error: string | null; fecha: string };
type LinkedUser = { usuario: string; rol: string; chat: string; telegram_usuario: string | null; alertas_personales: boolean; alertas_bases: boolean; vinculado: string };
type Conn = { id: number; nombre: string; propietario: string; host: string; responsables: string[] };

const TIPOS: Record<string, string> = {
    PROXY_BLOCKED: 'Consulta bloqueada', QUARANTINE: 'Cuarentena', LOGIN_BRUTE_FORCE: 'Intentos fallidos de acceso',
    LOGIN_SQL_INJECTION: 'Inyección SQL en login', TELEGRAM_TEST: 'Prueba',
};
const ESTADOS: Record<string, [string, string, string]> = {
    ENVIADA: ['Enviada', '#dcfce7', '#15803d'], FALLIDA: ['Fallida', '#fee2e2', '#b91c1c'], PENDIENTE: ['Pendiente', '#fef9c3', '#a16207'],
};
const fecha = (v?: string | null) => v ? new Date(v).toLocaleString('es-PE') : '—';
const isAdminRole = (r: string | null) => r === 'ADMIN_DBA' || r === 'ROLE_ADMIN_DBA';

function HistoryTable({ rows, showRecipient }: { rows: HistoryRow[]; showRecipient?: boolean }) {
    if (!rows.length) return <p style={{ color: '#94a3b8' }}>Aún no hay notificaciones registradas.</p>;
    return <table className="jr-table">
        <thead><tr><th>Fecha</th><th>Tipo</th><th>Gravedad</th>{showRecipient && <th>Destinatario</th>}<th>Base</th><th>Estado</th></tr></thead>
        <tbody>{rows.map(h => {
            const [label, bg, color] = ESTADOS[h.estado] || [h.estado, '#e2e8f0', '#334155'];
            return <tr key={h.id}>
                <td>{fecha(h.fecha)}</td>
                <td>{TIPOS[h.tipo] || h.tipo}</td>
                <td>{h.gravedad}</td>
                {showRecipient && <td>{h.destino === 'ADMIN' ? 'Chat administrativo' : h.destinatario || '—'}</td>}
                <td>{h.base || '—'}</td>
                <td><span className="jr-pill" style={{ background: bg, color }}>{label}</span>
                    {h.error && <div style={{ fontSize: 12, color: '#b91c1c', marginTop: 4 }}>{h.error}</div>}</td>
            </tr>;
        })}</tbody>
    </table>;
}

export default function TelegramNotifications() {
    const { role } = useAuth();
    const admin = isAdminRole(role);
    const [me, setMe] = useState<Me | null>(null);
    const [pending, setPending] = useState<Pending | null>(null);
    const [history, setHistory] = useState<HistoryRow[]>([]);
    const [busy, setBusy] = useState(false);
    const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
    const poll = useRef<number | null>(null);

    const loadMe = useCallback(async () => {
        const [status, mine] = await Promise.all([
            api.get<Me>('/notifications/telegram/me'),
            api.get<HistoryRow[]>('/notifications/telegram/me/history'),
        ]);
        setMe(status.data); setHistory(mine.data);
        return status.data;
    }, []);

    useEffect(() => {
        loadMe().catch(() => setMsg({ ok: false, text: 'No se pudo cargar el estado de Telegram.' }));
        return () => { if (poll.current) window.clearInterval(poll.current); };
    }, [loadMe]);

    const stopPolling = () => { if (poll.current) { window.clearInterval(poll.current); poll.current = null; } };

    const run = async (fn: () => Promise<void>) => {
        setBusy(true); setMsg(null);
        try { await fn(); } catch (e: any) { setMsg({ ok: false, text: e.response?.data?.message || 'Ocurrió un error.' }); }
        finally { setBusy(false); }
    };

    const connect = () => run(async () => {
        const { data } = await api.post<Pending>('/notifications/telegram/me/link');
        setPending(data);
        stopPolling();
        // Espera la confirmación del bot (el usuario pulsa "Iniciar" en Telegram).
        poll.current = window.setInterval(async () => {
            if (Date.now() > new Date(data.expiresAt).getTime()) { stopPolling(); setPending(null); setMsg({ ok: false, text: 'El enlace expiró. Pulsa "Conectar mi Telegram" para generar otro.' }); return; }
            try {
                const status = await loadMe();
                if (status.linked) { stopPolling(); setPending(null); setMsg({ ok: true, text: 'Telegram vinculado correctamente. Envía una notificación de prueba para confirmarlo.' }); }
            } catch { /* se reintenta en el siguiente ciclo */ }
        }, 3000);
    });
    const cancel = () => { stopPolling(); setPending(null); };
    const test = () => run(async () => {
        const { data } = await api.post('/notifications/telegram/me/test');
        setMsg({ ok: true, text: data.message }); await loadMe();
    });
    const unlink = () => { if (window.confirm('¿Desvincular Telegram? Dejarás de recibir alertas en ese chat.')) run(async () => {
        const { data } = await api.delete('/notifications/telegram/me');
        setMsg({ ok: true, text: data.message }); await loadMe();
    }); };
    const savePrefs = (personalAlerts: boolean, databaseAlerts: boolean) => run(async () => {
        const { data } = await api.put('/notifications/telegram/me/preferences', { personalAlerts, databaseAlerts });
        setMsg({ ok: true, text: data.message }); await loadMe();
    });

    return <div style={{ padding: 32, background: '#f8fafc', color: '#172033', minHeight: '100%' }}>
        <style>{`.jr-card{background:white;border-radius:12px;padding:20px;margin:20px 0;box-shadow:0 1px 2px rgba(15,23,42,.06)}
            .jr-check{display:flex !important;align-items:center;gap:8px;margin:10px 0;font-size:14px}
            .jr-btn{display:inline-flex;align-items:center;gap:8px;padding:10px 16px;border:0;border-radius:8px;font-weight:600;cursor:pointer;background:#0052cc;color:white;margin:4px 8px 4px 0;text-decoration:none;font-size:14px}
            .jr-btn:disabled{opacity:.6;cursor:not-allowed}
            .jr-ghost{background:#e2e8f0;color:#172033}.jr-danger{background:#fee2e2;color:#b91c1c}.tg-btn{background:#229ED9}
            .jr-table{width:100%;border-collapse:collapse;font-size:14px}.jr-table th,.jr-table td{text-align:left;padding:9px;border-bottom:1px solid #e2e8f0;vertical-align:top}
            .jr-pill{display:inline-block;padding:2px 8px;border-radius:999px;font-size:12px;font-weight:600}
            .jr-steps li{margin:6px 0}.tg-code{font-family:monospace;background:#f1f5f9;padding:2px 6px;border-radius:6px;word-break:break-all}`}</style>
        <h1 style={{ marginBottom: 4 }}>Telegram</h1>
        <p style={{ color: '#64748b', marginTop: 0 }}>Vincula tu Telegram con el bot oficial de DB-Shield para recibir las alertas de tu cuenta y de las bases de datos bajo tu responsabilidad. No necesitas crear ningún bot.</p>

        {msg && <div className="jr-card" role="alert" style={{ borderLeft: `4px solid ${msg.ok ? '#16a34a' : '#dc2626'}`, padding: 14 }}>{msg.text}</div>}

        {me && <div className="jr-card">
            {!me.botAvailable ? <div style={{ display: 'flex', gap: 10, alignItems: 'center' }}>
                <AlertTriangle color="#d97706" size={20} />
                <span>El bot oficial de DB-Shield aún no está configurado. {admin ? 'Configura TELEGRAM_BOT_TOKEN en el servidor (ver la sección de administración y la guía).' : 'Contacta al administrador.'}</span>
            </div> : me.linked ? <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
                <div>
                    <h3 style={{ margin: 0, display: 'flex', alignItems: 'center', gap: 8 }}><CheckCircle2 color="#16a34a" size={20} /> Telegram conectado</h3>
                    <p style={{ margin: '8px 0 0', color: '#475569' }}>
                        {me.telegramUser ? <>Cuenta <b>@{me.telegramUser}</b> · </> : null}chat verificado {me.chat} · desde {fecha(me.linkedAt)}
                        {me.botUsername && <> · bot <a href={`https://t.me/${me.botUsername}`} target="_blank" rel="noopener noreferrer">@{me.botUsername}</a></>}
                    </p>
                </div>
                <div>
                    <button className="jr-btn" disabled={busy} onClick={test}><Send size={16} />Enviar notificación de prueba</button>
                    <button className="jr-btn jr-danger" disabled={busy} onClick={unlink}><Trash2 size={16} />Desvincular Telegram</button>
                </div>
            </div> : pending ? <div>
                <h3 style={{ marginTop: 0 }}>Termina la vinculación en Telegram</h3>
                <ol className="jr-steps">
                    <li>Pulsa <b>Abrir Telegram</b>: se abrirá el chat con <b>@{pending.botUsername}</b>.</li>
                    <li>En Telegram pulsa <b>Iniciar</b> (o envía <span className="tg-code">/start {pending.code}</span>).</li>
                    <li>Vuelve aquí: la página se actualizará sola al confirmarse.</li>
                </ol>
                <p style={{ fontSize: 13, color: '#64748b' }}>El enlace es personal, de un solo uso y vence a las {new Date(pending.expiresAt).toLocaleTimeString('es-PE')}. No lo compartas.</p>
                <a className="jr-btn tg-btn" href={pending.deepLink} target="_blank" rel="noopener noreferrer"><ExternalLink size={16} />Abrir Telegram</a>
                <button className="jr-btn jr-ghost" onClick={cancel}>Cancelar</button>
            </div> : <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, alignItems: 'center' }}>
                <div>
                    <h3 style={{ margin: 0 }}>Telegram no conectado</h3>
                    <p style={{ margin: '8px 0 0', color: '#475569' }}>Conecta tu cuenta para recibir alertas personales e incidentes de tus bases.</p>
                </div>
                <button className="jr-btn tg-btn" disabled={busy || !me.linkingAvailable} onClick={connect} title={me.linkingAvailable ? '' : 'La vinculación está desactivada en el servidor'}>
                    <Link2 size={16} />Conectar mi Telegram</button>
            </div>}
        </div>}

        {me?.linked && <div className="jr-card">
            <h3 style={{ marginTop: 0 }}>Preferencias</h3>
            <label className="jr-check"><input type="checkbox" checked={!!me.personalAlerts} disabled={busy} onChange={e => savePrefs(e.target.checked, !!me.databaseAlerts)} />
                Alertas de mi cuenta (intentos fallidos de acceso y actividad sospechosa)</label>
            <label className="jr-check"><input type="checkbox" checked={!!me.databaseAlerts} disabled={busy} onChange={e => savePrefs(!!me.personalAlerts, e.target.checked)} />
                Incidentes de las bases de datos bajo mi responsabilidad (ataques bloqueados y registros en cuarentena)</label>
        </div>}

        {me && <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0 }}>Mis bases de datos</h3>
            {me.databases.length ? <table className="jr-table">
                <thead><tr><th>Base</th><th>Mi rol</th></tr></thead>
                <tbody>{me.databases.map(d => <tr key={d.id}><td>{d.nombre}</td><td>{d.rol === 'PROPIETARIO' ? 'Propietario' : 'Responsable asignado'}</td></tr>)}</tbody>
            </table> : <p style={{ color: '#94a3b8' }}>No tienes bases registradas ni asignadas.</p>}
        </div>}

        {me && <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0 }}>Mis notificaciones recientes</h3>
            <HistoryTable rows={history} />
        </div>}

        {admin && <AdminTelegram />}

        {!admin && <GuideButton href="/Guia_Telegram_DB-Shield.pdf" label="Guía: conectar Telegram" title="Guía: cómo conectar Telegram a DB-Shield" />}
    </div>;
}

function AdminTelegram() {
    const [links, setLinks] = useState<LinkedUser[]>([]);
    const [conns, setConns] = useState<Conn[]>([]);
    const [users, setUsers] = useState<string[]>([]);
    const [history, setHistory] = useState<HistoryRow[]>([]);
    const [choice, setChoice] = useState<Record<number, string>>({});
    const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
    const [busy, setBusy] = useState(false);

    const load = useCallback(async () => {
        const [l, c, u, h] = await Promise.all([
            api.get<LinkedUser[]>('/notifications/admin/telegram/links'),
            api.get<Conn[]>('/notifications/admin/responsibles'),
            api.get<{ username: string }[]>('/users'),
            api.get<HistoryRow[]>('/notifications/admin/history?limit=100'),
        ]);
        setLinks(l.data); setConns(c.data); setUsers(u.data.map(x => x.username)); setHistory(h.data);
    }, []);
    useEffect(() => { load().catch(() => setMsg({ ok: false, text: 'No se pudo cargar la administración de Telegram.' })); }, [load]);

    const run = async (fn: () => Promise<{ message: string }>) => {
        setBusy(true); setMsg(null);
        try { const r = await fn(); setMsg({ ok: true, text: r.message }); await load(); }
        catch (e: any) { setMsg({ ok: false, text: e.response?.data?.message || 'Ocurrió un error.' }); }
        finally { setBusy(false); }
    };
    const assign = (c: Conn) => { const username = choice[c.id]; if (username) run(async () => (await api.post('/notifications/admin/responsibles', { connectionId: c.id, username })).data); };
    const unassign = (c: Conn, u: string) => run(async () => (await api.delete(`/notifications/admin/responsibles/${c.id}/${encodeURIComponent(u)}`)).data);

    return <>
        <h2 style={{ marginTop: 36, marginBottom: 0 }}>Administración</h2>
        <div className="jr-card" style={{ padding: 0, overflow: 'hidden' }}><TelegramIntegration embedded /></div>
        {msg && <div className="jr-card" role="alert" style={{ borderLeft: `4px solid ${msg.ok ? '#16a34a' : '#dc2626'}`, padding: 14 }}>{msg.text}</div>}

        <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>Usuarios vinculados
                <button className="jr-btn jr-ghost" disabled={busy} onClick={() => run(async () => { await load(); return { message: 'Datos actualizados.' }; })}><RefreshCcw size={14} />Actualizar</button></h3>
            {links.length ? <table className="jr-table">
                <thead><tr><th>Usuario</th><th>Rol</th><th>Telegram</th><th>Chat</th><th>Alertas</th><th>Vinculado</th></tr></thead>
                <tbody>{links.map(l => <tr key={l.usuario}>
                    <td>{l.usuario}</td><td>{l.rol}</td><td>{l.telegram_usuario ? '@' + l.telegram_usuario : '—'}</td><td>{l.chat}</td>
                    <td>{[l.alertas_personales && 'cuenta', l.alertas_bases && 'bases'].filter(Boolean).join(' · ') || 'ninguna'}</td>
                    <td>{fecha(l.vinculado)}</td>
                </tr>)}</tbody>
            </table> : <p style={{ color: '#94a3b8' }}>Ningún usuario ha vinculado su Telegram todavía.</p>}
        </div>

        <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0 }}>Responsables de bases de datos</h3>
            <p style={{ fontSize: 13, color: '#64748b', marginTop: 0 }}>El propietario siempre es responsable. Los responsables adicionales reciben los incidentes de la base en su Telegram vinculado.</p>
            {conns.length ? <table className="jr-table">
                <thead><tr><th>Base</th><th>Propietario</th><th>Responsables adicionales</th><th>Asignar</th></tr></thead>
                <tbody>{conns.map(c => <tr key={c.id}>
                    <td>{c.nombre}<div style={{ fontSize: 12, color: '#94a3b8' }}>{c.host}</div></td>
                    <td>{c.propietario}</td>
                    <td>{c.responsables.length ? c.responsables.map(u => <span key={u} className="jr-pill" style={{ background: '#dbeafe', color: '#1d4ed8', marginRight: 6 }}>
                        {u} <button aria-label={`Quitar ${u}`} disabled={busy} onClick={() => unassign(c, u)} style={{ border: 0, background: 'none', cursor: 'pointer', color: '#1d4ed8', padding: 0, verticalAlign: -2 }}><X size={12} /></button></span>) : '—'}</td>
                    <td style={{ whiteSpace: 'nowrap' }}>
                        <select value={choice[c.id] || ''} onChange={e => setChoice(s => ({ ...s, [c.id]: e.target.value }))} style={{ padding: 8, borderRadius: 8, border: '1px solid #cbd5e1', marginRight: 6 }}>
                            <option value="">Usuario…</option>
                            {users.filter(u => u !== c.propietario && !c.responsables.includes(u)).map(u => <option key={u} value={u}>{u}</option>)}
                        </select>
                        <button className="jr-btn" disabled={busy || !choice[c.id]} onClick={() => assign(c)}><UserPlus size={14} />Asignar</button>
                    </td>
                </tr>)}</tbody>
            </table> : <p style={{ color: '#94a3b8' }}>No hay bases registradas.</p>}
        </div>

        <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0 }}>Historial de notificaciones y errores</h3>
            <HistoryTable rows={history} showRecipient />
        </div>
    </>;
}
