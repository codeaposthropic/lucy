import { player, PRESETS, BANDS, parseLrc } from './player.js';

const $ = s => document.querySelector(s);
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const icon = (n, c = '') => `<svg class="i ${c}" aria-hidden="true"><use href="#${n}"/></svg>`;
const time = s => !(s > 0) ? '0:00' : `${s >= 3600 ? Math.floor(s / 3600) + ':' + String(Math.floor(s / 60) % 60).padStart(2, '0') : Math.floor(s / 60)}:${String(Math.floor(s) % 60).padStart(2, '0')}`;
const bytes = n => n >= 1e9 ? (n / 1e9).toFixed(1) + ' GB' : Math.max(1, Math.round(n / 1e6)) + ' MB';
const songs = n => n === 1 ? '1 song' : `${n.toLocaleString()} songs`;
const byText = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' }).compare;

let state = null, all = [], byId = new Map(), library = null;
let view = { name: 'songs' }, query = '', chosen = new Set(), anchor = -1, shown = [], panel = 'lyrics', lyrics = null, phoneTab = 'waiting';

// ---- Talking to Lucy ----

async function get(path) { const r = await fetch(path); if (!r.ok) throw new Error(await r.text()); return r.json() }
async function act(what, more = {}) {
  try {
    const r = await fetch('/api/do', { method: 'POST', headers: { 'X-Lucy': '1' }, body: JSON.stringify({ do: what, ...more }) });
    if (!r.ok) throw new Error((await r.text()).trim());
    const answer = await r.json();
    await refresh();
    return answer;
  } catch (e) { toast(e instanceof TypeError ? 'Lucy was closed. Start her again from the Start menu or your Downloads.' : e.message); return null }
}

let refreshing = null, again = false, stamp = '';
function refresh() {
  if (refreshing) { again = true; return refreshing }
  return refreshing = (async () => {
    do {
      again = false;
      const before = state;
      state = await get('/api/state');
      if (!before || before.count !== state.count || before.scanning && !state.scanning) {
        all = (await get('/api/songs')).sort((a, b) => byText(a.artist, b.artist) || byText(a.album, b.album) || (a.disc || 1) - (b.disc || 1) || (a.track || 999) - (b.track || 999) || byText(a.name, b.name));
        byId = new Map(all.map(s => [s.id, s]));
      }
      const p = phone();
      if (p && view.name.startsWith('phone')) library = await get('/api/phone/' + p.id).catch(() => null);
      if (before?.pairing && !state.pairing && state.phones.length > before.phones.length) { toast(`${state.phones.at(-1).name} is connected`); go('phone', state.phones.at(-1).id); again = true }
    } while (again);
  })().finally(() => { refreshing = null }).then(() => {
    // Drawing only what changed keeps focus and scrolling where they are.
    const now = JSON.stringify([state, library, view, all.length]);
    if (now !== stamp) { stamp = now; draw() }
  });
}

// With several phones, songs go to the one that was opened last.
let lastPhone = localStorage.getItem('phone');
const phone = () => state?.phones.find(p => p.id === lastPhone) ?? state?.phones[0];
function toast(text) { const t = $('#toast'); t.textContent = text; t.classList.add('on'); clearTimeout(toast.timer); toast.timer = setTimeout(() => t.classList.remove('on'), 4200) }

// ---- Pictures ----

const art = (src, extra = '') => `<span class="art">${icon('music')}${src ? `<img src="${esc(src)}" alt="" loading="lazy">` : ''}${extra}</span>`;
const pcArt = s => s?.art ? '/api/art/' + s.id : '';
const phoneArt = s => s.cover ? '/api/phone-art/' + encodeURIComponent(s.cover) : pcArt(byId.get(s.id));
document.addEventListener('error', e => { if (e.target.tagName === 'IMG') e.target.remove() }, true);

function colour(src) {
  const root = document.documentElement.style, plain = () => { root.setProperty('--accent', '#e9c9a0') };
  if (!src) return plain();
  const img = new Image();
  img.onerror = plain;
  img.onload = () => {
    const c = Object.assign(document.createElement('canvas'), { width: 32, height: 32 }).getContext('2d', { willReadFrequently: true });
    c.drawImage(img, 0, 0, 32, 32);
    const d = c.getImageData(0, 0, 32, 32).data, bins = new Map();
    for (let i = 0; i < d.length; i += 4) {
      const [r, g, b] = [d[i], d[i + 1], d[i + 2]], hi = Math.max(r, g, b), lo = Math.min(r, g, b), chroma = hi - lo;
      if (hi < 40 || chroma < 24) continue;
      const h = (hi === r ? ((g - b) / chroma + 6) % 6 : hi === g ? (b - r) / chroma + 2 : (r - g) / chroma + 4) * 60, k = Math.floor(h / 24), x = bins.get(k) ?? { w: 0, h: 0, s: 0 };
      x.w += chroma; x.h += h * chroma; x.s += chroma / hi * chroma; bins.set(k, x);
    }
    const best = [...bins.values()].sort((a, b) => b.w - a.w)[0];
    // Light enough to read on black and to carry dark text.
    if (best) root.setProperty('--accent', `hsl(${Math.round(best.h / best.w)} ${Math.round(Math.min(.75, best.s / best.w) * 100)}% 74%)`); else plain();
  };
  img.src = src;
}

// ---- Drawing ----

function draw() {
  if (!state) return;
  drawSide();
  drawMain();
  drawNow();
}

function drawSide() {
  const nav = (name, i, text, more = '', id = '') => `<button class="nav ${view.name === name && (view.id ?? '') === id ? 'on' : ''}" data-go="${name}" data-id="${esc(id)}" title="${esc(text)}">${icon(i)}<span class="cut">${esc(text)}</span>${more}</button>`;
  $('#side').innerHTML = `<div class="brand"><img src="icon-192.png" alt="">Lucy</div>
    ${nav('songs', 'music', 'Songs')}${nav('albums', 'disc-3', 'Albums')}${nav('liked', 'heart', 'Liked')}${nav('eq', 'sliders-vertical', 'EQ')}
    <div class="label">Phone</div>
    ${state.phones.map(p => nav('phone', 'smartphone', p.name, `<i class="dot ${p.online ? 'on' : ''}" title="${p.online ? 'Connected' : 'Not connected now'}"></i>`, p.id)).join('')}
    ${nav('pair', 'plus', state.phones.length ? 'Connect another phone' : 'Connect your phone')}
    <div class="label">Playlists<button class="icon" data-act="newPlaylist" title="New playlist">${icon('plus')}</button></div>
    ${state.playlists.map(p => nav('playlist', 'list-music', p.name, '', p.id)).join('')}
    <div class="grow"></div>${nav('settings', 'settings', 'Settings', state.scanning ? '<span class="faint" style="flex:none">Looking</span>' : '')}`;
}

function go(name, id) {
  if (view.name === 'pair' && name !== 'pair' && state.pairing) act('stopPairing');
  if (name === 'phone') { lastPhone = id; localStorage.setItem('phone', id) }
  if (!(name.startsWith('phone') && view.name === 'phone' && (name !== 'phone' || view.id === id))) library = null;
  view = id ? { name, id } : { name };
  document.body.classList.remove('nowopen');
  query = ''; chosen.clear(); anchor = -1;
  drawnView = '';
  if (name === 'pair') act('pair'); else if (name.startsWith('phone')) refresh();
  draw();
  $('#main').focus({ preventScroll: true });
}

const matches = s => { const t = `${s.title} ${s.artist} ${s.album ?? ''}`.toLowerCase(); return query.toLowerCase().split(/\s+/).every(w => t.includes(w)) };
let drawnView = '', rows = null;

function top(title, note, buttons = '', search = true) {
  return `<header class="top"><div class="title"><h1>${esc(title)}</h1><div class="soft" id="note">${note}</div></div>${search ? `<label class="search">${icon('search')}<input id="search" type="search" placeholder="Search" aria-label="Search" value="${esc(query)}"></label>` : ''}${buttons}</header>`;
}

function drawMain() {
  const main = $('#main'), focus = document.activeElement?.id === 'search', at = focus ? document.activeElement.selectionStart : 0;
  const key = JSON.stringify([view, phoneTab]), scroll = key === drawnView ? main.querySelector('.scroll')?.scrollTop ?? 0 : 0;
  drawnView = key;
  rows = null;
  const p = phone();
  ({
    songs: () => {
      if (!all.length) return main.innerHTML = top('Songs', '', '', false) + `<div class="scroll"><div class="empty">${icon('folder')}<h2 style="margin-top:14px">${state.scanning ? 'Looking for your music' : 'No music here yet'}</h2><p>${state.folders.length ? `Lucy looked in ${esc(state.folders.join(' and '))}.` : 'Tell Lucy where your music is.'} You can also drag songs or whole folders onto this window.</p><button class="button main" data-act="pickFolder">${icon('folder-plus')}Choose a folder</button></div></div>`;
      const list = all.filter(matches);
      page(top('Songs', `${songs(list.length)}${state.scanning ? ', looking for more' : ''}`, playButtons(list) + sendButton(list, p)), list);
    },
    liked: () => { const like = new Set(state.liked), list = all.filter(s => like.has(s.id) && matches(s)); page(top('Liked', songs(list.length), playButtons(list) + sendButton(list, p)), list, 'Press the heart next to a song and it shows up here.') },
    playlist: () => {
      const l = state.playlists.find(x => x.id === view.id);
      if (!l) return go('songs');
      const list = l.songs.map(id => byId.get(id)).filter(s => s && matches(s));
      page(top(l.name, songs(list.length), playButtons(list) + (p ? `<button class="button" data-act="sendPlaylist">${icon('send')}Send to phone</button>` : '') + `<button class="icon" data-act="renamePlaylist" title="Rename">${icon('pencil')}</button><button class="icon" data-act="dropPlaylist" title="Delete playlist">${icon('trash-2')}</button>`), list, 'Right-click songs and choose "Add to playlist". Drag songs here to change their order.');
    },
    albums: () => {
      const list = [...albums().values()].filter(a => matches({ title: a.title, artist: a.artist }));
      main.innerHTML = top('Albums', `${list.length}`) + `<div class="scroll"><div class="albums">${list.map(a => `<button data-album="${esc(a.key)}">${art(pcArt(a.songs.find(s => s.art)))}<div class="cut" style="font-weight:500">${esc(a.title)}</div><div class="cut soft">${esc(a.artist)}</div></button>`).join('')}</div></div>`;
    },
    album: () => {
      const a = albums().get(view.id);
      if (!a) return go('albums');
      const list = a.songs.filter(matches);
      page(`<header class="top" style="padding-bottom:0"><button class="button" data-go="albums">${icon('chevron-left')}Albums</button></header>` + top(a.title, `${esc(a.artist)}, ${songs(list.length)}, ${time(list.reduce((n, s) => n + s.seconds, 0))}`, playButtons(list) + sendButton(list, p)), list);
    },
    eq: drawEq, settings: drawSettings, pair: drawPair, phone: () => p ? drawPhone(p) : go('songs'), phonePlaylist: () => drawPhonePlaylist(p),
  })[view.name]();
  const s = main.querySelector('.scroll');
  if (s) { s.scrollTop = scroll; s.addEventListener('scroll', () => rows?.()) }
  rows?.();
  if (focus && $('#search')) { $('#search').focus(); $('#search').setSelectionRange(at, at) }
}

const playButtons = list => `<button class="button main" data-act="playAll" ${list.length ? '' : 'disabled'}>${icon('play', 'fill')}Play</button>`;
function sendButton(list, p) {
  if (!p) return '';
  const has = new Set([...p.has, ...p.queue.filter(q => !q.note).map(q => q.song)]), left = list.filter(s => !has.has(s.id)).length;
  return `<button class="button" data-act="sendAll" ${left ? '' : 'disabled'}>${icon('send')}${left ? `Send ${left === list.length ? 'all' : left.toLocaleString()} to phone` : 'All on the phone'}</button>`;
}

function albums() {
  const m = new Map();
  for (const s of all) if (s.album) {
    const artist = s.albumArtist || s.artist, key = (s.albumArtist ? artist : '') + '\n' + s.album;
    const a = m.get(key) ?? { key, title: s.album, artist, songs: [] };
    if (a.artist !== artist) a.artist = 'Various artists';
    a.songs.push(s); m.set(key, a);
  }
  for (const a of m.values()) a.songs.sort((x, y) => (x.disc || 1) - (y.disc || 1) || (x.track || 999) - (y.track || 999) || byText(x.name, y.name));
  return new Map([...m].sort((a, b) => byText(a[1].title, b[1].title)));
}

/** A long list that only holds the rows that can be seen. */
function page(head, list, nothing = '') {
  shown = list;
  $('#main').innerHTML = head + `<div class="scroll"><div class="list" style="height:${list.length * 56}px"></div>${list.length ? '' : `<div class="empty"><p>${query ? 'Nothing matches your search.' : nothing}</p></div>`}</div>`;
  const box = $('#main .scroll'), holder = box.querySelector('.list');
  let from = -1, to = -1;
  rows = (force) => {
    const a = Math.max(0, Math.floor((box.scrollTop - holder.offsetTop) / 56) - 6), b = Math.min(shown.length, a + Math.ceil(box.clientHeight / 56) + 14);
    if (!force && a === from && b === to) return;
    from = a; to = b;
    const onPhone = view.name === 'phone' || view.name === 'phonePlaylist', status = onPhone ? null : statuses(), liked = new Set(state.liked);
    holder.innerHTML = shown.slice(a, b).map((s, i) => row(s, a + i, onPhone, status, liked)).join('');
  };
  pickBar();
}

function statuses() {
  const p = phone();
  if (!p) return null;
  const m = new Map(p.has.map(id => [id, `<span class="st yes" title="On ${esc(p.name)}">${icon('check')}<span>Phone</span></span>`]));
  for (const q of p.queue) m.set(q.song, q.note ? `<span class="st" title="${esc(q.note)}">${icon('circle-alert')}<span>Failed</span></span>` : p.sending === q.song ? `<span class="st">${icon('send')}<span class="mono">${percent(p)}%</span></span>` : `<span class="st" title="Waits for ${esc(p.name)}">${icon('clock')}<span>Waiting</span></span>`);
  return m;
}
const percent = p => Math.min(100, Math.round(100 * p.sent / (byId.get(p.sending)?.size || 1)));

function quality(s) { return s.quality ?? (s.lossless ? `${s.codec} ${s.bits || 16}/${+(s.rate / 1000).toFixed(1)}` : `${s.codec} ${s.seconds ? Math.round(s.size * 8 / s.seconds / 1000) + 'k' : ''}`) }

function row(s, i, onPhone, status, liked) {
  const playing = !onPhone && player.id === s.id, like = onPhone ? s.liked : liked.has(s.id), here = !onPhone || byId.has(s.id);
  const drag = !query && (view.name === 'playlist' || view.name === 'phonePlaylist');
  return `<div class="row ${chosen.has(s.id) ? 'sel' : ''} ${playing ? 'playing' : ''}" style="top:${i * 56}px" data-row="${i}" draggable="${drag}">
    ${art(onPhone ? phoneArt(s) : pcArt(s), here ? `<button data-act="playRow" title="Play ${esc(s.title)}">${icon(playing && player.playing ? 'pause' : 'play', 'fill')}</button>` : '')}
    <div style="min-width:0"><div class="t cut">${esc(s.title)}</div><div class="cut soft">${esc(s.artist)}</div></div>
    <div class="cut soft album">${esc(s.album)}</div><div class="mono faint cut quality">${esc(quality(s))}</div><div class="mono soft time">${time(s.seconds)}</div>
    <div>${onPhone ? (s.fromPc ? `<span class="st" title="Lucy brought this song over from a PC">${icon('monitor')}<span>From PC</span></span>` : '') : status?.get(s.id) ?? ''}</div>
    <div class="end"><button class="icon more" data-act="rowMenu" title="More">${icon('ellipsis')}</button><button class="icon ${like ? 'on' : 'more'}" data-act="like" title="${like ? 'Unlike' : 'Like'}" aria-pressed="${!!like}">${icon('heart', like ? 'fill' : '')}</button></div></div>`;
}

function pickBar() {
  $('.pick')?.remove();
  if (chosen.size < 2) return;
  const onPhone = view.name.startsWith('phone');
  $('#main').insertAdjacentHTML('beforeend', `<div class="pick">${chosen.size} selected ${!onPhone && phone() ? `<button class="button main" data-act="sendChosen">${icon('send')}Send to phone</button>` : ''}<button class="button" data-act="chosenPlaylist">${icon('list-music')}Add to playlist</button>${onPhone ? `<button class="button" data-act="removeChosen">${icon('trash-2')}Remove</button>` : ''}<button class="icon" data-act="unchoose" title="Clear selection">${icon('x')}</button></div>`);
}

// ---- Phone ----

function ago(t) { const m = Math.round((Date.now() - t) / 60000); return m < 1 ? 'a moment ago' : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.round(m / 60)} h ago` : `${Math.round(m / 1440)} days ago` }

function drawPhone(p) {
  const waiting = p.queue.filter(q => !q.note), failed = p.queue.filter(q => q.note);
  const list = (library?.songs ?? []).filter(matches).sort((a, b) => byText(a.artist, b.artist) || byText(a.title, b.title));
  const head = top(p.name, p.online ? '<span class="accent">Connected</span>' : `Not connected now. Last here ${ago(p.seen)}`, `<button class="icon" data-act="phoneMenu" title="More">${icon('ellipsis')}</button>`, phoneTab === 'songs') +
    `<div class="tabs" role="tablist">${[['waiting', 'Sending'], ['songs', `Songs ${p.count || ''}`], ['playlists', 'Playlists']].map(([k, t]) => `<button role="tab" aria-selected="${phoneTab === k}" class="${phoneTab === k ? 'on' : ''}" data-tab="${k}">${t}</button>`).join('')}</div>`;
  if (phoneTab === 'songs') return page(head, list, p.known ? 'Lucy has no songs on this phone yet.' : 'The list comes with the first visit of your phone. Open Lucy there once.');
  let body;
  if (phoneTab === 'playlists') {
    body = `<button class="button" data-act="newPhonePlaylist" style="margin-bottom:10px">${icon('plus')}New playlist</button>` + (library?.playlists ?? []).map(l => `<div class="line"><button class="grow" data-go="phonePlaylist" data-id="${esc(l.id)}" style="min-height:52px"><span style="font-weight:500">${esc(l.name)}</span><br><span class="soft">${songs(l.songs?.length ?? 0)}</span></button><button class="icon" data-act="renamePhonePlaylist" data-id="${esc(l.id)}" title="Rename">${icon('pencil')}</button><button class="icon" data-act="dropPhonePlaylist" data-id="${esc(l.id)}" title="Delete">${icon('trash-2')}</button></div>`).join('');
  } else {
    const item = (q, extra) => { const s = byId.get(q.song); return `<div class="line"><span style="width:40px">${art(pcArt(s))}</span><span class="grow"><div class="cut" style="font-weight:500">${esc(s?.title ?? 'Song')}</div><div class="cut soft">${q.note ? esc(q.note) : esc(s?.artist)}</div></span>${extra}<button class="icon" data-act="unsend" data-id="${q.song}" title="Don't send">${icon('x')}</button></div>` };
    const s = byId.get(p.sending), busy = p.sending && waiting.some(q => q.song === p.sending);
    body = `<div class="settings">${switchRow('auto', 'Send new songs by themselves', 'Every song on this PC that the phone doesn\'t have. Songs you removed on the phone stay away.', p.auto)}
      <div class="notice" style="margin-top:8px">${waiting.length || p.changes ? `<h2>${waiting.length ? `${songs(waiting.length)} to go, ${bytes(p.bytes)}` : `${p.changes} ${p.changes === 1 ? 'change' : 'changes'} waiting`}</h2>
        <p class="soft" style="margin-top:4px">${p.online ? (busy ? `Sending ${esc(s?.title)}` : 'Your phone is fetching them.') : 'Your phone picks them up by itself while Lucy is closed, usually within half an hour on Wi-Fi. Open Lucy on the phone to do it now. Keep this PC on.'}</p>${busy ? `<div class="meter" style="margin-top:12px"><i style="width:${percent(p)}%"></i></div>` : ''}`
      : `<h2>Everything has arrived</h2><p class="soft" style="margin-top:4px">Right-click songs and choose "Send to phone", or drag files onto this page.</p>`}</div>
      ${failed.length ? `<div style="display:flex;align-items:center;justify-content:space-between"><h2>Not sent</h2><button class="button" data-act="retry">${icon('refresh-cw')}Try again</button></div>${failed.slice(0, 100).map(q => item(q, '')).join('')}<br>` : ''}
      ${waiting.slice(0, 200).map(q => item(q, '')).join('')}${waiting.length > 200 ? `<p class="soft" style="padding:12px 0">and ${waiting.length - 200} more</p>` : ''}</div>`;
  }
  $('#main').innerHTML = head + `<div class="scroll">${body}</div>`;
}

function drawPhonePlaylist() {
  const l = library?.playlists.find(x => x.id === view.id);
  if (!l) { if (library) go('phone', phone().id); else $('#main').innerHTML = ''; return }
  const at = new Map(library.songs.map(s => [s.id, s]));
  page(`<header class="top" style="padding-bottom:0"><button class="button" data-act="phonePlaylists">${icon('chevron-left')}${esc(phone().name)}</button></header>` + top(l.name, songs(l.songs?.length ?? 0), `<button class="icon" data-act="renamePhonePlaylist" data-id="${esc(l.id)}" title="Rename">${icon('pencil')}</button>`),
    (l.songs ?? []).map(id => at.get(id) ?? (byId.has(id) ? { ...byId.get(id), title: byId.get(id).title } : null)).filter(s => s && matches(s)), 'Open Songs, right-click some and choose "Add to playlist".');
}

function drawPair() {
  const c = state.pairing;
  $('#main').innerHTML = top('Connect your phone', 'Over your own Wi-Fi. No account and no cloud.', '', false) + `<div class="scroll">${c ? `<div class="pair"><div class="qr" role="img" aria-label="QR code for Lucy on the phone"><svg viewBox="0 0 ${c.qr.length} ${c.qr.length}">${c.qr.map((r, y) => [...r].map((v, x) => v === '1' ? `<rect x="${x}" y="${y}" width="1.02" height="1.02"/>` : '').join('')).join('')}</svg></div>
    <div><ol><li>If Windows asks whether Lucy may use the network, press <b>Allow</b>.</li><li>Connect the phone to the same Wi-Fi as this PC.</li><li>In Lucy on the phone, open <b>Sync</b>, then <b>Your PC</b>, and press <b>Scan code</b>.</li></ol>
    <p class="soft" style="margin:24px 0 2px">Or type this code there</p><div class="code">${c.code}</div><p class="faint" style="margin-top:14px">This PC is at <span class="mono" style="user-select:text">${esc(c.addresses.map(a => a + (c.port === 47801 ? '' : ':' + c.port)).join(', ') || 'no network')}</span>.<br>The code works once, for 10 minutes.</p></div></div>`
    : `<div class="empty"><p>${state.problem ? esc(state.problem) + '.' : 'The code has run out.'}</p><button class="button main" data-act="pair">${icon('refresh-cw')}New code</button></div>`}</div>`;
}

// ---- Settings and EQ ----

const switchRow = (act, title, note, on) => `<button class="switch" role="switch" aria-checked="${on}" data-act="${act}"><span><span style="font-weight:500">${title}</span><br><span class="soft">${note}</span></span><span class="k"></span></button>`;

function drawSettings() {
  $('#main').innerHTML = top('Settings', '', '', false) + `<div class="scroll"><div class="settings">
    <section><h2>Music folders</h2>${state.folders.map(f => `<div class="line">${icon('folder')}<span class="grow cut">${esc(f)}</span><button class="icon" data-act="removeFolder" data-id="${esc(f)}" title="Stop looking here">${icon('x')}</button></div>`).join('')}
      <div style="display:flex;gap:10px;margin-top:14px"><button class="button" data-act="pickFolder">${icon('folder-plus')}Add a folder</button><button class="button" data-act="scan" ${state.scanning ? 'disabled' : ''}>${icon('refresh-cw')}${state.scanning ? 'Looking' : 'Look now'}</button></div></section>
    <section><h2>This PC</h2>${state.canStartWithPC ? switchRow('startWithPC', 'Start with Windows', 'Without a window, so your phone always finds new songs while the PC is on.', state.startsWithPC) : ''}
      ${switchRow('onlineLyrics', 'Get synced lyrics', 'From LRCLIB, for songs that bring none. Lucy sends the title and artist.', state.onlineLyrics)}</section>
    <section><h2>Closing Lucy</h2><p class="soft" style="margin:4px 0 14px">When you close this window, Lucy stays next to the clock so your phone can still fetch songs.</p><button class="button" data-act="quit">${icon('power')}Quit Lucy</button></section>
    <p class="faint">Lucy ${state.version}. <a href="licenses.txt" target="_blank" style="color:inherit">Licences</a></p></div></div>`;
}

function drawEq() {
  const names = [...BANDS.map(b => b >= 1000 ? b / 1000 + 'k' : b), 'Bass', 'Air'], same = Object.keys(PRESETS).find(k => PRESETS[k].every((v, i) => v === player.eq[i]));
  $('#main').innerHTML = top('EQ', 'For songs you play on this PC', '', false) + `<div class="scroll"><div style="max-width:760px">${switchRow('eqOn', 'Use the EQ', 'Turn it off to compare with the plain sound.', player.eqOn)}
    <div class="eq">${names.map((n, i) => `<label class="${i === 10 ? 'apart' : ''}"><span class="mono" data-db="${i}"></span><input type="range" min="-12" max="12" step="0.5" value="${player.eq[i]}" data-band="${i}" aria-label="${n}"><span class="mono">${n}</span></label>`).join('')}</div>
    <div class="chips">${Object.keys(PRESETS).map(k => `<button class="${k === same ? 'on' : ''}" data-preset="${k}">${k}</button>`).join('')}</div></div></div>`;
  document.querySelectorAll('[data-band]').forEach(fillBand);
}
function fillBand(e) { e.style.setProperty('--at', (+e.value + 12) / 24 * 100 + '%'); const v = +e.value; document.querySelector(`[data-db="${e.dataset.band}"]`).textContent = (v > 0 ? '+' : '') + v }

// ---- Player ----

function drawBar() {
  const s = byId.get(player.id);
  $('#bar').innerHTML = `<div class="song">${s ? `${art(pcArt(s))}<span><div class="cut" style="font-weight:500">${esc(s.title)}</div><div class="cut soft">${esc(s.artist)}</div></span>` : ''}</div>
    <div class="mid"><div class="buttons"><button class="icon ${player.shuffled ? 'on' : ''}" data-act="shuffle" title="Shuffle" aria-pressed="${player.shuffled}">${icon('shuffle')}</button><button class="icon" data-act="previous" title="Previous">${icon('skip-back', 'fill')}</button><button class="play" data-act="toggle" title="${player.playing ? 'Pause' : 'Play'}">${icon(player.playing ? 'pause' : 'play', 'fill')}</button><button class="icon" data-act="next" title="Next">${icon('skip-forward', 'fill')}</button><button class="icon ${player.repeat === 'off' ? '' : 'on'}" data-act="repeat" title="Repeat: ${player.repeat}">${icon(player.repeat === 'one' ? 'repeat-1' : 'repeat')}</button></div>
    <div class="time"><span class="mono soft" id="at">0:00</span><input id="seek" type="range" min="0" max="1000" value="0" aria-label="Position"><span class="mono soft" id="end">${time(s?.seconds)}</span></div></div>
    <div class="right"><button class="icon panel" data-act="panel" title="Lyrics and queue">${icon('mic-vocal')}</button>${icon(player.volume ? 'volume-2' : 'volume-x')}<input class="volume" id="volume" type="range" min="0" max="100" value="${player.volume * 100}" style="--at:${player.volume * 100}%" aria-label="Volume"></div>`;
  tick();
}

let line = -1, held = false;
function tick() {
  const length = player.audio.duration || byId.get(player.id)?.seconds || 0, seek = $('#seek');
  if (seek && !held) { const v = length ? player.time / length * 1000 : 0; seek.value = v; seek.style.setProperty('--at', v / 10 + '%'); $('#at').textContent = time(player.time) }
  if (!lyrics?.lines?.length) return;
  let i = lyrics.lines.length - 1;
  while (i >= 0 && lyrics.lines[i].at > player.time + .1) i--;
  if (i === line) return;
  line = i;
  const all = document.querySelectorAll('.lyric');
  all.forEach((e, k) => e.classList.toggle('on', k === i));
  const body = $('#now .body');
  if (all[i] && body) body.scrollTo({ top: all[i].offsetTop - body.clientHeight / 3, behavior: 'smooth' });
}

let nowId = null;
function drawNow() {
  const s = byId.get(player.id);
  if (s?.id !== nowId) {
    nowId = s?.id; lyrics = null; line = -1;
    colour(pcArt(s));
    if (s) {
      if (navigator.mediaSession) navigator.mediaSession.metadata = new MediaMetadata({ title: s.title, artist: s.artist, album: s.album, artwork: s.art ? [{ src: location.origin + pcArt(s) }] : [] });
      get('/api/lyrics/' + s.id).catch(() => ({ text: '' })).then(l => { if (nowId !== s.id) return; const lines = parseLrc(l.text); lyrics = { lines, text: l.text, source: l.source }; drawNow() });
    }
  }
  drawBar();
  const box = $('#now'), top = box.querySelector('.body')?.scrollTop;
  if (!s) return box.innerHTML = '<div class="head"><h2>Nothing playing</h2><p class="soft" style="margin-top:6px">Double-click a song to start.</p></div>';
  const words = !lyrics ? '<p class="faint">Looking for lyrics</p>' : lyrics.lines.length ? lyrics.lines.map((l, i) => `<button class="lyric ${i === line ? 'on' : ''}" data-line="${i}">${esc(l.words) || '♪'}</button>`).join('') : lyrics.text ? `<div class="plainlyrics">${esc(lyrics.text)}</div>` : `<p class="faint">${lyrics.source === 'offline' ? 'You are offline, and this song brings no lyrics.' : 'No lyrics found for this song.'}</p>`;
  const next = player.queue.slice(player.at + 1, player.at + 101);
  box.innerHTML = `${s.art ? `<div class="glow" style="background-image:url(${pcArt(s)})"></div>` : ''}<div class="head">${art(pcArt(s))}<h2 class="cut" title="${esc(s.title)}">${esc(s.title)}</h2><div class="cut soft">${esc(s.artist)}</div><div class="mono faint" style="margin-top:6px">${esc(quality(s))}</div></div>
    <div class="tabs" role="tablist">${[['lyrics', 'Lyrics'], ['queue', 'Queue']].map(([k, t]) => `<button role="tab" aria-selected="${panel === k}" class="${panel === k ? 'on' : ''}" data-panel="${k}">${t}</button>`).join('')}</div>
    <div class="body">${panel === 'lyrics' ? words : next.length ? next.map((id, i) => { const n = byId.get(id); return n ? `<div class="q">${art(pcArt(n))}<span><button class="cut" style="display:block;width:100%;font-weight:500" data-jump="${player.at + 1 + i}">${esc(n.title)}</button><div class="cut soft">${esc(n.artist)}</div></span><button class="icon" data-unqueue="${player.at + 1 + i}" title="Take off the queue">${icon('x')}</button></div>` : '' }).join('') : '<p class="faint">Nothing comes after this song.</p>'}</div>`;
  if (top) box.querySelector('.body').scrollTop = top;
}

player.addEventListener('change', () => { drawNow(); rows?.(true) });
player.addEventListener('time', tick);
player.addEventListener('broken', e => { const s = byId.get(e.detail); toast(s && /ALAC|AIFF/.test(s.codec) ? `${s.title} is ${s.codec}, which only plays on the phone.` : `${s?.title ?? 'This song'} can't be played here.`) });

// ---- Menus and questions ----

function menu(x, y, items) {
  const m = $('#menu');
  m.innerHTML = items.filter(Boolean).map((i, n) => i === '-' ? '<hr>' : `<button role="menuitem" data-n="${n}">${icon(i[0])}<span class="cut">${esc(i[1])}</span></button>`).join('');
  const list = items.filter(Boolean);
  m.hidden = false;
  m.style.left = Math.min(x, innerWidth - m.offsetWidth - 8) + 'px'; m.style.top = Math.max(8, Math.min(y, innerHeight - m.offsetHeight - 8)) + 'px';
  m.onclick = e => { const b = e.target.closest('button'); if (!b) return; e.stopPropagation(); m.hidden = true; list[b.dataset.n][2](b.getBoundingClientRect()) };
  m.onkeydown = e => { const b = [...m.querySelectorAll('button')], i = b.indexOf(document.activeElement); if (e.key === 'ArrowDown') b[(i + 1) % b.length].focus(); else if (e.key === 'ArrowUp') b.at(i - 1).focus(); else if (e.key === 'Escape') m.hidden = true; else return; e.preventDefault() };
  m.querySelector('button')?.focus();
}

/** Asks in a small window. Gives the fields back, or null. */
function ask(title, fields, button, note = '') {
  const d = $('#dialog');
  d.innerHTML = `<form method="dialog"><h2>${esc(title)}</h2>${note ? `<p class="soft">${esc(note)}</p>` : ''}${fields.map(([k, n, v]) => `<label>${n}<input name="${k}" value="${esc(v)}" autocomplete="off"></label>`).join('')}<div class="foot"><button class="button" value="" formnovalidate type="button" data-close>Cancel</button><button class="button main" value="ok">${esc(button)}</button></div></form>`;
  d.returnValue = '';
  d.showModal();
  d.querySelector('input')?.select();
  return new Promise(done => {
    d.querySelector('[data-close]').onclick = () => d.close('');
    d.onclose = () => done(d.returnValue === 'ok' ? Object.fromEntries(new FormData(d.querySelector('form'))) : null);
  });
}

async function pickFolder(at = '') {
  const d = $('#dialog'), f = await get('/api/folders?in=' + encodeURIComponent(at)), name = p => p.split(/[\\/]/).filter(Boolean).pop() ?? p;
  d.innerHTML = `<h2>Where is your music?</h2><div class="chips" style="margin:14px 0">${f.places.map(p => `<button data-in="${esc(p)}">${esc(/^[A-Z]:\\$/.test(p) ? p : name(p))}</button>`).join('')}</div><p class="soft cut">${esc(f.in)}</p>
    <div class="folders" style="margin:10px 0 16px">${f.up ? `<button data-in="${esc(f.up)}">${icon('arrow-up')}Up</button>` : ''}${f.folders.map(p => `<button data-in="${esc(p)}">${icon('folder')}<span class="cut">${esc(name(p))}</span></button>`).join('') || '<p class="faint" style="padding:8px">No folders in here.</p>'}</div>
    <div class="foot"><button class="button" data-close>Cancel</button><button class="button main" data-use>Use this folder</button></div>`;
  if (!d.open) d.showModal();
  d.onclose = null;
  d.querySelectorAll('[data-in]').forEach(b => { b.onclick = () => pickFolder(b.dataset.in) });
  d.querySelector('[data-close]').onclick = () => d.close();
  d.querySelector('[data-use]').onclick = () => { d.close(); act('addFolder', { path: f.in }) };
}

const chosenIds = () => shown.filter(s => chosen.has(s.id)).map(s => s.id);

async function send(ids) {
  const p = phone(), r = await act('send', { phone: p.id, songs: ids });
  if (r) toast(r.added ? `${songs(r.added)} ${r.added === 1 ? 'goes' : 'go'} to ${p.name}${p.online ? '' : ' at its next visit'}` : 'Already on the phone or on the way');
}

function addTo(ids, box) {
  const onPhone = view.name.startsWith('phone'), p = phone(), lists = onPhone ? library.playlists : state.playlists, put = (l, name, list) => onPhone ? act('phonePlaylist', { phone: p.id, playlist: l, name, songs: list }) : act('playlist', { playlist: l, name, songs: list });
  menu(box.left, box.top, [['plus', 'New playlist', async () => { const a = await ask('New playlist', [['name', 'Name', '']], 'Create'); if (a) put('', a.name, ids) }], lists.length && '-', ...lists.map(l => ['list-music', l.name, async () => { if (await put(l.id, l.name, [...(l.songs ?? []), ...ids])) toast('Added to ' + l.name) }])]);
}

function rowMenu(s, x, y) {
  if (!chosen.has(s.id)) { chosen = new Set([s.id]); rows(true); pickBar() }
  const ids = chosenIds(), p = phone(), onPhone = view.name.startsWith('phone'), here = ids.filter(id => byId.has(id)), one = ids.length === 1;
  const list = view.name === 'playlist' ? state.playlists.find(l => l.id === view.id) : view.name === 'phonePlaylist' ? library.playlists.find(l => l.id === view.id) : null;
  const waits = p?.queue.some(q => ids.includes(q.song) && !q.note);
  menu(x, y, [
    here.length && ['play', 'Play', () => player.play(here)], here.length && ['list-end', 'Play next', () => player.add(here, true)], here.length && ['plus', 'Add to queue', () => { player.add(here); toast('Added to the queue') }], here.length && '-',
    onPhone && one && ['pencil', 'Edit names on the phone', () => editNames(s)],
    !onPhone && p && ['send', `Send to ${p.name}`, () => send(ids)], !onPhone && waits && ['x', "Don't send", () => act('unsend', { phone: p.id, songs: ids })],
    ['list-music', 'Add to playlist', box => addTo(ids, box)],
    list && ['x', 'Take out of this playlist', () => act(onPhone ? 'phonePlaylist' : 'playlist', { phone: onPhone ? p.id : '', playlist: list.id, name: list.name, songs: list.songs.filter(id => !ids.includes(id)) })],
    onPhone && '-', onPhone && ['trash-2', 'Remove from the phone', () => removeFromPhone(ids)],
  ]);
}

async function editNames(s) {
  const a = await ask('Names on the phone', [['title', 'Title', s.title], ['artist', 'Artist', s.artist], ['album', 'Album', s.album]], 'Save');
  if (a) act('phoneName', { phone: phone().id, song: s.id, ...a });
}

async function removeFromPhone(ids) {
  const at = new Map(library.songs.map(s => [s.id, s])), ours = ids.filter(id => at.get(id)?.fromPc).length;
  const note = ours === ids.length ? 'The copies Lucy brought to the phone are deleted there. The files on this PC stay.' : ours ? `${songs(ours)} came from a PC, and those copies are deleted on the phone. The others only leave Lucy, and their files stay.` : 'They leave Lucy, but the music files stay on the phone.';
  if (await ask(ids.length === 1 ? `Remove ${at.get(ids[0])?.title ?? 'this song'} from the phone?` : `Remove ${ids.length} songs from the phone?`, [], 'Remove', note)) { chosen.clear(); act('phoneRemove', { phone: phone().id, songs: ids }) }
}

// ---- What the buttons do ----

const actions = {
  toggle: () => player.toggle(), next: () => player.next(), previous: () => player.previous(), shuffle: () => player.shuffle(), repeat: () => player.cycle(),
  panel: () => document.body.classList.toggle('nowopen'),
  playAll: () => player.play(shown.map(s => s.id), 0),
  sendAll: () => send(shown.map(s => s.id)), sendChosen: () => { send(chosenIds()); actions.unchoose() },
  chosenPlaylist: b => addTo(chosenIds(), b.getBoundingClientRect()), removeChosen: () => removeFromPhone(chosenIds()),
  unchoose: () => { chosen.clear(); rows?.(true); pickBar() },
  playRow: b => { const s = shown[b.closest('.row').dataset.row]; if (s.id === player.id) player.toggle(); else playFrom(s) },
  rowMenu: b => { const r = b.getBoundingClientRect(); rowMenu(shown[b.closest('.row').dataset.row], r.left, r.bottom) },
  like: b => { const s = shown[b.closest('.row').dataset.row]; if (view.name.startsWith('phone')) act('phoneLike', { phone: phone().id, song: s.id, on: !s.liked }); else act('like', { song: s.id, on: !state.liked.includes(s.id) }) },
  newPlaylist: async () => { const a = await ask('New playlist', [['name', 'Name', '']], 'Create'), r = a && await act('playlist', { name: a.name }); if (r) go('playlist', r.id) },
  renamePlaylist: async () => { const l = state.playlists.find(x => x.id === view.id), a = await ask('Rename playlist', [['name', 'Name', l.name]], 'Save'); if (a) act('playlist', { playlist: l.id, name: a.name, songs: l.songs }) },
  dropPlaylist: async () => { const l = state.playlists.find(x => x.id === view.id); if (await ask(`Delete ${l.name}?`, [], 'Delete', 'The songs stay.')) { await act('dropPlaylist', { playlist: l.id }); go('songs') } },
  sendPlaylist: async () => { const r = await act('sendPlaylist', { phone: phone().id, playlist: view.id }); if (r) toast(r.added ? `The playlist appears on the phone once its ${songs(r.added)} ${r.added === 1 ? 'is' : 'are'} there` : 'The playlist goes to the phone') },
  newPhonePlaylist: async () => { const a = await ask('New playlist on the phone', [['name', 'Name', '']], 'Create'); if (a) act('phonePlaylist', { phone: phone().id, name: a.name, songs: [] }) },
  renamePhonePlaylist: async b => { const l = library.playlists.find(x => x.id === b.dataset.id), a = await ask('Rename playlist', [['name', 'Name', l.name]], 'Save'); if (a) act('phonePlaylist', { phone: phone().id, playlist: l.id, name: a.name, songs: l.songs }) },
  dropPhonePlaylist: async b => { const l = library.playlists.find(x => x.id === b.dataset.id); if (await ask(`Delete ${l.name} on the phone?`, [], 'Delete', 'The songs stay.')) act('phoneDropPlaylist', { phone: phone().id, playlist: l.id }) },
  phonePlaylists: () => { phoneTab = 'playlists'; go('phone', phone().id) },
  phoneMenu: b => { const r = b.getBoundingClientRect(), p = phone(); menu(r.left, r.bottom, [['trash-2', 'Disconnect this phone', async () => { if (await ask(`Disconnect ${p.name}?`, [], 'Disconnect', 'The songs on it stay. You can connect it again with a new code.')) { await act('forgetPhone', { phone: p.id }); go('songs') } }]]) },
  auto: () => act('auto', { phone: phone().id, on: !phone().auto }),
  retry: () => { const p = phone(); act('send', { phone: p.id, songs: p.queue.filter(q => q.note).map(q => q.song) }) },
  unsend: b => act('unsend', { phone: phone().id, songs: [b.dataset.id] }),
  pair: () => act('pair'), pickFolder: () => pickFolder(), scan: () => act('scan'),
  removeFolder: async b => { if (await ask('Stop looking in this folder?', [], 'Stop looking', `${b.dataset.id}. Its files stay where they are, and so do the songs on your phone.`)) act('removeFolder', { path: b.dataset.id }) },
  startWithPC: () => act('startWithPC', { on: !state.startsWithPC }), onlineLyrics: () => act('onlineLyrics', { on: !state.onlineLyrics }),
  eqOn: () => { player.setEq(player.eq, !player.eqOn); drawEq() },
  quit: async () => { if (await ask('Quit Lucy?', [], 'Quit', 'Your phone can\'t fetch songs from this PC until you start her again.')) { player.audio.pause(); await act('quit'); document.body.innerHTML = '<div style="grid-area:main;padding:40px"><h1>Lucy is closed</h1><p class="soft">You can close this window.</p></div>' } },
};

function playFrom(s) { const list = shown.filter(x => byId.has(x.id)).map(x => x.id); player.play(list, list.indexOf(s.id)) }

document.addEventListener('click', e => {
  if (!e.target.closest('#menu')) $('#menu').hidden = true;
  const b = e.target.closest('button'), d = b?.dataset;
  if (d?.act) return actions[d.act](b);
  if (d?.go) return go(d.go, d.id);
  if (d?.album !== undefined) return go('album', d.album);
  if (d?.tab) { phoneTab = d.tab; chosen.clear(); query = ''; return drawMain() }
  if (d?.panel) { panel = d.panel; line = -1; drawNow(); return tick() }
  if (d?.line) return player.seek(lyrics.lines[d.line].at);
  if (d?.jump) return player.jump(+d.jump);
  if (d?.unqueue) return player.drop(+d.unqueue);
  if (d?.preset) { player.setEq(PRESETS[d.preset], true); return drawEq() }
  const r = e.target.closest('.row');
  if (!r) return;
  const i = +r.dataset.row, id = shown[i].id;
  if (e.shiftKey && anchor >= 0) shown.slice(Math.min(anchor, i), Math.max(anchor, i) + 1).forEach(s => chosen.add(s.id));
  else if (e.ctrlKey || e.metaKey) { if (!chosen.delete(id)) chosen.add(id); anchor = i }
  else { chosen = new Set([id]); anchor = i }
  document.querySelectorAll('.row').forEach(x => x.classList.toggle('sel', chosen.has(shown[x.dataset.row].id)));
  pickBar();
});
document.addEventListener('dblclick', e => { const r = e.target.closest('.row'); if (r && !e.target.closest('button') && byId.has(shown[r.dataset.row].id)) playFrom(shown[r.dataset.row]) });
document.addEventListener('contextmenu', e => { const r = e.target.closest('.row'); if (!r) return; e.preventDefault(); rowMenu(shown[r.dataset.row], e.clientX, e.clientY) });
document.addEventListener('input', e => {
  const t = e.target;
  if (t.id === 'search') { query = t.value; chosen.clear(); drawMain() }
  if (t.id === 'volume') { player.volume = t.value / 100; t.style.setProperty('--at', t.value + '%') }
  if (t.id === 'seek') { held = true; t.style.setProperty('--at', t.value / 10 + '%'); $('#at').textContent = time(t.value / 1000 * (player.audio.duration || 0)) }
  if (t.dataset.band) { const eq = [...player.eq]; eq[t.dataset.band] = +t.value; player.setEq(eq, true); fillBand(t) }
});
document.addEventListener('change', e => { if (e.target.id === 'seek') { held = false; player.seek(e.target.value / 1000 * (player.audio.duration || 0)) } if (e.target.dataset.band) drawEq() });
document.addEventListener('keydown', e => {
  if (e.target.matches('input') || $('#dialog').open) return;
  if (e.code === 'Space' && !e.target.closest('button')) { e.preventDefault(); player.toggle() }
  if (e.key === 'ArrowRight' && e.ctrlKey) player.next();
  if (e.key === 'ArrowLeft' && e.ctrlKey) player.previous();
  if (e.key === 'f' && e.ctrlKey && $('#search')) { e.preventDefault(); $('#search').focus() }
  if (e.key === 'a' && e.ctrlKey && rows) { e.preventDefault(); chosen = new Set(shown.map(s => s.id)); rows(true); pickBar() }
  if (e.key === 'Escape') { $('#menu').hidden = true; actions.unchoose() }
});

// ---- Dragging ----

let moving = null, depth = 0;
document.addEventListener('dragstart', e => { const r = e.target.closest?.('.row'); if (!r) return; moving = +r.dataset.row; e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', '') });
document.addEventListener('dragend', () => { moving = null; document.querySelectorAll('.over').forEach(x => x.classList.remove('over')) });
document.addEventListener('dragover', e => { e.preventDefault(); if (moving === null) return; document.querySelectorAll('.over').forEach(x => x.classList.remove('over')); e.target.closest?.('.row')?.classList.add('over') });
const files = e => moving === null && [...e.dataTransfer.types].includes('Files');
document.addEventListener('dragenter', e => { if (!files(e)) return; depth++; const z = $('#dropzone'), p = view.name.startsWith('phone') && phone(); z.innerHTML = `${icon('upload')}<h2>${p ? `Add to Lucy and send to ${esc(p.name)}` : 'Add to Lucy'}</h2>`; z.hidden = false });
document.addEventListener('dragleave', e => { if (files(e) && --depth <= 0) { depth = 0; $('#dropzone').hidden = true } });
document.addEventListener('drop', async e => {
  e.preventDefault();
  const row = e.target.closest?.('.row');
  if (moving !== null) {
    if (!row) return;
    const onPhone = view.name === 'phonePlaylist', l = (onPhone ? library : state).playlists.find(x => x.id === view.id), list = l.songs.filter(id => id !== shown[moving].id), before = shown[row.dataset.row].id;
    if (before !== shown[moving].id) { list.splice(list.indexOf(before), 0, shown[moving].id); act(onPhone ? 'phonePlaylist' : 'playlist', { phone: onPhone ? phone().id : '', playlist: l.id, name: l.name, songs: list }) }
    return;
  }
  depth = 0; $('#dropzone').hidden = true;
  const p = view.name.startsWith('phone') ? phone() : null, found = [];
  const walk = async x => { if (x.isFile) found.push(await new Promise((ok, no) => x.file(ok, no))); else { const r = x.createReader(); for (let some; (some = await new Promise((ok, no) => r.readEntries(ok, no))).length;) for (const y of some) await walk(y) } };
  for (const x of [...e.dataTransfer.items].map(i => i.webkitGetAsEntry?.()).filter(Boolean)) await walk(x);
  const music = found.filter(f => /\.(flac|wave?|aiff?|aifc|mp3|m4[ab]|mp4|og[ga]|opus|aac|lrc)$/i.test(f.name)), ids = [], bad = [];
  if (!music.length) return toast('No music files in there.');
  for (const [i, f] of music.entries()) {
    toast(`Adding ${i + 1} of ${music.length}`);
    const r = await fetch('/api/drop?name=' + encodeURIComponent(f.name), { method: 'POST', headers: { 'X-Lucy': '1' }, body: f }).catch(() => null);
    if (r?.ok) { if (!/\.lrc$/i.test(f.name)) ids.push((await r.json()).id) } else bad.push(f.name + ': ' + (r ? (await r.text()).trim() : 'not copied'));
  }
  await act('scan');
  toast(bad.length ? bad[0] : `${songs(ids.length)} added`);
  if (p && ids.length) for (let i = 0; i < 40; i++) { if (ids.every(id => byId.has(id))) { send(ids); break } await new Promise(r => setTimeout(r, 500)); await refresh() }
});

// ---- Start ----

// The icons live in the page itself, so drawing something again never makes them flash.
document.body.insertAdjacentHTML('beforeend', `<div hidden>${await (await fetch('icons.svg')).text()}</div>`);
new EventSource('/api/events').onmessage = refresh;
refresh();
