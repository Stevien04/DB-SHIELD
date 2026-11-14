import axios from 'axios';

const api = axios.create({
    baseURL: (import.meta as any).env.VITE_API_URL || (window.location.port === '5173' ? 'http://localhost:8080/api/v1' : '/api/v1')
});

api.interceptors.request.use(config => {
    const token = localStorage.getItem('token');
    if (token) {
        config.headers.Authorization = `Bearer ${token}`;
    }
    return config;
});

api.interceptors.response.use(response => response, error => {
    const path = String(error.config?.url || '');
    if (error.response?.status === 401 && localStorage.getItem('token') &&
        !['/auth/login', '/auth/google', '/auth/register'].some(p => path.startsWith(p))) {
        window.dispatchEvent(new Event('dbshield:session-expired'));
    }
    return Promise.reject(error);
});
export default api;
