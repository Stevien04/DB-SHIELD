import { useEffect, useRef, useState } from 'react';
import { ShieldAlert, X } from 'lucide-react';
import api from '../services/api';
import { useAuth } from '../context/AuthContext';

/** Bloqueo recibido por SSE. El backend nunca envía el SQL. */
export interface BlockedAlert {
    id: string;
    timestamp: string;
    rule: string;
    ruleDescription: string;
    database: string;
    databaseUser: string;
    origin: string;
    connectionId: number | null;
    connectionName: string | null;
    engine: string | null;
    appUser: string | null;
    clientIp: string | null;
    appRoute: string | null;
    /** blocked = no se ejecutó; allowed = modo detección o lectura masiva ya realizada. */
    decision: 'blocked' | 'allowed';
    /** 'provider-log': encontrado en los logs del proveedor (no pasó por DB-Shield). */
    source?: string | null;
    operation: string | null;
    tables: string | null;
    rows: number | null;
}

const MAX_VISIBLE = 4;
const AUTO_DISMISS_MS = 15000;

/**
 * Alertas en tiempo real (DB-Shield 2.0). Pide un ticket de un solo uso con la sesión
 * normal y abre un EventSource: el JWT nunca viaja en la URL. Si la conexión se corta,
 * reintenta con un ticket nuevo y espera cada vez más (5 s → 60 s).
 */
export default function LiveAlerts() {
    const { token } = useAuth();
    const [alerts, setAlerts] = useState<BlockedAlert[]>([]);
    const [connected, setConnected] = useState(false);
    const timers = useRef<Record<string, number>>({});

    const dismiss = (id: string) => {
        window.clearTimeout(timers.current[id]);
        delete timers.current[id];
        setAlerts(current => current.filter(a => a.id !== id));
    };

    useEffect(() => {
        if (!token) return;
        let source: EventSource | null = null;
        let retry: number | undefined;
        let delay = 5000;
        let stopped = false;

        const connect = async () => {
            try {
                const { data } = await api.post<{ ticket: string }>('/alerts/stream-ticket');
                if (stopped) return;
                const base = String(api.defaults.baseURL || '/api/v1').replace(/\/$/, '');
                source = new EventSource(`${base}/alerts/stream?ticket=${encodeURIComponent(data.ticket)}`);
                source.addEventListener('ready', () => { setConnected(true); delay = 5000; });
                source.addEventListener('blocked', (event) => {
                    const alert = JSON.parse((event as MessageEvent).data) as BlockedAlert;
                    setAlerts(current => current.some(a => a.id === alert.id)
                        ? current
                        : [alert, ...current].slice(0, MAX_VISIBLE));
                    timers.current[alert.id] = window.setTimeout(() => dismiss(alert.id), AUTO_DISMISS_MS);
                    window.dispatchEvent(new CustomEvent('dbshield:blocked', { detail: alert }));
                });
                source.onerror = () => {
                    // El ticket ya se usó: EventSource no puede reconectar solo. Se pide uno nuevo.
                    source?.close();
                    setConnected(false);
                    schedule();
                };
            } catch {
                setConnected(false);
                schedule();
            }
        };
        const schedule = () => {
            if (stopped) return;
            window.clearTimeout(retry);
            retry = window.setTimeout(() => void connect(), delay);
            delay = Math.min(delay * 2, 60000);
        };

        void connect();
        return () => {
            stopped = true;
            window.clearTimeout(retry);
            source?.close();
            Object.values(timers.current).forEach(t => window.clearTimeout(t));
            timers.current = {};
        };
    }, [token]);

    return (
        <>
            <style>{`
                .ds-live { position: fixed; right: 16px; bottom: 16px; z-index: 90; display: flex; flex-direction: column; gap: 10px; width: 360px; max-width: calc(100vw - 32px); }
                .ds-live-card { background: #fff; border-left: 5px solid #dc2626; border-radius: 10px; box-shadow: 0 8px 24px rgba(2,0,36,0.25); padding: 12px 14px; font-size: 0.88rem; color: #1f2937; animation: ds-live-in .25s ease; }
                .ds-live-card header { display: flex; align-items: center; gap: 8px; font-weight: bold; color: #b91c1c; margin-bottom: 6px; }
                .ds-live-card header button { margin-left: auto; background: none; border: 0; cursor: pointer; color: #6b7280; padding: 2px; display: flex; }
                .ds-live-card dl { display: grid; grid-template-columns: auto 1fr; gap: 2px 10px; margin: 6px 0 0; }
                .ds-live-card dt { color: #6b7280; }
                .ds-live-card dd { margin: 0; overflow-wrap: anywhere; }
                .ds-live-dot { position: fixed; right: 18px; bottom: 18px; z-index: 89; width: 10px; height: 10px; border-radius: 50%; }
                @keyframes ds-live-in { from { transform: translateY(12px); opacity: 0; } to { transform: none; opacity: 1; } }
            `}</style>
            {alerts.length === 0 && (
                <span className="ds-live-dot" title={connected ? 'Alertas en tiempo real conectadas' : 'Alertas en tiempo real: reconectando'}
                      style={{ background: connected ? '#16a34a' : '#9ca3af' }} />
            )}
            <div className="ds-live" role="status" aria-live="assertive">
                {alerts.map(alert => (
                    <article key={alert.id} className="ds-live-card">
                        <header>
                            <ShieldAlert size={18} /> {alert.source === 'provider-log' ? 'Fuera de DB-Shield (logs del proveedor)' : alert.decision === 'blocked' ? 'Consulta bloqueada' : 'Actividad sospechosa'}
                            <button type="button" aria-label="Cerrar alerta" onClick={() => dismiss(alert.id)}><X size={16} /></button>
                        </header>
                        <div>{alert.ruleDescription}</div>
                        <dl>
                            <dt>Regla</dt><dd>{alert.rule}</dd>
                            <dt>Base</dt><dd>{alert.connectionName ? `${alert.connectionName} (${alert.database})` : alert.database}</dd>
                            {alert.appUser && <><dt>Usuario app</dt><dd>{alert.appUser}</dd></>}
                            <dt>Usuario BD</dt><dd>{alert.databaseUser}</dd>
                            <dt>IP</dt><dd>{alert.clientIp ?? alert.origin}{alert.clientIp ? ' (declarada por la app)' : ''}</dd>
                            {alert.appRoute && <><dt>Ruta</dt><dd>{alert.appRoute}</dd></>}
                            {alert.rows != null && <><dt>Filas</dt><dd>{alert.rows.toLocaleString()}{alert.tables ? ' · ' + alert.tables : ''}</dd></>}
                            {alert.decision !== 'blocked' && <><dt>Acción</dt><dd>{alert.source === 'provider-log' ? 'Se ejecutó sin pasar por DB-Shield: revisa la red del proveedor y las credenciales' : 'Se ejecutó: revisa el acceso'}</dd></>}
                            <dt>Hora</dt><dd>{new Date(alert.timestamp).toLocaleTimeString()}</dd>
                        </dl>
                    </article>
                ))}
            </div>
        </>
    );
}
