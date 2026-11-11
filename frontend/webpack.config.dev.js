import { merge } from 'webpack-merge';
import common from './webpack.common.js';

/**
 * Entwicklung mit Auto-Reload: http://127.0.0.1:8081/fittrack-java/
 * Der Dev-Server liefert das Frontend selbst aus und reicht API-Anfragen an den laufenden Tomcat
 * (Port 8080) weiter. Er schreibt nichts nach src/main/webapp.
 */
export default merge(common, {
  mode: 'development',
  devtool: 'cheap-module-source-map',
  output: { publicPath: '/fittrack-java/' },
  devServer: {
    port: 8081,
    host: '127.0.0.1',
    open: ['/fittrack-java/'],
    hot: false,
    liveReload: true,
    devMiddleware: { publicPath: '/fittrack-java/', writeToDisk: false },
    // Nur diese Ordner ausliefern (nicht das ganze Projekt)
    static: [
      { directory: 'public', publicPath: '/fittrack-java/' },
      { directory: 'css', publicPath: '/fittrack-java/css' },
    ],
    // API-Anfragen an Tomcat weiterreichen (Host-Header bleibt gleich → die CSRF-Prüfung passt)
    proxy: [{ context: ['/fittrack-java/api'], target: 'http://127.0.0.1:8080' }],
  },
});
