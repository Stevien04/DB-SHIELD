import { useEffect, useState } from 'react';
import { CheckCircle2, AlertTriangle, ExternalLink, Send, Trash2, BookOpen } from 'lucide-react';
import api from '../services/api';

// Integración con Jira Cloud: los ataques bloqueados y los registros en cuarentena se convierten en tickets.
type Ticket = { clave_jira: string; tipo: string; titulo: string; repeticiones: number; estado: string; motivo_cierre?: string; creado: string; actualizado: string };
type Status = {
    configurado: boolean; sitio?: string; correo?: string; proyecto?: string; tipo_issue_nombre?: string;
    activo?: boolean; eventos_ataques?: boolean; eventos_cuarentena?: boolean; eventos_fallas?: boolean; asignado_correo?: string; asignado_nombre?: string; ultimo_ok?: string; ultimo_error?: string; tickets: Ticket[];
};
const MOTIVOS: Record<string, string> = { RESTAURADO: 'Restaurado', DEPURADO: 'Depurado', CERRADO_EN_JIRA: 'Cerrado en Jira', RECUPERADO: 'Resuelto' };
const TIPOS: Record<string, string> = { ATAQUE: 'Ataque', CUARENTENA: 'Cuarentena', FALLA: 'Falla', PRUEBA: 'Prueba' };

export default function Jira() {
    const [st, setSt] = useState<Status | null>(null);
    const [form, setForm] = useState({ site: '', email: '', token: '', project: 'SEC', attacks: true, quarantine: true, failures: true, assignee: '', active: true });
    const [editing, setEditing] = useState(false);
    const [busy, setBusy] = useState(false);
    const [msg, setMsg] = useState<{ ok: boolean; text: string; link?: string } | null>(null);

    const load = async () => {
        const { data } = await api.get<Status>('/jira/config');
        setSt(data);
        if (data.configurado) setForm(f => ({ ...f, site: data.sitio!.replace('https://', ''), email: data.correo!, token: '', project: data.proyecto!,
            attacks: !!data.eventos_ataques, quarantine: !!data.eventos_cuarentena, failures: !!data.eventos_fallas, assignee: data.asignado_correo || '', active: !!data.activo }));
        setEditing(!data.configurado);
    };
    useEffect(() => { load().catch(() => setMsg({ ok: false, text: 'No se pudo cargar la configuración de Jira.' })); }, []);

    const run = async (fn: () => Promise<void>) => {
        setBusy(true); setMsg(null);
        try { await fn(); } catch (e: any) { setMsg({ ok: false, text: e.response?.data?.message || 'Ocurrió un error.' }); }
        finally { setBusy(false); }
    };
    const save = () => run(async () => {
        const { data } = await api.put('/jira/config', form);
        setMsg({ ok: true, text: data.message }); setForm(f => ({ ...f, token: '' })); await load();
    });
    const test = () => run(async () => {
        const { data } = await api.post('/jira/test');
        setMsg({ ok: true, text: `Ticket de prueba creado: ${data.key}`, link: data.url }); await load();
    });
    const disconnect = () => { if (window.confirm('¿Desconectar Jira? Se borrará el token guardado. Los tickets existentes seguirán en Jira.')) run(async () => {
        await api.delete('/jira/config'); setMsg({ ok: true, text: 'Jira desconectado.' }); await load();
    }); };

    const set = (k: string, v: any) => setForm(f => ({ ...f, [k]: v }));
    const site = st?.sitio;

    return <div style={{ padding: 32, background: '#f8fafc', color: '#172033', minHeight: '100%' }}>
        <style>{`.jr-card{background:white;border-radius:12px;padding:20px;margin:20px 0;box-shadow:0 1px 2px rgba(15,23,42,.06)}
            .jr-card label{display:block;margin:12px 0;font-size:14px}.jr-card input[type=text],.jr-card input[type=password],.jr-card input[type=email]{display:block;margin-top:6px;padding:10px;border:1px solid #cbd5e1;border-radius:8px;width:100%;box-sizing:border-box}
            .jr-row{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:0 16px}
            .jr-check{display:flex !important;align-items:center;gap:8px}
            .jr-btn{display:inline-flex;align-items:center;gap:8px;padding:10px 16px;border:0;border-radius:8px;font-weight:600;cursor:pointer;background:#0052cc;color:white;margin-right:8px}
            .jr-ghost{background:#e2e8f0;color:#172033}.jr-danger{background:#fee2e2;color:#b91c1c}
            .jr-table{width:100%;border-collapse:collapse;font-size:14px}.jr-table th,.jr-table td{text-align:left;padding:9px;border-bottom:1px solid #e2e8f0}
            .jr-pill{display:inline-block;padding:2px 8px;border-radius:999px;font-size:12px;font-weight:600}
            .jr-steps li{margin:6px 0}`}</style>
        <h1 style={{ marginBottom: 4 }}>Jira</h1>
        <p style={{ color: '#64748b', marginTop: 0 }}>Los ataques bloqueados, los registros en cuarentena y las fallas operativas de tus bases se convierten en tickets de tu proyecto de Jira, y se cierran solos al resolverse.</p>

        {msg && <div className="jr-card" role="alert" style={{ borderLeft: `4px solid ${msg.ok ? '#16a34a' : '#dc2626'}`, padding: 14 }}>
            {msg.text} {msg.link && <a href={msg.link} target="_blank" rel="noopener noreferrer">Abrir en Jira <ExternalLink size={14} style={{ verticalAlign: -2 }} /></a>}
        </div>}

        {st?.configurado && !editing && <div className="jr-card">
            <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
                <div>
                    <h3 style={{ margin: 0, display: 'flex', alignItems: 'center', gap: 8 }}>
                        {st.ultimo_error ? <AlertTriangle color="#d97706" size={20} /> : <CheckCircle2 color="#16a34a" size={20} />}
                        {st.activo ? 'Conectado' : 'Pausado'} · proyecto {st.proyecto}
                    </h3>
                    <p style={{ margin: '8px 0 0', color: '#475569' }}><a href={`${site}/jira`} target="_blank" rel="noopener noreferrer">{site?.replace('https://', '')}</a> · {st.correo} · tipo de ticket: {st.tipo_issue_nombre}</p>
                    <p style={{ margin: '4px 0 0', color: '#475569', fontSize: 14 }}>
                        Ataques: <b>{st.eventos_ataques ? 'sí' : 'no'}</b> · Cuarentena: <b>{st.eventos_cuarentena ? 'sí' : 'no'}</b> · Fallas: <b>{st.eventos_fallas ? 'sí' : 'no'}</b> · Asignados a: <b>{st.asignado_nombre || 'nadie (sin aviso por correo)'}</b>
                        {st.ultimo_ok && <> · última sincronización {new Date(st.ultimo_ok).toLocaleString('es-PE')}</>}
                    </p>
                    {st.ultimo_error && <p style={{ color: '#b45309', fontSize: 14 }}>Último error: {st.ultimo_error}</p>}
                </div>
                <div>
                    <button className="jr-btn" disabled={busy} onClick={test}><Send size={16} />Enviar ticket de prueba</button>
                    <button className="jr-btn jr-ghost" disabled={busy} onClick={() => setEditing(true)}>Editar</button>
                    <button className="jr-btn jr-danger" disabled={busy} onClick={disconnect}><Trash2 size={16} />Desconectar</button>
                </div>
            </div>
        </div>}

        {editing && <div className="jr-card">
            <h3 style={{ marginTop: 0 }}>{st?.configurado ? 'Editar conexión' : 'Conectar con Jira'}</h3>
            {!st?.configurado && <ol className="jr-steps">
                <li>Crea un sitio gratis en <a href="https://www.atlassian.com/software/jira/free" target="_blank" rel="noopener noreferrer">Jira Cloud</a> (por ejemplo <code>tugrupo.atlassian.net</code>) y un proyecto, por ejemplo con clave <code>SEC</code>.</li>
                <li>Crea un token de API en <a href="https://id.atlassian.com/manage-profile/security/api-tokens" target="_blank" rel="noopener noreferrer">id.atlassian.com → Seguridad → Tokens de API</a>.</li>
                <li>Completa el formulario. DB-Shield verificará el acceso antes de guardar.</li>
            </ol>}
            <div className="jr-row">
                <label>Sitio de Jira<input type="text" value={form.site} placeholder="tugrupo.atlassian.net" onChange={e => set('site', e.target.value)} /></label>
                <label>Clave del proyecto<input type="text" value={form.project} maxLength={10} placeholder="SEC" onChange={e => set('project', e.target.value.toUpperCase())} /></label>
                <label>Correo de Atlassian<input type="email" value={form.email} onChange={e => set('email', e.target.value)} /></label>
                <label>Token de API<input type="password" value={form.token} autoComplete="off" placeholder={st?.configurado ? 'Déjalo vacío para conservar el actual' : 'ATATT…'} onChange={e => set('token', e.target.value)} /></label>
            </div>
            <label className="jr-check"><input type="checkbox" checked={form.attacks} onChange={e => set('attacks', e.target.checked)} />Crear tickets por ataques bloqueados por el proxy (agrupados por base, regla y origen)</label>
            <label className="jr-check"><input type="checkbox" checked={form.quarantine} onChange={e => set('quarantine', e.target.checked)} />Crear tickets por registros en cuarentena y cerrarlos al restaurar o depurar</label>
            <label className="jr-check"><input type="checkbox" checked={form.failures} onChange={e => set('failures', e.target.checked)} />Crear tickets por fallas operativas (base inaccesible, proxy detenido, certificado CA o clave API por vencer) y cerrarlos cuando se resuelvan</label>
            <label>Asignar tickets a (correo, opcional)<input type="email" value={form.assignee} placeholder="companero@correo.com" onChange={e => set('assignee', e.target.value)} />
                <span style={{ fontSize: 12, color: '#64748b' }}>Jira no te avisa por correo de los tickets que crea tu propio token. Asígnalos a otra persona del proyecto (o a una cuenta del equipo) para que reciba la notificación.</span></label>
            <label className="jr-check"><input type="checkbox" checked={form.active} onChange={e => set('active', e.target.checked)} />Integración activa</label>
            <p style={{ fontSize: 13, color: '#64748b' }}>El token se guarda cifrado (AES-GCM) y nunca se vuelve a mostrar. DB-Shield solo se conecta a <code>*.atlassian.net</code>; los tickets no incluyen consultas SQL ni contraseñas.</p>
            <button className="jr-btn" disabled={busy || !form.site || !form.email || !form.project || (!st?.configurado && !form.token)} onClick={save}>{busy ? 'Verificando…' : 'Verificar y guardar'}</button>
            {st?.configurado && <button className="jr-btn jr-ghost" disabled={busy} onClick={() => { setEditing(false); setMsg(null); }}>Cancelar</button>}
        </div>}

        {st?.configurado && <div className="jr-card" style={{ overflowX: 'auto' }}>
            <h3 style={{ marginTop: 0 }}>Tickets recientes</h3>
            {st.tickets.length ? <table className="jr-table">
                <thead><tr><th>Ticket</th><th>Tipo</th><th>Título</th><th>Repeticiones</th><th>Estado</th><th>Actualizado</th></tr></thead>
                <tbody>{st.tickets.map(t => <tr key={t.clave_jira}>
                    <td><a href={`${site}/browse/${t.clave_jira}`} target="_blank" rel="noopener noreferrer">{t.clave_jira}</a></td>
                    <td>{TIPOS[t.tipo] || t.tipo}</td>
                    <td>{t.titulo.replace('[DB-Shield] ', '')}</td>
                    <td>{t.repeticiones}</td>
                    <td><span className="jr-pill" style={{ background: t.estado === 'ABIERTO' ? '#dbeafe' : '#dcfce7', color: t.estado === 'ABIERTO' ? '#1d4ed8' : '#15803d' }}>
                        {t.estado === 'ABIERTO' ? 'Abierto' : MOTIVOS[t.motivo_cierre || ''] || 'Cerrado'}</span></td>
                    <td>{new Date(t.actualizado).toLocaleString('es-PE')}</td>
                </tr>)}</tbody>
            </table> : <p style={{ color: '#94a3b8' }}>Aún no hay tickets. Usa “Enviar ticket de prueba” o espera al próximo ataque bloqueado (se revisa cada minuto).</p>}
        </div>}

        <a
            href="/Guia_Jira_DB-Shield.pdf"
            target="_blank"
            rel="noopener noreferrer"
            title="Guía: cómo conectar Jira a DB-Shield"
            style={{
                position: 'fixed', right: 24, bottom: 24, zIndex: 50,
                display: 'flex', alignItems: 'center', gap: 9,
                background: '#0052cc', color: '#fff',
                padding: '12px 18px', borderRadius: 999,
                boxShadow: '0 6px 18px rgba(15,23,42,.28)',
                textDecoration: 'none', fontWeight: 700, fontSize: 14
            }}>
            <BookOpen size={18} /> Guía: conectar Jira
        </a>
    </div>;
}
