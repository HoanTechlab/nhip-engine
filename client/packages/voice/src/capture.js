// Bộ xử lý âm thanh của trình duyệt. Gom mẫu mono ở tần số thiết bị thành khung 80 ms, 16 kHz.
// Không nối tiếng mic ra loa. Bỏ khung yên lặng sau một khoảng ngắn cuối câu.
class VoiceCapture extends AudioWorkletProcessor {
  phase = 0;
  sum = 0;
  samples = 0;
  frame = new Float32Array(1280);
  used = 0;
  peak = 0;
  tail = 0;

  process(inputs) {
    const channel = inputs[0]?.[0];
    if (!channel) return true;
    for (const sample of channel) {
      this.sum += sample;
      this.samples++;
      this.phase += 16000;
      if (this.phase < sampleRate) continue;
      this.phase -= sampleRate;
      const value = this.sum / this.samples;
      this.sum = this.samples = 0;
      this.peak = Math.max(this.peak, Math.abs(value));
      this.frame[this.used++] = value;
      if (this.used !== this.frame.length) continue;
      if (this.peak > 0.003) this.tail = 4;
      if (this.tail > 0) {
        this.port.postMessage(this.frame, [this.frame.buffer]);
        this.frame = new Float32Array(1280);
        this.tail--;
      }
      this.peak = this.used = 0;
    }
    return true;
  }
}
registerProcessor("bzn-capture", VoiceCapture);
