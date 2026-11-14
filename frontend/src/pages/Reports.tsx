import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { BarChart3, RefreshCw, ShieldCheck, ShieldAlert, Database, Lock, BookOpen } from 'lucide-react';
import api from '../services/api';
import { useAuth } from '../context/AuthContext';
import PowerBIDashboards from './PowerBIDashboards';

// Reporte genérico de DB-Shield. Los datos vienen filtrados por el usuario desde /report-panel.
type Item = { nombre: string; total: number };
type Panel = {
    generado: string;
    kpis: { ataques_hoy: number; ataques_7_dias: number; ataques_7_dias_anterior: number; bases_total: number; bases_protegidas: number; en_cuarentena: number };
    por_dia: { fecha: string; total: number }[];
    por_categoria: Item[];
    por_base: Item[];
    por_hora: number[];
    ultimos: { fecha_hora: string; conexion: string; regla: string; categoria: string; origen: string }[];
};

const CAT_COLORS: Record<string, string> = {
    'Inyección SQL': '#ef4444', 'Escritura peligrosa': '#f97316', 'Escalada / sistema': '#8b5cf6',
    'Operación no permitida': '#0ea5e9', 'Otros': '#64748b',
};
const color = (c: string) => CAT_COLORS[c] || '#64748b';
const fmtDay = (d: string) => new Date(d + 'T12:00:00').toLocaleDateString('es-PE', { day: '2-digit', month: 'short' });

function Kpi({ icon, label, value, hint, tone = '#172033' }: { icon: JSX.Element; label: string; value: string | number; hint?: string; tone?: string }) {
    return <div className="rp-kpi">
        <div className="rp-kpi-top">{icon}<span>{label}</span></div>
        <div className="rp-kpi-value" style={{ color: tone }}>{value}</div>
        {hint && <div className="rp-kpi-hint">{hint}</div>}
    </div>;
}

function DayChart({ data }: { data: Panel['por_dia'] }) {
    const max = Math.max(1, ...data.map(d => d.total));
    const W = 700, H = 220, pad = 28, bw = (W - pad * 2) / data.length;
    return <svg viewBox={`0 0 ${W} ${H}`} style={{ width: '100%', height: 'auto' }} role="img" aria-label="Ataques bloqueados por día">
        {[0, 0.5, 1].map(f => <g key={f}>
            <line x1={pad} x2={W - pad} y1={H - pad - f * (H - pad * 2)} y2={H - pad - f * (H - pad * 2)} stroke="#e2e8f0" />
            <text x={pad - 6} y={H - pad - f * (H - pad * 2) + 4} fontSize="11" textAnchor="end" fill="#94a3b8">{Math.round(max * f)}</text>
        </g>)}
        {data.map((d, i) => {
            const h = (d.total / max) * (H - pad * 2);
            const x = pad + i * bw + bw * 0.15;
            return <g key={d.fecha}>
                <rect x={x} y={H - pad - h} width={bw * 0.7} height={Math.max(h, d.total ? 2 : 0)} rx="3" fill={i === data.length - 1 ? '#dc2626' : '#0284c7'}>
                    <title>{`${fmtDay(d.fecha)}: ${d.total} ataques`}</title>
                </rect>
                {(i % 2 === data.length % 2 || i === data.length - 1) &&
                    <text x={x + bw * 0.35} y={H - 8} fontSize="10" textAnchor="middle" fill="#64748b">{fmtDay(d.fecha)}</text>}
            </g>;
        })}
    </svg>;
}

function Bars({ items, colorOf }: { items: Item[]; colorOf: (n: string) => string }) {
    const max = Math.max(1, ...items.map(i => i.total));
    if (!items.length) return <p className="rp-empty">Sin ataques en los últimos 30 días.</p>;
    return <div>{items.slice(0, 6).map(i => <div key={i.nombre} className="rp-bar">
        <div className="rp-bar-label"><span>{i.nombre}</span><b>{i.total}</b></div>
        <div className="rp-bar-track"><div style={{ width: `${(i.total / max) * 100}%`, background: colorOf(i.nombre) }} /></div>
    </div>)}</div>;
}

function Hours({ data }: { data: number[] }) {
    const max = Math.max(1, ...data);
    return <div>
        <div className="rp-hours">{data.map((v, h) =>
            <div key={h} title={`${String(h).padStart(2, '0')}:00 → ${v} ataques`}
                style={{ background: v ? `rgba(220,38,38,${0.15 + 0.85 * v / max})` : '#f1f5f9' }} />)}
        </div>
        <div className="rp-hours-axis"><span>00h</span><span>06h</span><span>12h</span><span>18h</span><span>23h</span></div>
    </div>;
}

export default function Reports() {
    const navigate = useNavigate();
    const { role } = useAuth();
    const isAdmin = role === 'ADMIN_DBA' || role === 'ROLE_ADMIN_DBA';
    const [data, setData] = useState<Panel | null>(null);
    const [error, setError] = useState('');
    const [loading, setLoading] = useState(false);
    // Si el usuario tiene un dashboard de Power BI embebido, ese reemplaza al reporte estándar.
    const [hasDashboard, setHasDashboard] = useState(false);
    const [showStandard, setShowStandard] = useState(false);

    const load = async () => {
        setLoading(true); setError('');
        try { const { data } = await api.get<Panel>('/report-panel'); setData(data); }
        catch { setError('No se pudo cargar el reporte.'); }
        finally { setLoading(false); }
    };
    useEffect(() => {
        load();
        api.get<any[]>('/powerbi/dashboards').then(({ data }) => setHasDashboard(data.length > 0)).catch(() => { });
    }, []);

    const k = data?.kpis;
    const diff = k ? k.ataques_7_dias - k.ataques_7_dias_anterior : 0;
    const diffText = !k ? '' : k.ataques_7_dias_anterior === 0
        ? (k.ataques_7_dias ? 'Sin datos de la semana anterior' : 'Sin ataques')
        : `${diff > 0 ? '▲' : diff < 0 ? '▼' : '='} ${Math.abs(Math.round(diff / k.ataques_7_dias_anterior * 100))}% vs semana anterior`;

    return <div style={{ padding: 32, background: '#f8fafc', color: '#172033', minHeight: '100%' }}>
        <style>{`
            .rp-head{display:flex;justify-content:space-between;align-items:flex-start;gap:16px;flex-wrap:wrap}
            .rp-head h1{margin:0}.rp-head p{margin:6px 0 0;color:#64748b}
            .rp-actions{display:flex;gap:10px;align-items:center}
            .rp-btn{display:flex;align-items:center;gap:8px;border:0;border-radius:8px;padding:10px 16px;font-weight:600;cursor:pointer}
            .rp-pbi{background:#f2c811;color:#172033}.rp-ghost{background:#e2e8f0;color:#172033}
            .rp-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:16px;margin:24px 0}
            .rp-kpi,.rp-card{background:white;border-radius:12px;padding:18px;box-shadow:0 1px 2px rgba(15,23,42,.06)}
            .rp-kpi-top{display:flex;align-items:center;gap:8px;color:#64748b;font-size:14px}
            .rp-kpi-value{font-size:32px;font-weight:700;margin-top:8px}.rp-kpi-hint{font-size:12px;color:#64748b;margin-top:4px}
            .rp-two{display:grid;grid-template-columns:repeat(auto-fit,minmax(320px,1fr));gap:16px;margin-bottom:16px}
            .rp-card h3{margin:0 0 14px;font-size:16px}
            .rp-bar{margin:10px 0}.rp-bar-label{display:flex;justify-content:space-between;font-size:14px;margin-bottom:4px}
            .rp-bar-track{background:#f1f5f9;border-radius:6px;height:10px;overflow:hidden}.rp-bar-track div{height:100%;border-radius:6px}
            .rp-hours{display:grid;grid-template-columns:repeat(24,1fr);gap:3px}.rp-hours div{height:34px;border-radius:4px}
            .rp-hours-axis{display:flex;justify-content:space-between;font-size:11px;color:#94a3b8;margin-top:6px}
            .rp-table{width:100%;border-collapse:collapse;font-size:14px}.rp-table th,.rp-table td{text-align:left;padding:9px;border-bottom:1px solid #e2e8f0}
            .rp-tag{display:inline-block;padding:2px 8px;border-radius:999px;color:white;font-size:12px}
            .rp-empty{color:#94a3b8}
        `}</style>

        <div className="rp-head">
            <div>
                <h1>Reportes</h1>
                <p>Resumen de seguridad de tus bases de datos{data && <> · actualizado {new Date(data.generado).toLocaleTimeString('es-PE', { hour: '2-digit', minute: '2-digit' })}</>}</p>
            </div>
            <div className="rp-actions">
                <button className="rp-btn rp-ghost" onClick={load} disabled={loading}><RefreshCw size={16} />{loading ? 'Cargando…' : 'Actualizar'}</button>
                <button className="rp-btn rp-pbi" onClick={() => navigate('/reports/powerbi')}><BarChart3 size={18} />Power BI</button>
            </div>
        </div>

        {error && <p role="alert" style={{ color: '#dc2626' }}>{error}</p>}

        {hasDashboard && !showStandard ? <div className="rp-card" style={{ marginTop: 16 }}>
            <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 8 }}>
                <button className="rp-btn rp-ghost" onClick={() => setShowStandard(true)}>Ver reporte estándar de DB-Shield</button>
            </div>
            <PowerBIDashboards />
        </div> : <>
        {hasDashboard && <div style={{ textAlign: 'right', marginBottom: 12 }}>
            <button className="rp-btn rp-pbi" onClick={() => setShowStandard(false)}><BarChart3 size={16} /> Ver mi dashboard de Power BI</button>
        </div>}
        {k && <>
            <div className="rp-grid">
                <Kpi icon={<ShieldAlert size={18} />} label="Ataques bloqueados hoy" value={k.ataques_hoy} tone={k.ataques_hoy ? '#dc2626' : '#172033'} />
                <Kpi icon={<ShieldAlert size={18} />} label="Últimos 7 días" value={k.ataques_7_dias} hint={diffText} />
                <Kpi icon={<ShieldCheck size={18} />} label="Bases protegidas por el proxy"
                    value={k.bases_total ? `${Math.round(k.bases_protegidas / k.bases_total * 100)}%` : '—'} hint={`${k.bases_protegidas} de ${k.bases_total} bases`} />
                <Kpi icon={<Lock size={18} />} label="Registros en cuarentena" value={k.en_cuarentena} />
            </div>

            <div className="rp-card" style={{ marginBottom: 16 }}>
                <h3>Ataques bloqueados por día (últimos 14 días)</h3>
                <DayChart data={data!.por_dia} />
            </div>

            <div className="rp-two">
                <div className="rp-card"><h3>Por tipo de ataque (30 días)</h3><Bars items={data!.por_categoria} colorOf={color} /></div>
                <div className="rp-card"><h3><Database size={16} style={{ verticalAlign: -2 }} /> Bases más atacadas (30 días)</h3><Bars items={data!.por_base} colorOf={() => '#0284c7'} /></div>
            </div>

            <div className="rp-card" style={{ marginBottom: 16 }}>
                <h3>Horario de los ataques (30 días, hora de Lima)</h3>
                <Hours data={data!.por_hora} />
            </div>

            <div className="rp-card" style={{ overflowX: 'auto' }}>
                <h3>Últimos ataques bloqueados</h3>
                {data!.ultimos.length ? <table className="rp-table">
                    <thead><tr><th>Fecha y hora</th><th>Base</th><th>Tipo</th><th>Regla</th><th>Origen</th></tr></thead>
                    <tbody>{data!.ultimos.map((u, i) => <tr key={i}>
                        <td>{new Date(u.fecha_hora).toLocaleString('es-PE')}</td>
                        <td>{u.conexion}</td>
                        <td><span className="rp-tag" style={{ background: color(u.categoria) }}>{u.categoria}</span></td>
                        <td><code>{u.regla}</code></td>
                        <td>{u.origen || '—'}</td>
                    </tr>)}</tbody>
                </table> : <p className="rp-empty">Todavía no hay ataques bloqueados. Activa el proxy en tus bases para empezar a registrarlos.</p>}
            </div>
        </>}
        </>}

        {!isAdmin && <a
            href="/Guia_PowerBI_DB-Shield.pdf"
            target="_blank"
            rel="noopener noreferrer"
            title="Guía: cómo conectar tu Power BI a DB-Shield"
            style={{
                position: 'fixed', right: 24, bottom: 24, zIndex: 50,
                display: 'flex', alignItems: 'center', gap: 9,
                background: '#f2c811', color: '#172033',
                padding: '12px 18px', borderRadius: 999,
                boxShadow: '0 6px 18px rgba(15,23,42,.28)',
                textDecoration: 'none', fontWeight: 700, fontSize: 14
            }}>
            <BookOpen size={18} /> Guía: conectar Power BI
        </a>}
    </div>;
}
