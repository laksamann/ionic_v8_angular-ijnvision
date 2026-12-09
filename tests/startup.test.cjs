const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

function load(file, dependencies) {
  const code = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, experimentalDecorators: true },
  }).outputText;
  const exports = {};
  vm.runInNewContext(code, { exports, require: name => {
    if (!(name in dependencies)) throw new Error(`Unexpected dependency: ${name}`);
    return dependencies[name];
  }, console: { log() {} }, URL });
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
