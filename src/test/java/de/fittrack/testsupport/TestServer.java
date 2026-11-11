package de.fittrack.testsupport;

import org.apache.catalina.Context;
import org.apache.catalina.WebResourceRoot;
import org.apache.catalina.loader.WebappLoader;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.webresources.DirResourceSet;
import org.apache.catalina.webresources.StandardRoot;
import org.apache.tomcat.util.scan.StandardJarScanner;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.security.SecureRandom;

/**
 * Startet die Anwendung in einem eingebetteten Tomcat 9 – mit derselben web.xml, denselben
 * Annotationen und derselben Filter-Reihenfolge wie im echten Tomcat.
 *
 * Jede Testklasse läuft in einer eigenen JVM (siehe pom.xml) und bekommt ein eigenes,
 * temporäres FitTrack-Verzeichnis mit eigenem Master-Key und eigener Datenbank.
 * Umgebungsvariablen (z. B. ein echter ANTHROPIC_API_KEY) werden ignoriert.
 */
public final class TestServer {

    public static final String CONTEXT = "/fittrack-java";
    private static Tomcat tomcat;
    private static String baseUrl;
    private static Path home;

    private TestServer() {
    }

    /** Legt das Test-Verzeichnis an, ohne einen Server zu starten (für Tests ohne HTTP). */
    public static synchronized Path prepareHome(Map<String, String> settings) {
        if (home != null) return home;
        try {
            home = Files.createTempDirectory("fittrack-test");
            Map<String, String> all = new LinkedHashMap<>();
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            all.put("MASTER_KEY", Base64.getEncoder().encodeToString(key));
            all.put("MOCK_AI_DELAY_MS", "0");
            all.putAll(settings);
            StringBuilder sb = new StringBuilder();
            all.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
            Files.writeString(home.resolve("fittrack.properties"), sb.toString(), StandardCharsets.UTF_8);
            System.setProperty("fittrack.home", home.toString());
            System.setProperty("fittrack.ignoreEnv", "true");
            return home;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Startet den Server (einmal pro JVM) und liefert die Basis-URL der API, z. B. http://127.0.0.1:12345/fittrack-java/api */
    public static synchronized String start() {
        return start(Map.of());
    }

    public static synchronized String start(Map<String, String> settings) {
        if (baseUrl != null) return baseUrl;
        prepareHome(settings);
        try {
            tomcat = new Tomcat();
            tomcat.setBaseDir(Files.createTempDirectory("fittrack-tomcat").toString());
            tomcat.setPort(0);
            tomcat.getConnector();
            // Ohne JSP-Unterstützung (wird nicht gebraucht); statische Dateien liefert das DefaultServlet
            tomcat.setAddDefaultWebXmlToWebapp(false);
            Context ctx = tomcat.addWebapp(CONTEXT, new File("src/main/webapp").getAbsolutePath());
            Tomcat.addServlet(ctx, "default", new DefaultServlet());
            ctx.addServletMappingDecoded("/", "default");
            WebResourceRoot resources = new StandardRoot(ctx);
            resources.addPreResources(new DirResourceSet(resources, "/WEB-INF/classes",
                    new File("target/classes").getAbsolutePath(), "/"));
            ctx.setResources(resources);
            // Klassen aus dem Test-Klassenpfad verwenden, damit Tests und Anwendung denselben Zustand teilen
            ctx.setParentClassLoader(TestServer.class.getClassLoader());
            WebappLoader loader = new WebappLoader();
            loader.setDelegate(true);
            ctx.setLoader(loader);
            StandardJarScanner scanner = (StandardJarScanner) ctx.getJarScanner();
            scanner.setScanClassPath(false);
            scanner.setScanManifest(false);
            tomcat.start();
            int port = tomcat.getConnector().getLocalPort();
            baseUrl = "http://127.0.0.1:" + port + CONTEXT + "/api";
            return baseUrl;
        } catch (Exception e) {
            throw new IllegalStateException("Test-Tomcat konnte nicht gestartet werden", e);
        }
    }

    public static Path home() {
        return home;
    }
}
