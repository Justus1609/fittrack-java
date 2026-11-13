import { merge } from 'webpack-merge';
import CopyPlugin from 'copy-webpack-plugin';
import common from './webpack.common.js';
import { PrecompressPlugin, ServiceWorkerPlugin } from './build/pwa-plugins.js';

export default merge(common, {
  mode: 'production',
  optimization: {
    runtimeChunk: 'single',
  },
  // Chart.js macht den Großteil des Bundles aus, dazu kommen die Zeichnungen des Avatars;
  // für eine lokal genutzte App unkritisch
  performance: {
    maxAssetSize: 450 * 1024,
    maxEntrypointSize: 450 * 1024,
  },
  plugins: [
    new CopyPlugin({
      patterns: [
        { from: 'public', to: '.' },
        { from: 'css', to: 'css' },
      ],
    }),
    // Nach dem Kopieren: Service Worker mit allen Dateien der App-Hülle (F9), dann .br/.gz (Verbesserung 6)
    new ServiceWorkerPlugin(),
    new PrecompressPlugin(),
  ],
});
