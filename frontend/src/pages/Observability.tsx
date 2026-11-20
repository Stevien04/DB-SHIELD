import { useCallback, useEffect, useState } from 'react';
import { Activity, RefreshCcw, ScrollText, Database, Cpu, Trash2, Search, BarChart3, ExternalLink } from 'lucide-react';
import api from '../services/api';

type Telemetry = {
    cpuPercent: number | null; systemCpuPercent: number | null; availableProcessors: number;
    heapUsedBytes: number; heapMaxBytes: number | null; nonHeapUsedBytes: number; uptimeSeconds: number;
    liveThreads: number; gcCollections: number; gcTimeMs: number;
    httpRequests: number; meanHttpLatencyMs: number | null; maxHttpLatencyMs: number | null;
    httpServerErrors: number; httpClientErrors: number; logsByLevel: Record<string, number>;
    javaVersion: string; sampledAt: string;
};
type LogEntry = { seq: number; timestamp: string; level: string; logger: string; thread: string; requestId: string | null; user: string | null; message: string; exception: string | null };
type LogResponse = { entries: LogEntry[]; countsByLevel: Record<string, number>; buffered: number; capacity: number };
type CacheItem = { name: string; hits: number; misses: number; hitRatio: number | null; puts: number | null; evictions: number | null };
type CacheResponse = { provider: string; ttlSeconds: number; caches: CacheItem[]; auditSummaryDatabaseReads: number };

const card = { border: '1px solid #e2e8f0', padding: 16, borderRadius: 10, background: '#f8fafc' } as const;
const button = { padding: '9px 14px', border: '1px solid #cbd5e1', borderRadius: 8, cursor: 'pointer', display: 'flex', gap: 8, alignItems: 'center', background: 'white' } as const;
type ServiceStatus = { available: boolean | null; detail: string; version?: string };
type MonitoringStatus = { grafana: ServiceStatus; prometheus: ServiceStatus };

// URL de Grafana accesible desde el navegador, fijada en el build (VITE_GRAFANA_URL). Solo http/https.
const GRAFANA_DASHBOARD_URL = (() => {
    const raw = (import.meta.env.VITE_GRAFANA_URL || '').trim();
    if (!raw) return null;
    try {
        const u = new URL(raw);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return null;
        return `${u.origin}${u.pathname.replace(/\/$/, '')}/d/dbshield-observabilidad`;
    } catch { return null; }
})();
const statusPill = (label: string, s?: ServiceStatus) => {
    const [bg, fg, text] = !s ? ['#f1f5f9', '#64748b', 'comprobando…']
        : s.available === true ? ['#dcfce7', '#166534', 'disponible']
        : s.available === false ? ['#fee2e2', '#991b1b', 'no disponible'] : ['#f1f5f9', '#64748b', 'sin verificar'];
    return <span title={s?.detail} style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '4px 10px', borderRadius: 999, background: bg, color: fg, fontSize: 13, fontWeight: 600 }}>
        <span style={{ width: 8, height: 8, borderRadius: '50%', background: fg }} />{label} {text}</span>;
};
const mib = (b: number) => `${(b / 1048576).toFixed(0)} MiB`;
const pct = (v: number | null | undefined) => v == null ? 'No disponible' : `${v.toFixed(1)} %`;
const ms = (v: number | null | undefined) => v == null ? 'Sin peticiones' : `${v.toFixed(1)} ms`;
const levelColor: Record<string, string> = { ERROR: '#991b1b', WARN: '#b45309', INFO: '#1d4ed8', DEBUG: '#475569', TRACE: '#94a3b8' };
const uptime = (s: number) => { const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60); return h ? `${h} h ${m} min` : `${m} min`; };

function Stat({ label, value, hint }: { label: string; value: string | number; hint?: string }) {
    return <div style={card}><div style={{ color: '#64748b', fontSize: 13 }}>{label}</div>
        <strong style={{ fontSize: 24 }}>{value}</strong>{hint && <div style={{ fontSize: 12, color: '#94a3b8', marginTop: 4 }}>{hint}</div>}</div>;
}

export default function Observability() {
    const [tab, setTab] = useState<'telemetry' | 'logs' | 'cache'>('telemetry');
    const [telemetry, setTelemetry] = useState<Telemetry | null>(null);
    const [logs, setLogs] = useState<LogResponse | null>(null);
    const [cache, setCache] = useState<CacheResponse | null>(null);
    const [level, setLevel] = useState('INFO');
    const [query, setQuery] = useState('');
    const [appliedQuery, setAppliedQuery] = useState('');
    const [auto, setAuto] = useState(true);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');
    const [loading, setLoading] = useState(false);
    const [monitoring, setMonitoring] = useState<MonitoringStatus | undefined>();
    const [monitoringError, setMonitoringError] = useState(false);

    const loadMonitoring = useCallback(async () => {
        try { setMonitoring((await api.get<MonitoringStatus>('/admin/observability/monitoring')).data); setMonitoringError(false); }
        catch { setMonitoringError(true); }
    }, []);
    useEffect(() => {
        void loadMonitoring();
        const id = window.setInterval(() => void loadMonitoring(), 30000);
        return () => window.clearInterval(id);
    }, [loadMonitoring]);

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try {
            if (tab === 'telemetry') setTelemetry((await api.get<Telemetry>('/admin/telemetry')).data);
            if (tab === 'logs') setLogs((await api.get<LogResponse>('/admin/observability/logs', { params: { level, q: appliedQuery || undefined, limit: 300 } })).data);
            if (tab === 'cache') setCache((await api.get<CacheResponse>('/admin/observability/cache')).data);
        } catch (e: any) {
            setError(e.response?.data?.message || 'No se pudo consultar el backend. Revisa la conexión.');
        } finally { setLoading(false); }
    }, [tab, level, appliedQuery]);

    useEffect(() => { void reload(); }, [reload]);
    useEffect(() => {
        if (!auto) return;
        const id = window.setInterval(() => void reload(), 5000);
        return () => window.clearInterval(id);
    }, [auto, reload]);

    async function evict(name: string) {
        if (!window.confirm(`¿Vaciar la caché "${name}"? La próxima lectura consultará la base de datos.`)) return;
        setError(''); setNotice('');
        try { await api.delete(`/admin/observability/cache/${encodeURIComponent(name)}`); setNotice(`Caché ${name} vaciada (acción registrada en la bitácora).`); await reload(); }
        catch (e: any) { setError(e.response?.data?.message || 'No se pudo vaciar la caché.'); }
    }

    const tabs: [typeof tab, string, JSX.Element][] = [
        ['telemetry', 'Telemetría', <Cpu size={16} key="t" />],
        ['logs', 'Logs', <ScrollText size={16} key="l" />],
        ['cache', 'Caché', <Database size={16} key="c" />],
    ];
    const heapPct = telemetry?.heapMaxBytes ? telemetry.heapUsedBytes / telemetry.heapMaxBytes * 100 : null;

    return <div style={{ padding: '30px', color: '#17233a', maxWidth: '1150px' }}>
        <div style={{ display: 'flex', gap: 12, alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', marginBottom: 8 }}>
            <h1 style={{ fontSize: '1.9rem', margin: 0, display: 'flex', gap: 10, alignItems: 'center' }}><Activity size={28} color="#0284c7" /> Observabilidad</h1>
            <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
                {monitoringError ? <span style={{ fontSize: 13, color: '#64748b' }}>No se pudo verificar el estado de Grafana.</span>
                    : <>{statusPill('Grafana', monitoring?.grafana)}{statusPill('Prometheus', monitoring?.prometheus)}</>}
                {GRAFANA_DASHBOARD_URL
                    ? <a href={GRAFANA_DASHBOARD_URL} target="_blank" rel="noopener noreferrer" title="Abre el dashboard de Grafana en una nueva pestaña"
                        style={{ ...button, background: '#0f172a', color: 'white', borderColor: '#0f172a', textDecoration: 'none', fontWeight: 600 }}>
                        <BarChart3 size={16} /> Abrir Grafana <ExternalLink size={14} /></a>
                    : <button disabled title="Configura VITE_GRAFANA_URL en el build del frontend" style={{ ...button, cursor: 'not-allowed', opacity: 0.6 }}>
                        <BarChart3 size={16} /> Abrir Grafana</button>}
            </div>
        </div>
        <p style={{ color: '#64748b', marginBottom: 18 }}>Telemetría del proceso backend, logs de aplicación con identificador de petición y estado de la caché. Los mismos datos se exportan a Prometheus/Grafana.</p>

        <div style={{ display: 'flex', gap: 8, marginBottom: 16, flexWrap: 'wrap', alignItems: 'center' }}>
            {tabs.map(([key, label, icon]) => <button key={key} onClick={() => setTab(key)} style={{ ...button, background: tab === key ? '#0f172a' : 'white', color: tab === key ? 'white' : '#17233a', borderColor: tab === key ? '#0f172a' : '#cbd5e1' }}>{icon} {label}</button>)}
            <span style={{ flex: 1 }} />
            <label style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: 14 }}><input type="checkbox" checked={auto} onChange={e => setAuto(e.target.checked)} /> Auto-actualizar (5 s)</label>
            <button disabled={loading} onClick={() => void reload()} style={button}><RefreshCcw size={16} /> Actualizar</button>
        </div>
        {error && <p role="alert" style={{ padding: 12, background: '#fee2e2', color: '#991b1b', borderRadius: 8 }}>{error}</p>}
        {notice && <p role="status" style={{ padding: 12, background: '#dcfce7', color: '#166534', borderRadius: 8 }}>{notice}</p>}

        {tab === 'telemetry' && telemetry && <>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
                <Stat label="CPU del backend" value={pct(telemetry.cpuPercent)} hint={`Sistema: ${pct(telemetry.systemCpuPercent)} · ${telemetry.availableProcessors} núcleos`} />
                <Stat label="Memoria heap" value={mib(telemetry.heapUsedBytes)} hint={telemetry.heapMaxBytes ? `${pct(heapPct)} de ${mib(telemetry.heapMaxBytes)}` : undefined} />
                <Stat label="Memoria no-heap" value={mib(telemetry.nonHeapUsedBytes)} />
                <Stat label="Hilos activos" value={telemetry.liveThreads} />
                <Stat label="Recolecciones GC" value={telemetry.gcCollections} hint={`${telemetry.gcTimeMs} ms acumulados`} />
                <Stat label="Tiempo activo" value={uptime(telemetry.uptimeSeconds)} hint={`Java ${telemetry.javaVersion}`} />
                <Stat label="Peticiones HTTP" value={telemetry.httpRequests.toLocaleString('es-PE')} />
                <Stat label="Latencia media" value={ms(telemetry.meanHttpLatencyMs)} hint={`Máxima reciente: ${ms(telemetry.maxHttpLatencyMs)}`} />
                <Stat label="Errores 4xx / 5xx" value={`${telemetry.httpClientErrors} / ${telemetry.httpServerErrors}`} />
            </div>
            <h3 style={{ marginTop: 22 }}>Eventos de log por nivel (desde el arranque)</h3>
            <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap' }}>
                {Object.entries(telemetry.logsByLevel).map(([lvl, n]) => <div key={lvl} style={{ ...card, minWidth: 120 }}><div style={{ color: levelColor[lvl], fontWeight: 700, fontSize: 13 }}>{lvl}</div><strong style={{ fontSize: 22 }}>{n}</strong></div>)}
            </div>
            <p style={{ fontSize: 12, color: '#94a3b8', marginTop: 12 }}>Muestra tomada: {new Date(telemetry.sampledAt).toLocaleString('es-PE')}. Valores medidos en el proceso (Micrometer / JMX).</p>
        </>}

        {tab === 'logs' && <>
            <form onSubmit={e => { e.preventDefault(); setAppliedQuery(query.trim()); }} style={{ display: 'flex', gap: 8, marginBottom: 12, flexWrap: 'wrap' }}>
                <select value={level} onChange={e => setLevel(e.target.value)} style={{ padding: 9, borderRadius: 8, border: '1px solid #cbd5e1' }} aria-label="Nivel mínimo">
                    {['ERROR', 'WARN', 'INFO', 'DEBUG'].map(l => <option key={l} value={l}>{l} y superiores</option>)}
                </select>
                <input value={query} onChange={e => setQuery(e.target.value)} maxLength={200} placeholder="Buscar texto, usuario o ID de petición" style={{ flex: 1, minWidth: 220, padding: 9, borderRadius: 8, border: '1px solid #cbd5e1' }} />
                <button type="submit" style={button}><Search size={16} /> Filtrar</button>
            </form>
            {logs && <p style={{ fontSize: 13, color: '#64748b' }}>Mostrando {logs.entries.length} eventos (buffer en memoria: {logs.buffered}/{logs.capacity}). El historial completo y rotado está en <code>logs/dbshield.log</code> del backend.</p>}
            <div style={{ border: '1px solid #e2e8f0', borderRadius: 10, overflow: 'auto', maxHeight: '60vh', background: '#0f172a' }}>
                <table style={{ width: '100%', borderCollapse: 'collapse', fontFamily: 'Consolas, monospace', fontSize: 12, color: '#e2e8f0' }}>
                    <thead><tr style={{ position: 'sticky', top: 0, background: '#1e293b', textAlign: 'left' }}>
                        {['Hora', 'Nivel', 'Petición', 'Usuario', 'Origen', 'Mensaje'].map(h => <th key={h} style={{ padding: '8px 10px' }}>{h}</th>)}
                    </tr></thead>
                    <tbody>{logs?.entries.map(e => <tr key={e.seq} style={{ borderTop: '1px solid #1e293b', verticalAlign: 'top' }}>
                        <td style={{ padding: '6px 10px', whiteSpace: 'nowrap' }}>{new Date(e.timestamp).toLocaleTimeString('es-PE')}</td>
                        <td style={{ padding: '6px 10px', fontWeight: 700, color: e.level === 'ERROR' ? '#f87171' : e.level === 'WARN' ? '#fbbf24' : '#93c5fd' }}>{e.level}</td>
                        <td style={{ padding: '6px 10px', whiteSpace: 'nowrap', cursor: e.requestId ? 'pointer' : undefined }} title="Filtrar por esta petición" onClick={() => { if (e.requestId) { setQuery(e.requestId); setAppliedQuery(e.requestId); } }}>{e.requestId ? e.requestId.slice(0, 8) : '—'}</td>
                        <td style={{ padding: '6px 10px' }}>{e.user || '—'}</td>
                        <td style={{ padding: '6px 10px', color: '#94a3b8' }}>{e.logger.split('.').pop()}</td>
                        <td style={{ padding: '6px 10px', wordBreak: 'break-word' }}>{e.message}{e.exception && <div style={{ color: '#fca5a5' }}>{e.exception}</div>}</td>
                    </tr>)}</tbody>
                </table>
                {logs && logs.entries.length === 0 && <p style={{ color: '#94a3b8', padding: 16 }}>No hay eventos que coincidan.</p>}
            </div>
        </>}

        {tab === 'cache' && cache && <>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12, marginBottom: 16 }}>
                <Stat label="Proveedor" value={cache.provider} hint={cache.provider === 'Redis' ? 'Compartida entre instancias' : 'En memoria del backend (Redis deshabilitado)'} />
                <Stat label="TTL" value={`${cache.ttlSeconds} s`} />
                <Stat label="Cálculos en BD (resumen)" value={cache.auditSummaryDatabaseReads} hint="Lecturas que no vinieron de la caché" />
            </div>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 14 }}>
                <thead><tr style={{ textAlign: 'left', borderBottom: '2px solid #e2e8f0' }}>{['Caché', 'Aciertos', 'Fallos', 'Tasa de acierto', 'Escrituras', 'Desalojos', ''].map(h => <th key={h} style={{ padding: 10 }}>{h}</th>)}</tr></thead>
                <tbody>{cache.caches.map(c => <tr key={c.name} style={{ borderBottom: '1px solid #e2e8f0' }}>
                    <td style={{ padding: 10, fontWeight: 600 }}>{c.name}</td>
                    <td style={{ padding: 10 }}>{c.hits}</td>
                    <td style={{ padding: 10 }}>{c.misses}</td>
                    <td style={{ padding: 10 }}>{c.hitRatio == null ? '—' : `${(c.hitRatio * 100).toFixed(1)} %`}</td>
                    <td style={{ padding: 10 }}>{c.puts ?? '—'}</td>
                    <td style={{ padding: 10 }}>{c.evictions ?? '—'}</td>
                    <td style={{ padding: 10 }}><button onClick={() => void evict(c.name)} style={{ ...button, color: '#991b1b', borderColor: '#fecaca' }}><Trash2 size={15} /> Vaciar</button></td>
                </tr>)}</tbody>
            </table>
            <p style={{ fontSize: 13, color: '#64748b', marginTop: 14 }}>Prueba: abre «Mis sesiones» y actualiza dos veces; los aciertos suben y los cálculos en BD no, hasta que vence el TTL o vacías la caché.</p>
        </>}
    </div>;
}
