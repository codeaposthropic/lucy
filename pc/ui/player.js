// Plays the songs on this PC: queue, equaliser and synced lyrics.
export const PRESETS = {
  Flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], 'IEM reference': [1, .5, 0, -1, -.5, 0, .5, -1, -1.5, 1, 2.5, 1.5], Warm: [1, 1.5, 1.5, 1, .5, 0, -.5, -1, -1, -.5, 2, 0],
  'Sub focus': [5, 4, 1.5, -1, -1, 0, 0, 0, 0, 0, 2, 0], Vocal: [-2, -1.5, -1, 0, 1, 2.5, 3, 2, .5, 0, -1, 1], Bright: [0, 0, 0, -.5, 0, .5, 1.5, 2, 2, 2, 0, 2], 'Late night': [-3, -2, -.5, .5, 1, 1.5, 1.5, .5, -1, -2, -2, 0],
};
export const BANDS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];

const kept = (key, or) => { try { return JSON.parse(localStorage.getItem(key)) ?? or } catch { return or } };
const keep = (key, v) => localStorage.setItem(key, JSON.stringify(v));

class Player extends EventTarget {
  audio = new Audio();
  queue = kept('queue', []); // song ids
  at = kept('at', -1);
  shuffled = kept('shuffled', false);
  repeat = kept('repeat', 'off');
  eq = kept('eq', PRESETS.Flat);
  eqOn = kept('eqOn', true);
  failed = 0;

  constructor() {
    super();
    const a = this.audio;
    a.preload = 'auto';
    this.volume = kept('volume', 0.8);
    for (const e of ['play', 'pause', 'timeupdate', 'durationchange', 'seeked']) a.addEventListener(e, () => this.tell(e === 'play' || e === 'pause' ? 'change' : 'time'));
    a.addEventListener('playing', () => { this.failed = 0 });
    a.addEventListener('ended', () => this.ended());
    a.addEventListener('error', () => { if (a.src && this.wanted) this.broken() });
    const m = navigator.mediaSession;
    if (m) for (const [k, f] of Object.entries({ play: () => this.toggle(), pause: () => this.toggle(), nexttrack: () => this.next(), previoustrack: () => this.previous(), seekto: d => this.seek(d.seekTime) })) m.setActionHandler(k, f);
  }

  get id() { return this.queue[this.at] }
  get playing() { return !this.audio.paused }
  get time() { return this.audio.currentTime || 0 }
  tell(name) { this.dispatchEvent(new Event(name)) }
  save() { keep('queue', this.queue); keep('at', this.at); this.tell('change') }

  get volume() { return this._volume }
  // Ears are not linear, so neither is the slider.
  set volume(v) { this._volume = v; this.audio.volume = v * v; keep('volume', v) }

  play(ids, at = 0) {
    const first = ids[at];
    this.queue = this.shuffled ? [first, ...shuffle(ids.filter((_, i) => i !== at))] : [...ids];
    this.at = this.shuffled ? 0 : at;
    this.plain = [...ids];
    this.load(true);
  }
  load(start) {
    if (!this.id) return;
    this.wanted = start;
    this.audio.src = '/api/audio/' + this.id;
    if (start) this.start();
    this.save();
  }
  start() {
    this.connect();
    this.wanted = true;
    this.audio.play().catch(() => {}); // The error event says more.
  }
  toggle() {
    if (this.playing) return this.audio.pause();
    if (!this.audio.src) return this.load(true);
    this.start();
  }
  jump(i) { this.at = i; this.load(true) }
  next() {
    if (this.at + 1 < this.queue.length) this.jump(this.at + 1);
    else if (this.repeat === 'all' && this.queue.length) this.jump(0);
    else { this.audio.pause(); this.tell('change') }
  }
  previous() { if (this.time > 3 || this.at <= 0) this.seek(0); else this.jump(this.at - 1) }
  ended() { if (this.repeat === 'one') { this.seek(0); this.start() } else this.next() }
  broken() {
    this.dispatchEvent(new CustomEvent('broken', { detail: this.id }));
    // One odd file is skipped. A row of them means that something else is wrong.
    if (++this.failed < 5 && this.at + 1 < this.queue.length) this.next(); else this.tell('change');
  }
  seek(t) { if (Number.isFinite(this.audio.duration)) this.audio.currentTime = Math.min(Math.max(0, t), this.audio.duration) }
  add(ids, next) {
    if (!this.queue.length) return this.play(ids);
    this.queue.splice(next ? this.at + 1 : this.queue.length, 0, ...ids);
    this.save();
  }
  drop(i) { if (i === this.at) return; this.queue.splice(i, 1); if (i < this.at) this.at--; this.save() }
  shuffle() {
    this.shuffled = !this.shuffled;
    keep('shuffled', this.shuffled);
    const now = this.id;
    if (this.queue.length > 1) {
      if (this.shuffled) { this.plain = [...this.queue]; this.queue = [now, ...shuffle(this.queue.filter((_, i) => i !== this.at))]; this.at = 0 }
      else if (this.plain?.includes(now)) { this.queue = this.plain; this.at = this.queue.indexOf(now) }
    }
    this.save();
  }
  cycle() { this.repeat = { off: 'all', all: 'one', one: 'off' }[this.repeat]; keep('repeat', this.repeat); this.tell('change') }

  connect() {
    if (this.context) return this.context.resume();
    const c = this.context = new AudioContext({ latencyHint: 'playback' });
    this.pre = c.createGain();
    this.filters = [...BANDS.map(f => Object.assign(c.createBiquadFilter(), { type: 'peaking' })), Object.assign(c.createBiquadFilter(), { type: 'lowshelf' }), Object.assign(c.createBiquadFilter(), { type: 'highshelf' })];
    this.filters.forEach((f, i) => { f.frequency.value = BANDS[i] ?? (i === 10 ? 105 : 10000); if (i < 10) f.Q.value = 1.41 });
    const limit = c.createDynamicsCompressor();
    Object.assign(limit.threshold, { value: -1 }); limit.knee.value = 0; limit.ratio.value = 20; limit.attack.value = .002; limit.release.value = .1;
    [c.createMediaElementSource(this.audio), this.pre, ...this.filters, limit, c.destination].reduce((a, b) => (a.connect(b), b));
    this.tune();
  }
  setEq(eq, on = this.eqOn) { this.eq = eq; this.eqOn = on; keep('eq', eq); keep('eqOn', on); this.tune() }
  tune() {
    if (!this.context) return;
    const t = this.context.currentTime;
    this.filters.forEach((f, i) => f.gain.setTargetAtTime(this.eqOn ? this.eq[i] : 0, t, .02));
    // Make room for the loudest boost, so nothing clips.
    const f = Float32Array.from({ length: 96 }, (_, i) => 20 * 1000 ** (i / 95)), sum = new Float32Array(96).fill(1), one = new Float32Array(96), phase = new Float32Array(96);
    if (this.eqOn) this.filters.forEach((x, i) => { const y = this.context.createBiquadFilter(); y.type = x.type; y.frequency.value = x.frequency.value; y.Q.value = x.Q.value; y.gain.value = this.eq[i]; y.getFrequencyResponse(f, one, phase); one.forEach((v, k) => { sum[k] *= v }) });
    this.pre.gain.setTargetAtTime(1 / Math.max(1, ...sum), t, .02);
  }
}

export function shuffle(list) {
  const a = [...list];
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [a[i], a[j]] = [a[j], a[i]] }
  return a;
}

export function parseLrc(text) {
  const lines = [], shift = Number(/\[offset:\s*([+-]?\d+)/i.exec(text)?.[1] ?? 0) / 1000;
  for (const l of text.split(/\r?\n/)) {
    const words = l.replace(/\[[^\]]*\]/g, '').replace(/<\d+:[^>]*>/g, '').trim();
    for (const m of l.matchAll(/\[(\d+):(\d+)(?:[.:](\d+))?\]/g)) lines.push({ at: +m[1] * 60 + +m[2] + (m[3] ? +`0.${m[3]}` : 0) - shift, words });
  }
  return lines.sort((a, b) => a.at - b.at);
}

export const player = new Player();
