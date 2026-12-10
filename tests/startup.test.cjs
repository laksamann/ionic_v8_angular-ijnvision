const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, dependencies, globals = {}) {
  const code = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, experimentalDecorators: true },
  }).outputText;
  dependencies['@capacitor/core'] ??= {Capacitor:{getPlatform:()=> 'web'}};
  dependencies['../plugins/kiosk-webview.plugin'] ??= {};
  const exports = {};
  vm.runInNewContext(code, { exports, require: name => {
    if (!(name in dependencies)) throw new Error(`Unexpected dependency: ${name}`);
    return dependencies[name];
  }, console: { log() {}, warn() {} }, URL, ...globals });
  return exports;
}
const angular = { Injectable: () => value => value, signal: initial => {
  let value = initial;
  const read = () => value;
  read.set = next => { value = next; };
  return read;
} };
function storage(initial = {}) {
  const values = new Map(Object.entries(initial));
  const { StorageService } = load('src/app/services/storage.service.ts', {
    '@angular/core': angular,
    '@capacitor/preferences': { Preferences: {
      get: async ({ key }) => ({ value: values.get(key) ?? null }),
      set: async ({ key, value }) => { values.set(key, value); },
      remove: async ({ key }) => { values.delete(key); },
    } },
  });
  return { service: new StorageService(), values };
}
test('damaged or incomplete credentials are removed so startup can register', async () => {
  for (const value of ['{', 'null', '[]', '{}', '{"deviceId":"d","token":""}']) {
    const { service, values } = storage({ 'kiosk:deviceCreds': value });
    assert.equal(await service.getCreds(), null);
    assert.equal(values.has('kiosk:deviceCreds'), false);
  }
});
test('valid credentials survive restart', async () => {
  const { service } = storage();
  await service.setCreds({ deviceId: 'device', token: 'token' });
  assert.equal((await service.getCreds()).token, 'token');
});
for (const changed of [false, true]) {
  test(changed ? 'server switch registers again and discards old cached content' : 'same server preserves credentials and offline config', async () => {
    const current = 'https://uat-vision-api.ijn.com.my';
    const { service, values } = storage({
      'kiosk:serverUrl': changed ? 'https://vision-api.ijn.com.my' : current + '/',
      'kiosk:deviceCreds': JSON.stringify({ deviceId: 'old', token: 'old-token' }),
      'kiosk:lastRemoteConfig': JSON.stringify({ homepage: 'https://old-content.example/' }),
    });
    let registrations = 0;
    const { AppStateService } = load('src/app/services/app-state.service.ts', {
      '@angular/core': angular,
      './storage.service': {}, './api.service': {},
      '../plugins/device-name.plugin': { DeviceName: { getName: async () => ({ name: 'TV' }), getStableId: async () => ({ id: 'stable' }) } },
      '../plugins/display-mode.plugin': { DisplayMode: { setHighestResolution: async () => ({}) } },
      '../../environments/environment': { environment: { kioskServerUrl: current, enrollmentCode: '' } },
      './app-version': { resolveAppVersion: async () => '1.3.6' },
    });
    const state = new AppStateService(service, {
      configure() {},
      register: async () => { registrations++; return { deviceId: 'new', token: 'new-token', config: { homepage: 'https://new-content.example/' } }; },
      fetchMyConfig: async () => { throw new Error('offline'); },
    });
    await state.initialize();
    assert.equal(state.error(), null);
    assert.equal(registrations, changed ? 1 : 0);
    assert.equal(state.creds().deviceId, changed ? 'new' : 'old');
    assert.equal(state.homepage(), changed ? 'https://new-content.example/' : 'https://old-content.example/');
    assert.equal(values.get('kiosk:serverUrl'), current);
  });
}

test('remote display settings choose a supported mode and report unsupported resolutions', async () => {
  const calls = [];
  const native = {};
  for (const method of ['setZoom', 'setRotation', 'setContentTheme', 'setNavigationAllowed', 'setCursorVisible']) {
    native[method] = async options => { calls.push([method, options]); };
  }
  const { KioskPage } = load('src/app/pages/kiosk/kiosk.page.ts', {
    '@angular/core': { Component: () => value => value, ViewChild: () => () => {} },
    '@angular/platform-browser': {},
    '@capacitor/core': { Capacitor: { getPlatform: () => 'android' } },
    '@capacitor/app': {}, '@ionic/angular': {},
    '../../services/app-state.service': {}, '../../services/api.service': {},
    '../../services/kiosk-socket.service': {}, '../../services/storage.service': {},
    '../../services/app-version': {},
    '../../plugins/kiosk-lockdown.plugin': { KioskLockdown: {setEnabled: async options => {calls.push(['lockdown',options]);return {locked:options.enabled};}}},
    '../../plugins/kiosk-webview.plugin': { KioskWebView: native },
    '../../plugins/network-monitor.plugin': { NetworkMonitor: { updatePolicy: async () => {} } },
    '../../plugins/app-update.plugin': {},
    '../../plugins/display-mode.plugin': { DisplayMode: {
      listModes: async () => ({ modes: [
        { modeId: 1, width: 1920, height: 1080, refreshRate: 30 },
        { modeId: 2, width: 1920, height: 1080, refreshRate: 60 },
      ] }),
      setMode: async options => calls.push(['setMode', options]),
      setHighestResolution: async () => calls.push(['auto']),
    } },
  }, { navigator: { onLine: true } });
  const page = new KioskPage({ homepage: () => 'https://example.com', zoomLevel: () => 125 }, {}, {}, {}, {});
  page.url = 'https://example.com';
  const config = { rotationDegrees: 90, displayResolution: '1920x1080', contentTheme: 'dark', allowNavigation: false, showCursor: false, allowedSsids: [], reloadEverySeconds: null, takeScreenshotEverySeconds: null };
  await page.applyRuntimeConfig(config);
  assert.equal(calls.find(([name]) => name === 'setMode')[1].modeId, 2);
  assert.equal(calls.find(([name]) => name === 'setContentTheme')[1].theme, 'dark');
  assert.equal(calls.find(([name]) => name === 'setRotation')[1].degrees, 90);
  await assert.rejects(page.applyRuntimeConfig({ ...config, displayResolution: '3840x2160' }), /does not support/);
  assert.equal(page.consoleQueue.at(-1).level, 'error');
  await page.applyRuntimeConfig({ ...config, displayResolution: 'auto' });
  assert.equal(calls.at(-1)[0], 'auto');
  assert.equal(calls.find(([name])=>name==='lockdown')[1].enabled,false);
  await page.applyRuntimeConfig({...config,displayResolution:'auto',kioskLockdown:true});
  assert.equal(calls.filter(([name])=>name==='lockdown').at(-1)[1].enabled,true);
  await page.applyRuntimeConfig({...config,displayResolution:'auto',kioskLockdown:false});
  assert.equal(calls.filter(([name])=>name==='lockdown').at(-1)[1].enabled,false);
});

test('heartbeat includes native local interfaces separately from API source IP', async () => {
  let sent;
  const { KioskPage } = load('src/app/pages/kiosk/kiosk.page.ts', {
    '@angular/core': { Component: () => value => value, ViewChild: () => () => {} },
    '@angular/platform-browser': {}, '@capacitor/core': { Capacitor: { getPlatform: () => 'android' } },
    '@capacitor/app': {}, '@ionic/angular': {}, '../../services/app-state.service': {},
    '../../services/api.service': {}, '../../services/kiosk-socket.service': {}, '../../services/storage.service': {},
    '../../services/app-version': { appVersion: () => '1.3.6' },
    '../../plugins/kiosk-lockdown.plugin': {KioskLockdown:{getStatus:async()=>({deviceOwner:true,locked:true,requested:true,recoveryOverride:false,message:'Kiosk lockdown active'})}},
    '../../plugins/kiosk-webview.plugin': {}, '../../plugins/network-monitor.plugin': {},
    '../../plugins/app-update.plugin': {}, '../../plugins/display-mode.plugin': {},
  }, { navigator: { onLine: true } });
  const page = new KioskPage({creds: () => ({deviceId:'tv',token:'token'})}, {
    heartbeat: async (_creds,payload) => {sent=payload;return {heartbeatAck:{sequence:payload.sequence},pendingCommands:[]};},
  }, {}, {getPendingDisconnectReason:async()=>null}, {});
  const local = {name:'wlan0',type:'wifi',active:true,up:true,virtual:false,ipv4Addresses:['172.16.99.25'],ipv6Addresses:[]};
  page.networkStatus = {...page.networkStatus, networkType:'wifi', interfaces:[local]};
  await page.tickHeartbeat();
  assert.equal(sent.networkInterfaces[0].ipv4Addresses[0], '172.16.99.25');
  assert.equal(sent.networkInterfaces[0].active,true);
  assert.equal('ipAddress' in sent,false);
  assert.equal(sent.lockdownStatus.locked,true);
  assert.equal(sent.lockdownStatus.deviceOwner,true);
});

test('settings emergency unlock delegates password verification to native and displays its result',async()=>{
 let requests=0;
 const {SettingsPage}=load('src/app/pages/settings/settings.page.ts',{
  '@angular/core':{Component:()=>value=>value,HostListener:()=>()=>{},ViewChildren:()=>()=>{}},
  '@ionic/angular':{},'@capacitor/core':{Capacitor:{getPlatform:()=> 'android'}},
  ionicons:{addIcons(){}},'ionicons/icons':{},'../../services/app-state.service':{},'../../plugins/wifi-settings.plugin':{},
  '../../plugins/kiosk-lockdown.plugin':{KioskLockdown:{requestEmergencyUnlock:async()=>{requests++;return {unlocked:true,message:'Recovery override active'};}}},
 });
 const page=new SettingsPage({});await page.emergencyUnlock();assert.equal(requests,1);assert.equal(page.saving,false);assert.equal(page.message,'Recovery override active');
});
