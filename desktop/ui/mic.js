"use strict";
/* AudioWorklet: kirim suara mikrofon (16 kHz mono) ke halaman per 90 ms. Keluarannya dibiarkan sunyi. */
registerProcessor("mic", class extends AudioWorkletProcessor {
  constructor() { super(); this.buf = new Float32Array(1440); this.n = 0; }
  process([[ch]]) {
    for (let i = 0; ch && i < ch.length; i++) {
      this.buf[this.n++] = ch[i];
      if (this.n === this.buf.length) { this.port.postMessage(this.buf, [this.buf.buffer]); this.buf = new Float32Array(1440); this.n = 0; }
    }
    return true;
  }
});
