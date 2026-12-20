// SPDX-License-Identifier: Apache-2.0
// Runs band/reader.c (compiled to WebAssembly) on the files PhoneTest.java left, touches it as a finger would, and saves what it draws.
import zlib from 'node:zlib'; import fs from 'node:fs'; import path from 'node:path';
const [wasm, root, shots] = process.argv.slice(2);
let M, X, files, now, counts, fds, writes, done = 0, log = [];
const ok = (c, w) => { if (!c) throw new Error('FAILED: ' + w); done++; };
const str = p => { const b = new Uint8Array(M.buffer); let e = p; while (b[e]) e++; return Buffer.from(b.slice(p, e)).toString('latin1'); };
const FW = { 0x2c29b790: 0x4601bfa3, 0x2c29b794: 0xf7ff2000, 0x2c29b858: 0x20004601, 0x2c29b85c: 0xbf9ef7ff, 0x2c2a32d8: 0xb5700000, 0x2c2a32dc: 0x4604 }; let known = true, other = 7.7e6;
const env = {
  fw(a) { if (!(a in FW)) throw new Error("reads " + a.toString(16)); return known ? FW[a] : 1; }, space(total) { if (!known) throw new Error("calls unknown firmware"); return total ? 128e6 : 128e6 - other - size(); },
  open(p, m) { const n = str(p), w = str(m) === 'w'; if (!w && !files.has(n)) return -2; if (w) { files.set(n, Buffer.alloc(0)); writes.push(n); } fds.set(env.next = (env.next || 2) + 1, { n, at: 0 }); if (fds.size > 3) throw new Error('too many open files'); return env.next; },
  read(fd, p, n) { const f = fds.get(fd), d = files.get(f.n).subarray(f.at, f.at + Math.min(n, 30000)); new Uint8Array(M.buffer).set(d, p); f.at += d.length; return d.length; },      // short reads, as a real file system may do
  write(fd, p, n) { const f = fds.get(fd); files.set(f.n, Buffer.concat([files.get(f.n), Buffer.from(new Uint8Array(M.buffer, p, n))])); return n; },
  close(fd) { if (!fds.delete(fd)) throw new Error('closed twice'); return 0; }, mkdir() { return 0; }, tick() { return now; }, count(i) { counts[i]++; }, fail(i) { throw new Error('rule ' + i + ' broken (see js_fail in sim.c)'); },
};
const mod = new WebAssembly.Module(fs.readFileSync(wasm));
function boot(dir) { files = new Map(); for (const f of dir ? fs.readdirSync(path.join(root, dir)) : []) files.set('/user/rd/' + f, fs.readFileSync(path.join(root, dir, f))); start(); }
function start() { X = new WebAssembly.Instance(mod, { env }).exports; M = X.memory; now = 5000; counts = [0, 0, 0]; fds = new Map(); writes = []; ok(X.app_open(), 'opens'); run(400); }
const run = ms => { for (let t = 0; t < ms; t += 60) { now += 60; X.run_timers(); } };
const tap = (x, y) => { X.touch(0, x, y); now += 80; X.touch(2, x, y); run(600); };
const drag = (x0, y0, x1, y1) => { X.touch(0, x0, y0); for (let i = 1; i <= 5; i++) { now += 20; X.touch(1, x0 + (x1 - x0) * i / 5, y0 + (y1 - y0) * i / 5); } X.touch(2, x1, y1); run(600); };
const hold = (x, y) => { X.touch(0, x, y); now += 600; X.touch(3, x, y); X.touch(2, x, y); run(200); };
const close = () => { X.app_close(); ok(fds.size === 0, 'files closed'); ok(X.heap_check() === 0, 'memory returned: ' + X.heap_check()); };
function scene() {          // what is visible, back to front, for render.py
  const d = new DataView(M.buffer), n = X.objsize(), b = X.objs(), kids = new Map(); for (let i = 0; i < 300; i++) if (d.getInt32(b + i * n + 4, true)) { const p = d.getUint32(b + i * n, true); (kids.get(p) || kids.set(p, []).get(p)).push(i); }
  const out = []; const walk = i => { const r = X.obj_abs(i); if (!r) return; const o = b + i * n, I = k => d.getInt32(o + k, true); const e = { kind: I(8), x: d.getInt32(r, true), y: d.getInt32(r + 4, true), w: I(20), h: I(24), radius: I(28), opa: I(32), align: I(40), font: I(44), color: d.getUint32(o + 52, true), tcolor: d.getUint32(o + 56, true) };
    if (e.kind === 1) { let s = o + 60 + 4 + 8 + 8 + 4; e.text = str(s); } if (e.kind === 2) { const f = X.st(8); e.px = Buffer.from(new Uint8Array(M.buffer, f, 256 * 402 * 2)).toString('base64'); } out.push(e); for (const k of kids.get(o) || []) walk(k); };
  for (const i of kids.get(0) || []) walk(i); return out;
}
const texts = () => scene().filter(e => e.kind === 1).map(e => e.text);
const shot = n => fs.writeFileSync(path.join(shots, n + '.json'), JSON.stringify(scene()));
const at = t => { const e = scene().find(e => e.text && e.text.startsWith(t)); if (!e) throw new Error('not on screen: ' + t + ' in ' + texts()); return [e.x + 20, e.y + 10]; };
const size = () => [...files].filter(([n]) => /s\d{5}/.test(n)).reduce((s, [, b]) => s + b.length, 0);

const PART = process.argv[5];
if (PART === 'view') {      // just look: opens every document of a folder
  boot(root.endsWith('phone') ? '.' : 'main'); const names = texts().slice(1).filter((_, i) => i % 2 === 0); X.app_close(); const out = [];
  for (const n of names) { start(); const i = names.indexOf(n); X.open_rank(i); run(200); ok(X.st(4) === 1, 'opens ' + n); shot('v' + out.length); out.push(n); if (n === 'd scan' || n === 'f exact') { tap(128, 200); tap(160, 360); tap(160, 360); tap(128, 200); shot('v' + out.length); out.push(n + ' zoom'); } X.app_back(); close(); }
  fs.writeFileSync(path.join(shots, 'names.json'), JSON.stringify(out)); process.exit(0); }

if (PART === 'main') {
// unpacking: every sample right, every damaged one refused or harmless (guard words)
{ boot(); const b = fs.readFileSync(path.join(root, 'lz4.bin')); let p = 0, n = 0; const put = u => { const a = X.sim_malloc(u.length + 1); new Uint8Array(M.buffer).set(u, a); return a; };
  while (p < b.length) { const z = b.readInt32BE(p), l = b.readInt32BE(p + 4), zb = b.subarray(p + 8, p + 8 + z), want = b.subarray(p + 8 + z, p + 8 + z + l); p += 8 + z + l; const s = put(zb), d = X.sim_malloc(l + 1); ok(X.test_unlz4(s, z, d, l) && Buffer.from(new Uint8Array(M.buffer, d, l)).equals(want), 'lz4 ' + n);
    for (let k = 0; k < 20; k++) { const bad = Buffer.from(zb); bad[(k * 7919 + n) % z] ^= 1 << (k % 8); const t = put(bad); X.test_unlz4(t, k % 2 ? z : Math.max(0, z - k), d, l); X.sim_free(t); } X.sim_free(s); X.sim_free(d); n++; } close(); }

// an empty band
boot(); ok(texts().some(t => t.startsWith('Nothing here yet')), 'empty text'); shot('empty'); close(); ok(writes.length === 0, 'writes nothing when there is nothing');

// the list, newest first; a document appears while the list is open
boot('main'); let t = texts(); ok(t.indexOf('Holiday picture') < t.indexOf('Exact PDF pages') && t.indexOf('Exact PDF pages') < t.indexOf('Short story about a fox'), 'order'); shot('list'); close();
{ boot('main'); const all = files; X.app_close(); files = new Map(); start(); ok(texts().some(t => t.startsWith('Nothing')), 'empty'); files = all; run(3300); ok(texts().includes('Holiday picture'), 'appears by itself'); close(); }

// reading: taps, swipes, page numbers, the end, memory of the place
boot('main'); run(3000); const w0 = writes.length; tap(...at('Short story')); ok(X.st(0) === 2 && X.st(4) === 1 && X.st(1) === 0, 'opened at page 1'); shot('text'); tap(230, 200); ok(X.st(1) === 1, 'tap right'); drag(120, 300, 120, 150); ok(X.st(1) === 2, 'swipe up'); drag(200, 200, 80, 205); ok(X.st(1) === 3, 'swipe left'); drag(120, 150, 120, 300); ok(X.st(1) === 2, 'swipe down'); tap(20, 200); tap(20, 200); tap(20, 200); ok(X.st(1) === 0 && counts[0] === 1, 'stops at the first page with a buzz');
for (let i = 0; i < 40; i++) { tap(230, 200); ok(X.st(4) === 1, 'page ' + i); } ok(X.st(1) === 36, 'last page'); tap(128, 200); ok(X.st(5) === 1 && texts().includes('37 / 37'), 'controls'); shot('controls'); tap(128, 200); ok(X.st(5) === 0, 'controls gone'); tap(128, 200); const press = (x, ms) => { X.touch(0, x, 360); now += 600; X.touch(3, x, 360); run(ms); X.touch(2, x, 360); run(200); };
press(30, 660); ok(X.st(1) < 33 && X.st(1) > 25 && X.st(4) === 1, 'holding < goes back a few: ' + X.st(1)); press(30, 8000); ok(X.st(1) === 0 && texts().includes('1 / 37'), 'and stops at the first page'); press(225, 8000); ok(X.st(1) === 36, 'holding > runs to the end'); press(100, 600); ok(X.st(1) === 36, 'the others do not');
drag(128, 28, 24, 30); ok(X.st(1) === 0 && X.st(0) === 2, 'sliding on the page number: first page'); tap(60, 28); ok(X.st(1) === 0, 'a tap there does not jump'); drag(40, 28, 128, 28); ok(X.st(1) === 18 && texts().includes('19 / 37'), 'middle'); drag(60, 28, 250, 28); ok(X.st(1) === 36 && X.st(4) === 1, 'last page'); tap(128, 200);
ok(writes.length === w0, 'turning pages writes nothing');
ok(X.app_back() === 1 && X.st(0) === 0, 'back to the list'); ok(writes.length === w0 + 1 && writes.at(-1).endsWith('state.bin'), 'one small write on leaving'); run(200); ok(texts()[1] === 'Short story about a fox' && texts().some(t => t.includes('at 37')), 'last read comes first'); ok(X.app_back() === 0, 'then leaves the app'); close();
start(); tap(...at('Short story')); ok(X.st(1) === 36, 'opens where you stopped'); hold(128, 200); ok(X.st(6) === 1, 'light page'); shot('light'); close(); start(); tap(...at('Short story')); ok(X.st(6) === 1, 'light is remembered'); hold(128, 200); close();

// large pages: zoom, pan, double tap; pictures
start(); run(100); tap(...at('Exact PDF')); ok(X.st(4) === 1, 'pdf page'); shot('pdf'); tap(128, 150); tap(160, 360); ok(X.st(2) === 2, 'plus'); tap(160, 360); ok(X.st(2) === 4, 'plus again'); tap(160, 360); ok(X.st(2) === 4, 'no further'); tap(128, 150); const ox = X.st(7); drag(200, 200, 60, 200); ok(X.st(7) === ox + 140 && X.st(1) === 0, 'drag moves the page'); shot('zoom'); X.touch(0, 128, 200); X.touch(2, 128, 200); now += 150; X.touch(0, 128, 200); X.touch(2, 128, 200); run(60); ok(X.st(2) === 1 && X.st(5) === 0, 'double tap: whole page'); X.app_back(); run(100);
tap(...at('Holiday')); ok(X.st(4) === 1, 'jpeg decodes'); shot('picture'); tap(230, 200); ok(X.st(4) === 1 && X.st(1) === 1, 'odd-sized jpeg decodes'); console.log('band: most memory in use ' + Math.round(X.heap_peak() / 1024) + ' KB'); X.app_back(); close();
start(); tap(...at('Holiday')); const aw = counts[1]; run(200000); ok(counts[1] - aw > 100 && counts[1] - aw < 125, 'the screen may sleep after two minutes'); close();

// delete on the band: asks first, hides it, gives the space back, and stays deleted
start(); const before = size(); hold(...at('Short story')); ok(X.st(0) === 1, 'asks'); shot('delete'); tap(...at('Keep')); ok(X.st(0) === 0 && size() === before, 'kept'); hold(...at('Short story')); tap(...at('Delete')); run(2000); ok(!texts().includes('Short story about a fox') && size() < before && [...files].filter(([n]) => n.includes('/s00')).every(([, b]) => !b.length), 'deleted and emptied'); run(40000); const ws = writes.length; run(20000); ok(writes.length === ws, 'cleaning ends'); close(); start(); run(3000); ok(!texts().includes('Short story about a fox') && texts().length === 5 + 3, 'stays deleted'); ok(writes.length === 0, 'nothing more to write'); close();

// after the phone's own evictions: leftovers are emptied, what is listed still opens
boot('quota'); run(30000); t = texts(); ok(t.includes('Doc 0') && t.includes('Many 29'), 'phone evictions'); tap(...at('Many 29')); ok(X.st(4) === 1, 'opens'); X.app_back(); close();
// unfinished transfers the phone gave up: the band empties all of it and nothing else
boot('broken'); ok([...files].some(([n, b]) => n.includes('/s02') && b.length), 'left over'); run(40000); t = texts(); ok(t.includes('Keep') && t.includes('Small') && !t.includes('Book'), 'only whole documents'); ok([...files].every(([n, b]) => !/s\d{5}/.test(n) || (b.length > 0) === /s0[01]000/.test(n)), 'space given back'); tap(...at('Small')); ok(X.st(4) === 1, 'still opens'); X.app_back(); run(200); tap(...at('Keep')); ok(X.st(4) === 1, 'this one too'); close();
// leftovers nobody has a record of (1.1 could forget a half-sent book; they outlive removing the app): all found, the documents stay, and it is done only once
const leave = () => { const b = Buffer.from(files.get('/user/rd/state.bin')); for (let i = 0; i < 20; i++) b[16 + i * 12 + 10] &= ~4; b.writeUInt32LE(zlib.crc32(b.subarray(8)), 4); files.set('/user/rd/state.bin', b); for (const n of ['01040', '01249', '07003', '19000', '19249']) files.set('/user/rd/s' + n + '.bin', Buffer.alloc(200000, 5)); };
boot('broken'); run(60000); close(); leave(); const kept = size() - 5 * 200000; start(); run(60000); ok(texts().includes('Freed 1.0 MB') && texts().some(t => /^Free 120\.\d MB \(6% used\)$/.test(t)) && texts().some(t => t.endsWith('Other 7.7 MB')), 'says what it found: ' + texts().slice(-3)); shot('space'); ok(size() === kept, 'forgotten leftovers are found: ' + (size() - kept) + ' bytes still there'); tap(...at('Keep')); ok(X.st(4) === 1, 'documents untouched'); close(); { const o = env.open; let n = 0; env.open = (a, b) => { n++; return o(a, b); }; start(); run(30000); ok(n < 30, 'not searched again: ' + n); env.open = o; close(); }
// the phone reuses a slot while a document is open and cleaning was not finished: hands off
boot('main'); run(3000); hold(...at('Short story')); tap(...at('Delete')); X.open_rank(0); run(120); ok(X.st(0) === 2, 'reading'); { const ix = Buffer.from(files.get('/user/rd/index.bin')); ix.writeUInt32LE(ix.readUInt32LE(16) + 999, 16); ix.writeUInt16LE(0, 28); ix[16 + 18] = 2; ix.writeUInt32LE(zlib.crc32(ix.subarray(8)), 4); files.set('/user/rd/index.bin', ix); for (let i = 0; i < 3; i++) files.set('/user/rd/s0000' + i + '.bin', Buffer.from('new data')); now += 500; X.app_back(); run(6000); ok([0, 1, 2].every(i => files.get('/user/rd/s0000' + i + '.bin').length === 8), 'what the phone is sending is left alone'); } close();
// the phone starts to write a slot that is being searched, without any wait: nothing it writes is emptied, and a half-written index stops the cleaning too
boot('broken'); run(60000); close(); leave(); start(); { const ix = Buffer.from(files.get('/user/rd/index.bin')), o = 16 + 7 * 64; ix.writeUInt32LE(123456, o); ix[o + 18] = 2; ix.writeUInt32LE(zlib.crc32(ix.subarray(8)), 4); files.set('/user/rd/index.bin', ix.subarray(0, 500)); run(9000); ok(files.get('/user/rd/s07003.bin').length && files.get('/user/rd/s19000.bin').length, 'waits for a whole index'); files.set('/user/rd/index.bin', ix); run(60000); ok(files.get('/user/rd/s07003.bin').length === 200000 && !files.get('/user/rd/s19249.bin').length, 'the slot being written is left alone'); } close();
// closed again and again before the search is over (the screen went off): it goes on from there
boot('broken'); run(60000); close(); leave(); { let n = 0; for (; n < 40 && size() !== kept; n++) { start(); run(3000); close(); } ok(size() === kept && n < 20, 'finishes in short visits: ' + n); start(); run(60000); ok(size() === kept && texts().includes('Keep') && texts().includes('Small'), 'and keeps the documents'); close(); }
// a full band cannot even save the small state file: deleting still frees space, and then it is remembered
boot('broken'); run(60000); close(); leave(); start(); { const w = env.write, had = size(); env.write = (fd, p, n) => size() > had - 300000 ? -1 : w(fd, p, n); hold(...at('Small')); tap(...at('Delete')); run(90000); env.write = w; ok(size() < kept && !texts().includes('Small') && texts().includes('Keep'), 'deletes on a full band'); close(); start(); run(60000); ok(!texts().includes('Small') && texts().includes('Keep'), 'stays deleted after a full band'); tap(...at('Keep')); ok(X.st(4) === 1, 'the other one opens'); close(); }
// deleted while the search is running
boot('broken'); run(60000); close(); leave(); start(); run(1500); hold(...at('Small')); tap(...at('Delete')); run(60000); ok(size() < kept && ![...files].some(([n, b]) => n.includes('/s01') && b.length), 'deleted in the middle of it'); tap(...at('Keep')); ok(X.st(4) === 1, 'the other one is whole'); close();
// another firmware: no storage figures, nothing called, the rest works
known = false; boot('main'); ok(texts().some(t => /^Documents [\d.]+ MB$/.test(t)) && !texts().some(t => t.startsWith('Free ')), 'only its own documents'); close(); known = true;
// a lost connection: the half document is not shown, the good ones open; then its slot is cleaned
boot('cut'); run(3000); ok(!texts().includes('Half'), 'no half document'); tap(...at('After')); ok(X.st(4) === 1, 'good one opens'); close();

console.log('band: ' + done + ' checks passed'); process.exit(0); }

// damage of every kind: a message, never a crash
{ boot('main'); X.app_close(); const good = new Map(files); let shown = 0, nth = 0; const me = +PART.slice(1);
  for (const [n, b] of good) { if (/index|state/.test(n)) continue; if (nth++ % 4 !== me) continue; for (let k = 0; k < 60; k++) { const c = Buffer.from(b); if (k % 3 === 0) files.set(n, c.subarray(0, (k * 977) % c.length)); else { c[k < 30 ? k : (k * 7919) % c.length] ^= 1 << (k % 8); files.set(n, c); }
      start(); const doc = { '00': 'Short story', '01': 'Exact PDF', '02': 'Holiday' }[n.slice(10, 12)], ch = +n.slice(12, 15); tap(...at(doc)); for (let i = 0; i < ch * { '00': 16, '01': 2, '02': 1 }[n.slice(10, 12)]; i++) tap(230, 200); if (!X.st(4)) shown++; X.app_back(); close(); } files.set(n, b); }
  console.log('damage noticed ' + shown); if (me === 0) { for (const n of ['index', 'state']) for (let k = 0; k < 100; k++) { const f = `/user/rd/${n}.bin`, b = good.get(f) || Buffer.alloc(256, 7), c = Buffer.from(b); c[(k * 31) % c.length] ^= 1 << (k % 8); files.set(f, k % 4 ? c : c.subarray(0, k)); start(); close(); files = new Map(good); }
  for (const n of [100, 2048, 4096, 20000, 100000, 205000, 300000]) { files = new Map(good); X = new WebAssembly.Instance(mod, { env }).exports; M = X.memory; fds = new Map(); X.app_open(); X.heap_fail_at(n); run(400); for (const d of ['Short story', 'Exact PDF', 'Holiday']) { tap(...at(d)); tap(128, 200); tap(128, 200); X.app_back(); run(100); } close(); } } }
console.log('band: ' + done + ' checks passed');
