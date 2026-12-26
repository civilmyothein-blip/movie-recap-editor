import type { CapacitorConfig } from '@capacitor/cli';

const config: CapacitorConfig = {
  appId: 'com.movierecap.editor',
  appName: 'Movie Recap Editor',
  webDir: 'frontend',
  bundledWebRuntime: false,
  android: {
    allowMixedContent: false
  }
};

export default config;
