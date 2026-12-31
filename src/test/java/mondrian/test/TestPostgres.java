/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.test;

import mondrian.olap.Util;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * PostgreSQL server for tests. The first test that needs it starts it, on a
 * free port, and it stops with the JVM.
 */
public final class TestPostgres {
    /** The only user of the server, who needs no password. */
    public static final String USER = "postgres";

    private static EmbeddedPostgres server;
    private static int databaseCount;

    private TestPostgres() {
    }

    /** Creates an empty database, and returns its JDBC URL. */
    public static synchronized String createDatabase() throws SQLException {
        if (server == null) {
            server = start();
        }
        final String name = "test" + ++databaseCount;
        try (Connection connection =
                server.getPostgresDatabase().getConnection();
            Statement statement = connection.createStatement())
        {
            statement.execute("create database " + name);
        }
        return "jdbc:postgresql://localhost:" + server.getPort() + "/" + name;
    }

    private static EmbeddedPostgres start() {
        try {
            return EmbeddedPostgres.builder()
                // Not the language of the computer.
                .setLocaleConfig("locale", "C")
                // The library cleans this directory if a JVM was killed.
                .setDataDirectory(
                    Paths.get(
                        System.getProperty("java.io.tmpdir"), "embedded-pg",
                        UUID.randomUUID().toString()))
                .start();
        } catch (IOException e) {
            throw Util.newError(e, "PostgreSQL does not start");
        }
    }

    /** Creates a Mondrian connection to a database of the server. */
    public static mondrian.olap.Connection connect(
        String url, String catalog)
    {
        final Util.PropertyList properties = new Util.PropertyList();
        properties.put("Provider", "mondrian");
        properties.put("Jdbc", url);
        properties.put("JdbcUser", USER);
        properties.put("JdbcPassword", "");
        properties.put("CatalogContent", catalog);
        return mondrian.olap.DriverManager.getConnection(properties, null);
    }
}

// End TestPostgres.java
