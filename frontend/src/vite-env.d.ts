/// <reference types="vite/client" />

interface ImportMetaEnv {
    readonly VITE_API_URL?: string;
    /** URL de Grafana accesible desde el navegador (no la dirección interna de Docker). */
    readonly VITE_GRAFANA_URL?: string;
}

interface ImportMeta {
    readonly env: ImportMetaEnv;
}
