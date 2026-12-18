// Takes the README screenshots from a page served with preload.mjs, through headless Chrome.
// Usage: node take.mjs PAGE_URL CDP_PORT OUT_DIR [NAME...]
import fs from 'node:fs';
import path from 'node:path';

const [page, cdpPort, outDir, ...only] = process.argv.slice(2);
const milestone = n => async ({ ev, sleep, rect }) => {
  await ev(`document.querySelector(".view-milestones > :nth-child(${n})").scrollIntoView()`); await sleep(600);
  const r = await rect(`.view-milestones > :nth-child(${n})`);
  return { x: 0, y: r.y - 4, width: 1000, height: r.height + 8, beyond: true };
};
const openPie = async ({ ev, sleep, click }) => {
  await ev(`document.querySelector(".view-milestones > :nth-child(2)").scrollIntoView()`); await ev('scrollBy(0,150)'); await sleep(400);
  const c = JSON.parse(await ev(`JSON.stringify((()=>{const e=[...document.querySelectorAll(".view-milestones > :nth-child(2) .card")].find(e=>e.textContent.includes("APP-110"));const b=e.getBoundingClientRect();return {x:b.x+b.width/2,y:b.y+b.height/2}})())`));
  await click(c.x, c.y); await sleep(700);
};
const shots = {
  overview: { width: 1000, run: async ({ rect }) => {
    const p = await rect('.view-progress');
    return { x: 0, y: 0, width: 1000, height: p.y + p.height + 8, beyond: true };
  } },
  graph: { width: 1000, run: milestone(2) },
  routes: { width: 1000, run: milestone(3) },
  family: { width: 1000, run: milestone(4) },
  pie: { width: 1000, height: 900, run: async t => {
    await openPie(t);
    const p = await t.rect('#pie');
    return { x: 0, y: p.y - 30, width: 1000, height: p.height + 60 };
  } },
  ring: { width: 1000, height: 900, run: async t => {
    await openPie(t);
    await t.key('Escape', { code: 'Escape', vk: 27 }); await t.sleep(300);
    await t.key(' ', { code: 'Space', vk: 32 }); await t.sleep(600);
    await t.key('a', { code: 'KeyA', vk: 65 }); await t.sleep(2000);
    const p = await t.rect('#ring');
    return { x: 0, y: p.y - 30, width: 1000, height: p.height + 60 };
  } },
  settings: { width: 1000, height: 1200, run: async ({ ev, sleep, rect }) => {
    await ev(`[...document.querySelectorAll("button")].find(b=>b.textContent.trim()=="Settings").click()`); await sleep(1500);
    const p = await rect('.view-settings section.settings');
    return { x: p.vx, y: p.vy, width: p.width, height: Math.min(p.height, 1150) };
  } },
};

const sleep = ms => new Promise(r => setTimeout(r, ms));
const target = (await (await fetch(`http://127.0.0.1:${cdpPort}/json/list`)).json()).find(t => t.type === 'page');
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise(r => ws.onopen = r);
let id = 0; const pending = {};
ws.onmessage = m => { const d = JSON.parse(m.data); if (d.id && pending[d.id]) { pending[d.id](d); delete pending[d.id]; } };
const send = (method, params = {}) => new Promise(r => { const i = ++id; pending[i] = r; ws.send(JSON.stringify({ id: i, method, params })); });
const ev = async expr => { const r = await send('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true }); return r.result?.result?.value ?? JSON.stringify(r.result); };
const key = async (k, opts = {}) => {
  const p = { key: k, code: opts.code, text: opts.text ?? (k.length === 1 ? k : undefined), windowsVirtualKeyCode: opts.vk, modifiers: opts.mod || 0 };
  await send('Input.dispatchKeyEvent', { type: 'keyDown', ...p }); await send('Input.dispatchKeyEvent', { type: 'keyUp', ...p }); await sleep(250);
};
const click = async (x, y) => { for (const type of ['mousePressed', 'mouseReleased']) await send('Input.dispatchMouseEvent', { type, x, y, button: 'left', clickCount: 1 }); await sleep(400); };
const rect = async q => JSON.parse(await ev(`JSON.stringify((()=>{const b=document.querySelector(${JSON.stringify(q)}).getBoundingClientRect();return {x:b.x+scrollX,y:b.y+scrollY,width:b.width,height:b.height,vx:b.x,vy:b.y}})())`));

for (const [name, shot] of Object.entries(shots)) {
  if (only.length && !only.includes(name)) continue;
  await send('Emulation.setDeviceMetricsOverride', { width: shot.width, height: shot.height ?? 1000, deviceScaleFactor: 2, mobile: false });
  await send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] });
  await send('Page.navigate', { url: page });
  await sleep(7000);
  await ev(`document.head.insertAdjacentHTML('beforeend','<style>html{scrollbar-width:none}::-webkit-scrollbar{display:none}</style>')`);
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 1, y: 1 });
  await key('Escape', { code: 'Escape', vk: 27 }); await key('Escape', { code: 'Escape', vk: 27 });
  await ev('scrollTo(0,0)'); await sleep(500);
  const { beyond, ...clip } = await shot.run({ ev, key, click, sleep, rect });
  const res = await send('Page.captureScreenshot', { format: 'png', clip: { ...clip, scale: 1 }, captureBeyondViewport: !!beyond });
  fs.writeFileSync(path.join(outDir, `${name}.png`), Buffer.from(res.result.data, 'base64'));
  console.log(`${name}.png`);
}
ws.close();
