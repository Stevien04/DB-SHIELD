package com.dbshield.sdk.spring;

import com.dbshield.sdk.Engine;
import com.dbshield.sdk.Mode;
import java.util.ArrayList;
import java.util.List;

/** Propiedades {@code dbshield.sdk.*}. */
public class DbShieldProperties {
    /** Envuelve los DataSource de la aplicación. */
    private boolean enabled = true;
    /** BLOCK (por defecto), DETECT u OFF. */
    private Mode mode = Mode.BLOCK;
    /** Motor fijo; vacío = se detecta con la primera conexión. */
    private Engine engine;
    /** Añade el comentario con usuario, IP y ruta. */
    private boolean addContext = true;
    /** Falla al arrancar si la librería nativa no carga. */
    private boolean requireNative;
    /** Nombres de beans DataSource que no se envuelven. */
    private List<String> excludeBeans = new ArrayList<>();
    private final Filter filter = new Filter();

    public static class Filter {
        /** Registra el filtro que toma usuario, IP y ruta de cada petición. */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    public Engine getEngine() {
        return engine;
    }

    public void setEngine(Engine engine) {
        this.engine = engine;
    }

    public boolean isAddContext() {
        return addContext;
    }

    public void setAddContext(boolean addContext) {
        this.addContext = addContext;
    }

    public boolean isRequireNative() {
        return requireNative;
    }

    public void setRequireNative(boolean requireNative) {
        this.requireNative = requireNative;
    }

    public List<String> getExcludeBeans() {
        return excludeBeans;
    }

    public void setExcludeBeans(List<String> excludeBeans) {
        this.excludeBeans = excludeBeans;
    }

    public Filter getFilter() {
        return filter;
    }
}
