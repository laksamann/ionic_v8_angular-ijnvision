import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const [environment, mode = 'prepare'] = process.argv.slice(2);
if (!['uat', 'prod'].includes(environment) || !['prepare', 'debug', 'release'].includes(mode)) {
  console.error('Usage: node scripts/build-android.mjs <uat|prod> <prepare|debug|release>');
  process.exit(1);
}
const root = fileURLToPath(new URL('../', import.meta.url));
function run(command, args, cwd = root) {
  const result = spawnSync(command, args, { cwd, stdio: 'inherit' });
  if (result.error) throw result.error;
  if (result.status !== 0) process.exit(result.status ?? 1);
}
const configuration = environment === 'prod' ? 'production' : 'uat';
run(process.execPath, ['node_modules/@angular/cli/bin/ng.js', 'build', '--configuration', configuration]);
run(process.execPath, ['node_modules/@capacitor/cli/bin/capacitor', 'sync', 'android']);
if (mode === 'prepare') {
  console.log(`Android assets prepared for ${environment}. Select ${environment}Release in Android Studio when signing.`);
} else {
  const task = `assemble${environment === 'prod' ? 'Prod' : 'Uat'}${mode === 'debug' ? 'Debug' : 'Release'}`;
  const android = join(root, 'android');
  // Clean generated outputs after syncing to avoid duplicate stale web assets.
  if (process.platform === 'win32') {
    run('cmd.exe', ['/d', '/c', 'gradlew.bat', 'clean', task], android);
  } else {
    run('./gradlew', ['clean', task], android);
  }
  console.log(`APK output: android/app/build/outputs/apk/${environment}/${mode}/`);
  if (mode === 'release') console.log('Release APK is unsigned unless release signing is configured. Sign it before distribution.');
}
