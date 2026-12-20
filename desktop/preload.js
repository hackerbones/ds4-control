// The only things the page can ask the Windows app for.
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('DS4Desktop', {
  version: () => ipcRenderer.invoke('version'),
  onUpdate: (cb) => ipcRenderer.on('update', (_e, info) => cb(info)),
  installUpdate: () => ipcRenderer.invoke('install-update'),
  checkUpdate: () => ipcRenderer.invoke('check-update'),
  openUrl: (url) => ipcRenderer.invoke('open-url', String(url)),
  onApps: (cb) => ipcRenderer.on('apps', (_e, list) => cb(list)),
  watchApps: (on) => ipcRenderer.send('watch-apps', !!on),
  setCloseToMinimize: (on) => ipcRenderer.send('close-to-min', !!on),
  quit: () => ipcRenderer.invoke('quit'),
  appInfo: () => ipcRenderer.invoke('app-info'),
  setAutoStart: (on) => ipcRenderer.send('autostart', !!on),
  setTray: (text) => ipcRenderer.send('tray', String(text)),
});
