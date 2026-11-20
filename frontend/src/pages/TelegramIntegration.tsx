import { useCallback, useEffect, useState } from 'react';
import { RefreshCcw, Send, CheckCircle2, XCircle, MessageCircle } from 'lucide-react';
import api from '../services/api';

type TelegramStatus = {
    enabled: boolean; reason: string | null; chat: string | null; commandsEnabled: boolean; cooldownSeconds: number;
    sent: number; failed: number; grouped: number; dropped: number; pending: number;
    lastSuccessAt: string | null; lastErrorAt: string | null; lastError: string | null;
};
const date = (value: string | null) => value ? new Date(value).toLocaleString('es-PE') : '—';
const card = { border: '1px solid #e2e8f0', padding: 16, borderRadius: 10, background: '#f8fafc' } as const;

export default function TelegramIntegration({ embedded = false }: { embedded?: boolean }) {
    const [status, setStatus] = useState<TelegramStatus | null>(null);
    const [loading, setLoading] = useState(true);
    const [sending, setSending] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');

    const reload = useCallback(async () => {
        setLoading(true); setError('');
        try { setStatus((await api.get<TelegramStatus>('/admin/integrations/telegram')).data); }
        catch (e: any) { setStatus(null); setError(e.response?.data?.message || 'No se pudo consultar el estado de Telegram.'); }
        finally { setLoading(false); }
    }, []);

    useEffect(() => { void reload(); }, [reload]);

    async function sendTest() {
        setSending(true); setError(''); setNotice('');
        try {
            const { data } = await api.post<{ message: string }>('/admin/integrations/telegram/test');
            setNotice(data.message);
        } catch (e: any) { setError(e.response?.data?.message || 'No se pudo enviar el mensaje de prueba.'); }
        finally { setSending(false); void reload(); }
    }

    return <div style={{ padding: embedded ? 20 : '30px', color: '#17233a', maxWidth: '980px' }}>
        {embedded
            ? <h3 style={{ marginTop: 0, marginBottom: 8, display: 'flex', gap: 8, alignItems: 'center' }}><MessageCircle size={20} color="#229ED9"/> Integración global (bot oficial y chat administrativo)</h3>
            : <h1 style={{ fontSize: '1.9rem', marginBottom: 8, display: 'flex', gap: 10, alignItems: 'center' }}><MessageCircle size={28} color="#229ED9"/> Integración con Telegram</h1>}
        <p style={{ color: '#64748b', marginBottom: 20 }}>
            DB-Shield envía una alerta al Telegram del administrador cuando el proxy bloquea una consulta peligrosa,
            cuando se detecta inyección SQL en el login o cuando una cuenta sufre un posible ataque de fuerza bruta.
            Desde Telegram también puedes escribir <b>/estado</b> al bot para recibir un resumen de las últimas 24 horas.
        </p>
        <div style={{ display: 'flex', gap: 12, marginBottom: 18, flexWrap: 'wrap' }}>
            <button disabled={loading || sending} onClick={() => void reload()} style={{ padding: '10px 14px', border: '1px solid #cbd5e1', borderRadius: 8, cursor: 'pointer', display: 'flex', gap: 8, alignItems: 'center' }}><RefreshCcw size={16}/> Actualizar</button>
            <button disabled={loading || sending || !status?.enabled} onClick={() => void sendTest()} style={{ padding: '10px 14px', background: status?.enabled ? '#229ED9' : '#94a3b8', color: 'white', border: 'none', borderRadius: 8, cursor: status?.enabled ? 'pointer' : 'not-allowed', display: 'flex', gap: 8, alignItems: 'center' }}><Send size={16}/> {sending ? 'Enviando…' : 'Enviar mensaje de prueba'}</button>
        </div>
        {error && <p role="alert" style={{ padding: 12, background: '#fee2e2', color: '#991b1b', borderRadius: 8 }}>{error}</p>}
        {notice && <p role="status" style={{ padding: 12, background: '#dcfce7', color: '#166534', borderRadius: 8 }}>{notice}</p>}
        {loading && !status ? <p>Consultando estado…</p> : status && <>
            <div style={{ ...card, display: 'flex', gap: 12, alignItems: 'center', marginBottom: 16, background: status.enabled ? '#f0fdf4' : '#fff7ed', borderColor: status.enabled ? '#bbf7d0' : '#fed7aa' }}>
                {status.enabled ? <CheckCircle2 color="#15803d"/> : <XCircle color="#c2410c"/>}
                <div>
                    <strong>{status.enabled ? 'Integración activa' : 'Integración inactiva'}</strong>
                    <div style={{ fontSize: 13, color: '#475569' }}>
                        {status.enabled
                            ? <>Chat destino {status.chat} · Comandos {status.commandsEnabled ? 'habilitados (/estado, /ayuda)' : 'deshabilitados'} · Alertas repetidas agrupadas cada {status.cooldownSeconds} s</>
                            : <>{status.reason}. Configura TELEGRAM_BOT_TOKEN y TELEGRAM_CHAT_ID en el archivo .env y reinicia el backend.</>}
                    </div>
                </div>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 12 }}>
                {([['Alertas enviadas', status.sent], ['Envíos fallidos', status.failed], ['Agrupadas (anti-spam)', status.grouped], ['Descartadas (cola llena)', status.dropped], ['En cola', status.pending]] as [string, number][])
                    .map(([label, n]) => <div key={label} style={card}><div style={{ color: '#64748b', fontSize: 13 }}>{label}</div><strong style={{ fontSize: 28 }}>{n}</strong></div>)}
            </div>
            <p style={{ fontSize: 13, color: '#475569', marginTop: 14 }}>Último envío correcto: {date(status.lastSuccessAt)}</p>
            {status.lastError && <p style={{ fontSize: 13, color: '#991b1b' }}>Último error ({date(status.lastErrorAt)}): {status.lastError}</p>}
            <p style={{ fontSize: 12, color: '#94a3b8', marginTop: 10 }}>Los contadores se reinician al reiniciar el backend. El histórico queda en Prometheus/Grafana (métrica dbshield_telegram_alerts_total).</p>
        </>}
    </div>;
}
