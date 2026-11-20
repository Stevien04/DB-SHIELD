import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ArrowLeft } from 'lucide-react';
import api from '../services/api';
import { CopyBlock } from './ProxyPanel';
import PowerBIDashboards from './PowerBIDashboards';

// Integración con Power BI: cada usuario crea una clave de REPORTES (solo lectura de sus métricas)
// y conecta Power BI Desktop a /api/v1/reports/*. La clave nunca ejecuta SQL.
const REPORTS = [
    ['bloqueos', 'Cada consulta bloqueada por el proxy: fecha, hora, base, regla, categoría, usuario y origen.'],
    ['resumen-diario', 'Total de bloqueos por día, base y regla (ideal para tendencias).'],
    ['conexiones', 'Tus bases registradas y si están protegidas por el proxy.'],
    ['cuarentena', 'Registros aislados en cuarentena lógica.'],
    ['actividad', 'Tus acciones en DB-Shield según la bitácora inmutable (sin detalles sensibles).'],
];

export default function PowerBI() {
    const [keys, setKeys] = useState<any[]>([]);
    const [name, setName] = useState('Power BI');
    const [secret, setSecret] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const base = window.location.origin;
    const navigate = useNavigate();

    const refresh = async () => { const { data } = await api.get('/integration/report-keys'); setKeys(data); };
    useEffect(() => { refresh().catch(() => setError('No se pudieron cargar las claves de reportes.')); }, []);

    const create = async () => {
        setBusy(true); setError('');
        try { const { data } = await api.post('/integration/report-keys', { name }); setSecret(data.key); await refresh(); }
        catch (e: any) { setError(e.response?.data?.message || 'No se pudo crear la clave.'); }
        finally { setBusy(false); }
    };
    const revoke = async (id: number) => {
        setBusy(true); setError('');
        try { await api.delete(`/integration/keys/${id}`); setSecret(''); await refresh(); }
        catch { setError('No se pudo revocar la clave.'); }
        finally { setBusy(false); }
    };
    const download = async () => {
        // Plantilla Power Query con la URL de este servidor. La clave NO se incluye en el archivo.
        setError('');
        const response = await fetch('/powerbi/DBShield.pq');
        if (!response.ok) { setError('No se pudo descargar la plantilla.'); return; }
        const text = (await response.text()).replace('"https://31.220.88.80"', JSON.stringify(base));
        const url = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
        const link = document.createElement('a'); link.href = url; link.download = 'DBShield-PowerBI.pq'; link.click();
        URL.revokeObjectURL(url);
    };
    const mExample = `let\n  Filas = Json.Document(Web.Contents("${base}", [\n    RelativePath = "api/v1/reports/bloqueos",\n    Headers = [#"X-API-Key" = DBShieldClave]\n  ])),\n  Tabla = Table.FromRecords(Filas)\nin\n  Tabla`;

    return <div style={{ padding: 32, background: '#f8fafc', color: '#172033', minHeight: '100%' }}>
        <style>{`.bi-card{background:white;padding:20px;border-radius:12px;margin:20px 0}.bi-card label{display:block;margin:12px 0}.bi-card input[type=text]{display:block;margin-top:6px;padding:10px;border:1px solid #cbd5e1;border-radius:8px;width:100%}.bi-card button,.bi-table button{padding:10px 16px;background:#f2c811;color:#172033;font-weight:600;border:0;border-radius:8px;cursor:pointer}.bi-table{width:100%;text-align:left;border-collapse:collapse}.bi-table td,.bi-table th{padding:10px;border-bottom:1px solid #e2e8f0}.bi-steps li{margin:8px 0}.proxy-copy{background:white;padding:20px;border-radius:12px;margin:20px 0}.proxy-copy-title{display:flex;justify-content:space-between;align-items:center;gap:12px}.proxy-copy-title h3{margin:0}.proxy-copy button{display:flex;align-items:center;gap:8px;background:#0284c7;color:white;border:0;border-radius:8px;padding:10px 16px;cursor:pointer}.proxy-copy pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#0f172a;color:#e2e8f0;padding:16px;border-radius:8px;line-height:1.7}`}</style>
        <button onClick={() => navigate('/reports')} style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 0, color: '#0284c7', cursor: 'pointer', padding: 0, fontWeight: 600 }}><ArrowLeft size={16} />Volver a Reportes</button>
        <h1 style={{ marginTop: 12 }}>Power BI</h1>
        <p>Analiza los ataques bloqueados, la cuarentena y tu actividad en Power BI. Solo verás los datos de tus propias bases.</p>

        <PowerBIDashboards />

        <h2 style={{ marginTop: 32 }}>Conectar tus datos a Power BI</h2>

        <div className="bi-card">
            <h3>1. Crea una clave de reportes</h3>
            <label>Nombre<input type="text" value={name} maxLength={100} onChange={e => setName(e.target.value)} /></label>
            <button disabled={busy || !name.trim()} onClick={create}>{busy ? 'Procesando…' : 'Crear clave de reportes'}</button>
            <p>Solo lectura de métricas: no puede ejecutar SQL ni administrar nada. Vence en 90 días y se guarda como huella SHA-256.</p>
        </div>
        {error && <p role="alert" style={{ color: '#dc2626' }}>{error}</p>}
        {secret && <><CopyBlock title="Guarda tu clave: solo se muestra ahora" code={secret} /><button onClick={() => setSecret('')}>Ocultar clave</button></>}
        {!!keys.length && <div className="bi-card" style={{ overflowX: 'auto' }}><table className="bi-table"><thead><tr><th>Nombre</th><th>Prefijo</th><th>Vencimiento</th><th>Estado</th><th>Acción</th></tr></thead>
            <tbody>{keys.map(k => <tr key={k.id}><td>{k.nombre}</td><td>{k.prefijo}…</td><td>{new Date(k.vence).toLocaleString()}</td>
                <td>{!k.activa ? 'Revocada' : new Date(k.vence) < new Date() ? 'Vencida' : 'Activa'}</td>
                <td>{k.activa && <button disabled={busy} onClick={() => revoke(k.id)}>Revocar</button>}</td></tr>)}</tbody></table></div>}

        <div className="bi-card">
            <h3>2. Conecta Power BI Desktop (forma fácil, sin código)</h3>
            <ol className="bi-steps">
                <li>En Power BI Desktop: <b>Obtener datos → Web</b> y marca la opción <b>Avanzadas</b>.</li>
                <li>En <b>Partes de la dirección URL</b> pega: <code>{base}/api/v1/reports/bloqueos</code></li>
                <li>En <b>Parámetros de encabezado HTTP de solicitud</b> agrega uno: nombre <code>X-API-Key</code>, valor = tu clave <code>dbr_…</code>.</li>
                <li>Pulsa <b>Aceptar</b> → cuando pida credenciales elige <b>Anónimo</b> → <b>Conectar</b> → <b>Cargar</b>.</li>
                <li>Para otra tabla, repite cambiando el final de la URL: <code>resumen-diario</code>, <code>conexiones</code>, <code>cuarentena</code>, <code>actividad</code>.</li>
            </ol>
            <p style={{ color: '#64748b' }}>Así no escribes nada de código y la tabla entra directo. La clave viaja en la cabecera X-API-Key por HTTPS.</p>
            <details style={{ marginTop: 8 }}>
                <summary style={{ cursor: 'pointer', fontWeight: 600 }}>Opción avanzada: cargar todas las tablas de una vez (plantilla)</summary>
                <ol className="bi-steps" style={{ marginTop: 8 }}>
                    <li><button onClick={download}>Descargar plantilla Power Query (.pq)</button></li>
                    <li>En Power BI Desktop: <b>Transformar datos → Nueva consulta → Consulta en blanco → Editor avanzado</b>. Pega cada bloque del archivo y usa el nombre indicado.</li>
                    <li>En el parámetro <b>DBShieldClave</b> pega tu clave <code>dbr_…</code>. Cuando pida credenciales del origen web, elige <b>Anónimo</b>.</li>
                </ol>
            </details>
            <p style={{ marginTop: 8 }}>Opcional: agrega las <a href="/powerbi/medidas.dax" download>medidas DAX sugeridas</a> (Modelado → Nueva medida).</p>
            <p style={{ color: '#b45309' }}>No uses “Publicar en la web”: el informe quedaría público. Antes de compartir un .pbix o .pbit, borra la clave del parámetro.</p>
        </div>

        <div className="bi-card"><h3>Tablas disponibles</h3><table className="bi-table"><thead><tr><th>Endpoint GET</th><th>Contenido</th></tr></thead>
            <tbody>{REPORTS.map(([path, text]) => <tr key={path}><td><code>/api/v1/reports/{path}</code></td><td>{text}</td></tr>)}</tbody></table></div>
        <CopyBlock title="Ejemplo mínimo en Power Query" code={mExample} />
    </div>;
}
