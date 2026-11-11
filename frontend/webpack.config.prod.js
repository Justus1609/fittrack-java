import { merge } from 'webpack-merge';
import CopyPlugin from 'copy-webpack-plugin';
import common from './webpack.common.js';
import { PrecompressPlugin, ServiceWorkerPlugin } from './build/pwa-plugins.js';

export default merge(common, {
  mode: 'production',
  optimization: {
    runtimeChunk: 'single',
  },
  // Chart.js macht den Großteil des Bundles aus; für eine lokal genutzte App unkritisch
  performance: {
    maxAssetSize: 400 * 1024,
    maxEntrypointSize: 400 * 1024,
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
