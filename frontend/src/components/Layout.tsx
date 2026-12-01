import { useEffect, useState } from 'react';
import { Outlet, Link, useNavigate, useLocation } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import LiveAlerts from './LiveAlerts';
import { ShieldCheck, LogOut, Database, AlertOctagon, Activity, FileText, PieChart, UserCircle, Gauge, BarChart3, Bell, Menu, X } from 'lucide-react';

export default function Layout() {
    const { role, logout } = useAuth();
    const navigate = useNavigate();
    const location = useLocation();

    const [logoutError, setLogoutError] = useState('');
    const [closing, setClosing] = useState(false);
    // Menú lateral desplegable en pantallas pequeñas (celular): se cierra al cambiar de página.
    const [menuOpen, setMenuOpen] = useState(false);
    useEffect(() => { setMenuOpen(false); }, [location.pathname]);
    const handleLogout = async () => {
        setClosing(true); setLogoutError('');
        if (await logout()) navigate('/login');
        else setLogoutError('No se pudo cerrar la sesión en el servidor. Revisa la conexión y reintenta.');
        setClosing(false);
    };

    let menuItems = [];
    if (role === 'ADMIN_DBA' || role === 'ROLE_ADMIN_DBA') {
        menuItems = [
            { path: '/admin/users', label: 'Usuarios', icon: <FileText size={22} /> },
            { path: '/admin/dbs', label: 'Base de Datos', icon: <Database size={22} /> },
            { path: '/dashboard', label: 'Dashboard', icon: <PieChart size={22} /> },
            { path: '/protection', label: 'Protección', icon: <ShieldCheck size={22} /> },
            { path: '/notificaciones', label: 'Notificaciones', icon: <Bell size={22} /> },
            { path: '/reports', label: 'Reportes', icon: <BarChart3 size={22} /> },
            { path: '/admin/observability', label: 'Observabilidad', icon: <Gauge size={22} /> }
        ];
    } else {
        menuItems = [
            { path: '/databases', label: 'Bases de Datos', icon: <Database size={22} /> },
            { path: '/quarantine', label: 'Cuarentena', icon: <AlertOctagon size={22} /> },
            { path: '/dam', label: 'DAM Monitor', icon: <Activity size={22} /> },
            { path: '/protection', label: 'Protección', icon: <ShieldCheck size={22} /> },
            { path: '/notificaciones', label: 'Notificaciones', icon: <Bell size={22} /> },
            { path: '/reports', label: 'Reportes', icon: <BarChart3 size={22} /> },
        ];
    }
    menuItems.push({ path: '/perfil', label: 'Perfil', icon: <UserCircle size={22} /> });

    return (
        <div className="ds-shell" style={{ display: 'flex', height: '100vh', width: '100vw', fontFamily: 'sans-serif' }}>
            <style>
                {`
                body, html {
                    margin: 0 !important;
                    padding: 0 !important;
                    width: 100%;
                    height: 100%;
                }
                * {
                    box-sizing: border-box;
                }
                .ds-topbar, .ds-backdrop, .ds-close { display: none; }
                .ds-main img, .ds-main iframe, .ds-main video { max-width: 100%; }
                .ds-main pre { overflow-x: auto; }

                /* ===== Celular y tablet pequeña ===== */
                @media (max-width: 768px) {
                    .ds-shell { flex-direction: column; width: 100% !important; height: 100dvh !important; }
                    .ds-topbar {
                        display: flex; align-items: center; gap: 12px; padding: 10px 14px; flex-shrink: 0;
                        background: linear-gradient(90deg, #020024 0%, #090979 100%); color: white;
                        box-shadow: 0 2px 8px rgba(0,0,0,0.3); z-index: 20;
                    }
                    .ds-topbar button { background: none; border: 0; color: white; padding: 6px; display: flex; cursor: pointer; }
                    .ds-aside {
                        position: fixed !important; top: 0; left: 0; bottom: 0; width: 270px !important; max-width: 85vw;
                        transform: translateX(-100%); transition: transform .25s ease; z-index: 70 !important; overflow-y: auto;
                        box-shadow: none !important;
                    }
                    .ds-aside.open { transform: translateX(0); box-shadow: 4px 0 18px rgba(0,0,0,0.45) !important; }
                    .ds-aside .ds-brand { padding: 1.2rem 1rem !important; }
                    .ds-aside nav a { padding: 0.9rem 1.25rem !important; }
                    .ds-close { display: flex; position: absolute; top: 10px; right: 10px; background: none; border: 0; color: white; cursor: pointer; padding: 6px; }
                    .ds-backdrop { display: block; position: fixed; inset: 0; background: rgba(2,0,36,0.55); z-index: 60; }
                    .ds-main { width: 100%; min-height: 0; }

                    /* Contenido: menos relleno y nada más ancho que la pantalla */
                    .ds-main > div[style*="padding"], .ds-body { padding: 16px !important; }
                    .ds-header { padding: 22px 16px !important; }
                    .ds-header h1 { font-size: 1.5rem !important; }
                    .ds-header p { font-size: 0.95rem !important; }
                    .ds-card { padding: 1.1rem !important; }
                    .ds-main h1 { font-size: 1.5rem; overflow-wrap: anywhere; }
                    .ds-main table { display: block; max-width: 100%; overflow-x: auto; -webkit-overflow-scrolling: touch; }
                    .ds-main input, .ds-main select, .ds-main textarea { max-width: 100%; }
                    .ds-main [style*="min-width: 240px"], .ds-main [style*="min-width: 220px"] { min-width: 0 !important; }
                    .ds-main [style*="width: 400px"], .ds-main [style*="width: 420px"], .ds-main [style*="width: 440px"] {
                        width: calc(100vw - 32px) !important; max-width: 440px; padding: 1.25rem !important;
                    }
                }
                `}
            </style>
            <header className="ds-topbar">
                <button type="button" aria-label="Abrir menú" aria-expanded={menuOpen} onClick={() => setMenuOpen(true)}><Menu size={26} /></button>
                <ShieldCheck size={24} color="#00d4ff" />
                <strong style={{ letterSpacing: '2px' }}>DB-SHIELD</strong>
            </header>
            {menuOpen && <div className="ds-backdrop" onClick={() => setMenuOpen(false)} aria-hidden="true" />}
            <aside className={`ds-aside${menuOpen ? ' open' : ''}`} style={{
                width: '260px', 
                /* Mismos colores profundos del Login */
                background: 'linear-gradient(180deg, #020024 0%, #090979 100%)', 
                color: 'white', 
                display: 'flex',
                flexDirection: 'column',
                boxShadow: '2px 0 10px rgba(0,0,0,0.3)',
                zIndex: 10
            }}>
                <button type="button" className="ds-close" aria-label="Cerrar menú" onClick={() => setMenuOpen(false)}><X size={22} /></button>
                <div className="ds-brand" style={{ padding: '2.5rem 1rem', textAlign: 'center', borderBottom: '1px solid rgba(255,255,255,0.1)' }}>
                    <div style={{ display: 'flex', justifyContent: 'center', marginBottom: '15px' }}>
                        <div style={{ border: '2px solid rgba(255,255,255,0.8)', borderRadius: '12px', padding: '15px', display: 'inline-block' }}>
                            <ShieldCheck size={40} color="#00d4ff" />
                        </div>
                    </div>
                    <h2 style={{ margin: '5px 0', fontSize: '1.2rem', letterSpacing: '2px', fontWeight: 'bold' }}>DB-SHIELD</h2>
                    <p style={{ margin: '5px 0 0 0', fontSize: '0.85rem', color: '#00d4ff', fontWeight: 'bold' }}>Protección por conexión</p>
                </div>
                
                {logoutError && <p role="alert" style={{ padding: 12, color: "#fecaca", fontSize: 12 }}>{logoutError}</p>}
                <nav style={{ display: 'flex', flexDirection: 'column', flex: 1, marginTop: '1rem' }}>
                    {menuItems.map(item => {
                        const isActive = location.pathname === item.path || (item.path === '/admin/dbs' && location.pathname === '/admin/connections') || (item.path === '/reports' && location.pathname.startsWith('/reports/')) || (item.path === '/proxy' && location.pathname === '/integration') || (item.path === '/notificaciones' && (location.pathname.startsWith('/notificaciones/') || location.pathname === '/jira'));
                        return (
                            <Link key={item.path} to={item.path} style={{ 
                                color: isActive ? 'white' : 'rgba(255,255,255,0.7)', 
                                textDecoration: 'none', 
                                padding: '1.2rem 1.5rem',
                                display: 'flex',
                                alignItems: 'center',
                                gap: '15px',
                                backgroundColor: isActive ? 'rgba(255, 255, 255, 0.1)' : 'transparent',
                                borderLeft: isActive ? '4px solid #00d4ff' : '4px solid transparent',
                                transition: 'all 0.2s',
                                fontSize: '1rem'
                            }}>
                                {item.icon}
                                <span style={{ fontWeight: isActive ? 'bold' : 'normal' }}>{item.label}</span>
                            </Link>
                        );
                    })}
                </nav>
                
                <div style={{ padding: '1rem', borderTop: '1px solid rgba(255,255,255,0.1)' }}>
                    <button disabled={closing} onClick={() => void handleLogout()} style={{ display: 'flex', gap: '10px', alignItems: 'center', background: 'none', color: 'rgba(255,255,255,0.7)', border: 'none', cursor: 'pointer', width: '100%', padding: '10px', fontSize: '1rem' }} onMouseOver={(e) => e.currentTarget.style.color='white'} onMouseOut={(e) => e.currentTarget.style.color='rgba(255,255,255,0.7)'}>
                        <LogOut size={22} /> {closing ? 'Cerrando…' : 'Salir'}
                    </button>
                </div>
            </aside>
            
            <main className="ds-main" style={{ flex: 1, backgroundColor: 'white', overflowY: 'auto', display: 'flex', flexDirection: 'column' }}>
                <Outlet />
            </main>
            <LiveAlerts />
        </div>
    );
}
