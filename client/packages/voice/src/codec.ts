// IMA ADPCM. Khung độc lập với mẫu đầu và chỉ số bước riêng để mất một gói không làm hỏng câu sau.
const steps = [
  7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
  130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060,
  1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484,
  7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
];
const changes = [-1, -1, -1, -1, 2, 4, 6, 8];
const clamp = (v: number) => Math.max(-32768, Math.min(32767, v));
const pcm = (v: number) => clamp(Math.round(v * 32768));
class Predictor {
  constructor(
    public value: number,
    public index: number,
  ) {}
  advance(code: number) {
    const step = steps[this.index] ?? 7;
    const diff = (step >> 3) + (code & 4 ? step : 0) + (code & 2 ? step >> 1 : 0) + (code & 1 ? step >> 2 : 0);
    this.value = clamp(this.value + (code & 8 ? -diff : diff));
    this.index = Math.max(0, Math.min(88, this.index + (changes[code & 7] ?? 0)));
  }
}
export function encode(input: Float32Array) {
  if (input.length !== 1280) throw new RangeError("Cần 1280 mẫu");
  const data = new Uint8Array(643);
  const state = new Predictor(pcm(input[0] ?? 0), 40);
  new DataView(data.buffer).setInt16(0, state.value, true);
  data[2] = state.index;
  for (let i = 1; i < input.length; i++) {
    const delta = pcm(input[i] ?? 0) - state.value;
    const code = (delta < 0 ? 8 : 0) | Math.min(7, Math.floor((Math.abs(delta) * 4) / (steps[state.index] ?? 7)));
    const slot = 3 + ((i - 1) >> 1);
    data[slot] = (data[slot] ?? 0) | (i & 1 ? code : code << 4);
    state.advance(code);
  }
  return data;
}
export function decode(data: Uint8Array) {
  if (data.length !== 643 || (data[2] ?? 255) > 88) return;
  const samples = new Float32Array(1280);
  const state = new Predictor(new DataView(data.buffer, data.byteOffset).getInt16(0, true), data[2] ?? 0);
  samples[0] = state.value / 32768;
  for (let i = 1; i < samples.length; i++) {
    const packed = data[3 + ((i - 1) >> 1)] ?? 0;
    state.advance(i & 1 ? packed & 15 : packed >> 4);
    samples[i] = state.value / 32768;
  }
  return samples;
}
