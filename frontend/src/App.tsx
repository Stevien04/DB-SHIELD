import { BrowserRouter as Router, Routes, Route, Navigate } from 'react-router-dom';
import { useAuth } from './context/AuthContext';
import Layout from './components/Layout';
import Login from './pages/Login';
import Dashboard from './pages/Dashboard';
import Quarantine from './pages/Quarantine';
import DamMonitor from './pages/DamMonitor';
import Databases from './pages/Databases';
import AdminUsers from './pages/AdminUsers';
import AdminDBs from './pages/AdminDBs';
import Protection from './pages/Protection';
import Perfil from './pages/Perfil';
import Notifications from './pages/Notifications';
import Observability from './pages/Observability';
import PowerBI from './pages/PowerBI';
import Reports from './pages/Reports';

function ProtectedRoute({ children, reqRole }: { children: JSX.Element, reqRole?: string }) {
    const { token, role } = useAuth();
    if (!token) return <Navigate to="/login" />;
    if (reqRole && role !== reqRole && role !== `ROLE_${reqRole}`) return <Navigate to="/" />;
    return children;
}

function DefaultRoute() {
    const { role } = useAuth();
    if (role === 'ADMIN_DBA' || role === 'ROLE_ADMIN_DBA') {
        return <Navigate to="/admin/users" />;
    }
    return <Navigate to="/databases" replace />;
}

function App() {
  return (
    <Router>
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route path="/" element={<ProtectedRoute><Layout /></ProtectedRoute>}>
          <Route index element={<DefaultRoute />} />
          <Route path="databases" element={<Databases />} />
          <Route path="quarantine" element={<Quarantine />} />
          <Route path="dam" element={<DamMonitor />} />
          <Route path="protection" element={<Protection />} />
          <Route path="proxy" element={<Navigate to="/protection" replace />} />
          <Route path="integration" element={<Protection initialTab="api" />} />
          <Route path="perfil" element={<Perfil />} />
          <Route path="sessions" element={<Navigate to="/perfil" replace />} />
          <Route path="reports" element={<Reports />} />
          <Route path="notificaciones" element={<Notifications />} />
          <Route path="jira" element={<Notifications initialTab="jira" />} />
          <Route path="notificaciones/telegram" element={<Notifications initialTab="telegram" />} />
          <Route path="reports/powerbi" element={<PowerBI />} />
          <Route path="powerbi" element={<Navigate to="/reports/powerbi" replace />} />
          <Route path="admin/users" element={<ProtectedRoute reqRole="ADMIN_DBA"><AdminUsers /></ProtectedRoute>} />
          <Route path="admin/dbs" element={<ProtectedRoute reqRole="ADMIN_DBA"><AdminDBs /></ProtectedRoute>} />
          <Route path="admin/connections" element={<ProtectedRoute reqRole="ADMIN_DBA"><Databases /></ProtectedRoute>} />
          <Route path="admin/telegram" element={<Navigate to="/notificaciones/telegram" replace />} />
          <Route path="admin/observability" element={<ProtectedRoute reqRole="ADMIN_DBA"><Observability /></ProtectedRoute>} />
          <Route path="dashboard" element={<ProtectedRoute reqRole="ADMIN_DBA"><Dashboard /></ProtectedRoute>} />
        </Route>
      </Routes>
    </Router>
  );
}
export default App;
