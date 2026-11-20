import type { CSSProperties, ReactNode } from 'react';
import { X } from 'lucide-react';

/** Componentes visuales compartidos (estilo original de DB-Shield: encabezado degradado, tarjetas, gráficos circulares). */

export const colors = {
    blue: '#3b82f6', green: '#10b981', red: '#ef4444', amber: '#f59e0b', violet: '#8b5cf6', slate: '#64748b', sky: '#0ea5e9'
};

export const cardStyle: CSSProperties = { background: 'white', borderRadius: '12px', padding: '2rem', boxShadow: '0 4px 6px rgba(0,0,0,0.05)' };

export function Page({ children }: { children: ReactNode }) {
    return <div style={{ display: 'flex', flexDirection: 'column', minHeight: '100%', fontFamily: 'sans-serif', backgroundColor: '#f8fafc' }}>{children}</div>;
}

export function PageHeader({ icon, title, subtitle, actions }: { icon: ReactNode; title: string; subtitle: string; actions?: ReactNode }) {
    return <div className="ds-header" style={{ background: 'linear-gradient(90deg, #090979 0%, #00d4ff 100%)', padding: '3rem', color: 'white', boxShadow: '0 4px 10px rgba(0,0,0,0.1)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '20px', flexWrap: 'wrap' }}>
        <div>
            <h1 style={{ margin: '0 0 10px 0', fontSize: '2.2rem', fontWeight: 400, display: 'flex', alignItems: 'center', gap: '15px' }}>{icon} {title}</h1>
            <p style={{ margin: 0, fontSize: '1.1rem', opacity: 0.9 }}>{subtitle}</p>
        </div>
        {actions && <div style={{ display: 'flex', gap: '10px', flexWrap: 'wrap' }}>{actions}</div>}
    </div>;
}

export function Body({ children }: { children: ReactNode }) {
    return <div className="ds-body" style={{ padding: '3rem', flex: 1, display: 'flex', flexDirection: 'column', gap: '2rem' }}>{children}</div>;
}

export function HeaderButton({ children, onClick, disabled }: { children: ReactNode; onClick: () => void; disabled?: boolean }) {
    return <button disabled={disabled} onClick={onClick} style={{ background: 'rgba(255,255,255,0.15)', color: 'white', border: '1px solid rgba(255,255,255,0.4)', padding: '10px 18px', borderRadius: '10px', cursor: disabled ? 'wait' : 'pointer', fontWeight: 'bold', display: 'flex', alignItems: 'center', gap: '8px', fontSize: '0.95rem' }}>{children}</button>;
}

export function StatGrid({ children }: { children: ReactNode }) {
    return <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: '1.5rem' }}>{children}</div>;
}

export function StatCard({ icon, label, value, color, hint }: { icon: ReactNode; label: string; value: ReactNode; color: string; hint?: string }) {
    return <div style={{ background: 'white', padding: '1.5rem', borderRadius: '12px', boxShadow: '0 4px 6px rgba(0,0,0,0.05)', display: 'flex', alignItems: 'center', gap: '18px', borderLeft: `5px solid ${color}` }}>
        <div style={{ background: color + '1a', padding: '14px', borderRadius: '50%', color, display: 'flex' }}>{icon}</div>
        <div>
            <p style={{ margin: 0, color: '#64748b', fontSize: '0.9rem', fontWeight: 'bold' }}>{label}</p>
            <p style={{ margin: '4px 0 0', fontSize: '1.9rem', fontWeight: 'bold', color: '#0f172a' }}>{value}</p>
            {hint && <p style={{ margin: '2px 0 0', color: '#94a3b8', fontSize: '0.78rem' }}>{hint}</p>}
        </div>
    </div>;
}

export function Card({ title, icon, right, children, subtitle }: { title?: string; icon?: ReactNode; right?: ReactNode; subtitle?: string; children: ReactNode }) {
    return <section className="ds-card" style={cardStyle}>
        {(title || right) && <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '16px', flexWrap: 'wrap', marginBottom: subtitle ? '0.5rem' : '1.5rem' }}>
            {title && <h2 style={{ margin: 0, color: '#0f172a', display: 'flex', alignItems: 'center', gap: '10px', fontSize: '1.35rem' }}>{icon}{title}</h2>}
            {right}
        </div>}
        {subtitle && <p style={{ margin: '0 0 1.5rem', color: '#64748b', fontSize: '0.9rem' }}>{subtitle}</p>}
        {children}
    </section>;
}

export function SearchBox({ value, onChange, placeholder }: { value: string; onChange: (v: string) => void; placeholder: string }) {
    return <input type="search" aria-label={placeholder} placeholder={placeholder} value={value} onChange={e => onChange(e.target.value)}
        style={{ width: '260px', maxWidth: '100%', padding: '11px 18px', borderRadius: '50px', border: '1px solid #e2e8f0', outline: 'none', fontSize: '0.95rem' }}/>;
}

export function Badge({ children, color, solid }: { children: ReactNode; color: string; solid?: boolean }) {
    return <span style={{ background: solid ? color : color + '1f', color: solid ? 'white' : color, padding: '4px 10px', borderRadius: '12px', fontSize: '0.8rem', fontWeight: 'bold', whiteSpace: 'nowrap' }}>{children}</span>;
}

export function ActionButton({ children, onClick, tone = 'neutral', disabled }: { children: ReactNode; onClick: () => void; tone?: 'neutral' | 'blue' | 'red' | 'green'; disabled?: boolean }) {
    const tones = {
        neutral: { bg: '#f8fafc', fg: '#64748b', border: '#e2e8f0' }, blue: { bg: '#eff6ff', fg: '#3b82f6', border: '#bfdbfe' },
        red: { bg: '#fff1f2', fg: '#ef4444', border: '#fecaca' }, green: { bg: '#ecfdf5', fg: '#10b981', border: '#a7f3d0' }
    }[tone];
    return <button disabled={disabled} onClick={onClick} style={{ background: tones.bg, color: tones.fg, border: `1px solid ${tones.border}`, padding: '6px 12px', borderRadius: '6px', cursor: disabled ? 'not-allowed' : 'pointer', display: 'inline-flex', alignItems: 'center', gap: '5px', fontWeight: 'bold', fontSize: '0.85rem', opacity: disabled ? 0.6 : 1 }}>{children}</button>;
}

export function PrimaryButton({ children, onClick, tone = 'blue', disabled, type = 'button' }: { children: ReactNode; onClick?: () => void; tone?: 'blue' | 'red' | 'neutral'; disabled?: boolean; type?: 'button' | 'submit' }) {
    const bg = tone === 'red' ? '#ef4444' : tone === 'neutral' ? '#f1f5f9' : '#3b82f6';
    return <button type={type} disabled={disabled} onClick={onClick} style={{ background: bg, color: tone === 'neutral' ? '#475569' : 'white', border: tone === 'neutral' ? '1px solid #cbd5e1' : 'none', padding: '10px 20px', borderRadius: '8px', cursor: disabled ? 'wait' : 'pointer', fontWeight: 'bold' }}>{children}</button>;
}

export const th: CSSProperties = { padding: '1rem', borderBottom: '2px solid #e2e8f0', textAlign: 'left' };
export const td: CSSProperties = { padding: '1.1rem 1rem', borderBottom: '1px solid #e2e8f0', verticalAlign: 'middle' };

export function Table({ head, children, empty, columns }: { head: ReactNode; children: ReactNode; empty?: string | false; columns: number }) {
    return <div style={{ overflowX: 'auto' }}><table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead style={{ background: '#f8fafc', color: '#475569', fontSize: '0.9rem' }}><tr>{head}</tr></thead>
        <tbody>{children}{empty && <tr><td colSpan={columns} style={{ padding: '2.5rem', textAlign: 'center', color: '#64748b' }}>{empty}</td></tr>}</tbody>
    </table></div>;
}

export function Modal({ title, icon, onClose, children, width = 800, actions }: { title: string; icon?: ReactNode; onClose: () => void; children: ReactNode; width?: number; actions?: ReactNode }) {
    return <div role="dialog" aria-modal="true" aria-label={title} style={{ position: 'fixed', inset: 0, backgroundColor: 'rgba(15,23,42,0.65)', backdropFilter: 'blur(4px)', display: 'flex', justifyContent: 'center', alignItems: 'center', zIndex: 1000, padding: '1rem' }}>
        <div style={{ backgroundColor: 'white', borderRadius: '16px', width: '100%', maxWidth: width, boxShadow: '0 20px 25px -5px rgba(0,0,0,0.1)', overflow: 'hidden', display: 'flex', flexDirection: 'column', maxHeight: '90vh' }}>
            <div style={{ padding: '1.25rem 2rem', borderBottom: '1px solid #e2e8f0', display: 'flex', justifyContent: 'space-between', alignItems: 'center', background: '#f8fafc', gap: '10px' }}>
                <h2 style={{ margin: 0, color: '#0f172a', display: 'flex', alignItems: 'center', gap: '10px', fontSize: '1.3rem' }}>{icon}{title}</h2>
                <div style={{ display: 'flex', gap: '10px', alignItems: 'center' }}>{actions}
                    <button aria-label="Cerrar" onClick={onClose} style={{ background: 'none', border: 'none', cursor: 'pointer', color: '#64748b', display: 'flex' }}><X size={24}/></button></div>
            </div>
            <div style={{ padding: '2rem', overflowY: 'auto' }}>{children}</div>
        </div>
    </div>;
}

export function Alert({ children, tone = 'error' }: { children: ReactNode; tone?: 'error' | 'success' | 'info' }) {
    const t = { error: ['#fee2e2', '#991b1b'], success: ['#dcfce7', '#166534'], info: ['#eff6ff', '#1e40af'] }[tone];
    return <p role={tone === 'error' ? 'alert' : 'status'} style={{ margin: 0, padding: '12px 16px', background: t[0], color: t[1], borderRadius: '10px' }}>{children}</p>;
}

/** Gráfico circular (anillo). `percent` null muestra "—" cuando todavía no hay datos. */
export function Donut({ percent, color, label, detail }: { percent: number | null; color: string; label: string; detail?: string }) {
    const p = percent == null || !Number.isFinite(percent) ? 0 : Math.max(0, Math.min(100, percent));
    return <div style={{ background: 'white', padding: '25px', borderRadius: '12px', boxShadow: '0 4px 6px -1px rgba(0,0,0,0.1)', display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center' }}>
        <div role="img" aria-label={`${label}: ${percent == null ? 'sin datos' : p.toFixed(1) + '%'}`} style={{ width: '120px', height: '120px', borderRadius: '50%', background: `conic-gradient(${color} ${p}%, #e2e8f0 ${p}% 100%)`, display: 'flex', alignItems: 'center', justifyContent: 'center', marginBottom: '15px' }}>
            <div style={{ width: '100px', height: '100px', background: 'white', borderRadius: '50%', display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: '1.5rem', fontWeight: 'bold', color: '#1e293b' }}>
                {percent == null ? '—' : (p >= 10 || p === 0 ? Math.round(p) : p.toFixed(1)) + '%'}
            </div>
        </div>
        <h3 style={{ margin: 0, fontSize: '1.05rem', color: '#475569', textAlign: 'center' }}>{label}</h3>
        {detail && <p style={{ margin: '6px 0 0', fontSize: '0.8rem', color: '#94a3b8', textAlign: 'center' }}>{detail}</p>}
    </div>;
}

/** Barra de progreso del panel oscuro de rendimiento. */
export function Meter({ icon, label, value, percent, color }: { icon: ReactNode; label: string; value: string; percent: number | null; color: string }) {
    return <div style={{ flex: '1 1 220px', background: 'rgba(255,255,255,0.05)', border: '1px solid rgba(255,255,255,0.1)', padding: '1.5rem', borderRadius: '12px' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: '10px', color: '#cbd5e1', gap: '10px' }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: '8px' }}>{icon} {label}</span>
            <span style={{ fontWeight: 'bold', color }}>{value}</span>
        </div>
        <div style={{ height: '8px', background: 'rgba(0,0,0,0.5)', borderRadius: '4px', overflow: 'hidden' }}>
            <div style={{ width: `${percent == null ? 0 : Math.max(0, Math.min(100, percent))}%`, height: '100%', background: color, transition: 'width 0.5s ease-out' }}/>
        </div>
    </div>;
}

export const parseDate = (s: string) => new Date(s.endsWith('Z') || /[+-]\d\d:\d\d$/.test(s) ? s : s + 'Z');
export const formatDate = (s: string) => parseDate(s).toLocaleString('es-PE');
