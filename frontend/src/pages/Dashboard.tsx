import { useCallback, useEffect, useState } from 'react';
import { Calendar, CheckCircle2, Download, FileText, RefreshCw, Search, ShieldAlert, ShieldCheck } from 'lucide-react';
import api from '../services/api';
import { ActionButton, Alert, Badge, Card, Donut, Modal, Table, colors, formatDate, parseDate, td, th } from '../components/ui';

type Telemetry = { cpuPercent: number | null; heapUsedBytes: number; heapMaxBytes: number | null; sampledAt: string };
type ConnectionSummary = { id: number; name: string; owner: string; type: string; host: string; active: boolean; proxyEnabled: boolean; allowed: number; blocked: number };
type Summary = { allowed: number; blocked: number; allowed24h: number; blocked24h: number; failedLogins24h: number; blockedByRule: Record<string, number>; connections: ConnectionSummary[]; generatedAt: string };
type Event = { id: string; timestamp: string; databaseUser: string; origin: string; decision: string; rule: string };
type Page<T> = { content: T[]; totalElements: number; totalPages: number; number: number };
type Audit = { id: number; timestamp: string; username: string; action: string; details: string };
type Integrity = { valid: boolean; checkedRecords: number; legacyRecords: number; message: string };

/** Categorías de ataque a partir de las reglas reales del proxy (sql-proxy/policy.py). */
const categories = [
    { label: 'Inyección SQL (OR 1=1, UNION)', color: '#ef4444', rules: ['TAUTOLOGIA_OR', 'UNION_NO_PERMITIDO', 'SQL_INVALIDO'] },
    { label: 'Operaciones destructivas (DROP, ALTER)', color: '#f97316', rules: ['OPERACION_NO_PERMITIDA', 'CREACION_NO_PERMITIDA'] },
    { label: 'Escritura masiva sin WHERE', color: '#8b5cf6', rules: ['ESCRITURA_SIN_FILTRO'] },
    { label: 'Funciones peligrosas del servidor', color: '#3b82f6', rules: ['FUNCION_PELIGROSA', 'CONSULTA_DEMASIADO_GRANDE'] },
    { label: 'Evasión de privilegios', color: '#f59e0b', rules: ['CAMBIO_SEGURIDAD_NO_PERMITIDO', 'ESCRITURA_CATALOGO_NO_PERMITIDA'] },
    { label: 'Otros ataques', color: '#64748b', rules: [] as string[] }
];
const ruleText: Record<string, string> = {
    TAUTOLOGIA_OR: 'Inyección SQL (condición siempre verdadera)', UNION_NO_PERMITIDO: 'Inyección SQL (UNION)', SQL_INVALIDO: 'SQL inválido',
    OPERACION_NO_PERMITIDA: 'Operación no permitida', CREACION_NO_PERMITIDA: 'Creación de tablas', ESCRITURA_SIN_FILTRO: 'UPDATE/DELETE sin WHERE',
    FUNCION_PELIGROSA: 'Función peligrosa', CONSULTA_DEMASIADO_GRANDE: 'Consulta demasiado grande', CAMBIO_SEGURIDAD_NO_PERMITIDO: 'Cambio de seguridad',
    ESCRITURA_CATALOGO_NO_PERMITIDA: 'Escritura en catálogo del sistema'
};
const pct = (part: number, total: number) => total > 0 ? part / total * 100 : null;
const n = (v: number) => v.toLocaleString('es-PE');
const escapeHtml = (s: string) => s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]!));
const localDay = (iso: string) => { const d = parseDate(iso); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; };

export default function Dashboard() {
    const [summary, setSummary] = useState<Summary | null>(null);
    const [telemetry, setTelemetry] = useState<Telemetry | null>(null);
    const [error, setError] = useState('');
    const [loading, setLoading] = useState(false);
    const [search, setSearch] = useState('');
    const [selected, setSelected] = useState<ConnectionSummary | null>(null);
    const [events, setEvents] = useState<Event[]>([]);
    const [eventPage, setEventPage] = useState<Page<Event> | null>(null);
    const [eventsError, setEventsError] = useState('');
    const [day, setDay] = useState('');
    const [showSafe, setShowSafe] = useState(true);
    const [showAttacks, setShowAttacks] = useState(true);
    const [audits, setAudits] = useState<Page<Audit> | null>(null);
    const [auditPage, setAuditPage] = useState(0);
    const [auditUser, setAuditUser] = useState('');
    const [auditAction, setAuditAction] = useState('');
    const [auditError, setAuditError] = useState('');
    const [integrity, setIntegrity] = useState<Integrity | null>(null);
    const [checking, setChecking] = useState(false);

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try {
            const [s, t] = await Promise.all([api.get<Summary>('/admin/security-summary'), api.get<Telemetry>('/admin/telemetry')]);
            setSummary(s.data); setTelemetry(t.data);
        } catch { setError('No se pudo consultar el servidor. Reintenta para obtener datos actuales.'); }
        finally { setLoading(false); }
    }, []);
    useEffect(() => { void reload(); const t = setInterval(() => void reload(), 15000); return () => clearInterval(t); }, [reload]);

    useEffect(() => {
        const abort = new AbortController();
        setAuditError('');
        api.get<Page<Audit>>('/audit-log/page', { params: { page: auditPage, size: 15, username: auditUser || undefined, action: auditAction || undefined }, signal: abort.signal })
            .then(r => setAudits(r.data)).catch(() => { if (!abort.signal.aborted) { setAudits(null); setAuditError('No se pudo consultar la bitácora.'); } });
        return () => abort.abort();
    }, [auditPage, auditUser, auditAction]);

    async function loadEvents(c: ConnectionSummary, page: number) {
        setEventsError('');
        try {
            const { data } = await api.get<Page<Event>>('/databases/' + c.id + '/history', { params: { page, size: 200 } });
            setEventPage(data); setEvents(prev => page === 0 ? data.content : [...prev, ...data.content]);
        } catch { setEventsError('No se pudo consultar el historial de esta base.'); }
    }
    function openHistory(c: ConnectionSummary) {
        setSelected(c); setEvents([]); setEventPage(null); setDay(''); setShowSafe(true); setShowAttacks(true); void loadEvents(c, 0);
    }
    async function verify() {
        setChecking(true); setIntegrity(null); setAuditError('');
        try { setIntegrity((await api.get<Integrity>('/audit-log/integrity')).data); }
        catch { setAuditError('No se pudo verificar la integridad de la bitácora.'); }
        finally { setChecking(false); }
    }

    const total = summary ? summary.allowed + summary.blocked : 0;
    const counts = categories.map(() => 0);
    if (summary) for (const [rule, count] of Object.entries(summary.blockedByRule)) {
        const index = categories.findIndex(c => c.rules.includes(rule));
        counts[index < 0 ? categories.length - 1 : index] += count;
    }
    const totalBlocked = counts.reduce((a, b) => a + b, 0);
    const scale = Math.max(1, ...counts);
    const heap = telemetry?.heapMaxBytes ? telemetry.heapUsedBytes / telemetry.heapMaxBytes * 100 : null;
    const connections = (summary?.connections || []).filter(c => (c.name + ' ' + c.type + ' ' + c.owner).toLowerCase().includes(search.toLowerCase()));
    const visible = events.filter(e => (!day || localDay(e.timestamp) === day) && (e.decision === 'blocked' ? showAttacks : showSafe));

    function exportPdf() {
        if (!selected) return;
        const win = window.open('', '_blank');
        if (!win) { setEventsError('El navegador bloqueó la ventana del reporte. Permite las ventanas emergentes para este sitio.'); return; }
        const rows = visible.map(e => `<tr><td>${escapeHtml(formatDate(e.timestamp))}</td><td>${escapeHtml(e.origin)}</td><td>${escapeHtml(e.databaseUser)}</td>
            <td class="${e.decision === 'blocked' ? 'attack' : 'safe'}">${e.decision === 'blocked' ? 'ATAQUE BLOQUEADO' : 'PERMITIDA'}</td><td>${escapeHtml(e.rule ? (ruleText[e.rule] || e.rule) : '-')}</td></tr>`).join('');
        win.document.write(`<!DOCTYPE html><html><head><meta charset="utf-8"><title>Reporte DB-Shield - ${escapeHtml(selected.name)}</title><style>
            body{font-family:'Segoe UI',Arial,sans-serif;color:#1e293b;padding:40px}.header{text-align:center;border-bottom:2px solid #1e293b;padding-bottom:20px;margin-bottom:30px}
            .header h1{margin:0;text-transform:uppercase;letter-spacing:2px}.header p{margin:5px 0 0;color:#64748b}.info{display:flex;justify-content:space-between;margin-bottom:30px;background:#f8fafc;padding:15px;border:1px solid #e2e8f0}
            table{width:100%;border-collapse:collapse}th,td{border:1px solid #cbd5e1;padding:10px;text-align:left;font-size:13px}th{background:#f1f5f9}.attack{color:#ef4444;font-weight:bold}.safe{color:#10b981}
            .footer{margin-top:40px;text-align:center;font-size:12px;color:#94a3b8}</style></head><body>
            <div class="header"><h1>Reporte de Seguridad DB-Shield</h1><p>Historial de inspección del proxy SQL</p></div>
            <div class="info"><div><strong>Base de datos:</strong> ${escapeHtml(selected.name)} &nbsp;|&nbsp; <strong>Motor:</strong> ${escapeHtml(selected.type)}<br><strong>Propietario:</strong> ${escapeHtml(selected.owner)}<br><strong>Fecha:</strong> ${day || 'Todas las fechas cargadas'}</div>
            <div style="text-align:right"><strong>Registros:</strong> ${visible.length}<br><strong>Bloqueadas:</strong> ${visible.filter(e => e.decision === 'blocked').length}<br><strong>Generado:</strong> ${escapeHtml(new Date().toLocaleString('es-PE'))}</div></div>
            <table><thead><tr><th>Fecha y hora</th><th>IP de origen</th><th>Usuario BD</th><th>Resultado</th><th>Regla</th></tr></thead><tbody>${rows || '<tr><td colspan="5" style="text-align:center">No hay registros para los filtros seleccionados.</td></tr>'}</tbody></table>
            <div class="footer">Reporte generado por DB-Shield. Por seguridad no se almacena el texto de las consultas SQL. CONFIDENCIAL.</div>
            <script>window.onload=()=>{window.print();}</script></body></html>`);
        win.document.close();
    }

    return <div style={{ padding: '30px', color: '#1e293b', minHeight: '100%', background: '#f8fafc' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: '16px', flexWrap: 'wrap' }}>
            <div><h1 style={{ margin: '0 0 10px', fontSize: '2rem' }}>Dashboard de Reportes</h1>
                <p style={{ color: '#64748b', margin: '0 0 30px' }}>Vista general del estado de seguridad y rendimiento de DB-Shield. Datos reales, actualizados cada 15 segundos.</p></div>
            <button disabled={loading} onClick={() => void reload()} style={{ display: 'flex', alignItems: 'center', gap: '8px', background: 'white', border: '1px solid #cbd5e1', padding: '10px 16px', borderRadius: '8px', cursor: 'pointer', fontWeight: 'bold', color: '#334155' }}><RefreshCw size={16}/> {loading ? 'Consultando…' : 'Actualizar'}</button>
        </div>
        {error && <div style={{ marginBottom: '20px' }}><Alert>{error}</Alert></div>}

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(230px, 1fr))', gap: '20px' }}>
            <Donut percent={pct(summary?.allowed ?? 0, total)} color={colors.green} label="Consultas Seguras" detail={summary ? `${n(summary.allowed)} de ${n(total)} consultas inspeccionadas` : undefined}/>
            <Donut percent={pct(summary?.blocked ?? 0, total)} color={colors.red} label="Ataques Interceptados" detail={summary ? `${n(summary.blocked)} bloqueadas · ${n(summary.blocked24h)} en 24 h` : undefined}/>
            <Donut percent={telemetry?.cpuPercent ?? null} color={colors.amber} label="Uso de CPU del Backend" detail="Proceso de DB-Shield"/>
            <Donut percent={heap} color={colors.blue} label="Memoria JVM en Uso" detail={telemetry ? `${(telemetry.heapUsedBytes / 1048576).toFixed(0)} MiB utilizados` : undefined}/>
        </div>

        <div style={{ marginTop: '30px' }}><Card>
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: '16px', flexWrap: 'wrap', marginBottom: '24px' }}>
                <div><h3 style={{ margin: '0 0 8px', display: 'flex', alignItems: 'center', gap: '10px' }}><ShieldAlert size={22} color={colors.red}/> Tipos de ataques bloqueados por el proxy</h3>
                    <p style={{ margin: 0, color: '#64748b', fontSize: '0.9rem' }}>Consultas rechazadas por la política SQL, agrupadas según la regla que las detuvo.{summary ? ` Logins fallidos en 24 h: ${n(summary.failedLogins24h)}.` : ''}</p></div>
                <span style={{ background: '#fef2f2', color: '#dc2626', borderRadius: '8px', padding: '10px 16px', fontWeight: 'bold' }}>{n(totalBlocked)} bloqueados</span>
            </div>
            <div style={{ overflowX: 'auto' }}><div style={{ minWidth: '460px', display: 'grid', gap: '18px' }}>
                {categories.map((c, i) => <div key={c.label} style={{ display: 'grid', gridTemplateColumns: '260px minmax(100px, 1fr) 90px', alignItems: 'center', gap: '16px' }}>
                    <span style={{ color: '#475569', fontSize: '0.9rem' }}>{c.label}</span>
                    <div role="img" aria-label={`${c.label}: ${counts[i]} ataques bloqueados`} style={{ height: '28px', background: '#f1f5f9', borderRadius: '6px', overflow: 'hidden' }}>
                        <div style={{ height: '100%', width: `${counts[i] / scale * 100}%`, background: c.color, borderRadius: '6px', transition: 'width 0.3s' }}/></div>
                    <span style={{ textAlign: 'right', fontWeight: 'bold' }}>{n(counts[i])} <span style={{ fontWeight: 'normal', color: '#94a3b8', fontSize: '0.75rem' }}>({totalBlocked ? Math.round(counts[i] / totalBlocked * 100) : 0}%)</span></span>
                </div>)}
            </div></div>
            {totalBlocked === 0 && <p style={{ margin: '20px 0 0', color: '#64748b', textAlign: 'center' }}>Aún no hay ataques bloqueados registrados.</p>}
        </Card></div>

        <div style={{ marginTop: '30px' }}><Card title="Buscador de Actividad" right={<div style={{ position: 'relative' }}>
            <Search size={18} style={{ position: 'absolute', left: '10px', top: '10px', color: '#94a3b8' }}/>
            <input type="search" aria-label="Buscar base de datos" placeholder="Buscar base de datos..." value={search} onChange={e => setSearch(e.target.value)} style={{ padding: '8px 10px 8px 35px', borderRadius: '6px', border: '1px solid #cbd5e1', outline: 'none', width: '280px', maxWidth: '100%' }}/></div>}>
            <Table columns={6} empty={!connections.length && (summary ? 'No se encontraron bases de datos.' : 'Consultando…')}
                head={<><th style={th}>Base de Datos</th><th style={th}>Tipo</th><th style={th}>Propietario</th><th style={th}>Consultas Totales</th><th style={th}>Amenazas Bloqueadas</th><th style={th}>Estado</th></>}>
                {connections.map(c => <tr key={c.id} onClick={() => openHistory(c)} style={{ cursor: 'pointer' }} title="Ver historial"
                    onMouseOver={e => e.currentTarget.style.background = '#f8fafc'} onMouseOut={e => e.currentTarget.style.background = 'transparent'}>
                    <td style={{ ...td, fontWeight: 'bold', color: colors.sky }}>{c.name}</td>
                    <td style={{ ...td, color: colors.slate }}>{c.type}</td>
                    <td style={{ ...td, color: colors.slate }}>{c.owner}</td>
                    <td style={td}>{n(c.allowed + c.blocked)}</td>
                    <td style={{ ...td, fontWeight: 'bold', color: c.blocked ? colors.red : colors.slate }}>{n(c.blocked)}</td>
                    <td style={td}>{!c.active ? <Badge color={colors.slate}>Deshabilitada</Badge> : c.proxyEnabled ? <Badge color={colors.green}>Protegida</Badge> : <Badge color={colors.amber}>Sin proxy</Badge>}</td>
                </tr>)}
            </Table>
            <p style={{ margin: '16px 0 0', color: '#94a3b8', fontSize: '0.8rem' }}>Haz clic en una base para ver su historial. Por seguridad, DB-Shield no guarda el texto de las consultas: se registra el resultado y la regla aplicada.</p>
        </Card></div>

        <div style={{ marginTop: '30px' }}><Card title="Bitácora de acciones" icon={<FileText size={22} color={colors.blue}/>}
            subtitle="Registro inalterable de acciones: cada entrada se encadena con el hash de la anterior. Los eventos PRE registran una intención antes de ejecutarla."
            right={<ActionButton tone="blue" disabled={checking} onClick={() => void verify()}><ShieldCheck size={16}/> {checking ? 'Verificando…' : 'Verificar integridad'}</ActionButton>}>
            <div style={{ display: 'flex', gap: '10px', flexWrap: 'wrap', marginBottom: '16px' }}>
                <input aria-label="Usuario exacto" placeholder="Usuario exacto" value={auditUser} onChange={e => { setAuditUser(e.target.value); setAuditPage(0); }} style={{ padding: '8px 12px', borderRadius: '6px', border: '1px solid #cbd5e1' }}/>
                <input aria-label="Acción exacta" placeholder="Acción exacta, p. ej. LOGIN" value={auditAction} onChange={e => { setAuditAction(e.target.value); setAuditPage(0); }} style={{ padding: '8px 12px', borderRadius: '6px', border: '1px solid #cbd5e1' }}/>
            </div>
            {auditError && <div style={{ marginBottom: '12px' }}><Alert>{auditError}</Alert></div>}
            {integrity && <div style={{ marginBottom: '12px' }}><Alert tone={integrity.valid ? 'success' : 'error'}>{integrity.message}. {integrity.checkedRecords} registros revisados.{integrity.legacyRecords > 0 && ` ${integrity.legacyRecords} registros antiguos solo permiten verificar enlaces.`}</Alert></div>}
            <Table columns={4} empty={!!audits && !audits.content.length && 'No hay registros para este filtro.'}
                head={<><th style={th}>Fecha</th><th style={th}>Usuario</th><th style={th}>Acción</th><th style={th}>Detalle</th></>}>
                {audits?.content.map(a => <tr key={a.id}><td style={{ ...td, whiteSpace: 'nowrap', fontSize: '0.9rem' }}>#{a.id} · {formatDate(a.timestamp)}</td><td style={td}>{a.username}</td>
                    <td style={{ ...td, fontWeight: 'bold', color: a.action.includes('FAIL') ? colors.red : colors.blue }}>{a.action}</td><td style={{ ...td, fontSize: '0.9rem' }}>{a.details}</td></tr>)}
            </Table>
            {audits && <div style={{ display: 'flex', justifyContent: 'flex-end', alignItems: 'center', gap: '12px', marginTop: '16px', color: '#64748b', fontSize: '0.9rem' }}>
                <span>{n(audits.totalElements)} registros</span>
                <ActionButton disabled={auditPage === 0} onClick={() => setAuditPage(p => p - 1)}>Anterior</ActionButton>
                <span>{auditPage + 1} / {Math.max(1, audits.totalPages)}</span>
                <ActionButton disabled={auditPage + 1 >= audits.totalPages} onClick={() => setAuditPage(p => p + 1)}>Siguiente</ActionButton></div>}
        </Card></div>

        {selected && <Modal title={'Historial: ' + selected.name} width={860} onClose={() => setSelected(null)}
            actions={<button onClick={exportPdf} style={{ display: 'flex', alignItems: 'center', gap: '8px', background: colors.sky, color: 'white', border: 'none', padding: '8px 16px', borderRadius: '6px', cursor: 'pointer', fontWeight: 'bold' }}><Download size={18}/> Exportar PDF</button>}>
            <div style={{ display: 'flex', gap: '20px', flexWrap: 'wrap', alignItems: 'center', marginBottom: '20px' }}>
                <div style={{ position: 'relative' }}><Calendar size={18} style={{ position: 'absolute', left: '10px', top: '10px', color: '#94a3b8' }}/>
                    <input type="date" aria-label="Filtrar por fecha" value={day} onChange={e => setDay(e.target.value)} style={{ padding: '8px 10px 8px 35px', borderRadius: '6px', border: '1px solid #cbd5e1' }}/></div>
                {day && <ActionButton onClick={() => setDay('')}>Todas las fechas</ActionButton>}
                <label style={{ display: 'flex', alignItems: 'center', gap: '8px', cursor: 'pointer', color: '#334155', fontWeight: 'bold' }}>
                    <input type="checkbox" checked={showSafe} onChange={e => setShowSafe(e.target.checked)} style={{ width: '18px', height: '18px', accentColor: colors.green }}/><CheckCircle2 size={18} color={colors.green}/> Consultas permitidas</label>
                <label style={{ display: 'flex', alignItems: 'center', gap: '8px', cursor: 'pointer', color: '#334155', fontWeight: 'bold' }}>
                    <input type="checkbox" checked={showAttacks} onChange={e => setShowAttacks(e.target.checked)} style={{ width: '18px', height: '18px', accentColor: colors.red }}/><ShieldAlert size={18} color={colors.red}/> Ataques</label>
            </div>
            {eventsError && <div style={{ marginBottom: '12px' }}><Alert>{eventsError}</Alert></div>}
            <div style={{ background: '#f1f5f9', borderRadius: '10px', padding: '16px', display: 'flex', flexDirection: 'column', gap: '12px' }}>
                {!eventPage && !eventsError && <p style={{ textAlign: 'center', color: '#64748b' }}>Consultando historial…</p>}
                {eventPage && !visible.length && <p style={{ textAlign: 'center', color: '#64748b', padding: '30px 0' }}>No se encontraron registros para estos filtros.</p>}
                {visible.map(e => <div key={e.id} style={{ display: 'flex', alignItems: 'center', gap: '15px', padding: '15px', background: 'white', borderRadius: '8px', boxShadow: '0 1px 3px rgba(0,0,0,0.1)', borderLeft: `5px solid ${e.decision === 'blocked' ? colors.red : colors.green}` }}>
                    {e.decision === 'blocked' ? <ShieldAlert color={colors.red} size={24}/> : <CheckCircle2 color={colors.green} size={24}/>}
                    <div style={{ flex: 1 }}>
                        <div style={{ fontSize: '0.85rem', color: '#64748b', marginBottom: '6px' }}>{formatDate(e.timestamp)} • IP: {e.origin} • Usuario BD: {e.databaseUser}</div>
                        <div style={{ fontWeight: 'bold', color: e.decision === 'blocked' ? colors.red : '#0f172a' }}>{e.decision === 'blocked' ? 'Ataque bloqueado — ' + (ruleText[e.rule] || e.rule || 'regla de seguridad') : 'Consulta permitida por la política'}</div>
                    </div>
                </div>)}
                {eventPage && eventPage.number + 1 < eventPage.totalPages && <div style={{ textAlign: 'center' }}><ActionButton tone="blue" onClick={() => void loadEvents(selected, eventPage.number + 1)}>Cargar registros anteriores</ActionButton></div>}
            </div>
            {eventPage && <p style={{ margin: '12px 0 0', color: '#94a3b8', fontSize: '0.8rem' }}>Mostrando {n(visible.length)} de {n(events.length)} registros cargados ({n(eventPage.totalElements)} en total).</p>}
        </Modal>}
    </div>;
}
