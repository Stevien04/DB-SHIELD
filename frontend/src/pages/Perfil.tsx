import { useEffect, useState } from 'react';
import { UserCircle, Save, Mail, CheckCircle2 } from 'lucide-react';
import api from '../services/api';
import Sessions from './Sessions';

type Profile = { username: string; fullName: string; country: string; city: string; phone: string };

const empty: Profile = { username: '', fullName: '', country: '', city: '', phone: '' };

const labelStyle: React.CSSProperties = { display: 'block', color: '#475569', fontSize: 13, marginBottom: 6, fontWeight: 600 };
const inputStyle: React.CSSProperties = { width: '100%', padding: '10px 12px', borderRadius: 8, border: '1px solid #cbd5e1', background: 'white', boxSizing: 'border-box', fontSize: 14 };

export default function Perfil() {
    const [form, setForm] = useState<Profile>(empty);
    const [loading, setLoading] = useState(true);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');

    useEffect(() => {
        let cancelled = false;
        (async () => {
            setLoading(true); setError('');
            try {
                const { data } = await api.get<Profile>('/profile');
                if (!cancelled) setForm({ ...empty, ...data });
            } catch (e: any) {
                if (!cancelled) setError(e.response?.data?.message || 'No se pudo cargar tu perfil. Revisa la conexión.');
            } finally {
                if (!cancelled) setLoading(false);
            }
        })();
        return () => { cancelled = true; };
    }, []);

    const set = (k: keyof Profile) => (e: React.ChangeEvent<HTMLInputElement>) => setForm(f => ({ ...f, [k]: e.target.value }));

    async function save(e: React.FormEvent) {
        e.preventDefault();
        setError(''); setNotice('');
        if (form.phone && !/^\d{9}$/.test(form.phone)) { setError('El teléfono debe tener exactamente 9 dígitos numéricos.'); return; }
        setSaving(true);
        try {
            const { data } = await api.put<Profile>('/profile', {
                fullName: form.fullName, country: form.country, city: form.city, phone: form.phone
            });
            setForm({ ...empty, ...data });
            setNotice('Tus datos se actualizaron correctamente.');
        } catch (e: any) {
            setError(e.response?.data?.message || 'No se pudieron guardar los cambios.');
        } finally { setSaving(false); }
    }

    return <div style={{ padding: '30px', color: '#17233a', maxWidth: 980 }}>
        <h1 style={{ fontSize: '1.9rem', marginBottom: 8, display: 'flex', alignItems: 'center', gap: 12 }}>
            <UserCircle size={30} color="#0284c7" /> Mi perfil
        </h1>
        <p style={{ color: '#64748b', marginBottom: 22 }}>Actualiza tus datos personales. El correo no se puede modificar.</p>

        {error && <p role="alert" style={{ padding: 12, background: '#fee2e2', color: '#991b1b', borderRadius: 8, marginBottom: 16 }}>{error}</p>}
        {notice && <p style={{ padding: 12, background: '#dcfce7', color: '#166534', borderRadius: 8, marginBottom: 16, display: 'flex', alignItems: 'center', gap: 8 }}><CheckCircle2 size={18} /> {notice}</p>}

        {loading ? <p>Cargando tu perfil…</p> : <form onSubmit={save} style={{ background: '#f8fafc', border: '1px solid #e2e8f0', borderRadius: 14, padding: 24 }}>
            <div style={{ marginBottom: 18 }}>
                <label style={labelStyle}><Mail size={13} style={{ verticalAlign: 'middle', marginRight: 5 }} /> Correo (no editable)</label>
                <input value={form.username} disabled style={{ ...inputStyle, background: '#e2e8f0', color: '#64748b', cursor: 'not-allowed' }} />
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 16 }}>
                <div>
                    <label style={labelStyle}>Nombre completo</label>
                    <input value={form.fullName} onChange={set('fullName')} placeholder="Tu nombre y apellidos" style={inputStyle} />
                </div>
                <div>
                    <label style={labelStyle}>Teléfono</label>
                    <input value={form.phone} onChange={set('phone')} placeholder="9 dígitos" inputMode="numeric" style={inputStyle} />
                </div>
                <div>
                    <label style={labelStyle}>País</label>
                    <input value={form.country} onChange={set('country')} placeholder="Tu país" style={inputStyle} />
                </div>
                <div>
                    <label style={labelStyle}>Ciudad</label>
                    <input value={form.city} onChange={set('city')} placeholder="Tu ciudad" style={inputStyle} />
                </div>
            </div>
            <div style={{ marginTop: 22 }}>
                <button type="submit" disabled={saving} style={{ padding: '11px 20px', background: saving ? '#7dd3fc' : '#0284c7', color: 'white', border: 'none', borderRadius: 8, cursor: saving ? 'default' : 'pointer', display: 'flex', gap: 8, alignItems: 'center', fontWeight: 600 }}>
                    <Save size={17} /> {saving ? 'Guardando…' : 'Guardar cambios'}
                </button>
            </div>
        </form>}

        <div style={{ marginTop: 10, borderTop: '1px solid #e2e8f0' }}>
            <Sessions />
        </div>
    </div>;
}
