package com.dbshield.sdk;

import java.util.Locale;

/** Motores que entiende el núcleo. El número es el que espera la librería nativa. */
public enum Engine {
    POSTGRESQL(0),
    MYSQL(1),
    MARIADB(2),
    SQLITE(3);

    final int nativeId;

    Engine(int nativeId) {
        this.nativeId = nativeId;
    }

    /**
     * Motor a partir de {@code DatabaseMetaData.getDatabaseProductName()} (y la versión,
     * porque el conector de MySQL también informa "MySQL" para MariaDB). {@code null} si
     * el motor no está soportado: en ese caso el SDK solo añade el contexto.
     */
    public static Engine fromProduct(String productName, String productVersion) {
        String name = productName == null ? "" : productName.toLowerCase(Locale.ROOT);
        String version = productVersion == null ? "" : productVersion.toLowerCase(Locale.ROOT);
        if (name.contains("postgres")) return POSTGRESQL;
        if (name.contains("mariadb") || (name.contains("mysql") && version.contains("mariadb"))) return MARIADB;
        if (name.contains("mysql")) return MYSQL;
        if (name.contains("sqlite")) return SQLITE;
        return null;
    }
}
