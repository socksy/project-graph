// Compiles every .cljs file under the given directories of base into out, as .mjs at the same
// relative path, and links squint's runtime so the compiled modules can import it.
// Usage: node bin/build.mjs OUT BASE DIR...
import fs from 'node:fs';
import path from 'node:path';

const [out, base, ...dirs] = process.argv.slice(2);
const {compileString} = await import(path.join(process.env.SQUINT_DIR, 'index.js'));

for (const dir of dirs) {
  const root = path.join(base, dir);
  if (!fs.existsSync(root)) continue;
  for (const file of fs.readdirSync(root, {recursive: true})) {
    if (!file.endsWith('.cljs')) continue;
    const target = path.join(out, dir, file.replace(/\.cljs$/, '.mjs'));
    fs.mkdirSync(path.dirname(target), {recursive: true});
    try {
      fs.writeFileSync(target, compileString(fs.readFileSync(path.join(root, file), 'utf8'), {}));
    } catch (e) {
      console.error(`${path.join(dir, file)}: ${e.message}`);
      process.exitCode = 1;
    }
  }
}
const link = path.join(out, 'node_modules', 'squint-cljs');
fs.mkdirSync(path.dirname(link), {recursive: true});
fs.rmSync(link, {force: true});
fs.symlinkSync(process.env.SQUINT_DIR, link);
