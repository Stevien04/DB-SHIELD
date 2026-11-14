import { useCallback, useEffect, useState } from 'react';
import { Activity, Ban, Database, RefreshCw, ShieldAlert, Unlock, UserPlus, Users } from 'lucide-react';
import api from '../services/api';
import { useAuth } from '../context/AuthContext';
import { ActionButton, Alert, Badge, Body, Card, HeaderButton, Modal, Page, PageHeader, PrimaryButton, SearchBox, StatCard, StatGrid, Table, colors, formatDate, td, th } from '../components/ui';

type User = { id: number; username: string; role: string; active?: boolean; isActive?: boolean; fullName?: string; country?: string; city?: string; phone?: string; banReason?: string; bannedAt?: string };
type Connection = { id: number; owner: string };
type Audit = { id: number; timestamp: string; action: string; details: string };

const isActive = (u: User) => u.active ?? u.isActive ?? false;
const isAdminRole = (role: string) => role.replace('ROLE_', '') === 'ADMIN_DBA';
const locationData: Record<string, string[]> = {
    'Perú': ['Lima', 'Arequipa', 'Cusco', 'Piura', 'Tacna'],
    'Colombia': ['Bogotá', 'Medellín', 'Cali', 'Cartagena'],
    'Chile': ['Santiago', 'Valparaíso', 'Concepción'],
    'México': ['CDMX', 'Guadalajara', 'Monterrey']
};
const field = { width: '100%', padding: '10px', borderRadius: '6px', border: '1px solid #cbd5e1', background: 'white', boxSizing: 'border-box' } as const;
const label = { display: 'block', color: '#475569', fontSize: '0.85rem', marginBottom: '5px', fontWeight: 'bold' } as const;

function currentUsername(token: string | null) {
    try { return JSON.parse(atob((token || '').split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).sub as string; } catch { return ''; }
}

export default function AdminUsers() {
    const { token } = useAuth();
    const me = currentUsername(token);
    const [users, setUsers] = useState<User[]>([]);
    const [connections, setConnections] = useState<Connection[]>([]);
    const [search, setSearch] = useState('');
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');
    const [editing, setEditing] = useState<User | null>(null);
    const [form, setForm] = useState({ fullName: '', country: '', city: '', phone: '', role: 'USER' });
    const [formError, setFormError] = useState('');
    const [creating, setCreating] = useState(false);
    const [newUser, setNewUser] = useState({ username: '', password: '', role: 'USER' });
    const [banTarget, setBanTarget] = useState<User | null>(null);
    const [banReason, setBanReason] = useState('');
    const [historyUser, setHistoryUser] = useState<User | null>(null);
    const [history, setHistory] = useState<Audit[] | null>(null);

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try {
            const [u, d] = await Promise.all([api.get<User[]>('/users'), api.get<Connection[]>('/databases')]);
            setUsers(u.data); setConnections(d.data);
        } catch { setError('No se pudieron consultar los usuarios. Revisa la conexión con el servidor.'); }
        finally { setLoading(false); }
    }, []);
    useEffect(() => { void reload(); }, [reload]);

    async function run(action: () => Promise<unknown>, success: string) {
        setLoading(true); setError(''); setNotice('');
        try { await action(); setNotice(success); await reload(); return true; }
        catch (e: any) { setError(e.response?.data?.message || 'No se pudo completar la operación.'); return false; }
        finally { setLoading(false); }
    }

    function openEdit(u: User) {
        setFormError(''); setEditing(u);
        setForm({ fullName: u.fullName || '', country: u.country || '', city: u.city || '', phone: u.phone || '', role: u.role.replace('ROLE_', '') });
    }
    async function saveEdit() {
        if (!editing) return;
        if (form.phone && !/^\d{9}$/.test(form.phone)) { setFormError('El teléfono debe tener exactamente 9 dígitos numéricos.'); return; }
        const ok = await run(() => api.put('/users/' + editing.id, { ...form, active: isActive(editing), banReason: editing.banReason }), 'Datos de ' + editing.username + ' actualizados.');
        if (ok) setEditing(null);
    }
    async function createUser(e: React.FormEvent) {
        e.preventDefault();
        const ok = await run(() => api.post('/users', { username: newUser.username.trim(), password: newUser.password, role: newUser.role }), 'Cuenta ' + newUser.username.trim() + ' creada.');
        if (ok) { setCreating(false); setNewUser({ username: '', password: '', role: 'USER' }); }
    }
    async function confirmBan() {
        if (!banTarget) return;
        if (!banReason.trim()) { setError('Escribe el motivo de la suspensión.'); return; }
        const target = banTarget;
        const ok = await run(() => api.put('/users/' + target.id, { role: target.role, active: false, banReason: banReason.trim() }), target.username + ' fue suspendido y sus sesiones se cerraron.');
        if (ok) { setBanTarget(null); setBanReason(''); }
    }
    async function reactivate(u: User) {
        await run(() => api.put('/users/' + u.id, { role: u.role, active: true }), u.username + ' fue reactivado.');
    }
    async function openHistory(u: User) {
        setHistoryUser(u); setHistory(null);
        try { setHistory((await api.get<{ content: Audit[] }>('/audit-log/page', { params: { username: u.username, size: 100 } })).data.content); }
        catch { setHistory([]); setError('No se pudo consultar el historial de ' + u.username + '.'); }
    }

    const filtered = users.filter(u => (u.username + ' ' + (u.fullName || '')).toLowerCase().includes(search.toLowerCase()));
    const suspended = users.filter(u => !isActive(u)).length;
    const connectionsOf = (u: User) => connections.filter(c => c.owner === u.username).length;

    return <Page>
        <PageHeader icon={<ShieldAlert size={36}/>} title="Gestión de Usuarios" subtitle="Administra roles, accesos y revisa el historial de acciones de los inquilinos."
            actions={<><HeaderButton disabled={loading} onClick={() => void reload()}><RefreshCw size={16}/> Actualizar</HeaderButton><HeaderButton onClick={() => setCreating(true)}><UserPlus size={16}/> Crear usuario</HeaderButton></>}/>
        <Body>
            {error && <Alert>{error}</Alert>}
            {notice && <Alert tone="success">{notice}</Alert>}
            <StatGrid>
                <StatCard icon={<Users size={24}/>} label="Usuarios Registrados" value={users.length} color={colors.blue}/>
                <StatCard icon={<Activity size={24}/>} label="Cuentas Habilitadas" value={users.length - suspended} color={colors.green}/>
                <StatCard icon={<Ban size={24}/>} label="Usuarios Suspendidos" value={suspended} color={colors.red}/>
                <StatCard icon={<Database size={24}/>} label="Conexiones Registradas" value={connections.length} color={colors.violet}/>
            </StatGrid>
            <Card title="Gestión de Inquilinos" right={<SearchBox value={search} onChange={setSearch} placeholder="Buscar por correo o nombre..."/>}>
                <Table columns={5} empty={!filtered.length && (loading ? 'Consultando usuarios…' : 'No se encontraron usuarios que coincidan con la búsqueda.')}
                    head={<><th style={th}>Correo del Usuario</th><th style={th}>Rol</th><th style={{ ...th, textAlign: 'center' }}>Bases de datos</th><th style={th}>Estado</th><th style={{ ...th, textAlign: 'center' }}>Acciones</th></>}>
                    {filtered.map(u => {
                        const banned = !isActive(u);
                        return <tr key={u.id} style={{ opacity: banned ? 0.75 : 1 }}>
                            <td style={{ ...td, fontWeight: 'bold', color: banned ? colors.red : '#334155' }}>
                                <button onClick={() => openEdit(u)} title="Ver o editar detalles" style={{ background: 'none', border: 'none', padding: 0, font: 'inherit', color: 'inherit', cursor: 'pointer', textDecoration: 'underline' }}>{u.username}</button>
                                {u.fullName && <div style={{ fontWeight: 'normal', color: '#94a3b8', fontSize: '0.8rem', marginTop: '3px' }}>{u.fullName}</div>}
                            </td>
                            <td style={td}><Badge solid color={isAdminRole(u.role) ? colors.blue : colors.violet}>{isAdminRole(u.role) ? 'Administrador' : 'Cliente'}</Badge></td>
                            <td style={{ ...td, textAlign: 'center', fontWeight: 'bold', color: '#0f172a' }}>{connectionsOf(u)}</td>
                            <td style={td}>{banned ? <><Badge solid color={colors.red}>Suspendido</Badge>
                                {(u.banReason || u.bannedAt) && <div style={{ marginTop: '8px', fontSize: '0.75rem', color: colors.red }}>{u.banReason && <><strong>Motivo:</strong> {u.banReason}<br/></>}{u.bannedAt && <><strong>Fecha:</strong> {formatDate(u.bannedAt)}</>}</div>}</>
                                : <Badge color={colors.green}>Habilitado</Badge>}</td>
                            <td style={{ ...td, textAlign: 'center' }}><div style={{ display: 'flex', justifyContent: 'center', gap: '10px', flexWrap: 'wrap' }}>
                                <ActionButton onClick={() => void openHistory(u)}><Activity size={16}/> Historial</ActionButton>
                                {u.username !== me && (banned
                                    ? <ActionButton tone="green" disabled={loading} onClick={() => void reactivate(u)}><Unlock size={16}/> Reactivar</ActionButton>
                                    : <ActionButton tone="red" disabled={loading} onClick={() => { setBanTarget(u); setBanReason(''); }}><Ban size={16}/> Suspender</ActionButton>)}
                            </div></td>
                        </tr>;
                    })}
                </Table>
            </Card>
        </Body>

        {historyUser && <Modal title={'Historial de ' + historyUser.username} icon={<Activity size={24} color={colors.blue}/>} onClose={() => setHistoryUser(null)}>
            {history === null ? <p style={{ textAlign: 'center', color: '#64748b' }}>Consultando la bitácora…</p>
                : <Table columns={3} empty={!history.length && 'No hay acciones registradas para este usuario.'}
                    head={<><th style={th}>Fecha</th><th style={th}>Acción</th><th style={th}>Detalles</th></>}>
                    {history.map(a => <tr key={a.id}><td style={{ ...td, fontSize: '0.9rem', whiteSpace: 'nowrap' }}>{formatDate(a.timestamp)}</td>
                        <td style={{ ...td, fontWeight: 'bold', color: colors.blue, fontSize: '0.9rem' }}>{a.action}</td><td style={{ ...td, fontSize: '0.9rem' }}>{a.details}</td></tr>)}
                </Table>}
        </Modal>}

        {editing && <Modal title="Detalles del Usuario" icon={<Users size={24} color={colors.blue}/>} width={520} onClose={() => setEditing(null)}>
            <div style={{ display: 'grid', gap: '1rem' }}>
                <div><label style={{ ...label, color: '#64748b', fontWeight: 'normal' }}>Correo electrónico (no modificable)</label><input value={editing.username} disabled style={{ ...field, background: '#f1f5f9', color: '#94a3b8' }}/></div>
                <div><label style={label} htmlFor="u-name">Nombre completo</label><input id="u-name" style={field} value={form.fullName} onChange={e => setForm({ ...form, fullName: e.target.value })} placeholder="Ej: Juan Pérez"/></div>
                <div><label style={label} htmlFor="u-country">País</label><select id="u-country" style={field} value={form.country} onChange={e => setForm({ ...form, country: e.target.value, city: '' })}>
                    <option value="">Seleccione un país</option>{[...new Set([...Object.keys(locationData), ...(form.country ? [form.country] : [])])].map(c => <option key={c} value={c}>{c}</option>)}</select></div>
                <div><label style={label} htmlFor="u-city">Ciudad</label><select id="u-city" style={field} disabled={!form.country} value={form.city} onChange={e => setForm({ ...form, city: e.target.value })}>
                    <option value="">Seleccione una ciudad</option>{[...new Set([...(locationData[form.country] || []), ...(form.city ? [form.city] : [])])].map(c => <option key={c} value={c}>{c}</option>)}</select></div>
                <div><label style={label} htmlFor="u-phone">Teléfono</label><input id="u-phone" style={{ ...field, borderColor: formError ? colors.red : '#cbd5e1' }} value={form.phone} onChange={e => { setForm({ ...form, phone: e.target.value }); setFormError(''); }} placeholder="Ej: 999888777"/>
                    {formError && <div style={{ color: colors.red, fontSize: '0.8rem', marginTop: '5px' }}>{formError}</div>}</div>
                <div><label style={label} htmlFor="u-role">Rol</label><select id="u-role" style={field} disabled={editing.username === me} value={form.role} onChange={e => setForm({ ...form, role: e.target.value })}>
                    <option value="USER">Cliente</option><option value="ADMIN_DBA">Administrador DBA</option></select>
                    {editing.username === me && <div style={{ color: '#94a3b8', fontSize: '0.75rem', marginTop: '5px' }}>No puedes cambiar tu propio rol.</div>}</div>
                <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '10px' }}><PrimaryButton tone="neutral" onClick={() => setEditing(null)}>Cancelar</PrimaryButton><PrimaryButton disabled={loading} onClick={() => void saveEdit()}>Guardar cambios</PrimaryButton></div>
            </div>
        </Modal>}

        {creating && <Modal title="Crear usuario" icon={<UserPlus size={24} color={colors.blue}/>} width={480} onClose={() => setCreating(false)}>
            <form onSubmit={createUser} style={{ display: 'grid', gap: '1rem' }}>
                <div><label style={label} htmlFor="n-user">Correo o usuario</label><input id="n-user" required maxLength={100} style={field} value={newUser.username} onChange={e => setNewUser({ ...newUser, username: e.target.value })}/></div>
                <div><label style={label} htmlFor="n-pass">Contraseña</label><input id="n-pass" required minLength={8} type="password" autoComplete="new-password" style={field} value={newUser.password} onChange={e => setNewUser({ ...newUser, password: e.target.value })} placeholder="Mínimo 8 caracteres"/></div>
                <div><label style={label} htmlFor="n-role">Rol</label><select id="n-role" style={field} value={newUser.role} onChange={e => setNewUser({ ...newUser, role: e.target.value })}><option value="USER">Cliente</option><option value="ADMIN_DBA">Administrador DBA</option></select></div>
                <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '10px' }}><PrimaryButton tone="neutral" onClick={() => setCreating(false)}>Cancelar</PrimaryButton><PrimaryButton type="submit" disabled={loading}>Crear cuenta</PrimaryButton></div>
            </form>
        </Modal>}

        {banTarget && <Modal title="Motivo de Suspensión" icon={<Ban size={24} color={colors.red}/>} width={550} onClose={() => setBanTarget(null)}>
            <p style={{ color: '#64748b', fontSize: '0.9rem', marginTop: 0 }}>Ingresa el motivo por el cual suspenderás a <strong>{banTarget.username}</strong>. Sus sesiones activas se cerrarán.</p>
            <textarea aria-label="Motivo de suspensión" value={banReason} onChange={e => setBanReason(e.target.value)} placeholder="Ej: Intentos reiterados de inyección SQL"
                style={{ ...field, minHeight: '100px', fontFamily: 'inherit', marginBottom: '1.5rem' }}/>
            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '10px' }}><PrimaryButton tone="neutral" onClick={() => setBanTarget(null)}>Cancelar</PrimaryButton><PrimaryButton tone="red" disabled={loading} onClick={() => void confirmBan()}>Confirmar suspensión</PrimaryButton></div>
        </Modal>}
    </Page>;
}
