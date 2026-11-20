import { useCallback, useEffect, useState } from 'react';
import { Activity, Cpu, Database, Eye, HardDrive, RefreshCw, Server, ShieldAlert, ShieldCheck, Users, Zap } from 'lucide-react';
import api from '../services/api';
import { Link } from 'react-router-dom';
import { ActionButton, Alert, Badge, Body, Card, HeaderButton, Meter, Modal, Page, PageHeader, SearchBox, StatCard, StatGrid, Table, colors, td, th } from '../components/ui';

type User = { id: number; username: string; role: string; active?: boolean; isActive?: boolean };
type Telemetry = { cpuPercent: number | null; heapUsedBytes: number; heapMaxBytes: number | null; meanHttpLatencyMs: number | null; uptimeSeconds: number; httpRequests: number };
type ConnectionSummary = { id: number; name: string; owner: string; type: string; host: string; active: boolean; proxyEnabled: boolean; allowed: number; blocked: number };
type Summary = { allowed: number; blocked: number; blocked24h: number; connections: ConnectionSummary[] };

const isActive = (u: User) => u.active ?? u.isActive ?? false;
const isAdminRole = (role: string) => role.replace('ROLE_', '') === 'ADMIN_DBA';
const mib = (bytes: number) => bytes / 1048576;

export default function AdminDBs() {
    const [users, setUsers] = useState<User[]>([]);
    const [summary, setSummary] = useState<Summary | null>(null);
    const [telemetry, setTelemetry] = useState<Telemetry | null>(null);
    const [telemetryError, setTelemetryError] = useState(false);
    const [error, setError] = useState('');
    const [loading, setLoading] = useState(false);
    const [search, setSearch] = useState('');
    const [selected, setSelected] = useState<User | null>(null);

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try {
            const [u, s] = await Promise.all([api.get<User[]>('/users'), api.get<Summary>('/admin/security-summary')]);
            setUsers(u.data); setSummary(s.data);
        } catch { setError('No se pudo consultar la información de bases de datos.'); }
        finally { setLoading(false); }
    }, []);
    const sample = useCallback(async () => {
        try { setTelemetry((await api.get<Telemetry>('/admin/telemetry')).data); setTelemetryError(false); }
        catch { setTelemetryError(true); }
    }, []);
    useEffect(() => { void reload(); }, [reload]);
    useEffect(() => { void sample(); const t = setInterval(() => void sample(), 5000); return () => clearInterval(t); }, [sample]);

    const connections = summary?.connections || [];
    const ownedBy = (u: User) => connections.filter(c => c.owner === u.username);
    const filtered = users.filter(u => u.username.toLowerCase().includes(search.toLowerCase()));
    const cpu = telemetry?.cpuPercent ?? null;
    const heapPercent = telemetry?.heapMaxBytes ? telemetry.heapUsedBytes / telemetry.heapMaxBytes * 100 : null;
    const latency = telemetry?.meanHttpLatencyMs ?? null;
    const live = telemetry && !telemetryError;

    return <Page>
        <PageHeader icon={<ShieldAlert size={36}/>} title="Gestión de Bases de Datos" subtitle="Vista general de inquilinos, conexiones protegidas y rendimiento del servidor DB-Shield."
            actions={<HeaderButton disabled={loading} onClick={() => { void reload(); void sample(); }}><RefreshCw size={16}/> Actualizar</HeaderButton>}/>
        <Body>
            {error && <Alert>{error}</Alert>}
            <StatGrid>
                <StatCard icon={<Users size={28}/>} label="Usuarios Registrados" value={users.length} color={colors.blue}/>
                <StatCard icon={<Database size={28}/>} label="Total Bases de Datos" value={connections.length} color={colors.green}/>
                <StatCard icon={<ShieldCheck size={28}/>} label="Protegidas por Proxy" value={connections.filter(c => c.proxyEnabled).length} color={colors.sky}/>
                <StatCard icon={<ShieldAlert size={28}/>} label="Consultas Bloqueadas" value={summary?.blocked ?? '—'} color={colors.red} hint={summary ? summary.blocked24h + ' en las últimas 24 h' : undefined}/>
            </StatGrid>

            <div style={{ background: '#0f172a', borderRadius: '12px', padding: '2rem', color: 'white', boxShadow: '0 10px 15px -3px rgba(0,0,0,0.3)', position: 'relative', overflow: 'hidden' }}>
                <div style={{ position: 'absolute', top: '-50%', left: '-10%', width: '120%', height: '200%', background: 'radial-gradient(circle at center, rgba(56,189,248,0.1) 0%, transparent 60%)' }}/>
                <div style={{ position: 'relative' }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: '15px', marginBottom: '2rem', flexWrap: 'wrap' }}>
                        <Server size={28} color="#38bdf8"/>
                        <h2 style={{ margin: 0, fontSize: '1.4rem', fontWeight: 500 }}>Rendimiento del Servidor DB-Shield (En vivo)</h2>
                        <span style={{ marginLeft: 'auto', background: live ? 'rgba(16,185,129,0.2)' : 'rgba(239,68,68,0.2)', color: live ? '#34d399' : '#fca5a5', padding: '5px 12px', borderRadius: '20px', fontSize: '0.85rem', fontWeight: 'bold', display: 'flex', alignItems: 'center', gap: '6px' }}>
                            <span style={{ width: '8px', height: '8px', background: live ? '#34d399' : '#fca5a5', borderRadius: '50%', boxShadow: `0 0 8px ${live ? '#34d399' : '#fca5a5'}` }}/>
                            {live ? 'Activo · actualiza cada 5 s' : 'Sin conexión con el backend'}
                        </span>
                    </div>
                    <div style={{ display: 'flex', gap: '30px', flexWrap: 'wrap' }}>
                        <Meter icon={<Cpu size={18}/>} label="Carga de CPU" value={cpu == null ? 'No disponible' : cpu.toFixed(1) + '%'} percent={cpu} color={cpu != null && cpu > 70 ? colors.red : '#38bdf8'}/>
                        <Meter icon={<HardDrive size={18}/>} label="Memoria JVM" value={telemetry ? `${mib(telemetry.heapUsedBytes).toFixed(0)} MiB${telemetry.heapMaxBytes ? ' / ' + mib(telemetry.heapMaxBytes).toFixed(0) + ' MiB' : ''}` : 'No disponible'} percent={heapPercent} color="#a78bfa"/>
                        <Meter icon={<Zap size={18}/>} label="Latencia HTTP media" value={latency == null ? 'No disponible' : latency.toFixed(1) + ' ms'} percent={latency == null ? null : Math.min(100, latency / 500 * 100)} color="#34d399"/>
                    </div>
                    {telemetry && <p style={{ margin: '1.25rem 0 0', color: '#94a3b8', fontSize: '0.8rem' }}>Tiempo activo: {(telemetry.uptimeSeconds / 60).toFixed(0)} min · {telemetry.httpRequests.toLocaleString('es-PE')} peticiones atendidas. Datos medidos en el proceso del backend.</p>}
                </div>
            </div>

            <Card title="Gestión de Inquilinos" right={<SearchBox value={search} onChange={setSearch} placeholder="Buscar por correo..."/>}>
                <Table columns={6} empty={!filtered.length && (loading ? 'Consultando…' : 'No se encontraron usuarios que coincidan con la búsqueda.')}
                    head={<><th style={th}>Correo del Usuario</th><th style={th}>Rol</th><th style={{ ...th, textAlign: 'center' }}>BDs</th><th style={{ ...th, textAlign: 'center' }}>Consultas inspeccionadas</th><th style={{ ...th, textAlign: 'center' }}>Bloqueadas</th><th style={{ ...th, textAlign: 'center' }}>Acciones</th></>}>
                    {filtered.map(u => {
                        const dbs = ownedBy(u);
                        const total = dbs.reduce((n, c) => n + c.allowed + c.blocked, 0);
                        const blocked = dbs.reduce((n, c) => n + c.blocked, 0);
                        return <tr key={u.id} style={{ opacity: isActive(u) ? 1 : 0.65 }}>
                            <td style={{ ...td, fontWeight: 'bold', color: isActive(u) ? '#334155' : colors.red }}>{u.username}{!isActive(u) && <span style={{ marginLeft: '10px' }}><Badge solid color={colors.red}>Suspendido</Badge></span>}</td>
                            <td style={td}><Badge solid color={isAdminRole(u.role) ? colors.blue : colors.violet}>{isAdminRole(u.role) ? 'Administrador' : 'Cliente'}</Badge></td>
                            <td style={{ ...td, textAlign: 'center', fontWeight: 'bold' }}>{dbs.length}</td>
                            <td style={{ ...td, textAlign: 'center', color: colors.green }}><span style={{ display: 'inline-flex', alignItems: 'center', gap: '6px' }}><Activity size={16}/> {total.toLocaleString('es-PE')}</span></td>
                            <td style={{ ...td, textAlign: 'center', fontWeight: 'bold', color: blocked ? colors.red : colors.slate }}>{blocked.toLocaleString('es-PE')}</td>
                            <td style={{ ...td, textAlign: 'center' }}><ActionButton tone="blue" onClick={() => setSelected(u)}><Eye size={16}/> Ver BDs</ActionButton></td>
                        </tr>;
                    })}
                </Table>
            </Card>

            <Card title="Mis conexiones" icon={<Database size={22} color={colors.blue}/>}
                right={<Link to="/admin/connections" style={{ background: '#3b82f6', color: 'white', padding: '10px 18px', borderRadius: '8px', fontWeight: 'bold', textDecoration: 'none' }}>Gestionar conexiones →</Link>}>
                <p style={{ margin: 0, color: '#64748b' }}>Registra, verifica y edita las conexiones a bases de datos que administras (SSL, credenciales y estado).</p>
            </Card>
        </Body>

        {selected && <Modal title={'Bases de datos de ' + selected.username} icon={<Database size={24} color={colors.blue}/>} width={1100} onClose={() => setSelected(null)}>
            <Table columns={6} empty={!ownedBy(selected).length && 'Este usuario no tiene bases de datos registradas.'}
                head={<><th style={th}>Instancia / Host</th><th style={th}>Motor</th><th style={{ ...th, textAlign: 'center' }}>Proxy</th><th style={{ ...th, textAlign: 'center' }}>Permitidas</th><th style={{ ...th, textAlign: 'center' }}>Bloqueadas</th><th style={{ ...th, textAlign: 'center' }}>Estado</th></>}>
                {ownedBy(selected).map(c => <tr key={c.id}>
                    <td style={td}><div style={{ fontWeight: 'bold', color: '#334155' }}>{c.name}</div><div style={{ color: '#94a3b8', fontSize: '0.8rem', marginTop: '3px', wordBreak: 'break-all' }}>{c.host}</div></td>
                    <td style={{ ...td, color: colors.slate }}>{c.type}</td>
                    <td style={{ ...td, textAlign: 'center' }}>{c.proxyEnabled ? <Badge color={colors.green}>Protegida</Badge> : <Badge color={colors.amber}>Sin proxy</Badge>}</td>
                    <td style={{ ...td, textAlign: 'center' }}>{c.allowed.toLocaleString('es-PE')}</td>
                    <td style={{ ...td, textAlign: 'center', fontWeight: 'bold', color: c.blocked ? colors.red : colors.slate }}>{c.blocked.toLocaleString('es-PE')}</td>
                    <td style={{ ...td, textAlign: 'center' }}>{c.active ? <Badge color={colors.green}>Habilitada</Badge> : <Badge color={colors.slate}>Deshabilitada</Badge>}</td>
                </tr>)}
            </Table>
        </Modal>}
    </Page>;
}
