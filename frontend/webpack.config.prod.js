import { merge } from 'webpack-merge';
import CopyPlugin from 'copy-webpack-plugin';
import common from './webpack.common.js';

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
  ],
});
