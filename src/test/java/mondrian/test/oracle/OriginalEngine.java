/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import org.olap4j.OlapConnection;
import org.olap4j.OlapException;

import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.*;
import java.util.*;

/**
 * The engine as it was before undefined cells were told apart, version
 * 4.8.1.34, next to the one under test.
 *
 * <p>Its classes have the same names, therefore they come from a jar that is
 * not on the class path, through a class loader of their own. Everything else,
 * such as olap4j and the JDBC driver, is shared: this is how a test talks to
 * it. Maven copies the jar, see {@code pom.xml}.
 */
final class OriginalEngine {
    private static final File JAR =
        new File("target/original-engine/mondrian.jar");

    private final Driver driver;
    private final ClassLoader classLoader;

    OriginalEngine() throws Exception {
        if (!JAR.isFile()) {
            throw new FileNotFoundException(JAR.getAbsolutePath());
        }
        classLoader =
            new OwnClassesFirst(
                new URL[] {
                    JAR.toURI().toURL(),
                    // The XMLA server has classes in the same packages. The
                    // schema parser creates objects by the name of their class.
                    jarOf(mondrian.xmla.XmlaHandler.class),
                    jarOf(org.eigenbase.xom.Parser.class),
                    jarOf(org.eigenbase.resgen.ShadowResourceBundle.class),
                    jarOf(org.eigenbase.util.property.Property.class)
                },
                getClass().getClassLoader());
        driver = inside(
            new Action<Driver>() {
                public Driver run() throws Exception {
                    // It writes SQL that is not valid for a count of rows, and
                    // for a dimension that has no facts.
                    final Properties properties = (Properties) classLoader
                        .loadClass("mondrian.olap.MondrianProperties")
                        .getMethod("instance").invoke(null);
                    properties.setProperty(
                        "mondrian.native.filter.enable", "false");
                    properties.setProperty(
                        "mondrian.native.topcount.enable", "false");
                    properties.setProperty(
                        "mondrian.native.crossjoin.enable", "false");
                    // Its cache does not support several threads, and it takes
                    // a maximum of zero that it rolls up for empty.
                    properties.setProperty(
                        "mondrian.rolap.star.disableCaching", "true");
                    return (Driver) classLoader
                        .loadClass("mondrian.olap4j.MondrianOlap4jDriver")
                        .getConstructor().newInstance();
                }
            });
    }

    private static URL jarOf(Class<?> c) {
        return c.getProtectionDomain().getCodeSource().getLocation();
    }

    /** Runs a query. */
    Answer ask(final Properties connectProperties, final String mdx)
        throws Exception
    {
        return inside(
            new Action<Answer>() {
                public Answer run() throws Exception {
                    final Connection connection =
                        driver.connect("jdbc:mondrian:", connectProperties);
                    try {
                        return OriginalEngine.ask(connection, mdx);
                    } finally {
                        connection.close();
                    }
                }
            });
    }

    static Answer ask(Connection connection, String mdx) throws SQLException {
        try {
            return Answer.of(
                connection.unwrap(OlapConnection.class).createStatement()
                    .executeOlapQuery(mdx));
        } catch (OlapException e) {
            return Answer.failure(e);
        }
    }

    private interface Action<T> {
        T run() throws Exception;
    }

    /** The engine finds its dialects through the loader of the thread. */
    private <T> T inside(Action<T> action) throws Exception {
        final Thread thread = Thread.currentThread();
        final ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            return action.run();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** Looks for the classes and files of the engine in its jars only. */
    private static final class OwnClassesFirst extends URLClassLoader {
        OwnClassesFirst(URL[] jars, ClassLoader parent) {
            super(jars, parent);
        }

        private static boolean isOwn(String resource) {
            return resource.startsWith("mondrian/")
                || resource.startsWith("org/eigenbase/")
                || resource.startsWith("META-INF/services/mondrian.");
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException
        {
            if (!isOwn(name.replace('.', '/'))) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    c = findClass(name);
                }
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }

        @Override
        public URL getResource(String name) {
            return isOwn(name) ? findResource(name) : super.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            return isOwn(name) ? findResources(name) : super.getResources(name);
        }
    }
}

// End OriginalEngine.java
