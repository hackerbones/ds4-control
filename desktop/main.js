// DS4 Control Center for Windows: the same interface in its own window,
// with the PS4 controller picked automatically (no browser pop-up).
const { app, BrowserWindow, Menu, session, shell } = require('electron');
const path = require('path');

const SONY = 0x054c;
const PRODUCTS = [0x05c4, 0x09cc, 0x0ba0];
const isDs4 = (d) => d && d.vendorId === SONY && PRODUCTS.includes(d.productId);

// Keep memory use low: one window, no GPU rasterisation extras, no spellchecker.
app.commandLine.appendSwitch('disable-features', 'SpareRendererForSitePerProcess,CalculateNativeWinOcclusion');

if (!app.requestSingleInstanceLock()) app.quit();

let win;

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
      contextIsolation: true,
      sandbox: true,
      spellcheck: false,
      // Keeps breathe / rainbow effects running while the window is minimised.
      backgroundThrottling: false,
    },
  });
  win.once('ready-to-show', () => win.show());
  win.loadFile(path.join(__dirname, 'index.html'));

  // Links open in the normal browser, never inside the app.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https:\/\//.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('file:')) { e.preventDefault(); if (/^https:\/\//.test(url)) shell.openExternal(url); }
  });
}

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
  ses.setPermissionCheckHandler((wc, permission) => ['hid', 'media', 'speaker-selection'].includes(permission));
  // The microphone prompt is only used to read audio device names for the speaker test.
  ses.setPermissionRequestHandler((wc, permission, callback) => callback(['hid', 'media', 'speaker-selection'].includes(permission)));

  createWindow();
});

app.on('second-instance', () => {
  if (win) { if (win.isMinimized()) win.restore(); win.focus(); }
});

app.on('window-all-closed', () => app.quit());
