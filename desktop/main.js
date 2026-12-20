// DS4 Control Center for Windows: the same interface in its own window,
// with the PS4 controller picked automatically (no browser pop-up),
// game detection for per-game profiles, computer sound for music mode,
// and self-updating from GitHub Releases.
const { app, BrowserWindow, Menu, Tray, nativeImage, session, shell, ipcMain, desktopCapturer, net } = require('electron');
const path = require('path');
const fs = require('fs');
const os = require('os');
const crypto = require('crypto');
const { execFile, spawn } = require('child_process');

const SONY = 0x054c;
const PRODUCTS = [0x05c4, 0x09cc, 0x0ba0, 0x0ce6, 0x0df2]; // PS4 v1, PS4 v2, PS4 adapter, PS5, PS5 Edge
const isDs4 = (d) => d && d.vendorId === SONY && PRODUCTS.includes(d.productId);
const RELEASE = 'https://github.com/hackerbones/ds4-control/releases/download/latest-pc/';
const RELEASE_PAGE = 'https://github.com/hackerbones/ds4-control/releases/tag/latest-pc';

app.commandLine.appendSwitch('disable-features', 'SpareRendererForSitePerProcess');

if (!app.requestSingleInstanceLock()) app.quit();

// Started by Windows at sign-in: stay hidden by the clock until the user opens it.
const startHidden = process.argv.includes('--hidden');
const isPortable = !!process.env.PORTABLE_EXECUTABLE_FILE;

let win, tray;
let quitting = false;      // true once the user really wants to exit
let closeToMin = true;     // the X button minimises instead of closing (setting in the app)
const send = (ch, data) => { if (win && !win.isDestroyed()) win.webContents.send(ch, data); };

function createWindow() {
  win = new BrowserWindow({
    width: 1120,
    height: 840,
    minWidth: 380,
    minHeight: 500,
    backgroundColor: '#0f1115',
    title: 'DS4 Control Center',
    icon: path.join(__dirname, 'icon.png'),
    autoHideMenuBar: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      sandbox: true,
      spellcheck: false,
      // Keeps breathe / rainbow / music effects running while minimised.
      backgroundThrottling: false,
    },
  });
  win.once('ready-to-show', () => { if (!startHidden) win.show(); });

  // X button: minimise to the taskbar and keep running, unless the user chose Quit.
  win.on('close', (e) => {
    if (!quitting && closeToMin) {
      e.preventDefault();
      // Minimise after Windows has finished handling the close click, and make sure the
      // window keeps its taskbar button (otherwise it can end up only in the tray).
      setTimeout(() => {
        if (!win || win.isDestroyed()) return;
        win.setSkipTaskbar(false);
        if (!win.isVisible()) win.showInactive();
        win.minimize();
      }, 0);
    }
  });
  win.loadFile(path.join(__dirname, 'index.html'));

  // Links open in the normal browser, never inside the app.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https:\/\//.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('file:')) {
      e.preventDefault();
      if (/^https:\/\//.test(url)) shell.openExternal(url);
    }
  });
}

/* ---------------- running games (for per-game profiles) ---------------- */
let appsTimer = null;
function listApps() {
  execFile('tasklist', ['/fo', 'csv', '/nh'], { windowsHide: true, maxBuffer: 4 * 1024 * 1024 }, (err, out) => {
    if (err) return;
    const names = new Set();
    for (const line of out.split(/\r?\n/)) {
      const m = /^"([^"]+)"/.exec(line);
      if (m) names.add(m[1].toLowerCase());
    }
    send('apps', [...names].sort());
  });
}
ipcMain.on('watch-apps', (_e, on) => {
  clearInterval(appsTimer);
  appsTimer = null;
  if (on && process.platform === 'win32') {
    listApps();
    appsTimer = setInterval(listApps, 5000);
  }
});

/* ---------------- updates ---------------- */
let pendingInstaller = null;
function newer(a, b) {
  const x = String(a).split('.').map(Number), y = String(b).split('.').map(Number);
  for (let i = 0; i < 3; i++) {
    if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0);
  }
  return false;
}
let checking = null;
function checkForUpdate() {
  if (!checking) checking = doCheck().finally(() => { checking = null; });
  return checking;
}
async function doCheck() {
  const current = app.getVersion();
  if (!app.isPackaged) return { state: 'latest', current };
  try {
    const r = await net.fetch(RELEASE + 'version.json?t=' + Date.now());
    if (!r.ok) return { state: 'error', current };
    const v = await r.json();
    if (!v.version || !newer(v.version, current)) return { state: 'latest', current };

    // The portable app can't replace itself while running: point to the download instead.
    if (process.env.PORTABLE_EXECUTABLE_FILE) {
      const info = { state: 'portable', version: v.version, portable: true, url: RELEASE_PAGE, current };
      send('update', info);
      return info;
    }
    const file = path.join(os.tmpdir(), `DS4-Control-Setup-${v.version}.exe`);
    if (pendingInstaller !== file) {
      const res = await net.fetch(RELEASE + 'DS4-Control-Setup.exe?t=' + Date.now());
      if (!res.ok) return { state: 'error', current };
      const buf = Buffer.from(await res.arrayBuffer());
      const sum = crypto.createHash('sha256').update(buf).digest('hex');
      if (!v.sha256 || sum !== v.sha256) return { state: 'error', current }; // never run a download that doesn't match
      fs.writeFileSync(file, buf);
      pendingInstaller = file;
    }
    const info = { state: 'ready', version: v.version, ready: true, current };
    send('update', info);
    return info;
  } catch (_) {
    return { state: 'error', current }; // offline or GitHub unreachable
  }
}
ipcMain.handle('check-update', () => checkForUpdate());
ipcMain.handle('install-update', () => {
  if (!pendingInstaller) return false;
  spawn(pendingInstaller, ['--updated', '/S', '--force-run'], { detached: true, stdio: 'ignore' }).unref();
  setTimeout(() => app.quit(), 300);
  return true;
});
ipcMain.handle('version', () => app.getVersion());
ipcMain.on('close-to-min', (_e, on) => { closeToMin = !!on; });
ipcMain.handle('app-info', () => ({ packaged: app.isPackaged, portable: isPortable, version: app.getVersion() }));
// Start with Windows (installed version only: the portable copy runs from a temporary folder).
ipcMain.on('autostart', (_e, on) => {
  if (process.platform !== 'win32' || !app.isPackaged || isPortable) return;
  app.setLoginItemSettings({ openAtLogin: !!on, args: ['--hidden'] });
});
ipcMain.on('tray', (_e, text) => { if (tray) tray.setToolTip(String(text).slice(0, 120)); });
ipcMain.handle('quit', () => { quitting = true; app.quit(); });

function showWindow() {
  if (!win) return;
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

// Tray icon by the clock: open the app or quit it for real.
function createTray() {
  const img = nativeImage.createFromPath(path.join(__dirname, 'icon.png')).resize({ width: 16, height: 16 });
  tray = new Tray(img);
  tray.setToolTip('DS4 Control Center');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: 'Open DS4 Control Center', click: showWindow },
    { type: 'separator' },
    { label: 'Quit', click: () => { quitting = true; app.quit(); } },
  ]));
  tray.on('click', showWindow);
}
ipcMain.handle('open-url', (_e, url) => {
  if (/^https:\/\/github\.com\/hackerbones\/ds4-control\//.test(url)) shell.openExternal(url);
});

// Lets Windows show the app's name on notifications.
if (process.platform === 'win32') app.setAppUserModelId('com.hackerbones.ds4');

app.whenReady().then(() => {
  Menu.setApplicationMenu(null);
  const ses = session.defaultSession;

  // "Connect" picks the PS4 controller straight away.
  ses.on('select-hid-device', (event, details, callback) => {
    event.preventDefault();
    const list = details.deviceList || [];
    const pick = list.find(isDs4) || list.find((d) => d.vendorId === SONY) || list[0];
    callback(pick ? pick.deviceId : '');
  });

  // Reconnect automatically next time the app opens.
  ses.setDevicePermissionHandler((details) => details.deviceType === 'hid' && details.device && details.device.vendorId === SONY);
  const allowed = ['hid', 'media', 'speaker-selection', 'display-capture', 'notifications'];
  ses.setPermissionCheckHandler((_wc, permission) => allowed.includes(permission));
  // Microphone: audio device names for the speaker test and the mic option in music mode.
  ses.setPermissionRequestHandler((_wc, permission, callback) => callback(allowed.includes(permission)));

  // Music mode: hand the page the computer's own sound, no screen picker.
  ses.setDisplayMediaRequestHandler((_req, callback) => {
    desktopCapturer.getSources({ types: ['screen'] })
      .then((sources) => callback(sources[0] ? { video: sources[0], audio: 'loopback' } : {}))
      .catch(() => callback({}));
  });

  createWindow();
  createTray();
  setTimeout(checkForUpdate, 8000);
  setInterval(checkForUpdate, 6 * 60 * 60 * 1000);
});

app.on('second-instance', showWindow);
app.on('before-quit', () => { quitting = true; });

app.on('window-all-closed', () => app.quit());
