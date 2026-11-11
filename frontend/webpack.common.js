import path from 'node:path';
import HtmlWebpackPlugin from 'html-webpack-plugin';

/**
 * Gemeinsame Webpack-Einstellungen.
 *
 * Unterschied zum Original: Das Ergebnis landet direkt in ../src/main/webapp (statischer Inhalt der WAR),
 * und alle Pfade sind relativ. Die App läuft im Tomcat unter einem Context-Path (/fittrack-java/),
 * nicht als Root – publicPath 'auto' ermittelt den Pfad zur Laufzeit aus der Adresse des Skripts
 * (das gilt auch für nachgeladene Teile und den Web Worker des Apple-Health-Imports).
 */
export default {
  entry: {
    app: './js/app.js',
  },
  output: {
    path: path.resolve(import.meta.dirname, '..', 'src', 'main', 'webapp'),
    // Vor dem Bauen aufräumen, aber die Tomcat-Konfiguration (WEB-INF, META-INF) behalten
    clean: { keep: /^(WEB-INF|META-INF)([\\/]|$)/ },
    filename: 'js/[name].[contenthash:8].js',
    chunkFilename: 'js/[name].[contenthash:8].js',
    publicPath: 'auto',
  },
  plugins: [
    // Erzeugt index.html und bindet das Skript automatisch ein (relativer Pfad)
    new HtmlWebpackPlugin({ template: './index.html', scriptLoading: 'defer', publicPath: '' }),
  ],
};
