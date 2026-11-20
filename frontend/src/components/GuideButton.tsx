import { BookOpen } from 'lucide-react';

// Botón flotante de guía de usuario con el mismo diseño y ubicación que "Guía: conectar Jira".
export default function GuideButton({ href, label, title }: { href: string; label: string; title: string }) {
    return <a
        href={href}
        target="_blank"
        rel="noopener noreferrer"
        title={title}
        style={{
            position: 'fixed', right: 24, bottom: 24, zIndex: 50,
            display: 'flex', alignItems: 'center', gap: 9,
            background: '#0052cc', color: '#fff',
            padding: '12px 18px', borderRadius: 999,
            boxShadow: '0 6px 18px rgba(15,23,42,.28)',
            textDecoration: 'none', fontWeight: 700, fontSize: 14
        }}>
        <BookOpen size={18} /> {label}
    </a>;
}
