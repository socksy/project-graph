// Serves from this checkout, and on every saved .cljs file under platform/, components/ or mine/
// rebuilds and restarts the server. Open pages reload when the server comes back.
// Usage, inside the flake (nix develop): node bin/dev.mjs
import {spawn, spawnSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';

const root = path.resolve(path.dirname(new URL(import.meta.url).pathname), '..');
const out = path.join(process.env.XDG_CACHE_HOME || path.join(os.homedir(), '.cache'), 'project-graph', 'dev');
const dirs = ['platform', 'components', 'mine'];

function build() {
  // A component deleted from mine/ mustn't stay in the build.
  fs.rmSync(path.join(out, 'mine'), {recursive: true, force: true});
  return spawnSync('node', [path.join(root, 'bin/build.mjs'), out, root, ...dirs], {stdio: 'inherit'}).status === 0;
}

let server = null;

function start() {
  server = spawn('node', [path.join(out, 'platform/server.mjs')], {cwd: root, stdio: 'inherit'});
}

function restart() {
  console.log('\nrebuilding…');
  if (!build()) return console.log('build failed, the running server stays as it was');
  if (!server || server.exitCode !== null) return start();
  // Already waiting for the old server to exit: the restart it's waiting on uses this build too.
  if (server.listenerCount('exit')) return;
  server.once('exit', start);
  server.kill();
}

let timer = null;
for (const dir of dirs) {
  const full = path.join(root, dir);
  if (!fs.existsSync(full)) continue;
  fs.watch(full, {recursive: true}, (_, file) => {
    if (!file?.endsWith('.cljs')) return;
    clearTimeout(timer);
    timer = setTimeout(restart, 150);
  });
}

if (build()) start();
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => { server?.kill(); process.exit(); });
