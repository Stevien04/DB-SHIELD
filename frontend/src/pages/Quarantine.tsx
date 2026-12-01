import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, Bug, Database, Eye, History, RefreshCw, RotateCcw, ShieldAlert, ShieldCheck, Trash2 } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import api from '../services/api';
import { ActionButton, Alert, Badge, Card, Modal, StatCard, StatGrid, Table, colors, formatDate, td, th } from '../components/ui';

type Threat = { id: number; clientDatabaseId: number; tableName: string; columnName?: string; recordPk: string; threatType: string; detectedAt: string;
    source?: 'FLAG' | 'EXTENSION'; originalPk?: string; appUser?: string; databaseUser?: string };
// Cambio registrado por el trigger de auditoría de la extensión dbshield.
type AuditRow = { id: number; momento: string; tabla: string; operacion: string; clave: string; antes: string | null; despues: string | null;
    usuario_bd: string; usuario_app: string | null; ip_cliente: string | null; ip_conexion: string | null };
type Connection = { id: number; name: string; host: string; active: boolean };
type Event = { id: string; timestamp: string; databaseUser: string; origin: string; decision: string; rule: string;
    appUser?: string; clientIp?: string; engine?: string; operation?: string; tableNames?: string; rowCount?: number };
type Confirm = { threat: Threat; purge: boolean };

const ruleText: Record<string, string> = {
    TAUTOLOGIA_OR: 'Inyección SQL (OR 1=1)', UNION_NO_PERMITIDO: 'Inyección SQL (UNION)', SQL_INVALIDO: 'SQL inválido',
    OPERACION_NO_PERMITIDA: 'Operación no permitida (DROP/ALTER)', CREACION_NO_PERMITIDA: 'Creación de tablas', ESCRITURA_SIN_FILTRO: 'UPDATE/DELETE sin WHERE',
    FUNCION_PELIGROSA: 'Función peligrosa', CONSULTA_DEMASIADO_GRANDE: 'Consulta demasiado grande', CAMBIO_SEGURIDAD_NO_PERMITIDO: 'Cambio de seguridad',
    ESCRITURA_CATALOGO_NO_PERMITIDA: 'Escritura en catálogo del sistema', LECTURA_MASIVA: 'Lectura masiva (posible extracción)'
};

/** Motivo de la extensión: "INYECCION_SQL:TAUTOLOGIA_OR" o "XSS". */
const reasonText = (motivo: string) => motivo === 'XSS' ? 'Script malicioso (XSS)'
    : motivo.startsWith('INYECCION_SQL:') ? 'Inyección SQL guardada · ' + (ruleText[motivo.slice(14)] || motivo.slice(14)) : motivo;

/** Columnas que cambiaron entre antes y después. */
function changes(row: AuditRow): string {
    const before = row.antes ? JSON.parse(row.antes) : {}; const after = row.despues ? JSON.parse(row.despues) : {};
    if (row.operacion === 'INSERT') return Object.entries(after).map(([k, v]) => `${k}=${JSON.stringify(v)}`).join(', ');
    if (row.operacion === 'DELETE') return Object.entries(before).map(([k, v]) => `${k}=${JSON.stringify(v)}`).join(', ');
    return Object.keys(after).filter(k => JSON.stringify(before[k]) !== JSON.stringify(after[k]))
        .map(k => `${k}: ${JSON.stringify(before[k])} → ${JSON.stringify(after[k])}`).join(', ');
}

export default function Quarantine() {
    const { role } = useAuth();
    const admin = role === 'ADMIN_DBA' || role === 'ROLE_ADMIN_DBA';
    const [threats, setThreats] = useState<Threat[]>([]);
    const [connections, setConnections] = useState<Connection[]>([]);
    const [databaseId, setDatabaseId] = useState('');
    const [blocks, setBlocks] = useState<Event[]>([]);
    const [blocksTotal, setBlocksTotal] = useState(0);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [blocksError, setBlocksError] = useState('');
    const [notice, setNotice] = useState('');
    const [confirm, setConfirm] = useState<Confirm | null>(null);
    const [inspect, setInspect] = useState<Event | null>(null);
    const [audit, setAudit] = useState<AuditRow[]>([]);
    const [auditError, setAuditError] = useState('');

    const reload = useCallback(async () => {
        setBusy(true); setError('');
        try {
            const [t, d] = await Promise.all([api.get<Threat[]>('/threats'), api.get<Connection[]>('/databases')]);
            setThreats(t.data);
            const active = d.data.filter(c => c.active);
            setConnections(active);
            setDatabaseId(current => current && active.some(c => String(c.id) === current) ? current : active.length ? String(active[0].id) : '');
        } catch { setThreats([]); setError('No se pudo consultar la cuarentena. Revisa la conexión, los permisos y las columnas de cuarentena configuradas.'); }
        finally { setBusy(false); }
    }, []);
    useEffect(() => { void reload(); }, [reload]);

    useEffect(() => {
        setBlocks([]); setBlocksTotal(0); setBlocksError('');
        if (!databaseId) return;
        let cancelled = false;
        const controller = new AbortController();
        const poll = async () => {
            try {
                const { data } = await api.get<{ content: Event[]; totalElements: number }>('/databases/' + databaseId + '/history', { params: { decision: 'blocked', size: 50 }, signal: controller.signal });
                if (!cancelled) { setBlocks(data.content); setBlocksTotal(data.totalElements); setBlocksError(''); }
            } catch { if (!cancelled) setBlocksError('No se pudieron consultar los bloqueos de esta base.'); }
        };
        void poll();
        // Auditoría de cambios dentro de la base (extensión dbshield).
        setAudit([]); setAuditError('');
        api.get<{ content: AuditRow[] }>('/databases/' + databaseId + '/audit-trail', { params: { limit: 50 }, signal: controller.signal })
            .then(({ data }) => { if (!cancelled) setAudit(data.content); })
            .catch(e => { if (!cancelled && e.name !== 'CanceledError') setAuditError('No se pudo leer la auditoría de esta base.'); });
        const timer = setInterval(() => void poll(), 5000);
        return () => { cancelled = true; controller.abort(); clearInterval(timer); };
    }, [databaseId]);

    async function act() {
        if (!confirm) return;
        const { threat, purge } = confirm;
        setBusy(true); setError(''); setNotice('');
        const path = '/threats/' + threat.clientDatabaseId + '/' + encodeURIComponent(threat.recordPk);
        try {
            if (purge) await api.delete(path); else await api.post(path + '/restore');
            setNotice(purge ? `Registro ${threat.recordPk} eliminado definitivamente.` : `Registro ${threat.recordPk} restaurado.`);
            setConfirm(null); await reload();
        } catch (e: any) { setError(e.response?.data?.message || 'No se pudo completar la operación en la base de origen.'); }
        finally { setBusy(false); }
    }

    const nameOf = (id: number) => connections.find(c => c.id === id)?.name || 'DB-' + id;

    return <div style={{ display: 'flex', flexDirection: 'column', minHeight: '100%', fontFamily: 'sans-serif', background: '#f8fafc' }}>
        <div style={{ background: 'linear-gradient(90deg, #4c1d95 0%, #be123c 100%)', padding: '3.5rem 3rem', color: 'white', boxShadow: '0 4px 10px rgba(0,0,0,0.1)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '20px', flexWrap: 'wrap' }}>
            <div>
                <h1 style={{ margin: '0 0 10px 0', fontSize: '2rem', fontWeight: 400, display: 'flex', alignItems: 'center', gap: '10px' }}><Bug size={32}/> Bóveda de Cuarentena</h1>
                <p style={{ margin: 0, fontSize: '1.1rem', opacity: 0.9 }}>Ataques bloqueados por el proxy y registros sospechosos aislados en tus bases de datos.</p>
            </div>
            <button disabled={busy} onClick={() => void reload()} style={{ background: 'rgba(255,255,255,0.2)', border: '1px solid rgba(255,255,255,0.4)', color: 'white', padding: '12px 24px', borderRadius: '50px', cursor: 'pointer', fontWeight: 'bold', fontSize: '1rem', display: 'flex', alignItems: 'center', gap: '8px' }}>
                <RefreshCw size={20}/> Actualizar
            </button>
        </div>

        <div style={{ padding: '3rem', display: 'flex', flexDirection: 'column', gap: '2rem' }}>
            {error && <Alert>{error}</Alert>}
            {notice && <Alert tone="success">{notice}</Alert>}
            <StatGrid>
                <StatCard icon={<ShieldAlert size={26}/>} label="Bloqueos del proxy" value={blocksTotal} color={colors.red} hint={databaseId ? 'En ' + nameOf(Number(databaseId)) : 'Selecciona una base'}/>
                <StatCard icon={<Bug size={26}/>} label="Registros en cuarentena" value={threats.length} color={colors.violet}/>
                <StatCard icon={<Database size={26}/>} label="Bases activas" value={connections.length} color={colors.blue}/>
            </StatGrid>

            <Card title="Bloqueos del proxy" icon={<ShieldAlert size={22} color={colors.red}/>} subtitle="Consultas que el proxy detuvo antes de llegar a la base. Se actualiza cada 5 segundos."
                right={<select aria-label="Base de datos" value={databaseId} onChange={e => setDatabaseId(e.target.value)} disabled={!connections.length}
                    style={{ padding: '10px 14px', border: '1px solid #cbd5e1', borderRadius: '8px', minWidth: '240px' }}>
                    {!connections.length && <option value="">No hay bases activas</option>}
                    {connections.map(c => <option key={c.id} value={c.id}>{c.name} — {c.host}</option>)}</select>}>
                {blocksError && <div style={{ marginBottom: '12px' }}><Alert>{blocksError}</Alert></div>}
                <Table columns={5} empty={!blocks.length && (databaseId ? 'Esta base no tiene ataques bloqueados registrados.' : 'Registra una base de datos para ver sus bloqueos.')}
                    head={<><th style={th}>Hora</th><th style={th}>Tipo de amenaza</th><th style={th}>Usuario / Origen</th><th style={th}>Fuente</th><th style={th}>Auditoría</th></>}>
                    {blocks.map(b => <tr key={b.id}>
                        <td style={{ ...td, color: colors.slate, whiteSpace: 'nowrap' }}>{formatDate(b.timestamp)}</td>
                        <td style={{ ...td, color: '#e11d48', fontWeight: 'bold' }}>{ruleText[b.rule] || b.rule || 'Regla de seguridad'}</td>
                        <td style={td}>{b.appUser ? <><b>{b.appUser}</b> · </> : null}{b.databaseUser || '—'}<br/><span style={{ color: '#94a3b8', fontSize: '0.85rem' }}>{b.clientIp || b.origin || '—'}</span></td>
                        <td style={td}><Badge color={colors.red}>Bloqueo real</Badge></td>
                        <td style={td}><ActionButton tone="blue" onClick={() => setInspect(b)}><Eye size={16}/> Inspeccionar</ActionButton></td>
                    </tr>)}
                </Table>
            </Card>

            <Card title="Registros en cuarentena" icon={<Bug size={22} color={colors.violet}/>} subtitle="Filas sospechosas: las marcadas en tu tabla de cuarentena y las que la extensión dbshield retuvo antes de escribirlas (inyección SQL o XSS guardados). Solo un administrador DBA puede restaurarlas o eliminarlas.">
                <Table columns={5} empty={!threats.length && (busy ? 'Consultando…' : 'No hay registros en cuarentena.')}
                    head={<><th style={th}>Base de datos</th><th style={th}>Tabla afectada</th><th style={th}>Registro</th><th style={th}>Detección</th><th style={th}>Acciones (DBA)</th></>}>
                    {threats.map(t => <tr key={t.clientDatabaseId + ':' + t.tableName + ':' + t.recordPk}>
                        <td style={{ ...td, fontWeight: 'bold' }}>{nameOf(t.clientDatabaseId)}</td>
                        <td style={td}>{t.tableName}{t.columnName ? <><br/><span style={{ color: '#94a3b8', fontSize: '0.85rem' }}>columna {t.columnName}</span></> : null}</td>
                        <td style={td}><code>{t.originalPk ?? t.recordPk}</code>{t.source === 'EXTENSION' && <><br/><Badge color={colors.violet}>Retenida: no se escribió</Badge></>}</td>
                        <td style={{ ...td, color: '#e11d48', fontWeight: 'bold' }}>{t.source === 'EXTENSION' ? reasonText(t.threatType) : t.threatType}
                            {(t.appUser || t.databaseUser) && <div style={{ color: '#64748b', fontWeight: 'normal', fontSize: '0.85rem' }}>{t.appUser ?? t.databaseUser}{t.detectedAt ? ' · ' + formatDate(t.detectedAt) : ''}</div>}</td>
                        <td style={td}>{admin ? <div style={{ display: 'flex', gap: '8px', flexWrap: 'wrap' }}>
                            <ActionButton tone="green" disabled={busy} onClick={() => setConfirm({ threat: t, purge: false })}><RotateCcw size={15}/> Restaurar</ActionButton>
                            <ActionButton tone="red" disabled={busy} onClick={() => setConfirm({ threat: t, purge: true })}><Trash2 size={15}/> Eliminar</ActionButton>
                        </div> : <span style={{ color: '#94a3b8' }}>Solo administradores</span>}</td>
                    </tr>)}
                </Table>
            </Card>

            <Card title="Auditoría de cambios" icon={<History size={22} color={colors.blue}/>} subtitle={'Quién cambió qué en ' + (databaseId ? nameOf(Number(databaseId)) : 'la base seleccionada') + ', con los valores de antes y después (trigger de la extensión dbshield, solo inserción).'}>
                {auditError && <div style={{ marginBottom: '12px' }}><Alert>{auditError}</Alert></div>}
                <Table columns={5} empty={!audit.length && !auditError && 'Sin cambios auditados. Para activarlo, el DBA ejecuta en la base: SELECT dbshield.audit_table(\'tabla\'); y autoriza al usuario de la conexión con SELECT dbshield.grant_access(\'usuario\');'}
                    head={<><th style={th}>Hora</th><th style={th}>Tabla · clave</th><th style={th}>Operación</th><th style={th}>Cambios</th><th style={th}>Quién</th></>}>
                    {audit.map(a => <tr key={a.id}>
                        <td style={{ ...td, color: colors.slate, whiteSpace: 'nowrap' }}>{formatDate(a.momento)}</td>
                        <td style={td}>{a.tabla}<br/><code>{a.clave ?? '—'}</code></td>
                        <td style={td}><Badge color={a.operacion === 'DELETE' ? colors.red : a.operacion === 'UPDATE' ? colors.violet : colors.green}>{a.operacion}</Badge></td>
                        <td style={{ ...td, fontFamily: 'monospace', fontSize: '0.85rem', wordBreak: 'break-word', maxWidth: 420 }}>{changes(a) || '—'}</td>
                        <td style={td}>{a.usuario_app ? <><b>{a.usuario_app}</b> · </> : null}{a.usuario_bd}<br/><span style={{ color: '#94a3b8', fontSize: '0.85rem' }}>{a.ip_cliente || a.ip_conexion || 'local'}</span></td>
                    </tr>)}
                </Table>
            </Card>
        </div>

        {inspect && <Modal title="Bloqueo interceptado" icon={<ShieldAlert size={26} color={colors.red}/>} width={620} onClose={() => setInspect(null)}>
            <p style={{ marginTop: 0, color: '#475569', lineHeight: 1.5 }}>Detalle real del bloqueo. Por seguridad, DB-Shield no guarda el texto completo de la consulta ni sus parámetros.</p>
            <div style={{ background: '#020617', padding: '1.5rem', borderRadius: '8px', color: '#4ade80', fontFamily: 'monospace', fontSize: '0.95rem', whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}>
                {`fecha:      ${formatDate(inspect.timestamp)}\nregla:      ${inspect.rule || '-'}\nmotivo:     ${ruleText[inspect.rule] || 'Regla de seguridad'}\nusuario_bd: ${inspect.databaseUser || '-'}\nusuario_app:${inspect.appUser ? ' ' + inspect.appUser : ' -'}\norigen:     ${inspect.origin || '-'}\nip_cliente: ${inspect.clientIp || '-'}\nmotor:      ${inspect.engine || 'postgresql'}\nresultado:  CONSULTA BLOQUEADA (no llegó a la base)`}
            </div>
        </Modal>}

        {confirm && <Modal title={confirm.purge ? 'Depuración irreversible' : 'Restaurar registro'} width={460} onClose={() => setConfirm(null)}>
            <div style={{ textAlign: 'center' }}>
                {confirm.purge ? <AlertTriangle size={56} color={colors.red}/> : <ShieldCheck size={56} color={colors.blue}/>}
                <p style={{ color: '#475569', margin: '1rem 0 2rem', lineHeight: 1.6, fontSize: '1.05rem' }}>
                    {confirm.threat.source === 'EXTENSION'
                        ? (confirm.purge ? `La fila retenida ${confirm.threat.originalPk ?? ''} se descartará y se borrará su contenido malicioso. Nunca llegó a la tabla. Esta acción no se puede deshacer.`
                            : `La fila retenida ${confirm.threat.originalPk ?? ''} se escribirá en ${confirm.threat.tableName} tal como llegó. Hazlo solo si confirmaste que no es un ataque.`)
                        : confirm.purge ? `Se eliminará definitivamente el registro ${confirm.threat.recordPk} de la base de origen. Esta acción no se puede deshacer.`
                        : `Se restaurará el registro ${confirm.threat.recordPk} en la base de origen y saldrá de cuarentena.`}</p>
                <div style={{ display: 'flex', gap: '15px' }}>
                    <button disabled={busy} onClick={() => void act()} style={{ flex: 1, background: confirm.purge ? colors.red : colors.green, color: 'white', border: 'none', padding: '12px', borderRadius: '50px', cursor: 'pointer', fontWeight: 'bold', fontSize: '1rem' }}>Aceptar</button>
                    <button onClick={() => setConfirm(null)} style={{ flex: 1, background: '#e2e8f0', color: '#475569', border: 'none', padding: '12px', borderRadius: '50px', cursor: 'pointer', fontWeight: 'bold', fontSize: '1rem' }}>Cancelar</button>
                </div>
            </div>
        </Modal>}
    </div>;
}
