import { useEffect, useState } from 'react';
import api from '../services/api';

// Informes que el usuario publicó en SU Power BI y se muestran embebidos aquí (inserción segura).
// Microsoft pide iniciar sesión dentro del marco; DB-Shield solo guarda el enlace /reportEmbed.
type Dashboard = { id: number; nombre: string; url_insercion: string; creado: string };

export default function PowerBIDashboards() {
    const [items, setItems] = useState<Dashboard[]>([]);
    const [selected, setSelected] = useState<number | null>(null);
    const [name, setName] = useState('');
    const [url, setUrl] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const [showForm, setShowForm] = useState(false);
    const [full, setFull] = useState(false);

    const load = async (pick?: number) => {
        const { data } = await api.get<Dashboard[]>('/powerbi/dashboards');
        setItems(data);
        setSelected(cur => pick ?? (data.some(d => d.id === cur) ? cur : data[0]?.id ?? null));
        if (!data.length) setShowForm(true);
    };
    useEffect(() => { load().catch(() => setError('No se pudieron cargar tus informes.')); }, []);

    const add = async () => {
        setBusy(true); setError('');
        try {
            const { data } = await api.post('/powerbi/dashboards', { name: name.trim(), url: url.trim() });
            setName(''); setUrl(''); setShowForm(false); await load(data.id);
        } catch (e: any) { setError(e.response?.data?.message || 'No se pudo guardar el informe.'); }
        finally { setBusy(false); }
    };
    const remove = async (d: Dashboard) => {
        if (!window.confirm(`¿Quitar "${d.nombre}" de DB-Shield? El informe seguirá existiendo en tu Power BI.`)) return;
        setBusy(true); setError('');
        try { await api.delete(`/powerbi/dashboards/${d.id}`); await load(); }
        catch { setError('No se pudo quitar el informe.'); }
        finally { setBusy(false); }
    };

    const current = items.find(d => d.id === selected);
    const frameStyle: React.CSSProperties = full
        ? { position: 'fixed', inset: 0, width: '100vw', height: '100vh', zIndex: 1000, border: 0, background: 'white' }
        : { width: '100%', height: '72vh', minHeight: 480, border: '1px solid #e2e8f0', borderRadius: 8, background: 'white' };

    return <div className="bi-card">
        <style>{`.bi-tabs{display:flex;flex-wrap:wrap;gap:8px;margin:12px 0}.bi-tabs button.sel{background:#172033;color:#f2c811}.bi-ghost{background:#e2e8f0 !important}.bi-danger{background:#fee2e2 !important;color:#b91c1c !important}.bi-close{position:fixed;top:12px;right:16px;z-index:1001}`}</style>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
            <h3 style={{ margin: 0 }}>Mis dashboards de Power BI</h3>
            <button className="bi-ghost" onClick={() => setShowForm(s => !s)}>{showForm ? 'Cerrar' : '+ Agregar informe'}</button>
        </div>

        {showForm && <div style={{ marginTop: 12 }}>
            <ol className="bi-steps">
                <li>Arma tu informe en Power BI Desktop con la plantilla de abajo y publícalo (<b>Inicio → Publicar</b>) en tu área de trabajo.</li>
                <li>En Power BI Service abre el informe → <b>Archivo → Insertar informe → Sitio web o portal</b> y copia el enlace (o el código del iframe).</li>
                <li>En Power BI Service configura la <b>actualización programada</b> del modelo semántico para que los datos se renueven.</li>
            </ol>
            <p style={{ color: '#b45309' }}>No uses “Publicar en la web”: ese enlace es público y DB-Shield lo rechaza.</p>
            <label>Nombre<input type="text" value={name} maxLength={100} placeholder="Ataques por base" onChange={e => setName(e.target.value)} /></label>
            <label>Enlace de inserción<input type="text" value={url} placeholder="https://app.powerbi.com/reportEmbed?reportId=…" onChange={e => setUrl(e.target.value)} /></label>
            <button disabled={busy || !name.trim() || !url.trim()} onClick={add}>{busy ? 'Guardando…' : 'Guardar informe'}</button>
        </div>}

        {error && <p role="alert" style={{ color: '#dc2626' }}>{error}</p>}

        {!!items.length && <>
            <div className="bi-tabs">{items.map(d =>
                <button key={d.id} className={d.id === selected ? 'sel' : 'bi-ghost'} onClick={() => setSelected(d.id)}>{d.nombre}</button>)}
            </div>
            {current && <>
                <div style={{ display: 'flex', gap: 8, marginBottom: 8, flexWrap: 'wrap' }}>
                    <button className="bi-ghost" onClick={() => setFull(true)}>Pantalla completa</button>
                    <a href={current.url_insercion} target="_blank" rel="noopener noreferrer"><button className="bi-ghost">Abrir en pestaña nueva</button></a>
                    <button className="bi-danger" disabled={busy} onClick={() => remove(current)}>Quitar</button>
                </div>
                {full && <button className="bi-close" onClick={() => setFull(false)}>Cerrar pantalla completa</button>}
                <iframe key={current.id} title={current.nombre} src={current.url_insercion} style={frameStyle}
                    allowFullScreen referrerPolicy="strict-origin-when-cross-origin" />
                <p style={{ fontSize: 13, color: '#64748b' }}>Si ves la pantalla de inicio de sesión, entra con tu cuenta de Power BI (Microsoft de trabajo o universidad). Los datos se muestran según la última actualización del informe.</p>
            </>}
        </>}
    </div>;
}
