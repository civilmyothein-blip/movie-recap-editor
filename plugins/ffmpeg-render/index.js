// JS side is optional: the frontend uses window.Capacitor.Plugins.FfmpegRender
// directly (no bundler in this project). This file exists so npm/Capacitor
// treat the folder as a valid local plugin package.
(function () {
  if (typeof window !== 'undefined' && window.Capacitor && window.Capacitor.registerPlugin) {
    window.FfmpegRender = window.Capacitor.registerPlugin('FfmpegRender');
  }
})();
