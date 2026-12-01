import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { ShieldCheck, ShieldAlert, Cpu, Server, FileText, Code2, KeyRound, RefreshCw, X } from 'lucide-react';
import api from '../services/api';
import { CopyBlock } from './ProxyPanel';
import ProxyPanel from './ProxyPanel';
import ApiIntegration from './ApiIntegration';

type Mode = 'ENGINE' | 'CUSTOMER_AGENT' | 'DBSHIELD_SERVER' | 'NONE';
type Link_ = {
    agentId?: number; name?: string; kind?: string; keyPrefix?: string; online?: boolean;
    lastHeartbeat?: string | null; version?: string | null; port?: number | null;
    details?: { serverVersion?: string; mode?: string; enabled?: boolean; pendingEvents?: number };
};
type Row = {
    id: number; name: string; host: string; port: number; engine: 'postgresql' | 'mysql';
    active: boolean; sslEnabled: boolean; mode: Mode; link?: Link_;
    blockedToday: number; detectedToday: number;
    lastAlert?: { rule: string; timestamp: string; decision: string; source: string };
};
type Agent = { id: number; name: string; kind: string; prefix: string; active: boolean; online: boolean; lastHeartbeat: string | null; version: string | null; connections: { id: number; name: string; port: number }[] };
type Tab = 'bases' | 'agentes' | 'logs' | 'sdk' | 'api';

const ORIGIN = window.location.origin;
const engineName = (e: string) => (e === 'mysql' ? 'MySQL' : 'PostgreSQL');
const ago = (iso?: string | null) => {
    if (!iso) return 'nunca';
    const s = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 1000));
    if (s < 60) return `hace ${s} s`;
    if (s < 3600) return `hace ${Math.round(s / 60)} min`;
    if (s < 86400) return `hace ${Math.round(s / 3600)} h`;
    return `hace ${Math.round(s / 86400)} d`;
};
const errorText = (e: any, fallback: string) => e?.response?.data?.message || fallback;

function Badge({ tone, children }: { tone: 'ok' | 'warn' | 'bad' | 'info'; children: React.ReactNode }) {
    const colors = { ok: ['#dcfce7', '#166534'], warn: ['#fef3c7', '#92400e'], bad: ['#fee2e2', '#991b1b'], info: ['#e0f2fe', '#075985'] }[tone];
    return <span className="pr-badge" style={{ background: colors[0], color: colors[1] }}>{children}</span>;
}

/** Pasos para instalar DB-Shield dentro del motor, con la clave recién creada. */
function InstallSteps({ row, keyValue }: { row: Row; keyValue: string }) {
    if (row.engine === 'mysql') {
        const cnf = `mode = block\nexempt_users = root\nevents_dir = /var/lib/mysql-files/dbshield_events\ncontrol_url = ${ORIGIN}\nagent_key = ${keyValue}`;
        return <>
            <p>DB-Shield se instala como <strong>plugin de MySQL 8.0 u 8.4</strong> en tu servidor. Revisa cada consulta antes de ejecutarla y avisa a este panel.</p>
            <CopyBlock title="1. Descarga el plugin y cópialo a la carpeta de plugins" code={`curl -fLO ${ORIGIN}/descargas/dbshield-mysql8-linux-x86_64.tar.gz\ntar -xzf dbshield-mysql8-linux-x86_64.tar.gz\nsudo cp dbshield.so "$(mysql -uroot -p -N -e 'SELECT @@plugin_dir')"`} />
            <CopyBlock title="2. Crea /etc/mysql/dbshield.cnf" code={cnf} />
            <CopyBlock title="3. Prepara la carpeta de eventos" code={`sudo mkdir -p /var/lib/mysql-files/dbshield_events\nsudo chown mysql:mysql /var/lib/mysql-files/dbshield_events\nsudo chmod 600 /etc/mysql/dbshield.cnf && sudo chown mysql /etc/mysql/dbshield.cnf`} />
            <CopyBlock title="4. Instálalo (queda activo también tras reiniciar)" code={`INSTALL PLUGIN dbshield SONAME 'dbshield.so';`} />
            <p>Reconecta tu aplicación después de instalarlo. <strong>root</strong> queda exento para tus migraciones; tu aplicación debe usar otro usuario. Prueba: <code>SELECT 1 WHERE 0=1 OR 1=1;</code> debe devolver el error 3164.</p>
        </>;
    }
    const conf = `shared_preload_libraries = 'dbshield'\ndbshield.control_url = '${ORIGIN}'\ndbshield.agent_key = '${keyValue}'`;
    return <>
        <p>DB-Shield se instala como <strong>extensión de PostgreSQL 15, 16 o 17</strong> (Debian/Ubuntu). Revisa cada consulta dentro del motor y avisa a este panel.</p>
        <CopyBlock title="1. Descarga e instala la extensión (cambia 16 por tu versión)" code={`curl -fLO ${ORIGIN}/descargas/dbshield-pg16-linux-x86_64.tar.gz\nsudo tar -xzf dbshield-pg16-linux-x86_64.tar.gz -C /`} />
        <CopyBlock title="2. Agrega estas líneas a postgresql.conf" code={conf} />
        <CopyBlock title="3. Reinicia PostgreSQL y crea la extensión en tu base" code={`sudo systemctl restart postgresql\nsudo -u postgres psql -d ${row.name} -c 'CREATE EXTENSION IF NOT EXISTS dbshield'\nsudo -u postgres psql -d ${row.name} -c 'SELECT * FROM dbshield.status()'`} />
        <p>Los superusuarios quedan exentos para tus migraciones; tu aplicación debe usar un usuario normal. Prueba: <code>SELECT 1 WHERE 0=1 OR 1=1;</code> debe devolver SQLSTATE 42501.</p>
    </>;
}

function BaseCard({ row, onChanged }: { row: Row; onChanged: () => void }) {
    const [key, setKey] = useState('');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [showTunnel, setShowTunnel] = useState(false);
    const install = async () => {
        if (row.mode === 'ENGINE' && !window.confirm('Se creará una clave nueva y la actual dejará de funcionar. ¿Continuar?')) return;
        setBusy(true); setError('');
        try { const { data } = await api.post(`/protection/${row.id}/engine`); setKey(data.key); onChanged(); }
        catch (e) { setError(errorText(e, 'No se pudo crear la clave.')); }
        finally { setBusy(false); }
    };
    const disable = async () => {
        if (!window.confirm('La base quedará sin protección configurada y su clave dejará de funcionar. ¿Continuar?')) return;
        setBusy(true); setError('');
        try { await api.delete(`/protection/${row.id}`); setKey(''); onChanged(); }
        catch (e) { setError(errorText(e, 'No se pudo cambiar la protección.')); }
        finally { setBusy(false); }
    };
    const l = row.link;
    const engineLabel = row.engine === 'mysql' ? 'plugin' : 'extensión';
    let status: React.ReactNode;
    if (row.mode === 'ENGINE') status = l?.online ? <Badge tone="ok"><Cpu size={14} /> DB-Shield en tu motor · conectado</Badge>
        : <Badge tone="warn">Esperando la conexión de la {engineLabel}</Badge>;
    else if (row.mode === 'CUSTOMER_AGENT') status = l?.online ? <Badge tone="ok"><Server size={14} /> Agente en tu nube · conectado</Badge> : <Badge tone="warn">Agente en tu nube sin reportar</Badge>;
    else if (row.mode === 'DBSHIELD_SERVER') status = <Badge tone="info">Por el servidor de DB-Shield (túnel)</Badge>;
    else status = <Badge tone="bad"><ShieldAlert size={14} /> Sin protección</Badge>;

    return <div className="pr-card">
        <div className="pr-card-head">
            <div><div className="pr-title">{row.name} · {engineName(row.engine)}</div><div className="pr-muted">{row.host}:{row.port}{!row.active && ' · deshabilitada'}</div></div>
            {status}
        </div>
        {row.mode !== 'NONE' && <div className="pr-stats">
            <span><strong>{row.blockedToday}</strong> bloqueos hoy</span>
            <span><strong>{row.detectedToday}</strong> detecciones hoy</span>
            {row.lastAlert && <span>Última alerta: {row.lastAlert.rule} ({ago(row.lastAlert.timestamp)}){row.lastAlert.source === 'provider-log' && ' · logs del proveedor'}</span>}
            {l?.agentId && <span>Último aviso {ago(l.lastHeartbeat)}{l.details?.serverVersion ? ` · ${l.details.serverVersion}` : ''}{l.details?.mode === 'detect' ? ' · modo detección' : ''}{l.details?.pendingEvents ? ` · ${l.details.pendingEvents} eventos por enviar` : ''}</span>}
            {row.mode === 'CUSTOMER_AGENT' && l?.port && <span>Agente «{l.name}», puerto {l.port}</span>}
        </div>}
        {row.mode === 'NONE' && <p className="pr-muted">Elige dónde corre DB-Shield para esta base. Si está en tu propio servidor, instálalo dentro del motor. Si está en un proveedor (AWS RDS, Azure, Aiven…), usa un agente en tu nube desde la pestaña <strong>Agentes en tu nube</strong>.</p>}
        <div className="pr-actions">
            {(row.mode === 'NONE' || row.mode === 'DBSHIELD_SERVER') && <button className="pr-primary" disabled={busy} onClick={install}><Cpu size={16} /> Instalar DB-Shield en mi motor</button>}
            {row.mode === 'ENGINE' && <button disabled={busy} onClick={install}><RefreshCw size={16} /> Regenerar clave y ver pasos</button>}
            {row.mode !== 'NONE' && <button disabled={busy} onClick={disable}>Quitar protección</button>}
            {row.mode === 'NONE' && row.sslEnabled && <button onClick={() => setShowTunnel(v => !v)}>Usar el servidor de DB-Shield</button>}
        </div>
        {error && <p role="alert" className="pr-error">{error}</p>}
        {key && <div className="pr-install">
            <div className="pr-install-head"><h3><KeyRound size={18} /> Clave de esta base (solo se muestra ahora)</h3><button aria-label="Cerrar" onClick={() => setKey('')}><X size={16} /></button></div>
            <CopyBlock title="Clave" code={key} />
            <InstallSteps row={row} keyValue={key} />
        </div>}
        {showTunnel && <div className="pr-install"><p className="pr-muted">Opción para bases de un proveedor cuando no puedes instalar un agente en tu nube: tu aplicación pasa por el agente del servidor de DB-Shield mediante un túnel SSH.</p><ProxyPanel /></div>}
    </div>;
}

function AgentsTab({ rows, onChanged }: { rows: Row[]; onChanged: () => void }) {
    const [agents, setAgents] = useState<Agent[]>([]);
    const [name, setName] = useState('');
    const [created, setCreated] = useState<{ key: string; id: number } | null>(null);
    const [error, setError] = useState('');
    const [assign, setAssign] = useState<Record<number, string>>({});
    const load = useCallback(async () => {
        try { const { data } = await api.get<Agent[]>('/agents'); setAgents(data.filter(a => a.kind === 'AGENTE' && a.active)); }
        catch { setError('No se pudieron cargar tus agentes.'); }
    }, []);
    useEffect(() => { void load(); }, [load]);
    const create = async () => {
        if (!name.trim()) { setError('Escribe un nombre para el agente.'); return; }
        setError('');
        try { const { data } = await api.post('/agents', { name: name.trim() }); setCreated({ key: data.key, id: data.id }); setName(''); void load(); }
        catch (e) { setError(errorText(e, 'No se pudo crear el agente.')); }
    };
    const act = async (fn: () => Promise<unknown>, fallback: string) => {
        setError('');
        try { await fn(); await load(); onChanged(); } catch (e) { setError(errorText(e, fallback)); }
    };
    const env = created ? `DBSHIELD_CONTROL_URL=${ORIGIN}\nDBSHIELD_AGENT_KEY=${created.key}\n# IP privada de esta máquina dentro de tu red\nAGENT_BIND_IP=10.0.1.20` : '';
    const candidates = rows.filter(r => r.sslEnabled && r.mode !== 'CUSTOMER_AGENT');
    return <div>
        <p>Para bases de un <strong>proveedor de nube</strong> (AWS RDS, Azure, Cloud SQL, Aiven…), donde no se puede instalar nada dentro del motor. El agente corre <strong>en tu red</strong>, delante de la base, y solo se conecta hacia afuera con este panel.</p>
        <div className="pr-card">
            <label htmlFor="agent-name" className="pr-title">Nuevo agente</label>
            <div className="pr-row"><input id="agent-name" value={name} maxLength={100} placeholder="VPC producción" onChange={e => { setName(e.target.value); setError(''); }} /><button className="pr-primary" onClick={create}>Crear agente</button></div>
            {created && <div className="pr-install">
                <div className="pr-install-head"><h3><KeyRound size={18} /> Clave del agente (solo se muestra ahora)</h3><button aria-label="Cerrar" onClick={() => setCreated(null)}><X size={16} /></button></div>
                <CopyBlock title="1. Archivo .env" code={env} />
                <CopyBlock title="2. Descarga el agente y levántalo en tu red (junto al .env)" code={`curl -fLO ${ORIGIN}/descargas/dbshield-agent-2.0.0.tar.gz\ndocker load -i dbshield-agent-2.0.0.tar.gz\ncurl -fLO ${ORIGIN}/descargas/dbshield-agente-docker-compose.yml\ndocker compose -f dbshield-agente-docker-compose.yml up -d`} />
                <p>Después asígnale tus bases aquí abajo. Tu aplicación se conecta al agente en el puerto asignado, en lugar de a la base.</p>
            </div>}
        </div>
        {agents.length === 0 && <p className="pr-muted">Todavía no tienes agentes en tu nube.</p>}
        {agents.map(agent => <div className="pr-card" key={agent.id}>
            <div className="pr-card-head">
                <div><div className="pr-title">{agent.name}</div><div className="pr-muted">Clave {agent.prefix}… · versión {agent.version || '—'} · último aviso {ago(agent.lastHeartbeat)}</div></div>
                {agent.online ? <Badge tone="ok">En línea</Badge> : <Badge tone="warn">Sin reportar</Badge>}
            </div>
            {agent.connections.map(c => <div className="pr-row pr-muted" key={c.id}>{c.name}: puerto {c.port}<button onClick={() => act(() => api.delete(`/agents/${agent.id}/connections/${c.id}`), 'No se pudo quitar la base.')}>Quitar</button></div>)}
            <div className="pr-row">
                <select aria-label={`Base para ${agent.name}`} value={assign[agent.id] || ''} onChange={e => setAssign({ ...assign, [agent.id]: e.target.value })}>
                    <option value="">Asignar una base con SSL…</option>
                    {candidates.map(r => <option key={r.id} value={r.id}>{r.name} ({r.host})</option>)}
                </select>
                <button disabled={!assign[agent.id]} onClick={() => act(() => api.put(`/agents/${agent.id}/connections/${assign[agent.id]}`), 'No se pudo asignar la base.')}>Asignar</button>
                <button onClick={() => { if (window.confirm('El agente dejará de funcionar y sus bases quedarán sin agente. ¿Revocar?')) void act(() => api.delete(`/agents/${agent.id}`), 'No se pudo revocar.'); }}>Revocar</button>
            </div>
        </div>)}
        {error && <p role="alert" className="pr-error">{error}</p>}
    </div>;
}

function LogsTab({ rows }: { rows: Row[] }) {
    const [selected, setSelected] = useState('');
    const [created, setCreated] = useState('');
    const [keys, setKeys] = useState<any[]>([]);
    const [error, setError] = useState('');
    useEffect(() => { if (!selected && rows.length) setSelected(String(rows[0].id)); }, [rows, selected]);
    useEffect(() => {
        setCreated(''); setKeys([]);
        if (!selected) return;
        api.get('/provider-logs/keys', { params: { databaseId: selected } }).then(r => setKeys(r.data)).catch(() => setKeys([]));
    }, [selected]);
    const row = rows.find(r => String(r.id) === selected);
    const create = async () => {
        setError('');
        try { const { data } = await api.post('/provider-logs/keys', { databaseId: Number(selected), name: 'Logs del proveedor' }); setCreated(data.key); const r = await api.get('/provider-logs/keys', { params: { databaseId: selected } }); setKeys(r.data); }
        catch (e) { setError(errorText(e, 'No se pudo crear la clave.')); }
    };
    const url = `${ORIGIN}/api/v1/provider-logs/ingest/${selected}`;
    const format = row?.engine === 'mysql' ? 'mysql-general' : 'postgres';
    return <div>
        <p>Respaldo para detectar lo que <strong>no pasó por DB-Shield</strong>: consultas peligrosas o conexiones directas que aparecen en los logs de tu base (pgAudit, CloudWatch, Azure Monitor, Cloud Logging). Detecta y avisa; no puede bloquear porque la consulta ya se ejecutó.</p>
        <div className="pr-card">
            <label htmlFor="logs-db" className="pr-title">Base</label>
            <select id="logs-db" value={selected} onChange={e => setSelected(e.target.value)}>{rows.map(r => <option key={r.id} value={r.id}>{r.name} ({engineName(r.engine)})</option>)}</select>
            {keys.length > 0 && <p className="pr-muted">Claves activas: {keys.filter(k => k.activa).map(k => k.prefijo + '…').join(', ') || 'ninguna'}</p>}
            <div className="pr-actions"><button className="pr-primary" disabled={!selected} onClick={create}><KeyRound size={16} /> Crear clave de logs</button></div>
            {error && <p role="alert" className="pr-error">{error}</p>}
            {created && <>
                <CopyBlock title="Clave de logs (solo se muestra ahora)" code={created} />
                <CopyBlock title="Envío de un lote" code={`curl -X POST '${url}?format=${format}' \\\n  -H 'X-API-Key: ${created}' --data-binary @log.txt`} />
                <CopyBlock title="Lambda para CloudWatch (Python)" code={`import base64, gzip, urllib.request\ndef handler(event, _):\n    body = gzip.decompress(base64.b64decode(event["awslogs"]["data"]))\n    req = urllib.request.Request("${url}", data=body, method="POST",\n                                 headers={"X-API-Key": "${created}"})\n    urllib.request.urlopen(req, timeout=20)`} />
            </>}
        </div>
        <p className="pr-muted">Activa en tu proveedor: PostgreSQL → <code>pgaudit.log = 'read,write,function,ddl'</code> y <code>log_connections = on</code>; MySQL → log general o de auditoría. CloudWatch, Azure Monitor y Cloud Logging se reconocen solos.</p>
    </div>;
}

function SdkTab() {
    return <div>
        <p>Librería para tu aplicación <strong>Java / Spring Boot</strong>. Agrega a cada consulta quién la pidió, desde qué IP y en qué página, y la revisa con el mismo núcleo antes de enviarla. Complementa la protección del motor: las alertas dirán qué usuario de tu aplicación hizo el ataque.</p>
        <CopyBlock title="1. Dependencia Maven" code={`<dependency>\n  <groupId>com.dbshield</groupId>\n  <artifactId>dbshield-sdk-java</artifactId>\n  <version>2.0.0</version>\n</dependency>`} />
        <CopyBlock title="2. application.properties (opcional)" code={`dbshield.sdk.mode=BLOCK\n# Si usas un balanceador, para tener la IP real del visitante:\nserver.forward-headers-strategy=native`} />
        <p className="pr-muted">No requiere código: envuelve tu DataSource y toma el usuario de Spring Security. Las migraciones de Flyway no pasan por el SDK.</p>
    </div>;
}

export default function Protection({ initialTab = 'bases' }: { initialTab?: Tab }) {
    const [tab, setTab] = useState<Tab>(initialTab);
    const [rows, setRows] = useState<Row[]>([]);
    const [loaded, setLoaded] = useState(false);
    const [error, setError] = useState('');
    const load = useCallback(async () => {
        try { const { data } = await api.get<Row[]>('/protection'); setRows(data); setError(''); }
        catch { setError('No se pudo cargar el estado de protección.'); }
        finally { setLoaded(true); }
    }, []);
    useEffect(() => {
        void load();
        const timer = setInterval(() => { if (!document.hidden) void load(); }, 10000);
        return () => clearInterval(timer);
    }, [load]);
    const tabs: [Tab, string, React.ReactNode][] = [
        ['bases', 'Mis bases', <ShieldCheck size={18} />],
        ['agentes', 'Agentes en tu nube', <Server size={18} />],
        ['logs', 'Logs del proveedor', <FileText size={18} />],
        ['sdk', 'SDK', <Code2 size={18} />],
        ['api', 'API de consultas', <KeyRound size={18} />],
    ];
    const unprotected = rows.filter(r => r.mode === 'NONE').length;
    const waiting = rows.filter(r => (r.mode === 'ENGINE' || r.mode === 'CUSTOMER_AGENT') && !r.link?.online).length;
    return <div className="pr-page">
        <style>{`.pr-page{padding:28px 32px;background:#f8fafc;min-height:100%;color:#172033}.pr-page h1{display:flex;align-items:center;gap:12px;margin:0 0 8px}.pr-page p{line-height:1.6}
.pr-tabs{display:flex;gap:4px;border-bottom:1px solid #e2e8f0;margin:16px 0 20px;overflow-x:auto}.pr-tabs button{display:flex;align-items:center;gap:8px;padding:12px 18px;border:0;border-bottom:3px solid transparent;background:none;cursor:pointer;font-size:15px;color:#64748b;white-space:nowrap}.pr-tabs button[aria-selected=true]{border-bottom-color:#0284c7;color:#0f172a;font-weight:700}
.pr-card{background:white;border-radius:12px;padding:18px 20px;margin:0 0 14px;box-shadow:0 2px 6px #0f172a0d}.pr-card-head{display:flex;justify-content:space-between;gap:12px;align-items:flex-start;flex-wrap:wrap}.pr-title{font-weight:700;display:block;margin-bottom:4px}.pr-muted{color:#64748b;font-size:14px}
.pr-badge{display:inline-flex;align-items:center;gap:6px;padding:5px 12px;border-radius:999px;font-size:13px;font-weight:600}.pr-stats{display:flex;flex-wrap:wrap;gap:8px 20px;margin-top:12px;color:#475569;font-size:14px}
.pr-actions,.pr-row{display:flex;flex-wrap:wrap;gap:10px;margin-top:14px;align-items:center}.pr-page button{display:inline-flex;align-items:center;gap:6px;border:1px solid #cbd5e1;background:white;color:#0f172a;border-radius:8px;padding:9px 14px;cursor:pointer;font-size:14px}.pr-page button:disabled{opacity:.6;cursor:default}.pr-page button.pr-primary{background:#0284c7;border-color:#0284c7;color:white}
.pr-page input,.pr-page select{padding:10px 12px;border:1px solid #cbd5e1;border-radius:8px;font-size:14px;min-width:240px;max-width:100%}.pr-error{color:#b91c1c}.pr-install{border-top:1px solid #e2e8f0;margin-top:16px;padding-top:12px}.pr-install-head{display:flex;justify-content:space-between;align-items:center}.pr-install-head h3{display:flex;gap:8px;align-items:center;margin:0}
.proxy-copy{margin:12px 0}.proxy-copy-title{display:flex;justify-content:space-between;align-items:center;gap:12px}.proxy-copy h3{margin:0;font-size:15px}.pr-page .proxy-copy button{background:#0284c7;border-color:#0284c7;color:white}.proxy-copy pre{background:#0f172a;color:#e2e8f0;padding:14px 16px;border-radius:8px;white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.6;font-size:13px}
.pr-summary{display:flex;gap:12px;flex-wrap:wrap;margin:8px 0 4px}.pr-page code{background:#f1f5f9;padding:2px 6px;border-radius:4px}.pr-page .proxy-panel{padding:0;background:none;min-height:0}@media(max-width:700px){.pr-page{padding:16px}.pr-page input,.pr-page select{min-width:0;width:100%}}`}</style>
        <h1><ShieldCheck color="#0284c7" /> Protección</h1>
        <p>DB-Shield corre <strong>en tu infraestructura</strong>: dentro del motor de tu base, o en un agente en tu nube cuando el proveedor no permite instalar nada. Este panel recibe sus alertas.</p>
        <div className="pr-tabs" role="tablist">{tabs.map(([id, label, icon]) => <button key={id} role="tab" aria-selected={tab === id} onClick={() => setTab(id)}>{icon} {label}</button>)}</div>
        {error && <p role="alert" className="pr-error">{error}</p>}
        {tab === 'bases' && <>
            {loaded && rows.length > 0 && <div className="pr-summary">{unprotected > 0 && <Badge tone="bad">{unprotected} {unprotected === 1 ? 'base sin protección' : 'bases sin protección'}</Badge>}{waiting > 0 && <Badge tone="warn">{waiting} esperando conexión</Badge>}{unprotected === 0 && waiting === 0 && <Badge tone="ok">Todas tus bases están protegidas y conectadas</Badge>}</div>}
            {loaded && rows.length === 0 && <div className="pr-card"><p>Todavía no tienes bases registradas. <Link to="/databases">Registra una base de datos</Link> para protegerla.</p></div>}
            {rows.map(row => <BaseCard key={row.id} row={row} onChanged={load} />)}
        </>}
        {tab === 'agentes' && <AgentsTab rows={rows} onChanged={load} />}
        {tab === 'logs' && (rows.length ? <LogsTab rows={rows} /> : <p>Registra una base primero.</p>)}
        {tab === 'sdk' && <SdkTab />}
        {tab === 'api' && <ApiIntegration />}
    </div>;
}
